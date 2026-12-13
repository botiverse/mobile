package build.raft.designsystem.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import build.raft.designsystem.gesture.RaftAnchoredDragFlingVelocity
import build.raft.designsystem.gesture.raftAnchoredDragTarget
import build.raft.designsystem.motion.RaftMotion
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * raft-ui Drawer (bottom sheet) holding a panel of the caller's own: web `<DrawerContent>` with
 * a whole panel as its child (the assistant opened from its otter on a phone), where
 * [RaftSheet] is the Drawer with its standard title, body and actions.
 *
 * The window is [RaftSheet]'s: [RaftDrawerSurface] at the bottom of the window over the scrim;
 * Back and a tap on the scrim call [onDismissRequest]; it never goes under the status bar. It
 * moves as raft-ui's drawer (drawer.recipe.ts; Motion "A scrim moves with its surface"): it
 * slides up (240ms, `ease-slide`) once the window has drawn its first frame, with the scrim fading
 * in alongside, and [visible] false slides it back down with the scrim fading out (180ms), then
 * calls [onHidden]: keep it composed from opening until [onHidden].
 *
 * Without a [state] the surface is always 82% of the window tall (web `--drawer-content-height:
 * 82vh`) and does not follow a drag. With a [state] it has raft-ui's snap points (Base UI Drawer
 * `snapPoints`, `swipeDirection="down"`), its [RaftDrawerState.detents]: by default 82%
 * ([RaftDrawerDetent.Default], where it opens) and the whole window under the status bar
 * ([RaftDrawerDetent.Full]); a caller may give any heights ([RaftDrawerDetent.Fraction] of the
 * window, [RaftDrawerDetent.Height]), such as the message sheet's 48%, 72% and 82%. A drag on the
 * grab handle (or on anything the content marks with [raftDrawerDragArea], such as its head) moves
 * it, and on release it settles at the nearest detent, or the next one in the direction of a
 * fling; below the lowest one it closes ([onDismissRequest]). A list in the content marked with
 * [raftDrawerNestedScroll] hands a drag to the drawer too (raft-ui: below the tallest detent a drag
 * up on the body raises the sheet; at the list's top a drag down lowers or closes it). The surface
 * is as tall as it shows, from the lowest detent up; dragged below the lowest it keeps that height
 * and moves down. The scrim fades as it is dragged below the lowest detent
 * (`--drawer-swipe-progress`). Where a release goes is the anchored drag primitive's choice
 * ([raftAnchoredDragTarget]: the release velocity picks the detent), but settling there takes the
 * drawer's slide (240ms, `ease-slide`; at once with reduced motion), not the primitive's spring:
 * raft-ui's drawer settles between snap points with that transition (drawer.recipe.ts
 * `duration-240 ease-(--drawer-ease)`), and a spring would part the two. No detent change vibrates. The sheet still keeps a close control, Back or a
 * button, never only the gesture (Drawer Accessibility); Back that steps back inside the content
 * (a sub-page) is the content's own back handler, composed in the drawer.
 *
 * It is at most [RaftDrawerDefaults.MaxWidth] wide, and [content] fills it under the grab handle
 * ([RaftSheetGrabHandle]): it draws its own head. [fill] is the surface's layer: raft-ui's
 * `layer-popover`, or [RaftDrawerFill.Canvas] for content that is all on the canvas, so the grab
 * handle's strip is the same opaque layer as the rest. A panel in a sheet paints its head on the
 * sheet's `layer-popover` (raft-ui 0.105.1, raft-design #1451), so it takes the default fill.
 * [clearNavigationBar] false leaves the home indicator and the keyboard to [content] (a
 * conversation whose composer already pads for both); true pads the surface for them.
 * [overlay] is drawn over the whole window, above the scrim and the surface (a notification
 * banner that must stay on top while the drawer is open). [keepsHostKeyboard] leaves the page's
 * keyboard up under a drawer with no text field of its own ([RaftWindowDialogProperties]).
 *
 * When accepting a drag-to-dismiss in [onDismissRequest], flip [visible] to `false` synchronously
 * inside the callback so the drawer finishes closing immediately without waiting for the 180ms exit
 * transition; leaving [visible] `true` treats the dismiss as rejected and slides the sheet back to
 * its detent.
 *
 * [dismissByDragEnabled] false keeps a drag (on the handle, a drag area or a list handing its
 * overscroll over) from closing the drawer: it still moves between detents, but never below the
 * lowest, and a fling down from there stays. Back, the scrim and the content's own close stay as
 * they are. Pass false while dismissing would throw away something the reader is in the middle of
 * (a text selection in the sheet), so a drag meant for the content never closes it.
 */
