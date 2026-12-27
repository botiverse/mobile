package build.raft.designsystem.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.LocalRaftMisuse
import build.raft.designsystem.theme.RaftControlMetrics
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.RaftTypography
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiComponentTokens
import build.raft.designsystem.tokens.RaftUiPalette
import build.raft.designsystem.tokens.RaftUiThemeColors

/**
 * raft-ui Button `variant`, as the Button doc names them. raft-ui's other names render
 * the same and are not repeated here: `accent` is [Primary]; `outline`, `information`,
 * `muted` and `success` are [Default]. `danger-secondary` / `danger-outline` (red text on
 * an outline) are left out: the doc forbids them.
 */
enum class RaftButtonVariant {
    /** The one action the screen exists for: a pink (`attention-400`) sticker. */
    Primary,

    /** Every other action: an ink (`line-strong`) border on `layer-card`. */
    Default,

    /** Cancel and minor actions inside a surface that draws its own edge: no frame. */
    Ghost,

    /** Interrupts but can be undone (Stop, Leave, Reset): an orange sticker. */
    Warning,

    /** Cannot be undone, on the confirm button of a confirmation dialog: a red sticker. */
    Danger,

    /** Frameless, on the yellow frame (rail, top bar): `foreground-on-frame` ink. */
    OnFrame,
}

/** raft-ui Button text sizes (`xs` / `sm` are old names of [Md]). */
enum class RaftButtonSize {
    /** 32dp: actions in list rows, cards, banners, toolbars and panel headers. */
    Md,

    /** `--control-height`, 44dp (34dp on a desktop): dialog and sheet footers, form submit buttons. */
    Lg,

    /** `--control-height-cta`, 52dp (40dp on a desktop): only the full-width pink button of a sign-in, sign-up or setup form. */
    Xl,

    /**
     * raft-ui 0.115.1 `compact`: `--control-height-compact`, 22dp (20dp under a fine pointer), as
     * tall as the status chip beside it; `text-caption` bold, 8dp padding, 14dp icons 6dp from the
     * label, `radius-chip` (`radius-sticker` under a fine pointer). Its touch target still reaches
     * 44dp without changing its layout. Only for an action on a dense status line (the line under
     * an agent's name, the line under a row): Retry after an agent's status chip, Recheck, a
     * question card's Undo. raft-design button.md › Status-line actions (#triage:01ad51b6); the
     * size follows the line, never the label beside it. A row or a dialog with room keeps [Md].
     */
    Compact,
}

/**
 * raft-ui Button icon sizes: `icon-sm` (the row action, raft-ui 0.103), `icon-md` and `icon-lg`,
 * plus [Xs], the inline size raft-ui draws inside a component rather than as a Button.
 */
enum class RaftIconButtonSize(internal val box: Dp, internal val glyph: Dp) {
    /**
     * 24dp with a 16dp icon at `radius-chip`: an action inline in a row or a card, such as the
     * message attachment card's action (raft-ui `size-6 rounded-chip`, `before:-inset-1`) or a
     * banner's close. Its touch target widens to 44dp and its pointer target to 28dp, neither
     * changing its layout; keep the space round it free.
     */
    Xs(24.dp, 16.dp),

    /**
     * raft-ui `icon-sm` (0.103): the row action, `--row-action-size` (28dp on every platform) with
     * a 16dp icon at `radius-chip`. A comment header's More, a list row's or a card's single
     * trailing action, a corner action over content such as a code block's Copy. Its touch target
     * widens to 44dp without changing its layout.
     */
    Sm(RaftUiComponentTokens.Touch.rowActionSize, 16.dp),

    /**
     * 32dp with an 18dp icon (36dp / 20dp on the frame). Under a fine pointer it takes the shared
     * row height ([RaftControlMetrics.rowHeight], 34) and, on the frame, the top bar's 32dp item
     * (sizing v12, raft-ui 0.65 desktop density).
     */
    Md(32.dp, 18.dp),

    /**
     * `--control-height` with a `--control-icon-size` icon: 44dp / 22dp (34dp / 18dp on a
     * mouse or trackpad, [RaftControlMetrics]); a phone top bar, next to an input. [box] and [glyph] are
     * the mobile values; components read [boxIn] / [glyphIn].
     */
    Lg(44.dp, 22.dp),

    /**
     * A row's trailing action revealed on hover, such as an Activity row's Mark as Done (web
     * InboxRowDone: `icon-md` with `md:pointer-fine:size-(--bar-button-size)
     * md:pointer-fine:rounded-(--bar-button-radius)`): [Md]'s 32dp with an 18dp icon by touch;
     * under a fine pointer the 28dp bar button ([RaftControlMetrics.barButtonSize]) at
     * `--bar-button-radius` (6), keeping the 18dp icon.
     */
    Row(32.dp, 18.dp),
    ;

    /** The inline sizes ([Xs], [Sm]) round at `radius-chip`, not `radius-control`. */
    internal val inline: Boolean get() = box < Md.box

    /**
     * The box under [controls]: [Lg] follows `--control-height`, or is the bar button in a head
     * or a bar ([bar], [LocalRaftBarButtons]); [Md] takes the row height under a fine pointer.
     */
    internal fun boxIn(controls: RaftControlMetrics, bar: Boolean = false): Dp =
        when (this) {
            Lg -> if (bar) controls.barButtonSize else controls.height
            Md -> controls.rowHeight ?: box
            // The fine-pointer metrics are the ones with a shared row height.
            Row -> if (controls.rowHeight != null) controls.barButtonSize else box
            else -> box
        }

    /** The icon under [controls]: [Lg] follows `--control-icon-size`, or the bar button's glyph in a bar. */
    internal fun glyphIn(controls: RaftControlMetrics, bar: Boolean = false): Dp =
        if (this == Lg) (if (bar) controls.barIconSize else controls.iconSize) else glyph

