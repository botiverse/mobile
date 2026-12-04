package build.raft.designsystem.gesture

import androidx.compose.animation.core.animate
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.haptics.RaftThresholdHaptic
import build.raft.designsystem.haptics.rememberRaftThresholdHaptic
import build.raft.designsystem.motion.RaftSpring
import build.raft.designsystem.motion.rememberRaftReducedMotion
import kotlin.math.abs

/**
 * A release at least this fast (per second) along the drag goes to the next anchor in its
 * direction instead of the nearest one. The swipe row's flick (raft-design #785) and the drawer's.
 */
val RaftAnchoredDragFlingVelocity: Dp = 400.dp

/**
 * Where a drag released at [offset] px with [velocity] px/s (positive toward larger offsets) goes,
 * as an index into [anchors] (offsets in px, ascending):
 *
 * - at least [flingVelocityPx] fast: the nearest anchor at or beyond [offset] in the direction of
 *   [velocity]; past the last anchor that way, the last one;
 * - slower: the nearest anchor (so past the halfway point between two anchors, the farther one).
 *
 * Compose's `AnchoredDraggable` and UIKit's paging decide the same way. A component whose release
 * has its own rule (a swipe that acts past 60%) decides itself and calls
 * [RaftAnchoredDragState.animateTo].
 *
 * [flingLeavesAnchorPx] is for a drag that rests on an anchor and is flicked from there: null (a
 * row) keeps a fling released on an anchor there; a distance (a drawer's detents, 1px) sends a fling
 * released within it of an anchor on to the next anchor strictly beyond, so a flick from a detent
 * steps to the next one even when the finger barely moved the sheet.
 */
fun raftAnchoredDragTarget(
    offset: Float,
    velocity: Float,
    anchors: List<Float>,
    flingVelocityPx: Float,
    flingLeavesAnchorPx: Float? = null,
): Int {
    require(anchors.isNotEmpty()) { "An anchored drag has at least one anchor" }
    if (abs(velocity) >= flingVelocityPx && velocity != 0f) {
        return if (velocity > 0f) {
            val next =
                if (flingLeavesAnchorPx == null) {
                    anchors.indexOfFirst { it >= offset }
                } else {
                    anchors.indexOfFirst { it > offset + flingLeavesAnchorPx }
                }
            if (next < 0) anchors.lastIndex else next
        } else {
            val next =
                if (flingLeavesAnchorPx == null) {
                    anchors.indexOfLast { it <= offset }
                } else {
                    anchors.indexOfLast { it < offset - flingLeavesAnchorPx }
                }
            if (next < 0) 0 else next
        }
    }
    return anchors.indices.minBy { abs(anchors[it] - offset) }
}

/**
 * The distance and trigger of an anchored drag at [offset] px for the threshold haptic: on the
 * positive side [positiveThresholdPx], on the negative side [negativeThresholdPx], each measured
 * from 0 (the drag's rest). [Float.POSITIVE_INFINITY] (or 0) on a side: no trigger there.
 */
internal fun raftAnchoredDragThresholdDistance(
    offset: Float,
    positiveThresholdPx: Float,
    negativeThresholdPx: Float,
): Pair<Float, Float> =
    if (offset >= 0f) offset to positiveThresholdPx else -offset to negativeThresholdPx

