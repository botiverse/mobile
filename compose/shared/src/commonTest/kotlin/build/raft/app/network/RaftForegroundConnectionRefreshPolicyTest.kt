package build.raft.app.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
}
