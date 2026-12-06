package build.raft.designsystem.motion

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One process-wide `Settings.Global.ANIMATOR_DURATION_SCALE` observer, registered only while the app
 * is in the foreground (an Activity is started): a cached process holds no settings observer and makes
 * no settings Binder IPC (mobile #6502). Background unregisters it; the return to the foreground
 * re-registers it and re-reads the setting once, so a change made meanwhile is still picked up.
 *
 * Foreground comes from [Application.ActivityLifecycleCallbacks] (no lifecycle-process dependency),
 * seeded with the Activity of the first caller, which is composing and so already started.
 * Without an Application or an Activity (a non-Activity host) the observer stays registered, as before.
 */
private object RaftAndroidReducedMotionObserver {
    private val lock = Any()
    private val _reduced = MutableStateFlow(false)

    @Volatile
    private var appContextRef: WeakReference<Context>? = null
    private var registeredObserver: ContentObserver? = null
    private var gate: RaftForegroundGate? = null
    private var lifecycleCallbacks: Application.ActivityLifecycleCallbacks? = null

    /** Stands in for a started screen when the caller has no Activity: keeps the observer registered. */
    private val alwaysStarted = Any()

    fun ensureObserved(context: Context): StateFlow<Boolean> {
        val appContext = runCatching { context.applicationContext }.getOrNull() ?: context
        if (appContextRef?.get() === appContext) {
            // Another screen of the same process; a no-op unless its Activity is not tracked yet.
            context.findActivity()?.let { activity -> synchronized(lock) { trackStarted(activity) } }
            return _reduced
        }
        synchronized(lock) {
            if (appContextRef?.get() === appContext) return _reduced
            tearDown()
            appContextRef = WeakReference(appContext)
            val activity = context.findActivity()
            val application = appContext as? Application
            val newGate =
                RaftForegroundGate(
                    onForeground = { register(appContext) },
                    onBackground = { unregister() },
                )
            gate = newGate
            if (application != null && activity != null) {
                val callbacks =
                    object : Application.ActivityLifecycleCallbacks {
                        override fun onActivityStarted(activity: Activity) {
                            synchronized(lock) { if (gate === newGate) newGate.onStarted(activity) }
                        }

                        override fun onActivityStopped(activity: Activity) {
                            synchronized(lock) {
                                if (gate === newGate) newGate.onStopped(activity, activity.isChangingConfigurations)
                            }
                        }

                        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                        override fun onActivityResumed(activity: Activity) = Unit

                        override fun onActivityPaused(activity: Activity) = Unit

                        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                        override fun onActivityDestroyed(activity: Activity) = Unit
                    }
                val installed = runCatching { application.registerActivityLifecycleCallbacks(callbacks) }.isSuccess
                if (installed) lifecycleCallbacks = callbacks
                newGate.onStarted(if (installed) activity else alwaysStarted)
            } else {
                newGate.onStarted(alwaysStarted)
            }
        }
        return _reduced
    }

    /** Adds a composing [activity] the callbacks have not seen start (it started before they were installed). */
    private fun trackStarted(activity: Activity) {
        if (lifecycleCallbacks == null) return
        val current = gate ?: return
        if (!activity.isFinishing) current.onStarted(activity)
    }

    private fun register(appContext: Context) {
        if (registeredObserver == null) {
            val appRef = WeakReference(appContext)
            registeredObserver =
                runCatching {
                    val resolver = appContext.contentResolver ?: return@runCatching null
                    val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE) ?: return@runCatching null
                    val looper = Looper.getMainLooper() ?: return@runCatching null
                    val observer =
                        object : ContentObserver(Handler(looper)) {
                            override fun onChange(selfChange: Boolean) {
                                val target = appRef.get() ?: return
                                _reduced.value = readReducedMotion(target)
                            }
                        }
                    resolver.registerContentObserver(uri, false, observer)
                    observer
                }.getOrNull()
        }
        // Read after registration (closes the subscribe race), or a direct read if registration failed;
        // on a return to the foreground this picks up a change made while in the background.
        _reduced.value = readReducedMotion(appContext)
    }

    private fun unregister() {
        val observer = registeredObserver ?: return
        registeredObserver = null
        val appContext = appContextRef?.get() ?: return
        runCatching { appContext.contentResolver?.unregisterContentObserver(observer) }
    }

    private fun tearDown() {
        unregister()
        val callbacks = lifecycleCallbacks
        val application = appContextRef?.get() as? Application
        if (callbacks != null && application != null) {
            runCatching { application.unregisterActivityLifecycleCallbacks(callbacks) }
        }
        lifecycleCallbacks = null
        gate = null
        appContextRef = null
    }

    private fun readReducedMotion(context: Context): Boolean =
        runCatching {
            val resolver = context.contentResolver ?: return false
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current != null) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

@Composable
actual fun rememberRaftReducedMotion(): Boolean {
    val context = LocalContext.current
    // Accessibility > Remove animations sets the animator duration scale to 0.
    // Backed by a single process-wide ContentObserver on applicationContext so per-row callers
    // (e.g. LazyColumn rows) incur no Binder IPC churn and never retain an Activity context;
    // it is registered only while the app is in the foreground (mobile #6502).
    val flow = remember(context) { RaftAndroidReducedMotionObserver.ensureObserved(context) }
    return flow.collectAsState().value
}
