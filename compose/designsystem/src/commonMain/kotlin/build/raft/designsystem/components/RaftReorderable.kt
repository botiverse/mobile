package build.raft.designsystem.components

import build.raft.designsystem.haptics.rememberRaftHaptics
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import kotlin.coroutines.cancellation.CancellationException

// raft-ui "Dragging on a touch screen" (design/foundations/states.md; lib/touch-drag.ts
// `useHoldThenMoveTouchSensor`): a finger that holds still on a row for 500ms lifts it; moving
// then drags it, letting go drops it. A move of more than 10px before the hold is up was a
// scroll and moves nothing; a hold let go without moving moves nothing (and picks nothing).
// The lifted row is a card that left its place for a moment: `shadow-float` on the popover
// layer (design/foundations/elevation.md). For a plain Column of keyed rows, inside a
// verticalScroll or not, or a plain Row of keyed tiles ([Orientation.Horizontal], inside a
// horizontalScroll or not: the composer's attachment tray); a LazyColumn keeps its own sort
// overlay.

/** raft-ui touch-drag metrics. */
object RaftReorderDefaults {
    /** `TOUCH_DRAG_HOLD_MS`: the hold that lifts a row, the moment a long-press menu opens. */
    const val HoldMillis: Long = 500L

    /** `TOUCH_DRAG_TOLERANCE_PX`: a finger that moves further during the hold is scrolling. */
    val HoldSlop: Dp = 10.dp

    /**
     * dnd-kit's `activationConstraint: { distance: 6 }` (web SortableRailTabs): in a list that
     * doesn't scroll, a mouse or stylus that moves this far drags the row at once, no hold needed.
     * A finger always waits the [HoldMillis] hold (raft-ui: every touch drag waits the hold).
     */
    val DragDistance: Dp = 6.dp

    /** A lifted row this close to the list's top or bottom (start or end) edge scrolls the list… */
    val EdgeScrollZone: Dp = 40.dp

    /** Reference 60 Hz per-frame step; actual auto-scroll uses [EdgeScrollSpeed] scaled by frame `dt`. */
    val EdgeScrollStep: Dp = 8.dp

    /** …at this speed in dp/second (frame-rate independent across 60/90/120 Hz; equals 8dp/frame at 60 Hz). */
    val EdgeScrollSpeed: Dp = 480.dp
}

/**
 * raft-ui 0.32.2 (raft-design #787): every touch drag waits the [RaftReorderDefaults.HoldMillis]
 * hold. Compose's `detectDragGesturesAfterLongPress` with that hold instead of the platform's long
 * press (400ms on Android), for a drag that doesn't use [raftReorderableItem]. As there, a lift,
 * a consumed event (the list scrolled) or leaving the element before the hold is up ends it.
 */
suspend fun PointerInputScope.raftDetectDragGesturesAfterHold(
    onDragStart: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit,
) {
    awaitEachGesture {
        try {
            val down = awaitFirstDown(requireUnconsumed = false)
            val held = awaitTouchDragHold(down) ?: return@awaitEachGesture
            onDragStart(held.position)
            val ended =
                drag(held.id) {
                    onDrag(it, it.positionChange())
                    it.consume()
                }
            if (ended) {
                currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                onDragEnd()
            } else {
                onDragCancel()
            }
        } catch (c: CancellationException) {
            onDragCancel()
            throw c
        }
    }
}

/** The pointer still down after [RaftReorderDefaults.HoldMillis], or null when the hold ended. */
private suspend fun AwaitPointerEventScope.awaitTouchDragHold(down: PointerInputChange): PointerInputChange? {
    var last = down
    return try {
        withTimeout(RaftReorderDefaults.HoldMillis) {
            var holding = true
            while (holding) {
                val change = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed || change.isConsumed || change.isOutOfBounds(size, extendedTouchPadding)) {
                    holding = false
                } else {
                    last = change
                    if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) holding = false
                }
            }
        }
        null
    } catch (_: PointerEventTimeoutCancellationException) {
        last
    }
}

