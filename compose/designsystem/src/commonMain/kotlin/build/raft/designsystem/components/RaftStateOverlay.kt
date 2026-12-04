package build.raft.designsystem.components

import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiPalette
import build.raft.designsystem.tokens.RaftUiThemeColors

// Hover and press as one overlay (raft-ui design/foundations/states.md § Hover and press,
// color.md § Hover overlays, lib/list-cell.ts). Hover lays a translucent overlay over the
// resting fill and never changes the fill; press lays the medium tier on everything. Hover is
// for a pointer that can hover without pressing (a mouse, a trackpad, a hovering pen: CSS
// `@media (hover: hover)`): a finger never hovers, so nothing sticks on the last thing tapped.

/**
 * What a hover lays over a component (raft-ui states.md § Hover and press). Press is
 * always the medium tier of the [RaftPressSurface] (`fill-cell-press` for [Cell]).
 */
enum class RaftHoverTier {
    /** No hover: fields, display-only parts. Press still shows. */
    None,

    /** `fill-subtle`: large things people read (rows, messages, readable cards). */
    Subtle,

    /**
     * The surface's medium tier (`fill-medium`, `sticker-medium`, `fill-frame-medium`,
     * `sticker-ink-medium`), the same overlay as press: buttons, chips, tabs, segments, nav items.
     */
    Medium,

    /**
     * `brand-soft`: the current item of a popup (menu items, select and combobox options).
     * Press and the keyboard highlight take the same fill.
     */
    Highlight,

    /**
     * A list cell (sidebar rows, inbox items, search results): `fill-cell-hover`, press
     * `fill-cell-press`. A selected cell takes neither.
     */
    Cell,

    /** Media (an image in a gallery): `ink-8` (`hover:bg-ink-8`). */
    Media,
}

/** The hover and press overlays of a [RaftHoverTier] on a [RaftPressSurface]. */
@Immutable
data class RaftStateOverlayColors(val hover: Color, val press: Color)

/**
 * The surface's medium tier (Color > Hover overlays): `fill-medium` on paper and frameless
 * controls, `sticker-medium` on a colour sticker, `fill-frame-medium` on the frame,
 * `sticker-ink-medium` on an ink sticker (the server tile).
 */
internal fun raftMediumOverlayColor(surface: RaftPressSurface, colors: RaftUiThemeColors): Color =
    when (surface) {
        RaftPressSurface.Paper -> colors.fillMedium
        RaftPressSurface.Sticker -> RaftUiPalette.stickerMedium
        RaftPressSurface.Frame -> colors.fillFrameMedium
        RaftPressSurface.InkSticker -> RaftUiPalette.stickerInkMedium
        RaftPressSurface.OnMedia -> RaftOnMediaPressed
    }

/** The overlays [tier] lays on [surface] in [colors]. Pure: the tiers in one place. */
internal fun raftStateOverlayColors(
    tier: RaftHoverTier,
    surface: RaftPressSurface,
    colors: RaftUiThemeColors,
): RaftStateOverlayColors {
    val medium = raftMediumOverlayColor(surface, colors)
    return when (tier) {
        RaftHoverTier.None -> RaftStateOverlayColors(hover = Color.Transparent, press = medium)
        RaftHoverTier.Subtle -> RaftStateOverlayColors(hover = colors.fillSubtle, press = medium)
        RaftHoverTier.Medium -> RaftStateOverlayColors(hover = medium, press = medium)
        RaftHoverTier.Highlight -> RaftStateOverlayColors(hover = colors.brandSoft, press = colors.brandSoft)
        RaftHoverTier.Cell -> RaftStateOverlayColors(hover = colors.fillCellHover, press = colors.fillCellPress)
        RaftHoverTier.Media -> RaftStateOverlayColors(hover = colors.ink8, press = colors.ink8)
    }
}

/**
 * The overlay to show now (pure). [enabled] = false shows nothing (disabled answers neither
 * hover nor press). [selected] drops hover, and for a [RaftHoverTier.Cell] press too (a
 * selected sticker still presses with its own overlay: a selected segment while pressed).
 * [highlighted] shows the hover look without a pointer: its menu is open
 * (`data-popup-open`) or the keyboard cursor is on it (`data-highlighted`). Press wins.
 */
