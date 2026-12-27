package build.raft.designsystem.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.designsystem.haptics.RaftHapticRole
import build.raft.designsystem.haptics.RaftHaptics
import build.raft.designsystem.haptics.play
import build.raft.designsystem.haptics.raftNodeHaptics
import build.raft.designsystem.theme.LocalRaftColors
import kotlin.time.TimeSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The app's one tappable primitive, for app parts no component covers (a disclosure row, a card
 * that opens, a chip, a small text action, a round key over a video). It is
 * [rememberRaftStateOverlay] + [raftStateOverlay] + [raftPointerHover] + `clickable` on one
 * interaction source, with no ambient indication. Don't write a bare `clickable` with an
 * `indication`, or play `LocalHapticFeedback` yourself: CI's `scripts/ci/check_ds_bypass.py`
 * refuses both outside the design system.
 *
 * [shape] is the element's outline, and drives all three of its looks together:
 * - **Press and hover.** Press lays the [surface]'s medium tier (`fill-medium` on paper, at once
 *   and for at least 120ms) in [shape], behind the content and over any fill chained before it;
 *   a mouse or trackpad hover lays [tier]'s hover overlay ([RaftHoverTier.Subtle] for rows and
 *   readable cards, [RaftHoverTier.Medium] for buttons and chips, [RaftHoverTier.Highlight] for
 *   menu and select rows, [RaftHoverTier.None] for no hover). [selected] and [enabled] = false
 *   follow [rememberRaftStateOverlay].
 * - **Clip.** Any shape but [RectangleShape] clips what follows (the overlay, the content), so a
 *   round or rounded element never shows square corners: `raftClickable(shape = CircleShape)`
 *   is a round button. [clipToShape] = false keeps content that must overhang the outline (a
 *   badge over a chip's corner); the press still follows [shape].
 * - **Focus ring.** With the keyboard, `shadow-focus` follows [shape] outside the element; a
 *   [RectangleShape] element (a row touching its container's edges, where an outer ring would
 *   be cut off) gets the 2dp inset outline instead.
 *
 * [surface] = [RaftPressSurface.OnMedia] is for a control over a photo or video, or on a dark
 * media HUD: the press lightens (10% white) instead of laying an ink tier that would vanish.
 *
 * [haptic] plays through [build.raft.designsystem.haptics.RaftHaptics] after [onClick] runs, and
 * [longClickHaptic] after [onLongClick]: both [RaftHapticRole.None] by default, since a plain tap
 * is silent. Give one only where the haptics foundation names the moment (a long press that
 * opens a menu: [RaftHapticRole.LongPress]; Copy: [RaftHapticRole.Success]), and only when the
 * buzz is not already played elsewhere for the same act.
 *
 * Screen readers get [role] (a button by default; `null` leaves the role to a `semantics`
 * block of the caller) and [onClickLabel].
 *
 * Chain it after the fill (`background`, a control surface) and before the padding, where a
 * bare `clickable` would go: it takes no layout room and changes nothing at rest.
 *
 * **Touch target.** An element under 44dp takes taps up to 44dp round it ([raftTouchTarget],
 * raft-ui's `::after`), with no change to its layout or look; a neighbour hit directly still
 * wins. [touchTargetOptOut] (the reason, such as a dense grid whose cells must not reach each
 * other) drops the widening; to keep a finger's taps strictly in the box also compose it in
 * [RaftExactTouchBounds], since Compose's own near-hit still reaches a small element.
 *
 * [onLongClick], when set, is the control's long press (a finger's context menu, as a right
 * click is on the web); without it the element takes taps only.
 *
 * Not for gestures that are not a tap on a control: scrims, tap sinks that keep taps off what
 * is under a popup, drags, message rows (their own tap, long press and selection) or hidden
 * shortcuts that show no press (a title's scroll to top). Pass [interactionSource] when the
 * caller reads the same presses (a pressed ink). [pressing] shows the press without a touch on
 * this element: a press the caller tracks itself (a hold gesture on the same control) or a
 * pressed state in a screenshot.
 */
fun Modifier.raftClickable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    shape: Shape = RectangleShape,
    tier: RaftHoverTier = RaftHoverTier.Medium,
    surface: RaftPressSurface = RaftPressSurface.Paper,
    selected: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    onLongClick: (() -> Unit)? = null,
    clipToShape: Boolean = true,
    haptic: RaftHapticRole = RaftHapticRole.None,
    longClickHaptic: RaftHapticRole = RaftHapticRole.None,
    pressing: Boolean = false,
    touchTargetOptOut: String? = null,
): Modifier =
    // Three Modifier.Node elements, no `composed` (#proj-mobile:#547): each compares equal for
    // the same arguments, so a recomposition that passes the same values leaves the nodes alone.
    // The focus ring sits outside the clip, the overlay and the clickable inside it, as before.
    this
        .then(RaftClickableFocusRingElement(shape = shape, enabled = enabled))
        .then(if (clipToShape && shape != RectangleShape) Modifier.clip(shape) else Modifier)
        .then(
            RaftClickableElement(
                onClick = onClick,
                enabled = enabled,
                role = role,
                onClickLabel = onClickLabel,
                shape = shape,
                tier = tier,
                surface = surface,
                selected = selected,
                interactionSource = interactionSource,
                onLongClick = onLongClick,
                haptic = haptic,
                longClickHaptic = longClickHaptic,
                pressing = pressing,
                touchTargetOptOut = touchTargetOptOut,
            ),
        )
        .then(
            if (onLongClick != null) {
                Modifier.raftSecondaryClick(enabled = enabled, onSecondaryClick = onLongClick)
            } else {
                Modifier
            },
        )

/** What [RaftClickableFocusRingNode] answers to, so its [RaftClickableNode] can find it. */
private object RaftClickableFocusRingKey

/**
 * The keyboard focus look of a [raftClickable], drawn outside its clip: `shadow-focus` round
 * [shape] behind the element, or the 2dp inset outline over it for a [RectangleShape]. The
 * [RaftClickableNode] after it in the chain reports focus; input mode and
 * [LocalRaftFocusedPreview] are read at draw time.
 */
internal data class RaftClickableFocusRingElement(
    val shape: Shape,
    val enabled: Boolean,
) : ModifierNodeElement<RaftClickableFocusRingNode>() {
    override fun create() = RaftClickableFocusRingNode(shape, enabled).also { RaftModifierCounters.created(RaftModifierCounters.Component.ClickableFocusRing) }

    override fun update(node: RaftClickableFocusRingNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.ClickableFocusRing)
        node.update(shape, enabled)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "raftClickableFocusRing"
        properties["shape"] = shape
        properties["enabled"] = enabled
    }
}

