package build.raft.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import build.raft.designsystem.gesture.LocalRaftBackSwipeRegions
import build.raft.designsystem.gesture.LocalRaftScrollInProgress
import build.raft.designsystem.gesture.RaftAnchoredDragFlingVelocity
import build.raft.designsystem.gesture.RaftBackSwipeEdgeWidth
import build.raft.designsystem.gesture.raftBackSwipeRegion
import build.raft.designsystem.gesture.raftClaimsHorizontalDragFirst
import build.raft.designsystem.haptics.rememberRaftThresholdHaptic
import build.raft.designsystem.motion.RaftMotion
import build.raft.designsystem.motion.RaftSpring
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * RaftSwipeRow: swipe actions on a list row (raft-design #785 / #793, responsive.md › Touch screens), as in
 * iOS Mail. Extracted from the Activity list (#proj-mobile:#540) with its numbers unchanged.
 *
 * - Toward the start (left in LTR) the row slides away and uncovers its trailing actions at its end: the
 *   first at the outer edge, the rest inward, each [RaftSwipeRowActionWidth] (72dp) wide and the row's
 *   height, icon over word. Released past half their width the row stays open on them; short of that it
 *   springs back ([raftSwipeRowReleaseTarget]); a flick of [RaftSwipeRowFlickVelocity] (400dp/s) opens or
 *   closes by direction.
 * - With a full swipe, pulled past [RaftSwipeRowFullSwipeFraction] (60%) of the row's width the first
 *   action grows over the whole uncovered area, one `threshold` buzz plays on the crossing move (the design
 *   system's threshold haptic, 12dp dead zone), and the release applies it at once: the row slides off,
 *   collapses its height, then calls `onFullSwipe`. Only distance applies it, never a flick.
 * - Toward the end (right in LTR) one leading action at the row's start: the same distances, past 60% the
 *   release applies it ([raftSwipeRowStartReleaseTarget]) and the row springs back where it was.
 * - One row is open at a time: the list holds which ([RaftSwipeSide] via `openSide` / `onOpenChange`). A
 *   tap on the open row closes it rather than reaching the row.
 * - A released row settles with [RaftSwipeRowSettleSpring] from the release velocity; with reduced motion
 *   it jumps.
 *
 * Gesture conflicts:
 *
 * - Edge zones: a drag that starts within the row's edge zone ([raftSwipeRowEdgeZonesPx]) is never
 *   claimed. At the leading edge that is the largest of [RaftSwipeRowMinEdgeInset] (24dp), the platform's
 *   system-gesture inset and, on a host with a full-page back swipe (iOS interactive pop),
 *   [RaftBackSwipeEdgeWidth]; at the trailing edge, the larger of 24dp and the system-gesture inset.
 * - Inside the row, the row claims a drag only on clear horizontal intent ([raftSwipeRowDragDecision]):
 *   past [raftSwipeRowClaimThresholdPx] (twice the touch slop, 16-24dp) AND |dx| > [RaftSwipeRowDominanceRatio]
 *   (2) x |dy|. Any movement past the touch slop that is not on track for that hands the gesture to the list
 *   and locks the swipe out for the rest of that pointer stream ([RaftSwipeRowDragPolicy]).
 * - A touch while the list still flings ([LocalRaftScrollInProgress] at the down) only stops the list.
 * - A pager around the list: the row registers [raftClaimsHorizontalDragFirst] with its claim distance, so
 *   over a row the pager waits until the row has claimed or released.
 * - iOS full-page pop: an open row, and every row with a leading action, registers a back-swipe region
 *   (without its leading [RaftBackSwipeEdgeWidth] strip).
 */

/** Which side of a [RaftSwipeRow] is open: its leading action ([Start]) or its trailing actions ([End]). */
enum class RaftSwipeSide {
    Start,
    End,
}

/**
 * One action a [RaftSwipeRow] uncovers: a cell of [background] with [icon] (drawn in the [foreground] it
 * is given, 18dp) over [label] (caption, semibold, [foreground]). The cells are hidden from accessibility:
 * the row's own menu or custom actions carry the same actions.
 */
@Immutable
class RaftSwipeAction(
    val key: String,
    val label: String,
    val background: Color,
    val foreground: Color,
    val icon: @Composable (tint: Color) -> Unit,
)

/** Width of one uncovered button (raft-design #785: 72px, the row's height, icon over word). */
internal val RaftSwipeRowActionWidth = 72.dp

/** Pulled past this share of the row's width, the full-swipe action covers the uncovered area and the release applies it. */
internal const val RaftSwipeRowFullSwipeFraction = 0.6f

/** Duration of the full-swipe action expanding over the inner actions (shorter than slide-out so it fills the width first). */
internal const val RaftSwipeRowFullSwipeExpandMillis = 140

/** Duration of the row foreground sliding off when the full swipe is committed. */
internal const val RaftSwipeRowSlideOutMillis = 200

/** Duration of the row height collapsing from full height to 0 after an action that removes it. */
internal const val RaftSwipeRowCollapseMillis = 180

/**
 * Grace hold at zero height after firing an action that removes the row, so async store removals (such
 * as the Activity list's object rows) dispose the row without a snap-back flash. If the row still stays
 * in composition past this window (rejected or no-op action), it restores closed cleanly.
 */
internal const val RaftSwipeRowExitHoldMillis = 300L

/** The least edge zone at either side of a row where no drag is claimed (see the header). */
val RaftSwipeRowMinEdgeInset = 24.dp

/** A claim needs |dx| greater than this many times |dy|; with less, the drag is vertical-leaning and scrolls. */
const val RaftSwipeRowDominanceRatio = 2f

/** Bounds of the claim distance: twice the touch slop, kept between these (Android 8dp slop -> 16dp). */
val RaftSwipeRowMinClaimDistance = 16.dp
val RaftSwipeRowMaxClaimDistance = 24.dp

/**
 * How far a drag must go horizontally before the row may claim it: 2 x the platform touch slop, clamped
 * to [minPx]..[maxPx] so a large slop (iOS) does not make the swipe stiff.
 */
fun raftSwipeRowClaimThresholdPx(touchSlopPx: Float, minPx: Float, maxPx: Float): Float =
    (touchSlopPx * 2f).coerceIn(minPx, maxPx)



/**
 * The edge zones (start, end) of a row in pixels, where no drag is claimed: the larger of the minimum
 * inset and the system-gesture inset on each side, and at the start also the host's back-swipe edge
 * ([hostBackSwipeEdgePx], 0 when the host has no full-page back swipe).
 */
fun raftSwipeRowEdgeZonesPx(
    minInsetPx: Float,
    systemGestureStartPx: Float,
    systemGestureEndPx: Float,
    hostBackSwipeEdgePx: Float,
): Pair<Float, Float> =
    maxOf(minInsetPx, systemGestureStartPx, hostBackSwipeEdgePx) to maxOf(minInsetPx, systemGestureEndPx)

/** Whether a drag that went down at [downXPx] (row-local) starts in one of the row's edge zones. */
fun raftSwipeRowStartsInEdgeZone(
    downXPx: Float,
    widthPx: Float,
    startEdgePx: Float,
    endEdgePx: Float,
    isLtr: Boolean,
): Boolean {
    val fromStart = if (isLtr) downXPx else widthPx - downXPx
    val fromEnd = widthPx - fromStart
    return fromStart < startEdgePx || fromEnd < endEdgePx
}


enum class RaftSwipeRowDragDecision {
    /** Not past the claim distance yet. */
    Undecided,

    /** Horizontal in a direction the row can slide ([raftSwipeRowDragDecision]): the row takes it. */
    Claim,

    /**
     * Vertical (the list scrolls), from an edge zone (system / host back), or toward a side the row
     * cannot slide (toward the end on a closed row without a start button: the host's back swipe):
     * never consumed.
     */
    Release,
}

/**
 * The decision for a pointer stream that has moved ([dxPx], [dyPx]) since it went down:
 *
 * - Past the touch slop vertically while |dx| is not more than [RaftSwipeRowDominanceRatio] x |dy|
 *   (vertical-dominant or diagonal), or past the slop at all from an edge zone: [RaftSwipeRowDragDecision.Release].
 * - Horizontal past [claimThresholdPx] with |dx| > ratio x |dy|: claim toward the start when [canOpen]
 *   (the row has end buttons, or its start button is open), toward the end when [canClose] (its end
 *   buttons are open, or it has a start button); otherwise release.
 * - Otherwise [RaftSwipeRowDragDecision.Undecided].
 *
 * Stateless; [RaftSwipeRowDragPolicy] adds the lock for the rest of the stream.
 */
fun raftSwipeRowDragDecision(
    dxPx: Float,
    dyPx: Float,
    touchSlopPx: Float,
    isLtr: Boolean,
    canOpen: Boolean = true,
    canClose: Boolean = false,
    startsInEdgeZone: Boolean = false,
    claimThresholdPx: Float = touchSlopPx * 2f,
): RaftSwipeRowDragDecision {
    val adx = abs(dxPx)
    val ady = abs(dyPx)
    if (startsInEdgeZone) {
        return if (adx >= touchSlopPx || ady >= touchSlopPx) RaftSwipeRowDragDecision.Release else RaftSwipeRowDragDecision.Undecided
    }
    if (ady >= touchSlopPx && adx <= RaftSwipeRowDominanceRatio * ady) return RaftSwipeRowDragDecision.Release
    if (adx < claimThresholdPx || adx <= RaftSwipeRowDominanceRatio * ady) return RaftSwipeRowDragDecision.Undecided
    val towardStart = if (isLtr) dxPx < 0f else dxPx > 0f
    return when {
        towardStart && canOpen -> RaftSwipeRowDragDecision.Claim
        !towardStart && canClose -> RaftSwipeRowDragDecision.Claim
        else -> RaftSwipeRowDragDecision.Release
    }
}

/**
 * One pointer stream's arbitration before a claim. The first [RaftSwipeRowDragDecision.Release] locks the
 * stream out: the list keeps the gesture and later horizontal movement never claims. (A claim is final too;
 * the row then only moves horizontally.)
 */
class RaftSwipeRowDragPolicy(
    private val touchSlopPx: Float,
    private val claimThresholdPx: Float,
    private val isLtr: Boolean,
    private val canOpen: Boolean,
    private val canClose: Boolean,
    private val startsInEdgeZone: Boolean,
) {
    var decision: RaftSwipeRowDragDecision = RaftSwipeRowDragDecision.Undecided
        private set

    /** The decision after the pointer moved to a total offset of ([dxPx], [dyPx]) from where it went down. */
    fun onMove(dxPx: Float, dyPx: Float): RaftSwipeRowDragDecision {
        if (decision != RaftSwipeRowDragDecision.Undecided) return decision
        decision =
            raftSwipeRowDragDecision(
                dxPx, dyPx, touchSlopPx, isLtr, canOpen, canClose, startsInEdgeZone, claimThresholdPx,
            )
        return decision
    }
}

/**
 * The reveal (how far the row has slid toward its start, in px) after a finger movement of [dxPx]. Toward
 * the start uncovers the end buttons, toward the end covers them and then, with a start button
 * ([hasStart]), uncovers it as a negative reveal. It stays within [-widthPx, widthPx], at 0 on a side
 * with no button ([hasEnd], [hasStart]).
 */
internal fun raftSwipeRowRevealPx(
    currentRevealPx: Float,
    dxPx: Float,
    widthPx: Float,
    isLtr: Boolean,
    hasStart: Boolean = false,
    hasEnd: Boolean = true,
): Float {
    val width = widthPx.coerceAtLeast(0f)
    return (currentRevealPx + if (isLtr) -dxPx else dxPx).coerceIn(if (hasStart) -width else 0f, if (hasEnd) width else 0f)
}

/** Whether the pull is past [RaftSwipeRowFullSwipeFraction] of the row: the full-swipe action covers the area and the release applies it. */
internal fun raftSwipeRowFullSwipe(revealPx: Float, widthPx: Float): Boolean =
    // Half a pixel of slack: 0.6f is not exact in binary, and a sub-pixel never matters to a finger.
    widthPx > 0f && revealPx + 0.5f >= widthPx * RaftSwipeRowFullSwipeFraction

/** A release at least this fast (per second) toward or away from the buttons opens or closes the row. */
internal val RaftSwipeRowFlickVelocity: Dp = RaftAnchoredDragFlingVelocity

/**
 * The settle of a released row: [RaftSpring.Follow]'s response (0.15s, as quick as Compose's default
 * spring the Activity row settled with before, 0.16s) critically damped, so a row settling closed never
 * swings past rest and shows a sliver of the other side's action.
 */
internal val RaftSwipeRowSettleSpring: RaftSpring = RaftSpring.Follow.copy(dampingRatio = 1f)

/** Where a released row goes. */
internal enum class RaftSwipeRowRelease {
    /** Springs back closed. */
    Close,

    /** Stays open on its buttons. */
    Open,

    /** Applies the full-swipe action at once (the pull was past [RaftSwipeRowFullSwipeFraction]). */
    FullSwipe,
}

/**
 * The release at [revealPx] (raft-design #785): past [RaftSwipeRowFullSwipeFraction] of the row's width,
 * the full swipe (when the row has it); past half the buttons' width ([buttonsWidthPx]), open; otherwise closed.
 */
internal fun raftSwipeRowReleaseTarget(
    revealPx: Float,
    buttonsWidthPx: Float,
    widthPx: Float,
    fullSwipeEnabled: Boolean = true,
    revealVelocityPxPerSec: Float = 0f,
    flickVelocityPxPerSec: Float = Float.POSITIVE_INFINITY,
): RaftSwipeRowRelease =
    when {
        widthPx <= 0f || buttonsWidthPx <= 0f || revealPx <= 0f -> RaftSwipeRowRelease.Close
        // Only distance applies the full swipe, never a flick, so a fast swipe cannot finish a row by accident.
        fullSwipeEnabled && raftSwipeRowFullSwipe(revealPx, widthPx) -> RaftSwipeRowRelease.FullSwipe
        // A quick flick decides by direction: toward the buttons opens, back closes (#785).
        revealVelocityPxPerSec >= flickVelocityPxPerSec -> RaftSwipeRowRelease.Open
        revealVelocityPxPerSec <= -flickVelocityPxPerSec -> RaftSwipeRowRelease.Close
        revealPx > buttonsWidthPx / 2f -> RaftSwipeRowRelease.Open
        else -> RaftSwipeRowRelease.Close
    }

/** Where a row released with its start button uncovered goes. */
internal enum class RaftSwipeRowStartRelease {
    /** Springs back closed. */
    Close,

    /** Stays open on the button. */
    Open,

    /** Marks the row read or unread at once and springs back (the pull was past [RaftSwipeRowFullSwipeFraction]). */
    Act,
}

/**
 * The release with the start button uncovered by [revealPx] (> 0, raft-design #793), the left swipe's
 * distances: past [RaftSwipeRowFullSwipeFraction] of the row's width, act; past half the button's
 * width ([buttonWidthPx]), open; otherwise closed. A flick opens or closes by direction
 * ([revealVelocityPxPerSec], positive while uncovering the button) but never acts.
 */
internal fun raftSwipeRowStartReleaseTarget(
    revealPx: Float,
    buttonWidthPx: Float,
    widthPx: Float,
    revealVelocityPxPerSec: Float = 0f,
    flickVelocityPxPerSec: Float = Float.POSITIVE_INFINITY,
): RaftSwipeRowStartRelease =
    when {
        widthPx <= 0f || buttonWidthPx <= 0f || revealPx <= 0f -> RaftSwipeRowStartRelease.Close
        raftSwipeRowFullSwipe(revealPx, widthPx) -> RaftSwipeRowStartRelease.Act
        revealVelocityPxPerSec >= flickVelocityPxPerSec -> RaftSwipeRowStartRelease.Open
        revealVelocityPxPerSec <= -flickVelocityPxPerSec -> RaftSwipeRowStartRelease.Close
        revealPx > buttonWidthPx / 2f -> RaftSwipeRowStartRelease.Open
        else -> RaftSwipeRowStartRelease.Close
    }

/**
 * The side a claimed drag works on, from the reveal when it was claimed and its direction: toward the
 * start it covers an open start button or uncovers the end buttons, toward the end it covers open end
 * buttons or uncovers the start button.
 */
internal fun raftSwipeRowDragSide(revealPx: Float, towardStart: Boolean): RaftSwipeSide =
    if (towardStart) {
        if (revealPx < 0f) RaftSwipeSide.Start else RaftSwipeSide.End
    } else {
        if (revealPx > 0f) RaftSwipeSide.End else RaftSwipeSide.Start
    }

/**
 * How far a drag at [revealPx] has gone toward a release point that applies at once (the full swipe toward
 * the start with one, the leading action toward the end with one), for the design system's
 * threshold buzz ([build.raft.designsystem.haptics.RaftThresholdHaptic]) against
 * [raftSwipeRowArmThresholdPx]; 0 on a side with no such action. Includes [raftSwipeRowFullSwipe]'s half pixel of slack, so the buzz and the armed look
 * agree on the crossing.
 */
internal fun raftSwipeRowArmDistancePx(revealPx: Float, fullSwipeEnabled: Boolean, hasStart: Boolean): Float =
    when {
        revealPx > 0f -> if (fullSwipeEnabled) revealPx + 0.5f else 0f
        revealPx < 0f -> if (hasStart) -revealPx + 0.5f else 0f
        else -> 0f
    }

/** Where [raftSwipeRowArmDistancePx] arms the row: [RaftSwipeRowFullSwipeFraction] of its width (0: not laid out). */
internal fun raftSwipeRowArmThresholdPx(widthPx: Float): Float = if (widthPx > 0f) widthPx * RaftSwipeRowFullSwipeFraction else 0f

/**
 * The widths of the uncovered buttons, outer edge first, at [revealPx] with [count] buttons: each takes an
 * equal share of the uncovered width (exactly [RaftSwipeRowActionWidth] when open at rest, narrower while
 * sliding in, wider when pulled further). [fullSwipeProgress] (0..1) grows the outer button (the full-swipe action) over the
 * whole uncovered width; the inner ones keep their share and lie under it.
 */
internal fun raftSwipeRowButtonWidthsPx(revealPx: Float, count: Int, fullSwipeProgress: Float): List<Float> {
    if (count <= 0) return emptyList()
    val reveal = revealPx.coerceAtLeast(0f)
    val share = reveal / count
    val progress = fullSwipeProgress.coerceIn(0f, 1f)
    return List(count) { index -> if (index == 0) share + (reveal - share) * progress else share }
}



/**
 * After a DOWN ([downId] at [downPosition]): if the stream ends as a tap (lifted within the touch slop),
 * consume its UP at the [PointerEventPass.Initial] pass, so the row or control under it does not click,
 * and return true. A stream that moves past the slop (a scroll, a swipe) is left alone.
 */
suspend fun AwaitPointerEventScope.raftSwipeRowSwallowTap(downId: PointerId, downPosition: Offset): Boolean {
    val slop = viewConfiguration.touchSlop
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == downId } ?: return false
        if (!change.pressed) {
            change.consume()
            return true
        }
        if ((change.position - downPosition).getDistance() > slop) return false
    }
}

/**
 * Whether the full-swipe action fills the entire uncovered width: when the row has a full swipe and either
 * the drag crossed [RaftSwipeRowFullSwipeFraction] OR the full swipe is already completing (so tapping it
 * on a 2-button row immediately sweeps it across the other instead of staying 50/50 for the
 * first half of the slide).
 */
internal fun raftSwipeRowShowsFullSwipe(
    revealPx: Float,
    widthPx: Float,
    fullSwipeEnabled: Boolean,
    completingFullSwipe: Boolean,
): Boolean = fullSwipeEnabled && (completingFullSwipe || raftSwipeRowFullSwipe(revealPx, widthPx))

/** Measured layout height (px) of a row during its exit collapse: full at 1f, 0 at 0f. */
internal fun raftSwipeRowCollapsedHeightPx(measuredHeightPx: Int, collapseProgress: Float): Int {
    if (measuredHeightPx <= 0) return 0
    val safeProgress = if (collapseProgress.isFinite()) collapseProgress.coerceIn(0f, 1f) else 1f
    return (measuredHeightPx * safeProgress).roundToInt()
}

/** Lifecycle phase of one swipeable row ([RaftSwipeRowController]). */
internal enum class RaftSwipeRowPhase {
    /** Resting at `restReveal(openSide)` or settling toward it. */
    Idle,

    /** Actively driven by a finger drag. */
    Dragging,

    /** Full swipe committed: expanding its action over the inner ones, sliding the row off, then collapsing height. */
    CompletingFullSwipe,

    /** Another removal (a trailing action that removes the row, a row button, a menu): collapsing height. */
    CompletingExit,

    /** Collapsed to zero height after firing its removal callback, waiting for list disposal. */
    Exited,

    /** Leading action committed: applying it and springing back to 0. */
    CompletingLeading,
}

/** Motion curve selector for [RaftSwipeRowRevealDriver]. */
internal enum class RaftSwipeRowAnimationKind {
    Settle,
    SlideOut,
    Collapse,
    Restore,
}

/**
 * Animation driver for [RaftSwipeRowController]. Production wraps Compose [Animatable]s;
 * `commonTest` injects a deterministic fake with virtual time / latches to test races directly.
 */
internal interface RaftSwipeRowRevealDriver {
    val revealPx: Float
    val fullSwipeProgress: Float
    val collapseProgress: Float

    suspend fun snapRevealTo(targetPx: Float)
    /**
     * [initialVelocity] (px/s along the reveal) is the release's, for a [RaftSwipeRowAnimationKind.Settle]
     * after a drag; null keeps the reveal's own velocity (0 at rest, a cancelled settle's mid-flight).
     */
    suspend fun animateRevealTo(
        targetPx: Float,
        kind: RaftSwipeRowAnimationKind = RaftSwipeRowAnimationKind.Settle,
        initialVelocity: Float? = null,
    )
    suspend fun snapFullSwipeTo(target: Float)
    suspend fun animateFullSwipeTo(target: Float)
    suspend fun snapCollapseTo(target: Float)
    suspend fun animateCollapseTo(target: Float, kind: RaftSwipeRowAnimationKind = RaftSwipeRowAnimationKind.Collapse)
}

@Stable
private class AnimatableRaftSwipeRowRevealDriver(
    initialRevealPx: Float,
    initialFullSwipe: Float = 0f,
    private val reducedMotion: () -> Boolean = { false },
) : RaftSwipeRowRevealDriver {
    private val revealAnimatable = Animatable(initialRevealPx)
    private val fullSwipeAnimatable = Animatable(initialFullSwipe)
    private val collapseAnimatable = Animatable(1f)

    override val revealPx: Float get() = revealAnimatable.value
    override val fullSwipeProgress: Float get() = fullSwipeAnimatable.value
    override val collapseProgress: Float get() = collapseAnimatable.value

    override suspend fun snapRevealTo(targetPx: Float) {
        revealAnimatable.snapTo(targetPx)
    }

    override suspend fun animateRevealTo(targetPx: Float, kind: RaftSwipeRowAnimationKind, initialVelocity: Float?) {
        if (reducedMotion()) {
            revealAnimatable.snapTo(targetPx)
            return
        }
        when (kind) {
            RaftSwipeRowAnimationKind.SlideOut ->
                revealAnimatable.animateTo(targetPx, tween(RaftSwipeRowSlideOutMillis, easing = RaftMotion.EaseSlide))
            // From the release velocity, so a flick carries into the settle (#proj-mobile:#540).
            else -> revealAnimatable.animateTo(targetPx, RaftSwipeRowSettleSpring.spec(), initialVelocity ?: revealAnimatable.velocity)
        }
    }

    override suspend fun snapFullSwipeTo(target: Float) {
        fullSwipeAnimatable.snapTo(target)
    }

    override suspend fun animateFullSwipeTo(target: Float) {
        if (reducedMotion()) {
            fullSwipeAnimatable.snapTo(target)
            return
        }
        fullSwipeAnimatable.animateTo(target, tween(RaftSwipeRowFullSwipeExpandMillis, easing = RaftMotion.EaseSlide))
    }

    override suspend fun snapCollapseTo(target: Float) {
        collapseAnimatable.snapTo(target)
    }

    override suspend fun animateCollapseTo(target: Float, kind: RaftSwipeRowAnimationKind) {
        if (reducedMotion()) {
            collapseAnimatable.snapTo(target)
            return
        }
        val spec: AnimationSpec<Float> =
            when (kind) {
                RaftSwipeRowAnimationKind.Restore -> spring()
                else -> tween(RaftSwipeRowCollapseMillis, easing = RaftMotion.EaseSlide)
            }
        collapseAnimatable.animateTo(target, spec)
    }
}

/**
 * Serialized state machine owning a single row's swipe reveal, full-swipe expansion, and
 * height-collapse exit.
 *
 * Every mutation of reveal / collapse goes through one tracked [activeJob] fenced by a monotonic
 * [generation], retaining and joining every cancelled prior job before driving [driver]. That
 * eliminates the untracked-`snapTo` vs `animateTo` `MutatorMutex` race and the same-frame `busy`
 * toggle bug where `LaunchedEffect` never ran reset, prevents `beginDrag()` from dropping an
 * in-flight leading action, and ensures the full swipe always expands to full width before collapsing cleanly
 * to zero height without a snap-back flash.
 */
@Stable
internal class RaftSwipeRowController(
    private val driver: RaftSwipeRowRevealDriver,
    private val scope: CoroutineScope,
    private val exitHoldMillis: Long = RaftSwipeRowExitHoldMillis,
) {
    val revealPx: Float get() = driver.revealPx
    val fullSwipeProgress: Float get() = driver.fullSwipeProgress
    val collapseProgress: Float get() = driver.collapseProgress

    var phase by mutableStateOf(RaftSwipeRowPhase.Idle)
        private set

    /** Monotonic counter bumped whenever a drag or completion returns to [RaftSwipeRowPhase.Idle]. */
    var settleVersion by mutableIntStateOf(0)
        private set

    val completingFullSwipe: Boolean
        get() = phase == RaftSwipeRowPhase.CompletingFullSwipe

    val isExiting: Boolean
        get() = phase == RaftSwipeRowPhase.CompletingFullSwipe ||
            phase == RaftSwipeRowPhase.CompletingExit ||
            phase == RaftSwipeRowPhase.Exited

    val isCompleting: Boolean
        get() = isExiting || phase == RaftSwipeRowPhase.CompletingLeading

    private var generation: Long = 0L
    private var activeJob: Job? = null
    private var pendingPrevJobs: List<Job> = emptyList()
    private var activeTarget: Float? = null
    private var pendingDragTarget: Float? = null

    private var fullSwipeGeneration: Long = 0L
    private var fullSwipeJob: Job? = null
    private var pendingPrevFullSwipeJobs: List<Job> = emptyList()
    private var fullSwipeTarget: Float? = null

    private fun retireActiveJob(): List<Job> {
        val jobs =
            buildList {
                pendingPrevJobs.forEach { if (!it.isCompleted) add(it) }
                activeJob?.let { job ->
                    job.cancel()
                    if (!job.isCompleted) add(job)
                }
            }
        activeJob = null
        pendingPrevJobs = jobs
        return jobs
    }

    private fun retireFullSwipeJob(): List<Job> {
        val jobs =
            buildList {
                pendingPrevFullSwipeJobs.forEach { if (!it.isCompleted) add(it) }
                fullSwipeJob?.let { job ->
                    job.cancel()
                    if (!job.isCompleted) add(job)
                }
            }
        fullSwipeJob = null
        pendingPrevFullSwipeJobs = jobs
        return jobs
    }

    private suspend fun joinRetiredActiveJobs(jobs: List<Job>) {
        jobs.forEach { it.join() }
        if (pendingPrevJobs.isNotEmpty()) {
            pendingPrevJobs = pendingPrevJobs.filterNot { it.isCompleted }
        }
    }

    private suspend fun joinRetiredFullSwipeJobs(jobs: List<Job>) {
        jobs.forEach { it.join() }
        if (pendingPrevFullSwipeJobs.isNotEmpty()) {
            pendingPrevFullSwipeJobs = pendingPrevFullSwipeJobs.filterNot { it.isCompleted }
        }
    }

    /**
     * Cancels all in-flight reveal, full-swipe, and exit coroutines and advances generation fences
     * so an orphaned controller (when `stateKey` changes while `scope` stays alive, or on disposal)
     * can never fire zombie callbacks or drive animations later.
     */
    fun cancel() {
        generation += 1L
        fullSwipeGeneration += 1L
        retireActiveJob()
        retireFullSwipeJob()
        pendingDragTarget = null
        activeTarget = null
        fullSwipeTarget = null
        phase = RaftSwipeRowPhase.Idle
    }

    /** Starts a finger drag; returns false if the row is already completing an action or exiting. */
    fun beginDrag(): Boolean {
        if (isCompleting) return false
        generation += 1L
        retireActiveJob()
        activeTarget = null
        pendingDragTarget = null
        phase = RaftSwipeRowPhase.Dragging
        return true
    }

    /** Coalesced drag update: at most one tracked snap job runs at a time, serialized after prior jobs. */
    fun dragTo(targetPx: Float) {
        if (phase != RaftSwipeRowPhase.Dragging) return
        pendingDragTarget = targetPx
        val dragGen = generation
        if (activeJob?.isActive == true) return
        val prevJobs = retireActiveJob()
        activeJob =
            scope.launch {
                joinRetiredActiveJobs(prevJobs)
                while (generation == dragGen && phase == RaftSwipeRowPhase.Dragging) {
                    val next = pendingDragTarget ?: break
                    pendingDragTarget = null
                    driver.snapRevealTo(next)
                    if (pendingDragTarget == null) break
                }
            }
    }

    /**
     * Ends a drag (release without full-swipe action, or pointer cancellation) and directly
     * schedules the settle animation serialized after any in-flight drag snap or prior animation,
     * even if the drag claimed and ended within a single frame before recomposition.
     */
    fun endDrag(restRevealPx: Float, velocityPxPerSec: Float = 0f) {
        if (phase != RaftSwipeRowPhase.Dragging) return
        val myGen = ++generation
        val prevJobs = retireActiveJob()
        pendingDragTarget = null
        phase = RaftSwipeRowPhase.Idle
        activeTarget = restRevealPx
        settleVersion += 1
        activeJob =
            scope.launch {
                try {
                    joinRetiredActiveJobs(prevJobs)
                    if (generation != myGen) return@launch
                    if (driver.collapseProgress != 1f) driver.snapCollapseTo(1f)
                    if (driver.revealPx != restRevealPx) {
                        driver.animateRevealTo(restRevealPx, RaftSwipeRowAnimationKind.Settle, velocityPxPerSec)
                    }
                } finally {
                    if (generation == myGen) {
                        activeTarget = null
                    }
                }
            }
    }

    /**
     * Reconciles the resting offset with [restRevealPx] (another row opened, tap elsewhere, scroll,
     * Back, tab switch, or stuck-offset recovery). Ignored while dragging or completing an action.
     */
    fun syncRest(restRevealPx: Float) {
        if (phase != RaftSwipeRowPhase.Idle) return
        if (activeJob?.isActive == true && activeTarget == restRevealPx) return
        if (
            activeJob?.isActive != true &&
            pendingPrevJobs.all { it.isCompleted } &&
            driver.revealPx == restRevealPx &&
            driver.collapseProgress == 1f
        ) {
            return
        }
        val myGen = ++generation
        val prevJobs = retireActiveJob()
        activeTarget = restRevealPx
        activeJob =
            scope.launch {
                try {
                    joinRetiredActiveJobs(prevJobs)
                    if (generation != myGen) return@launch
                    if (driver.collapseProgress != 1f) driver.snapCollapseTo(1f)
                    if (driver.revealPx != restRevealPx) {
                        driver.animateRevealTo(restRevealPx, RaftSwipeRowAnimationKind.Settle)
                    }
                } finally {
                    if (generation == myGen) {
                        activeTarget = null
                    }
                }
            }
    }

    /** Syncs the full-swipe action's expansion while dragging or previewing (not while exiting). */
    fun syncFullSwipe(fullSwipe: Boolean) {
        if (isExiting) return
        val target = if (fullSwipe) 1f else 0f
        if (fullSwipeJob?.isActive == true && fullSwipeTarget == target) return
        if (
            fullSwipeJob?.isActive != true &&
            pendingPrevFullSwipeJobs.all { it.isCompleted } &&
            driver.fullSwipeProgress == target
        ) {
            return
        }
        val myFullSwipeGen = ++fullSwipeGeneration
        val prevFullSwipeJobs = retireFullSwipeJob()
        fullSwipeTarget = target
        fullSwipeJob =
            scope.launch {
                try {
                    joinRetiredFullSwipeJobs(prevFullSwipeJobs)
                    if (fullSwipeGeneration != myFullSwipeGen) return@launch
                    if (driver.fullSwipeProgress != target) {
                        driver.animateFullSwipeTo(target)
                    }
                } finally {
                    if (fullSwipeGeneration == myFullSwipeGen) {
                        fullSwipeTarget = null
                    }
                }
            }
    }

    /**
     * Completes the full swipe (a tap on its action or a full-swipe release):
     * 1. Immediately enters [RaftSwipeRowPhase.CompletingFullSwipe] so its action fills over the inner ones.
     * 2. Runs the full-swipe expansion (`-> 1f`) and slide-out (`-> widthPx`) in parallel and awaits both.
     * 3. Collapses row height (`1f -> 0f`), enters [RaftSwipeRowPhase.Exited], and invokes [onFullSwipe].
     * 4. Holds at zero height for [exitHoldMillis] so async removals (the Activity list's object rows)
     *    dispose without a snap-back flash; restores cleanly if the row remains in composition.
     */
    fun completeFullSwipe(
        widthPx: Float,
        onBeforeFullSwipe: () -> Unit,
        onFullSwipe: () -> Unit,
    ) {
        if (isExiting) return
        val myGen = ++generation
        val prevJobs = retireActiveJob()
        pendingDragTarget = null
        val myFullSwipeGen = ++fullSwipeGeneration
        val prevFullSwipeJobs = retireFullSwipeJob()
        fullSwipeTarget = null
        phase = RaftSwipeRowPhase.CompletingFullSwipe
        val slideTarget = widthPx.coerceAtLeast(0f)
        activeTarget = slideTarget
        var beforeSucceeded = false
        try {
            onBeforeFullSwipe()
            beforeSucceeded = true
        } finally {
            if (!beforeSucceeded && generation == myGen) {
                phase = RaftSwipeRowPhase.Idle
                activeTarget = null
                settleVersion += 1
            }
        }
        if (generation != myGen) return
        activeJob =
            scope.launch {
                try {
                    joinRetiredActiveJobs(prevJobs)
                    joinRetiredFullSwipeJobs(prevFullSwipeJobs)
                    if (generation != myGen || fullSwipeGeneration != myFullSwipeGen) return@launch
                    coroutineScope {
                        launch {
                            if (driver.fullSwipeProgress != 1f) driver.animateFullSwipeTo(1f)
                        }
                        launch {
                            if (slideTarget > 0f && driver.revealPx != slideTarget) {
                                driver.animateRevealTo(slideTarget, RaftSwipeRowAnimationKind.SlideOut)
                            }
                        }
                    }
                    if (generation != myGen) return@launch
                    driver.animateCollapseTo(0f, RaftSwipeRowAnimationKind.Collapse)
                    if (generation != myGen) return@launch
                    phase = RaftSwipeRowPhase.Exited
                    onFullSwipe()
                    if (exitHoldMillis > 0L) delay(exitHoldMillis)
                    if (generation != myGen) return@launch
                    driver.snapRevealTo(0f)
                    driver.snapFullSwipeTo(0f)
                    driver.animateCollapseTo(1f, RaftSwipeRowAnimationKind.Restore)
                } finally {
                    if (generation == myGen) {
                        phase = RaftSwipeRowPhase.Idle
                        activeTarget = null
                        settleVersion += 1
                    }
                }
            }
    }

    /**
     * Collapses a row smoothly to zero height before committing another removal (a trailing action that
     * removes the row, a row button, a long-press menu, or a screen-reader action).
     */
    fun completeCollapseExit(
        onBeforeExit: () -> Unit,
        onExit: () -> Unit,
    ) {
        if (isExiting) return
        val myGen = ++generation
        val prevJobs = retireActiveJob()
        pendingDragTarget = null
        val myFullSwipeGen = ++fullSwipeGeneration
        val prevFullSwipeJobs = retireFullSwipeJob()
        fullSwipeTarget = null
        phase = RaftSwipeRowPhase.CompletingExit
        activeTarget = null
        var beforeSucceeded = false
        try {
            onBeforeExit()
            beforeSucceeded = true
        } finally {
            if (!beforeSucceeded && generation == myGen) {
                phase = RaftSwipeRowPhase.Idle
                activeTarget = null
                settleVersion += 1
            }
        }
        if (generation != myGen) return
        activeJob =
            scope.launch {
                try {
                    joinRetiredActiveJobs(prevJobs)
                    joinRetiredFullSwipeJobs(prevFullSwipeJobs)
                    if (generation != myGen || fullSwipeGeneration != myFullSwipeGen) return@launch
                    driver.animateCollapseTo(0f, RaftSwipeRowAnimationKind.Collapse)
                    if (generation != myGen) return@launch
                    phase = RaftSwipeRowPhase.Exited
                    onExit()
                    if (exitHoldMillis > 0L) delay(exitHoldMillis)
                    if (generation != myGen) return@launch
                    driver.snapRevealTo(0f)
                    driver.snapFullSwipeTo(0f)
                    driver.animateCollapseTo(1f, RaftSwipeRowAnimationKind.Restore)
                } finally {
                    if (generation == myGen) {
                        phase = RaftSwipeRowPhase.Idle
                        activeTarget = null
                        settleVersion += 1
                    }
                }
            }
    }

    /**
     * Completes the leading action immediately on commit (so cancelling the
     * subsequent spring-back can never drop the write) and springs the row cleanly back to 0.
     */
    fun completeLeading(
        onBeforeLeading: () -> Unit,
        onLeadingAction: () -> Unit,
    ) {
        if (isCompleting) return
        val myGen = ++generation
        val prevJobs = retireActiveJob()
        pendingDragTarget = null
        phase = RaftSwipeRowPhase.CompletingLeading
        activeTarget = 0f
        var leadingSucceeded = false
        try {
            onBeforeLeading()
            onLeadingAction()
            leadingSucceeded = true
        } finally {
            if (!leadingSucceeded && generation == myGen) {
                phase = RaftSwipeRowPhase.Idle
                activeTarget = null
                settleVersion += 1
            }
        }
        if (generation != myGen) return
        activeJob =
            scope.launch {
                try {
                    joinRetiredActiveJobs(prevJobs)
                    if (generation != myGen) return@launch
                    if (driver.revealPx != 0f) {
                        driver.animateRevealTo(0f, RaftSwipeRowAnimationKind.Settle)
                    }
                } finally {
                    if (generation == myGen) {
                        phase = RaftSwipeRowPhase.Idle
                        activeTarget = null
                        settleVersion += 1
                    }
                }
            }
    }
}

/**
 * Collapses the composable's reported layout height smoothly toward zero during row exit without
 * re-measuring or squeezing its inner content (the inner row stays full height and is clipped
 * symmetrically by the outer graphics layer with `clip = true`). Reading [collapseProgress] inside
 * [layout] avoids recomposition during every frame of the collapse.
 */
private fun Modifier.raftSwipeRowCollapseHeight(collapseProgress: () -> Float): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val rawHeight = raftSwipeRowCollapsedHeightPx(placeable.height, collapseProgress())
        val constrainedHeight = constraints.constrainHeight(rawHeight)
        layout(placeable.width, constrainedHeight) {
            if (constrainedHeight > 0) {
                placeable.placeRelative(0, (constrainedHeight - placeable.height) / 2)
            }
        }
    }