internal fun raftStateOverlayTarget(
    overlay: RaftStateOverlayColors,
    tier: RaftHoverTier,
    pressed: Boolean,
    hovered: Boolean,
    enabled: Boolean = true,
    selected: Boolean = false,
    highlighted: Boolean = false,
): Color =
    when {
        !enabled -> Color.Transparent
        selected && tier == RaftHoverTier.Cell -> Color.Transparent
        pressed -> overlay.press
        selected -> Color.Transparent
        hovered || highlighted -> overlay.hover
        else -> Color.Transparent
    }

/**
 * A component's hover and press overlay, from [interactionSource]: draw it with
 * [raftStateOverlay] over the fill and under the content and border, and attach
 * [raftPointerHover] (or a `clickable` plus [raftPointerHover]) on the same source.
 *
 * Hover and press change at once, with no fade (raft-ui 0.102.13, raft-design #1347); a press
 * shows for at least [RaftPressMinimumMillis]. [enabled], [selected] and [highlighted] as
 * [raftStateOverlayTarget]. Screenshot fixtures force press and hover
 * through the same preview locals as [raftIsPressed] / [raftIsHovered].
 */
@Composable
fun rememberRaftStateOverlay(
    interactionSource: InteractionSource,
    tier: RaftHoverTier,
    surface: RaftPressSurface = RaftPressSurface.Paper,
    enabled: Boolean = true,
    selected: Boolean = false,
    highlighted: Boolean = false,
    /** Pressed without the source's press: a finger's touch-down ([raftTouchPress]) or a held press (raft-ui ListRow `pressed`). */
    pressing: Boolean = false,
): State<Color> {
    // Read unconditionally, so the slot table stays put as enabled / selected flip (#3356).
    val pressed = raftIsPressed(interactionSource) || pressing
    val hovered = raftIsHovered(interactionSource)
    val colors = RaftTheme.colors
    val overlay = raftStateOverlayColors(tier, surface, colors)
    val target =
        raftStateOverlayTarget(
            overlay = overlay,
            tier = tier,
            pressed = pressed,
            hovered = hovered,
            enabled = enabled,
            selected = selected,
            highlighted = highlighted,
        )
    return rememberUpdatedState(target)
}

/**
 * Draws [overlay] (from [rememberRaftStateOverlay]) in [shape] behind the content. Chain it
 * after the fill and before the border. Reads the colour at draw time.
 */
fun Modifier.raftStateOverlay(overlay: State<Color>, shape: Shape): Modifier =
    drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawBehind {
            val color = overlay.value
            if (color.alpha > 0f) drawOutline(outline, color)
        }
    }

/** [raftStateOverlay] in a rounded rect of [radius]. */
fun Modifier.raftStateOverlay(overlay: State<Color>, radius: Dp): Modifier =
    raftStateOverlay(overlay, RoundedCornerShape(radius))

/**
 * Draws [overlay] (from [rememberRaftStateOverlay]) in [shape] OVER the content: what follows
 * this modifier in the chain and the element's children. For an opaque cover or media slot
 * inside a pressable card (a screenshot, a cover image, an excerpt on its own fill) that would
 * otherwise hide the card's [raftStateOverlay], which draws behind. Pass the same overlay the
 * card draws, so a press or hover anywhere on the card tints the cover exactly as much as the
 * rest of the card; text rows keep the behind overlay (their ink is never tinted). Use the
 * cover's own shape, or [RectangleShape] when the card already clips it. Reads the colour at
 * draw time. A card's cover usually takes the overlay through [raftCoverStateOverlay] instead.
 */
fun Modifier.raftStateOverlayOnTop(overlay: State<Color>, shape: Shape = RectangleShape): Modifier =
    drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawWithContent {
            drawContent()
            val color = overlay.value
            if (color.alpha > 0f) drawOutline(outline, color)
        }
    }

/**
 * The state overlay of the pressable card around a cover (see [ProvideRaftCoverStateOverlay]):
 * null outside one, so [raftCoverStateOverlay] draws nothing.
 */
