@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import platform.Foundation.NSProcessInfo
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_queue_create

/**
 * #proj-mobile:#604: the prefetch policy's view of the device. The network comes from one process-wide
 * `NWPathMonitor` (started on first use): satisfied and not expensive = unmetered, expensive = metered,
 * `isConstrained` = Low Data Mode; Low Power Mode from `NSProcessInfo`. Before the first path update the
 * device reads as offline: the queue stays paused (fail closed).
 */
@RaftCoreInternalApi actual fun platformSyncCorePrefetchDeviceConditions(): SyncCorePrefetchDeviceConditions =
    SyncCorePrefetchDeviceConditions {
        val network = IosSyncCorePrefetchNetworkPath.current() ?: return@SyncCorePrefetchDeviceConditions SyncCorePrefetchDeviceState.Unknown
        val lowPower = runCatching { NSProcessInfo.processInfo.lowPowerModeEnabled }.getOrDefault(true)
        network.copy(lowPowerMode = lowPower)
    }

private object IosSyncCorePrefetchNetworkPath {
    private val lock = SynchronizedObject()
    private var latest: SyncCorePrefetchDeviceState? = null
    private var started = false
    /** Kept so the monitor lives as long as the process. */
    private var monitor: Any? = null

    fun current(): SyncCorePrefetchDeviceState? {
        startIfNeeded()
        return synchronized(lock) { latest }
    }

    private fun startIfNeeded() {
        val shouldStart =
            synchronized(lock) {
                if (started) {
                    false
                } else {
                    started = true
                    true
                }
            }
        if (!shouldStart) return
        val created = nw_path_monitor_create() ?: return
        synchronized(lock) { monitor = created }
        nw_path_monitor_set_update_handler(created) { path ->
            val state =
                if (path == null || nw_path_get_status(path) != nw_path_status_satisfied) {
                    SyncCorePrefetchDeviceState.Unknown
                } else {
                    SyncCorePrefetchDeviceState(
                        network =
                            if (nw_path_is_expensive(path)) {
                                SyncCorePrefetchNetwork.Metered
                            } else {
                                SyncCorePrefetchNetwork.Unmetered
                            },
                        dataSaver = nw_path_is_constrained(path),
                    )
                }
            synchronized(lock) { latest = state }
        }
        nw_path_monitor_set_queue(created, dispatch_queue_create("build.raft.sync-core-prefetch-path", null))
        nw_path_monitor_start(created)
    }
}