private class RaftSwipeRowExitLifecycle(
    var hasEnteredExit: Boolean = false,
)

private class RaftSwipeRowControllerDisposalState(
    var exiting: Boolean,
    var onInFlightExitDisposed: () -> Unit,
)

/**
 * Hosts one list row with swipe actions ([trailingActions] at its end, outer edge first, for a swipe toward
 * the start; [leadingAction] at its start for a swipe toward the end). With neither (and not [exiting]) the
 * row renders as is. [openSide] is the side the list has this row open on, null when closed; the row
 * reports a claimed swipe, and how it settles, through [onOpenChange]. [rowColor] is the row's opaque
 * surface, so the actions show only where it slid away.
 *
 * - [fullSwipe]: the first trailing action applies on a swipe past 60% (or a tap on it), sliding the row
 *   off and collapsing it before [onFullSwipe]; [onBeforeFullSwipe] runs first, at the commit, and false
 *   calls it off (the row springs back).
 * - A tap on another trailing action: when [removesRow] says so it collapses the row first
 *   ([onBeforeRemovingAction], then [onTrailingAction] after the collapse); otherwise the row closes and
 *   [onTrailingAction] runs at once.
 * - [onLeadingAction]: the leading action, past 60% or tapped; the row springs back.
 *
 * [gestureKey] resets an active pre-commit drag when the list's order generation changes; [stateKey] owns
 * the reveal / exit controller so unrelated list reorders do not abort an exit in progress. [exiting] /
 * [onExitCollapsed] drive a height-collapse exit for removals made elsewhere (a row button, a menu);
 * [onInFlightExitDisposed] runs if the row leaves composition mid-exit, so the caller can commit it.
 * [onOpenRowPlaced] reports the open row's coordinates (for a list's tap-outside-closes).
 * [previewRevealFraction] slides the row by that share of its width on top of [openSide] (negative:
 * toward the end), for screenshots only.
 */