    /**
     * The corners under [controls]: [Lg] takes `--control-radius` ([RaftControlMetrics.controlRadius]),
     * or `--bar-button-radius` ([RaftControlMetrics.barButtonRadius]) as a bar button; null keeps
     * the default.
     */
    internal fun radiusIn(controls: RaftControlMetrics, bar: Boolean): Dp? =
        when {
            this == Lg -> if (bar) controls.barButtonRadius else controls.controlRadius
            this == Row && controls.rowHeight != null -> controls.barButtonRadius
            else -> null
        }
}

/**
 * The outline of a [RaftIconButton]. Both keep the size's box, icon, variant colours and press
 * overlay; only the corners change, and the press, the focus ring and the die-cut edge follow them.
 *
 * raft-ui's Button has one icon-button shape; [Circle] is mobile's, for a control that stands on
 * its own rather than in a row of tools (Material 3's and iOS's round icon buttons).
 */
enum class RaftIconButtonShape {
    /**
     * The size's own radius (`radius-control`, `radius-chip` at [RaftIconButtonSize.Xs] /
     * [RaftIconButtonSize.Sm], the bar button's radius in a head): toolbars, top bars, a row's or
     * a card's action, a tool next to an input. The default.
     */
    Rounded,

    /**
     * A circle the size of the box: a button floating over content (a jump-to-latest over the
     * message list, a corner action over an image), a media control (play, pause, replay), and a
     * composer's primary voice or send action.
     */
    Circle,
}

/**
 * True inside a head or a bar (a page's top bar, a panel's head, a dialog sheet's head, a
 * drawer's head): an `icon-lg` icon button there ([RaftIconButton], [RaftIconToggleButton]) is
 * the bar button ([RaftControlMetrics.barButtonSize]), as [RaftBackButton] always is. With a
 * finger that is the same 44dp `icon-lg`; under a fine pointer the 28dp, radius-6 desktop bar
 * button (sizing v12, raft-ui 0.65 desktop density). Head components provide it; a caller that
 * draws its own head provides it round the head's row.
 */
val LocalRaftBarButtons = staticCompositionLocalOf { false }

/** Resolved colours of one variant x state (raft-ui button.tsx). */
internal data class RaftButtonLook(
    val fill: Color,
    val ink: Color,
    /** The 1.5dp border (transparent for frameless variants). */
    val edge: Color,
    /** The die-cut edge outside a sticker (`ring-sticker-edge`): transparent in light. */
    val outerRing: Color,
    /**
     * Laid over [fill] while pressed or hovered (CSS `hover:` / `active:` `press-overlay*`,
     * `bg-fill-pressed`, `bg-fill-frame-pressed`); transparent when disabled.
     */
    val pressOverlay: Color,
)

/**
 * [frameless] is a ghost button at an icon size: disabled, it only greys its icon.
 * An `on-frame` button is always frameless.
 */
internal fun raftButtonLook(
    variant: RaftButtonVariant,
    enabled: Boolean,
    frameless: Boolean,
    colors: RaftUiThemeColors,
): RaftButtonLook {
    fun sticker(fill: Color) =
        RaftButtonLook(
            fill = fill,
            ink = RaftUiPalette.stickerInk,
            edge = RaftUiPalette.stickerInk,
            outerRing = colors.stickerEdge,
            pressOverlay = raftPressOverlayColor(RaftPressSurface.Sticker, colors),
        )
    if (!enabled) {
        val noBox = variant == RaftButtonVariant.OnFrame || (variant == RaftButtonVariant.Ghost && frameless)
        return RaftButtonLook(
            fill = if (noBox) Color.Transparent else colors.fillMuted,
            ink = colors.foregroundDisabled,
            edge = if (noBox) Color.Transparent else colors.lineHairline,
            outerRing = Color.Transparent,
            pressOverlay = Color.Transparent,
        )
    }
    return when (variant) {
        RaftButtonVariant.Primary -> sticker(RaftUiPalette.attention400)
        RaftButtonVariant.Warning -> sticker(RaftUiPalette.warning)
        RaftButtonVariant.Danger -> sticker(RaftUiPalette.danger)
        RaftButtonVariant.Default ->
            RaftButtonLook(
                fill = colors.layerCard,
                ink = colors.foreground,
                edge = colors.lineStrong,
                outerRing = Color.Transparent,
                pressOverlay = raftPressOverlayColor(RaftPressSurface.Paper, colors),
            )
        RaftButtonVariant.Ghost ->
            RaftButtonLook(
                fill = Color.Transparent,
                ink = colors.foreground,
                edge = Color.Transparent,
                outerRing = Color.Transparent,
                pressOverlay = raftPressOverlayColor(RaftPressSurface.Paper, colors),
            )
        RaftButtonVariant.OnFrame ->
            RaftButtonLook(
                fill = Color.Transparent,
                ink = colors.foregroundOnFrame,
                edge = Color.Transparent,
                outerRing = Color.Transparent,
                pressOverlay = raftPressOverlayColor(RaftPressSurface.Frame, colors),
            )
    }
}

/** Text-button metrics of one size (button.tsx `textMd`, `textCompact`, `lg`, `xl`, on-frame compound). */
internal data class RaftButtonMetrics(
    val height: Dp,
    val paddingX: Dp,
    /** Padding on the side of a leading / trailing icon (`has-data-[icon=…]`). */
    val iconSidePaddingX: Dp,
    val iconSize: Dp,
    /** Between the icon and the label (`gap-2`; `gap-1.5` at `compact`). */
    val gap: Dp = 8.dp,
)

