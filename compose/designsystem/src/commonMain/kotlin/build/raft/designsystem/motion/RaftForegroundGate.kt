package build.raft.designsystem.motion

/**
 * Whether the app has a started (visible) screen, from start / stop events of its screens.
 *
 * Pure bookkeeping for Android's reduced-motion observer (RaftMotion.android.kt): its system-setting
 * `ContentObserver` is registered only while the app is in the foreground ([onForeground]) and
 * unregistered once the last screen stops ([onBackground]), so a cached process holds no settings
 * observer and makes no settings Binder IPC (mobile #6502).
 *
 * Screens are compared by identity. A stop during a configuration change (rotation) keeps the app in
 * the foreground until the recreated screen starts, so a rotation does not unregister and re-read.
 */
internal class RaftForegroundGate(
    private val onForeground: () -> Unit,
    private val onBackground: () -> Unit,
) {
    private val started = ArrayList<Any>()
    private var changingConfigurations = false

    var isForeground: Boolean = false
        private set

    fun onStarted(screen: Any) {
        if (started.none { it === screen }) started += screen
        changingConfigurations = false
        update()
    }

    fun onStopped(screen: Any, isChangingConfigurations: Boolean) {
        started.removeAll { it === screen }
        if (isChangingConfigurations) changingConfigurations = true
        update()
    }

    private fun update() {
        val foreground = started.isNotEmpty() || changingConfigurations
        if (foreground == isForeground) return
        isForeground = foreground
        if (foreground) onForeground() else onBackground()
    }
}
