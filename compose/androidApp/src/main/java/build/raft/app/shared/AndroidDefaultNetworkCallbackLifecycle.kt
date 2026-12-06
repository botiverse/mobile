package build.raft.app.shared

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * When the process keeps its default-network callback registered (Hands a8cd6426, fe049641,
 * PJX110 13502002 cached Binder traffic kills).
 *
 * Every callback ConnectivityService sends is a binder transaction into this process. A cached
 * process is frozen, and on Android 14-17 a process whose freeze keeps failing because binder
 * transactions are pending is killed ("excessive binder traffic during cached"). Without an active
 * foreground service ([backgroundConnectionServiceActive]), the OS freezes the hidden process
 * regardless of [backgroundKeepAliveEnabled], so keeping a system network callback registered while
 * cached only delivers fatal binder traffic. Register the callback only while the app is in the
 * foreground or the background connection foreground service is actually active (running or starting).
 */
internal object AndroidDefaultNetworkCallbackPolicy {
    fun shouldBeRegistered(
        foreground: Boolean,
        @Suppress("UNUSED_PARAMETER") backgroundKeepAliveEnabled: Boolean,
        backgroundConnectionServiceActive: Boolean,
    ): Boolean = foreground || backgroundConnectionServiceActive
}

internal enum class AndroidNetworkCallbackTransition {
    Registered,
    Unregistered,
    Unchanged,
    RegisterFailed,
    UnregisterFailed,
}

/**
 * Registers and unregisters the default-network callback as [sync] is told. [register] creates and
 * registers a fresh callback (it throws on failure); [unregister] removes the one registered last.
 * Idempotent, and safe from any thread.
 */
internal class AndroidDefaultNetworkCallbackRegistration(
    private val register: () -> Unit,
    private val unregister: () -> Unit,
) {
    private val lock = Any()

    @Volatile
    var registered: Boolean = false
        private set

    fun sync(wanted: Boolean): AndroidNetworkCallbackTransition =
        synchronized(lock) {
            when {
                wanted == registered -> AndroidNetworkCallbackTransition.Unchanged
                wanted ->
                    runCatching(register).fold(
                        onSuccess = {
                            registered = true
                            AndroidNetworkCallbackTransition.Registered
                        },
                        onFailure = { AndroidNetworkCallbackTransition.RegisterFailed },
                    )
                else ->
                    // Counted as gone either way: a callback the system no longer knows is not
                    // registered, and a later register must not be skipped because of it.
                    runCatching(unregister).fold(
                        onSuccess = {
                            registered = false
                            AndroidNetworkCallbackTransition.Unregistered
                        },
                        onFailure = {
                            registered = false
                            AndroidNetworkCallbackTransition.UnregisterFailed
                        },
                    )
            }
        }
}

internal enum class AndroidNetworkCallbackKind(val token: String) {
    Available("available"),
    Capabilities("capabilities"),
    LinkProperties("link_properties"),
    Lost("lost"),
}

/**
 * Counts default-network callbacks that reach the process while it is hidden, one summary line per
 * minute at most: `app_scope_network_callback_hidden_summary windowMs= total= available=
 * capabilities= link_properties= lost=`. A window starts at its first hidden callback; it is
 * reported by the first callback a minute or more later, or by [flush] (back in front, unregister).
 * Foreground callbacks are not counted. Thread-safe.
 */
internal class AndroidHiddenNetworkCallbackCounter(
    private val windowMillis: Long = 60_000L,
) {
    private val lock = Any()
    private var windowStartMillis: Long? = null
    private val counts = IntArray(AndroidNetworkCallbackKind.entries.size)

    /** Records one callback; returns a summary line to log when it closed the previous window. */
    fun record(kind: AndroidNetworkCallbackKind, hidden: Boolean, nowMillis: Long): String? {
        if (!hidden) return null
        synchronized(lock) {
            val start = windowStartMillis
            val summary =
                if (start != null && nowMillis - start >= windowMillis) summaryLocked(nowMillis).also { resetLocked() } else null
            if (windowStartMillis == null) windowStartMillis = nowMillis
            counts[kind.ordinal] += 1
            return summary
        }
    }

    /** The open window's summary (null when nothing was counted); starts over. */
    fun flush(nowMillis: Long): String? =
        synchronized(lock) {
            if (windowStartMillis == null) return null
            summaryLocked(nowMillis).also { resetLocked() }
        }

    private fun summaryLocked(nowMillis: Long): String {
        val start = windowStartMillis ?: nowMillis
        return buildString {
            append("app_scope_network_callback_hidden_summary windowMs=")
            append((nowMillis - start).coerceAtLeast(0L))
            append(" total=")
            append(counts.sum())
            AndroidNetworkCallbackKind.entries.forEach { kind ->
                append(' ').append(kind.token).append('=').append(counts[kind.ordinal])
            }
        }
    }

    private fun resetLocked() {
        windowStartMillis = null
        counts.fill(0)
    }
}

/**
 * Serializes default-network callback registration/unregistration, active-network queries, and
 * background keep-alive transition checks off the main thread onto a single-lane IO dispatcher.
 *
 * Ordering and leak safety:
 * - Every operation runs sequentially on [ioScope] (backed by a single-lane dispatcher in
 *   production), so `register` and `unregister` never overlap concurrently.
 * - Each sync re-reads [isWanted] live on the IO lane, so rapid foreground <-> background
 *   transitions always converge to the latest visibility/keep-alive state and never leak a
 *   registered callback after backgrounding.
 * - [visibilityGeneration] fences foreground status queries and background transitions so a
 *   superseded edge skips stale IPC work.
 */
internal class AndroidAsyncNetworkCallbackCoordinator(
    private val ioScope: CoroutineScope,
    private val registration: AndroidDefaultNetworkCallbackRegistration,
    private val isWanted: () -> Boolean,
    private val queryOnline: () -> Boolean,
    private val onOnlineStatus: (online: Boolean, source: String) -> Unit,
    private val onAppBackgrounded: () -> Unit,
    private val onTransition: (transition: AndroidNetworkCallbackTransition, source: String) -> Unit,
) {
    private val visibilityGeneration = AtomicLong(0L)

    fun sync(source: String) {
        ioScope.launch {
            syncNow(source)
        }
    }

    fun queryStatus(source: String) {
        ioScope.launch {
            val online = queryOnline()
            onOnlineStatus(online, source)
        }
    }

    fun onForeground(source: String) {
        val generation = visibilityGeneration.incrementAndGet()
        ioScope.launch {
            syncNow(source)
            if (visibilityGeneration.get() != generation) return@launch
            val online = queryOnline()
            if (visibilityGeneration.get() != generation) return@launch
            onOnlineStatus(online, source)
        }
    }

    fun onBackground(source: String) {
        val generation = visibilityGeneration.incrementAndGet()
        ioScope.launch {
            try {
                if (visibilityGeneration.get() == generation) {
                    onAppBackgrounded()
                }
            } finally {
                syncNow(source)
            }
        }
    }

    private fun syncNow(source: String) {
        val transition = registration.sync(isWanted())
        onTransition(transition, source)
    }
}