internal fun raftButtonMetrics(
    size: RaftButtonSize,
    variant: RaftButtonVariant,
    controls: RaftControlMetrics = RaftControlMetrics.Mobile,
): RaftButtonMetrics =
    when {
        // On the frame the 32dp button is the 36dp frame item: 10dp each side. Under a fine
        // pointer the top bar's item is 32 (sizing v12, raft-ui 0.65 desktop density).
        size == RaftButtonSize.Md && variant == RaftButtonVariant.OnFrame -> RaftButtonMetrics(controls.topBarItemSize, 10.dp, 10.dp, 16.dp)
        // 32dp with a finger; the shared 34dp row height under a fine pointer (sizing v12).
        size == RaftButtonSize.Md -> RaftButtonMetrics(controls.rowHeight ?: 32.dp, 12.dp, 10.dp, 16.dp)
        // `textCompact`: `h-control-compact` (22dp, 20 under a fine pointer), `px-2` on both sides
        // (no tighter icon side), `size-3.5` icons, `gap-1.5`. Every variant, on the frame too.
        size == RaftButtonSize.Compact -> RaftButtonMetrics(controls.compactHeight, 8.dp, 8.dp, 14.dp, gap = 6.dp)
        // `h-control`: 44dp, 34dp on a desktop.
        size == RaftButtonSize.Lg -> RaftButtonMetrics(controls.height, 16.dp, 14.dp, 18.dp)
        // `h-control-cta`: 52dp, 40dp on a desktop. xl centres its content in the full width:
        // no tighter icon side.
        else -> RaftButtonMetrics(controls.ctaHeight, 20.dp, 20.dp, 18.dp)
    }

internal fun raftButtonTextStyle(size: RaftButtonSize, variant: RaftButtonVariant, typography: RaftTypography): TextStyle {
    // raft `text-control` (md: footnote's 13/18 on a phone, 14/22 on a desktop), `text-subhead`
    // (lg, and md on the frame), `text-body` (xl).
    val base =
        when {
            size == RaftButtonSize.Md && variant == RaftButtonVariant.OnFrame -> typography.subhead
            size == RaftButtonSize.Md -> typography.control
            size == RaftButtonSize.Lg -> typography.subhead
            size == RaftButtonSize.Compact -> typography.caption
            else -> typography.body
        }
    return base.copy(fontWeight = FontWeight.Bold)
}

/**
 * The shared box of [RaftButton] and [RaftIconButton]: a 1.5dp border inside the box
 * (transparent on frameless variants, so every variant has the same box), control radius,
 * the sticker's die-cut edge, the press overlay (also on mouse / trackpad hover, as on the
 * web; never a Material ripple), the focus ring outside it all, and [LocalRaftContentColor]
 * set to the ink for the content.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RaftButtonBox(
    look: RaftButtonLook,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    loading: Boolean,
    loadingLabel: String,
    interactionSource: MutableInteractionSource?,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    widenTouchTarget: Boolean = false,
    join: RaftButtonJoin = RaftButtonJoin.None,
    /** Show the press overlay while what the button opens is open (raft-ui `data-popup-open`). */
    open: Boolean = false,
    /** Round at `radius-chip` (an inline icon button) rather than `radius-control`. */
    chipRadius: Boolean = false,
    /**
     * How far the hit area reaches past each edge for every pointer, without changing the
     * layout or the drawing ([raftHitOverhang]).
     */
    hitOverhang: Dp = 0.dp,
    /**
     * Like [hitOverhang], above and below only (added to it): a control floating over something
     * that takes touches itself (a jump pill over the message list), whose touch target must be
     * its own box, since Compose's near-hit ([raftTouchTarget]) loses to a direct hit beneath.
     */
    hitOverhangVertical: Dp = 0.dp,
    /** Corners in place of `radius-control` (`lg`'s `--control-radius`, a bar button's `--bar-button-radius`); null keeps it. */
    cornerRadius: Dp? = null,
    /**
     * Half the box of a round icon button ([RaftIconButtonShape.Circle]): it wins over
     * [chipRadius], [cornerRadius] and an embedded control's chip radius. Null: not round.
     */
    circleRadius: Dp? = null,
    content: @Composable () -> Unit,
) {
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val active = enabled && !loading
    // raft-ui shows the same overlay on `hover:` and `active:`.
    val isPressed = raftIsPressed(source)
    val isHovered = raftIsHovered(source)
    val pressed = active && (isPressed || isHovered || open)
    // Joined parts (a split button): the part under the pointer takes the medium tier and its
    // neighbour the subtle tier (raft-ui states.md § Hover and press).
    val group = LocalRaftJoinedButtons.current
    val neighbourActive =
        when {
            group == null -> false
            join == RaftButtonJoin.End -> group.endActive
            join == RaftButtonJoin.Start -> group.startActive
            else -> false
        }
    if (group != null && join != RaftButtonJoin.None) {
        SideEffect { group.report(join, pressed) }
        DisposableEffect(group, join) { onDispose { group.report(join, false) } }
    }
    val joinedFill =
        when {
            pressed -> look.pressOverlay
            active && neighbourActive -> RaftTheme.colors.fillSubtle
            else -> Color.Transparent
        }
    // `focus-visible:shadow-focus`. raft-ui keeps a loading button focusable but
    // `aria-disabled`: the clickable stays enabled (so focus stays on it when it turns busy),
    // drops the tap while busy, and semantics say disabled, so no click action is offered.
    val isFocused = raftIsFocusVisible(source)
    val focused = enabled && isFocused
    val radius =
        when {
            circleRadius != null -> circleRadius
            chipRadius || LocalRaftEmbeddedControl.current -> RaftRadius.Chip
            else -> cornerRadius ?: RaftRadius.Control
        }
    val shape = join.shape(radius)
    val drawing =
        Modifier
            .raftFocusRing(focused, radius, RaftTheme.colors)
            .raftDieCutEdge(look.outerRing, radius)
            .background(look.fill, shape)
            .then(
                if (join == RaftButtonJoin.None) {
                    Modifier.raftPressOverlay(pressed, look.pressOverlay, radius)
                } else {
                    Modifier.background(joinedFill, shape)
                },
            )
            .then(
                if (join == RaftButtonJoin.Start) {
                    Modifier.raftBorderWithoutStartEdge(RaftStroke.Control, look.edge, radius)
                } else {
                    Modifier.border(RaftStroke.Control, look.edge, shape)
                },
            )
    val hit =
        Modifier
            .semantics { if (loading) disabled() }
            .raftPointerHover(source)
            .then(
                if (widenTouchTarget) {
                    Modifier.raftTouchTarget(
                        enabled && !loading,
                        source,
                        onClick,
                        onLongClick = onLongClick?.let { long -> { if (!loading) long() } },
                        // A control joined on its start edge leaves that side's taps to its neighbour.
                        expandStart = join != RaftButtonJoin.Start,
                    )
                } else {
                    Modifier
                },
            )
            .then(
                if (onLongClick != null) {
                    Modifier
                        .combinedClickable(
                            interactionSource = source,
                            indication = null,
                            enabled = enabled,
                            role = Role.Button,
                            onLongClickLabel = onLongClickLabel,
                            onLongClick = { if (!loading) onLongClick() },
                            onClick = { if (!loading) onClick() },
                        )
                        .raftSecondaryClick(enabled = enabled, onSecondaryClick = { if (!loading) onLongClick() })
                } else {
                    Modifier.clickable(
                        interactionSource = source,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = { if (!loading) onClick() },
                    )
                },
            )
    Box(
        // With an overhang the hit modifiers sit on a node that many dp larger than the drawing,
        // reported to the layout at the drawing's size.
        modifier =
            if (hitOverhang > 0.dp || hitOverhangVertical > 0.dp) {
                val vertical = hitOverhang + hitOverhangVertical
                modifier
                    .raftHitOverhang(hitOverhang, vertical)
                    .then(hit)
                    .padding(horizontal = hitOverhang, vertical = vertical)
                    .then(drawing)
            } else {
                modifier.then(drawing).then(hit)
            },
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalRaftContentColor provides look.ink) {
            // `data-[loading=true]:invisible`: the content keeps the width, the spinner sits on top.
            Box(Modifier.alpha(if (loading) 0f else 1f), contentAlignment = Alignment.Center) { content() }
            if (loading) RaftSpinner(contentDescription = loadingLabel)
        }
    }
}

