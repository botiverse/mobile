package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.AgentToolStuck
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The stuck-tool notice on a real composition, against the web behaviour test
 * (botiverse/slock #17570, #19639 agentToolStuckNotice.behavior.test.tsx): Stop Current Turn is a
 * button right after the stuck line (up to two lines), however long the tool name.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h400dp")
class AgentToolStuckNoticeUiTest {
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

    @Test
    fun stopIsAButtonRightAfterTheStuckLineWhichDoesNotWrap() =
        runRobolectricComposeUiTest {
            var stopped = 0
            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.width(300.dp)) {
                        AgentToolStuckNotice(
                            toolStuck =
                                AgentToolStuck(
                                    toolName = "a_really_long_mcp_server__with_an_even_longer_tool_name_that_runs_forever",
                                    quietSinceMs = 0L,
                                    thresholdMs = 5 * 60_000L,
                                    queuedMessages = 2,
                                    quietMillisAtFrame = 0L,
                                    receivedAtMs = Long.MAX_VALUE / 2,
                                ),
                            onStopTurn = { stopped += 1 },
                        )
                    }
                }
            }
            waitForIdle()
            val line = onNodeWithTag(AgentToolStuckNoticeTestTags.Notice).getUnclippedBoundsInRoot()
            val text = onNodeWithTag(AgentToolStuckNoticeTestTags.Text, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val stop = onNodeWithTag(AgentToolStuckNoticeTestTags.Stop).getUnclippedBoundsInRoot()
            val textHeight = text.bottom - text.top
            assertTrue(textHeight > 22.dp && textHeight <= 44.dp, "long tool name clamps to 2 lines, got height=$textHeight ($text)")
            assertTrue(stop.top < text.bottom && text.top < stop.bottom, "Stop ($stop) is beside the stuck line ($text)")
            assertTrue(stop.left >= text.right, "Stop ($stop) comes right after the text ($text)")
            assertTrue(stop.right <= line.right, "Stop ($stop) stays inside the line ($line)")
            onNodeWithText("Stop current turn", useUnmergedTree = true).assertExists()
            onNodeWithTag(AgentToolStuckNoticeTestTags.Stop).assertHasClickAction().performClick()
            waitForIdle()
            assertEquals(1, stopped)
        }

    @Test
    fun aCallWhoseOutputIsNotReportedReadsAsRunningNotStuck() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    AgentToolStuckNotice(
                        toolStuck =
                            AgentToolStuck(
                                toolName = "Bash",
                                quietSinceMs = 0L,
                                thresholdMs = 12 * 60_000L,
                                queuedMessages = 2,
                                quietMillisAtFrame = 0L,
                                receivedAtMs = Long.MAX_VALUE / 2,
                                outputUnreported = true,
                            ),
                        onStopTurn = {},
                    )
                }
            }
            waitForIdle()
            onNodeWithText("Running Bash for 12 min · 2 messages waiting", useUnmergedTree = true).assertExists()
            onNodeWithTag(AgentToolStuckNoticeTestTags.Stop).assertHasClickAction()
        }

    @Test
    fun narrowWidthWrapsLongRunningTextUpToTwoLinesWhileStopStaysBesideIt() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.width(240.dp)) {
                        AgentToolStuckNotice(
                            toolStuck =
                                AgentToolStuck(
                                    toolName = "Bash",
                                    quietSinceMs = 0L,
                                    thresholdMs = 12 * 60_000L,
                                    queuedMessages = 2,
                                    quietMillisAtFrame = 0L,
                                    receivedAtMs = Long.MAX_VALUE / 2,
                                    outputUnreported = true,
                                ),
                            onStopTurn = {},
                        )
                    }
                }
            }
            waitForIdle()
            val line = onNodeWithTag(AgentToolStuckNoticeTestTags.Notice).getUnclippedBoundsInRoot()
            val text = onNodeWithTag(AgentToolStuckNoticeTestTags.Text, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val stop = onNodeWithTag(AgentToolStuckNoticeTestTags.Stop).getUnclippedBoundsInRoot()
            val textHeight = text.bottom - text.top
            // Footnote line height is ~16–18dp; wrapping to 2 lines exceeds a single line while staying clamped at 2.
            assertTrue(textHeight > 22.dp, "expected 2-line wrap on narrow width, got height=$textHeight ($text)")
            assertTrue(textHeight <= 44.dp, "expected clamp at 2 lines, got height=$textHeight ($text)")
            assertTrue(stop.top < text.bottom && text.top < stop.bottom, "Stop ($stop) stays vertically aligned beside text ($text)")
            assertTrue(stop.left >= text.right, "Stop ($stop) comes right after text ($text)")
            assertTrue(stop.right <= line.right, "Stop ($stop) stays inside the row ($line)")
        }
}