@Composable
fun RaftSwipeRow(
    gestureKey: String,
    trailingActions: List<RaftSwipeAction>,
    openSide: RaftSwipeSide?,
    onOpenChange: (RaftSwipeSide?) -> Unit,
    rowColor: Color,
    modifier: Modifier = Modifier,
    fullSwipe: Boolean = false,
    onFullSwipe: () -> Unit = {},
    onTrailingAction: (RaftSwipeAction) -> Unit = {},
    removesRow: (RaftSwipeAction) -> Boolean = { false },
    leadingAction: RaftSwipeAction? = null,
    onLeadingAction: () -> Unit = {},
    onOpenRowPlaced: ((LayoutCoordinates) -> Unit)? = null,
    stateKey: String = gestureKey,
    exiting: Boolean = false,
    onExitCollapsed: () -> Unit = {},
    onBeforeFullSwipe: () -> Boolean = { true },
    onBeforeRemovingAction: (RaftSwipeAction) -> Boolean = { true },
    onInFlightExitDisposed: () -> Unit = {},
    previewRevealFraction: Float = 0f,
    content: @Composable () -> Unit,
) {
    // Once a row enters an exit for this stateKey, keep the controller mounted through Exited /
    // disposal so a non-swipe row (no swipe buttons) never tears down the controller and snaps back
    // to full height while waiting on async list removal (e.g. the Activity list's object rows).
    val exitLifecycle = remember(stateKey) { RaftSwipeRowExitLifecycle() }
    if (exiting) exitLifecycle.hasEnteredExit = true
    if (trailingActions.isEmpty() && leadingAction == null && !exiting && !exitLifecycle.hasEnteredExit) {
        LaunchedEffect(openSide) {
            if (openSide != null) onOpenChange(null)
        }
        Box(modifier) { content() }
        return
    }
    val layoutDirection = LocalLayoutDirection.current
    val isLtr = layoutDirection == LayoutDirection.Ltr
    val density = LocalDensity.current
    val buttonsWidthPx = with(density) { RaftSwipeRowActionWidth.toPx() } * trailingActions.size
    val startButtonWidthPx = if (leadingAction != null) with(density) { RaftSwipeRowActionWidth.toPx() } else 0f
    val hasEnd = trailingActions.isNotEmpty()
    val hasStart = leadingAction != null
    val fullSwipeEnabled = fullSwipe && hasEnd
    val hostHasBackSwipe = LocalRaftBackSwipeRegions.current != null
    val systemGestures = WindowInsets.systemGestures
    val (startEdgePx, endEdgePx) =
        raftSwipeRowEdgeZonesPx(
            minInsetPx = with(density) { RaftSwipeRowMinEdgeInset.toPx() },
            systemGestureStartPx =
                (if (isLtr) systemGestures.getLeft(density, layoutDirection) else systemGestures.getRight(density, layoutDirection)).toFloat(),
            systemGestureEndPx =
                (if (isLtr) systemGestures.getRight(density, layoutDirection) else systemGestures.getLeft(density, layoutDirection)).toFloat(),
            hostBackSwipeEdgePx = if (hostHasBackSwipe) with(density) { RaftBackSwipeEdgeWidth.toPx() } else 0f,
        )
    // The row decides at 2x the touch slop, later than the tab pager it sits in would take the drag (1x);
    // the pager waits for this distance over the row (outside its edge zones), in either direction, then
    // the row has claimed or released. Without it the whole list slid toward the next filter page on iOS
    // (1.15.5), and a swipe toward the end would turn the filter page instead of uncovering the leading action.
    val claimThresholdPx =
        raftSwipeRowClaimThresholdPx(
            LocalViewConfiguration.current.touchSlop,
            with(density) { RaftSwipeRowMinClaimDistance.toPx() },
            with(density) { RaftSwipeRowMaxClaimDistance.toPx() },
        )
    fun restReveal(side: RaftSwipeSide?): Float =
        when (side) {
            RaftSwipeSide.End -> if (hasEnd) buttonsWidthPx else 0f
            RaftSwipeSide.Start -> if (hasStart) -startButtonWidthPx else 0f
            null -> 0f
        }
    val reducedMotion = rememberRaftReducedMotion()
    val currentReducedMotion by rememberUpdatedState(reducedMotion)
    // Crossing into the full swipe (or the leading action) is a gesture threshold: the design system's
    // threshold haptic buzzes on the crossing move, with hysteresis, both platforms.
    val thresholdHaptic = rememberRaftThresholdHaptic()
    val currentThresholdHaptic by rememberUpdatedState(thresholdHaptic)
    val scope = rememberCoroutineScope()
    val currentOnOpenChange by rememberUpdatedState(onOpenChange)
    val currentOnFullSwipe by rememberUpdatedState(onFullSwipe)
    val currentOnTrailingAction by rememberUpdatedState(onTrailingAction)
    val currentRemovesRow by rememberUpdatedState(removesRow)
    val currentOnLeadingAction by rememberUpdatedState(onLeadingAction)
    val currentOnExitCollapsed by rememberUpdatedState(onExitCollapsed)
    val currentOnBeforeFullSwipe by rememberUpdatedState(onBeforeFullSwipe)
    val currentOnBeforeRemovingAction by rememberUpdatedState(onBeforeRemovingAction)
    val currentOpenSide by rememberUpdatedState(openSide)
    val currentHasStart by rememberUpdatedState(hasStart)
    // Whether the list around the row is still moving (a fling), read at each gesture's down.
    val listScrolling by rememberUpdatedState(LocalRaftScrollInProgress.current)
    val widthPxState = remember { mutableIntStateOf(0) }
    // Starts where the list says the row is, so an open row recomposed (or captured) shows open at once.
    // Signed: positive uncovers the end buttons, negative the start button.
    val controller =
        remember(stateKey, scope) {
            RaftSwipeRowController(
                driver = AnimatableRaftSwipeRowRevealDriver(
                    initialRevealPx = restReveal(openSide),
                    reducedMotion = { currentReducedMotion },
                ),
                scope = scope,
            )
        }
    // Bound to this exact controller instance so changing stateKey does not overwrite the outgoing
    // controller's disposal state before its DisposableEffect.onDispose runs.
    val controllerDisposal =
        remember(controller) {
            RaftSwipeRowControllerDisposalState(
                exiting = exiting,
                onInFlightExitDisposed = onInFlightExitDisposed,
            )
        }
    controllerDisposal.exiting = exiting
    controllerDisposal.onInFlightExitDisposed = onInFlightExitDisposed
    DisposableEffect(controller) {
        onDispose {
            val wasInFlightExit =
                controller.phase == RaftSwipeRowPhase.CompletingFullSwipe ||
                    controller.phase == RaftSwipeRowPhase.CompletingExit ||
                    (controllerDisposal.exiting && controller.phase != RaftSwipeRowPhase.Exited)
            controller.cancel()
            if (wasInFlightExit) {
                controllerDisposal.onInFlightExitDisposed()
            }
        }
    }
    val restRevealPx = restReveal(openSide)
    // At rest the row follows the list: open on a side, or closed (another row opened, a tap elsewhere,
    // a scroll, Back, tab switch, or post-drag reconciliation via settleVersion).
    LaunchedEffect(controller, restRevealPx, controller.settleVersion) {
        controller.syncRest(restRevealPx)
    }
    LaunchedEffect(controller, exiting) {
        if (exiting) {
            exitLifecycle.hasEnteredExit = true
            controller.completeCollapseExit(
                onBeforeExit = { currentOnOpenChange(null) },
                onExit = { currentOnExitCollapsed() },
            )
        }
    }
    val isExiting by remember(controller) { derivedStateOf { controller.isExiting } }
    val fullSwipe by
        remember(controller, fullSwipeEnabled, previewRevealFraction) {
            derivedStateOf {
                val maxReveal = widthPxState.intValue.toFloat().coerceAtLeast(0f)
                val shownReveal = (controller.revealPx + previewRevealFraction * maxReveal).coerceIn(-maxReveal, maxReveal)
                raftSwipeRowShowsFullSwipe(
                    revealPx = shownReveal,
                    widthPx = maxReveal,
                    fullSwipeEnabled = fullSwipeEnabled,
                    completingFullSwipe = controller.completingFullSwipe,
                )
            }
        }
    LaunchedEffect(controller, fullSwipe) {
        controller.syncFullSwipe(fullSwipe)
    }
    val swipeOpen = openSide != null
    val hasSwipeActions = hasEnd || hasStart
    Box(
        modifier
            // Single graphics layer placed before raftSwipeRowCollapseHeight so its clip rect
            // matches the collapsed row height while also clipping horizontal swipe translation.
            .graphicsLayer {
                val rawCollapse = controller.collapseProgress
                val collapse = if (rawCollapse.isFinite()) rawCollapse else 1f
                alpha = if (collapse < 1f) (collapse / 0.35f).coerceIn(0f, 1f) else 1f
                clip = true
            }
            .raftSwipeRowCollapseHeight { controller.collapseProgress }
            .onSizeChanged { widthPxState.intValue = it.width }
            .then(
                if (isExiting) {
                    // Swallow taps and clear semantics while collapsing/exited without blocking
                    // vertical list drags that begin on the exiting row.
                    Modifier
                        .clearAndSetSemantics {}
                        .pointerInput(controller) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                raftSwipeRowSwallowTap(down.id, down.position)
                            }
                        }
                } else {
                    Modifier
                }
            )
            .then(if (swipeOpen && !isExiting && onOpenRowPlaced != null) Modifier.onPlaced(onOpenRowPlaced) else Modifier)
            // iOS full-page pop: an open row, and a row whose swipe toward the end uncovers its start
            // button, keep that drag; the leading edge strip still pops the page. Inert on hosts without a
            // content back swipe.
            .then(
                if (!isExiting && (swipeOpen || hasStart)) {
                    Modifier.raftBackSwipeRegion(RaftBackSwipeEdgeWidth) { currentOpenSide != null || currentHasStart }
                } else {
                    Modifier
                }
            )
            .then(
                if (hasSwipeActions) {
                    Modifier
                        .raftClaimsHorizontalDragFirst { down, size ->
                            val inEdgeZone = raftSwipeRowStartsInEdgeZone(down.x, size.width.toFloat(), startEdgePx, endEdgePx, isLtr)
                            if (inEdgeZone) 0f else claimThresholdPx
                        }
                        // On the box that does not move, so finger positions are not shifted by the row's own offset.
                        // Children (the row's tap / long press, the buttons) see each event first; consuming a claimed
                        // drag here cancels their tap, and the list above never sees a claimed drag.
                        .pointerInput(controller, gestureKey, isLtr, buttonsWidthPx, startButtonWidthPx, fullSwipeEnabled, startEdgePx, endEdgePx) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                                // A touch on a list that still flings only stops it (iOS, RecyclerView): this
                                // gesture is never a swipe. The row sees the down before the list stops.
                                if (listScrolling() || controller.isCompleting) return@awaitEachGesture
                                val slop = viewConfiguration.touchSlop
                                val atDown = controller.revealPx
                                val policy =
                                    RaftSwipeRowDragPolicy(
                                        touchSlopPx = slop,
                                        claimThresholdPx =
                                            raftSwipeRowClaimThresholdPx(
                                                slop,
                                                RaftSwipeRowMinClaimDistance.toPx(),
                                                RaftSwipeRowMaxClaimDistance.toPx(),
                                            ),
                                        isLtr = isLtr,
                                        // Toward the start: uncovers the end buttons, or covers an open start button.
                                        canOpen = hasEnd || atDown < 0f,
                                        // Toward the end: covers open end buttons, or uncovers the start button.
                                        canClose = atDown > 0f || hasStart,
                                        startsInEdgeZone =
                                            raftSwipeRowStartsInEdgeZone(down.position.x, size.width.toFloat(), startEdgePx, endEdgePx, isLtr),
                                    )
                                var claimed = false
                                var claimedTowardStart = true
                                while (!claimed) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                    // Consumed: the list is scrolling, or a long press opened the menu.
                                    if (!change.pressed || change.isConsumed) return@awaitEachGesture
                                    val total = change.position - down.position
                                    when (policy.onMove(total.x, total.y)) {
                                        RaftSwipeRowDragDecision.Undecided -> Unit
                                        RaftSwipeRowDragDecision.Release -> return@awaitEachGesture
                                        RaftSwipeRowDragDecision.Claim -> {
                                            claimed = true
                                            claimedTowardStart = if (isLtr) total.x < 0f else total.x > 0f
                                            change.consume()
                                        }
                                    }
                                }
                                if (!controller.beginDrag()) return@awaitEachGesture
                                var target = controller.revealPx
                                // This row is the open one now: any other open row closes as this one slides.
                                val claimedSide =
                                    when {
                                        !hasStart && !claimedTowardStart -> RaftSwipeSide.End
                                        !hasEnd && claimedTowardStart -> RaftSwipeSide.Start
                                        else -> raftSwipeRowDragSide(target, claimedTowardStart)
                                    }
                                currentOnOpenChange(claimedSide)
                                // Where the row goes on release (a value, not a lambda: Kotlin/Native miscasts a captured
                                // function-typed var here).
                                var settleSide: RaftSwipeSide? = null
                                var applyOnRelease = false
                                // The release velocity along the reveal, for the settle's spring.
                                var releaseVelocity = 0f
                                val thresholdHaptic = currentThresholdHaptic
                                val velocity = VelocityTracker()
                                thresholdHaptic.start(
                                    raftSwipeRowArmDistancePx(target, fullSwipeEnabled, hasStart),
                                    raftSwipeRowArmThresholdPx(widthPxState.intValue.toFloat()),
                                )
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        // Consumed by an ancestor or system cancellation: reset cleanly instead of committing.
                                        if (change.isConsumed) break
                                        val rowWidthPx = widthPxState.intValue.toFloat()
                                        if (!change.pressed) {
                                            change.consume()
                                            velocity.addPointerInputChange(change)
                                            // Positive while uncovering the end buttons: leftward in LTR, rightward in RTL.
                                            val dragVelocityX = velocity.calculateVelocity().x
                                            val revealVelocity = if (isLtr) -dragVelocityX else dragVelocityX
                                            releaseVelocity = revealVelocity
                                            val flick = RaftSwipeRowFlickVelocity.toPx()
                                            if (target < 0f) {
                                                when (raftSwipeRowStartReleaseTarget(-target, startButtonWidthPx, rowWidthPx, -revealVelocity, flick)) {
                                                    RaftSwipeRowStartRelease.Act -> {
                                                        settleSide = RaftSwipeSide.Start
                                                        applyOnRelease = true
                                                    }
                                                    RaftSwipeRowStartRelease.Open -> settleSide = RaftSwipeSide.Start
                                                    RaftSwipeRowStartRelease.Close -> Unit
                                                }
                                            } else {
                                                when (
                                                    raftSwipeRowReleaseTarget(
                                                        target, buttonsWidthPx, rowWidthPx, fullSwipeEnabled, revealVelocity, flick,
                                                    )
                                                ) {
                                                    RaftSwipeRowRelease.FullSwipe -> {
                                                        settleSide = RaftSwipeSide.End
                                                        applyOnRelease = true
                                                    }
                                                    RaftSwipeRowRelease.Open -> settleSide = RaftSwipeSide.End
                                                    RaftSwipeRowRelease.Close -> Unit
                                                }
                                            }
                                            break
                                        }
                                        velocity.addPointerInputChange(change)
                                        target =
                                            raftSwipeRowRevealPx(
                                                target, change.position.x - change.previousPosition.x, rowWidthPx, isLtr, hasStart, hasEnd,
                                            )
                                        change.consume()
                                        thresholdHaptic.update(
                                            raftSwipeRowArmDistancePx(target, fullSwipeEnabled, hasStart),
                                            raftSwipeRowArmThresholdPx(rowWidthPx),
                                        )
                                        controller.dragTo(target)
                                    }
                                } finally {
                                    // Also on cancellation (pointer input reset): never leave a row half open,
                                    // and never re-open or double-commit a row that already started exiting.
                                    if (controller.phase == RaftSwipeRowPhase.Dragging && !controller.isExiting) {
                                        when {
                                            applyOnRelease && settleSide == RaftSwipeSide.End ->
                                                if (currentOnBeforeFullSwipe()) {
                                                    exitLifecycle.hasEnteredExit = true
                                                    controller.completeFullSwipe(
                                                        widthPx = widthPxState.intValue.toFloat(),
                                                        onBeforeFullSwipe = { currentOnOpenChange(null) },
                                                        onFullSwipe = { currentOnFullSwipe() },
                                                    )
                                                } else {
                                                    currentOnOpenChange(null)
                                                    controller.endDrag(0f, releaseVelocity)
                                                }
                                            applyOnRelease ->
                                                controller.completeLeading(
                                                    onBeforeLeading = { currentOnOpenChange(null) },
                                                    onLeadingAction = { currentOnLeadingAction() },
                                                )
                                            else -> {
                                                currentOnOpenChange(settleSide)
                                                controller.endDrag(restReveal(settleSide), releaseVelocity)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                } else {
                    Modifier
                }
            )
    ) {
        RaftSwipeRowUnderlayLayers(
            controller = controller,
            widthPx = { widthPxState.intValue },
            previewRevealFraction = previewRevealFraction,
            actions = trailingActions,
            hasEnd = hasEnd,
            leadingAction = leadingAction,
            onEndButtonTap = { index ->
                if (!controller.isCompleting) {
                    val action = trailingActions[index]
                    when {
                        index == 0 && fullSwipeEnabled ->
                            if (currentOnBeforeFullSwipe()) {
                                exitLifecycle.hasEnteredExit = true
                                controller.completeFullSwipe(
                                    widthPx = widthPxState.intValue.toFloat(),
                                    onBeforeFullSwipe = { currentOnOpenChange(null) },
                                    onFullSwipe = { currentOnFullSwipe() },
                                )
                            } else {
                                currentOnOpenChange(null)
                                controller.syncRest(0f)
                            }
                        else ->
                            if (currentRemovesRow(action)) {
                                if (currentOnBeforeRemovingAction(action)) {
                                    exitLifecycle.hasEnteredExit = true
                                    controller.completeCollapseExit(
                                        onBeforeExit = { currentOnOpenChange(null) },
                                        onExit = { currentOnTrailingAction(action) },
                                    )
                                } else {
                                    currentOnOpenChange(null)
                                    controller.syncRest(0f)
                                }
                            } else {
                                currentOnOpenChange(null)
                                currentOnTrailingAction(action)
                            }
                    }
                }
            },
            onStartButtonTap = {
                if (!controller.isCompleting) {
                    controller.completeLeading(
                        onBeforeLeading = { currentOnOpenChange(null) },
                        onLeadingAction = { currentOnLeadingAction() },
                    )
                }
            },
            modifier = Modifier.matchParentSize(),
        )
        // The row itself, opaque on the panel's surface so the buttons show only where it slid away.
        Box(
            Modifier
                .offset {
                    val maxReveal = widthPxState.intValue.toFloat().coerceAtLeast(0f)
                    val value = (controller.revealPx + previewRevealFraction * maxReveal).coerceIn(-maxReveal, maxReveal)
                    IntOffset((if (isLtr) -value else value).roundToInt(), 0)
                }
                .background(rowColor)
                .then(
                    if (swipeOpen && !isExiting) {
                        // A tap on the open row closes it instead of opening the conversation; a drag
                        // still reaches the swipe (and a vertical one the list).
                        Modifier.pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (raftSwipeRowSwallowTap(down.id, down.position)) currentOnOpenChange(null)
                            }
                        }
                    } else {
                        Modifier
                    }
                )
        ) {
            content()
        }
    }
}

