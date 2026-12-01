package build.raft.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftSidebarItem
import build.raft.designsystem.components.RaftSidebarItemMeta
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * raft-ui 0.109.2 (raft-design #1545): a sidebar row's meta stands on the name's baseline. Centred
 * on the row, a 12sp mono meta beside a 16sp name sits (0.692 * 16 - 0.759 * 12) / 2 = 0.98dp too
 * high, so it moves down by that; outside a sidebar row it stays where it is put.
 */
@OptIn(ExperimentalTestApi::class)
class RaftSidebarItemMetaBaselineTest {
    private val DpRect.centerY: Dp get() = (top + bottom) / 2

    @Test
    fun theMetaDropsOntoTheNamesBaselineInARow() =
        runComposeUiTest {
            setContent {
                RaftTheme(scale = RaftScale.Compact, pointerInput = RaftPointerInput.Touch) {
                    RaftSidebarItem(
                        title = "Saved",
                        modifier = Modifier.testTag("row"),
                        trailing = { RaftSidebarItemMeta("12", Modifier.testTag("meta")) },
                    )
                }
            }
            val drop = onNodeWithTag("meta").getBoundsInRoot().centerY - onNodeWithTag("row").getBoundsInRoot().centerY
            assertTrue(abs((drop - 1.dp).value) <= 0.5f, "meta 1dp below the row's centre, was $drop")
        }

    @Test
    fun outsideARowTheMetaDoesNotMove() =
        runComposeUiTest {
            setContent {
                RaftTheme {
                    RaftSidebarItemMeta("12", Modifier.testTag("meta"))
                }
            }
            assertTrue(onNodeWithTag("meta").getBoundsInRoot().top == 0.dp)
        }
}