/**
 * Lays out what follows [overhang] larger on every side than the space it takes (raft-ui's
 * overhanging `::before` / `::after`): the layout and the drawing (after a matching
 * `padding(overhang)`) stay put, and the pointer modifiers between the two get the larger box,
 * which Compose hit-tests past this node's bounds. Unlike [raftTouchTarget] it works for a mouse.
 */
internal fun Modifier.raftHitOverhang(overhang: Dp): Modifier = raftHitOverhang(overhang, overhang)

/** [raftHitOverhang] with its own reach to the sides ([horizontal]) and above and below ([vertical]). */
internal fun Modifier.raftHitOverhang(horizontal: Dp, vertical: Dp): Modifier =
    layout { measurable, constraints ->
        val x = horizontal.roundToPx()
        val y = vertical.roundToPx()
        val placeable = measurable.measure(constraints.offset(2 * x, 2 * y))
        layout((placeable.width - 2 * x).coerceAtLeast(0), (placeable.height - 2 * y).coerceAtLeast(0)) {
            placeable.place(-x, -y)
        }
    }

/**
 * The two parts of a split button ([RaftButtonJoin.End] then [RaftButtonJoin.Start]),
 * provided by their group through [LocalRaftJoinedButtons]: each part reports whether it is
 * hovered, pressed or open, so the other lays `fill-subtle` meanwhile.
 */
@Stable
internal class RaftJoinedButtons {
    /** The [RaftButtonJoin.End] part (the main action, first). */
    var startActive by mutableStateOf(false)
        private set

    /** The [RaftButtonJoin.Start] part (the one joined to its end). */
    var endActive by mutableStateOf(false)
        private set

    fun report(join: RaftButtonJoin, active: Boolean) {
        when (join) {
            RaftButtonJoin.End -> if (startActive != active) startActive = active
            RaftButtonJoin.Start -> if (endActive != active) endActive = active
            RaftButtonJoin.None -> Unit
        }
    }
}

/** The split button the [RaftButtonBox]es under it belong to; null outside one. */
internal val LocalRaftJoinedButtons = staticCompositionLocalOf<RaftJoinedButtons?> { null }

/**
 * Which edge a button shares with a neighbour (raft-ui split buttons such as
 * MessageListJumpPillGroup): [End] squares the end corners (`rounded-e-none`), [Start] squares
 * the start corners and draws no start edge (`rounded-s-none border-s-0`), so the two read as
 * one control split by the first one's edge.
 */
internal enum class RaftButtonJoin {
    None,
    End,
    Start,
}

internal fun RaftButtonJoin.shape(r: Dp = RaftRadius.Control): Shape =
    when (this) {
        RaftButtonJoin.None -> RoundedCornerShape(r)
        RaftButtonJoin.End -> RoundedCornerShape(topStart = r, bottomStart = r, topEnd = 0.dp, bottomEnd = 0.dp)
        RaftButtonJoin.Start -> RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = r, bottomEnd = r)
    }

/** Whether the buttons here sit inside another component's frame ([RaftEmbeddedControls]). */
internal val LocalRaftEmbeddedControl = staticCompositionLocalOf { false }

/**
 * raft-design Shape > Inside a frame: the buttons in [content] are embedded in another
 * component's frame (the end buttons of a field, the composer's buttons and its send
 * button, the corner action of a card or of media) and wear `radius-chip` instead of
 * `radius-control`, so one kind of small button has one corner wherever it sits. The frame
 * keeps its own radius; place the buttons 6dp inside its outer edge and 6dp apart.
 */
@Composable
fun RaftEmbeddedControls(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalRaftEmbeddedControl provides true, content = content)
}

/**
 * The [width] border of a [RaftButtonJoin.Start] button: top, end and bottom, inside the box,
 * with [radius] on the end corners and none on the start side (`border-s-0`).
 */