internal class RaftClickableFocusRingNode(
    private var shape: Shape,
    private var enabled: Boolean,
) : DelegatingNode(), DrawModifierNode, CompositionLocalConsumerModifierNode, TraversableNode {
    override val traverseKey: Any get() = RaftClickableFocusRingKey

    /**
     * The 44dp touch target ([raftTouchTarget]), outside the clip so the ring past the box reaches
     * the element; set up by the [RaftClickableNode] that owns the source and the click.
     */
    private var touchTarget: RaftTouchTargetNode? = null

    fun syncTouchTarget(on: Boolean, source: MutableInteractionSource, onClick: () -> Unit, onLongClick: (() -> Unit)?) {
        val current = touchTarget
        when {
            on && current == null ->
                touchTarget = delegate(RaftTouchTargetNode(RaftTouchTargetSize, true, source, onClick, onLongClick, expandStart = true, reach = null))
            on && current != null -> {
                current.interactionSource = source
                current.onClick = onClick
                current.updateLongClick(onLongClick)
            }
            !on && current != null -> {
                undelegate(current)
                touchTarget = null
            }
        }
    }

    /** Focused from the clickable's interaction source (set by [RaftClickableNode]). */
    var focused: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidateDraw()
        }

    fun update(shape: Shape, enabled: Boolean) {
        if (shape == this.shape && enabled == this.enabled) return
        this.shape = shape
        this.enabled = enabled
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        // raftIsFocusVisible: focused from the keyboard (a click focuses on desktop too, and the
        // web shows no ring then), or forced by the screenshot preview local.
        val keyboard = currentValueOf(LocalInputModeManager).inputMode == InputMode.Keyboard
        val preview = currentValueOf(LocalRaftFocusedPreview)
        val visible = enabled && ((focused && keyboard) || preview)
        if (!visible) {
            drawContent()
            return
        }
        val colors = currentValueOf(LocalRaftColors)
        if (shape == RectangleShape) {
            drawContent()
            drawRaftInsetFocusRing(Rect(Offset.Zero, size), 0.dp, colors.foreground)
        } else {
            drawShapeFocusRing(shape, gap = colors.layerCanvas, ink = colors.lineStrong)
            drawContent()
        }
    }
}

