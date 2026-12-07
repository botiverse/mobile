package build.raft.app.data

import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.shell.handleRaftAppShellHostDidAppear
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadState
import build.raft.app.thread.ThreadRatingPromptReplyCursor
import build.raft.app.thread.advanceAgentReplyRatingPromptCursor
import build.raft.app.thread.shouldTriggerAgentReplyRatingPrompt
import build.raft.app.thread.toRenderSlice
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** When the three triggers become the one platform rating request a device ever makes. */
class RaftRatingPromptCoordinatorTest {
    private class FakeShell : RaftRatingPromptShellContext {
        var account: RaftRatingPromptAccount? = RaftRatingPromptAccount("u-1", "srv-a", listOf("srv-a", "srv-b"))
        var hasComputer: Boolean? = true
        var computerChecks = 0

        override suspend fun account(): RaftRatingPromptAccount? = account

        override suspend fun serverHasComputer(serverId: String): Boolean? {
            computerChecks++
            return hasComputer
        }
    }

    private class Harness(scope: TestScope, val store: InMemoryRaftKeyValueStore = InMemoryRaftKeyValueStore()) {
        var today = 20_000L
        var environment = "production"
        var recentError = false
        var hostSkipReason: String? = null
        var hostDistributionWire: String? = "google_play"
        var hostCalls = 0
        var host: RaftStoreReviewRequester? =
            RaftStoreReviewRequester { callback ->
                hostCalls++
                val skip = hostSkipReason
                if (skip != null) {
                    callback.onSkipped(skip)
                } else {
                    callback.onRequested(hostDistributionWire)
                }
            }
        val tracked = mutableListOf<Pair<RaftAppRatingPromptTrigger, RaftAppRatingPromptDistribution?>>()
        val shell = FakeShell()
        val coordinator =
            RaftRatingPromptCoordinator(
                repository = { RaftRatingPromptRepository(store) },
                todayEpochDay = { today },
                environmentKey = { environment },
                recentServerError = { recentError },
                requester = { host },
                track = { trigger, distribution -> tracked += trigger to distribution },
                scope = scope.backgroundScope,
                requestContext = EmptyCoroutineContext,
            ).also { it.bindShell(shell) }

        /** Opened on 3 consecutive days (Day 0, Day 1, Day 2). */
        fun activeThreeDays() {
            for (offset in listOf(2L, 1L, 0L)) {
                today = 20_000L - offset
                coordinator.onAppForeground()
            }
        }

        val requested: Boolean
            get() = RaftRatingPromptRepository(store).read().requested
    }

    private fun task(
        status: TaskStatus = TaskStatus.Done,
        creatorId: String = "u-1",
        assigneeKind: MemberKind = MemberKind.Agent,
    ) = TaskSummary(
        id = TaskId("task-1"),
        title = "Ship it",
        status = status,
        assignee = MemberProfile(MemberId("a-1"), "Agent", "agent", assigneeKind),
        creator = MemberProfile(MemberId(creatorId), "Me", "me", MemberKind.Human),
        updatedAtLabel = "now",
    )

    @Test
    fun anEligibleApprovalAsksOnceAndNeverAgainOnThisDevice() = runTest {
        val h = Harness(this)
        h.activeThreeDays()
        h.coordinator.onActionCardApproved()
        runCurrent()
        assertEquals(1, h.hostCalls)
        assertEquals(
            listOf<Pair<RaftAppRatingPromptTrigger, RaftAppRatingPromptDistribution?>>(
                RaftAppRatingPromptTrigger.ActionCardApproved to RaftAppRatingPromptDistribution.GooglePlay,
            ),
            h.tracked,
        )
        assertTrue(h.requested)

        // Later triggers, and a new app version over the same device store, never ask again.
        h.coordinator.onActionCardApproved()
        h.coordinator.onAgentReplyReceived()
        h.coordinator.onTaskOpened(task())
        h.coordinator.onTaskListShown()
        runCurrent()
        val upgraded = Harness(this, h.store)
        upgraded.coordinator.onActionCardApproved()
        runCurrent()
        assertEquals(1 to 0, h.hostCalls to upgraded.hostCalls)
        assertEquals(1, h.tracked.size)
    }

    @Test
    fun twoQuickSuccessesMakeOneRequest() = runTest {
        val h = Harness(this)
        h.activeThreeDays()
        h.coordinator.onActionCardApproved()
        h.coordinator.onActionCardApproved()
        runCurrent()
        assertEquals(1, h.hostCalls)
        assertEquals(1, h.tracked.size)
    }