@Composable
fun RaftDrawer(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    clearNavigationBar: Boolean = true,
    visible: Boolean = true,
    onHidden: () -> Unit = {},
    overlay: @Composable BoxScope.() -> Unit = {},
    state: RaftDrawerState? = null,
    fill: RaftDrawerFill = RaftDrawerFill.Popover,
    keepsHostKeyboard: Boolean = false,
    dismissByDragEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reducedMotion = rememberRaftReducedMotion()
    state?.reducedMotion = reducedMotion
    state?.dismissByDragEnabled = dismissByDragEnabled
    // Launch recovery on a scope independent of the LaunchedEffect key: animateTo clears
    // dismissedByDrag on its first line, which changes the LaunchedEffect key and would cancel an
    // animation launched directly inside the effect.
    val recoverScope = rememberCoroutineScope()
    val recoverJobHolder = remember { arrayOfNulls<Job>(1) }
    DisposableEffect(state) {
        onDispose {
            recoverJobHolder[0]?.cancel()
            recoverJobHolder[0] = null
        }
    }
    LaunchedEffect(visible, state, state?.dismissedByDrag) {
        if (!visible) {
            recoverJobHolder[0]?.cancel()
            recoverJobHolder[0] = null
        } else if (state?.dismissedByDrag == true) {
            recoverJobHolder[0]?.cancel()
            recoverJobHolder[0] = recoverScope.launch { state.animateTo(state.restingDetent()) }
        }
    }
    RaftSheetWindow(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        slideMotion = true,
        visible = visible,
        onHidden = onHidden,
        alreadyHidden = { state?.dismissedByDrag == true },
        overlay = overlay,
        capHeight = state == null,
        scrimAlpha = { state?.dismissProgress ?: 1f },
        keepsHostKeyboard = keepsHostKeyboard,
    ) { surfaceModifier ->
        RaftDrawerSurfaceImpl(surfaceModifier, clearNavigationBar, fill, state, onDismissRequest, content)
    }
}

/** The layer a [RaftDrawer]'s surface is filled with. */
enum class RaftDrawerFill {
    /** raft-ui's Drawer: `layer-popover`. */
    Popover,

    /** `layer-canvas`: a panel whose head and body are on the canvas fills its whole sheet with it. */
    Canvas,
}

/**
 * A height a [RaftDrawer] with a [RaftDrawerState] rests at: raft-ui Drawer's snap point (Base UI
 * Drawer `snapPoints`). Heights are of the drawer's window under the status bar (web: of the
 * viewport) and never more than all of it.
 */
@Immutable
sealed interface RaftDrawerDetent {
    /** [fraction] of the window's height (a web snap point from 0 to 1, such as `0.48`). */
    @Immutable
    data class Fraction(val fraction: Float) : RaftDrawerDetent {
        init {
            require(fraction > 0f && fraction <= 1f) { "A detent is more than 0 and at most 1 of the window: $fraction" }
        }
    }

    /** A fixed height (a web snap point in `px` or `rem`, such as `'20rem'`). */
    @Immutable
    data class Height(val height: Dp) : RaftDrawerDetent {
        init {
            require(height > 0.dp) { "A detent is taller than 0: $height" }
        }
    }

    companion object {
        /** 82% of the window (web `--drawer-content-height: 82vh`): a drawer's own height, where it opens. */
        val Default: RaftDrawerDetent = Fraction(RaftDrawerDefaultFraction)

        /** The whole window under the status bar. */
        val Full: RaftDrawerDetent = Fraction(1f)
    }
}

/** raft-ui's bottom sheet: 82% of the window (raftSheetConstraints). */
private const val RaftDrawerDefaultFraction = 0.82f

/**
 * [detent]'s height in px in a window [windowPx] tall. A fraction is floored to a whole px, as
 * [raftSheetConstraints] floors the 82% of a drawer without detents, so the two match.
 */
