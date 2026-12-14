package build.raft.designsystem

import build.raft.designsystem.components.RaftHeaderStatusTimer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [RaftHeaderStatusTimer], the timing of RaftHeaderStatusTitle (#proj-mobile:#651): a status
 * shows only after its delay, stays its minimum time once shown, and a new status while one
 * shows replaces it at once.
 */
class RaftHeaderStatusTimerTest {
    private val timer = RaftHeaderStatusTimer()

    private fun at(
        now: Long,
        status: String?,
        delay: Long = 500,
        minVisible: Long = 600,
    ): Long? = timer.update(status, now, delay, minVisible)

    @Test
    fun startsOnTheTitle() {
        assertNull(timer.shown)
        assertNull(timer.lastShown)
        assertNull(at(0, null))
        assertNull(timer.shown)
    }

    @Test
    fun aStatusShorterThanTheDelayNeverShows() {
        assertEquals(500L, at(0, "Updating…"))
        assertEquals(500L, at(300, "Updating…"))
        assertNull(timer.shown)
        assertNull(at(499, null))
        assertNull(timer.shown)
        assertNull(timer.lastShown)
        // The wait starts over when a status comes back.
        assertEquals(1500L, at(1000, "Updating…"))
        at(1400, "Updating…")
        assertNull(timer.shown)
    }

    @Test
    fun aStatusShowsOnceItsDelayHasPassed() {
        assertEquals(1000L, at(0, "Connecting…", delay = 1000))
        at(999, "Connecting…", delay = 1000)
        assertNull(timer.shown)
        assertNull(at(1000, "Connecting…", delay = 1000))
        assertEquals("Connecting…", timer.shown)
        assertEquals("Connecting…", timer.lastShown)
    }

    @Test
    fun aShownStatusStaysItsMinimumAfterItClears() {
        at(0, "Updating…")
        at(500, "Updating…")
        assertEquals("Updating…", timer.shown)
        // Cleared 100ms after it appeared: held until 600ms after it appeared.
        assertEquals(1100L, at(600, null))
        assertEquals("Updating…", timer.shown)
        assertEquals(1100L, at(1099, null))
        assertEquals("Updating…", timer.shown)
        assertNull(at(1100, null))
        assertNull(timer.shown)
        // Kept for the fade out.
        assertEquals("Updating…", timer.lastShown)
    }

    @Test
    fun aStatusClearedAfterItsMinimumGoesAtOnce() {
        at(0, "Updating…")
        at(500, "Updating…")
        assertNull(at(2000, null))
        assertNull(timer.shown)
    }

    @Test
    fun aNewStatusWhileOneShowsSwapsWithoutAnotherDelay() {
        at(0, "Waiting for network…", delay = 1000)
        at(1000, "Waiting for network…", delay = 1000)
        assertEquals("Waiting for network…", timer.shown)
        assertNull(at(1200, "Connecting…", delay = 1000))
        assertEquals("Connecting…", timer.shown)
        assertNull(at(1300, "Updating…"))
        assertEquals("Updating…", timer.shown)
        assertEquals("Updating…", timer.lastShown)
    }

    @Test
    fun aStatusReturningDuringTheMinimumKeepsShowing() {
        at(0, "Updating…")
        at(500, "Updating…")
        at(600, null)
        assertNull(at(700, "Connecting…"))
        assertEquals("Connecting…", timer.shown)
    }

    @Test
    fun noDelayShowsAtOnce() {
        assertNull(at(0, "Updating…", delay = 0))
        assertEquals("Updating…", timer.shown)
    }

    @Test
    fun anInitialStatusCountsItsMinimumFromTheFirstUpdate() {
        val initial = RaftHeaderStatusTimer(initial = "Connecting…")
        assertEquals("Connecting…", initial.shown)
        assertEquals(10_600L, initial.update(null, 10_000, 500, 600))
        assertEquals("Connecting…", initial.shown)
        assertNull(initial.update(null, 10_600, 500, 600))
        assertNull(initial.shown)
    }
}
