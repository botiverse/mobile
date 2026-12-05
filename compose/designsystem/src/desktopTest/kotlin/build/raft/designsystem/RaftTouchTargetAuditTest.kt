package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMessageForwardedBundleAttachment
import build.raft.designsystem.components.RaftMessageForwardedBundleAttachments
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Design-system controls drawn under 44dp take a finger's tap up to 44dp round them, with their
 * layout unchanged (#proj-mobile:#547, the DS touch audit in work/w547-out/touch-audit.md): a tap
 * just inside the 44dp band above the box clicks, a tap well past it does not.
 */
@OptIn(ExperimentalTestApi::class)
class RaftTouchTargetAuditTest {
    /** Clicks from a finger tap [aboveDp] above the box's top edge, at its horizontal centre. */
    private fun tapAbove(aboveDp: Float, control: @Composable (onClick: () -> Unit) -> Unit): Pair<Int, Rect> {
        var clicks = 0
        var box = Rect.Zero
        runComposeUiTest {
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false, pointerInput = RaftPointerInput.Touch) {
                    Box(Modifier.padding(60.dp)) {
                        Box(Modifier.onGloballyPositioned { box = it.boundsInRoot() }) { control { clicks++ } }
                    }
                }
            }
            waitForIdle()
            val at = Offset(box.center.x, box.top - with(density) { aboveDp.dp.toPx() })
            onRoot().performTouchInput { click(at) }
            waitForIdle()
        }
        return clicks to box
    }

    /** A tap 1dp inside the 44dp band above the box clicks; one 30dp above does not. */
    private fun assertReaches44(name: String, drawnDp: Float, control: @Composable (onClick: () -> Unit) -> Unit) {
        val inside = (44f - drawnDp) / 2f - 1f
        val (clicks, box) = tapAbove(inside, control)
        assertEquals(1, clicks, "$name (${box.height}px tall) takes a tap ${inside}dp above it")
        assertEquals(0, tapAbove(30f, control).first, "$name does not take a tap 30dp above it")
    }

    @Test
    fun forwardedFileChipReaches44() =
        assertReaches44("forwarded file chip", 22f) { onClick ->
            RaftMessageForwardedBundleAttachment(name = "report.pdf", meta = "PDF", onClick = onClick)
        }

    @Test
    fun mdIconButtonReaches44() =
        assertReaches44("md icon button", 32f) { onClick ->
            RaftIconButton(onClick = onClick, tooltip = null, contentDescription = "More", variant = RaftButtonVariant.Ghost, size = RaftIconButtonSize.Md) {
                Text("…")
            }
        }

    @Test
    fun mdButtonReaches44() =
        assertReaches44("md button", 32f) { onClick -> RaftButton(text = "Retry", onClick = onClick) }

    @Test
    fun smallRaftClickableReaches44AndClicksOnce() =
        assertReaches44("24dp raftClickable", 24f) { onClick ->
            Box(Modifier.size(24.dp).raftClickable(onClick = onClick, shape = CircleShape))
        }

    // raft-design spacing.md › Hit targets (Jasper, #proj-mobile:217ddb05): a text button on its own
    // reaches 44 too; only a link inside prose does not.
    @Test
    fun standaloneTextLinkReaches44() =
        assertReaches44("text link", 24f) { onClick ->
            RaftTextLink(text = "View Logs", onClick = onClick, style = RaftTheme.typography.footnote)
        }

    @Test
    fun stackedChipsTakeTheirOwnTaps() =
        runComposeUiTest {
            val taps = mutableListOf<String>()
            var first = Rect.Zero
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false, pointerInput = RaftPointerInput.Touch) {
                    Column(Modifier.padding(60.dp).width(140.dp)) {
                        // Two chips too wide for one line: they wrap into two rows 6dp apart.
                        RaftMessageForwardedBundleAttachments {
                            Box(Modifier.onGloballyPositioned { first = it.boundsInRoot() }) {
                                RaftMessageForwardedBundleAttachment(name = "quarterly-report.pdf", onClick = { taps += "first" })
                            }
                            RaftMessageForwardedBundleAttachment(name = "appendix-tables.xlsx", onClick = { taps += "second" })
                        }
                    }
                }
            }
            waitForIdle()
            // 2dp below the first row, in the 6dp gap: nearer the first chip, and only it.
            onRoot().performTouchInput { click(Offset(first.center.x, first.bottom + with(density) { 2.dp.toPx() })) }
            waitForIdle()
            assertEquals(listOf("first"), taps)
            // On the second chip itself: the second chip, never the first.
            onRoot().performTouchInput { click(Offset(first.center.x, first.bottom + with(density) { 12.dp.toPx() })) }
            waitForIdle()
            assertEquals(listOf("first", "second"), taps)
        }
}