internal fun raftDrawerDetentPx(detent: RaftDrawerDetent, windowPx: Float, density: Density): Float =
    when (detent) {
        is RaftDrawerDetent.Fraction -> (windowPx * detent.fraction).toInt().toFloat()
        is RaftDrawerDetent.Height -> with(density) { detent.height.toPx() }
    }.coerceIn(0f, windowPx)

/**
 * Where a [RaftDrawer] with detents rests ([detent]) and how far it is dragged: raft-ui Drawer's
 * `snapPoints` ([detents]), `snapPoint` ([detent]) and `onSnapPointChange` (read [detent], which
 * is snapshot state). Remember one per opening ([rememberRaftDrawerState]).
 *
 * The default detents are [RaftDrawerDetent.Default] and [RaftDrawerDetent.Full] (82% and the whole
 * window), opening at the first. [detents] may change while open (a sub-page that keeps the
 * drawer at one height, as the web message sheet's Select Text): set them, then [animateTo] one of
 * them. Moving between detents never vibrates (raft-design haptics: drawer detents are silent).
 */
@Stable
class RaftDrawerState(
    detents: List<RaftDrawerDetent> = listOf(RaftDrawerDetent.Default, RaftDrawerDetent.Full),
    initialDetent: RaftDrawerDetent = detents.first(),
) {
    /** The heights it rests at, in any order (the drawer sorts them by height). */
    var detents: List<RaftDrawerDetent> by mutableStateOf(checkedDetents(detents))
        private set

    /** The detent it rests at (or last rested at, while a drag or a settle is under way). */
    var detent: RaftDrawerDetent by mutableStateOf(initialDetent)
        private set

    init {
        require(initialDetent in detents) { "initialDetent $initialDetent is not one of $detents" }
    }

    /** The visible height in px while a drag or a settle holds it; null at rest. */
    private var heldExtent: Float? by mutableStateOf(null)

    // The window's height and density, written by the surface's layout (not snapshot state:
    // nothing reads them to recompose, and the layout that writes them reads [extent] in the same
    // pass), and whether the reader asked for less motion, written by the drawer.
    internal var windowPx: Float = 0f
    internal var density: Density = Density(1f)
    internal var reducedMotion: Boolean = false

    /**
     * Whether a drag may take it below the lowest detent and close it ([RaftDrawer]'s
     * `dismissByDragEnabled`, written by the drawer). False: a drag stops at the lowest detent and
     * a release never closes.
     */
    var dismissByDragEnabled: Boolean = true
        internal set

    /**
     * The height of the drawer's window under the status bar, in px, as its last layout measured
     * it (0 before the first): what a [RaftDrawerDetent.Fraction] is a fraction of. Not snapshot
     * state; read it where the drawer's content is laid out (an `onGloballyPositioned`).
     */
    val windowHeightPx: Float get() = windowPx

    /**
     * Rests at [target], one of [detents], at once, without the slide: a detent whose height
     * follows the content (the message sheet's fitted Compact) moving with it. A drag or a settle
     * under way keeps its height; the new [detent] is where it returns.
     */
    fun snapTo(target: RaftDrawerDetent) {
        require(target in detents) { "$target is not one of $detents" }
        detent = target
    }

    /** Replaces the heights it rests at; [animateTo] one of them next if [detent] is not among them. */
    fun updateDetents(detents: List<RaftDrawerDetent>) {
        this.detents = checkedDetents(detents)
    }

    internal fun anchorPx(target: RaftDrawerDetent): Float = raftDrawerDetentPx(target, windowPx, density)

    /** The detents' heights in px, lowest first. */
    internal fun stopsPx(): List<Float> = detents.map(::anchorPx).sorted()

    /** The lowest detent's height: the surface is never shorter, and a drag below it moves it down. */
    internal val lowestPx: Float get() = stopsPx().first()

    /** The highest detent's height: it is never dragged taller. */
    internal val highestPx: Float get() = stopsPx().last()

    /** How much of the sheet shows, in px: 0 dismissed, up to [highestPx]. */
    internal val extent: Float get() = heldExtent ?: anchorPx(detent)

    /** 1 at the lowest detent or above, falling to 0 as it is dragged down to dismissed. */
    internal val dismissProgress: Float
        get() = lowestPx.let { lowest -> if (lowest <= 0f) 1f else (extent / lowest).coerceIn(0f, 1f) }

    /** True once [settle] finished animating the sheet completely off-screen to 0px. */
    internal var dismissedByDrag: Boolean by mutableStateOf(false)
        private set

    internal val draggable = DraggableState { deltaDown -> moveBy(deltaDown) }

    /**
     * Moves it [deltaDown] px down (negative: up), within closed and the highest detent; with
     * [dismissByDragEnabled] false, never lower than the lowest detent (or than it already is, if a
     * drag had it lower when dismissing was turned off).
     */
    internal fun moveBy(deltaDown: Float) {
        dismissedByDrag = false
        val top = max(highestPx, 0f)
        val floor = if (dismissByDragEnabled) 0f else minOf(lowestPx, extent).coerceIn(0f, top)
        heldExtent = (extent - deltaDown).coerceIn(floor, top)
    }

    /** [detent] if it is still one of [detents], else the lowest of them (where a rejected drag-to-dismiss returns). */
    internal fun restingDetent(): RaftDrawerDetent =
        if (detent in detents) detent else detents.minBy(::anchorPx)

    /** Moves to [target], one of [detents], with the drawer's slide (240ms, `ease-slide`), cancelling a settle. */
    suspend fun animateTo(target: RaftDrawerDetent) {
        require(target in detents) { "$target is not one of $detents" }
        dismissedByDrag = false
        if (windowPx > 0f) animateExtentTo(anchorPx(target))
        detent = target
        heldExtent = null
    }

    /** Slides to [px] visible (at once with reduced motion); a drag (user input) takes over from it. */
    internal suspend fun animateExtentTo(px: Float) {
        draggable.drag(MutatePriority.Default) {
            var previous = extent
            if (reducedMotion) {
                dragBy(previous - px)
                return@drag
            }
            animate(previous, px, animationSpec = tween(RaftSheetSlideInMillis, easing = RaftMotion.EaseSlide)) { value, _ ->
                dragBy(previous - value)
                previous = value
            }
        }
    }

    /**
     * Settles after a drag released at [velocityDown] px/s (positive down); true when it closes.
     * With [dismissByDragEnabled] false it never closes: where it would, it returns to the lowest detent.
     */
    internal suspend fun settle(velocityDown: Float, flingPx: Float): Boolean {
        val byHeight = detents.sortedBy(::anchorPx)
        val stop =
            raftDrawerSettle(extent, velocityDown, byHeight.map(::anchorPx), flingPx)
                .let { if (it < 0 && !dismissByDragEnabled) 0 else it }
        if (stop < 0) {
            animateExtentTo(0f)
            dismissedByDrag = true
            return true
        }
        animateTo(byHeight[stop])
        return false
    }

    private companion object {
        fun checkedDetents(detents: List<RaftDrawerDetent>): List<RaftDrawerDetent> {
            require(detents.isNotEmpty()) { "A drawer with a state has at least one detent" }
            return detents.toList()
        }
    }
}

