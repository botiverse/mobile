package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.GameController.GCMouse
import platform.GameController.GCMouseDidConnectNotification
import platform.GameController.GCMouseDidDisconnectNotification

/**
 * Whether a hardware mouse or trackpad is connected, for the whole app: GameController's [GCMouse]
 * (`GCMouse.current != null || GCMouse.mice().isNotEmpty()` while a Magic Keyboard trackpad or
 * Bluetooth mouse is attached), kept current by its connect/disconnect notifications. Snapshot
 * state, so composables reading [raftPlatformMessageTextPointerSelectable] recompose when a pointer
 * comes or goes.
 */
@RaftCoreInternalApi object RaftIosHardwarePointerState {
    var connected: Boolean by mutableStateOf(hasConnectedPointer())
        private set

    private var installed = false

    /** Starts following connects and disconnects; idempotent. Main thread (UIKit hooks, composition). */
    fun install() {
        if (installed) return
        installed = true
        val center = NSNotificationCenter.defaultCenter
        // The observers live as long as the process: they are never removed.
        listOf(GCMouseDidConnectNotification, GCMouseDidDisconnectNotification).forEach { name ->
            center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> refresh() }
        }
        // GameController can surface a pointer that was attached at launch after the first read.
        refresh()
    }

    private fun refresh() {
        val next = hasConnectedPointer()
        if (connected != next) connected = next
    }

    private fun hasConnectedPointer(): Boolean =
        GCMouse.current != null || GCMouse.mice().isNotEmpty()
}