    @Test
    fun excludedDistributionAndStoreFlowFailureDoNotBurnRequestedFlag() = runTest {
        val h = Harness(this)
        h.activeThreeDays()
        h.hostSkipReason = "excluded_distribution"
        assertEquals(
            RaftRatingPromptOutcome.Skipped("excluded_distribution"),
            h.coordinator.evaluate(RaftAppRatingPromptTrigger.ActionCardApproved),
        )
        assertFalse(h.requested)
        assertTrue(h.tracked.isEmpty(), "TestFlight/sideloaded build must not record or track")

        h.hostSkipReason = "store_flow_failed"
        assertEquals(
            RaftRatingPromptOutcome.Skipped("store_flow_failed"),
            h.coordinator.evaluate(RaftAppRatingPromptTrigger.ActionCardApproved),
        )
        assertFalse(h.requested)
        assertTrue(h.tracked.isEmpty(), "Play requestReviewFlow failure must not burn requested flag")

        h.hostSkipReason = "host_unavailable"
        assertEquals(
            RaftRatingPromptOutcome.Skipped("host_unavailable"),
            h.coordinator.evaluate(RaftAppRatingPromptTrigger.ActionCardApproved),
        )
        assertFalse(h.requested)

        h.hostSkipReason = null
        h.hostDistributionWire = "app_store"
        assertEquals(RaftRatingPromptOutcome.Requested, h.coordinator.evaluate(RaftAppRatingPromptTrigger.AgentReplyReceived))
        assertTrue(h.requested)
        assertEquals(
            listOf<Pair<RaftAppRatingPromptTrigger, RaftAppRatingPromptDistribution?>>(
                RaftAppRatingPromptTrigger.AgentReplyReceived to RaftAppRatingPromptDistribution.AppStore,
            ),
            h.tracked,
        )

        // Desktop installs no host: nothing is read or loaded.
        val desktop = Harness(this)
        desktop.activeThreeDays()
        desktop.host = null
        desktop.coordinator.onActionCardApproved()
        runCurrent()
        assertEquals(0 to 0, desktop.hostCalls to desktop.shell.computerChecks)
        assertFalse(desktop.requested)
    }

    @Test
    fun aHostThatThrowsOrNeverAnswersRecordsNothing() = runTest {
        val h = Harness(this)
        h.activeThreeDays()
        h.host = RaftStoreReviewRequester { error("boom") }
        assertEquals(
            RaftRatingPromptOutcome.Skipped("store_flow_failed"),
            h.coordinator.evaluate(RaftAppRatingPromptTrigger.ActionCardApproved),
        )
        assertFalse(h.requested)

        // A platform flow that never calls back times out instead of hanging or burning the flag.
        h.host = RaftStoreReviewRequester { }
        assertEquals(
            RaftRatingPromptOutcome.Skipped("store_flow_timeout"),
            h.coordinator.evaluate(RaftAppRatingPromptTrigger.ActionCardApproved),
        )
        assertFalse(h.requested)
        assertTrue(h.tracked.isEmpty())
    }

    @Test
    fun aFinishedOwnAgentTaskAsksWhenTheListShowsAgainNotWhenItOpens() = runTest {
        val h = Harness(this)
        h.activeThreeDays()
        h.coordinator.onTaskOpened(task())
        runCurrent()
        assertEquals(0, h.hostCalls, "opening the task asks nothing")
        h.coordinator.onTaskListShown()
        runCurrent()
        assertEquals(1, h.hostCalls)
        assertEquals(
            listOf<Pair<RaftAppRatingPromptTrigger, RaftAppRatingPromptDistribution?>>(
                RaftAppRatingPromptTrigger.TaskResultViewed to RaftAppRatingPromptDistribution.GooglePlay,
            ),
            h.tracked,
        )
    }

    @Test
    fun aTaskThatIsNotTheViewersFinishedAgentTaskOrALeftAppDoesNotAsk() = runTest {
        val notIt = listOf(task(status = TaskStatus.InReview), task(creatorId = "u-2"), task(assigneeKind = MemberKind.Human))
        for (opened in notIt) {
            val h = Harness(this)
            h.activeThreeDays()
            h.coordinator.onTaskOpened(opened)
            h.coordinator.onTaskListShown()
            runCurrent()
            assertEquals(0, h.hostCalls, opened.toString())
        }
        val h = Harness(this)
        h.activeThreeDays()
        // The app went to the background in between: coming back is a launch, not the list.
        h.coordinator.onTaskOpened(task())
        h.coordinator.onAppBackground()
        h.coordinator.onTaskListShown()
        // The list showing again with no task opened asks nothing either.
        h.coordinator.onTaskListShown()
        runCurrent()
        assertEquals(0, h.hostCalls)
        assertFalse(h.requested)
    }