/** A [RaftDrawerState] for one opening of the drawer. */
@Composable
fun rememberRaftDrawerState(
    detents: List<RaftDrawerDetent> = listOf(RaftDrawerDetent.Default, RaftDrawerDetent.Full),
    initialDetent: RaftDrawerDetent = detents.first(),
): RaftDrawerState = remember { RaftDrawerState(detents, initialDetent) }

/**
 * Where a drawer released with [extent] px showing goes, as an index into [stops] (the detents'
 * heights, lowest first), or -1 to close. The anchored drag primitive's choice
 * ([raftAnchoredDragTarget], #proj-mobile:#540) over closed (0) and the stops: a fling at least
 * [flingPx] px/s fast goes to the next stop in its direction (down from the lowest detent: closed;
 * from within [RaftDrawerFlingLeavesDetentPx] of a detent, the one after it); a slower release to
 * the nearest of closed and the stops (so it closes once dragged more than half of the lowest
 * detent down).
 */
internal fun raftDrawerSettle(
    extent: Float,
    velocityDown: Float,
    stops: List<Float>,
    flingPx: Float,
): Int =
    // Closed is the anchor at 0, before the detents; the primitive measures velocity up (taller).
    raftAnchoredDragTarget(
        offset = extent,
        velocity = -velocityDown,
        anchors = listOf(0f) + stops,
        flingVelocityPx = flingPx,
        flingLeavesAnchorPx = RaftDrawerFlingLeavesDetentPx,
    ) - 1