internal fun Modifier.raftBorderWithoutStartEdge(width: Dp, color: Color, radius: Dp): Modifier =
    drawBehind {
        val stroke = width.toPx()
        val half = stroke / 2f
        val corner = CornerRadius((radius.toPx() - half).coerceAtLeast(0f))
        val ltr = layoutDirection == LayoutDirection.Ltr
        // The start side runs a stroke past the box, so the clip below removes that edge.
        val left = if (ltr) -stroke else half
        val right = if (ltr) size.width - half else size.width + stroke
        val rect =
            RoundRect(
                left = left,
                top = half,
                right = right,
                bottom = size.height - half,
                topLeftCornerRadius = if (ltr) CornerRadius.Zero else corner,
                topRightCornerRadius = if (ltr) corner else CornerRadius.Zero,
                bottomRightCornerRadius = if (ltr) corner else CornerRadius.Zero,
                bottomLeftCornerRadius = if (ltr) CornerRadius.Zero else corner,
            )
        clipRect { drawPath(Path().apply { addRoundRect(rect) }, color, style = Stroke(stroke)) }
    }

/**
 * True inside buttons stacked full width (raft-ui `data-stacked`): a dialog footer whose row
 * didn't fit ([RaftDialogSurface]) and a sheet's actions. A ghost text [RaftButton] there takes
 * the ink frame of `default`; ghost icon buttons stay frameless.
 */
val LocalRaftButtonsStacked = staticCompositionLocalOf { false }

/**
 * raft-ui 0.8.0 Button. Its colour says what kind of action it is ([RaftButtonVariant]),
 * its size where it sits ([RaftButtonSize]). Every button is flat: the ink border or the
 * sticker marks it as a control, never a shadow.
 *
 * - Box: 1.5dp border, `radius-control`, Space Grotesk bold, one line. `md` 32dp tall,
 *   12dp padding (10dp on an icon's side), 13/18 text, 16dp icons; `lg` 44dp, 16dp
 *   (14dp), 15/20, 18dp icons; `xl` 52dp, 20dp, 16/24, 18dp icons; gap 8dp; `compact`
 *   ([RaftButtonSize.Compact], raft-ui 0.115.1) 22dp (20 under a fine pointer), 8dp, caption
 *   12/16, 14dp icons, gap 6dp, `radius-chip`, for an action on a dense status line only. Under
 *   [build.raft.designsystem.theme.RaftScale.Wide] `md` text is 14/22 (raft-ui
 *   `text-control`); with a mouse or trackpad in use
 *   ([build.raft.designsystem.theme.RaftPointerInput.Fine]) `lg` is 34dp and `xl` 40dp
 *   (`h-control`, `h-control-cta`).
 * - Stickers ([RaftButtonVariant.Primary], `Warning`, `Danger`): `sticker-ink` border and
 *   type, plus a 1.5dp `sticker-edge` ring outside (the die-cut edge in dark).
 * - Pressed, and hovered by a mouse or trackpad: one overlay over the resting fill
 *   (`sticker-pressed` on a sticker, `fill-pressed` on paper and ghost,
 *   `fill-frame-pressed` on the frame), inside the button's radius. No ripple.
 * - Focus (keyboard only): the focus ring outside the box, under a sticker's die-cut edge.
 * - Disabled: `fill-muted`, `line-hairline` border, `foreground-disabled` type, no die-cut
 *   edge (a disabled button is no longer a sticker). An `OnFrame` button only greys its type.
 * - Busy ([loading]): the content is hidden (keeping the width) under a pixel
 *   [RaftSpinner] named [loadingLabel]; the button keeps its colour (Button > States), also
 *   when the caller disables it while busy (`enabled = !submitting`, raft-design #1389),
 *   stays focusable (keyboard focus doesn't jump away when it turns busy) and ignores taps;
 *   semantics mark it disabled. Write the label as what is happening ("Creating…").
 *
 * The label stays on one line unless [wrapLabel] is set. When the button is given less width than
 * it needs (a long label in a narrow card), the label ends in an ellipsis; its semantics keep the
 * full text, and a caller showing runtime labels puts the full label in a [RaftTooltip] round the
 * button. With [wrapLabel] the label wraps instead and the button grows taller.
 * [trailingText] is a word after the label in the label's ink at regular weight (an external
 * link's domain), kept whole while the label gives way.
 *
 * [leadingIcon] / [trailingIcon] are drawn in an icon-size box with
 * [LocalRaftContentColor] set to the button ink. The box is exactly 32 / 44 / 52dp: raft-ui
 * widens a 32dp button's hit area to 44dp with an overhanging `::after`; here the caller
 * leaves room around it (Compose foundation has no layout-free hit-area expansion).
 */
