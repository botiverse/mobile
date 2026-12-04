package build.raft.app.data

import kotlinx.atomicfu.atomic
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSystemTimeZoneDidChangeNotification
import platform.darwin.NSObjectProtocol

private object IosSystemTimeZoneChangeObserver {
    private val installed = atomic(false)

    @Suppress("unused")
    private var observerToken: NSObjectProtocol? = null

    fun ensureInstalled(onChanged: () -> Unit) {
        if (installed.value || !installed.compareAndSet(expect = false, update = true)) return
        observerToken =
            NSNotificationCenter.defaultCenter.addObserverForName(
                name = NSSystemTimeZoneDidChangeNotification,
                `object` = null,
                queue = null,
            ) { _ ->
                onChanged()
            }
    }
}

internal actual fun ensurePlatformSystemTimeZoneChangeObserver(onChanged: () -> Unit) {
    IosSystemTimeZoneChangeObserver.ensureInstalled(onChanged)
}