/** A fling released this close to a detent (px) leaves it for the next one rather than staying. */
private const val RaftDrawerFlingLeavesDetentPx = 1f

/**
 * Marks a part of a [RaftDrawer]'s content as a place to drag the sheet from (its head; the grab
 * handle always is). Nothing inside a drawer without detents, or outside a drawer.
 */
@Composable
fun Modifier.raftDrawerDragArea(): Modifier = this.then(LocalRaftDrawerDragArea.current)

/**
 * What a [RaftDrawer]'s surface adds around its content, in px: [topPx] the grab handle's strip
 * above it, [bottomPx] the bottom safe area it pads below it (0 with `clearNavigationBar = false`).
 * A content that sizes its detent to itself (web `measureActions`: the rows, the body's padding
 * and the safe area) adds them.
 */
@Immutable
data class RaftDrawerChrome(val topPx: Int, val bottomPx: Int)

/** The [RaftDrawerChrome] of the drawer the content is in; zero outside one. */
val LocalRaftDrawerChrome = staticCompositionLocalOf { RaftDrawerChrome(0, 0) }

private val LocalRaftDrawerDragArea = staticCompositionLocalOf<Modifier> { Modifier }

/**
 * Marks a scrolling list in a [RaftDrawer]'s content (put it before the `verticalScroll`) as
 * raft-ui's sheet body: below the drawer's tallest detent a drag up raises the drawer before the
 * list scrolls, and once the list is at its top a drag down lowers the drawer or closes it; on
 * release the drawer settles as after a drag on its handle. Nothing inside a drawer without
 * detents, or outside a drawer.
 */
@Composable
fun Modifier.raftDrawerNestedScroll(): Modifier = this.then(LocalRaftDrawerNestedScroll.current)

private val LocalRaftDrawerNestedScroll = staticCompositionLocalOf<Modifier> { Modifier }

/** [RaftDrawerState]'s hand-off with a list in the drawer ([raftDrawerNestedScroll]). */
private class RaftDrawerNestedScrollConnection(
    private val state: RaftDrawerState,
    private val flingPx: Float,
    private val dismiss: () -> Unit,
) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        // A drag up below the tallest detent raises the drawer before the list scrolls.
        if (source == NestedScrollSource.UserInput && available.y < 0f && state.extent < state.highestPx - 0.5f) {
            val before = state.extent
            state.moveBy(available.y)
            return Offset(0f, -(state.extent - before))
        }
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // A drag down that the list can no longer take (it is at its top) lowers the drawer.
        if (source == NestedScrollSource.UserInput && available.y > 0f) {
            val before = state.extent
            state.moveBy(available.y)
            return Offset(0f, before - state.extent)
        }
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        // A fling up while the drawer is being raised settles it rather than flinging the list.
        if (state.extent < state.highestPx - 1f && available.y < -flingPx) {
            if (state.settle(available.y, flingPx)) dismiss()
            return available
        }
        return Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        // Settle only when the drag moved the drawer off its detent: what is left of a fling that
        // scrolled the list back to its top must not lower it.
        if (abs(state.extent - state.anchorPx(state.detent)) > 1f) {
            if (state.settle(available.y, flingPx)) dismiss()
            return available
        }
        return Velocity.Zero
    }
}

/**
 * [RaftDrawer]'s surface without its window, for fixtures: [fill] (`layer-popover` by default),
 * the dialog radius on its top corners, the `line-seam` ring, clipped to its shape. It fills the
 * height it is given (the window gives it 82%); a fixture gives it one.
 */
@Composable
fun RaftDrawerSurface(
    modifier: Modifier = Modifier,
    fill: RaftDrawerFill = RaftDrawerFill.Popover,
    content: @Composable ColumnScope.() -> Unit,
) = RaftDrawerSurfaceImpl(modifier, clearNavigationBar = false, fill = fill, state = null, onDismissRequest = {}, content = content)

