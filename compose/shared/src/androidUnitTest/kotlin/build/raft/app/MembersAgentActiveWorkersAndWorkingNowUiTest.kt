package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentActivityTurnOutcome
import build.raft.app.data.AgentActivityTurnTrigger
import build.raft.app.data.AgentRunningTurnLoadResult
import build.raft.app.data.AgentWorkerObjectKind
import build.raft.app.data.AgentWorkerOpenTimeline
import build.raft.app.data.AgentWorkerRow
import build.raft.app.data.AgentWorkerState
import build.raft.app.data.AgentWorkersIntent
import build.raft.app.data.AgentWorkersLoadStatus
import build.raft.app.data.AgentWorkersState
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftLiveAgentActivityItem
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentActiveWorkersSection
import build.raft.app.members.MembersAgentActiveWorkersShowAllSkeletonTag
import build.raft.app.members.MembersAgentActiveWorkersShowAllTag
import build.raft.app.members.MembersAgentActiveWorkersSkeletonTag
import build.raft.app.members.MembersAgentActiveWorkersTag
import build.raft.app.members.MembersAgentWorkersBinding
import build.raft.app.members.membersAgentActiveWorkerRowTag
import build.raft.app.members.membersAgentActiveWorkerSkeletonRowTag
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.StringDesc
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for:
 * 1. Profile Active Workers section (`slock#19515` + `#19525` + presence-known skeleton placeholder):
 *    oldest-first sorting (`w2` before `w10`), 3-row cap + `"Show all N"`, direct timeline tap vs
 *    non-interactive legacy row without `launchId`, Starting/label/no-conversation text, offline /
 *    stale / omitted-only hiding, zero Stop buttons, and presence-known skeleton while loading.
 * 2. Working Now row trigger/duration line (`slock#19525`):
 *    `"For 4m · @alice · #triage"`, `"For 4m · DM from @Martin"`, Lounge title, 1-line status clamp,
 *    zero HTTP calls for plain members & Workers-only agents, and omission for `Hidden`/`Unresolved`.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class MembersAgentActiveWorkersAndWorkingNowUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private fun workerRow(
        agentId: MemberId,
        worker: String,
        since: String,
        objectRef: String? = "#eng:#7",
        taskTitle: String? = null,
        label: String? = null,
        state: AgentWorkerState = AgentWorkerState.Running,
        launchId: String? = "launch-$worker",
    ): AgentWorkerRow =
        AgentWorkerRow(
            agentId = agentId,
            worker = worker,
            objectRef = objectRef,
            objectKind = objectRef?.let { AgentWorkerObjectKind.Task },
            taskTitle = taskTitle,
            label = label,
            conversations = if (objectRef == null) emptyList() else null,
            since = since,
            state = state,
            launchId = launchId,
        )

    @Test
    fun activeWorkersSectionSortsCapsAtThreeOpensTimelineAndHidesOfflineStaleOrOmittedOnly() =
        runRobolectricComposeUiTest {
            val agentId = MemberId("agent-workers-ui")
            val nowMs = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-12-18T10:10:00.000Z", 0))
            val workersState =
                MutableStateFlow(
                    AgentWorkersState(
                        agentId = agentId,
                        enabled = true,
                        status = AgentWorkersLoadStatus.Known,
                        workers =
                            listOf(
                                workerRow(agentId, "w10", "2026-12-18T10:02:00.000Z", objectRef = null, label = "ci-audit", state = AgentWorkerState.Starting),
                                workerRow(agentId, "w4", "2026-12-18T10:08:00.000Z", objectRef = "#ops:#9"),
                                workerRow(agentId, "w2", "2026-12-18T10:02:00.000Z", objectRef = null, label = null, launchId = null),
                                workerRow(agentId, "w1", "2026-12-18T10:00:00.000Z", objectRef = "#eng:#7", taskTitle = "Ship parity"),
                            ),
                        nowMillis = nowMs,
                    )
                )
            val intents = mutableListOf<AgentWorkersIntent>()
            val opened = mutableListOf<AgentWorkerOpenTimeline?>()
            var offline by mutableStateOf(false)

            setContent {
                MigrationFixtureHost {
                    Box(Modifier.width(350.dp)) {
                        MembersAgentActiveWorkersSection(
                            agentId = agentId,
                            workers =
                                MembersAgentWorkersBinding(
                                    state = workersState,
                                    parentHandle = "reef",
                                    canStop = true,
                                    computerOffline = offline,
                                    onIntent = { intents += it },
                                ),
                            onOpenWorkers = { opened += it },
                        )
                    }
                }
            }
            waitForIdle()

            // Section renders eyebrow + 3 oldest rows (w1, w2, w10) + "Show all 4", hiding w4 and showing no Stop button.
            onNodeWithTag(MembersAgentActiveWorkersTag, useUnmergedTree = true).fetchSemanticsNode()
            val w1Node = onNodeWithTag(membersAgentActiveWorkerRowTag("w1"), useUnmergedTree = true).fetchSemanticsNode()
            val w2Node = onNodeWithTag(membersAgentActiveWorkerRowTag("w2"), useUnmergedTree = true).fetchSemanticsNode()
            val w10Node = onNodeWithTag(membersAgentActiveWorkerRowTag("w10"), useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(w1Node.boundsInRoot.top < w2Node.boundsInRoot.top, "w1 (oldest) must precede w2")
            assertTrue(w2Node.boundsInRoot.top < w10Node.boundsInRoot.top, "w2 must precede w10 on equal since")
            assertTrue(onAllNodesWithTag(membersAgentActiveWorkerRowTag("w4"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithText("Stop", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            // Title/value formatting: taskTitle, no-conversation fallback, validated label + "starting", and "Show all 4".
            onNodeWithText("#eng:#7 Ship parity", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("holds no conversation", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("ci-audit", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("starting", useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithText("Show all 4", useUnmergedTree = true).fetchSemanticsNode()

            // Row without launchId (w2) is non-interactive; row with launchId (w1) opens timeline directly on first tap.
            assertFalse(SemanticsActions.OnClick in w2Node.config)
            onNodeWithTag(membersAgentActiveWorkerRowTag("w1"), useUnmergedTree = true).performClick()
            assertEquals<List<AgentWorkerOpenTimeline?>>(listOf(AgentWorkerOpenTimeline("launch-w1", "w1", "#eng:#7")), opened)

            // "Show all 4" opens the Workers list (timeline == null).
            onNodeWithTag(MembersAgentActiveWorkersShowAllTag, useUnmergedTree = true).performClick()
            assertEquals(2, opened.size)
            assertNull(opened.last())

            // Stale snapshot hides the entire section.
            workersState.value = workersState.value.copy(serverStale = true)
            waitForIdle()
            assertTrue(onAllNodesWithTag(MembersAgentActiveWorkersTag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            // Omitted-only empty list hides the section too (never exposes count of unreadable Workers).
            workersState.value = workersState.value.copy(serverStale = false, workers = emptyList(), omitted = 5)
            waitForIdle()
            assertTrue(onAllNodesWithTag(MembersAgentActiveWorkersTag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            // Computer offline hides the section even with live rows.
            workersState.value = workersState.value.copy(workers = listOf(workerRow(agentId, "w1", "2026-12-18T10:00:00.000Z")), omitted = 0)
            offline = true
            waitForIdle()
            assertTrue(onAllNodesWithTag(MembersAgentActiveWorkersTag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        }

    @Test
    fun activeWorkersLoadingSkeletonReservesPresenceKnownRowsWithoutJumping() =
        runRobolectricComposeUiTest {
            val agentId = MemberId("agent-skeleton-ui")
            val workersState =
                MutableStateFlow(
                    AgentWorkersState(
                        agentId = agentId,
                        enabled = true,
                        status = AgentWorkersLoadStatus.Loading,
                    )
                )
            var expectedCount by mutableStateOf<Int?>(null)
            // RaftSkeleton runs an infinite shimmer pulse loop: pause autoAdvance for deterministic assertions.
            mainClock.autoAdvance = false

            setContent {
                MigrationFixtureHost {
                    Box(Modifier.width(350.dp)) {
                        MembersAgentActiveWorkersSection(
                            agentId = agentId,
                            workers =
                                MembersAgentWorkersBinding(
                                    state = workersState,
                                    parentHandle = "reef",
                                    canStop = true,
                                    computerOffline = false,
                                    onIntent = {},
                                ),
                            onOpenWorkers = {},
                            expectedRunningWorkers = expectedCount,
                        )
                    }
                }
            }
            mainClock.advanceTimeByFrame()

            // Unknown count -> renders nothing while loading.
            assertTrue(onAllNodesWithTag(MembersAgentActiveWorkersTag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            // Presence knows 2 running Workers -> section eyebrow + 2 skeleton rows, no Show-all skeleton.
            expectedCount = 2
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            onNodeWithTag(MembersAgentActiveWorkersSkeletonTag, useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithTag(membersAgentActiveWorkerSkeletonRowTag(0), useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithTag(membersAgentActiveWorkerSkeletonRowTag(1), useUnmergedTree = true).fetchSemanticsNode()
            assertTrue(onAllNodesWithTag(membersAgentActiveWorkerSkeletonRowTag(2), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithTag(MembersAgentActiveWorkersShowAllSkeletonTag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            // Presence knows 5 running Workers -> 3 skeleton rows + Show-all skeleton row.
            expectedCount = 5
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            onNodeWithTag(membersAgentActiveWorkerSkeletonRowTag(0), useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithTag(membersAgentActiveWorkerSkeletonRowTag(1), useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithTag(membersAgentActiveWorkerSkeletonRowTag(2), useUnmergedTree = true).fetchSemanticsNode()
            onNodeWithTag(MembersAgentActiveWorkersShowAllSkeletonTag, useUnmergedTree = true).fetchSemanticsNode()
        }

    @Test
    fun workingNowPanelShowsTurnLineOnlyForAuthorizedOwnTurnAndOmitsHiddenOrWorkersOnly() =
        runRobolectricComposeUiTest {
            val nowMs = 1_000_000L
            val fourMinutesAgo = nowMs - 4 * 60_000L
            val loadedAgents = mutableListOf<String>()

            val turnsByAgent =
                mapOf(
                    "a-ch" to
                        AgentActivityTurn(
                            id = "t-ch",
                            startedAtEpochMillis = fourMinutesAgo,
                            endedAtEpochMillis = fourMinutesAgo,
                            outcome = AgentActivityTurnOutcome.Unknown,
                            trigger =
                                AgentActivityTurnTrigger.Visible(
                                    target = "#triage",
                                    channelId = "c-triage",
                                    sender = "alice",
                                    messageId = "m1",
                                    display = AgentActivityTurnTrigger.Display.Channel("triage", "alice", thread = false),
                                ),
                            actions = emptyList(),
                            toolCalls = 0,
                            problems = emptyList(),
                            problemCount = 0,
                            messagesSent = 0,
                            lastReplyMessageId = null,
                            running = true,
                        ),
                    "a-dm" to
                        AgentActivityTurn(
                            id = "t-dm",
                            startedAtEpochMillis = fourMinutesAgo,
                            endedAtEpochMillis = fourMinutesAgo,
                            outcome = AgentActivityTurnOutcome.Unknown,
                            trigger =
                                AgentActivityTurnTrigger.Visible(
                                    target = "dm:@Martin",
                                    channelId = "c-dm",
                                    sender = "Martin",
                                    messageId = "m2",
                                    display = AgentActivityTurnTrigger.Display.Dm(senderName = "Martin", peerName = "Martin"),
                                ),
                            actions = emptyList(),
                            toolCalls = 0,
                            problems = emptyList(),
                            problemCount = 0,
                            messagesSent = 0,
                            lastReplyMessageId = null,
                            running = true,
                        ),
                    "a-lounge" to
                        AgentActivityTurn(
                            id = "t-lounge",
                            startedAtEpochMillis = fourMinutesAgo,
                            endedAtEpochMillis = fourMinutesAgo,
                            outcome = AgentActivityTurnOutcome.Unknown,
                            trigger =
                                AgentActivityTurnTrigger.Visible(
                                    target = "#_lounge-reef",
                                    channelId = "c-lounge",
                                    sender = "alice",
                                    messageId = "m3",
                                    display = AgentActivityTurnTrigger.Display.Channel("_lounge-reef", "alice", thread = false),
                                ),
                            actions = emptyList(),
                            toolCalls = 0,
                            problems = emptyList(),
                            problemCount = 0,
                            messagesSent = 0,
                            lastReplyMessageId = null,
                            running = true,
                        ),
                    "a-hidden" to
                        AgentActivityTurn(
                            id = "t-hidden",
                            startedAtEpochMillis = fourMinutesAgo,
                            endedAtEpochMillis = fourMinutesAgo,
                            outcome = AgentActivityTurnOutcome.Unknown,
                            trigger = AgentActivityTurnTrigger.Hidden(AgentActivityTurnTrigger.HiddenPlace.PrivateChannel),
                            actions = emptyList(),
                            toolCalls = 0,
                            problems = emptyList(),
                            problemCount = 0,
                            messagesSent = 0,
                            lastReplyMessageId = null,
                            running = true,
                        ),
                )

            val items =
                listOf(
                    RaftLiveAgentActivityItem("a-ch", "ChannelBot", null, AgentStatus.Working, fourMinutesAgo),
                    RaftLiveAgentActivityItem("a-dm", "DmBot", null, AgentStatus.Thinking, fourMinutesAgo),
                    RaftLiveAgentActivityItem("a-lounge", "LoungeBot", null, AgentStatus.Working, fourMinutesAgo),
                    RaftLiveAgentActivityItem("a-hidden", "HiddenBot", null, AgentStatus.Working, fourMinutesAgo),
                    RaftLiveAgentActivityItem("a-denied", "PrivateBot", null, AgentStatus.Working, fourMinutesAgo),
                    RaftLiveAgentActivityItem("a-workers-only", "WorkersBot", null, AgentStatus.Online, fourMinutesAgo, runningWorkers = 2),
                )

            val turnSource =
                RaftWorkingNowTurnSource(
                    serverId = "srv-1",
                    loadCurrentTurn = { id ->
                        loadedAgents += id.value
                        AgentRunningTurnLoadResult.Loaded(turnsByAgent[id.value])
                    },
                    canReadActivityForRoster = { agentId, _ -> agentId != "a-denied" },
                    nowMillis = { nowMs },
                    durationTickIntervalMillis = 600_000L,
                )

            setContent {
                MigrationFixtureHost {
                    RaftWorkingNowPanel(
                        items = items,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        onOpenAgent = {},
                        turnSource = turnSource,
                    )
                }
            }
            waitForIdle()

            // Denied and Workers-only agents must make ZERO activity-summaries HTTP requests.
            assertFalse("a-denied" in loadedAgents, "Viewer without Activity access must not fetch summaries")
            assertFalse("a-workers-only" in loadedAgents, "Workers-only online agent must not fetch summaries")
            assertTrue(setOf("a-ch", "a-dm", "a-lounge", "a-hidden").all { it in loadedAgents })

            // Only the 3 authorized own-turn agents with visible named triggers show turn lines.
            val renderedTurnLines =
                onAllNodesWithTag(RaftWorkingNowTurnLineTag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .map { it.config[SemanticsProperties.Text].single().text }
            assertEquals(
                listOf(
                    "For 4m · @alice · #triage",
                    "For 4m · DM from @Martin",
                    "For 4m · @alice · Lounge",
                ),
                renderedTurnLines,
            )
        }
}