/**
 * The order of a reorderable list and its lifted row. The rows are keyed by the app's ids; the
 * app owns the order ([sync] it with what the app shows) and gets a changed order back from
 * [drop] or [moveBy] to commit. All positions are pixels. [gap] is the space between rows (a
 * `spacedBy` column); [clampToEnds] keeps the lifted row between the first and last slots (web
 * dnd-kit `restrictToParentElement`). [orientation] is the list's axis: a Column's rows move up
 * and down, a Row's tiles ([Orientation.Horizontal]) move along the reading direction. Every
 * "height", "y", "up" and "down" below is then the tile's extent and position along that axis,
 * start to end.
 */
@Stable
class RaftReorderState(
    initialOrder: List<String> = emptyList(),
    var gap: Float = 0f,
    private val clampToEnds: Boolean = false,
    val orientation: Orientation = Orientation.Vertical,
) {
    /** The rows in the order they show, the lifted row in the slot it would drop into. */
    var order: List<String> by mutableStateOf(initialOrder)
        private set

    /** The row a hold lifted, or null. */
    var liftedKey: String? by mutableStateOf(null)
        private set

    /** How far the lifted row is drawn from its slot (positive is down). */
    var liftedOffset: Float by mutableStateOf(0f)
        private set

    /** The finger's y (x for a Row) in root coordinates while a row is lifted. */
    internal var fingerY: Float = 0f

    /** The scrolling list's top and bottom (left and right) in root coordinates, if any. */
    internal var viewportTop: Float = 0f
    internal var viewportBottom: Float = 0f

    private val heights = mutableMapOf<String, Int>()
    private var orderAtLift: List<String> = initialOrder
    private var pendingOrder: List<String>? = null
    private var committedFrom: List<String>? = null

    val dragging: Boolean get() = liftedKey != null

    /**
     * The app's order changed (a store echo, another device). While a row is lifted the new
     * order waits for the drop, so the rows don't jump under the finger.
     */
    fun sync(incoming: List<String>) {
        // The order this list committed hasn't reached the app yet: the app's old order is
        // stale, not a revert (a failed save comes back after the app took the new one).
        val committed = committedFrom
        if (committed != null) {
            if (incoming == committed) return
            committedFrom = null
        }
        when {
            // A server came or went under the finger: the lifted row's slots are gone.
            dragging && incoming.toSet() != order.toSet() -> {
                cancel()
                order = incoming
            }
            dragging -> pendingOrder = incoming
            incoming != order -> order = incoming
        }
    }

    /** A row's laid-out height: where the rows' slots are. */
    fun setHeight(key: String, height: Int) {
        heights[key] = height
    }

    /** A hold lifted [key]. False when another row is lifted or [key] isn't in the list. */
    fun lift(key: String): Boolean {
        if (dragging || key !in order) return false
        orderAtLift = order
        liftedOffset = 0f
        liftedKey = key
        return true
    }

    /**
     * The lifted row moved by [deltaY]. It takes a neighbour's slot once its leading edge passes
     * the neighbour's middle; the neighbour moves into the slot it left.
     */
    fun dragBy(deltaY: Float) {
        val key = liftedKey ?: return
        liftedOffset += deltaY
        while (true) {
            val index = order.indexOf(key)
            val next = order.getOrNull(index + 1)
            val nextHeight = next?.let { heights[it] }?.takeIf { it > 0 }?.plus(gap)
            if (next != null && nextHeight != null && liftedOffset > nextHeight / 2f) {
                order = order.swapped(index, index + 1)
                liftedOffset -= nextHeight
                continue
            }
            val previous = order.getOrNull(index - 1)
            val previousHeight = previous?.let { heights[it] }?.takeIf { it > 0 }?.plus(gap)
            if (previous != null && previousHeight != null && liftedOffset < -previousHeight / 2f) {
                order = order.swapped(index, index - 1)
                liftedOffset += previousHeight
                continue
            }
            break
        }
        if (clampToEnds) {
            val index = order.indexOf(key)
            if (index == 0 && liftedOffset < 0f) liftedOffset = 0f
            if (index == order.lastIndex && liftedOffset > 0f) liftedOffset = 0f
        }
    }

    /**
     * The keyboard's arrow: the lifted row takes the slot [by] places away (the row there moves
     * into the one it left). False when it can't go that way.
     */
    fun stepLifted(by: Int): Boolean {
        val key = liftedKey ?: return false
        val from = order.indexOf(key)
        val to = from + by
        if (by == 0 || to !in order.indices) return false
        order = order.toMutableList().apply { add(to, removeAt(from)) }
        liftedOffset = 0f
        return true
    }

    /** The finger let go: the new order to commit, or null when nothing moved. */
    fun drop(): List<String>? {
        if (!dragging) return null
        val moved = order.takeIf { it != orderAtLift }
        if (moved != null) committedFrom = orderAtLift
        finish(keepOrder = moved != null)
        return moved
    }

    /** The drag ended without a drop (the list went away, a second finger): the old order back. */
    fun cancel() {
        if (!dragging) return
        order = orderAtLift
        finish(keepOrder = false)
    }

    /**
     * Moves [key] by [by] places (the screen reader's move up / move down): the new order to
     * commit, or null when it can't move that way or a row is lifted.
     */
    fun moveBy(key: String, by: Int): List<String>? {
        if (dragging) return null
        val from = order.indexOf(key)
        val to = from + by
        if (from < 0 || to !in order.indices || by == 0) return null
        val next = order.toMutableList().apply { add(to, removeAt(from)) }
        committedFrom = order
        order = next
        return next
    }

    /** Whether [key] can move by [by] places. */
    fun canMove(key: String, by: Int): Boolean {
        val from = order.indexOf(key)
        return from >= 0 && (from + by) in order.indices && by != 0
    }

    private fun finish(keepOrder: Boolean) {
        liftedKey = null
        liftedOffset = 0f
        // An order that came in while the row was lifted applies now, unless the drop just
        // replaced it (the app's echo of the drop follows).
        pendingOrder?.let { if (!keepOrder) order = it }
        pendingOrder = null
    }
}

