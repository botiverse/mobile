package build.raft.designsystem.tokens

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Non-colour raft-ui tokens (styles.css, unchanged 0.7.1 -> 0.8.0), ported from compose/shared RaftDesignTokens.kt
// (already aligned to raft-ui 0.6/0.7). CSS px map 1:1 to dp. Colours are generated:
// see RaftUiColorTokens.g.kt and tools/design-tokens.

/** raft-ui `--radius-*` (styles.css): pixels are hard, containers are soft. */
object RaftRadius {
    val None = 0.dp

    /** Spinner pixels (`rounded-[1px]`). */
    val Pixel = 1.dp
    val Xs = 2.dp

    /** Avatars, channel tiles, checkboxes, counts, inline marks. */
    val Sticker = RaftUiDimensionTokens.Compact.radiusSticker

    /** 22px tags and status chips. */
    val Chip = RaftUiDimensionTokens.Compact.radiusChip

    /** Buttons, fields, rows, menu items. */
    val Control = RaftUiDimensionTokens.Compact.radiusControl

    /** Cards, menus, composer, banners. */
    val Container = RaftUiDimensionTokens.Compact.radiusContainer

    /** Dialogs and sheet tops. */
    val Dialog = RaftUiDimensionTokens.Compact.radiusDialog
}

/**
 * raft-ui stroke widths (raft-design Shape): 1px for lines (`line-hairline`, `line-seam`;
 * they differ by colour), 1.5px for `line-strong`, the ink edge of controls and stickers.
 * [Field] is the 1px `line-field` frame of text fields, selects, option cards and the
 * composer (raft-ui 0.10.0 dropped it from 1.5px, on the phone too).
 * [Strong] is not a line width: it is the 2px edge of the presence light on a 99px avatar
 * and the 2px quote bar.
 */
object RaftStroke {
    val Hairline = 1.dp
    val Control = 1.5.dp
    /**
     * The ink edge of a labeled sticker under 24dp tall: a solid Badge (counts, "Updated",
     * "Mentions you"), the @ marker, an unread count, a small coloured tag. Buttons, avatars and
     * their corner badges, status squares and dots, and anything 24dp or taller keep [Control].
     * Ahead of raft-ui (Kirby 9c4dcedf): drop this note once raft-ui ships the same.
     */
    val StickerLabel = Hairline
    // raft-ui 0.18: inputs, selects and textareas share the control stroke again.
    val Field = 1.5.dp
    val Strong = 2.dp
}

/**
 * raft-ui 0.60 menu metrics (dropdown-menu.tsx, context-menu.tsx; a Select or Combobox list
 * shares the option axis). Every popup menu in the app reads these, so a change on the web
 * lands here once.
 * - [Padding]: the popup's inset round its rows (`p-1`).
 * - [SeparatorInset]: the space above and below a separator (`my-1`); the rule bleeds
 *   through [Padding] to both edges (`-mx-1`).
 * - [OptionHeight]: one line of an item (`min-h-option`, 36px); the text keeps the same
 *   space above and below (`py-option-inset`).
 * - [ItemPaddingHorizontal] / [ItemGap]: an item's sides and the room between its icon,
 *   label and trailing marks (`px-2.5`, `gap-2.5`).
 * - [ItemRadius] / [Radius]: an item's highlight (`rounded-chip`) and the popup's corners
 *   (`rounded-container`).
 * - [LabelPaddingTop] / [LabelPaddingBottom]: a group label (`px-2.5 pt-2 pb-1`).
 */
object RaftMenuMetrics {
    val Padding = 4.dp
    val SeparatorInset = 4.dp
    /** `option.height` with a finger; a menu reads the context's ([build.raft.designsystem.theme.RaftTheme.sizes]). */
    val OptionHeight = RaftUiComponentTokens.Touch.optionHeight
    val ItemPaddingHorizontal = 10.dp
    val ItemGap = 10.dp
    val IconSize = 16.dp
    val ItemRadius = RaftRadius.Chip
    val Radius = RaftRadius.Container
    val MinWidth = 240.dp
    val LabelPaddingTop = 8.dp
    val LabelPaddingBottom = 4.dp

