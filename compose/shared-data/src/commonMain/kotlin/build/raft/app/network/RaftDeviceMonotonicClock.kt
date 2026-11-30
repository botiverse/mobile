package build.raft.app.network

import build.raft.app.RaftCoreInternalApi

/**
 * Minimum divergence between boot-time (includes OS deep sleep) and uptime (pauses during OS deep
 * sleep) required before attributing `os_sleep_ms` on `mobile.http.client`. Absorbs small clock
 * read skew across two syscalls without inventing false positives on active foreground calls.
 */
@RaftCoreInternalApi const val RAFT_OS_SLEEP_DETECTION_MIN_MS: Long = 1_000L

/**
 * Paired monotonic device timestamps sampled together:
 * - [uptimeMs]: monotonic time excluding OS deep sleep (Android `SystemClock.uptimeMillis()`,
 *   iOS `CLOCK_UPTIME_RAW`).
 * - [boottimeMs]: monotonic time including OS deep sleep (Android `SystemClock.elapsedRealtime()`,
 *   iOS `CLOCK_MONOTONIC_RAW`).
 */
@RaftCoreInternalApi data class RaftDeviceMonotonicClockSnapshot(
    val uptimeMs: Long,
    val boottimeMs: Long,
) {
    /**
     * Returns elapsed OS sleep milliseconds between this start snapshot and [end], or `null` if
     * either clock went backwards (e.g. unsupported/stubbed test clock).
     */
    fun sleepDeltaMillisUntil(end: RaftDeviceMonotonicClockSnapshot): Long? {
        val uptimeDelta = end.uptimeMs - uptimeMs
        val boottimeDelta = end.boottimeMs - boottimeMs
        if (uptimeDelta < 0L || boottimeDelta < 0L) return null
        return (boottimeDelta - uptimeDelta).coerceAtLeast(0L)
    }
}

/**
 * Reads paired uptime/boottime monotonic clocks when supported on this platform, or `null` when
 * unavailable (Desktop JVM or pure-JVM unit tests without Android `SystemClock`).
 */
@RaftCoreInternalApi expect fun raftDeviceMonotonicClockSnapshotOrNull(): RaftDeviceMonotonicClockSnapshot?