val LocalRaftCoverStateOverlay = compositionLocalOf<State<Color>?> { null }

/**
 * Hands the card's [overlay] (from [rememberRaftStateOverlay] on the card's interaction source)
 * to the covers in [content], which draw it with [raftCoverStateOverlay]. [RaftMessageEmbed]
 * provides its own; a card built from `raftClickable` provides the overlay of the source it
 * passes there.
 */
@Composable
fun ProvideRaftCoverStateOverlay(overlay: State<Color>, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalRaftCoverStateOverlay provides overlay, content = content)
}

/**
 * A cover or media slot inside a pressable card: draws the card's hover and press overlay
 * ([LocalRaftCoverStateOverlay]) over this element's content with [raftStateOverlayOnTop], so an
 * opaque cover darkens with the rest of the card when the card is pressed anywhere. Chain it
 * after the cover's fill; whatever follows (the image, the children) is tinted. Badges that
 * should stay untinted belong in a sibling drawn after the cover. Outside a card: nothing.
 */
fun Modifier.raftCoverStateOverlay(shape: Shape = RectangleShape): Modifier =
    this then RaftCoverStateOverlayElement(shape, onTop = true)

/**
 * The card's hover and press overlay ([LocalRaftCoverStateOverlay]) laid BEHIND this element's
 * content, over the fill chained before it: for a cover whose words stay above the tier (raft-ui
 * MessageEmbedCover's `::before` sits under a stacking context, such as an excerpt's masked
 * words). Chain it right after the cover's own fill; the content is not tinted. Outside a card:
 * nothing.
 */
fun Modifier.raftCoverStateOverlayBehind(shape: Shape = RectangleShape): Modifier =
    this then RaftCoverStateOverlayElement(shape, onTop = false)

/**
 * [raftCoverStateOverlay] ([onTop]) and [raftCoverStateOverlayBehind] as a Modifier.Node: reads
 * [LocalRaftCoverStateOverlay] and the overlay's colour at draw time (#proj-mobile:#547).
 */
internal data class RaftCoverStateOverlayElement(
    val shape: Shape,
    val onTop: Boolean,
) : ModifierNodeElement<RaftCoverStateOverlayNode>() {
    override fun create() = RaftCoverStateOverlayNode(shape, onTop).also { RaftModifierCounters.created(RaftModifierCounters.Component.CoverStateOverlay) }

    override fun update(node: RaftCoverStateOverlayNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.CoverStateOverlay)
        node.shape = shape
        node.onTop = onTop
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = if (onTop) "raftCoverStateOverlay" else "raftCoverStateOverlayBehind"
        properties["shape"] = shape
    }
}

internal class RaftCoverStateOverlayNode(
    var shape: Shape,
    var onTop: Boolean,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
    private val outline = RaftOutlineCache()

    override fun ContentDrawScope.draw() {
        val overlay = currentValueOf(LocalRaftCoverStateOverlay)
        if (overlay == null) {
            drawContent()
            return
        }
        if (onTop) drawContent()
        val color = overlay.value
        if (color.alpha > 0f) drawOutline(outline.of(shape, this), color)
        if (!onTop) drawContent()
    }
}

/**
 * A hover from a pointer that hovers without pressing (see [raftPointerHover]). Its own
 * interaction, not `HoverInteraction`: `clickable` emits that one for any pointer the
 * platform reports as entering, and Raft's hover reads only these.
 */
internal sealed interface RaftPointerHoverInteraction : Interaction {
    class Enter : RaftPointerHoverInteraction

    class Exit(val enter: Enter) : RaftPointerHoverInteraction
}

/**
 * Whether a pointer of [type] hovers (CSS `@media (hover: hover)`): a mouse or trackpad, or a
 * pen held over the screen. A finger never does.
 */
internal fun raftPointerTypeHovers(type: PointerType): Boolean =
    type == PointerType.Mouse || type == PointerType.Stylus || type == PointerType.Eraser

/**
 * Emits Raft's hover into [interactionSource] while a mouse, trackpad or pen is over the
 * element, and never for touch, whatever the platform reports. [raftIsHovered] and
 * [rememberRaftStateOverlay] read only this, so every component that hovers attaches it
 * (next to its `clickable`, on the same source). Consumes nothing.
 */