/**
 * Isolates per-frame [RaftSwipeRowController.revealPx] and [RaftSwipeRowController.fullSwipeProgress]
 * reads into their own non-inline recompose scope so dragging or sliding never recomposes the outer
 * [RaftSwipeRow] or its foreground row content.
 */
@Composable
private fun RaftSwipeRowUnderlayLayers(
    controller: RaftSwipeRowController,
    widthPx: () -> Int,
    previewRevealFraction: Float,
    actions: List<RaftSwipeAction>,
    hasEnd: Boolean,
    leadingAction: RaftSwipeAction?,
    onEndButtonTap: (index: Int) -> Unit,
    onStartButtonTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val maxReveal = widthPx().toFloat().coerceAtLeast(0f)
    val shownReveal = (controller.revealPx + previewRevealFraction * maxReveal).coerceIn(-maxReveal, maxReveal)
    if (shownReveal > 0f && hasEnd) {
        RaftSwipeRowButtonsLayer(
            actions = actions,
            revealPx = shownReveal,
            fullSwipeProgress = controller.fullSwipeProgress,
            onTap = onEndButtonTap,
            modifier = modifier,
        )
    } else if (shownReveal < 0f && leadingAction != null) {
        RaftSwipeRowStartButtonLayer(
            action = leadingAction,
            revealPx = -shownReveal,
            onTap = onStartButtonTap,
            modifier = modifier,
        )
    }
}