@Composable
internal fun RaftDrawerSurfaceImpl(
    modifier: Modifier,
    clearNavigationBar: Boolean,
    fill: RaftDrawerFill,
    state: RaftDrawerState?,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = RaftTheme.colors
    val fillColor: Color = if (fill == RaftDrawerFill.Canvas) colors.layerCanvas else colors.layerPopover
    val dismiss by rememberUpdatedState(onDismissRequest)
    val flingPx = with(LocalDensity.current) { RaftAnchoredDragFlingVelocity.toPx() }
    val navigationBarInsets = rememberRaftStableWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
    val dragArea =
        if (state == null) {
            Modifier
        } else {
            Modifier.draggable(
                state = state.draggable,
                orientation = Orientation.Vertical,
                onDragStopped = { velocity -> if (state.settle(velocity, flingPx)) dismiss() },
            )
        }
    val nestedScroll =
        if (state == null) {
            Modifier
        } else {
            val connection = remember(state, flingPx) { RaftDrawerNestedScrollConnection(state, flingPx) { dismiss() } }
            Modifier.nestedScroll(connection)
        }
    val density = LocalDensity.current
    val chrome =
        RaftDrawerChrome(
            topPx = with(density) { RaftDrawerDefaults.GrabHandleHeight.roundToPx() },
            bottomPx = if (clearNavigationBar) navigationBarInsets.getBottom(density) else 0,
        )
    CompositionLocalProvider(
        LocalRaftContentColor provides colors.foreground,
        LocalRaftSurfaceColor provides fillColor,
        LocalRaftDrawerChrome provides chrome,
        LocalRaftDrawerDragArea provides dragArea,
        LocalRaftDrawerNestedScroll provides nestedScroll,
    ) {
        Column(
            modifier
                .then(if (state == null) Modifier else Modifier.raftDrawerSnapLayout(state))
                .widthIn(max = RaftDrawerDefaults.MaxWidth)
                .fillMaxWidth()
                // After the window's 82% cap (or the detent layout's height): the surface takes all of it.
                .fillMaxHeight()
                .raftOverlaySurface(fillColor, colors.lineSeam, RaftTheme.isDark, RaftRadius.Dialog, 0.dp)
                .then(if (clearNavigationBar) Modifier.windowInsetsPadding(navigationBarInsets) else Modifier),
        ) {
            RaftSheetGrabHandle(Modifier.raftDrawerDragArea())
            content()
        }
    }
}

/**
 * The detent layout: given the whole height under the status bar, the surface is as tall as it
 * shows ([RaftDrawerState.extent]) from the lowest detent up to the highest; dragged below the
 * lowest it keeps that height and moves down instead, so the content's bottom (a composer) goes
 * down with it rather than being cut. Reads the extent in layout only: a drag relayouts, nothing
 * recomposes.
 */
private fun Modifier.raftDrawerSnapLayout(state: RaftDrawerState): Modifier =
    layout { measurable, constraints ->
        if (!constraints.hasBoundedHeight) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        state.windowPx = constraints.maxHeight.toFloat()
        state.density = Density(density, fontScale)
        val lowest = state.lowestPx
        val extent = state.extent
        val height = max(extent, lowest).coerceAtMost(state.highestPx).roundToInt()
        val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(placeable.width, height) {
            placeable.place(0, (lowest - extent).coerceAtLeast(0f).roundToInt())
        }
    }

/**
 * raft-ui `DrawerSwipeHandle` (0.57.2, raft-design #944): every bottom sheet has a grab handle at
 * its top edge (Drawer Rules: "Give every bottom sheet a grab handle"; Shape: round ends, as the
 * iOS grabber and Material's drag handle). A 16dp strip (`h-4`) holding a 36 x 4dp bar in
 * `line-seam` with round ends, 6dp from the top (`before:top-1.5 before:h-1 before:w-9`),
 * centred. It is drawn only, with no semantics (`aria-hidden`). On a [RaftDrawer] with detents
 * the strip drags the sheet; elsewhere (a [RaftSheet]) swipe to dismiss is not ported: the sheet
 * keeps its ×, Back or a button.
 */
@Composable
internal fun RaftSheetGrabHandle(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(RaftDrawerDefaults.GrabHandleHeight), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier
                .padding(top = 6.dp)
                .size(width = 36.dp, height = 4.dp)
                .background(RaftTheme.colors.lineSeam, CircleShape),
        )
    }
}

/** Metrics of [RaftDrawer]. */
object RaftDrawerDefaults {
    /** The widest the drawer gets: [RaftSheet]'s 448dp, so a wide window keeps a phone-wide sheet. */
    val MaxWidth = 448.dp

    /** [RaftSheetGrabHandle]'s strip at the top of every bottom sheet (`h-4`). */
    val GrabHandleHeight = 16.dp
}
