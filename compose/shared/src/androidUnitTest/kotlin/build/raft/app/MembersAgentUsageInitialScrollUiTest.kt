package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentUsageAgentEntry
import build.raft.app.data.AgentUsageRange
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.AgentUsageRow
import build.raft.app.data.AgentUsageView
import build.raft.app.data.ComputerReportsUsageWire
import build.raft.app.members.AgentUsageLoadState
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.MembersAgentUsageBody
import build.raft.app.members.MembersAgentUsageListState
import build.raft.app.members.MembersAgentsView
import build.raft.app.members.MembersUsageFigures
import build.raft.app.members.MembersUsageTestTags
import build.raft.app.members.summarizeMembersUsage
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.designsystem.components.RaftListSkeletonDelayMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class MembersAgentUsageInitialScrollUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun manyAgents(count: Int = 25): List<MemberProfile> =
        (1..count).map { index ->
            MemberProfile(
                id = MemberId("agent-$index"),
                displayName = "Agent $index",
                handle = "agent-$index",
                kind = MemberKind.Agent,
                roleDescription = "claude",
            )
        }

    private fun usageResponseFor(agents: List<MemberProfile>): AgentUsageResponse =
        AgentUsageResponse(
            from = "2026-03-01",
            to = "2026-03-14",
            asOf = "2026-03-14T12:00:00Z",
            since = "2026-03-01",
            visibleAgents = agents.size,
            agents =
                agents.map { member ->
                    AgentUsageAgentEntry(
                        agentId = member.id.value,
                        since = "2026-03-01",
                        usageReported = true,
                        computerReportsUsage = ComputerReportsUsageWire.True,
                    )
                },
            rows =
                agents.mapIndexed { idx, member ->
                    AgentUsageRow(
                        day = "2026-03-14",
                        agentId = member.id.value,
                        runtime = "claude",
                        model = "claude-sonnet-4-6",
                        inputNew = (agents.size - idx) * 10_000L,
                        cacheRead = null,
                        cacheWrite = null,
                        output = 2_000L,
                        reasoningOutput = null,
                        turns = 4L,
                    )
                },
            context = emptyList(),
        )

    @Test
    fun coldOpenDuringSkeletonDelayStaysAtTopWhenManyAgentsLoad() =
        runRobolectricComposeUiTest {
            val agents = manyAgents(25)
            val response = usageResponseFor(agents)
            val listedIds = agents.mapTo(mutableSetOf()) { it.id.value }
            val loadedFigures =
                summarizeMembersUsage(
                    response = response,
                    listed = listedIds,
                    view = AgentUsageView(range = AgentUsageRange.Days7),
                    withCacheReads = false,
                )
            var loadState by mutableStateOf<AgentUsageLoadState>(AgentUsageLoadState.Loading)
            var figures by mutableStateOf<MembersUsageFigures?>(null)
            lateinit var capturedListState: LazyListState

            // Hold the virtual clock so Frame 1 stays inside the 1000ms skeleton-delay window
            // (and RaftSkeleton's infinite pulse loop cannot starve waitForIdle).
            mainClock.autoAdvance = false
            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val usageState = remember { MembersAgentUsageListState(initialView = MembersAgentsView.Usage) }
                val listState = rememberLazyListState()
                capturedListState = listState
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            MembersAgentUsageBody(
                                state = usageState,
                                loadState = loadState,
                                figures = figures,
                                agents = agents,
                                today = "2026-03-14",
                                timeContext = MembersAgentUsageFixture.timeContext,
                                width = 360.dp,
                                onOpen = {},
                                onRetry = {},
                                memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                                bottomContentPadding = 24.dp,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            // Frame 1: Loading within the skeleton delay window (figures == null && !skeleton).
            // With bottom clearance in contentPadding, LazyColumn has 0 items and no trailing key.
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onAllNodesWithTag(MembersUsageTestTags.Loading, useUnmergedTree = true).assertCountEquals(0)
            assertEquals(0, capturedListState.layoutInfo.totalItemsCount)

            // Data arrives with 25 agents (>1 screen tall).
            runOnUiThread {
                loadState = AgentUsageLoadState.Ready(response)
                figures = loadedFigures
                Snapshot.sendApplyNotifications()
            }
            mainClock.advanceTimeByFrame()
            waitForIdle()

            assertTrue(
                capturedListState.layoutInfo.totalItemsCount > capturedListState.layoutInfo.visibleItemsInfo.size,
                "Fixture must overflow the viewport so a trailing-key jump would move firstVisibleItemIndex"
            )
            assertEquals(
                0,
                capturedListState.firstVisibleItemIndex,
                "Expected Members › Agents › Usage to open at index 0, not index ${capturedListState.firstVisibleItemIndex}"
            )
            assertEquals(0, capturedListState.firstVisibleItemScrollOffset)
            onNodeWithTag(MembersUsageTestTags.Total, useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun coldOpenThroughSkeletonStaysAtTopWhenManyAgentsLoad() =
        runRobolectricComposeUiTest {
            val agents = manyAgents(25)
            val response = usageResponseFor(agents)
            val listedIds = agents.mapTo(mutableSetOf()) { it.id.value }
            val loadedFigures =
                summarizeMembersUsage(
                    response = response,
                    listed = listedIds,
                    view = AgentUsageView(range = AgentUsageRange.Days7),
                    withCacheReads = false,
                )
            var loadState by mutableStateOf<AgentUsageLoadState>(AgentUsageLoadState.Loading)
            var figures by mutableStateOf<MembersUsageFigures?>(null)
            lateinit var capturedListState: LazyListState

            // Hold the virtual clock so RaftSkeleton's infinite pulse loop settles deterministically.
            mainClock.autoAdvance = false
            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val usageState = remember { MembersAgentUsageListState(initialView = MembersAgentsView.Usage) }
                val listState = rememberLazyListState()
                capturedListState = listState
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            MembersAgentUsageBody(
                                state = usageState,
                                loadState = loadState,
                                figures = figures,
                                agents = agents,
                                today = "2026-03-14",
                                timeContext = MembersAgentUsageFixture.timeContext,
                                width = 360.dp,
                                onOpen = {},
                                onRetry = {},
                                memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                                bottomContentPadding = 24.dp,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            // Frame 1: pre-skeleton blank window.
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onAllNodesWithTag(MembersUsageTestTags.Loading, useUnmergedTree = true).assertCountEquals(0)

            // Cross the 1000ms skeleton delay and verify MembersUsageSkeleton actually mounts.
            mainClock.advanceTimeBy(RaftListSkeletonDelayMillis + 50L)
            mainClock.advanceTimeByFrame()
            waitForIdle()
            onNodeWithTag(MembersUsageTestTags.Loading, useUnmergedTree = true).assertIsDisplayed()

            // Data arrives with 25 agents (>1 screen tall).
            runOnUiThread {
                loadState = AgentUsageLoadState.Ready(response)
                figures = loadedFigures
                Snapshot.sendApplyNotifications()
            }
            mainClock.advanceTimeByFrame()
            waitForIdle()

            onAllNodesWithTag(MembersUsageTestTags.Loading, useUnmergedTree = true).assertCountEquals(0)
            assertTrue(
                capturedListState.layoutInfo.totalItemsCount > capturedListState.layoutInfo.visibleItemsInfo.size,
                "Fixture must overflow the viewport so a trailing-key jump would move firstVisibleItemIndex"
            )
            assertEquals(0, capturedListState.firstVisibleItemIndex)
            assertEquals(0, capturedListState.firstVisibleItemScrollOffset)
            onNodeWithTag(MembersUsageTestTags.Total, useUnmergedTree = true).assertIsDisplayed()
        }
}
