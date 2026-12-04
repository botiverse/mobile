package build.raft.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.designsystem.theme.LocalRaftColors
import build.raft.designsystem.theme.LocalRaftPointerInput
import build.raft.designsystem.theme.RaftPointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * raft-ui 0.60 ScrollArea's `trigger` (raft-design #952): when the overlay scrollbar shows.
 * - [Hover] (raft-ui's default): while the area scrolls, and with a mouse or trackpad while the
 *   pointer is over it. On a touch screen that is only while it scrolls.
 * - [Scroll]: only while it scrolls (raft-ui's sidebar, message list and attachments row).
 * - [None]: always, the thumb at rest.
 */
enum class RaftScrollbarTrigger { Hover, Scroll, None }

/** raft-ui ScrollArea `size`: the thumb's thickness, `medium` 7dp or `small` 5dp (a short strip). */
enum class RaftScrollbarSize(internal val thickness: Dp, internal val hoverThickness: Dp) {
    Medium(7.dp, 10.dp),
    Small(5.dp, 8.dp),
}

/** raft-ui `scroll-area.css` (0.60.1) values. */
object RaftScrollbarDefaults {
    /** `--r-scroll-area-rail-gap`: the thumb to the area's edge, and to the rail's ends. */
    val RailGap: Dp = 3.dp

    /** `--r-scroll-area-thumb-min-length`. */
    val ThumbMinLength: Dp = 24.dp

    /** `--r-scroll-area-thumb-color`: `foreground` at 42%. */
    const val ThumbAlpha: Float = 0.42f

    /** `--r-scroll-area-duration-fade-in`. */
    const val FadeInMillis: Int = 120

    /** `--r-scroll-area-duration-fade-out`. */
    const val FadeOutMillis: Int = 400

    /** `hideDelay`'s default: how long the bar stays after the last scroll. */
    const val HideDelayMillis: Long = 600L
}

/** A thumb along its rail: [offset] from the area's start edge and its [length], in px. */
data class RaftScrollbarThumb(val offset: Float, val length: Float)

/**
 * Where the thumb sits (raft-ui `scroll-geometry.ts`): the rail runs the [viewport]'s length
 * less [railStart] / [railEnd] (a sticky header's or footer's height) and [gap] at each end;
 * the thumb's length is the viewport's share of the [content], at least [minLength] and at most
 * the rail; its offset follows [scroll] over the scroll range. Null when nothing overflows.
 */
fun raftScrollbarThumb(
    viewport: Float,
    content: Float,
    scroll: Float,
    minLength: Float,
    gap: Float = 0f,
    railStart: Float = 0f,
    railEnd: Float = 0f,
): RaftScrollbarThumb? {
    val range = content - viewport
    if (viewport <= 0f || range < 1f) return null
    val rail = viewport - railStart - railEnd - 2 * gap
    if (rail <= 0f) return null
    val length = (rail * viewport / content).coerceAtLeast(minLength).coerceAtMost(rail)
    val progress = (scroll / range).coerceIn(0f, 1f)
    return RaftScrollbarThumb(offset = railStart + gap + (rail - length) * progress, length = length)
}

/** A lazy list's content length and scroll offset, estimated from the rows it has laid out. */
data class RaftLazyScrollExtent(val content: Float, val scroll: Float)

/**
 * A lazy list knows only the rows it laid out, so its length is estimated as raft-ui does over a
 * VirtualList: the visible rows' mean size (spacing included) times [totalItems], plus the
 * content padding; the scroll is [firstIndex] mean rows plus [firstOffset] into the first.
 */
fun raftLazyScrollExtent(
    totalItems: Int,
    firstIndex: Int,
    firstOffset: Int,
    visibleSizes: List<Int>,
    spacing: Int,
    paddingBefore: Int,
    paddingAfter: Int,
): RaftLazyScrollExtent? {
    if (totalItems <= 0 || visibleSizes.isEmpty()) return null
    val mean = visibleSizes.sum().toFloat() / visibleSizes.size + spacing
    val content = mean * totalItems - spacing + paddingBefore + paddingAfter
    return RaftLazyScrollExtent(content = content, scroll = firstIndex * mean + firstOffset)
}

private fun LazyListState.extent(): Pair<Float, Float>? {
    val info = layoutInfo
    val e =
        raftLazyScrollExtent(
            totalItems = info.totalItemsCount,
            firstIndex = firstVisibleItemIndex,
            firstOffset = firstVisibleItemScrollOffset,
            visibleSizes = info.visibleItemsInfo.map { it.size },
            spacing = info.mainAxisItemSpacing,
            paddingBefore = info.beforeContentPadding,
            paddingAfter = info.afterContentPadding,
        ) ?: return null
    return e.content to e.scroll
}

/**
 * raft-ui 0.60 ScrollArea's overlay scrollbar over a [verticalScroll][androidx.compose.foundation.verticalScroll]
 * of [state]: put it before `verticalScroll(state)` so it draws over the viewport. It takes no
 * room: a rounded thumb in `foreground` at 42%, [size] thick, 3dp from the end edge (the start
 * edge in RTL), at least 24dp long, with no track. It fades in over 120ms while the area scrolls
 * (or, with [RaftScrollbarTrigger.Hover], while a mouse is over it) and out over 400ms
 * [hideDelayMillis] after; hidden when nothing overflows. [railTop] / [railBottom] keep a
 * sticky header's or footer's height clear (`railInset`).
 */
fun Modifier.raftScrollbar(
    state: ScrollState,
    trigger: RaftScrollbarTrigger = RaftScrollbarTrigger.Hover,
    size: RaftScrollbarSize = RaftScrollbarSize.Medium,
    railTop: Dp = 0.dp,
    railBottom: Dp = 0.dp,
    hideDelayMillis: Long = RaftScrollbarDefaults.HideDelayMillis,
): Modifier =
    this then
        RaftScrollbarElement(
            scrollState = state,
            lazyState = null,
            trigger = trigger,
            barSize = size,
            railTop = railTop,
            railBottom = railBottom,
            hideDelayMillis = hideDelayMillis,
        )

/** [raftScrollbar] over a `LazyColumn` of [state] (its modifier); the length is estimated ([raftLazyScrollExtent]). */
fun Modifier.raftScrollbar(
    state: LazyListState,
    trigger: RaftScrollbarTrigger = RaftScrollbarTrigger.Hover,
    size: RaftScrollbarSize = RaftScrollbarSize.Medium,
    railTop: Dp = 0.dp,
    railBottom: Dp = 0.dp,
    hideDelayMillis: Long = RaftScrollbarDefaults.HideDelayMillis,
): Modifier =
    this then
        RaftScrollbarElement(
            scrollState = null,
            lazyState = state,
            trigger = trigger,
            barSize = size,
            railTop = railTop,
            railBottom = railBottom,
            hideDelayMillis = hideDelayMillis,
        )

/**
 * [raftScrollbar] as a Modifier.Node (#proj-mobile:#547): equal for the same state and options,
 * so a recomposition leaves it alone. Exactly one of [scrollState] and [lazyState] is set.
 */
private data class RaftScrollbarElement(
    val scrollState: ScrollState?,
    val lazyState: LazyListState?,
    val trigger: RaftScrollbarTrigger,
    val barSize: RaftScrollbarSize,
    val railTop: Dp,
    val railBottom: Dp,
    val hideDelayMillis: Long,
) : ModifierNodeElement<RaftScrollbarNode>() {
    override fun create() = RaftScrollbarNode(this).also { RaftModifierCounters.created(RaftModifierCounters.Component.Scrollbar) }

    override fun update(node: RaftScrollbarNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.Scrollbar)
        node.update(this)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "raftScrollbar"
        properties["trigger"] = trigger
        properties["size"] = barSize
    }

    fun scrolling(): Boolean = scrollState?.isScrollInProgress ?: lazyState?.isScrollInProgress ?: false

    fun extent(viewport: Float): Pair<Float, Float>? {
        scrollState?.let { state ->
            return if (state.maxValue <= 0 || state.maxValue == Int.MAX_VALUE) null else (viewport + state.maxValue) to state.value.toFloat()
        }
        val state = lazyState ?: return null
        return if (!state.canScrollForward && !state.canScrollBackward) null else state.extent()
    }
}

/**
 * Shows the thumb while the area scrolls, or (with [RaftScrollbarTrigger.Hover]) while a mouse,
 * trackpad or pen is over it under a fine pointer: fades in over 120ms, and out over 400ms after
 * [RaftScrollbarElement.hideDelayMillis]. The thumb and its alpha are read at draw time.
 */
private class RaftScrollbarNode(private var args: RaftScrollbarElement) :
    DelegatingNode(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode {
    private val hoverSource = RaftDirectInteractionSource()
    private var hoverNode: RaftPointerHoverNode? =
        if (args.trigger == RaftScrollbarTrigger.Hover) delegate(RaftPointerHoverNode(hoverSource, enabled = true)) else null
    private var hoverUnsubscribe: (() -> Unit)? = null
    private var hovered = false
    private var pointerFine = false
    private var visible: Boolean? = null
    private val alpha = Animatable(if (args.trigger == RaftScrollbarTrigger.None) 1f else 0f)
    private var fade: Job? = null

    fun update(args: RaftScrollbarElement) {
        val old = this.args
        this.args = args
        if (old.trigger != args.trigger) {
            val wantsHover = args.trigger == RaftScrollbarTrigger.Hover
            val hover = hoverNode
            if (wantsHover && hover == null) {
                hoverNode = delegate(RaftPointerHoverNode(hoverSource, enabled = true))
            } else if (!wantsHover && hover != null) {
                undelegate(hover)
                hoverNode = null
            }
        }
        if (isAttached) reevaluate()
        invalidateDraw()
    }

    override fun onAttach() {
        // raftIsHovered on the node's own source without an idle SharedFlow.collect coroutine.
        val enters = mutableListOf<RaftPointerHoverInteraction.Enter>()
        hoverUnsubscribe?.invoke()
        hoverUnsubscribe =
            hoverSource.addListener { interaction ->
                when (interaction) {
                    is RaftPointerHoverInteraction.Enter -> enters += interaction
                    is RaftPointerHoverInteraction.Exit -> enters -= interaction.enter
                }
                val now = enters.isNotEmpty()
                if (now != hovered) {
                    hovered = now
                    reevaluate()
                }
            }
        reevaluate()
    }

    override fun onDetach() {
        hoverUnsubscribe?.invoke()
        hoverUnsubscribe = null
        hovered = false
        visible = null
        fade = null
    }

    override fun onObservedReadsChanged() = reevaluate()

    /** Whether the thumb shows now; a change starts the fade (the composed version's LaunchedEffect(visible)). */
    private fun reevaluate() {
        var show = false
        pointerFine = readPointerFine()
        val fine = pointerFine
        observeReads {
            show =
                when (args.trigger) {
                    RaftScrollbarTrigger.None -> true
                    RaftScrollbarTrigger.Scroll -> args.scrolling()
                    RaftScrollbarTrigger.Hover -> args.scrolling() || (fine && hovered)
                }
        }
        if (show == visible) return
        visible = show
        fade?.cancel()
        val hideDelay = args.hideDelayMillis
        fade =
            coroutineScope.launch {
                if (show) {
                    alpha.animateTo(1f, tween(RaftScrollbarDefaults.FadeInMillis))
                } else {
                    delay(hideDelay)
                    alpha.animateTo(0f, tween(RaftScrollbarDefaults.FadeOutMillis))
                }
            }
    }

    private fun readPointerFine(): Boolean =
        (currentValueOf(LocalRaftPointerInput) ?: RaftPointerInput.Touch) == RaftPointerInput.Fine

    override fun ContentDrawScope.draw() {
        // LocalRaftPointerInput is static, so observeReads misses a change; a change redraws this
        // node (it reads locals), and the fade re-decides after the frame.
        if (readPointerFine() != pointerFine) coroutineScope.launch { reevaluate() }
        drawContent()
        val a = alpha.value
        if (a <= 0f) return
        val (content, scroll) = args.extent(size.height) ?: return
        val ink = currentValueOf(LocalRaftColors).foreground
        val barSize = args.barSize
        drawRaftThumb(
            content = content,
            scroll = scroll,
            thickness = barSize.thickness.toPx(),
            radius = barSize.hoverThickness.toPx() / 2f,
            railTop = args.railTop.toPx(),
            railBottom = args.railBottom.toPx(),
            color = ink.copy(alpha = ink.alpha * RaftScrollbarDefaults.ThumbAlpha * a),
        )
    }
}

private fun DrawScope.drawRaftThumb(
    content: Float,
    scroll: Float,
    thickness: Float,
    radius: Float,
    railTop: Float,
    railBottom: Float,
    color: androidx.compose.ui.graphics.Color,
) {
    val gap = RaftScrollbarDefaults.RailGap.toPx()
    val thumb =
        raftScrollbarThumb(
            viewport = size.height,
            content = content,
            scroll = scroll,
            minLength = RaftScrollbarDefaults.ThumbMinLength.toPx(),
            gap = gap,
            railStart = railTop,
            railEnd = railBottom,
        ) ?: return
    val x = if (layoutDirection == LayoutDirection.Rtl) gap else size.width - gap - thickness
    val r = radius.coerceAtMost(thickness / 2f)
    drawRoundRect(color, topLeft = Offset(x, thumb.offset), size = Size(thickness, thumb.length), cornerRadius = CornerRadius(r, r))
}

/** raft-ui `mask-fade-x` / `mask-fade-y`: how far in from the edge the content fades out. */
val RaftMaskFadeLength: Dp = 24.dp

/**
 * raft-ui `mask-fade-x` (with `data-overflow`): a sideways scroller's content fades out over
 * [length] on each side that has more content beyond it, so a cut item reads as "more this way"
 * rather than as clipped. [start] and [end] are the layout's start and end (RTL follows); with
 * neither, nothing is drawn differently. Put it before the scroll modifier, on the scroller's box.
 */
fun Modifier.raftMaskFadeX(start: Boolean, end: Boolean, length: Dp = RaftMaskFadeLength): Modifier =
    if (!start && !end) {
        this
    } else {
        // Offscreen, so DstIn masks only this content, not what is under it.
        graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fade = length.toPx().coerceAtMost(size.width / 2f)
                if (fade <= 0f) return@drawWithContent
                val rtl = layoutDirection == LayoutDirection.Rtl
                val left = if (rtl) end else start
                val right = if (rtl) start else end
                if (left) {
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = fade), blendMode = BlendMode.DstIn)
                }
                if (right) {
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - fade, endX = size.width),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
    }