    /** From the trigger to the popup (`sideOffset ?? 6`). */
    val SideOffset = 6.dp
}

object RaftSpacing {
    val Xxs = 2.dp
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 16.dp
    val Lg = 24.dp
    val Xl = 32.dp
}

/**
 * raft-ui 0.37 fade lengths (`--fade-*`): content that runs on past an edge fades out with a
 * mask over [Edge] at the edge of a scrolling strip (tabs), or over [Content] where content is
 * cut off (a fold). A mask, not a colour gradient, so the fade works on any surface.
 */
object RaftFade {
    val Edge = RaftUiDimensionTokens.Compact.fadeEdge
    val Content = RaftUiDimensionTokens.Compact.fadeContent
}

/**
 * raft-ui 0.37 `--opacity-dimmed`: deleted, offline and pending items, and busy controls, at
 * 60%. (A drag origin stays 40%; the app has no drag.)
 */
object RaftOpacity {
    // A const for const callers; RaftOpacityTokenTest holds it to `opacity.dimmed`.
    const val Dimmed = 0.6f
}

object RaftSize {
    val MinTouchTarget = 48.dp
    val IconButton = 44.dp
    val HeaderIcon = 36.dp

    /**
     * raft panel heads are 56px (48px under 600px window height). This is the touch head; the
     * heads read [build.raft.designsystem.theme.RaftControlMetrics.headHeight], 44 under a mouse
     * or trackpad (sizing v12, raft-ui 0.65 desktop density).
     */
    val PageHeaderHeight = RaftUiComponentTokens.Touch.headerHeight
    /** raft-ui MobileNav bar with its least bottom padding, without a safe-area inset. */
    val BottomBarHeight = RaftUiComponentTokens.Touch.mobileNavHeight + RaftUiComponentTokens.Touch.mobileNavInsetBottomMin

    /** A status light beside text (raft-ui `Status md`, 10px since raft-design #722). */
    val StatusPixel = 10.dp
}

/** One CSS `box-shadow` layer: `x y blur spread color`. */
@Immutable
data class RaftShadowLayer(
    val offsetX: Dp,
    val offsetY: Dp,
    val blur: Dp,
    val spread: Dp,
    val color: Color,
)

/**
 * raft-ui elevation (foundation.css): controls never cast a shadow; stickers keep one
 * hard 4px offset and only overlays float.
 */
object RaftElevation {
    /** `--elevation-sticker`: `4px 4px 0` in `--ink` (light) / black (dark). */
    fun sticker(dark: Boolean): RaftShadowLayer =
        RaftShadowLayer(
            offsetX = 4.dp,
            offsetY = 4.dp,
            blur = 0.dp,
            spread = 0.dp,
            color = if (dark) RaftUiPalette.black else RaftUiThemeColors.RaftLight.ink,
        )

    /**
     * `--elevation-float`, bottom layer first as CSS paints it.
     * Light: `0 1px 0 ink/0.039, 0 12px 32px -12px ink/0.322`.
     * Dark: `0 0 0 1px ink/0.078, 0 16px 40px -12px black/0.8`.
     */
    fun float(dark: Boolean): List<RaftShadowLayer> =
        if (dark) {
            val ink = RaftUiThemeColors.RaftDark.ink
            listOf(
                RaftShadowLayer(0.dp, 0.dp, 0.dp, 1.dp, ink.copy(alpha = 0.078f)),
                RaftShadowLayer(0.dp, 16.dp, 40.dp, (-12).dp, RaftUiPalette.black.copy(alpha = 0.8f)),
            )
        } else {
            val ink = RaftUiThemeColors.RaftLight.ink
            listOf(
                RaftShadowLayer(0.dp, 1.dp, 0.dp, 0.dp, ink.copy(alpha = 0.039f)),
                RaftShadowLayer(0.dp, 12.dp, 32.dp, (-12).dp, ink.copy(alpha = 0.322f)),
            )
        }
}