/**
 * An anchored drag: a finger moves something along one axis between resting points (anchors, keyed
 * by [T]), it may pass a trigger on the way (threshold), and on release it settles on an anchor with
 * a spring that starts from the release velocity. The shape behind a row swiped to its buttons, a
 * pull that refreshes, a sheet between detents, a drawer and a back swipe
 * (https://raft-design.botiverse.build/design/foundations/haptics, `threshold`).
 *
 * - [offset] is the drag's position in px; 0 is its rest (where the thresholds are measured from).
 *   A finger moves it within [minOffset]..[maxOffset] (the anchors' span by default).
 * - The threshold: a drag that crosses [positiveThresholdPx] (or, below 0, [negativeThresholdPx])
 *   plays [build.raft.designsystem.haptics.RaftHaptics.threshold] once, on the move that crosses it,
 *   never on release; it does not buzz again until the drag has gone the design system's 12dp dead
 *   zone ([build.raft.designsystem.haptics.RaftThresholdHysteresis]) back under it.
 *   [isPastThreshold] follows the same gate, so an armed look agrees with the buzz. A settle that
 *   swings past the line does not buzz: only a finger does.
 * - [settle] picks the anchor ([raftAnchoredDragTarget]) and springs there ([settleSpring],
 *   [RaftSpring.Default] by default) from the release velocity; with reduced motion it jumps.
 *   A new drag catches a settle where it is.
 *
 * In a composable, [rememberRaftAnchoredDragState] with [Modifier.raftAnchoredDrag].
 */
@Stable
class RaftAnchoredDragState<T>(
    anchors: Map<T, Float>,
    initial: T,
    private val thresholdHaptic: RaftThresholdHaptic? = null,
    var settleSpring: RaftSpring = RaftSpring.Default,
) {
    /** The anchors' offsets, in px. Set again when the layout changes (a row's width). */
    var anchors: Map<T, Float> = checked(anchors)
        set(value) {
            field = checked(value)
        }

    /** Where a finger can take [offset] below 0; null: the lowest anchor. */
    var minOffset: Float? = null

    /** Where a finger can take [offset] above 0; null: the highest anchor. */
    var maxOffset: Float? = null

    /** The trigger above 0, in px ([Float.POSITIVE_INFINITY]: none). */
    var positiveThresholdPx: Float = Float.POSITIVE_INFINITY

    /** The trigger below 0, as a distance in px ([Float.POSITIVE_INFINITY]: none). */
    var negativeThresholdPx: Float = Float.POSITIVE_INFINITY

    /** With reduced motion a settle jumps to its anchor. */
    var reducedMotion: Boolean = false

    /** The drag's position, in px. */
    var offset: Float by mutableFloatStateOf(anchors.getValue(initial))
        private set

    /** The anchor it rests on, or is settling toward. */
    var current: T by mutableStateOf(initial)
        private set

    /** A finger is moving it. */
    var isDragging: Boolean by mutableStateOf(false)
        private set

    /** The drag is past its threshold now (see the class). */
    var isPastThreshold: Boolean by mutableStateOf(false)
        private set

    private var settling = false

    /** The [DraggableState] behind [Modifier.raftAnchoredDrag]: each delta moves [offset]. */
    val draggableState: DraggableState = DraggableState { delta -> applyDelta(delta) }

    /** A finger went down on it: no buzz where it starts, even past the threshold; warms iOS's generator. */
    fun onDragStarted() {
        isDragging = true
        val (distance, threshold) = raftAnchoredDragThresholdDistance(offset, positiveThresholdPx, negativeThresholdPx)
        thresholdHaptic?.start(distance, threshold)
        isPastThreshold = thresholdHaptic?.isPast ?: (threshold > 0f && distance >= threshold)
    }

    /** Moves it [delta] px (a finger's move), within [minOffset]..[maxOffset]. Returns the part it moved. */
    fun dispatchDelta(delta: Float): Float = applyDelta(delta)

    private fun applyDelta(delta: Float): Float {
        val low = minOffset ?: anchors.values.min()
        val high = maxOffset ?: anchors.values.max()
        val previous = offset
        offset = (offset + delta).coerceIn(minOf(low, high), maxOf(low, high))
        if (!settling) {
            val (distance, threshold) = raftAnchoredDragThresholdDistance(offset, positiveThresholdPx, negativeThresholdPx)
            if (thresholdHaptic != null) {
                thresholdHaptic.update(distance, threshold)
                isPastThreshold = thresholdHaptic.isPast
            } else {
                isPastThreshold = threshold > 0f && distance >= threshold
            }
        }
        return offset - previous
    }

    /**
     * The finger let go at [velocity] px/s: settles on the anchor [raftAnchoredDragTarget] picks
     * ([flingVelocityPx]: [RaftAnchoredDragFlingVelocity] in px) and returns it. Read
     * [isPastThreshold] before calling it to act on a release past the trigger.
     */
    suspend fun settle(velocity: Float, flingVelocityPx: Float): T {
        isDragging = false
        val entries = anchors.entries.sortedBy { it.value }
        val index = raftAnchoredDragTarget(offset, velocity, entries.map { it.value }, flingVelocityPx)
        val target = entries[index].key
        animateTo(target, velocity)
        return target
    }

    /**
     * Springs to [target] from [velocity] px/s ([settleSpring]; at once with reduced motion). A
     * finger's drag takes over from it.
     */
    suspend fun animateTo(target: T, velocity: Float = 0f) {
        val to = anchors.getValue(target)
        current = target
        isDragging = false
        thresholdHaptic?.reset()
        isPastThreshold = false
        draggableState.drag(MutatePriority.Default) {
            settling = true
            try {
                if (reducedMotion) {
                    dragBy(to - offset)
                } else {
                    animate(offset, to, velocity, settleSpring.spec()) { value, _ -> dragBy(value - offset) }
                }
            } finally {
                settling = false
            }
        }
    }

    /** Jumps to [target] (a layout change, a state the caller restores). */
    suspend fun snapTo(target: T) {
        val to = anchors.getValue(target)
        current = target
        thresholdHaptic?.reset()
        isPastThreshold = false
        draggableState.drag(MutatePriority.PreventUserInput) {
            settling = true
            try {
                dragBy(to - offset)
            } finally {
                settling = false
            }
        }
    }

    private companion object {
        fun <T> checked(anchors: Map<T, Float>): Map<T, Float> {
            require(anchors.isNotEmpty()) { "An anchored drag has at least one anchor" }
            return anchors.toMap()
        }
    }
}

