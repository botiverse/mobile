package build.raft.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.raftTapSink
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `Modifier.raftTapSink()`: a tap on a panel's blank space stops there (neither a parent's click
 * nor a sibling drawn under it gets it), a child's button still clicks, a drag across it still
 * ends normally for whoever drives it, and it is no button to a screen reader.
 */
@OptIn(ExperimentalTestApi::class)
class RaftTapSinkTest {
    @Test
    fun everyTapSinkIsEqual() {
        assertEquals(Modifier.raftTapSink(), Modifier.raftTapSink())
    }

    @Test
    fun aTapOnBlankSpaceStopsAtTheSinkAndAChildButtonStillClicks() =
        runComposeUiTest {
            var parentTaps = 0
            var underTaps = 0
            var childTaps = 0
            // The parent's clickable merges what is in it, so the finders look at the unmerged tree.
            setContent {
                Box(Modifier.size(300.dp)) {
                    // Drawn under the panel: a sibling the tap must not fall through to.
                    Box(Modifier.fillMaxSize().clickable { underTaps++ })
                    // The panel sits in a parent that dismisses on a tap (a scrim's own click).
                    Box(Modifier.fillMaxSize().clickable { parentTaps++ }, contentAlignment = Alignment.Center) {
                        Column(Modifier.size(200.dp).testTag("sink").raftTapSink()) {
                            BasicText("Body")
                            Box(Modifier.size(48.dp).testTag("child").clickable { childTaps++ })
                        }
                    }
                }
            }

            onNodeWithTag("sink", useUnmergedTree = true).performTouchInput { click(Offset(width - 10f, height - 10f)) }
            waitForIdle()
            assertEquals(0, parentTaps, "the parent's click does not fire on the sink's blank space")
            assertEquals(0, underTaps, "nothing under the sink gets the tap")

            onNodeWithTag("child", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, childTaps, "a child's button still clicks")
            assertEquals(0, parentTaps)

            onNodeWithTag("child", useUnmergedTree = true).performTouchInput { click() }
            waitForIdle()
            assertEquals(2, childTaps, "a real touch on the child reaches it first")
            assertEquals(0, parentTaps)
            assertEquals(0, underTaps)
        }

    @Test
    fun aDragAcrossTheSinkEndsNormallyForTheParent() =
        runComposeUiTest {
            var ended = 0
            var cancelled = 0
            setContent {
                Box(
                    Modifier.size(300.dp).pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragEnd = { ended++ },
                            onDragCancel = { cancelled++ },
                            onHorizontalDrag = { change, _ -> change.consume() },
                        )
                    },
                ) {
                    Box(Modifier.fillMaxSize().testTag("sink").raftTapSink())
                }
            }

            onNodeWithTag("sink").performTouchInput { swipeLeft() }
            waitForIdle()
            assertEquals(1, ended, "the up after a drag is left to the drag (a back swipe completes)")
            assertEquals(0, cancelled)
        }

    @Test
    fun itIsNoButtonToAScreenReader() =
        runComposeUiTest {
            setContent {
                Column(Modifier.size(200.dp).testTag("sink").raftTapSink()) {
                    BasicText("Body")
                }
            }
            onNodeWithTag("sink").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            // Not merged into one button: the text is its own node, as it is without the sink.
            onNodeWithText("Body").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            onNodeWithTag("sink").assert(SemanticsMatcher("does not merge its children") { !it.config.isMergingSemanticsOfDescendants })
        }
}
