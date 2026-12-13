package build.raft.designsystem

import androidx.compose.ui.unit.Density
import build.raft.designsystem.components.RaftDrawerDetent
import build.raft.designsystem.components.RaftDrawerState
import kotlin.test.Test
import kotlin.test.assertEquals

/** [RaftDrawerState] with `dismissByDragEnabled` off (dm:@artin:#225): a drag never takes it below its lowest detent. */
class RaftDrawerDismissByDragTest {
    private fun state(dismissByDrag: Boolean) =
        RaftDrawerState(listOf(RaftDrawerDetent.Fraction(0.5f), RaftDrawerDetent.Fraction(0.8f))).apply {
            windowPx = 1000f
            density = Density(1f)
            dismissByDragEnabled = dismissByDrag
        }

    @Test
    fun aDragDownGoesBelowTheLowestDetentWhenDismissingIsOn() {
        val drawer = state(dismissByDrag = true)
        drawer.moveBy(400f)
        assertEquals(100f, drawer.extent)
        drawer.moveBy(400f)
        assertEquals(0f, drawer.extent)
    }

    @Test
    fun aDragDownStopsAtTheLowestDetentWhenDismissingIsOff() {
        val drawer = state(dismissByDrag = false)
        drawer.moveBy(400f)
        assertEquals(500f, drawer.extent)
        // It still moves between detents: up to the tallest, and back down to the lowest.
        drawer.moveBy(-250f)
        assertEquals(750f, drawer.extent)
        drawer.moveBy(-500f)
        assertEquals(800f, drawer.extent)
        drawer.moveBy(1_000f)
        assertEquals(500f, drawer.extent)
    }

    @Test
    fun turnedOffMidDragItGoesNoLowerThanItIs() {
        val drawer = state(dismissByDrag = true)
        drawer.moveBy(300f)
        assertEquals(200f, drawer.extent)
        drawer.dismissByDragEnabled = false
        drawer.moveBy(100f)
        assertEquals(200f, drawer.extent)
        drawer.moveBy(-100f)
        assertEquals(300f, drawer.extent)
    }
}
