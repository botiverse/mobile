package build.raft.designsystem

import build.raft.designsystem.components.RaftSwipeRowDragDecision
import build.raft.designsystem.components.RaftSwipeRowDragPolicy
import build.raft.designsystem.components.RaftSwipeRowRelease
import build.raft.designsystem.components.raftSwipeRowDragDecision
import build.raft.designsystem.components.raftSwipeRowReleaseTarget
import kotlin.test.Test
import kotlin.test.assertEquals

/** RaftSwipeRow's gesture arbitration and release distances (raft-design #785), moved from the Activity list's tests. */
class RaftSwipeRowGestureTest {
    private val width = 400f // full swipe from 240
    private val button = 72f

    @Test
    fun dragIsClaimedOnlyWhenHorizontalTowardTheStartOrBackOnAnOpenRow() {
        val slop = 10f
        data class Case(val dx: Float, val dy: Float, val isLtr: Boolean, val open: Boolean, val expected: RaftSwipeRowDragDecision)
        val cases =
            listOf(
                Case(-4f, 3f, true, open = false, RaftSwipeRowDragDecision.Undecided),
                // Under the claim distance (2 x slop = 20): still undecided, horizontal or not.
                Case(-18f, 9f, true, open = false, RaftSwipeRowDragDecision.Undecided),
                Case(-19f, 0f, true, open = false, RaftSwipeRowDragDecision.Undecided),
                Case(-30f, 5f, true, open = false, RaftSwipeRowDragDecision.Claim),
                // No right swipe: toward the end a closed row leaves the drag to the host (back, pager)...
                Case(30f, 5f, true, open = false, RaftSwipeRowDragDecision.Release),
                // ...and an open row takes it, to close.
                Case(30f, 5f, true, open = true, RaftSwipeRowDragDecision.Claim),
                Case(-30f, 5f, true, open = true, RaftSwipeRowDragDecision.Claim),
                // Vertical-dominant (and a tie) belongs to the list.
                Case(-12f, 40f, true, open = true, RaftSwipeRowDragDecision.Release),
                Case(20f, 20f, true, open = true, RaftSwipeRowDragDecision.Release),
                // Diagonal and mostly vertical: past the slop vertically without 2x horizontal dominance.
                Case(-40f, 25f, true, open = false, RaftSwipeRowDragDecision.Release),
                Case(-22f, 12f, true, open = false, RaftSwipeRowDragDecision.Release),
                Case(-14f, 10f, true, open = false, RaftSwipeRowDragDecision.Release),
                Case(-24f, 12f, true, open = false, RaftSwipeRowDragDecision.Release), // exactly 2x is not more than 2x
                // Clear horizontal intent claims, even with a little vertical drift.
                Case(-30f, 14f, true, open = false, RaftSwipeRowDragDecision.Claim),
                Case(-21f, 0f, true, open = false, RaftSwipeRowDragDecision.Claim),
                // RTL mirrors: the row's start is on the right, the end (and back) is leftward.
                Case(30f, 5f, false, open = false, RaftSwipeRowDragDecision.Claim),
                Case(-30f, 5f, false, open = false, RaftSwipeRowDragDecision.Release),
                Case(-30f, 5f, false, open = true, RaftSwipeRowDragDecision.Claim),
            )
        cases.forEach { case ->
            assertEquals(
                case.expected,
                raftSwipeRowDragDecision(case.dx, case.dy, slop, case.isLtr, canOpen = true, canClose = case.open),
                "$case",
            )
        }
        // A row with no buttons would leave the start direction alone too.
        assertEquals(RaftSwipeRowDragDecision.Release, raftSwipeRowDragDecision(-30f, 5f, slop, true, canOpen = false))
    }

    private fun policy(isLtr: Boolean = true, edge: Boolean = false, open: Boolean = false) =
        RaftSwipeRowDragPolicy(
            touchSlopPx = 10f,
            claimThresholdPx = 20f,
            isLtr = isLtr,
            canOpen = true,
            canClose = open,
            startsInEdgeZone = edge,
        )

