package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentScreenIntent
import build.raft.app.data.AgentScreenLoadState
import build.raft.app.data.AgentScreenReadResponse
import build.raft.app.data.AgentScreenState
import build.raft.app.data.AgentScreenWindow
import build.raft.app.data.AgentScreenWindowCut
import build.raft.app.data.AgentScreenWire
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.AgentScreenTestTags
import build.raft.app.members.MembersAgentActivityLoadState
import build.raft.app.members.MembersAgentActivityTab
import build.raft.app.members.MembersAgentScreenBinding
import build.raft.app.members.MembersAgentScreenView
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for Bottega Screen view in Activity (`#wg-mobile-sync:#406`,
 * `botiverse/slock#17565`/`#17694`/`#17699`/`#17702`):
 * - Activity view switch shows "Screen" only when [MembersAgentScreenBinding] is provided and
 *   dispatches [AgentScreenIntent.SetViewOpen].
 * - Renders summary, `windowsLeftOut` notice, token meter, window cards (badges, cut note,
 *   folding, off-screen ordering), empty state, and error banner.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1200dp")
class MembersAgentScreenUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val fixedTimeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 12, 1),
            nowEpochMillis = 1_796_126_460_000L, // 2026-12-01T12:01:00Z
        )

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private val agentId = MemberId("a1111111-1111-4111-8111-111111111111")

    private fun sampleScreen(): AgentScreenWire =
        AgentScreenWire(
            step = 12L,
            budget = 4_000L,
            promptTokens = 4_200L,
            windowsLeftOut = 2,
            capturedAt = "2026-12-01T12:00:00Z",
            windows =
                listOf(
                    AgentScreenWindow(
                        id = "w-off",
                        app = "notes",
                        title = "notes",
                        holding = "",
                        onScreen = false,
                        focused = false,
                        changedAt = 5L,
                        tokens = 0L,
                        lines = emptyList(),
                    ),
                    AgentScreenWindow(
                        id = "w-raft",
                        app = "raft",
                        title = "#eng",
                        holding = "3 open",
                        onScreen = true,
                        focused = true,
                        changedAt = 12L,
                        tokens = 1_250L,
                        lines = listOf("first line", "last line"),
                        cut = AgentScreenWindowCut(at = 1, lines = 4),
                    ),
                ),
        )

    @Test
    fun screenViewRendersSummaryMeterWindowCardsCutNoteAndFoldsOnHeaderClick() =
        runRobolectricComposeUiTest {
            val stateFlow =
                MutableStateFlow(
                    AgentScreenState(
                        serverId = "srv-1",
                        agentId = agentId,
                        enabled = true,
                        viewOpen = true,
                        load = AgentScreenLoadState.Ready(AgentScreenReadResponse.Known(sampleScreen(), "2026-12-01T12:00:05Z")),
                    ),
                )
            setContent {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        MembersAgentScreenView(
                            agentId = agentId,
                            binding = MembersAgentScreenBinding(state = stateFlow, onIntent = {}),
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(AgentScreenTestTags.View).assertExists()
            onNodeWithTag(AgentScreenTestTags.Summary).assertExists()
            onNodeWithText("Step 12 · 1,250 of 4,000 tokens · 1 window").assertExists()
            onNodeWithTag(AgentScreenTestTags.WindowsLeftOut).assertExists()
            onNodeWithText("2 more windows not shown: only the first 64 are carried").assertExists()
            onNodeWithTag(AgentScreenTestTags.Meter).assertExists()
            onNodeWithTag(AgentScreenTestTags.meterSegment("w-raft")).assertExists()
            onNodeWithTag(AgentScreenTestTags.windowCard("w-raft")).assertExists()
            onNodeWithTag(AgentScreenTestTags.windowCard("w-off")).assertExists()
            onNodeWithText("Focused").assertExists()
            onNodeWithText("Just redrawn").assertExists()
            onNodeWithText("~1,250 tok").assertExists()
            onNodeWithText("Not in this step's prompt").assertExists()
            onNodeWithText("first line").assertExists()
            onNodeWithTag(AgentScreenTestTags.Cut).assertExists()
            onNodeWithText("⋮ 4 lines not shown: the screen is over 256 KB").assertExists()
            onNodeWithText("last line").assertExists()

            // Tapping the window card header folds its lines.
            onNodeWithText("#eng").performClick()
            waitForIdle()
            onAllNodesWithTag(AgentScreenTestTags.Cut).assertCountEquals(0)
        }

    @Test
    fun screenViewRendersEmptyStateAndErrorBanner() =
        runRobolectricComposeUiTest {
            val stateFlow =
                MutableStateFlow(
                    AgentScreenState(
                        serverId = "srv-1",
                        agentId = agentId,
                        enabled = true,
                        viewOpen = true,
                        load = AgentScreenLoadState.Ready(AgentScreenReadResponse.None),
                    ),
                )
            setContent {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        MembersAgentScreenView(
                            agentId = agentId,
                            binding = MembersAgentScreenBinding(state = stateFlow, onIntent = {}),
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag(AgentScreenTestTags.Empty).assertExists()
            onNodeWithText("No screen yet. It appears after the agent takes its next step.").assertExists()

            stateFlow.value = stateFlow.value.copy(load = AgentScreenLoadState.Error)
            waitForIdle()
            onNodeWithTag(AgentScreenTestTags.ErrorBanner).assertExists()
            onNodeWithText("Couldn't load the screen. It will try again shortly.").assertExists()
        }

    @Test
    fun activityTabShowsScreenSegmentWhenEnabledAndNotifiesSetViewOpen() =
        runRobolectricComposeUiTest {
            val intents = mutableListOf<AgentScreenIntent>()
            val stateFlow =
                MutableStateFlow(
                    AgentScreenState(
                        serverId = "srv-1",
                        agentId = agentId,
                        enabled = true,
                        viewOpen = false,
                        load = AgentScreenLoadState.Ready(AgentScreenReadResponse.None),
                    ),
                )
            setContent {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        MembersAgentActivityTab(
                            detail =
                                AgentDetailSnapshot(
                                    agentId = agentId,
                                    directMessages = emptyList(),
                                    reminders = emptyList(),
                                    activity = emptyList(),
                                ),
                            serverId = "srv-1",
                            agentStatusIndicatorState = null,
                            loadState = MembersAgentActivityLoadState.Idle,
                            diagnosticActionState = null,
                            onCopyDiagnostics = {},
                            timeContext = fixedTimeContext,
                            onOpenUrl = {},
                            screen = MembersAgentScreenBinding(state = stateFlow, onIntent = { intents += it }),
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText("Screen").assertExists().performClick()
            waitForIdle()
            assertEquals(true, intents.filterIsInstance<AgentScreenIntent.SetViewOpen>().lastOrNull()?.open)
            onNodeWithTag(AgentScreenTestTags.View).assertExists()
        }
}