fun Modifier.raftPointerHover(interactionSource: MutableInteractionSource, enabled: Boolean = true): Modifier =
    this then RaftPointerHoverElement(interactionSource, enabled)

private data class RaftPointerHoverElement(
    val interactionSource: MutableInteractionSource,
    val enabled: Boolean,
) : ModifierNodeElement<RaftPointerHoverNode>() {
    override fun create() = RaftPointerHoverNode(interactionSource, enabled).also { RaftModifierCounters.created(RaftModifierCounters.Component.PointerHover) }

    override fun update(node: RaftPointerHoverNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.PointerHover)
        node.update(interactionSource, enabled)
    }
}

internal class RaftPointerHoverNode(
    private var interactionSource: MutableInteractionSource,
    private var enabled: Boolean,
) : Modifier.Node(), PointerInputModifierNode {
    private var enter: RaftPointerHoverInteraction.Enter? = null

    fun update(interactionSource: MutableInteractionSource, enabled: Boolean) {
        if (interactionSource != this.interactionSource || enabled != this.enabled) {
            exit()
            this.interactionSource = interactionSource
            this.enabled = enabled
        }
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Main) return
        when (pointerEvent.type) {
            PointerEventType.Enter ->
                if (enabled && enter == null && pointerEvent.changes.any { raftPointerTypeHovers(it.type) }) {
                    val interaction = RaftPointerHoverInteraction.Enter()
                    enter = interaction
                    interactionSource.tryEmit(interaction)
                }
            PointerEventType.Exit -> exit()
        }
    }

    override fun onCancelPointerInput() = exit()

    override fun onDetach() = exit()

    private fun exit() {
        val current = enter ?: return
        enter = null
        interactionSource.tryEmit(RaftPointerHoverInteraction.Exit(current))
    }
}

/**
 * Reports where a mouse, trackpad or pen hovers over the element: [onHover] gets the pointer's
 * position (local px) as it enters and moves, then null when it leaves, is cancelled or the
 * element goes. A finger never reports, whatever the platform sends ([raftPointerTypeHovers]).
 * For parts of one element that hover one at a time, such as the links in a paragraph; a whole
 * component hovers with [raftPointerHover]. Consumes nothing. Disabling it reports null.
 */
fun Modifier.raftPointerHoverPosition(enabled: Boolean = true, onHover: (Offset?) -> Unit): Modifier =
    this then RaftPointerHoverPositionElement(enabled, onHover)

private data class RaftPointerHoverPositionElement(
    val enabled: Boolean,
    val onHover: (Offset?) -> Unit,
) : ModifierNodeElement<RaftPointerHoverPositionNode>() {
    override fun create() = RaftPointerHoverPositionNode(enabled, onHover).also { RaftModifierCounters.created(RaftModifierCounters.Component.PointerHoverPosition) }

    override fun update(node: RaftPointerHoverPositionNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.PointerHoverPosition)
        node.update(enabled, onHover)
    }
}

private class RaftPointerHoverPositionNode(
    private var enabled: Boolean,
    private var onHover: (Offset?) -> Unit,
) : Modifier.Node(), PointerInputModifierNode {
    private var hovering = false

    fun update(enabled: Boolean, onHover: (Offset?) -> Unit) {
        if (!enabled) leave()
        this.enabled = enabled
        this.onHover = onHover
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Main) return
        when (pointerEvent.type) {
            PointerEventType.Enter, PointerEventType.Move -> {
                val change = pointerEvent.changes.firstOrNull { raftPointerTypeHovers(it.type) } ?: return
                if (!enabled) return
                val inside =
                    change.position.x >= 0f && change.position.y >= 0f &&
                        change.position.x < bounds.width && change.position.y < bounds.height
                if (inside) {
                    hovering = true
                    onHover(change.position)
                } else {
                    leave()
                }
            }
            PointerEventType.Exit -> leave()
        }
    }

    override fun onCancelPointerInput() = leave()

    override fun onDetach() = leave()

    private fun leave() {
        if (!hovering) return
        hovering = false
        onHover(null)
    }
}
