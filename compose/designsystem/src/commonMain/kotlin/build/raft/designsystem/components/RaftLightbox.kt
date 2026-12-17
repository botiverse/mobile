package build.raft.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.tokens.RaftRadius

/** raft-ui `LightboxNavigationButton` `direction`. */
enum class RaftLightboxDirection { Previous, Next }

/** raft-ui Lightbox metrics the app's image lightbox lays out with. */
object RaftLightboxDefaults {
    /** `LightboxNavigationButton`: 44dp at every input (`size-11`), with a 22dp icon (`size-5.5`). */
    val NavigationButtonSize: Dp = 44.dp

    /** `left-8` / `right-8`: previous and next sit 32dp in from the stage's start and end. */
    val NavigationButtonInset: Dp = 32.dp

    /** `LightboxMedia` `max-h-[80vh]`: the media is at most this share of the window's height. */
    const val MediaMaxHeightFraction: Float = 0.8f

    /** `LightboxMedia` `max-w-[86vw]`: the media is at most this share of the window's width. */
    const val MediaMaxWidthFraction: Float = 0.86f
}

/**
 * raft-ui `LightboxNavigationButton`: previous ([RaftLightboxDirection.Previous], `chevron-left`)
 * or next (`chevron-right`) over a lightbox's stage. An outline icon button (`line-strong` edge on
 * `layer-card`, `overlay-medium` on hover and press) of [RaftLightboxDefaults.NavigationButtonSize]
 * at control radius, at every input, not the control height. Place it centred on the stage,
 * [RaftLightboxDefaults.NavigationButtonInset] from its edge. At the first or last item it stays
 * where it is, disabled ([enabled] = false: the disabled button look), rather than disappearing,
 * so the other arrow doesn't move. [label] names it ("Previous image") and is its tooltip.
 */
@Composable
fun RaftLightboxNavigationButton(
    direction: RaftLightboxDirection,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    RaftSizedIconButton(
        onClick = onClick,
        tooltip = label,
        box = RaftLightboxDefaults.NavigationButtonSize,
        glyph = 22.dp,
        modifier = modifier.raftDefaultSlot("lightbox-navigation-button"),
        variant = RaftButtonVariant.Default,
        enabled = enabled,
        cornerRadius = RaftRadius.Control,
    ) {
        RaftGlyphIcon(
            if (direction == RaftLightboxDirection.Previous) RaftGlyph.ChevronLeft else RaftGlyph.ChevronRight,
            size = 22.dp,
        )
    }
}