/**
 * The tap itself, with the press and hover overlay: owns the interaction source (the caller's,
 * else its own), draws the overlay behind the content, emits Raft's pointer hover and delegates
 * the tap, long press, focus and semantics to foundation's own `clickable` /
 * `combinedClickable` node on that source. Plays the [haptic] after a click.
 */
internal data class RaftClickableElement(
    val onClick: () -> Unit,
    val enabled: Boolean,
    val role: Role?,
    val onClickLabel: String?,
    val shape: Shape,
    val tier: RaftHoverTier,
    val surface: RaftPressSurface,
    val selected: Boolean,
    val interactionSource: MutableInteractionSource?,
    val onLongClick: (() -> Unit)?,
    val haptic: RaftHapticRole,
    val longClickHaptic: RaftHapticRole,
    val pressing: Boolean,
    val touchTargetOptOut: String?,
) : ModifierNodeElement<RaftClickableNode>() {
    override fun create() = RaftClickableNode(this).also { RaftModifierCounters.created(RaftModifierCounters.Component.Clickable) }

    override fun update(node: RaftClickableNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.Clickable)
        node.update(this)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "raftClickable"
        properties["enabled"] = enabled
        properties["role"] = role
        properties["onClickLabel"] = onClickLabel
        properties["shape"] = shape
        properties["tier"] = tier
        properties["surface"] = surface
        properties["haptic"] = haptic
        properties["pressing"] = pressing
        properties["touchTargetOptOut"] = touchTargetOptOut
        properties["onClick"] = onClick
    }
}

/**
 * The [ModifierNodeElement] behind a modifier built from [Modifier] itself (`Modifier.clickable(...)`
 * is exactly its element), so a node can create and update foundation's node as a delegate.
 */
@Suppress("UNCHECKED_CAST")
internal fun Modifier.asNodeElement(): ModifierNodeElement<Modifier.Node> =
    checkNotNull(this as? ModifierNodeElement<Modifier.Node>) { "expected a single modifier element, got $this" }

internal class RaftClickableNode(private var args: RaftClickableElement) : DelegatingNode() {
    // Not CompositionLocalConsumerModifierNode / PointerInput / Semantics itself: a delegating
    // node that is of a kind hides its delegates of that kind from dispatch, and foundation's
    // clickable is all of those. Locals are read through [overlay].
    override val shouldAutoInvalidate: Boolean get() = false

    private val ownSource = RaftDirectInteractionSource()
    private val source: MutableInteractionSource get() = args.interactionSource ?: ownSource

    // raftIsPressed / raftIsHovered / focus, observed from [source] while attached.
    private var pressShown = false
    private var hovered = false
    private var focused = false
    private val presses = mutableListOf<PressInteraction.Press>()
    private val enters = mutableListOf<RaftPointerHoverInteraction.Enter>()
    private val focuses = mutableListOf<FocusInteraction.Focus>()
    private var pressSince = TimeSource.Monotonic.markNow()
    private var ending: Job? = null
    private var directUnsubscribe: (() -> Unit)? = null
    private var collecting: Job? = null
    private var collectingFrom: MutableInteractionSource? = null
    private var haptics: RaftHaptics? = null

    // One lambda each for the node's life, so foundation's node sees the same onClick.
    private val click: () -> Unit = {
        args.onClick()
        playHaptic(args.haptic)
    }

    private val longClick: () -> Unit = {
        args.onLongClick?.invoke()
        playHaptic(args.longClickHaptic)
    }

    private val overlay = delegate(OverlayNode())
    private val hover = delegate(RaftPointerHoverNode(source, args.enabled))
    private var tapIsCombined = args.onLongClick != null
    private var tap: Modifier.Node = delegate(tapElement().create())

