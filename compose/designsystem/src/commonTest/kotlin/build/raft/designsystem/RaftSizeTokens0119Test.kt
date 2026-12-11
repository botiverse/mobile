package build.raft.designsystem

import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSearchRowDefaults
import build.raft.designsystem.components.raftBadgeLook
import build.raft.designsystem.components.raftButtonMetrics
import build.raft.designsystem.components.raftListRowMinHeight
import build.raft.designsystem.components.raftListRowPaddingY
import build.raft.designsystem.theme.RaftControlMetrics
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftUiComponentTokens
import build.raft.designsystem.tokens.RaftUiThemeColors
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Verifies the three raft-ui 0.117.0..0.119.1 size-token groups (#proj-mobile:#620,
 * raft-design #1658, Jasper #proj-raft-ui:#293 msg=7f62a910):
 * 1. `control-height-compact` (22 touch / 20 desktop) & `control-radius-compact` (6 / 4) for
 *    chips, tags, soft/outline badges, and compact buttons.
 * 2. `ListRow` Default: 56dp min height by touch, no floor (0dp) with a mouse, 8dp top/bottom inset
 *    on every pointer.
 * 3. `Tasks` toolbar tokens: 32dp segments, 8dp air (49dp 1-line, 89dp 2-line with 1dp seam).
 */
class RaftSizeTokens0119Test {
    @Test
    fun compactControlHeightAndRadiusMatchTokensAcrossContexts() {
        assertEquals(22.dp, RaftUiComponentTokens.Touch.controlHeightCompact)
        assertEquals(6.dp, RaftUiComponentTokens.Touch.controlRadiusCompact)
        assertEquals(22.dp, RaftUiComponentTokens.WideTouch.controlHeightCompact)
        assertEquals(6.dp, RaftUiComponentTokens.WideTouch.controlRadiusCompact)
        assertEquals(20.dp, RaftUiComponentTokens.Desktop.controlHeightCompact)
        assertEquals(4.dp, RaftUiComponentTokens.Desktop.controlRadiusCompact)

        assertEquals(22.dp, RaftControlMetrics.Mobile.compactHeight)
        assertEquals(6.dp, RaftControlMetrics.Mobile.compactRadius)
        assertEquals(20.dp, RaftControlMetrics.Desktop.compactHeight)
        assertEquals(4.dp, RaftControlMetrics.Desktop.compactRadius)

        val colors = RaftUiThemeColors.RaftLight
        for (appearance in listOf(RaftBadgeAppearance.Soft, RaftBadgeAppearance.Outline)) {
            val touch = raftBadgeLook(appearance, RaftBadgeVariant.Default, enabled = true, colors = colors, controls = RaftControlMetrics.Mobile)
            assertEquals(22.dp, touch.height, "$appearance touch height")
            assertEquals(6.dp, touch.radius, "$appearance touch radius")

            val desktop = raftBadgeLook(appearance, RaftBadgeVariant.Default, enabled = true, colors = colors, controls = RaftControlMetrics.Desktop)
            assertEquals(20.dp, desktop.height, "$appearance desktop height")
            assertEquals(4.dp, desktop.radius, "$appearance desktop radius")
        }

        val solidTouch = raftBadgeLook(RaftBadgeAppearance.Solid, RaftBadgeVariant.Accent, enabled = true, colors = colors, controls = RaftControlMetrics.Mobile)
        assertEquals(20.dp, solidTouch.height)
        assertEquals(RaftRadius.Sticker, solidTouch.radius)

        assertEquals(22.dp, raftButtonMetrics(RaftButtonSize.Compact, RaftButtonVariant.Default, RaftControlMetrics.Mobile).height)
        assertEquals(20.dp, raftButtonMetrics(RaftButtonSize.Compact, RaftButtonVariant.Default, RaftControlMetrics.Desktop).height)
    }

    @Test
    fun listRowDefaultUsesSharedTokensOnTouchAndMouse() {
        assertEquals(56.dp, raftListRowMinHeight(RaftListRowVariant.Default, attached = false, interactive = true, controlHeight = 44.dp, pointer = RaftPointerInput.Touch))
        assertEquals(0.dp, raftListRowMinHeight(RaftListRowVariant.Default, attached = false, interactive = true, controlHeight = 34.dp, pointer = RaftPointerInput.Fine))
        assertEquals(8.dp, raftListRowPaddingY(RaftListRowVariant.Default, pointer = RaftPointerInput.Touch))
        assertEquals(8.dp, raftListRowPaddingY(RaftListRowVariant.Default, pointer = RaftPointerInput.Fine))
        // Plain rows keep 12dp vertical padding.
        assertEquals(12.dp, raftListRowPaddingY(RaftListRowVariant.Plain, pointer = RaftPointerInput.Fine))

        // SearchEntity shares the same `list-row` density tokens (56dp touch, 0dp mouse, 8dp inset).
        assertEquals(56.dp, RaftSearchRowDefaults.minHeight(RaftPointerInput.Touch))
        assertEquals(0.dp, RaftSearchRowDefaults.minHeight(RaftPointerInput.Fine))
        assertEquals(8.dp, RaftSearchRowDefaults.paddingVertical(RaftPointerInput.Touch))
        assertEquals(8.dp, RaftSearchRowDefaults.paddingVertical(RaftPointerInput.Fine))
    }

    @Test
    fun tasksToolbarTokensYield49DpOneLineAnd89DpTwoLinesOnTouch() {
        val touch = RaftUiComponentTokens.Touch
        assertEquals(32.dp, touch.controlHeightSmall)
        assertEquals(8.dp, touch.listToolbarAir)
        assertEquals(49.dp, touch.listToolbarHeight)
        val oneLine = touch.listToolbarAir * 2 + touch.controlHeightSmall + 1.dp
        val twoLines = touch.listToolbarAir * 2 + touch.controlHeightSmall * 2 + touch.listToolbarAir + 1.dp
        assertEquals(49.dp, oneLine)
        assertEquals(89.dp, twoLines)
    }
}
