@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app.network

import build.raft.app.RaftCoreInternalApi
import kotlinx.cinterop.convert
import platform.posix.CLOCK_MONOTONIC_RAW
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.clock_gettime_nsec_np

@RaftCoreInternalApi actual fun raftDeviceMonotonicClockSnapshotOrNull(): RaftDeviceMonotonicClockSnapshot? {
    val uptimeNs = clock_gettime_nsec_np(CLOCK_UPTIME_RAW.convert())
    val boottimeNs = clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW.convert())
    if (uptimeNs == 0uL || boottimeNs == 0uL) return null
    return RaftDeviceMonotonicClockSnapshot(
        uptimeMs = (uptimeNs / 1_000_000uL).toLong(),
        boottimeMs = (boottimeNs / 1_000_000uL).toLong(),
    )
}