@Composable
fun RaftButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: RaftButtonVariant = RaftButtonVariant.Default,
    size: RaftButtonSize = RaftButtonSize.Md,
    enabled: Boolean = true,
    loading: Boolean = false,
    loadingLabel: String = LocalRaftStrings.current.loading,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    trailingText: String? = null,
    /**
     * Touches up to 44dp round the button count (raft-ui `after:` hit inset), with no change to
     * layout. A button shorter than 44dp (`md`, the frame's 36) widens whatever this says; true
     * also widens a desktop-sized one.
     */
    widenTouchTarget: Boolean = false,
    /**
     * The label wraps and shows in full (taller than [RaftButtonSize]'s height when it needs the
     * lines; a question card's option, at most 40 characters) instead of ending in an ellipsis.
     * Icons stay on the first line, centred on it. Not supported together with [trailingText].
     */
    wrapLabel: Boolean = false,
) {
    require(!(wrapLabel && trailingText != null)) { "wrapLabel does not support trailingText" }
    // raft-ui 0.23 (#727): stacked full width (a dialog footer that didn't fit, a sheet's
    // actions), a ghost text button takes the ink frame of `default`, so it reads as a button.
    val look =
        raftButtonLook(
            if (variant == RaftButtonVariant.Ghost && LocalRaftButtonsStacked.current) RaftButtonVariant.Default else variant,
            // raft-ui Button (raft-design #1389): a loading button keeps its colours even when
            // the caller also disables it while the request runs; only the tap is ignored.
            enabled || loading,
            frameless = false,
            colors = RaftTheme.colors,
        )
    val controls = RaftTheme.controls
    val metrics = raftButtonMetrics(size, variant, controls)
    val textStyle = raftButtonTextStyle(size, variant, RaftTheme.typography)
    // A wrapping label keeps the one-line look: the same distance above and below as a
    // `metrics.height` button centres its one line, and its icons centred on the first line.
    val lineHeight = raftLineHeightDp(textStyle.lineHeight, textStyle.fontSize, LocalDensity.current)
    val wrapVerticalPadding = ((metrics.height - lineHeight) / 2 - RaftStroke.Control).coerceAtLeast(0.dp)
    val wrapIconTop = ((lineHeight - metrics.iconSize) / 2).coerceAtLeast(0.dp)
    // CSS padding sits inside the 1.5dp border.
    val start = (if (leadingIcon != null) metrics.iconSidePaddingX else metrics.paddingX) + RaftStroke.Control
    val end = (if (trailingIcon != null) metrics.iconSidePaddingX else metrics.paddingX) + RaftStroke.Control
    RaftButtonBox(
        look = look,
        onClick = onClick,
        modifier =
            modifier
                .raftSlot("button")
                .then(if (wrapLabel) Modifier.heightIn(min = metrics.height) else Modifier.height(metrics.height))
                // raft-ui 0.116.0 `--label-inset` (ghost `xs`/`sm`/`md`): its label's distance from the
                // edge, inside the 1.5dp border, 12dp (10 with a leading icon). A stacked
                // RaftPanelNotice pulls it out by that much so the label starts with the text.
                .then(
                    if (variant == RaftButtonVariant.Ghost && size == RaftButtonSize.Md && !LocalRaftButtonsStacked.current) {
                        Modifier.raftLeadInset(if (leadingIcon != null) metrics.iconSidePaddingX else metrics.paddingX)
                    } else {
                        Modifier
                    },
                ),
        enabled = enabled,
        loading = loading,
        loadingLabel = loadingLabel,
        interactionSource = interactionSource,
        // A button under 44dp (md 32, the frame's 36) always takes touches up to 44 (#proj-mobile:#547).
        widenTouchTarget = widenTouchTarget || metrics.height < RaftTouchTargetSize,
        // `lg` rounds at `--control-radius` (10, 8 on desktop); `md` and `xl` keep
        // `radius-control`; `compact` rounds at `--control-radius-compact` (6, 4 on desktop;
        // raft-ui 0.117.0, raft-design #1658).
        cornerRadius =
            when (size) {
                RaftButtonSize.Lg -> controls.controlRadius
                RaftButtonSize.Compact -> controls.compactRadius
                else -> null
            },
    ) {
        Row(
            modifier = Modifier.padding(start = start, end = end).then(if (wrapLabel) Modifier.padding(vertical = wrapVerticalPadding) else Modifier),
            horizontalArrangement = Arrangement.spacedBy(metrics.gap, Alignment.CenterHorizontally),
            verticalAlignment = if (wrapLabel) Alignment.Top else Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Box(Modifier.padding(top = if (wrapLabel) wrapIconTop else 0.dp).size(metrics.iconSize), contentAlignment = Alignment.Center) { leadingIcon() }
            }
            if (trailingText != null) {
                // Label, trailing text and icon share one layout, so the icon is always drawn.
                RaftButtonLabel(
                    text = text,
                    trailingText = trailingText,
                    style = textStyle,
                    ink = look.ink,
                    trailingIcon = trailingIcon?.let { icon -> { Box(Modifier.size(metrics.iconSize), contentAlignment = Alignment.Center) { icon() } } },
                )
            } else {
                RaftButtonLabel(text = text, trailingText = null, style = textStyle, ink = look.ink, wrap = wrapLabel)
                if (trailingIcon != null) {
                    Box(Modifier.padding(top = if (wrapLabel) wrapIconTop else 0.dp).size(metrics.iconSize), contentAlignment = Alignment.Center) { trailingIcon() }
                }
            }
        }
    }
}

/** The narrowest a label is cut to before a [RaftButton]'s trailing text (a link's domain) is cut too. */
private val RaftButtonLabelMinWidth = 64.dp

/**
 * A button's label on one line (all its lines with [wrap], no trailing text then), ending in an ellipsis when it doesn't fit, then [trailingText]
 * 6dp after it at regular weight, then [trailingIcon] 8dp after that (web link card buttons:
 * label `truncate`, domain, ↗). The icon is always drawn; the trailing text is kept whole while
 * the label gives way; once the label is down to [RaftButtonLabelMinWidth] (or its own width, if
 * shorter) the trailing text ends in an ellipsis too.
 */
