package build.raft.designsystem

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftDrawerDetent
import build.raft.designsystem.components.raftDrawerDetentPx
import build.raft.designsystem.components.raftDrawerSettle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Where a released [build.raft.designsystem.components.RaftDrawer] with detents goes. */
class RaftDrawerSettleTest {
    private val fling = 400f
    private val closed = -1

    // The default detents: 82% and the whole window (the assistant's panel).
    private val default = 640f
    private val full = 780f

    private fun settle(extent: Float, velocityDown: Float = 0f) = raftDrawerSettle(extent, velocityDown, listOf(default, full), fling)

    @Test
    fun aSlowReleaseGoesToTheNearestDetent() {
        assertEquals(1, settle(750f))
        assertEquals(0, settle(700f))
        assertEquals(0, settle(330f))
        // Dragged more than half of the lowest detent down: it closes.
        assertEquals(closed, settle(310f))
    }

    @Test
    fun aFlingGoesToTheNextDetentInItsDirection() {
        assertEquals(1, settle(650f, velocityDown = -1_000f))
        assertEquals(0, settle(770f, velocityDown = 1_000f))
        assertEquals(closed, settle(630f, velocityDown = 1_000f))
        // From the lowest detent a fling down closes; from full it stops at the lower detent first.
        assertEquals(closed, settle(default, velocityDown = 1_000f))
        assertEquals(0, settle(full, velocityDown = 1_000f))
        assertEquals(1, settle(full, velocityDown = -1_000f))
    }

    // The web message sheet's detents in a 1000px window: 48%, 72% and 82%.
    private val stops = listOf(480f, 720f, 820f)

    private fun settle3(extent: Float, velocityDown: Float = 0f) = raftDrawerSettle(extent, velocityDown, stops, fling)

    @Test
    fun threeDetentsSettleAtTheNearestOrStepOneAtATime() {
        // A slow release: the nearest of closed, 48%, 72%, 82%.
        assertEquals(closed, settle3(230f))
        assertEquals(0, settle3(250f))
        assertEquals(0, settle3(590f))
        assertEquals(1, settle3(610f))
        assertEquals(1, settle3(760f))
        assertEquals(2, settle3(780f))
        // A fling up steps one detent up, and stays at the top.
        assertEquals(1, settle3(480f, velocityDown = -1_000f))
        assertEquals(2, settle3(720f, velocityDown = -1_000f))
        assertEquals(2, settle3(820f, velocityDown = -1_000f))
        // A fling down steps one detent down, then closes.
        assertEquals(1, settle3(820f, velocityDown = 1_000f))
        assertEquals(0, settle3(720f, velocityDown = 1_000f))
        assertEquals(closed, settle3(480f, velocityDown = 1_000f))
        // Released between two detents, a fling goes to the next one in its direction.
        assertEquals(1, settle3(600f, velocityDown = -1_000f))
        assertEquals(0, settle3(600f, velocityDown = 1_000f))
        // Not fast enough to be a fling: the nearest.
        assertEquals(0, settle3(500f, velocityDown = -300f))
    }

    @Test
    fun theReleaseVelocityPicksTheDetent() {
        // Released at 650px (between 48% and 72%) it goes to 72%, the nearest, unless flicked down.
        assertEquals(1, settle3(650f))
        assertEquals(1, settle3(650f, velocityDown = -1_000f))
        assertEquals(0, settle3(650f, velocityDown = 1_000f))
        // Released at 590px it goes to 48%, the nearest, unless flicked up.
        assertEquals(0, settle3(590f))
        assertEquals(1, settle3(590f, velocityDown = -1_000f))
        // The fling speed is the anchored drag's (400dp/s): 400 counts, just under does not.
        assertEquals(0, settle3(650f, velocityDown = 400f))
        assertEquals(1, settle3(650f, velocityDown = 399f))
        assertEquals(1, settle3(590f, velocityDown = -400f))
        assertEquals(0, settle3(590f, velocityDown = -399f))
        // A fling however fast steps one detent, never two.
        assertEquals(1, settle3(490f, velocityDown = -20_000f))
        assertEquals(1, settle3(810f, velocityDown = 20_000f))
        // A slow release far below the lowest detent closes; a fling up from there opens the lowest.
        assertEquals(closed, settle3(100f, velocityDown = 300f))
        assertEquals(0, settle3(100f, velocityDown = -1_000f))
    }

    @Test
    fun aFlingFromWithinAPixelOfADetentLeavesIt() {
        // The finger barely moved the sheet off 72%: the flick still steps to the next detent.
        assertEquals(2, settle3(720.5f, velocityDown = -1_000f))
        assertEquals(0, settle3(719.5f, velocityDown = 1_000f))
        assertEquals(1, settle3(481f, velocityDown = -1_000f))
        // More than a pixel short of 72% on the way up: 72% is still ahead, so it stops there.
        assertEquals(1, settle3(718f, velocityDown = -1_000f))
        assertEquals(1, settle3(722f, velocityDown = 1_000f))
    }

    @Test
    fun aSingleDetentSettlesThereOrCloses() {
        assertEquals(0, raftDrawerSettle(700f, 0f, listOf(820f), fling))
        assertEquals(0, raftDrawerSettle(820f, -1_000f, listOf(820f), fling))
        assertEquals(closed, raftDrawerSettle(820f, 1_000f, listOf(820f), fling))
        assertEquals(closed, raftDrawerSettle(400f, 0f, listOf(820f), fling))
    }

    @Test
    fun detentsResolveAgainstTheWindow() {
        val density = Density(3f)
        // A fraction is floored to a whole px, as the 82% of a drawer without detents.
        assertEquals(691f, raftDrawerDetentPx(RaftDrawerDetent.Default, 843f, density))
        assertEquals(843f, raftDrawerDetentPx(RaftDrawerDetent.Full, 843f, density))
        assertEquals(404f, raftDrawerDetentPx(RaftDrawerDetent.Fraction(0.48f), 843f, density))
        assertEquals(600f, raftDrawerDetentPx(RaftDrawerDetent.Height(200.dp), 843f, density))
        // Never taller than the window.
        assertEquals(843f, raftDrawerDetentPx(RaftDrawerDetent.Height(400.dp), 843f, density))
        assertEquals(RaftDrawerDetent.Fraction(0.82f), RaftDrawerDetent.Default)
        assertFailsWith<IllegalArgumentException> { RaftDrawerDetent.Fraction(0f) }
        assertFailsWith<IllegalArgumentException> { RaftDrawerDetent.Fraction(1.2f) }
    }
}
