package build.raft.app.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RaftConnectionRecyclePolicyTest {
    @Test
    fun recyclesAfterConsecutiveTimeoutsResetsOnAnswerAndIgnoresStaleGenerations() {
        val policy = RaftConnectionRecyclePolicy(timeoutsToRecycle = 2, minIntervalMillis = 10_000L)
        assertEquals(0L, policy.generation)

        // Single timeout does not recycle; an answer resets the count.
        assertNull(policy.record(callGeneration = 0L, timedOut = true, nowMillis = 1_000L))
        assertNull(policy.record(callGeneration = 0L, timedOut = false, nowMillis = 1_200L))
        assertNull(policy.record(callGeneration = 0L, timedOut = true, nowMillis = 2_000L))
        assertEquals(0L, policy.generation)

        // Second consecutive timeout recycles generation 0 -> 1.
        val recycled = assertNotNull(policy.record(callGeneration = 0L, timedOut = true, nowMillis = 3_000L))
        assertEquals("consecutive_timeouts", recycled.reason)
        assertEquals(2, recycled.consecutiveTimeouts)
        assertEquals(1L, recycled.generation)
        assertEquals(1L, policy.generation)

        // Draining timeouts from generation 0 are ignored.
        assertNull(policy.record(callGeneration = 0L, timedOut = true, nowMillis = 3_500L))
        assertNull(policy.record(callGeneration = 0L, timedOut = true, nowMillis = 15_000L))
        assertEquals(1L, policy.generation)

        // Two timeouts on generation 1 inside minIntervalMillis do not recycle yet; once the window passes, they do.
        assertNull(policy.record(callGeneration = 1L, timedOut = true, nowMillis = 5_000L))
        assertNull(policy.record(callGeneration = 1L, timedOut = true, nowMillis = 6_000L))
        val recycledAgain = assertNotNull(policy.record(callGeneration = 1L, timedOut = true, nowMillis = 13_000L))
        assertEquals(2L, recycledAgain.generation)
        assertEquals(3, recycledAgain.consecutiveTimeouts)
    }

    @Test
    fun connectionLostAndForceRecycleRespectThrottleAndCustomReason() {
        val policy = RaftConnectionRecyclePolicy(timeoutsToRecycle = 2, minIntervalMillis = 10_000L)

        val first = assertNotNull(policy.recordConnectionLost(callGeneration = 0L, nowMillis = 1_000L, reason = "h2_reset_foreground"))
        assertEquals("h2_reset_foreground", first.reason)
        assertEquals(1L, first.generation)

        // Stale generation and inside cooldown window are ignored.
        assertNull(policy.recordConnectionLost(callGeneration = 0L, nowMillis = 20_000L, reason = "h2_reset_foreground"))
        assertNull(policy.recordConnectionLost(callGeneration = 1L, nowMillis = 5_000L, reason = "h2_reset_foreground"))

        // Explicit forceRecycle bypasses cooldown and advances generation + starts a new cooldown window.
        val forced = policy.forceRecycle(reason = "foreground_resume", nowMillis = 6_000L)
        assertEquals("foreground_resume", forced.reason)
        assertEquals(2L, forced.generation)
        assertNull(policy.recordConnectionLost(callGeneration = 2L, nowMillis = 12_000L))
        assertNotNull(policy.recordConnectionLost(callGeneration = 2L, nowMillis = 16_000L))
    }
}