    @Test
    fun aStreamThatTurnedVerticalIsLockedOutEvenIfItLaterGoesHorizontal() {
        val p = policy()
        assertEquals(RaftSwipeRowDragDecision.Undecided, p.onMove(-2f, 6f))
        // Scrolling: vertical-dominant past the slop hands the gesture to the list...
        assertEquals(RaftSwipeRowDragDecision.Release, p.onMove(-4f, 14f))
        // ...and the rest of the stream stays with it, however horizontal the finger gets afterwards.
        assertEquals(RaftSwipeRowDragDecision.Release, p.onMove(-80f, 14f))
        assertEquals(RaftSwipeRowDragDecision.Release, p.onMove(-200f, 14f))
    }

    @Test
    fun edgeZoneStreamsAreNeverClaimedAndMirrorInRtl() {
        listOf(30f, -30f).forEach { dx ->
            val p = policy(edge = true, open = true)
            assertEquals(RaftSwipeRowDragDecision.Release, p.onMove(dx, 0f))
            assertEquals(RaftSwipeRowDragDecision.Release, p.onMove(dx * 3, 0f))
        }
        assertEquals(RaftSwipeRowDragDecision.Claim, policy(isLtr = false).onMove(30f, 2f))
        assertEquals(RaftSwipeRowDragDecision.Release, policy(isLtr = false).onMove(-30f, 2f))
        assertEquals(RaftSwipeRowDragDecision.Claim, policy(isLtr = false, open = true).onMove(-30f, 2f))
    }

    @Test
    fun releaseOpensPastHalfTheButtonsClosesShortOfItAndAppliesDonePastSixtyPercent() {
        val two = 2 * button // 144: open past 72
        data class Case(val reveal: Float, val buttons: Float, val expected: RaftSwipeRowRelease)
        listOf(
            Case(0f, two, RaftSwipeRowRelease.Close),
            Case(40f, two, RaftSwipeRowRelease.Close),
            Case(72f, two, RaftSwipeRowRelease.Close), // exactly half is not past it
            Case(73f, two, RaftSwipeRowRelease.Open),
            Case(144f, two, RaftSwipeRowRelease.Open),
            Case(239f, two, RaftSwipeRowRelease.Open),
            Case(240f, two, RaftSwipeRowRelease.FullSwipe),
            Case(400f, two, RaftSwipeRowRelease.FullSwipe),
            // One button (Done only): open past 36.
            Case(36f, button, RaftSwipeRowRelease.Close),
            Case(37f, button, RaftSwipeRowRelease.Open),
            // Three buttons: open past 108.
            Case(108f, 3 * button, RaftSwipeRowRelease.Close),
            Case(109f, 3 * button, RaftSwipeRowRelease.Open),
        ).forEach { case ->
            assertEquals(case.expected, raftSwipeRowReleaseTarget(case.reveal, case.buttons, width), "$case")
        }
        // No measured width, or a row without Done: never Done.
        assertEquals(RaftSwipeRowRelease.Close, raftSwipeRowReleaseTarget(300f, two, 0f))
        assertEquals(RaftSwipeRowRelease.Open, raftSwipeRowReleaseTarget(300f, two, width, fullSwipeEnabled = false))
    }

    @Test
    fun quickFlickOpensOrClosesByDirectionButNeverAppliesDone() {
        val two = 2 * button
        val flick = 1000f
        fun release(reveal: Float, velocity: Float) =
            raftSwipeRowReleaseTarget(reveal, two, width, revealVelocityPxPerSec = velocity, flickVelocityPxPerSec = flick)
        // A short, fast flick toward the buttons opens; a fast flick back closes even past halfway.
        assertEquals(RaftSwipeRowRelease.Open, release(20f, flick))
        assertEquals(RaftSwipeRowRelease.Close, release(120f, -flick))
        // Slower than a flick: distance decides as before.
        assertEquals(RaftSwipeRowRelease.Close, release(20f, flick - 1f))
        assertEquals(RaftSwipeRowRelease.Open, release(120f, -(flick - 1f)))
        // Past 60% is Done whatever the speed; a flick alone never reaches Done.
        assertEquals(RaftSwipeRowRelease.FullSwipe, release(240f, -flick))
        assertEquals(RaftSwipeRowRelease.Open, release(200f, 10 * flick))
    }
}
