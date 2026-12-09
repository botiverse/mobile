package build.raft.app.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #proj-mobile:#602: a return after at least 10 s in the background starts on fresh connections. */
class RaftForegroundConnectionRefreshPolicyTest {
    private var now = 0L
    private val policy = RaftForegroundConnectionRefreshPolicy(minBackgroundMillis = 10_000L, nowMillis = { now })

    @Test
    fun aShortBackgroundKeepsTheConnections() {
        policy.onProcessVisibility(foreground = false)
        now += 9_999L
        assertNull(policy.onProcessVisibility(foreground = true))
    }

    @Test
    fun tenSecondsInTheBackgroundRefreshesThemOnce() {
        policy.onProcessVisibility(foreground = false)
        now += 10_000L
        assertEquals(10_000L, policy.onProcessVisibility(foreground = true))
        now += 60_000L
        assertNull(policy.onProcessVisibility(foreground = true), "a repeated foreground report is not a return")
    }

    @Test
    fun theBackgroundCountsFromItsFirstReport() {
        policy.onProcessVisibility(foreground = false)
        now += 8_000L
        policy.onProcessVisibility(foreground = false)
        now += 2_000L
        assertEquals(10_000L, policy.onProcessVisibility(foreground = true))
    }

    @Test
    fun aForegroundWithNoBackgroundBeforeItRefreshesNothing() {
        now += 60_000L
        assertNull(policy.onProcessVisibility(foreground = true))
    }

    // #proj-mobile:#602: the window of the foreground-return sync retry.
    @Test
    fun aReturnIsABackgroundToForegroundEdgeOnly() {
        val clock = RaftForegroundReturnClock(nowMillis = { now })
        clock.onProcessVisibility(foreground = true)
        assertFalse(clock.returnedWithin(15_000L), "the first report (a launch) is not a return")

        clock.onProcessVisibility(foreground = false)
        now += 60_000L
        clock.onProcessVisibility(foreground = true)
        now += 15_000L
        assertTrue(clock.returnedWithin(15_000L))
        now += 1L
        assertFalse(clock.returnedWithin(15_000L))

        clock.onProcessVisibility(foreground = true)
        assertFalse(clock.returnedWithin(15_000L), "a repeated foreground report is not a return")

        clock.onProcessVisibility(foreground = false)
        clock.onProcessVisibility(foreground = true)
        clock.onProcessVisibility(foreground = false)
        assertFalse(clock.returnedWithin(15_000L), "in the background it is no return window")
    }
}