    @Test
    fun agentReplyGateTriggersOnlyOnLiveAgentReplyWhenIdleInForeground() {
        val agentReply =
            RaftThreadMessageItem(
                id = "m-2",
                authorId = "agent-1",
                authorName = "Lagoon",
                authorKind = "agent",
                isOwn = false,
                seq = 42L,
                messageType = "Chat",
                body = "Done!",
            )
        assertTrue(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply,
            )
        )
        // Initial load (unseeded null previousId) or duplicate id must not trigger.
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = null,
                latestMessage = agentReply,
            )
        )
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = "m-2",
                latestMessage = agentReply,
            )
        )
        // Typing, keyboard up, modal open, pagination, non-agent/own/deleted/optimistic rows must not trigger.
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = true,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply,
            )
        )
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = false,
                activeModalOpen = false,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply,
            )
        )
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = true,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply,
            )
        )
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = true,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply,
            )
        )
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply.copy(authorKind = "human"),
            )
        )
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply.copy(seq = null),
            )
        )
        assertFalse(
            shouldTriggerAgentReplyRatingPrompt(
                routeActive = true,
                hostForeground = true,
                canLoadMoreAfter = false,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
                previousLatestMessageId = "m-1",
                latestMessage = agentReply.copy(deletedAt = "2026-11-30T00:00:00Z"),
            )
        )
    }

    @Test
    fun renderSliceTimelineFeedsAgentReplyTriggerEvenThoughStrippedPayloadHasNoMessages() {
        val humanPrompt =
            RaftThreadMessageItem(
                id = "m-1",
                authorId = "u-1",
                authorName = "Artin",
                authorKind = "human",
                isOwn = true,
                seq = 41L,
                messageType = "Chat",
                body = "Status?",
            )
        val agentReply =
            RaftThreadMessageItem(
                id = "m-2",
                authorId = "agent-1",
                authorName = "Lagoon",
                authorKind = "agent",
                isOwn = false,
                seq = 42L,
                messageType = "Chat",
                body = "All green.",
            )
        val initialRenderSlice =
            SharedThreadState(
                payload =
                    RaftThreadScreenPayload(
                        status = "content",
                        messages = listOf(humanPrompt),
                        canLoadMoreAfter = false,
                    )
            ).toRenderSlice()
        val updatedRenderSlice =
            SharedThreadState(
                payload =
                    RaftThreadScreenPayload(
                        status = "content",
                        messages = listOf(humanPrompt, agentReply),
                        canLoadMoreAfter = false,
                    )
            ).toRenderSlice()
        val olderWindowRenderSlice =
            SharedThreadState(
                payload =
                    RaftThreadScreenPayload(
                        status = "content",
                        messages = listOf(humanPrompt, agentReply.copy(id = "m-3", seq = 43L)),
                        canLoadMoreAfter = true,
                    )
            ).toRenderSlice()

        // Regression guard: toRenderSlice() strips payload.messages and payload.canLoadMoreAfter;
        // the trigger must read timelineSlice instead.
        assertTrue(updatedRenderSlice.payload.messages.isEmpty())
        assertFalse(olderWindowRenderSlice.payload.canLoadMoreAfter)

        val cursor = ThreadRatingPromptReplyCursor()
        // First content frame seeds the cursor without triggering.
        assertFalse(
            advanceAgentReplyRatingPromptCursor(
                cursor = cursor,
                timelineSlice = initialRenderSlice.timelineSlice,
                routeActive = true,
                hostForeground = true,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
            )
        )
        // New live agent reply at the tail triggers.
        assertTrue(
            advanceAgentReplyRatingPromptCursor(
                cursor = cursor,
                timelineSlice = updatedRenderSlice.timelineSlice,
                routeActive = true,
                hostForeground = true,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
            )
        )
        // History jump (timelineSlice.canLoadMoreAfter == true) does not trigger.
        assertFalse(
            advanceAgentReplyRatingPromptCursor(
                cursor = cursor,
                timelineSlice = olderWindowRenderSlice.timelineSlice,
                routeActive = true,
                hostForeground = true,
                composerKeyboardUp = false,
                composerDraftBlank = true,
                activeModalOpen = false,
            )
        )
    }

    @Test
    fun shellHostDidAppearTriggersTaskListShownOnlyOnReappearanceAndIsIdempotent() = runTest {
        val h = Harness(this)
        h.activeThreeDays()
        h.coordinator.onTaskOpened(task())

        var tick = 0
        // Initial shell appearance does not count as returning from a pushed task.
        tick = handleRaftAppShellHostDidAppear(tick) { h.coordinator.onTaskListShown() }
        runCurrent()
        assertEquals(1, tick)
        assertEquals(0, h.hostCalls)

        // Native iOS pop back to the shell sends RAFT_APP_SHELL_HOST_DID_APPEAR_PAGER_EVENT again.
        tick = handleRaftAppShellHostDidAppear(tick) { h.coordinator.onTaskListShown() }
        // Even if Compose pageDidAppear also fires right after, openedTask was already consumed.
        h.coordinator.onTaskListShown()
        runCurrent()
        assertEquals(2, tick)
        assertEquals(1, h.hostCalls)
        assertEquals(
            listOf<Pair<RaftAppRatingPromptTrigger, RaftAppRatingPromptDistribution?>>(
                RaftAppRatingPromptTrigger.TaskResultViewed to RaftAppRatingPromptDistribution.GooglePlay
            ),
            h.tracked,
        )
    }
}
