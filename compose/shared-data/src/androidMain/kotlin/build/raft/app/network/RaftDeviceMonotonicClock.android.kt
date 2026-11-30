package build.raft.app.network

import android.os.SystemClock
import build.raft.app.RaftCoreInternalApi

@RaftCoreInternalApi actual fun raftDeviceMonotonicClockSnapshotOrNull(): RaftDeviceMonotonicClockSnapshot? =
    runCatching {
        val uptimeMs = SystemClock.uptimeMillis()
        val boottimeMs = SystemClock.elapsedRealtime()
        // Pure JVM tests using Android returnDefaultValues stubs return 0 for both clocks.
        if (uptimeMs <= 0L && boottimeMs <= 0L) {
            null
        } else {
            RaftDeviceMonotonicClockSnapshot(
                uptimeMs = uptimeMs,
                boottimeMs = boottimeMs,
            )
        }
    }.getOrNull()
