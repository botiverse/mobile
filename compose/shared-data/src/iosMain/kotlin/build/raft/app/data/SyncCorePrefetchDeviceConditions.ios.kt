@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import platform.Foundation.NSProcessInfo
import platform.Foundation.lowPowerModeEnabled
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
 * device reads as [SyncCorePrefetchDeviceState.Undetermined]: paused (fail closed), but the queue looks
 * again after a second instead of the 30 s conditions poll, and every path update wakes it at once
 * ([SyncCorePrefetchDeviceConditions.changes]).
 */
@RaftCoreInternalApi actual fun platformSyncCorePrefetchDeviceConditions(): SyncCorePrefetchDeviceConditions =
    IosSyncCorePrefetchDeviceConditions

private object IosSyncCorePrefetchDeviceConditions : SyncCorePrefetchDeviceConditions {
    override fun current(): SyncCorePrefetchDeviceState {
        val network = IosSyncCorePrefetchNetworkPath.current() ?: return SyncCorePrefetchDeviceState.Undetermined
        val lowPower = runCatching { NSProcessInfo.processInfo.lowPowerModeEnabled }.getOrDefault(true)
        return network.copy(lowPowerMode = lowPower)
    }

    override val changes: Flow<Any?>
        get() = IosSyncCorePrefetchNetworkPath.updates
}

private object IosSyncCorePrefetchNetworkPath {
    private val lock = SynchronizedObject()
    private var latest: SyncCorePrefetchDeviceState? = null
    private var started = false
    /** Kept so the monitor lives as long as the process. */
    private var monitor: Any? = null
    private val updateCount = MutableStateFlow(0L)

    /** Ticks on every path update (the monitor starts on first use). */
    val updates: Flow<Long>
        get() {
            startIfNeeded()
            return updateCount
        }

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
        val created = nw_path_monitor_create()
        if (created == null) {
            // No path monitor: the network cannot be read at all. Unknown but allowed (one at a time, as on a
            // metered link) rather than "undetermined" forever, which would re-poll every second.
            synchronized(lock) { latest = SyncCorePrefetchDeviceState(network = SyncCorePrefetchNetwork.Metered) }
            updateCount.update { it + 1 }
            return
        }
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
            updateCount.update { it + 1 }
        }
        nw_path_monitor_set_queue(created, dispatch_queue_create("build.raft.sync-core-prefetch-path", null))
        nw_path_monitor_start(created)
    }
}