/**
 * The screen reader's [moveUpLabel] / [moveDownLabel] actions of the row under [key] (one place
 * toward the start / the end), committing through [onOrderChange]. [raftReorderableItem] adds
 * them itself; use this alone when the node a screen reader focuses is inside the dragged one (a
 * tray tile whose remove button is its own control): pass the item no labels and put this on the
 * focusable part.
 */
@Composable
fun Modifier.raftReorderableActions(
    state: RaftReorderState,
    key: String,
    onOrderChange: (List<String>) -> Unit,
    moveUpLabel: String?,
    moveDownLabel: String?,
): Modifier {
    if (moveUpLabel == null && moveDownLabel == null) return this
    val commit by rememberUpdatedState(onOrderChange)
    // Read here, not in the semantics block, so the actions follow the order.
    val canMoveUp = moveUpLabel != null && state.canMove(key, -1)
    val canMoveDown = moveDownLabel != null && state.canMove(key, 1)
    return semantics {
        val actions = buildList {
            if (canMoveUp && moveUpLabel != null) {
                add(CustomAccessibilityAction(moveUpLabel) { state.moveBy(key, -1)?.let(commit) != null })
            }
            if (canMoveDown && moveDownLabel != null) {
                add(CustomAccessibilityAction(moveDownLabel) { state.moveBy(key, 1)?.let(commit) != null })
            }
        }
        if (actions.isNotEmpty()) customActions = actions
    }
}

private fun List<String>.swapped(a: Int, b: Int): List<String> =
    toMutableList().also {
        val t = it[a]
        it[a] = it[b]
        it[b] = t
    }

private const val EdgeScrollMaxFrameDeltaSeconds: Float = 0.05f

/**
 * Computes the frame-rate-independent pixel step for edge auto-scroll from [speedPxPerSec] and the
 * elapsed [frameDeltaNanos], clamping stalls to 50 ms so a janky frame never teleports the list.
 */
fun raftReorderAutoScrollStepPx(speedPxPerSec: Float, frameDeltaNanos: Long): Float {
    if (!speedPxPerSec.isFinite() || speedPxPerSec <= 0f || frameDeltaNanos <= 0L) return 0f
    val dtSeconds = (frameDeltaNanos / 1_000_000_000f).coerceIn(0f, EdgeScrollMaxFrameDeltaSeconds)
    return speedPxPerSec * dtSeconds
}

/**
 * Which way a lifted row near the list's edge scrolls it: negative up, positive down, 0 none.
 * [fingerY], [top] and [bottom] are in the same coordinates.
 */
