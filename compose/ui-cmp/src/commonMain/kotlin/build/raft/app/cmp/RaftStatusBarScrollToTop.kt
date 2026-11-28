package build.raft.app.cmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Per-page LIFO registry of open conversation scroll-to-top handlers for the iOS status-bar tap
 * gesture (raft-design #1496 `conversation.md`).
 *
 * Only the iOS page root (`RaftCmpIos.makePage` -> `RaftCmpRoot`) provides an instance; Android
 * and desktop leave [LocalRaftStatusBarScrollToTopRegistry] null. When an open conversation
 * (channel, DM, reply thread, or task) is actively visible on the page, it registers a callback
 * that closes any open pull-down panel and scrolls the conversation to its top.
 *
 * Main thread only.
 */
class RaftStatusBarScrollToTopRegistry(
    private val onAvailabilityChanged: ((Boolean) -> Unit)? = null,
) {
    private val entries = mutableListOf<Entry>()

    private class Entry(val onScrollToTop: () -> Unit)

    /** True while at least one active conversation is registered on this page. */
    val isAvailable: Boolean
        get() = entries.isNotEmpty()

    /** Number of registered handlers (tests). */
    val handlerCount: Int
        get() = entries.size

    /**
     * Registers [onScrollToTop] on top of the LIFO stack until the returned registration is
     * unregistered. Notifies [onAvailabilityChanged] when availability transitions.
     */
    fun register(onScrollToTop: () -> Unit): RaftStatusBarScrollToTopRegistration {
        val wasAvailable = entries.isNotEmpty()
        val entry = Entry(onScrollToTop)
        entries.add(entry)
        if (!wasAvailable) {
            onAvailabilityChanged?.invoke(true)
        }
        return RaftStatusBarScrollToTopRegistration {
            if (entries.remove(entry) && entries.isEmpty()) {
                onAvailabilityChanged?.invoke(false)
            }
        }
    }

    /**
     * Invokes the topmost registered handler (LIFO), returning true if one ran.
     */
    fun invokeTop(): Boolean {
        val top = entries.lastOrNull() ?: return false
        top.onScrollToTop()
        return true
    }
}

/** Returned by [RaftStatusBarScrollToTopRegistry.register]. */
fun interface RaftStatusBarScrollToTopRegistration {
    fun unregister()
}

/**
 * The current page's [RaftStatusBarScrollToTopRegistry]; null on platforms without a status-bar
 * tap scroll-to-top gesture (Android, desktop) and outside a page root.
 */
val LocalRaftStatusBarScrollToTopRegistry = staticCompositionLocalOf<RaftStatusBarScrollToTopRegistry?> { null }

/**
 * Registers [onScrollToTop] with the enclosing [LocalRaftStatusBarScrollToTopRegistry] while
 * [enabled] is true. Safe no-op when no registry is provided.
 */
@Composable
fun RaftStatusBarScrollToTopHandler(
    enabled: Boolean,
    key: Any? = Unit,
    onScrollToTop: () -> Unit,
) {
    val registry = LocalRaftStatusBarScrollToTopRegistry.current ?: return
    val currentOnScrollToTop by rememberUpdatedState(onScrollToTop)
    DisposableEffect(registry, enabled, key) {
        if (!enabled) return@DisposableEffect onDispose {}
        val registration = registry.register { currentOnScrollToTop() }
        onDispose { registration.unregister() }
    }
}