/**
 * The actions behind a sliding row, at its end: the first at the outer edge, the others inward, each an
 * equal share of [revealPx] ([raftSwipeRowButtonWidthsPx]); past the full swipe (or while it completes),
 * [fullSwipeProgress] grows the first over the others.
 * Decorative to accessibility (the row's press-and-hold menu has the same actions), but tappable.
 */
@Composable
private fun RaftSwipeRowButtonsLayer(
    actions: List<RaftSwipeAction>,
    revealPx: Float,
    fullSwipeProgress: Float,
    onTap: (index: Int) -> Unit,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val widths = raftSwipeRowButtonWidthsPx(revealPx, actions.size, fullSwipeProgress)
    Box(modifier.clearAndSetSemantics {}) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .width(with(density) { revealPx.toDp() })
                .fillMaxHeight()
        ) {
            // Inner actions first (innermost at the start of the uncovered area), the first over them at the end.
            Row(Modifier.fillMaxHeight()) {
                actions.indices.drop(1).reversed().forEach { index ->
                    RaftSwipeRowButtonCell(action = actions[index], widthPx = widths[index], onTap = { onTap(index) })
                }
            }
            Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight()) {
                // Grown over the area, the first keeps its icon and word at the inner edge, beside the row.
                RaftSwipeRowButtonCell(action = actions[0], widthPx = widths[0], onTap = { onTap(0) })
            }
        }
    }
}

