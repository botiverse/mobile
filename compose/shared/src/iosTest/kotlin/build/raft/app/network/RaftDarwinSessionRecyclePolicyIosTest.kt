package build.raft.app.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Hands 43837e84: when a lane's NSURLSession is replaced after its reused connection stops answering. */
class RaftDarwinSessionRecyclePolicyIosTest {
    @Test
    fun oneTimeoutIsASlowEndpointTwoInARowReplaceTheSession() {
        val policy = RaftDarwinSessionRecyclePolicy()
        assertNull(policy.record(callGeneration = 0, timedOut = true, nowMillis = 1_000))
        val recycle = assertNotNull(policy.record(callGeneration = 0, timedOut = true, nowMillis = 1_100))
        assertEquals("consecutive_timeouts", recycle.reason)
        assertEquals(2, recycle.consecutiveTimeouts)
        assertEquals(1L, recycle.generation)
        assertEquals(1L, policy.generation)
    }

    @Test
    fun aLostConnectionReplacesTheSessionOncePerWindow() {
        val policy = RaftDarwinSessionRecyclePolicy(minIntervalMillis = 10_000)
        val recycle = assertNotNull(policy.recordConnectionLost(callGeneration = 0, nowMillis = 1_000))
        assertEquals("connection_lost", recycle.reason)
        assertEquals(1L, policy.generation)
        // A late outcome of the replaced session, and a second loss inside the window, replace nothing.
        assertNull(policy.recordConnectionLost(callGeneration = 0, nowMillis = 1_100))
        assertNull(policy.recordConnectionLost(callGeneration = 1, nowMillis = 5_000))
        assertNotNull(policy.recordConnectionLost(callGeneration = 1, nowMillis = 11_000))
    }

    @Test
    fun aForcedRecycleAlwaysReplacesAndStartsTheWindow() {
        val policy = RaftDarwinSessionRecyclePolicy(minIntervalMillis = 10_000)
        assertEquals("foreground", policy.forceRecycle("foreground", nowMillis = 1_000).reason)
        assertEquals(2L, policy.forceRecycle("foreground", nowMillis = 1_001).generation)
        // Two timeouts right after a forced replacement do not replace the fresh session again.
        assertNull(policy.record(callGeneration = 2, timedOut = true, nowMillis = 2_000))
        assertNull(policy.record(callGeneration = 2, timedOut = true, nowMillis = 2_100))
    }
}
