package build.raft.designsystem.gesture

import kotlin.test.Test
import kotlin.test.assertEquals

class RaftBackSwipePagingTest {
    private val slop = 10f

    private fun decide(
        dx: Float,
        dy: Float = 0f,
        isLtr: Boolean = true,
        host: Boolean = true,
        edge: Boolean = false,
        canPageBackward: Boolean,
    ) = raftPagingDragDecision(dx, dy, slop, isLtr, host, edge, canPageBackward)

    @Test
    fun backDragOnTheFirstItemIsLeftToTheHost() {
        assertEquals(RaftPagingDragDecision.Release, decide(12f, canPageBackward = false))
        assertEquals(RaftPagingDragDecision.Release, decide(-12f, isLtr = false, canPageBackward = false))
    }

    @Test
    fun backDragPastTheFirstItemPagesBackFromTheBody() {
        assertEquals(RaftPagingDragDecision.Claim, decide(12f, canPageBackward = true))
        assertEquals(RaftPagingDragDecision.Claim, decide(-12f, isLtr = false, canPageBackward = true))
    }

    @Test
    fun backDragFromTheLeadingEdgeAlwaysPopsThePage() {
        assertEquals(RaftPagingDragDecision.Release, decide(12f, edge = true, canPageBackward = true))
        assertEquals(RaftPagingDragDecision.Release, decide(-12f, isLtr = false, edge = true, canPageBackward = true))
    }

    // A 300px page, 3 pages, the anchored drag's 400 px/s fling.
    private fun settle(page: Int, fraction: Float, velocity: Float = 0f, count: Int = 3) =
        raftPagerSettlePage(page, fraction, count, pageSizePx = 300f, velocity = velocity, flingPx = 400f)

    @Test
    fun aSlowReleaseSettlesOnTheNearestPage() {
        assertEquals(1, settle(1, 0.3f))
        assertEquals(1, settle(1, -0.3f))
        // Just under the fling speed: still the nearest.
        assertEquals(1, settle(1, 0.3f, velocity = 399f))
        assertEquals(1, settle(1, -0.3f, velocity = -399f))
    }

    @Test
    fun aFlingGoesToTheNextPageItsWay() {
        assertEquals(2, settle(1, 0.3f, velocity = 400f))
        assertEquals(0, settle(1, -0.3f, velocity = -400f))
        // Flicked back against a drag forward: the page it came from.
        assertEquals(1, settle(1, 0.3f, velocity = -900f))
        assertEquals(1, settle(1, -0.3f, velocity = 900f))
        // However fast, one page at most.
        assertEquals(2, settle(1, 0.49f, velocity = 20_000f))
        assertEquals(0, settle(1, -0.49f, velocity = -20_000f))
    }

    @Test
    fun theFirstAndLastPagesHoldAFlingPastThem() {
        assertEquals(0, settle(0, 0f, velocity = -900f))
        assertEquals(2, settle(2, 0f, velocity = 900f))
        assertEquals(1, settle(0, 0.1f, velocity = 900f))
        assertEquals(0, settle(0, 0f, velocity = 900f, count = 1))
    }

    @Test
    fun anUnmeasuredPagerStaysWhereItIs() {
        assertEquals(1, raftPagerSettlePage(1, 0.3f, 3, pageSizePx = 0f, velocity = 900f, flingPx = 400f))
        assertEquals(0, raftPagerSettlePage(0, 0f, 0, pageSizePx = 300f, velocity = 900f, flingPx = 400f))
    }
}