/**
 * The leading action behind a row slid toward its end, at its start, as wide as the uncovered width;
 * its icon and word sit at its inner edge (beside the row) once it is wider than
 * [RaftSwipeRowActionWidth]. Decorative to accessibility (the row's menu has the same action).
 */
@Composable
private fun RaftSwipeRowStartButtonLayer(
    action: RaftSwipeAction,
    revealPx: Float,
    onTap: () -> Unit,
    modifier: Modifier,
) {
    Box(modifier.clearAndSetSemantics {}) {
        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight()) {
            RaftSwipeRowButtonCell(action = action, widthPx = revealPx, onTap = onTap, innerEdgeAtEnd = true)
        }
    }
}

@Composable
private fun RaftSwipeRowButtonCell(
    action: RaftSwipeAction,
    widthPx: Float,
    onTap: () -> Unit,
    /** The edge beside the row: the cell's start for the end actions, its end for the leading one. */
    innerEdgeAtEnd: Boolean = false,
) {
    val density = LocalDensity.current
    val narrow = widthPx < with(density) { RaftSwipeRowActionWidth.toPx() }
    val innerAlignment = if (innerEdgeAtEnd) Alignment.CenterEnd else Alignment.CenterStart
    Box(
        Modifier
            .width(with(density) { widthPx.toDp() })
            .fillMaxHeight()
            .background(action.background)
            // A swipe layer's action, uncovered by the finger's drag on a touch screen: its solid colour is the
            // feedback (mock v1), a hover or press overlay would tint the status colour.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onTap() },
        contentAlignment = if (narrow) Alignment.Center else innerAlignment,
    ) {
        // A fixed 72dp column, so the icon and word never squeeze: centred while the action slides in
        // narrower than that, and at the inner edge (beside the row) once it is wider, as the full-swipe
        // action is past the full swipe (mock v1, #785).
        Column(
            Modifier
                .wrapContentWidth(
                    when {
                        narrow -> Alignment.CenterHorizontally
                        innerEdgeAtEnd -> Alignment.End
                        else -> Alignment.Start
                    },
                    unbounded = true,
                )
                .width(RaftSwipeRowActionWidth),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            action.icon(action.foreground)
            RaftText(
                text = action.label,
                // 12sp semibold (mock v1): caption at 600.
                style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = action.foreground,
                maxLines = 1,
            )
        }
    }
}