/** [raftMaskFadeX] for a [ScrollState] scrolled sideways: a fade on each side that has more. */
fun Modifier.raftMaskFadeX(state: ScrollState, length: Dp = RaftMaskFadeLength): Modifier =
    raftMaskFadeX(start = state.value > 0, end = state.value < state.maxValue, length = length)

/**
 * raft-ui `mask-fade-y` / `mask-fade-b-edge` (vertical counterpart of [raftMaskFadeX]): content
 * fades out over [length] at the [top] and/or [bottom] edge using an offscreen `DstIn` alpha mask,
 * so whatever background sits underneath shows through in any theme. With neither edge enabled,
 * nothing is drawn differently (no offscreen layer). Put it after the container's own background so
 * only the content fades.
 */
fun Modifier.raftMaskFadeY(top: Boolean, bottom: Boolean, length: Dp = RaftMaskFadeLength): Modifier =
    if ((!top && !bottom) || length <= 0.dp) {
        this
    } else {
        // Offscreen, so DstIn masks only this content, not what is under it.
        graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val cap = if (top && bottom) size.height / 2f else size.height
                val fade = length.toPx().coerceAtMost(cap)
                if (fade <= 0f || size.width <= 0f) return@drawWithContent
                if (top) {
                    drawRect(
                        Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = fade),
                        size = Size(size.width, fade),
                        blendMode = BlendMode.DstIn,
                    )
                }
                if (bottom) {
                    drawRect(
                        Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - fade, endY = size.height),
                        topLeft = Offset(0f, size.height - fade),
                        size = Size(size.width, fade),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
    }

