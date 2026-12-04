package build.raft.designsystem

import build.raft.designsystem.gesture.RaftAnchoredDragState
import build.raft.designsystem.gesture.raftAnchoredDragTarget
import build.raft.designsystem.haptics.RaftHaptics
import build.raft.designsystem.haptics.RaftThresholdHaptic
import build.raft.designsystem.motion.RaftSpring
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** The anchored drag primitive (#proj-mobile:#540): anchor choice, the threshold buzz and its dead zone, the settle. */
class RaftAnchoredDragTest {
    private class FakeHaptics : RaftHaptics {
        val played = mutableListOf<String>()

        override fun longPress() {
            played += "longPress"
        }

        override fun threshold() {
            played += "threshold"
        }

        override fun tick() {
            played += "tick"
        }

        override fun result(success: Boolean) {
            played += "result($success)"
        }
    }

    private enum class Row { Start, Closed, End }

    private val fling = 400f
    private val anchors = listOf(-72f, 0f, 144f)

    private fun state(haptics: FakeHaptics, hysteresisPx: Float = 12f): RaftAnchoredDragState<Row> =
        RaftAnchoredDragState(
            anchors = mapOf(Row.Start to -72f, Row.Closed to 0f, Row.End to 144f),
            initial = Row.Closed,
            thresholdHaptic = RaftThresholdHaptic(haptics, hysteresisPx),
        ).apply {
            minOffset = -300f
            maxOffset = 300f
            positiveThresholdPx = 180f
            negativeThresholdPx = 180f
            reducedMotion = true
        }

    @Test
    fun slowReleaseGoesToTheNearestAnchor() {
        assertEquals(1, raftAnchoredDragTarget(offset = 71f, velocity = 0f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(2, raftAnchoredDragTarget(offset = 73f, velocity = 0f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(0, raftAnchoredDragTarget(offset = -40f, velocity = 0f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(1, raftAnchoredDragTarget(offset = -30f, velocity = 399f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(2, raftAnchoredDragTarget(offset = 250f, velocity = 0f, anchors = anchors, flingVelocityPx = fling))
    }

    @Test
    fun flingGoesToTheNextAnchorItsWay() {
        assertEquals(2, raftAnchoredDragTarget(offset = 10f, velocity = 400f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(1, raftAnchoredDragTarget(offset = 130f, velocity = -400f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(0, raftAnchoredDragTarget(offset = -10f, velocity = -900f, anchors = anchors, flingVelocityPx = fling))
        // Past the last anchor that way: the last one.
        assertEquals(2, raftAnchoredDragTarget(offset = 200f, velocity = 900f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(0, raftAnchoredDragTarget(offset = -100f, velocity = -900f, anchors = anchors, flingVelocityPx = fling))
        // Exactly on an anchor stays there.
        assertEquals(2, raftAnchoredDragTarget(offset = 144f, velocity = 900f, anchors = anchors, flingVelocityPx = fling))
    }

    @Test
    fun aFlingCanLeaveTheAnchorItIsReleasedOn() {
        // Without a leave distance a fling released on an anchor stays there; with one, it goes on.
        assertEquals(1, raftAnchoredDragTarget(offset = 0f, velocity = 900f, anchors = anchors, flingVelocityPx = fling))
        assertEquals(2, raftAnchoredDragTarget(offset = 0f, velocity = 900f, anchors = anchors, flingVelocityPx = fling, flingLeavesAnchorPx = 1f))
        assertEquals(0, raftAnchoredDragTarget(offset = 0.5f, velocity = -900f, anchors = anchors, flingVelocityPx = fling, flingLeavesAnchorPx = 1f))
        // Beyond the leave distance the anchor ahead is still ahead.
        assertEquals(1, raftAnchoredDragTarget(offset = -2f, velocity = 900f, anchors = anchors, flingVelocityPx = fling, flingLeavesAnchorPx = 1f))
        // Past the last anchor that way: the last one.
        assertEquals(2, raftAnchoredDragTarget(offset = 144f, velocity = 900f, anchors = anchors, flingVelocityPx = fling, flingLeavesAnchorPx = 1f))
        assertEquals(0, raftAnchoredDragTarget(offset = -72f, velocity = -900f, anchors = anchors, flingVelocityPx = fling, flingLeavesAnchorPx = 1f))
        // A slow release ignores it: the nearest.
        assertEquals(1, raftAnchoredDragTarget(offset = 0f, velocity = 100f, anchors = anchors, flingVelocityPx = fling, flingLeavesAnchorPx = 1f))
    }

    @Test
    fun oneAnchorIsAlwaysTheTarget() {
        assertEquals(0, raftAnchoredDragTarget(offset = 50f, velocity = -900f, anchors = listOf(0f), flingVelocityPx = fling))
    }

    @Test
    fun crossingTheThresholdBuzzesOnceOnTheCrossingMove() {
        val haptics = FakeHaptics()
        val drag = state(haptics)
        drag.onDragStarted()
        drag.dispatchDelta(100f)
        assertFalse(drag.isPastThreshold)
        assertEquals(emptyList<String>(), haptics.played)
        drag.dispatchDelta(90f)
        assertTrue(drag.isPastThreshold)
        assertEquals(listOf("threshold"), haptics.played)
        drag.dispatchDelta(40f)
        assertEquals(listOf("threshold"), haptics.played, "further past: no second buzz")
    }

    @Test
    fun aFingerHoveringOnTheLineStaysQuietInsideTheDeadZone() {
        val haptics = FakeHaptics()
        val drag = state(haptics)
        drag.onDragStarted()
        drag.dispatchDelta(181f)
        drag.dispatchDelta(-10f) // 171: inside 180 - 12
        assertTrue(drag.isPastThreshold, "still armed inside the dead zone")
        drag.dispatchDelta(10f)
        assertEquals(listOf("threshold"), haptics.played)
        drag.dispatchDelta(-14f) // 167: out of the dead zone, disarmed
        assertFalse(drag.isPastThreshold)
        drag.dispatchDelta(14f) // 181 again: a new crossing
        assertEquals(listOf("threshold", "threshold"), haptics.played)
    }

    @Test
    fun theNegativeSideHasItsOwnThreshold() {
        val haptics = FakeHaptics()
        val drag = state(haptics)
        drag.negativeThresholdPx = Float.POSITIVE_INFINITY
        drag.onDragStarted()
        drag.dispatchDelta(-250f)
        assertFalse(drag.isPastThreshold, "no trigger below 0")
        drag.negativeThresholdPx = 100f
        drag.dispatchDelta(-1f)
        assertTrue(drag.isPastThreshold)
        assertEquals(listOf("threshold"), haptics.played)
    }

    @Test
    fun aDragThatStartsPastTheThresholdDoesNotBuzz() = runTest {
        val haptics = FakeHaptics()
        val drag = state(haptics)
        drag.anchors = mapOf(Row.Start to -72f, Row.Closed to 0f, Row.End to 200f)
        drag.snapTo(Row.End)
        drag.onDragStarted()
        assertTrue(drag.isPastThreshold)
        drag.dispatchDelta(5f)
        assertEquals(emptyList<String>(), haptics.played)
    }

    @Test
    fun aFingerCannotTakeItPastItsBounds() {
        val drag = state(FakeHaptics())
        drag.onDragStarted()
        assertEquals(300f, drag.dispatchDelta(1_000f))
        assertEquals(300f, drag.offset)
        assertEquals(-600f, drag.dispatchDelta(-1_000f))
        assertEquals(-300f, drag.offset)
    }

    @Test
    fun withoutBoundsTheAnchorsAreTheBounds() {
        val drag = state(FakeHaptics())
        drag.minOffset = null
        drag.maxOffset = null
        drag.onDragStarted()
        drag.dispatchDelta(1_000f)
        assertEquals(144f, drag.offset)
    }

    @Test
    fun settleLandsOnTheChosenAnchorAndDisarms() = runTest {
        val haptics = FakeHaptics()
        val drag = state(haptics)
        drag.onDragStarted()
        drag.dispatchDelta(200f)
        assertTrue(drag.isPastThreshold)
        assertEquals(Row.End, drag.settle(velocity = 0f, flingVelocityPx = fling))
        assertEquals(144f, drag.offset)
        assertEquals(Row.End, drag.current)
        assertFalse(drag.isPastThreshold)
        assertFalse(drag.isDragging)
        // Swinging back past the line during a settle is not a finger: no buzz.
        drag.onDragStarted()
        drag.dispatchDelta(-100f)
        assertEquals(Row.Closed, drag.settle(velocity = -900f, flingVelocityPx = fling))
        assertEquals(0f, drag.offset)
        assertEquals(listOf("threshold"), haptics.played)
    }

    @Test
    fun springTokensMatchAppleAndHarmonyOs() {
        // Apple: Spring(duration: 0.5) has stiffness 157.9 at mass 1.
        assertTrue(abs(RaftSpring.Default.stiffness - 157.91f) < 0.05f, "${RaftSpring.Default.stiffness}")
        assertEquals(0.85f, RaftSpring.Default.dampingRatio)
        // interactiveSpring / responsiveSpringMotion: response 0.15, damping 0.86.
        assertTrue(abs(RaftSpring.Follow.stiffness - 1754.6f) < 0.5f, "${RaftSpring.Follow.stiffness}")
        assertEquals(0.86f, RaftSpring.Follow.dampingRatio)
    }
}
