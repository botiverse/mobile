package build.raft.webcontainer

import java.util.Collections
import java.util.IdentityHashMap

/** Reason reported when Chromium WebView fails to acquire its process-exclusive data directory lock. */
const val ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON: String = "webview_data_dir_lock"

/** Reason reported when the system WebView provider package is missing, disabled, or updating. */
const val ANDROID_WEBVIEW_PROVIDER_UNAVAILABLE_REASON: String = "webview_provider_unavailable"

/** Fallback reason reported when constructing an Android `WebView` throws an unexpected failure. */
const val ANDROID_WEBVIEW_INIT_FAILED_REASON: String = "webview_init_failed"

/**
 * Non-blocking retry delays (ms) after an initial `AwDataDirLock` failure on a user-facing
 * `WebView` construction.
 *
 * Chromium's `AwDataDirLock` already blocks ~1.6 s retrying internally before throwing. Spacing
 * two additional attempts by 800 ms and 1,200 ms spans ~6–7 s while keeping the main looper free
 * between attempts to draw frames and handle navigation/back presses.
 */
val ANDROID_WEBVIEW_DATA_DIR_LOCK_RETRY_DELAYS_MS: LongArray = longArrayOf(800L, 1_200L)

/**
 * Quiet window (ms) after a previous same-package process exit (`ApplicationExitInfo.timestamp`)
 * during which detached background WebView warm-up defers constructing `WebView(context)` so the
 * kernel can finish reaping a zombie process holding Chromium's `AwDataDirLock`.
 */
const val ANDROID_WEBVIEW_RECENT_EXIT_QUIET_WINDOW_MS: Long = 4_000L

private const val MAX_EXCEPTION_CHAIN_DEPTH: Int = 16

/**
 * Returns `true` when [error] (or any cause/suppressed throwable in its chain) represents
 * Chromium's `AwDataDirLock` failure (e.g., an immediately relaunched process colliding with a
 * previous same-package process that is still a kernel zombie holding the data directory lock).
 */
fun isAndroidWebViewDataDirLockException(error: Throwable): Boolean =
    anyThrowableInChain(error) { current ->
        val message = current.message?.lowercase().orEmpty()
        if (
            "using webview from more than one process" in message ||
            "crbug.com/558377" in message ||
            ("data directory" in message && ("lock owner" in message || "webview" in message))
        ) {
            return@anyThrowableInChain true
        }
        val nonLockStorageError =
            "enospc" in message ||
                "no space left" in message ||
                "cannot create lock file" in message ||
                "cannot create data directory" in message ||
                "permission denied" in message ||
                "read-only file system" in message
        if (nonLockStorageError) return@anyThrowableInChain false
        val frames = runCatching { current.stackTrace }.getOrNull()
        frames != null && frames.any { frame -> frame.className.contains("AwDataDirLock") }
    }

/** Classifies a caught Android `WebView(context)` construction failure into a stable reason token. */
fun classifyAndroidWebViewCreationFailure(error: Throwable): String {
    if (isAndroidWebViewDataDirLockException(error)) {
        return ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON
    }
    val providerUnavailable =
        anyThrowableInChain(error) { current ->
            val className = current::class.java.name
            val message = current.message?.lowercase().orEmpty()
            "MissingWebViewPackageException" in className ||
                "missingwebviewpackageexception" in message ||
                "no webview installed" in message ||
                "failed to load webview provider" in message ||
                "webviewfactory" in message ||
                ("NameNotFoundException" in className && "webview" in message) ||
                ("webview" in message && "package" in message && ("updating" in message || "missing" in message || "disabled" in message))
        }
    return if (providerUnavailable) {
        ANDROID_WEBVIEW_PROVIDER_UNAVAILABLE_REASON
    } else {
        ANDROID_WEBVIEW_INIT_FAILED_REASON
    }
}

/**
 * Computes the remaining warm-up delay (ms) needed to stay outside [quietWindowMillis] after
 * [lastExitTimestampMillis]. Returns `0L` if there was no recent exit, the window already elapsed,
 * or wall-clock time moved backwards.
 */
fun computeRecentProcessExitBackoffMillis(
    lastExitTimestampMillis: Long,
    nowMillis: Long,
    quietWindowMillis: Long = ANDROID_WEBVIEW_RECENT_EXIT_QUIET_WINDOW_MS,
): Long {
    if (lastExitTimestampMillis <= 0L || quietWindowMillis <= 0L) return 0L
    val elapsed = nowMillis - lastExitTimestampMillis
    if (elapsed < 0L || elapsed >= quietWindowMillis) return 0L
    return quietWindowMillis - elapsed
}

private inline fun anyThrowableInChain(
    root: Throwable,
    predicate: (Throwable) -> Boolean,
): Boolean {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val queue = ArrayDeque<Throwable>()
    queue.addLast(root)
    var inspected = 0
    while (queue.isNotEmpty() && inspected < MAX_EXCEPTION_CHAIN_DEPTH) {
        val current = queue.removeFirst()
        if (!visited.add(current)) continue
        inspected += 1
        if (predicate(current)) return true
        current.cause?.let(queue::addLast)
        runCatching { current.suppressed }.getOrNull()?.forEach(queue::addLast)
    }
    return false
}
