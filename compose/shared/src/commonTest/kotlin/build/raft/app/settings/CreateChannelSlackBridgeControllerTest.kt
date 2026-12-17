package build.raft.app.settings

import build.raft.app.ChannelSlackBridgeReadOutcome
import build.raft.app.data.ChannelSlackBridgeOption
import build.raft.app.data.ChannelSlackBridgeState
import build.raft.app.data.DataResult
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.ScreenError
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CreateChannelSlackBridgeControllerTest {
    private val healthyState =
        ChannelSlackBridgeState(
            options =
                listOf(
                    ChannelSlackBridgeOption(
                        slackChannelId = "C-ENG",
                        name = "eng-alerts",
                        membershipRequired = false,
                        pairedElsewhere = false,
                        privacyClass = "public",
                    ),
                    ChannelSlackBridgeOption(
                        slackChannelId = "C-PAIRED",
                        name = "already-paired",
                        membershipRequired = false,
                        pairedElsewhere = true,
                        privacyClass = "public",
                    ),
                ),
            pairedSlackChannelId = null,
        )

    private val createdRow =
        HomeChannelRow(
            threadId = ThreadId("ch-new"),
            channelId = ChannelId("ch-new"),
            name = "eng-alerts",
        )

    @Test
    fun nonManagersSkipBridgeLoad() = runTest {
        val controller = CreateChannelSlackBridgeController()
        var loadCalls = 0
        for (role in listOf(null, "", "member", "guest")) {
            controller.loadIfEligible(ServerId("srv-1"), role) {
                loadCalls += 1
                healthyState
            }
            assertNull(controller.bridgeState, "role=$role")
        }
        assertEquals(0, loadCalls)
    }

    @Test
    fun managerLoadPopulatesStateAndResetInvalidatesInFlightLoad() = runTest {
        val controller = CreateChannelSlackBridgeController()
        val gate = CompletableDeferred<ChannelSlackBridgeState?>()
        val job =
            launch {
                controller.loadIfEligible(ServerId("srv-1"), "OWNER") { gate.await() }
            }
        testScheduler.runCurrent()
        controller.reset()
        gate.complete(healthyState)
        job.join()
        assertNull(controller.bridgeState, "stale load after reset must be dropped")

        controller.loadIfEligible(ServerId("srv-1"), "admin") { healthyState }
        assertEquals(healthyState, controller.bridgeState)
    }

    @Test
    fun externalVisibilitySuppressesSelectionAndClearingDropsPick() = runTest {
        val controller = CreateChannelSlackBridgeController()
        controller.loadIfEligible(ServerId("srv-1"), "owner") { healthyState }
        controller.selectSlackChannel("C-ENG")
        assertEquals("C-ENG", controller.effectiveSlackChannelId("public"))
        assertNull(controller.effectiveSlackChannelId("external"))

        controller.selectSlackChannel(null)
        assertNull(controller.selectedSlackChannelId)
        assertNull(controller.effectiveSlackChannelId("public"))
    }

    @Test
    fun refreshPrunesStaleSelectionAndDropsStaleInFlightRefreshAfterApply() = runTest {
        val controller = CreateChannelSlackBridgeController()
        controller.loadIfEligible(ServerId("srv-1"), "owner") { healthyState }
        controller.selectSlackChannel("C-ENG")

        val pairedElsewhereState =
            healthyState.copy(
                options = healthyState.options.map { opt ->
                    if (opt.slackChannelId == "C-ENG") opt.copy(pairedElsewhere = true) else opt
                },
            )
        val outcome = controller.refresh(submitting = false) { DataResult.Content(pairedElsewhereState) }
        assertEquals(ChannelSlackBridgeReadOutcome.Success, outcome)
        assertNull(controller.selectedSlackChannelId, "channel paired elsewhere on refresh must be cleared")

        assertEquals(
            ChannelSlackBridgeReadOutcome.Skipped,
            controller.refresh(submitting = true) { DataResult.Content(healthyState) },
        )

        // Start a refresh while C-ENG is selected, then fail step 2 before refresh completes:
        // the late refresh response MUST be ignored so C-ENG stays selected for retry.
        controller.loadIfEligible(ServerId("srv-1"), "owner") { healthyState }
        controller.selectSlackChannel("C-ENG")
        val refreshGate = CompletableDeferred<DataResult<ChannelSlackBridgeState?>>()
        var refreshResult: ChannelSlackBridgeReadOutcome? = null
        val refreshJob =
            launch {
                refreshResult = controller.refresh(submitting = false) { refreshGate.await() }
            }
        testScheduler.runCurrent()

        val partial =
            controller.applyAfterChannelCreated(ServerId("srv-1"), createdRow, visibility = "public") { _, _, _, _ ->
                DataResult.Error(ScreenError(code = "slack_bridge_preflight_failed", retryable = true))
            }
        assertIs<CreateChannelSlackBridgeApplyResult.PartialFailure>(partial)

        refreshGate.complete(DataResult.Content(pairedElsewhereState))
        refreshJob.join()
        assertEquals(ChannelSlackBridgeReadOutcome.Skipped, refreshResult)
        assertEquals("C-ENG", controller.selectedSlackChannelId)
    }

    @Test
    fun partialFailurePinsCreatedServerIdAndRetriesWithoutSilentSkipOnNullServer() = runTest {
        val controller = CreateChannelSlackBridgeController()
        controller.loadIfEligible(ServerId("srv-1"), "owner") { healthyState }
        controller.selectSlackChannel("C-ENG")

        // Missing serverId when a Slack channel is chosen fails closed instead of silently skipping.
        val missingServer =
            controller.applyAfterChannelCreated(serverId = null, channel = createdRow, visibility = "public") { _, _, _, _ ->
                error("should not invoke apply without serverId")
            }
        assertIs<CreateChannelSlackBridgeApplyResult.PartialFailure>(missingServer)
        assertEquals(createdRow, controller.createdChannelForBridge)
        assertNull(controller.createdChannelServerId)

        // Attempt with srv-1 fails -> pins createdChannelServerId = srv-1.
        val first =
            controller.applyAfterChannelCreated(ServerId("srv-1"), createdRow, visibility = "public") { serverId, channelId, _, slackId ->
                assertEquals(ServerId("srv-1"), serverId)
                assertEquals(ChannelId("ch-new"), channelId)
                assertEquals("C-ENG", slackId)
                DataResult.Error(ScreenError(code = "slack_bridge_preflight_failed", retryable = true, traceId = "tr-82"))
            }
        val failure = assertIs<CreateChannelSlackBridgeApplyResult.PartialFailure>(first)
        assertEquals("tr-82", failure.traceId)
        assertEquals(createdRow, controller.createdChannelForBridge)
        assertEquals(ServerId("srv-1"), controller.createdChannelServerId)
        assertTrue(controller.partialFailure)

        // Selection stays locked while awaiting retry on the created channel.
        controller.selectSlackChannel("C-OTHER")
        controller.selectSlackChannel(null)
        assertEquals("C-ENG", controller.selectedSlackChannelId)
        assertEquals(
            ChannelSlackBridgeReadOutcome.Skipped,
            controller.refresh(submitting = false) { DataResult.Content(healthyState) },
        )

        // Even if the UI's active server switched or became null, retry still targets pinned srv-1.
        val retry =
            controller.applyAfterChannelCreated(ServerId("srv-other"), createdRow, visibility = "public") { serverId, channelId, _, slackId ->
                assertEquals(ServerId("srv-1"), serverId)
                assertEquals(ChannelId("ch-new"), channelId)
                assertEquals("C-ENG", slackId)
                DataResult.Content(healthyState.copy(pairedSlackChannelId = slackId))
            }
        assertIs<CreateChannelSlackBridgeApplyResult.AppliedOrSkipped>(retry)
        assertNull(controller.createdChannelForBridge)
        assertNull(controller.createdChannelServerId)
        assertFalse(controller.partialFailure)
    }
}