/**
 * raft-ui ScrollArea `fade` (`--r-scroll-area-fade-top` / `-bottom`): how far the content fades
 * at the top and the bottom edge of a vertical scroller, in px: the content left past the edge
 * ([scrolled] above, [maxScroll] − [scrolled] below), at most [fadeSize]. So the fade grows in as
 * the content leaves an edge, and an edge with nothing past it has none.
 */
internal fun raftOverflowFadeY(scrolled: Int, maxScroll: Int, fadeSize: Float): Pair<Float, Float> {
    if (maxScroll <= 0 || maxScroll == Int.MAX_VALUE) return 0f to 0f
    val top = scrolled.coerceIn(0, maxScroll).toFloat().coerceAtMost(fadeSize)
    val bottom = (maxScroll - scrolled).coerceIn(0, maxScroll).toFloat().coerceAtMost(fadeSize)
    return top to bottom
}

/**
 * raft-ui 0.106.0 popup scroller (`useOverflowFade` + ScrollArea `fade`): a vertical scroller's
 * content fades out toward the top and bottom edges with more past them, over the px left there
 * and at most [length] (24dp, `--r-scroll-area-fade-size`) ([raftOverflowFadeY]). A mask, so
 * whatever is behind the content shows through. Only while [state] has something to scroll: a
 * scroller that fits draws exactly as before (no offscreen layer). Put it before
 * `verticalScroll(state)`, on the scroller's box. Call it in composition: whether it overflows is
 * read there, so a menu that starts or stops overflowing recomposes.
 */
fun Modifier.raftScrollFadeY(state: ScrollState, length: Dp = RaftMaskFadeLength): Modifier {
    val overflows = state.maxValue in 1 until Int.MAX_VALUE
    if (!overflows) return this
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val (top, bottom) = raftOverflowFadeY(state.value, state.maxValue, length.toPx().coerceAtMost(size.height / 2f))
            if (top > 0f) {
                drawRect(
                    Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = 0f, endY = top),
                    size = Size(size.width, top),
                    blendMode = BlendMode.DstIn,
                )
            }
            if (bottom > 0f) {
                drawRect(
                    Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - bottom, endY = size.height),
                    topLeft = Offset(0f, size.height - bottom),
                    size = Size(size.width, bottom),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
}