    private fun tapElement(): ModifierNodeElement<Modifier.Node> {
        val a = args
        val element =
            if (a.onLongClick == null) {
                Modifier.clickable(
                    interactionSource = source,
                    indication = null,
                    enabled = a.enabled,
                    onClickLabel = a.onClickLabel,
                    role = a.role,
                    onClick = click,
                )
            } else {
                @OptIn(ExperimentalFoundationApi::class)
                Modifier.combinedClickable(
                    interactionSource = source,
                    indication = null,
                    enabled = a.enabled,
                    onClickLabel = a.onClickLabel,
                    role = a.role,
                    onLongClick = longClick,
                    onClick = click,
                )
            }
        return element.asNodeElement()
    }

    fun update(args: RaftClickableElement) {
        val old = this.args
        this.args = args
        hover.update(source, args.enabled)
        val combined = args.onLongClick != null
        if (combined != tapIsCombined) {
            undelegate(tap)
            tapIsCombined = combined
            tap = delegate(tapElement().create())
        } else {
            tapElement().update(tap)
        }
        if (isAttached && source !== collectingFrom) attachInteractionSource()
        syncTouchTarget()
        if (
            old.enabled != args.enabled || old.selected != args.selected || old.pressing != args.pressing ||
            old.tier != args.tier || old.surface != args.surface || old.shape != args.shape
        ) {
            overlay.invalidateDraw()
        }
    }

    override fun onAttach() {
        attachInteractionSource()
        syncTouchTarget()
    }

    /** raftTouchTarget on the focus-ring node before the clip, while enabled and not opted out. */
    private fun syncTouchTarget() {
        if (!isAttached) return
        val ring = findNearestAncestor(RaftClickableFocusRingKey) as? RaftClickableFocusRingNode ?: return
        val a = args
        // Only while enabled: a disabled element leaves every tap to what is under it.
        ring.syncTouchTarget(a.enabled && a.touchTargetOptOut == null, source, click, if (a.onLongClick != null) longClick else null)
    }

    override fun onDetach() {
        detachInteractionSource()
        haptics = null
        reset()
    }

    private fun detachInteractionSource() {
        directUnsubscribe?.invoke()
        directUnsubscribe = null
        collecting?.cancel()
        collecting = null
        ending?.cancel()
        ending = null
        collectingFrom = null
    }

    private fun reset() {
        presses.clear()
        enters.clear()
        focuses.clear()
        ending?.cancel()
        ending = null
        pressShown = false
        hovered = false
        setFocused(false)
        overlay.invalidateDraw()
    }

    private fun setFocused(value: Boolean) {
        if (focused == value) return
        focused = value
        if (!isAttached) return
        (findNearestAncestor(RaftClickableFocusRingKey) as? RaftClickableFocusRingNode)?.focused = value
    }

    private fun handleInteraction(interaction: Interaction) {
        when (interaction) {
            is PressInteraction.Press -> {
                presses += interaction
                ending?.cancel()
                ending = null
                if (!pressShown) {
                    pressShown = true
                    pressSince = TimeSource.Monotonic.markNow()
                    overlay.invalidateDraw()
                }
            }
            is PressInteraction.Release -> {
                presses -= interaction.press
                if (presses.isEmpty()) {
                    // A press shows for at least RaftPressMinimumMillis.
                    val left = RaftPressMinimumMillis - pressSince.elapsedNow().inWholeMilliseconds
                    ending?.cancel()
                    if (left > 0 && isAttached) {
                        ending =
                            coroutineScope.launch {
                                delay(left)
                                pressShown = false
                                overlay.invalidateDraw()
                            }
                    } else {
                        ending = null
                        if (pressShown) {
                            pressShown = false
                            overlay.invalidateDraw()
                        }
                    }
                }
            }
            is PressInteraction.Cancel -> {
                presses -= interaction.press
                if (presses.isEmpty()) {
                    ending?.cancel()
                    ending = null
                    if (pressShown) {
                        pressShown = false
                        overlay.invalidateDraw()
                    }
                }
            }
            is RaftPointerHoverInteraction.Enter -> {
                enters += interaction
                setHovered(enters.isNotEmpty())
            }
            is RaftPointerHoverInteraction.Exit -> {
                enters -= interaction.enter
                setHovered(enters.isNotEmpty())
            }
            is FocusInteraction.Focus -> {
                focuses += interaction
                setFocused(focuses.isNotEmpty())
            }
            is FocusInteraction.Unfocus -> {
                focuses -= interaction.focus
                setFocused(focuses.isNotEmpty())
            }
        }
    }