fun raftReorderAutoScrollDelta(
    fingerY: Float,
    top: Float,
    bottom: Float,
    zone: Float,
    step: Float,
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
): Float {
    if (bottom <= top || zone <= 0f || step <= 0f) return 0f
    return when {
        fingerY < top + zone && canScrollBackward -> -step
        fingerY > bottom - zone && canScrollForward -> step
        else -> 0f
    }
}

@Composable
fun rememberRaftReorderState(
    order: List<String>,
    gap: Dp = 0.dp,
    clampToEnds: Boolean = false,
    orientation: Orientation = Orientation.Vertical,
): RaftReorderState {
    val gapPx = with(LocalDensity.current) { gap.toPx() }
    val state = remember(clampToEnds, orientation) { RaftReorderState(order, gapPx, clampToEnds, orientation) }
    SideEffect {
        state.gap = gapPx
        state.sync(order)
    }
    return state
}

/**
 * The scrolling list a reorderable column sits in: put it before `verticalScroll(scrollState)`
 * (a Row's: before `horizontalScroll(scrollState)`). While a row is lifted and the finger is near
 * the top or bottom (left or right) edge, the list scrolls and the row stays under the finger.
 */
@Composable
fun Modifier.raftReorderableViewport(state: RaftReorderState, scrollState: ScrollState): Modifier {
    val density = LocalDensity.current
    val zone = with(density) { RaftReorderDefaults.EdgeScrollZone.toPx() }
    val speedPxPerSec = with(density) { RaftReorderDefaults.EdgeScrollSpeed.toPx() }
    val horizontal = state.orientation == Orientation.Horizontal
    // A right-to-left Row scrolls forward to the left: the screen's left edge is its end.
    val mirrored = horizontal && LocalLayoutDirection.current == LayoutDirection.Rtl
    LaunchedEffect(state, state.liftedKey, mirrored) {
        if (state.liftedKey == null) return@LaunchedEffect
        var previousFrameNanos = withFrameNanos { it }
        while (state.dragging) {
            val currentFrameNanos = withFrameNanos { it }
            if (!state.dragging) break
            val step = raftReorderAutoScrollStepPx(speedPxPerSec, currentFrameNanos - previousFrameNanos)
            previousFrameNanos = currentFrameNanos
            val screenDelta =
                raftReorderAutoScrollDelta(
                    fingerY = state.fingerY,
                    top = state.viewportTop,
                    bottom = state.viewportBottom,
                    zone = zone,
                    step = step,
                    canScrollBackward = if (mirrored) scrollState.canScrollForward else scrollState.canScrollBackward,
                    canScrollForward = if (mirrored) scrollState.canScrollBackward else scrollState.canScrollForward,
                )
            val delta = if (mirrored) -screenDelta else screenDelta
            if (delta != 0f) {
                val consumed = scrollState.dispatchRawDelta(delta)
                // The rows moved under a finger that stayed: the lifted row follows the finger.
                if (consumed != 0f) state.dragBy(consumed)
            }
        }
    }
    return onGloballyPositioned {
        val bounds = it.boundsInRoot()
        state.viewportTop = if (horizontal) bounds.left else bounds.top
        state.viewportBottom = if (horizontal) bounds.right else bounds.bottom
    }
}

/**
 * One row of a reorderable column, under [key]: a 500ms hold lifts it (a long-press buzz, a tick at each slot it passes, the
 * `shadow-float` card on `layer-popover`), moving drags it, letting go commits a changed order
 * through [onOrderChange]. A tap stays the row's own click; a hold let go without moving
 * clicks nothing. Screen readers get [moveUpLabel] / [moveDownLabel] actions. Put it first on
 * the row's modifier, before its click.
 *
 * [dragDistance], for a column that doesn't scroll (the app rail): a mouse or stylus that moves
 * that far lifts the row at once, as web dnd-kit's distance constraint, and the hold still lifts
 * it too; events another handler consumed (a long-press tooltip) don't end the hold. A finger
 * never lifts by distance: it waits the hold, and a move past [RaftReorderDefaults.HoldSlop]
 * before it ends it (#proj-mobile:#705). Without [dragDistance] a move past the slop is a scroll
 * and lifts nothing, whatever the pointer.
 *
 * In a Row ([RaftReorderState.orientation] horizontal) [moveUpLabel] moves the tile one place
 * toward the start and [moveDownLabel] toward the end (pass "Move left" / "Move right" for a
 * left-to-right layout). [liftedRadius] is the lifted card's corner radius: the tile's own.
 */