@Composable
private fun RaftButtonLabel(
    text: String,
    trailingText: String?,
    style: TextStyle,
    ink: Color,
    trailingIcon: (@Composable () -> Unit)? = null,
    wrap: Boolean = false,
) {
    if (trailingText == null) {
        if (wrap) {
            RaftText(text = text, style = style, color = ink)
        } else {
            RaftText(text = text, style = style, color = ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Layout(
        content = {
            RaftText(text = text, style = style, color = ink, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            RaftText(
                text = trailingText,
                style = style.copy(fontWeight = FontWeight.Normal),
                color = ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            trailingIcon?.invoke()
        },
    ) { measurables, constraints ->
        val gap = 6.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0)
        val icon = measurables.getOrNull(2)?.measure(loose)
        val iconSpace = icon?.let { it.width + 8.dp.roundToPx() } ?: 0
        val trailing =
            if (constraints.hasBoundedWidth) {
                val labelFloor = minOf(measurables[0].maxIntrinsicWidth(constraints.maxHeight), RaftButtonLabelMinWidth.roundToPx())
                measurables[1].measure(loose.copy(maxWidth = (constraints.maxWidth - iconSpace - gap - labelFloor).coerceAtLeast(0)))
            } else {
                measurables[1].measure(loose)
            }
        val labelMax =
            if (constraints.hasBoundedWidth) (constraints.maxWidth - iconSpace - trailing.width - gap).coerceAtLeast(0) else Constraints.Infinity
        val label = measurables[0].measure(loose.copy(maxWidth = labelMax))
        val width = (label.width + gap + trailing.width + iconSpace).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = maxOf(label.height, trailing.height, icon?.height ?: 0)
        layout(width, height) {
            label.placeRelative(0, (height - label.height) / 2)
            trailing.placeRelative(label.width + gap, (height - trailing.height) / 2)
            icon?.placeRelative(label.width + gap + trailing.width + iconSpace - icon.width, (height - icon.height) / 2)
        }
    }
}

/**
 * raft-ui 0.8.0 Button at an icon size (the doc's IconButton): a square of the same
 * variants as [RaftButton]. `md` is 32dp with an 18dp icon (36dp / 20dp for `OnFrame`),
 * `lg` 44dp with a 22dp icon.
 *
 * A phone top bar uses `variant = Ghost, size = Lg`; a tool alone in content `Default`;
 * Send `Primary`. A disabled ghost or on-frame icon button only greys its icon; the
 * others take the shared disabled look.
 *
 * Pressed (and hovered by a mouse or trackpad) it lays the variant's press overlay inside
 * its radius, as the web does on hover: `fill-pressed` on a ghost or default button,
 * `fill-frame-pressed` on the frame, `sticker-pressed` on a sticker. Disabled, no fill.
 *
 * [tooltip] names the action in Title Case ("Add Reaction"): an icon alone does not say
 * what it does. It is the button's content description for screen readers, and the label
 * of a [RaftTooltip] shown on a long press, or while a mouse hovers (also when disabled, as
 * raft-ui's tooltip on a disabled button). A long press that opens the tooltip does not
 * click. [icon] is drawn in an icon-size box with [LocalRaftContentColor] set to the button
 * ink.
 *
 * - [tooltip] = null shows no tooltip; the button is then named by [contentDescription]
 *   (which defaults to the tooltip). Pass one unless the button sits in a row whose own
 *   label already says what it does (the row merges it); raft-ui's Button doc still asks
 *   for an `aria-label` on every icon-only button.
 * - [onLongClick] is a second action on a long press (named [longClickLabel] for screen
 *   readers). The long press then belongs to the action: the tooltip opens only under a
 *   mouse or trackpad pointer.
 * - [shape] = [RaftIconButtonShape.Circle] draws it round, at the same size and colours (see
 *   [RaftIconButtonShape] for where each shape goes); the press overlay is clipped to the circle,
 *   so a press never shows square corners.
 * - [hitSize] widens its target, for every pointer, to that square around the button without
 *   changing its layout or drawing (raft-ui's overhanging `::after`), such as the 44dp target of
 *   a 32dp action that rests in a list row by touch (raft-ui InboxItem `pointer-coarse:after:-inset-1.5`).
 *   It must sit above what it overhangs, and the space round it must stay free; null keeps the
 *   size's own target.
 */
@Composable
fun RaftIconButton(
    onClick: () -> Unit,
    tooltip: String?,
    modifier: Modifier = Modifier,
    variant: RaftButtonVariant = RaftButtonVariant.Default,
    size: RaftIconButtonSize = RaftIconButtonSize.Md,
    shape: RaftIconButtonShape = RaftIconButtonShape.Rounded,
    enabled: Boolean = true,
    loading: Boolean = false,
    loadingLabel: String = LocalRaftStrings.current.loading,
    interactionSource: MutableInteractionSource? = null,
    contentDescription: String? = tooltip,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    hitSize: Dp? = null,
    icon: @Composable () -> Unit,
) {
    val onFrame = variant == RaftButtonVariant.OnFrame && size == RaftIconButtonSize.Md
    val controls = RaftTheme.controls
    val bar = LocalRaftBarButtons.current
    RaftSizedIconButton(
        onClick = onClick,
        tooltip = tooltip,
        // On the frame: the top bar's item, 36 (34 under a fine pointer).
        box = if (onFrame) controls.topBarItemSize else size.boxIn(controls, bar),
        glyph = if (onFrame) 20.dp else size.glyphIn(controls, bar),
        // raft-ui's `button` slot; a page's own name wins (visual-testing component comparison).
        // A ghost icon button declares raft-ui's `--icon-inset`, its icon box from its edge
        // (7dp in the 32dp `icon-md`, 6 in the 28dp `icon-sm`), which a stacked RaftPanelNotice pulls it
        // out by. The inline [RaftIconButtonSize.Xs] has no web Button size to follow.
        modifier =
            modifier
                .raftDefaultSlot("button")
                .then(
                    if (variant == RaftButtonVariant.Ghost && size != RaftIconButtonSize.Xs) {
                        Modifier.raftLeadInset((size.boxIn(controls, bar) - size.glyphIn(controls, bar)) / 2)
                    } else {
                        Modifier
                    },
                ),
        variant = variant,
        enabled = enabled,
        loading = loading,
        loadingLabel = loadingLabel,
        interactionSource = interactionSource,
        contentDescription = contentDescription,
        onLongClick = onLongClick,
        longClickLabel = longClickLabel,
        chipRadius = size.inline,
        pointerHitSize = hitSize ?: if (size.inline) RaftInlineIconButtonPointerHit else null,
        cornerRadius = size.radiusIn(controls, bar),
        circle = shape == RaftIconButtonShape.Circle,
        icon = icon,
    )
}

/** The least pointer (mouse, trackpad) target of an inline icon button ([RaftIconButtonSize.Xs]). */
private val RaftInlineIconButtonPointerHit = 28.dp

/**
 * raft-ui `PanelToggleAction`: an icon button that switches something on and off, such as the
 * Tasks and Files panels in a conversation's top bar (raft-design `panel.md`, `channel.md`
 * "Tasks and files"). Off it is a ghost icon button; on ([checked]) it is a yellow sticker
 * (`selected` fill, a 1.5dp `sticker-ink` edge and a `sticker-edge` ring) that marks the panel
 * as open, with the sticker press overlay.
 *
 * [tooltip] names what a tap does now, so it changes with [checked] ("Tasks" / "Close Tasks"),
 * and is also its screen-reader name; the on/off state is announced as a toggle. It shows no
 * count. `Lg` (44dp) is the phone top bar size, the tap target raft-ui keeps there.
 */
@Composable
fun RaftIconToggleButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tooltip: String,
    modifier: Modifier = Modifier,
    size: RaftIconButtonSize = RaftIconButtonSize.Lg,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    icon: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val controls = RaftTheme.controls
    val bar = LocalRaftBarButtons.current
    val look =
        if (checked && enabled) {
            RaftButtonLook(
                fill = RaftUiPalette.selected,
                ink = RaftUiPalette.stickerInk,
                edge = RaftUiPalette.stickerInk,
                outerRing = colors.stickerEdge,
                pressOverlay = raftPressOverlayColor(RaftPressSurface.Sticker, colors),
            )
        } else {
            raftButtonLook(RaftButtonVariant.Ghost, enabled, frameless = true, colors = colors)
        }
    val button: @Composable (Modifier) -> Unit = { outer ->
        RaftButtonBox(
            look = look,
            onClick = { onCheckedChange(!checked) },
            modifier =
                outer
                    .size(size.boxIn(controls, bar))
                    .semantics {
                        contentDescription = tooltip
                        toggleableState = ToggleableState(checked)
                    },
            enabled = enabled,
            loading = false,
            loadingLabel = "",
            interactionSource = interactionSource,
            // Under 44dp the touch target widens to 44 (raft-ui's `::after`), layout unchanged (#proj-mobile:#547).
            widenTouchTarget = size.inline || size.boxIn(controls, bar) < RaftTouchTargetSize,
            chipRadius = size.inline,
            cornerRadius = size.radiusIn(controls, bar),
        ) {
            Box(Modifier.size(size.glyphIn(controls, bar)), contentAlignment = Alignment.Center) { icon() }
        }
    }
    RaftTooltip(text = tooltip, modifier = modifier) { button(Modifier) }
}

/**
 * raft-ui `PanelAction`: a panel or top-bar head action that is not a plain icon button, such as
 * a glyph with a count or a label beside it (the thread header's participants, its ⋯). Ghost: no
 * edge, no shadow, transparent at rest; hover and press lay the ghost press overlay inside the
 * control radius, like [RaftIconButton]. The caller sizes it (raft-ui `h-control min-w-control`,
 * `px-2` with a label) and names it for screen readers when its content does not.
 *
 * [open] keeps the press overlay on while what it discloses is open (raft-ui
 * `data-popup-open`), such as the notification bell's popover.
 */
@Composable
fun RaftPanelAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    open: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit,
) {
    RaftButtonBox(
        look = raftButtonLook(RaftButtonVariant.Ghost, enabled, frameless = true, colors = RaftTheme.colors),
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        loading = false,
        loadingLabel = "",
        interactionSource = interactionSource,
        open = open,
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/**
 * A [RaftIconButton] of a size its component sets ([box], with a [glyph] icon) rather than a
 * [RaftIconButtonSize]: the sidebar section control's 24dp (raft-ui 0.55, #916). A box under
 * 32dp widens its touch target to 44dp without growing (a tap there clicks; a long press needs
 * the box); where two widened targets overlap, the nearer one takes the tap. [open] keeps the
 * press overlay while what the button opens is open (`data-popup-open`).
 *
 * [chipRadius] rounds it at `radius-chip`. [pointerHitSize] widens the hit area for every
 * pointer, a mouse included, to that square without changing the layout (raft-ui's
 * `before:-inset-*`); the touch target still widens to 44dp.
 */
@Composable
internal fun RaftSizedIconButton(
    onClick: () -> Unit,
    tooltip: String?,
    box: Dp,
    glyph: Dp,
    modifier: Modifier = Modifier,
    variant: RaftButtonVariant = RaftButtonVariant.Default,
    enabled: Boolean = true,
    loading: Boolean = false,
    loadingLabel: String = LocalRaftStrings.current.loading,
    interactionSource: MutableInteractionSource? = null,
    contentDescription: String? = tooltip,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    open: Boolean = false,
    chipRadius: Boolean = false,
    pointerHitSize: Dp? = null,
    cornerRadius: Dp? = null,
    /** Round the box into a circle ([RaftIconButtonShape.Circle]); wins over [chipRadius] and [cornerRadius]. */
    circle: Boolean = false,
    icon: @Composable () -> Unit,
) {
    // A loading button keeps its colours, disabled or not (raft-ui Button, raft-design #1389).
    val look = raftButtonLook(variant, enabled || loading, frameless = variant == RaftButtonVariant.Ghost, colors = RaftTheme.colors)
    val description = contentDescription
    val misuse = LocalRaftMisuse.current
    if (description == null) misuse("RaftIconButton needs a name: pass tooltip or contentDescription")
    val button: @Composable (Modifier) -> Unit = { outer ->
        RaftButtonBox(
            look = look,
            onClick = onClick,
            modifier =
                outer
                    .size(box)
                    .then(if (description != null) Modifier.semantics { this.contentDescription = description } else Modifier),
            enabled = enabled,
            loading = loading,
            loadingLabel = loadingLabel,
            interactionSource = interactionSource,
            onLongClick = onLongClick,
            onLongClickLabel = longClickLabel,
            // Under 44dp (md 32, the frame's 36, a wide window's 36dp bar buttons such as Back) the
            // touch target widens to 44, layout unchanged (#proj-mobile:#547; was only under 32).
            widenTouchTarget = box < RaftTouchTargetSize,
            open = open,
            chipRadius = chipRadius,
            hitOverhang = pointerHitSize?.let { ((it - box) / 2).coerceAtLeast(0.dp) } ?: 0.dp,
            cornerRadius = cornerRadius,
            circleRadius = if (circle) box / 2 else null,
        ) {
            Box(Modifier.size(glyph), contentAlignment = Alignment.Center) { icon() }
        }
    }
    if (tooltip != null) {
        RaftTooltip(text = tooltip, modifier = modifier, openOnLongPress = onLongClick == null) { button(Modifier) }
    } else {
        button(modifier)
    }
}
