package build.raft.app.network

import build.raft.app.RaftCoreInternalApi

/**
 * When a transport lane's or pool's connections should be replaced (Hands 43837e84, 4d56f4cf).
 *
 * Shared by iOS (`RaftDarwinLane`, replacing `NSURLSession`) and Android/JVM (`RaftOkHttpLanes`,
 * rotating `ConnectionPool` generations so new calls escape a half-open HTTP/2 connection even
 * while earlier streams remain stuck in flight):
 *
 * - [timeoutsToRecycle] stalled timeouts in a row on the current generation replace it; one
 *   timeout alone can be a slow endpoint.
 * - Any non-stalled answer on the current generation resets the consecutive-timeout count.
 * - Outcomes of calls that ran on an earlier generation ([callGeneration]) are ignored: the burst
 *   of timeouts or resets still draining from a replaced generation says nothing about the new one.
 * - At most one automatic replacement per [minIntervalMillis], so a network that is down for
 *   everyone does not churn sessions or pools.
 *
 * Not thread-safe: callers synchronize access under their lane/pool lock.
 */
@RaftCoreInternalApi class RaftConnectionRecyclePolicy(
    private val timeoutsToRecycle: Int = 2,
    private val minIntervalMillis: Long = 10_000L,
) {
    class Recycle(val reason: String, val consecutiveTimeouts: Int, val generation: Long)

    var generation: Long = 0L
        private set

    private var consecutiveTimeouts = 0
    private var lastRecycleAtMillis: Long? = null

    /** Feeds one finished call; returns a [Recycle] (generation already advanced) when the connections must go. */
    fun record(callGeneration: Long, timedOut: Boolean, nowMillis: Long): Recycle? {
        if (callGeneration != generation) return null
        if (!timedOut) {
            consecutiveTimeouts = 0
            return null
        }
        consecutiveTimeouts += 1
        if (consecutiveTimeouts < timeoutsToRecycle) return null
        val last = lastRecycleAtMillis
        if (last != null && nowMillis - last < minIntervalMillis) return null
        return recycleNow(reason = "consecutive_timeouts", nowMillis = nowMillis)
    }

    /**
     * A call on [callGeneration] lost its connection (`NSURLErrorNetworkConnectionLost` on iOS,
     * #proj-mobile:#602; or HTTP/2 `StreamResetException` / `ConnectionShutdownException` on
     * Android/JVM, Hands 4d56f4cf): the pool it came from is suspect, so replace it, at most once
     * per [minIntervalMillis] (a freshly rotated pool is fresh already). Outcomes of an earlier
     * generation are ignored, as in [record].
     */
    fun recordConnectionLost(
        callGeneration: Long,
        nowMillis: Long,
        reason: String = "connection_lost",
    ): Recycle? {
        if (callGeneration != generation) return null
        val last = lastRecycleAtMillis
        if (last != null && nowMillis - last < minIntervalMillis) return null
        return recycleNow(reason = reason, nowMillis = nowMillis)
    }

    /**
     * Replace the connections now whatever the counts say ([reason], e.g. the process returned
     * from a long background, #proj-mobile:#602). It still starts the [minIntervalMillis] window,
     * so a timeout burst draining right after does not replace the fresh generation again.
     */
    fun forceRecycle(reason: String, nowMillis: Long): Recycle = recycleNow(reason, nowMillis)

    private fun recycleNow(reason: String, nowMillis: Long): Recycle {
        val timeouts = consecutiveTimeouts
        consecutiveTimeouts = 0
        lastRecycleAtMillis = nowMillis
        generation += 1
        return Recycle(reason = reason, consecutiveTimeouts = timeouts, generation = generation)
    }
}