    /** [raftIsPressed], [raftIsHovered] and focus observation on [source]. */
    private fun attachInteractionSource() {
        detachInteractionSource()
        reset()
        val from = source
        collectingFrom = from
        if (from is RaftDirectInteractionSource) {
            directUnsubscribe = from.addListener(::handleInteraction)
        } else {
            collecting =
                coroutineScope.launch {
                    from.interactions.collect(::handleInteraction)
                }
        }
    }

    private fun setHovered(value: Boolean) {
        if (hovered == value) return
        hovered = value
        overlay.invalidateDraw()
    }

    private fun playHaptic(role: RaftHapticRole) {
        if (role == RaftHapticRole.None || !isAttached) return
        val h = haptics ?: overlay.raftNodeHaptics().also { haptics = it }
        h.play(role)
    }

    /** [rememberRaftStateOverlay] + [raftStateOverlay]: the overlay in the shape, behind the content. */
    private inner class OverlayNode : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
        private val outline = RaftOutlineCache()

        override fun ContentDrawScope.draw() {
            val a = args
            // Read unconditionally, as rememberRaftStateOverlay does.
            val pressedPreview = currentValueOf(LocalRaftPressedPreview)
            val hoveredPreview = currentValueOf(LocalRaftHoveredPreview)
            val colors = currentValueOf(LocalRaftColors)
            val color =
                raftStateOverlayTarget(
                    overlay = raftStateOverlayColors(a.tier, a.surface, colors),
                    tier = a.tier,
                    pressed = pressShown || a.pressing || pressedPreview,
                    hovered = hovered || hoveredPreview,
                    enabled = a.enabled,
                    selected = a.selected,
                )
            if (color.alpha > 0f) drawOutline(outline.of(a.shape, this), color)
            drawContent()
        }
    }
}

/**
 * The outline of a shape at a draw scope's size, direction and density, made again only when
 * one of them changes (what `drawWithCache` keeps for [raftStateOverlay]).
 */
internal class RaftOutlineCache {
    private var shape: Shape? = null
    private var size: Size = Size.Unspecified
    private var layoutDirection: LayoutDirection? = null
    private var density = 0f
    private var fontScale = 0f
    private var outline: Outline? = null

    fun of(shape: Shape, scope: DrawScope): Outline {
        val cached = outline
        if (
            cached != null && shape == this.shape && scope.size == size && scope.layoutDirection == layoutDirection &&
            scope.density == density && scope.fontScale == fontScale
        ) {
            return cached
        }
        val made = shape.createOutline(scope.size, scope.layoutDirection, scope)
        this.shape = shape
        size = scope.size
        layoutDirection = scope.layoutDirection
        density = scope.density
        fontScale = scope.fontScale
        outline = made
        return made
    }
}

/**
 * `shadow-focus` round any [shape]: a [RaftFocusRing.Gap] band of [gap] then [RaftFocusRing.Width]
 * of [ink], outside the element, each the shape's outline grown by its distance. The radius-based
 * [raftFocusRing] stays for the components that know their radius.
 */
private fun DrawScope.drawShapeFocusRing(shape: Shape, gap: Color, ink: Color) {
    val gapPx = RaftFocusRing.Gap.toPx()
    val widthPx = RaftFocusRing.Width.toPx()
    drawShapeBand(shape, outset = gapPx / 2f, width = gapPx, color = gap)
    drawShapeBand(shape, outset = gapPx + widthPx / 2f, width = widthPx, color = ink)
}

private fun DrawScope.drawShapeBand(shape: Shape, outset: Float, width: Float, color: Color) {
    val grown = Size(size.width + 2 * outset, size.height + 2 * outset)
    val outline = shape.createOutline(grown, layoutDirection, this)
    translate(-outset, -outset) { drawOutline(outline, color, style = Stroke(width)) }
}