@Composable
fun Modifier.raftReorderableItem(
    state: RaftReorderState,
    key: String,
    onOrderChange: (List<String>) -> Unit,
    moveUpLabel: String? = null,
    moveDownLabel: String? = null,
    enabled: Boolean = true,
    dragDistance: Dp? = null,
    liftedRadius: Dp = RaftRadius.Chip,
): Modifier {
    if (!enabled) return this
    val haptics = rememberRaftHaptics()
    val commit by rememberUpdatedState(onOrderChange)
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val lifted = state.liftedKey == key
    val horizontal = state.orientation == Orientation.Horizontal
    // A right-to-left Row's order runs leftward: a move right on the screen is toward its start.
    val axisSign = if (horizontal && LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val shape = RoundedCornerShape(liftedRadius)
    val colors = RaftTheme.colors
    return this
        .onSizeChanged { state.setHeight(key, if (horizontal) it.width else it.height) }
        .zIndex(if (lifted) 1f else 0f)
        .graphicsLayer {
            val offset = if (state.liftedKey == key) state.liftedOffset * axisSign else 0f
            if (horizontal) translationX = offset else translationY = offset
        }
        .then(
            if (lifted) {
                Modifier.raftFloatShadow(RaftTheme.isDark, liftedRadius).background(colors.layerPopover, shape)
            } else {
                Modifier
            },
        )
        .raftReorderableActions(state, key, onOrderChange, moveUpLabel, moveDownLabel)
        .onGloballyPositioned { coordinates[0] = it }
        .pointerInput(state, key, dragDistance, axisSign) {
            val slop = RaftReorderDefaults.HoldSlop.toPx()
            val liftDistance = dragDistance?.toPx()
            fun root(local: Offset): Offset? = coordinates[0]?.takeIf { it.isAttached }?.localToRoot(local)

            // The finger along the list's axis, on the screen (x for a Row, y for a Column).
            fun rootY(local: Offset): Float? = root(local)?.let { if (horizontal) it.x else it.y }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (state.dragging) return@awaitEachGesture
                // The slop is measured on the screen: once the list scrolls, the row moves with
                // the finger, so the finger barely moves on the row.
                val downRoot = root(down.position) ?: down.position
                // Only a mouse or stylus lifts by distance; a finger waits the hold (#705).
                val instantLift = liftDistance?.takeIf { down.type != PointerType.Touch }
                // The hold: a lift, a move past the slop, a second finger or a consumed event
                // ends it; nothing here is consumed, so taps and scrolls
                // stay the row's and the list's.
                var held = false
                try {
                    withTimeout(RaftReorderDefaults.HoldMillis) {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } > 1) break
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed || (change.isConsumed && liftDistance == null)) break
                            val at = root(change.position) ?: change.position
                            val moved = (at - downRoot).getDistance()
                            if (instantLift != null && moved > instantLift) {
                                held = true
                                break
                            }
                            if (instantLift == null && moved > slop) break
                        }
                    }
                } catch (_: PointerEventTimeoutCancellationException) {
                    held = true
                }
                if (!held || !state.lift(key)) return@awaitEachGesture
                haptics.longPress()
                var lastY = rootY(down.position) ?: 0f
                state.fingerY = lastY
                try {
                    while (true) {
                        // The Initial pass: the row's click and the list's scroll see every
                        // event of a lifted row consumed (no click on the lift, no scroll).
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || event.changes.count { it.pressed } > 1) {
                            state.cancel()
                            break
                        }
                        if (!change.pressed) {
                            state.drop()?.let(commit)
                            break
                        }
                        val y = rootY(change.position) ?: continue
                        state.fingerY = y
                        val before = state.order
                        state.dragBy((y - lastY) * axisSign)
                        // A tick each time the lifted row takes another slot (RaftHaptics.tick).
                        if (state.order != before) haptics.tick()
                        lastY = y
                    }
                } finally {
                    // The gesture was cancelled (the list went away): nothing moves.
                    if (state.liftedKey == key) state.cancel()
                }
            }
        }
}