/**
 * A [RaftAnchoredDragState] on this view's haptics, with the design system's threshold dead zone
 * and the reader's reduced-motion setting. [anchors] and the thresholds can change on every
 * composition (a measured width); the state keeps its position.
 */
@Composable
fun <T> rememberRaftAnchoredDragState(
    anchors: Map<T, Float>,
    initial: T,
    positiveThresholdPx: Float = Float.POSITIVE_INFINITY,
    negativeThresholdPx: Float = Float.POSITIVE_INFINITY,
    settleSpring: RaftSpring = RaftSpring.Default,
): RaftAnchoredDragState<T> {
    val thresholdHaptic = rememberRaftThresholdHaptic()
    val reducedMotion = rememberRaftReducedMotion()
    val state = remember(thresholdHaptic) { RaftAnchoredDragState(anchors, initial, thresholdHaptic, settleSpring) }
    SideEffect {
        state.anchors = anchors
        state.positiveThresholdPx = positiveThresholdPx
        state.negativeThresholdPx = negativeThresholdPx
        state.settleSpring = settleSpring
        state.reducedMotion = reducedMotion
    }
    return state
}

/**
 * Lets a finger drag [state] along [orientation] (positive: right, or down); on release it settles
 * ([RaftAnchoredDragState.settle]) unless [onRelease] decides otherwise. [reverseDirection] flips
 * the axis (a row in a right-to-left layout).
 */
@Composable
fun <T> Modifier.raftAnchoredDrag(
    state: RaftAnchoredDragState<T>,
    orientation: Orientation,
    enabled: Boolean = true,
    reverseDirection: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
    onRelease: (suspend (velocity: Float) -> Unit)? = null,
): Modifier {
    val flingPx = with(LocalDensity.current) { RaftAnchoredDragFlingVelocity.toPx() }
    return draggable(
        state = state.draggableState,
        orientation = orientation,
        enabled = enabled,
        interactionSource = interactionSource,
        reverseDirection = reverseDirection,
        onDragStarted = { state.onDragStarted() },
        onDragStopped = { velocity ->
            if (onRelease != null) onRelease(velocity) else state.settle(velocity, flingPx)
        },
    )
}
