package build.raft.webcontainer

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.DownloadListener
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import build.raft.webcontainer.jsb.JsbBootstrapScripts
import build.raft.webcontainer.jsb.JsbDispatcher
import build.raft.webcontainer.jsb.JsbErrorCode
import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.jsb.JsbResult
import build.raft.webcontainer.jsb.JsbWireCodec
import build.raft.webcontainer.pool.WebContainerKeepAlivePool
import build.raft.webcontainer.pool.WebContainerKeptSnapshot
import build.raft.webcontainer.pool.WebContainerPoolKey
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.pool.WebContainerTelemetrySink
import build.raft.webcontainer.pool.WEB_CONTAINER_CONSOLE_ERROR_LOG_LIMIT
import build.raft.webcontainer.pool.WebContainerLoadHostTrail
import build.raft.webcontainer.pool.webContainerConsoleErrorMessage
import build.raft.webcontainer.pool.webContainerLogsConsoleErrors
import build.raft.webcontainer.pool.webContainerLogsMainFrameNavigations
import build.raft.webcontainer.pool.WebIsolationClearResult
import build.raft.webcontainer.pool.WebIsolationScopeManager
import build.raft.webcontainer.pool.WebMemoryTrimLevel
import build.raft.webcontainer.pool.WebPooledContainer
import build.raft.webcontainer.resilience.WebContainerPhase
import build.raft.webcontainer.resilience.WebContainerWatchdog
import build.raft.webcontainer.resilience.WebContainerWatchdogAction
import build.raft.webcontainer.resilience.WebContainerWatchdogEvent
import build.raft.webcontainer.resilience.WebContainerWatchdogPolicy
import build.raft.webcontainer.resilience.WebNavigationStateRelay
import build.raft.webcontainer.resource.WebResourceInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Host-supplied Android `<input type="file">` launcher for [WebContainerView].
 *
 * Follows Android's `WebChromeClient.onShowFileChooser` contract: returning `true` means the
 * implementation owns [callback] and will invoke it (including `callback.onReceiveValue(null)` to
 * cancel). Returning `false` without invoking [callback] lets [WebContainerAndroidView] cancel it
 * cleanly once and return `true` to Chromium.
 */
fun interface WebContainerAndroidFileChooser {
    fun launch(
        context: Context,
        params: WebChromeClient.FileChooserParams,
        callback: ValueCallback<Array<Uri>>,
    ): Boolean
}

/** Optional CompositionLocal supplying an Android file-chooser bridge to [WebContainerView]. */
val LocalAndroidWebFileChooser = staticCompositionLocalOf<WebContainerAndroidFileChooser?> { null }

internal const val ANDROID_WEBVIEW_ENGINE: String = "android_webview"

/**
 * Maps Android `ComponentCallbacks2.onTrimMemory` levels onto [WebMemoryTrimLevel].
 *
 * `TRIM_MEMORY_UI_HIDDEN` (20) intentionally returns `null` so switching away from the app briefly
 * preserves warm parked Artifact WebViews within their TTL, while active/background memory pressure
 * trims half ([WebMemoryTrimLevel.MODERATE]) or all ([WebMemoryTrimLevel.CRITICAL]) pooled entries.
 */
@Suppress("DEPRECATION")
internal fun mapAndroidTrimMemoryLevel(level: Int): WebMemoryTrimLevel? =
    when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        -> WebMemoryTrimLevel.CRITICAL
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
        ComponentCallbacks2.TRIM_MEMORY_MODERATE,
        -> WebMemoryTrimLevel.MODERATE
        else -> if (level > ComponentCallbacks2.TRIM_MEMORY_COMPLETE) WebMemoryTrimLevel.CRITICAL else null
    }

/** Process-wide Android keep-alive pool and isolation-scope lifecycle coordinator. */
object WebContainerAndroidKeepAlive {
    /** Safety ceiling for a parked background prewarm to finish loading before being aborted. */
    const val PREWARM_LOAD_TIMEOUT_MS = 12_000L

    @Volatile
    private var poolTelemetrySink: WebContainerTelemetrySink? = null

    private val pool =
        WebContainerKeepAlivePool<WebContainerAndroidView>(
            telemetrySink =
                WebContainerTelemetrySink { event ->
                    runCatching {
                        val attributed =
                            if (event is WebContainerTelemetryEvent.PoolEvent && event.engine == null) {
                                event.copy(engine = ANDROID_WEBVIEW_ENGINE)
                            } else {
                                event
                            }
                        poolTelemetrySink?.onEvent(attributed)
                    }
                },
        )
    internal val scopeManager = WebIsolationScopeManager()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val prewarmTimeouts = LinkedHashMap<WebContainerAndroidView, Runnable>()
    internal var prewarmLoadTimeoutMs: Long = PREWARM_LOAD_TIMEOUT_MS
    internal val poolSize: Int get() = pool.size

    internal fun take(
        key: WebContainerPoolKey,
        hostContext: Context,
        events: WebContainerEvents,
        jsbRegistry: JsbRegistry,
        resourceInterceptor: WebResourceInterceptor?,
        telemetrySink: WebContainerTelemetrySink?,
        fileChooser: WebContainerAndroidFileChooser?,
        shareConfig: WebContainerAndroidShareConfig = WebContainerAndroidShareConfig(),
        incomingConfig: WebContainerConfig? = null,
    ): WebContainerAndroidView? {
        if (telemetrySink != null) poolTelemetrySink = telemetrySink
        val view = pool.take(key, emitReusedEvent = false) ?: return null
        cancelPrewarmTimeout(view)
        val willReload = incomingConfig?.let(view::willReloadForConfig) ?: false
        runCatching {
            (telemetrySink ?: poolTelemetrySink)?.onEvent(
                WebContainerTelemetryEvent.PoolEvent(
                    action = "reused",
                    keepAliveKey = key.keepAliveKey,
                    poolSizeAfter = pool.size,
                    engine = ANDROID_WEBVIEW_ENGINE,
                    reloaded = willReload,
                    surfaceId = incomingConfig?.surfaceId,
                ),
            )
        }
        view.attachFromKeepAlive(
            hostContext = hostContext,
            nextEvents = events,
            nextRegistry = jsbRegistry,
            nextInterceptor = resourceInterceptor,
            nextTelemetry = telemetrySink,
            nextFileChooser = fileChooser,
            nextShareConfig = shareConfig,
            willReload = willReload,
        )
        return view
    }

    internal fun emitCreated(
        key: WebContainerPoolKey,
        surfaceId: String,
        telemetrySink: WebContainerTelemetrySink?,
    ) {
        if (telemetrySink != null) poolTelemetrySink = telemetrySink
        runCatching {
            (telemetrySink ?: poolTelemetrySink)?.onEvent(
                WebContainerTelemetryEvent.PoolEvent(
                    action = "created",
                    keepAliveKey = key.keepAliveKey,
                    poolSizeAfter = pool.size,
                    engine = ANDROID_WEBVIEW_ENGINE,
                    reloaded = true,
                    surfaceId = surfaceId,
                ),
            )
        }
    }

    internal fun park(
        view: WebContainerAndroidView,
        telemetrySink: WebContainerTelemetrySink? = null,
    ): Boolean {
        if (telemetrySink != null) {
            poolTelemetrySink = telemetrySink
            view.ensureTelemetrySink(telemetrySink)
        }
        val key = view.currentPoolKey() ?: return false
        if (!view.isHealthy()) {
            return false
        }
        if (scopeManager.hasPendingDeletion(view.isolationScope)) {
            return false
        }
        view.detachForKeepAlive()
        val parked = pool.park(key, view)
        if (parked && view.isLoadInFlight()) {
            armPrewarmTimeout(view, telemetrySink ?: poolTelemetrySink)
        } else {
            cancelPrewarmTimeout(view)
        }
        return parked
    }

    internal fun dropIfSame(view: WebContainerAndroidView): Boolean {
        cancelPrewarmTimeout(view)
        return pool.dropIfSame(view)
    }

    internal fun onParkedLoadFinished(view: WebContainerAndroidView) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { cancelPrewarmTimeout(view) }
            return
        }
        cancelPrewarmTimeout(view)
    }

    /**
     * Aborts and destroys any parked prewarm whose main-frame load is still in flight so a
     * slow/stuck background warm-up cannot starve a foreground WebView on Android's shared
     * Chromium renderer process. Already finished parked views are preserved for warm-hit reuse.
     */
    fun abortInFlightPrewarmForForeground(
        foregroundSurface: String,
        exceptKey: WebContainerPoolKey? = null,
        telemetrySink: WebContainerTelemetrySink? = null,
    ): Int {
        if (Looper.myLooper() != Looper.getMainLooper()) return 0
        if (telemetrySink != null) poolTelemetrySink = telemetrySink
        val aborted = pool.abortInFlightLoads(exceptKey = exceptKey)
        pruneInactivePrewarmTimeouts()
        if (aborted > 0) {
            val sanitizedSurface =
                foregroundSurface.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' }.ifEmpty { "unknown" }
            runCatching {
                (telemetrySink ?: poolTelemetrySink)?.onEvent(
                    WebContainerTelemetryEvent.PoolEvent(
                        action = "prewarm_aborted_for_foreground",
                        keepAliveKey = sanitizedSurface,
                        poolSizeAfter = pool.size,
                        engine = ANDROID_WEBVIEW_ENGINE,
                    ),
                )
            }
        }
        return aborted
    }

    /** Returns a read-only snapshot of the healthy parked document matching the given pool key. */
    fun keptDocument(
        keepAliveKey: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
        isDarkTheme: Boolean = false,
    ): WebContainerKeptSnapshot? {
        if (Looper.myLooper() != Looper.getMainLooper()) return null
        val trimmedKey = keepAliveKey.trim()
        if (trimmedKey.isEmpty() || isolationScope is WebIsolationScope.Ephemeral) return null
        val key = WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme)
        return pool.peek(key)?.keptSnapshot()
    }

    /**
     * Evaluates [script] in the top-level document of a healthy parked container when its active
     * origin strictly matches [expectedOrigin] and the page has finished loading.
     */
    fun evaluateInKept(
        keepAliveKey: String,
        expectedOrigin: WebContainerOrigin,
        script: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
        isDarkTheme: Boolean = false,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val trimmedKey = keepAliveKey.trim()
        if (trimmedKey.isEmpty() || isolationScope is WebIsolationScope.Ephemeral) return false
        val key = WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme)
        return pool.peek(key)?.evaluateInTopDocument(expectedOrigin, script) == true
    }

    /**
     * Prewarms and immediately parks a [WebContainerAndroidView] for [config] on the main thread,
     * swapping the Activity context to `applicationContext` upon parking so no Activity leaks.
     */
    fun prewarm(
        context: Context,
        config: WebContainerConfig,
        jsbRegistry: JsbRegistry = JsbRegistry.Empty,
        resourceInterceptor: WebResourceInterceptor? = null,
        telemetrySink: WebContainerTelemetrySink? = null,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val keyStr = config.keepAliveKey?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (config.isolationScope is WebIsolationScope.Ephemeral) return false
        if (scopeManager.hasPendingDeletion(config.isolationScope)) return false
        if (telemetrySink != null) poolTelemetrySink = telemetrySink
        val poolKey = WebContainerPoolKey(keyStr, config.isolationScope, config.isDarkTheme)
        if (pool.peek(poolKey) != null) return true
        val view =
            WebContainerAndroidView(
                context = MutableContextWrapper(context),
                initialConfig = config,
                events = WebContainerEvents(),
                jsbRegistry = jsbRegistry,
                resourceInterceptor = resourceInterceptor,
                telemetrySink = telemetrySink,
                fileChooser = null,
            )
        if (park(view, telemetrySink = telemetrySink)) {
            return true
        }
        view.destroy()
        return false
    }

    /** Removes and destroys the single parked container matching the given pool key, if present. */
    fun drop(
        keepAliveKey: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
        isDarkTheme: Boolean = false,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val trimmedKey = keepAliveKey.trim()
        if (trimmedKey.isEmpty() || isolationScope is WebIsolationScope.Ephemeral) return false
        val key = WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme)
        return pool.drop(key).also { pruneInactivePrewarmTimeouts() }
    }

    /** Removes and destroys any parked container matching [keepAliveKey] across light and dark modes. */
    fun dropAllThemes(
        keepAliveKey: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
    ): Int {
        if (Looper.myLooper() != Looper.getMainLooper()) return 0
        val trimmedKey = keepAliveKey.trim()
        if (trimmedKey.isEmpty() || isolationScope is WebIsolationScope.Ephemeral) return 0
        var dropped = 0
        if (pool.drop(WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme = false))) dropped += 1
        if (pool.drop(WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme = true))) dropped += 1
        if (dropped > 0) pruneInactivePrewarmTimeouts()
        return dropped
    }

    /** Evicts and destroys all pooled containers whose key equals [prefix] or starts with `"$prefix|"`. */
    fun evictByKeyPrefix(prefix: String): Int {
        if (Looper.myLooper() != Looper.getMainLooper()) return 0
        val trimmed = prefix.trim()
        if (trimmed.isEmpty()) return 0
        return pool.evictByKeyPrefix(trimmed).also { pruneInactivePrewarmTimeouts() }
    }

    /** Returns `true` when any healthy parked container matches [prefix], [isolationScope], and [isDarkTheme]. */
    fun hasAnyWithPrefix(
        prefix: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
        isDarkTheme: Boolean = false,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val trimmed = prefix.trim()
        if (trimmed.isEmpty() || isolationScope is WebIsolationScope.Ephemeral) return false
        return pool.hasAnyMatching { key ->
            key.isolationScope == isolationScope &&
                key.isDarkTheme == isDarkTheme &&
                key.keepAliveKey.startsWith(trimmed)
        }
    }

    /**
     * When the pool is full, evicts the least-recently parked container whose key starts with
     * [prefix] (same [isolationScope] and [isDarkTheme]) so a prewarm can be parked without pushing
     * out another surface's entry. Returns the evicted key, or `null`.
     */
    fun evictEldestWithPrefixIfFull(
        prefix: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
        isDarkTheme: Boolean = false,
    ): String? {
        if (Looper.myLooper() != Looper.getMainLooper()) return null
        val trimmed = prefix.trim()
        if (trimmed.isEmpty() || isolationScope is WebIsolationScope.Ephemeral) return null
        val evicted =
            pool.evictEldestMatchingIfFull { key ->
                key.isolationScope == isolationScope &&
                    key.isDarkTheme == isDarkTheme &&
                    key.keepAliveKey.startsWith(trimmed)
            } ?: return null
        pruneInactivePrewarmTimeouts()
        return evicted.keepAliveKey
    }

    /**
     * Atomically re-keys a healthy parked container from [fromKey] to [toKey] (for example promoting
     * a shared prewarm slot to a concrete per-artifact slot without destroying or reloading it).
     */
    fun promote(
        fromKey: String,
        toKey: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
        isDarkTheme: Boolean = false,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        val trimmedFrom = fromKey.trim()
        val trimmedTo = toKey.trim()
        if (trimmedFrom.isEmpty() || trimmedTo.isEmpty() || isolationScope is WebIsolationScope.Ephemeral) return false
        val src = WebContainerPoolKey(trimmedFrom, isolationScope, isDarkTheme)
        val dst = WebContainerPoolKey(trimmedTo, isolationScope, isDarkTheme)
        val promoted = pool.promote(src, dst) ?: return false
        promoted.updateKeepAliveKey(trimmedTo)
        pruneInactivePrewarmTimeouts()
        return true
    }

    /** Evicts and destroys any pooled views matching [keepAliveKey] across themes and scopes. */
    fun evictKey(keepAliveKey: String): Int {
        if (Looper.myLooper() != Looper.getMainLooper()) return 0
        return pool.evictKey(keepAliveKey).also { pruneInactivePrewarmTimeouts() }
    }

    /** Evicts pooled views under OS memory pressure (`onTrimMemory`). */
    fun onMemoryPressure(level: WebMemoryTrimLevel): Int {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onMemoryPressure(level) }
            return 0
        }
        return pool.onMemoryPressure(level).also { pruneInactivePrewarmTimeouts() }
    }

    /** Handles Android `Application.onTrimMemory` / `onLowMemory` signals cleanly on the main thread. */
    fun onTrimMemory(level: Int): Int {
        val mapped = mapAndroidTrimMemoryLevel(level) ?: return 0
        return onMemoryPressure(mapped)
    }

    /** Destroys all pooled views immediately. */
    fun clearAll(): Int {
        clearAllPrewarmTimeouts()
        val cleared = pool.clearAll()
        poolTelemetrySink = null
        return cleared
    }

    internal fun clearIsolationScope(
        scope: WebIsolationScope,
        deletePlatformStore: (WebIsolationScope) -> Boolean,
    ): WebIsolationClearResult =
        scopeManager.clearIsolationScope(
            scope = scope,
            evictPooled = { target ->
                pool.evictScope(target).also { pruneInactivePrewarmTimeouts() }
            },
            deletePlatformStore = deletePlatformStore,
        )

    private fun armPrewarmTimeout(
        view: WebContainerAndroidView,
        telemetrySink: WebContainerTelemetrySink?,
    ) {
        cancelPrewarmTimeout(view)
        val runnable =
            Runnable {
                prewarmTimeouts.remove(view)
                if (!view.isLoadInFlight()) return@Runnable
                if (pool.dropIfSame(view)) {
                    runCatching {
                        (telemetrySink ?: poolTelemetrySink)?.onEvent(
                            WebContainerTelemetryEvent.PoolEvent(
                                action = "prewarm_aborted_timeout",
                                keepAliveKey = view.currentPoolKey()?.keepAliveKey ?: "unknown",
                                poolSizeAfter = pool.size,
                                engine = ANDROID_WEBVIEW_ENGINE,
                            ),
                        )
                    }
                }
            }
        prewarmTimeouts[view] = runnable
        mainHandler.postDelayed(runnable, prewarmLoadTimeoutMs)
    }

    private fun cancelPrewarmTimeout(view: WebContainerAndroidView) {
        prewarmTimeouts.remove(view)?.let { mainHandler.removeCallbacks(it) }
    }

    private fun pruneInactivePrewarmTimeouts() {
        val stale = prewarmTimeouts.entries.filter { (view, _) -> !view.isHealthy() }.map { it.key }
        for (view in stale) {
            cancelPrewarmTimeout(view)
        }
    }

    private fun clearAllPrewarmTimeouts() {
        val runnables = prewarmTimeouts.values.toList()
        prewarmTimeouts.clear()
        for (runnable in runnables) {
            mainHandler.removeCallbacks(runnable)
        }
    }
}

@Composable
internal actual fun WebContainerPlatformHost(
    config: WebContainerConfig,
    events: WebContainerEvents,
    controller: WebContainerController,
    jsbRegistry: JsbRegistry,
    resourceInterceptor: WebResourceInterceptor?,
    telemetrySink: WebContainerTelemetrySink?,
    modifier: Modifier,
) {
    val fileChooser = LocalAndroidWebFileChooser.current
    val shareConfig = LocalAndroidWebShareConfig.current ?: WebContainerAndroidShareConfig()
    AndroidView(
        factory = { context ->
            val poolKey =
                config.keepAliveKey
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && config.isolationScope !is WebIsolationScope.Ephemeral }
                    ?.let { key ->
                        WebContainerPoolKey(
                            keepAliveKey = key,
                            isolationScope = config.isolationScope,
                            isDarkTheme = config.isDarkTheme,
                        )
                    }
            WebContainerAndroidKeepAlive.abortInFlightPrewarmForForeground(
                foregroundSurface = config.surfaceId,
                exceptKey = poolKey,
                telemetrySink = telemetrySink,
            )
            val reused =
                poolKey?.let { key ->
                    WebContainerAndroidKeepAlive.take(
                        key = key,
                        hostContext = context,
                        events = events,
                        jsbRegistry = jsbRegistry,
                        resourceInterceptor = resourceInterceptor,
                        telemetrySink = telemetrySink,
                        fileChooser = fileChooser,
                        shareConfig = shareConfig,
                        incomingConfig = config,
                    )
                }
            if (reused == null && poolKey != null) {
                WebContainerAndroidKeepAlive.emitCreated(
                    key = poolKey,
                    surfaceId = config.surfaceId,
                    telemetrySink = telemetrySink,
                )
            }
            reused ?: WebContainerAndroidView(
                context = MutableContextWrapper(context),
                initialConfig = config,
                events = events,
                jsbRegistry = jsbRegistry,
                resourceInterceptor = resourceInterceptor,
                telemetrySink = telemetrySink,
                fileChooser = fileChooser,
                shareConfig = shareConfig,
            )
        },
        modifier = modifier,
        update = { view ->
            view.events = events
            view.telemetrySink = telemetrySink
            view.fileChooser = fileChooser
            view.shareConfig = shareConfig
            view.updateRuntimeHooks(jsbRegistry, resourceInterceptor)
            view.applyConfig(config)
            view.bindController(controller)
        },
        onRelease = { view ->
            if (!WebContainerAndroidKeepAlive.park(view, telemetrySink = telemetrySink)) {
                view.destroy()
            }
        },
    )
}

private const val ABOUT_BLANK_URL = "about:blank"
private const val WATCHDOG_TICK_MS = 500L
private const val HOST_CANCELLED_WINDOW_MS = 1_500L
private const val SPECULATIVE_LOADING_TIMEOUT_MS = 15_000L
private val SubframeSecFetchDestinations = setOf("iframe", "frame", "fencedframe")
private val SubresourceSafeBuiltInSchemes = setOf("data", "blob", "about")

/**
 * Android WebView container host with:
 * - Zero `@JavascriptInterface` (JSB uses `WebViewCompat.addWebMessageListener` + `JavaScriptReplyProxy`,
 *   rejecting binary `ArrayBuffer` frames cleanly without throwing).
 * - Chromium `ProfileStore` isolation (unique per-instance scrubbable profiles for `Ephemeral`,
 *   fail-closed for `Named` without `MULTI_PROFILE`, strict destroy-before-unregister ordering).
 * - Full navigation fence across `shouldOverrideUrlLoading` (API 21+ & 24+), `onPageStarted`, and
 *   `shouldInterceptRequest` (main frame + subframe documents).
 * - `WebContainerWatchdog` stall/blank detection and rolling-window renderer-gone circuit breaker.
 */
@SuppressLint("ViewConstructor")
internal class WebContainerAndroidView(
    context: Context,
    initialConfig: WebContainerConfig,
    var events: WebContainerEvents,
    private var jsbRegistry: JsbRegistry,
    @Volatile private var resourceInterceptor: WebResourceInterceptor?,
    @Volatile var telemetrySink: WebContainerTelemetrySink?,
    var fileChooser: WebContainerAndroidFileChooser? = null,
    @Volatile var shareConfig: WebContainerAndroidShareConfig = WebContainerAndroidShareConfig(),
    watchdogPolicy: WebContainerWatchdogPolicy = WebContainerWatchdogPolicy(),
    private val nowMs: () -> Long = ::webContainerMonotonicMillis,
    private val shareExecutor: Executor = WebContainerAndroidShareIo,
    private val webViewFactory: (Context) -> WebView = { ctx -> WebView(ctx) },
    private val dataDirLockRetryDelaysMs: LongArray = ANDROID_WEBVIEW_DATA_DIR_LOCK_RETRY_DELAYS_MS,
) : FrameLayout(context), WebPooledContainer {
    private var webView: WebView? = null
    @Volatile private var destroyed: Boolean = false
    private var parkedForKeepAlive: Boolean = false
    private var lastWindowVisibility: Int = View.GONE
    private var watchdogTickScheduled: Boolean = false
    private var registeredActiveScope: WebIsolationScope? = null
    private var activeEphemeralProfileName: String? = null
    private var webViewInitRetryAttempt: Int = 0
    private var webViewInitRetryRunnable: Runnable? = null
    private var webViewInitPendingOnForeground: Boolean = false
    private var pendingWebViewInitRestoreUrl: String? = null
    private var pendingWebViewInitControllerUrl: String? = null
    private var pendingWebViewInitLoadAfterInit: Boolean = true
    private var webViewInitFailureReason: String? = null
    internal val hasLiveWebView: Boolean get() = webView != null
    internal val isWebViewInitRetryScheduled: Boolean
        get() = webViewInitRetryRunnable != null || webViewInitPendingOnForeground

    @Volatile private var config: WebContainerConfig = initialConfig
    override var isolationScope: WebIsolationScope = initialConfig.isolationScope
        private set
    override var isDarkTheme: Boolean = initialConfig.isDarkTheme
        private set

    private var isolatedProfileUnavailable: Boolean = false
    private var configured: Boolean = false
    private var loadedSrc: String = ""
    private var currentUrl: String = ""
    private var currentTitle: String = ""
    private var currentProgress: Int = 0
    private var currentLoading: Boolean = false
    private var speculativeLinkLoading: Boolean = false
    @Volatile private var mainFrameNavigationEpoch: Int = 0
    private var loadGeneration: Int = 0
    private data class HostCancellation(val url: String, val atMs: Long)

    private var mainFrameLoadFailed: Boolean = false
    private var lastSuccessfulUrl: String = ""
    private var committedDocumentUrl: String = ""
    @Volatile private var lastHostCancellation: HostCancellation? = null
    private var hostCancelledLoadGeneration: Int = -1
    private var hostCancelledIntermediateUrl: String = ""
    private var pagePainted: Boolean = false

    /** [WebContainerTelemetryEvent.ConsoleError]s reported for the current main-frame load. */
    private var consoleErrorsLogged: Int = 0

    /** Resource hosts of the current main-frame load (main thread only), for the watchdog's terminal line. */
    private val loadHostTrail = WebContainerLoadHostTrail()
    private var desktopModeScaleApplied: Boolean = false
    private var desktopModeScaleRetryScheduled: Boolean = false

    private val chainState = WebNavigationChainState()
    private val navigationStateRelay = WebNavigationStateRelay()
    private val watchdog = WebContainerWatchdog(watchdogPolicy)
    internal val watchdogPhase: WebContainerPhase get() = watchdog.phase
    internal val isWatchdogBackgrounded: Boolean get() = watchdog.isBackgrounded
    internal val isWatchdogTickScheduled: Boolean get() = watchdogTickScheduled
    private var webViewPaused: Boolean = false
    internal val isWebViewPaused: Boolean get() = webViewPaused
    /** #222: parked or off screen, the page is paused and muted ([WebMediaSilenceGate]). */
    private val mediaSilence = WebMediaSilencerAndroid()
    internal val isMediaSilenced: Boolean get() = mediaSilence.silenced
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var jsbDispatcher: JsbDispatcher? = null
    private var activeJsbPortName: String? = null
    private var activeJsbOriginRules: Set<String> = emptySet()
    private val documentStartHandlers = mutableListOf<ScriptHandler>()
    private val pendingBlobDownloads = LinkedHashMap<String, WebContainerBlobDownloadAssembler>()
    private var downloadBridgeOrigin: String? = null
    private var downloadNameScriptHandler: ScriptHandler? = null
    private var shareSession: WebContainerAndroidShareSession? = null
    private var shareSessionWebView: WebView? = null
    private var shareExpiryCheck: Runnable? = null
    private var shareWorkSubmitted: Boolean = false
    private val appCacheDir: File = (context.applicationContext ?: context).cacheDir
    private val downloadJson = Json { ignoreUnknownKeys = true }
    private var boundController: WebContainerController? = null
    private val jsDialogTracker = WebJsDialogTracker()
    internal val fullscreenController = WebContainerAndroidFullscreenController()
    internal val newWindowTransport = WebContainerAndroidNewWindowTransport()
    internal val audioPermissionController =
        WebContainerAndroidAudioPermissionController(
            scope = hostScope,
            contextProvider = { context.applicationContext ?: context },
            allowedOriginProvider = { config.navigationPolicy.audioCaptureAllowedOrigin },
            isHostForegroundActive = { isForegroundVisibleAndActive(webView) },
            mainHandler = mainHandler,
            onDecision = { granted, kind, reason, origin ->
                runCatching {
                    val activeUrl = if (destroyed) currentUrl else webView?.url.orEmpty().ifBlank { currentUrl }
                    val activeOrigin = parseWebContainerOrigin(activeUrl.ifBlank { config.url })?.asOriginString()
                    telemetrySink?.onEvent(
                        WebContainerTelemetryEvent.MediaCapturePermission(
                            surfaceId = config.surfaceId,
                            kind = kind.name,
                            grantedPrompt = granted,
                            reason = if (granted) null else reason,
                            missingKeys = emptyList(),
                            origin = origin,
                            isMainFrame = activeOrigin != null && activeOrigin == origin,
                        ),
                    )
                }
            },
        )

    private val watchdogTickRunnable =
        object : Runnable {
            override fun run() {
                watchdogTickScheduled = false
                if (!isWatchdogActive()) return
                val action = watchdog.onEvent(WebContainerWatchdogEvent.Tick, nowMs())
                handleWatchdogAction(action)
                scheduleWatchdogTickIfNeeded()
            }
        }

    private val speculativeLoadingTimeoutRunnable =
        Runnable {
            if (!destroyed && speculativeLinkLoading) {
                speculativeLinkLoading = false
                currentLoading = false
                notifyNavigationState()
            }
        }
    private var sampledSafeAreaColors: WebPageSafeAreaColors = WebPageSafeAreaColors.Unspecified
    private val pendingSafeAreaColorProbes = mutableListOf<Runnable>()

    init {
        registerActiveScope(isolationScope)
        config = initialConfig
        configured = true
        chainState.configureBudget(initialConfig.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0)
        if (tryCreateAndAttachWebView(restoreUrl = null, loadAfterInit = true, configureFull = false)) {
            configured = false
            applyConfig(initialConfig)
        }
        syncWatchdogLifecycle()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastWindowVisibility = windowVisibility
        flushPendingWebViewInitRetryIfForeground()
        syncWatchdogLifecycle()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        lastWindowVisibility = visibility
        if (visibility != View.VISIBLE) {
            jsDialogTracker.cancelActive()
            fullscreenController.hide()
            newWindowTransport.cancelAll()
        } else {
            flushPendingWebViewInitRetryIfForeground()
        }
        syncWatchdogLifecycle()
    }

    override fun onDetachedFromWindow() {
        lastWindowVisibility = View.GONE
        jsDialogTracker.cancelActive()
        fullscreenController.hide()
        newWindowTransport.cancelAll()
        audioPermissionController.cancelAll()
        if (!destroyed && !(parkedForKeepAlive && isLoadInFlight())) {
            pauseWebViewIfActive()
        }
        syncWatchdogLifecycle()
        super.onDetachedFromWindow()
    }

    private fun isWatchdogActive(): Boolean =
        !destroyed && !parkedForKeepAlive && webView != null && isAttachedToWindow && lastWindowVisibility == View.VISIBLE

    private fun shouldPauseWebView(): Boolean {
        if (destroyed || webView == null) return false
        if (isWatchdogActive()) return false
        if (parkedForKeepAlive) return !isLoadInFlight()
        if (isAttachedToWindow) return lastWindowVisibility != View.VISIBLE
        return webViewPaused
    }

    private fun pauseWebViewIfActive() {
        val activeWebView = webView ?: return
        if (destroyed || webViewPaused) return
        webViewPaused = true
        runCatching { activeWebView.onPause() }
    }

    private fun resumeWebViewIfPaused() {
        val activeWebView = webView ?: return
        if (destroyed || !webViewPaused) return
        webViewPaused = false
        runCatching { activeWebView.onResume() }
    }

    private fun resumeWebViewIfEligibleForLoad() {
        if (!isAttachedToWindow || lastWindowVisibility == View.VISIBLE) {
            resumeWebViewIfPaused()
        }
    }

    private fun syncWebViewPauseState() {
        syncMediaSilence()
        if (destroyed || webView == null) return
        if (shouldPauseWebView()) {
            pauseWebViewIfActive()
        } else {
            resumeWebViewIfPaused()
        }
    }

    /**
     * #222: a parked (closed viewer) or off-screen (app in the background) page is not heard: its
     * media is paused and the WebView muted ([WebMediaSilencerAndroid]); `onPause()` alone leaves
     * audio playing. Shown again, the mute is lifted and nothing is played for the page.
     */
    private fun syncMediaSilence() {
        val activeWebView = webView
        if (destroyed || activeWebView == null) {
            mediaSilence.reset()
            return
        }
        val shouldSilence =
            webMediaShouldSilence(
                destroyed = destroyed,
                parkedForKeepAlive = parkedForKeepAlive,
                onVisibleWindow = isAttachedToWindow && lastWindowVisibility == View.VISIBLE,
            )
        mediaSilence.sync(activeWebView, shouldSilence) { config.allowScripts && lastSuccessfulUrl.isNotBlank() }
    }

    private fun syncWatchdogLifecycle() {
        if (destroyed) {
            cancelWatchdogTick()
            return
        }
        if (isWatchdogActive()) {
            watchdog.onEvent(WebContainerWatchdogEvent.Foregrounded, nowMs())
            scheduleWatchdogTickIfNeeded()
        } else {
            watchdog.onEvent(WebContainerWatchdogEvent.Backgrounded, nowMs())
            cancelWatchdogTick()
        }
        syncWebViewPauseState()
    }

    private fun scheduleWatchdogTickIfNeeded() {
        if (watchdogTickScheduled || !isWatchdogActive()) return
        watchdogTickScheduled = true
        mainHandler.postDelayed(watchdogTickRunnable, WATCHDOG_TICK_MS)
    }

    private fun cancelWatchdogTick() {
        watchdogTickScheduled = false
        mainHandler.removeCallbacks(watchdogTickRunnable)
    }

    override fun isHealthy(): Boolean =
        !destroyed && webView != null && !mainFrameLoadFailed && !isolatedProfileUnavailable

    override fun isLoadInFlight(): Boolean =
        !destroyed && webView != null && !mainFrameLoadFailed && loadedSrc.isNotBlank() && (currentLoading || lastSuccessfulUrl.isBlank())

    internal fun keptSnapshot(): WebContainerKeptSnapshot? {
        val activeWebView = webView ?: return null
        if (!isHealthy()) return null
        return WebContainerKeptSnapshot(
            configuredUrl = config.url,
            currentUrl = activeWebView.url.orEmpty().ifBlank { currentUrl },
            loaded = !currentLoading && lastSuccessfulUrl.isNotBlank(),
        )
    }

    internal fun evaluateInTopDocument(
        expectedOrigin: WebContainerOrigin,
        script: String,
    ): Boolean {
        val activeWebView = webView ?: return false
        if (!isHealthy() || !config.allowScripts || script.isBlank()) return false
        if (script.length > config.maxRuntimeJavaScriptLength) return false
        if (currentLoading || lastSuccessfulUrl.isBlank()) return false
        val activeUrl = activeWebView.url.orEmpty()
        if (activeUrl.isBlank()) return false
        val activeOrigin = parseWebContainerOrigin(activeUrl) ?: return false
        val lockedOrigin = config.navigationPolicy.lockedMainFrameOrigin
        if (activeOrigin != expectedOrigin) return false
        if (lockedOrigin != null && activeOrigin != lockedOrigin) return false
        if (!config.navigationPolicy.allowNavigation && !isSameDocumentIgnoringFragment(config.url.trim(), activeUrl)) {
            return false
        }
        resumeWebViewIfPaused()
        activeWebView.evaluateJavascript(script, null)
        return true
    }

    internal fun updateKeepAliveKey(nextKey: String) {
        config = config.copy(keepAliveKey = nextKey)
    }

    internal fun willReloadForConfig(next: WebContainerConfig): Boolean {
        if (!configured) return true
        if (config.isolationScope != next.isolationScope) return true
        if (config.url.trim() != next.url.trim()) return true
        return config.desktopViewportMode != next.desktopViewportMode
    }

    internal fun currentPoolKey(): WebContainerPoolKey? {
        val key = config.keepAliveKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (isolationScope is WebIsolationScope.Ephemeral) return null
        // Never park a WebView whose live theme diverged from its Chromium construction theme.
        if (config.isDarkTheme != isDarkTheme) return null
        return WebContainerPoolKey(
            keepAliveKey = key,
            isolationScope = isolationScope,
            isDarkTheme = isDarkTheme,
        )
    }

    fun updateRuntimeHooks(
        nextRegistry: JsbRegistry,
        nextInterceptor: WebResourceInterceptor?,
    ) {
        resourceInterceptor = nextInterceptor
        if (jsbRegistry !== nextRegistry) {
            jsbRegistry = nextRegistry
            rebuildJsbDispatcher()
        }
    }

    fun bindController(controller: WebContainerController) {
        if (boundController === controller) return
        boundController?.unbindDispatcher(this)
        boundController = controller
        controller.bindDispatcher(this) { command -> executeCommand(command) }
    }

    fun applyConfig(next: WebContainerConfig) {
        if (destroyed) return
        val previous = config
        val wasConfigured = configured
        val scopeChanged = wasConfigured && previous.isolationScope != next.isolationScope
        val scriptsChanged =
            !wasConfigured ||
                previous.allowScripts != next.allowScripts ||
                previous.jsbPolicy != next.jsbPolicy ||
                previous.documentStartScripts != next.documentStartScripts ||
                previous.offlineBundle != next.offlineBundle ||
                previous.backgroundArgb != next.backgroundArgb ||
                previous.isDarkTheme != next.isDarkTheme ||
                previous.desktopViewportMode != next.desktopViewportMode
        val jsbTransportChanged =
            !wasConfigured ||
                previous.allowScripts != next.allowScripts ||
                previous.jsbPolicy.isEffectivelyEnabled != next.jsbPolicy.isEffectivelyEnabled ||
                previous.jsbPolicy.portName != next.jsbPolicy.portName ||
                previous.jsbPolicy.allowedOrigins != next.jsbPolicy.allowedOrigins
        val jsbPolicyChanged =
            !wasConfigured ||
                previous.allowScripts != next.allowScripts ||
                previous.jsbPolicy != next.jsbPolicy
        val settingsChanged =
            !wasConfigured ||
                previous.allowScripts != next.allowScripts ||
                previous.domStorageEnabled != next.domStorageEnabled ||
                previous.cacheEnabled != next.cacheEnabled ||
                previous.allowPinchZoom != next.allowPinchZoom ||
                previous.desktopViewportMode != next.desktopViewportMode ||
                previous.navigationPolicy.allowNewWindows != next.navigationPolicy.allowNewWindows
        val desktopModeChanged = wasConfigured && previous.desktopViewportMode != next.desktopViewportMode
        val backgroundChanged =
            !wasConfigured ||
                previous.backgroundArgb != next.backgroundArgb ||
                previous.persistBackgroundAfterPaint != next.persistBackgroundAfterPaint
        val insetModeChanged = wasConfigured && previous.androidInsetMode != next.androidInsetMode
        val urlChanged = !wasConfigured || previous.url.trim() != next.url.trim()
        val desiredDownloadOrigin = resolveDesiredDownloadOrigin(next)
        val downloadBridgeChanged = !wasConfigured || desiredDownloadOrigin != downloadBridgeOrigin

        config = next
        configured = true
        if (!next.allowJsDialogs) {
            jsDialogTracker.cancelActive()
        }
        if (!next.navigationPolicy.allowNewWindows) {
            newWindowTransport.cancelAll()
        }
        if (wasConfigured && previous.navigationPolicy.audioCaptureAllowedOrigin != next.navigationPolicy.audioCaptureAllowedOrigin) {
            audioPermissionController.cancelAll()
        }
        chainState.configureBudget(next.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0)

        val activeWebView = webView
        if (activeWebView == null) {
            if (scopeChanged) {
                unregisterActiveScope()
                isolationScope = next.isolationScope
                registerActiveScope(isolationScope)
            }
            isDarkTheme = next.isDarkTheme
            val nextUrl = next.url.trim()
            if (urlChanged || scopeChanged) {
                pendingWebViewInitRestoreUrl = null
                pendingWebViewInitControllerUrl = null
            }
            if (nextUrl.isEmpty() && (urlChanged || scopeChanged)) {
                pendingWebViewInitLoadAfterInit = false
                currentUrl = ""
                currentLoading = false
                if (!isWebViewInitRetryScheduled) {
                    mainFrameLoadFailed = false
                    webViewInitFailureReason = null
                }
                notifyNavigationState(force = true)
                return
            }
            if (isWebViewInitRetryScheduled) {
                if (urlChanged || scopeChanged) {
                    pendingWebViewInitLoadAfterInit = true
                    currentUrl = nextUrl
                    currentLoading = true
                    notifyNavigationState(force = true)
                }
                return
            }
            if (urlChanged || scopeChanged) {
                webViewInitRetryAttempt = 0
                webViewInitFailureReason = null
                mainFrameLoadFailed = false
                tryCreateAndAttachWebView(
                    restoreUrl = null,
                    controllerLoadUrl = null,
                    loadAfterInit = true,
                    configureFull = true,
                )
                syncWatchdogLifecycle()
            }
            return
        }

        if (scopeChanged) {
            // Destroy the old WebView FIRST before unregistering the previous isolation scope so
            // any deferred ProfileStore.deleteProfile(oldScope) sees zero live bound WebViews.
            recreateWebView(
                restoreUrl = null,
                loadAfterRecreate = true,
                nextIsolationScope = next.isolationScope,
            )
            return
        }

        if (settingsChanged) {
            applyWebSettings()
        }
        if (scriptsChanged) {
            rebindDocumentStartScripts()
        }
        if (jsbTransportChanged) {
            rebindJsbBridge()
        } else if (jsbPolicyChanged) {
            rebuildJsbDispatcher()
        }
        if (downloadBridgeChanged) {
            rebindDownloadBridge()
        }
        if (desktopModeChanged || (!wasConfigured && next.desktopViewportMode)) {
            applyDesktopModeScale()
        }
        if (!pagePainted || backgroundChanged) {
            activeWebView.setBackgroundColor(
                resolveWebContainerBackgroundArgb(
                    backgroundArgb = next.backgroundArgb,
                    painted = pagePainted,
                    persistAfterPaint = next.persistBackgroundAfterPaint,
                ),
            )
        }
        if (insetModeChanged) {
            ViewCompat.requestApplyInsets(activeWebView)
        }
        val colorSampleTriggerChanged =
            wasConfigured &&
                (previous.isDarkTheme != next.isDarkTheme ||
                    previous.backgroundArgb != next.backgroundArgb ||
                    previous.safeAreaPolicy.wantsAutoPageColors != next.safeAreaPolicy.wantsAutoPageColors)
        if (urlChanged) {
            loadConfiguredUrl(overrideUrl = null)
        } else if (desktopModeChanged && !isolatedProfileUnavailable && activeWebView.url != null) {
            mainFrameLoadFailed = false
            resumeWebViewIfEligibleForLoad()
            activeWebView.reload()
        } else if (colorSampleTriggerChanged && pagePainted) {
            if (next.safeAreaPolicy.wantsAutoPageColors) {
                scheduleSafeAreaColorProbes(ANDROID_SAFE_AREA_COLOR_SPA_DELAYS_MS)
            } else {
                resetSampledSafeAreaColors()
            }
        }
    }

    internal fun ensureTelemetrySink(sink: WebContainerTelemetrySink) {
        if (telemetrySink == null) {
            telemetrySink = sink
        }
    }

    internal fun detachForKeepAlive() {
        cancelPendingWebViewInitRetry()
        jsDialogTracker.cancelActive()
        fullscreenController.hide()
        newWindowTransport.cancelAll()
        advanceMainFrameNavigationEpoch()
        clearSpeculativeMainFrameLoading(stopLoadingState = false)
        cancelPendingSafeAreaColorProbes()
        audioPermissionController.cancelAll()
        clearHostCancellationState()
        boundController?.unbindDispatcher(this)
        boundController = null
        events = WebContainerEvents()
        fileChooser = null
        abortPendingShares("parked")
        shareConfig = WebContainerAndroidShareConfig()
        parkedForKeepAlive = true
        syncWatchdogLifecycle()
        jsbRegistry = JsbRegistry.Empty
        jsbDispatcher?.cancelInFlight("parked_for_keep_alive")
        jsbDispatcher = null
        pendingBlobDownloads.clear()
        (parent as? ViewGroup)?.removeView(this)
        (context as? MutableContextWrapper)?.baseContext = context.applicationContext
        unregisterActiveScope()
    }

    internal fun attachFromKeepAlive(
        hostContext: Context,
        nextEvents: WebContainerEvents,
        nextRegistry: JsbRegistry,
        nextInterceptor: WebResourceInterceptor?,
        nextTelemetry: WebContainerTelemetrySink?,
        nextFileChooser: WebContainerAndroidFileChooser?,
        nextShareConfig: WebContainerAndroidShareConfig = WebContainerAndroidShareConfig(),
        willReload: Boolean = false,
    ) {
        (context as? MutableContextWrapper)?.baseContext = hostContext
        parkedForKeepAlive = false
        events = nextEvents
        telemetrySink = nextTelemetry
        fileChooser = nextFileChooser
        shareConfig = nextShareConfig
        resourceInterceptor = nextInterceptor
        jsbRegistry = nextRegistry
        rebuildJsbDispatcher()
        if (resolveDesiredDownloadOrigin(config) != downloadBridgeOrigin) {
            rebindDownloadBridge()
        }
        registerActiveScope(isolationScope)
        navigationStateRelay.reset()
        if (isAttachedToWindow) {
            lastWindowVisibility = windowVisibility
        }
        syncWatchdogLifecycle()
        if (!willReload) {
            notifyNavigationState(force = true)
            if (sampledSafeAreaColors.isSpecified) {
                events.onPageSafeAreaColorsChanged(sampledSafeAreaColors)
            }
            if (!mainFrameLoadFailed && lastSuccessfulUrl.isNotBlank()) {
                events.onLoadSuccess()
                scheduleSafeAreaColorProbes(ANDROID_SAFE_AREA_COLOR_SPA_DELAYS_MS)
            }
        }
    }

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        parkedForKeepAlive = false
        webViewPaused = false
        cancelPendingWebViewInitRetry()
        mediaSilence.reset()
        advanceMainFrameNavigationEpoch()
        clearSpeculativeMainFrameLoading(stopLoadingState = false)
        jsDialogTracker.cancelActive()
        fullscreenController.hide()
        newWindowTransport.cancelAll()
        audioPermissionController.cancelAll()
        WebContainerAndroidKeepAlive.onParkedLoadFinished(this)
        fileChooser = null
        shareConfig = WebContainerAndroidShareConfig()
        cancelPendingSafeAreaColorProbes()
        cancelWatchdogTick()
        boundController?.unbindDispatcher(this)
        boundController = null
        jsbDispatcher?.cancelInFlight("container_destroyed")
        removeJsbBridge()
        removeDownloadBridge()
        clearDocumentStartScripts()
        hostScope.cancel()
        val activeWebView = webView
        webView = null
        if (activeWebView != null) {
            runCatching {
                ViewCompat.setOnApplyWindowInsetsListener(activeWebView, null)
                activeWebView.stopLoading()
                activeWebView.loadUrl(ABOUT_BLANK_URL)
                activeWebView.webChromeClient = null
                activeWebView.webViewClient = WebViewClient()
                activeWebView.setDownloadListener(null)
                removeView(activeWebView)
                activeWebView.destroy()
            }
        }
        scrubActiveEphemeralProfile()
        unregisterActiveScope()
    }

    private fun bindInitialProfileToWebView(
        target: WebView,
        scope: WebIsolationScope,
    ) {
        val ephName =
            if (scope is WebIsolationScope.Ephemeral && AndroidWebContainerProfileStore.supportsMultiProfile()) {
                AndroidWebContainerProfileStore.allocateEphemeralProfileName()
            } else {
                null
            }
        val ok = AndroidWebContainerProfileStore.applyProfile(target, scope, ephemeralProfileName = ephName)
        activeEphemeralProfileName = if (ok) ephName else null
        isolatedProfileUnavailable = !ok
    }

    private fun scrubActiveEphemeralProfile() {
        val eph = activeEphemeralProfileName ?: return
        activeEphemeralProfileName = null
        AndroidWebContainerProfileStore.deleteEphemeralProfile(eph)
    }

    private fun registerActiveScope(scope: WebIsolationScope) {
        if (registeredActiveScope == scope) return
        unregisterActiveScope()
        registeredActiveScope = scope
        WebContainerAndroidKeepAlive.scopeManager.registerActive(scope)
    }

    private fun unregisterActiveScope() {
        val current = registeredActiveScope ?: return
        registeredActiveScope = null
        WebContainerAndroidKeepAlive.scopeManager.unregisterActive(current)
    }

    private fun cancelPendingWebViewInitRetry() {
        webViewInitRetryRunnable?.let(mainHandler::removeCallbacks)
        webViewInitRetryRunnable = null
        webViewInitPendingOnForeground = false
    }

    private fun scheduleWebViewInitRetry(delayMs: Long) {
        cancelPendingWebViewInitRetry()
        val runnable =
            Runnable {
                webViewInitRetryRunnable = null
                if (destroyed || parkedForKeepAlive || webView != null) return@Runnable
                if (!isAttachedToWindow || lastWindowVisibility != View.VISIBLE) {
                    webViewInitPendingOnForeground = true
                    return@Runnable
                }
                runPendingWebViewInitRetry()
            }
        webViewInitRetryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    private fun flushPendingWebViewInitRetryIfForeground() {
        if (!webViewInitPendingOnForeground || destroyed || parkedForKeepAlive || webView != null) return
        if (!isAttachedToWindow || lastWindowVisibility != View.VISIBLE) return
        webViewInitPendingOnForeground = false
        runPendingWebViewInitRetry()
    }

    private fun runPendingWebViewInitRetry() {
        if (destroyed || parkedForKeepAlive || webView != null) return
        val restoreUrl = pendingWebViewInitRestoreUrl
        val controllerUrl = pendingWebViewInitControllerUrl
        val loadAfterInit = pendingWebViewInitLoadAfterInit
        tryCreateAndAttachWebView(
            restoreUrl = restoreUrl,
            controllerLoadUrl = controllerUrl,
            loadAfterInit = loadAfterInit,
            configureFull = true,
        )
        syncWatchdogLifecycle()
    }

    private fun tryCreateAndAttachWebView(
        restoreUrl: String?,
        controllerLoadUrl: String? = null,
        loadAfterInit: Boolean,
        configureFull: Boolean,
        allowLockRetry: Boolean = true,
        reportFailureEvents: Boolean = true,
    ): Boolean {
        cancelPendingWebViewInitRetry()
        val created =
            try {
                webViewFactory(context)
            } catch (error: Throwable) {
                if (error is VirtualMachineError) throw error
                handleWebViewCreationFailure(
                    error = error,
                    restoreUrl = restoreUrl,
                    controllerLoadUrl = controllerLoadUrl,
                    loadAfterInit = loadAfterInit,
                    allowLockRetry = allowLockRetry,
                    reportFailureEvents = reportFailureEvents,
                )
                return false
            }
        webViewInitRetryAttempt = 0
        webViewInitFailureReason = null
        pendingWebViewInitRestoreUrl = null
        pendingWebViewInitControllerUrl = null
        pendingWebViewInitLoadAfterInit = true
        webView = created
        bindInitialProfileToWebView(created, isolationScope)
        addView(created, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        configureWebView(created)
        if (configureFull) {
            ViewCompat.requestApplyInsets(created)
            applyDesktopModeScale()
            rebindDocumentStartScripts()
            rebindJsbBridge()
            rebindDownloadBridge()
            if (controllerLoadUrl != null) {
                executeLiveLoadUrl(created, controllerLoadUrl)
            } else if (loadAfterInit) {
                loadConfiguredUrl(overrideUrl = restoreUrl)
            }
            syncWebViewPauseState()
        }
        return true
    }

    private fun handleWebViewCreationFailure(
        error: Throwable,
        restoreUrl: String?,
        controllerLoadUrl: String?,
        loadAfterInit: Boolean,
        allowLockRetry: Boolean = true,
        reportFailureEvents: Boolean = true,
    ) {
        if (destroyed) return
        val reason = classifyAndroidWebViewCreationFailure(error)
        val isLock = isAndroidWebViewDataDirLockException(error)
        val canRetry =
            allowLockRetry &&
                isLock &&
                !parkedForKeepAlive &&
                webViewInitRetryAttempt < dataDirLockRetryDelaysMs.size
        pendingWebViewInitRestoreUrl = restoreUrl
        pendingWebViewInitControllerUrl = controllerLoadUrl
        pendingWebViewInitLoadAfterInit = loadAfterInit
        val targetUrl = (controllerLoadUrl ?: restoreUrl ?: config.url).trim()
        if (canRetry) {
            val delayMs = dataDirLockRetryDelaysMs[webViewInitRetryAttempt]
            webViewInitRetryAttempt += 1
            webViewInitFailureReason = null
            mainFrameLoadFailed = false
            currentUrl = targetUrl
            currentLoading = loadAfterInit && targetUrl.isNotEmpty()
            notifyNavigationState(force = true)
            scheduleWebViewInitRetry(delayMs)
            return
        }
        cancelPendingWebViewInitRetry()
        webViewInitFailureReason = reason
        mainFrameLoadFailed = true
        lastSuccessfulUrl = ""
        currentLoading = false
        currentUrl = targetUrl
        if (!reportFailureEvents) return
        runCatching {
            telemetrySink?.onEvent(
                WebContainerTelemetryEvent.StartupFailed(
                    reason = reason,
                    engine = ANDROID_WEBVIEW_ENGINE,
                ),
            )
        }
        watchdog.onEvent(WebContainerWatchdogEvent.LoadFailed(loadGeneration, reason), nowMs())
        notifyNavigationState(force = true)
        events.onLoadFailure(reason)
    }

    private fun tearDownLiveWebViewForReset(nextIsolationScope: WebIsolationScope = isolationScope) {
        cancelPendingWebViewInitRetry()
        jsDialogTracker.cancelActive()
        fullscreenController.hide()
        newWindowTransport.cancelAll()
        audioPermissionController.cancelAll()
        resetSampledSafeAreaColors()
        removeJsbBridge()
        removeDownloadBridge()
        clearDocumentStartScripts()
        val previousWebView = webView
        webView = null
        if (previousWebView != null) {
            runCatching {
                ViewCompat.setOnApplyWindowInsetsListener(previousWebView, null)
                previousWebView.stopLoading()
                previousWebView.webChromeClient = null
                previousWebView.webViewClient = WebViewClient()
                previousWebView.setDownloadListener(null)
                removeView(previousWebView)
                previousWebView.destroy()
            }
        }
        scrubActiveEphemeralProfile()
        if (nextIsolationScope != isolationScope) {
            unregisterActiveScope()
            isolationScope = nextIsolationScope
            registerActiveScope(isolationScope)
        }
        loadedSrc = ""
        lastSuccessfulUrl = ""
        committedDocumentUrl = ""
        advanceMainFrameNavigationEpoch()
        clearSpeculativeMainFrameLoading(stopLoadingState = false)
        clearHostCancellationState()
        mainFrameLoadFailed = false
        webViewInitFailureReason = null
        webViewInitRetryAttempt = 0
        pendingWebViewInitRestoreUrl = null
        pendingWebViewInitControllerUrl = null
        currentTitle = ""
        currentProgress = 0
        currentLoading = false
        pagePainted = false
        isDarkTheme = config.isDarkTheme
        desktopModeScaleApplied = false
        desktopModeScaleRetryScheduled = false
        chainState.reset(clearCommitted = true)
        navigationStateRelay.reset()
        webViewPaused = false
        mediaSilence.reset()
    }

    private fun recreateWebView(
        restoreUrl: String?,
        loadAfterRecreate: Boolean = true,
        nextIsolationScope: WebIsolationScope = isolationScope,
        allowLockRetry: Boolean = loadAfterRecreate,
        reportFailureEvents: Boolean = loadAfterRecreate,
    ) {
        tearDownLiveWebViewForReset(nextIsolationScope = nextIsolationScope)
        tryCreateAndAttachWebView(
            restoreUrl = restoreUrl,
            controllerLoadUrl = null,
            loadAfterInit = loadAfterRecreate,
            configureFull = true,
            allowLockRetry = allowLockRetry,
            reportFailureEvents = reportFailureEvents,
        )
        syncWatchdogLifecycle()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applyWebSettings() {
        val activeWebView = webView ?: return
        activeWebView.settings.apply {
            javaScriptEnabled = config.allowScripts
            domStorageEnabled = config.domStorageEnabled
            useWideViewPort = config.desktopViewportMode
            loadWithOverviewMode = config.desktopViewportMode
            setSupportZoom(true)
            builtInZoomControls = config.desktopViewportMode || config.allowPinchZoom
            displayZoomControls = false
            @Suppress("DEPRECATION")
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            loadsImagesAutomatically = true
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(config.navigationPolicy.allowNewWindows)
            javaScriptCanOpenWindowsAutomatically = false
            cacheMode = if (config.cacheEnabled) WebSettings.LOAD_DEFAULT else WebSettings.LOAD_NO_CACHE
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
    }

    private fun configureWebView(configuredWebView: WebView) {
        applyWebSettings()
        configuredWebView.setBackgroundColor(
            resolveWebContainerBackgroundArgb(
                backgroundArgb = config.backgroundArgb,
                painted = pagePainted,
                persistAfterPaint = config.persistBackgroundAfterPaint,
            ),
        )
        ViewCompat.setOnApplyWindowInsetsListener(configuredWebView) { view, insets ->
            val filtered = filterWebContainerAndroidInsets(insets, config.androidInsetMode)
            ViewCompat.onApplyWindowInsets(view, filtered)
        }
        configuredWebView.webChromeClient =
            object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (destroyed) return
                    super.onProgressChanged(view, newProgress)
                    currentProgress = newProgress.coerceIn(0, 100)
                    if (speculativeLinkLoading && currentProgress >= 100) {
                        clearSpeculativeMainFrameLoading(stopLoadingState = false)
                        currentLoading = false
                    }
                    currentUrl = view?.url.orEmpty().ifBlank { currentUrl }
                    notifyNavigationState()
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    if (
                        !destroyed &&
                        consoleMessage != null &&
                        consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR &&
                        webContainerLogsConsoleErrors(config.surfaceId) &&
                        consoleErrorsLogged < WEB_CONTAINER_CONSOLE_ERROR_LOG_LIMIT
                    ) {
                        consoleErrorsLogged += 1
                        runCatching {
                            telemetrySink?.onEvent(
                                WebContainerTelemetryEvent.ConsoleError(
                                    surfaceId = config.surfaceId,
                                    message = webContainerConsoleErrorMessage(consoleMessage.message().orEmpty()),
                                    sanitizedSource = sanitizeUrlForTelemetryFirstSegment(consoleMessage.sourceId().orEmpty()),
                                    line = consoleMessage.lineNumber(),
                                ),
                            )
                        }
                    }
                    return super.onConsoleMessage(consoleMessage)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (destroyed) return
                    super.onReceivedTitle(view, title)
                    currentTitle = title.orEmpty()
                    currentUrl = view?.url.orEmpty().ifBlank { currentUrl }
                    notifyNavigationState()
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?,
                ): Boolean {
                    if (destroyed || parkedForKeepAlive || configuredWebView !== webView) return false
                    if (!config.navigationPolicy.allowNewWindows) {
                        val link = extractAndroidHitTestLinkUrl(view?.hitTestResult)
                        notifyNavigationBlocked(link, "new_window_blocked", isUserGesture = isUserGesture)
                        return false
                    }
                    if (!isUserGesture || !isForegroundVisibleAndActive(configuredWebView)) {
                        return false
                    }
                    val opened =
                        newWindowTransport.open(
                            context = context,
                            resultMsg = resultMsg,
                            profileName = activeTransportProfileName(),
                            onUrlCaptured = { capturedUrl ->
                                handleAndroidNewWindowUrl(configuredWebView, capturedUrl)
                            },
                        )
                    if (opened) return true
                    val fallbackLink = extractAndroidHitTestLinkUrl(view?.hitTestResult)
                    if (fallbackLink.isNotBlank()) {
                        handleAndroidNewWindowUrl(configuredWebView, fallbackLink)
                    }
                    return false
                }

                override fun onShowCustomView(
                    view: View?,
                    callback: CustomViewCallback?,
                ) {
                    fullscreenController.show(
                        context = context,
                        view = view,
                        callback = callback,
                        permitted = isForegroundVisibleAndActive(configuredWebView),
                    )
                }

                override fun onHideCustomView() {
                    fullscreenController.hide()
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (configuredWebView !== webView) {
                        runCatching { request?.deny() }
                        return
                    }
                    audioPermissionController.onPermissionRequest(request)
                }

                override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                    if (configuredWebView !== webView) return
                    audioPermissionController.onPermissionRequestCanceled(request)
                }

                override fun onShowFileChooser(
                    view: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?,
                ): Boolean {
                    if (filePathCallback == null) return false
                    var delivered = false
                    val singleShotCallback =
                        ValueCallback<Array<Uri>> { uris ->
                            if (!delivered) {
                                delivered = true
                                filePathCallback.onReceiveValue(uris)
                            }
                        }
                    if (destroyed || fileChooserParams == null) {
                        singleShotCallback.onReceiveValue(null)
                        return true
                    }
                    val chooser = fileChooser
                    if (chooser == null) {
                        singleShotCallback.onReceiveValue(null)
                        return true
                    }
                    val handled =
                        runCatching { chooser.launch(context, fileChooserParams, singleShotCallback) }
                            .getOrDefault(false)
                    if (!handled) {
                        singleShotCallback.onReceiveValue(null)
                    }
                    return true
                }

                override fun onJsAlert(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?,
                ): Boolean {
                    if (result == null) return false
                    return handleAndroidJsDialog(
                        configuredWebView = configuredWebView,
                        kind = WebJsDialogKind.Alert,
                        url = url,
                        message = message,
                        defaultPromptText = null,
                        onConfirm = { result.confirm() },
                        onCancel = { result.cancel() },
                    )
                }

                override fun onJsConfirm(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?,
                ): Boolean {
                    if (result == null) return false
                    return handleAndroidJsDialog(
                        configuredWebView = configuredWebView,
                        kind = WebJsDialogKind.Confirm,
                        url = url,
                        message = message,
                        defaultPromptText = null,
                        onConfirm = { result.confirm() },
                        onCancel = { result.cancel() },
                    )
                }

                override fun onJsPrompt(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    defaultValue: String?,
                    result: JsPromptResult?,
                ): Boolean {
                    if (result == null) return false
                    return handleAndroidJsDialog(
                        configuredWebView = configuredWebView,
                        kind = WebJsDialogKind.Prompt,
                        url = url,
                        message = message,
                        defaultPromptText = defaultValue,
                        onConfirm = { value -> result.confirm(value ?: "") },
                        onCancel = { result.cancel() },
                    )
                }

                override fun onJsBeforeUnload(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    result: JsResult?,
                ): Boolean {
                    if (result == null) return false
                    val visibleAndActive = isForegroundVisibleAndActive(configuredWebView)
                    if (!isWebJsDialogPermitted(config.allowJsDialogs, visibleAndActive, events.onJsDialog != null)) {
                        runCatching { result.confirm() }
                        return true
                    }
                    return handleAndroidJsDialog(
                        configuredWebView = configuredWebView,
                        kind = WebJsDialogKind.BeforeUnload,
                        url = url,
                        message = null,
                        defaultPromptText = null,
                        onConfirm = { result.confirm() },
                        onCancel = { result.cancel() },
                    )
                }
            }

        configuredWebView.webViewClient =
            object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    if (destroyed) return true
                    val api26 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    val didCrash = api26 && detail?.didCrash() == true
                    val rendererPriority = if (api26 && detail != null) detail.rendererPriorityAtExit() else null
                    jsDialogTracker.cancelActive()
                    fullscreenController.hide()
                    newWindowTransport.cancelAll()
                    audioPermissionController.cancelAll()
                    jsbDispatcher?.cancelInFlight("render_process_gone")
                    if (parkedForKeepAlive) {
                        runCatching {
                            telemetrySink?.onEvent(
                                WebContainerTelemetryEvent.RenderProcessGone(
                                    surfaceId = config.surfaceId,
                                    didCrash = didCrash,
                                    recovered = true,
                                    attempt = 0,
                                    rendererPriorityAtExit = rendererPriority,
                                    parked = true,
                                    engine = ANDROID_WEBVIEW_ENGINE,
                                ),
                            )
                        }
                        WebContainerAndroidKeepAlive.dropIfSame(this@WebContainerAndroidView)
                        return true
                    }
                    events.onContentProcessGone(didCrash)
                    val action =
                        watchdog.onEvent(
                            WebContainerWatchdogEvent.RenderProcessGone(didCrash = didCrash),
                            nowMs(),
                        )
                    val shouldRecover = action is WebContainerWatchdogAction.TriggerRecoveryReload
                    val attempt =
                        (action as? WebContainerWatchdogAction.TriggerRecoveryReload)?.recoveryAttempt
                            ?: watchdog.recentRecoveryCount
                    runCatching {
                        telemetrySink?.onEvent(
                            WebContainerTelemetryEvent.RenderProcessGone(
                                surfaceId = config.surfaceId,
                                didCrash = didCrash,
                                recovered = shouldRecover,
                                attempt = attempt,
                                rendererPriorityAtExit = rendererPriority,
                                parked = false,
                                engine = ANDROID_WEBVIEW_ENGINE,
                            ),
                        )
                    }
                    val restoreUrl =
                        if (shouldRecover && loadedSrc.isNotBlank()) {
                            sanitizeRendererRestoreUrl(
                                initialUrl = config.url,
                                candidateUrl = currentUrl,
                                policy = config.navigationPolicy,
                                isAllowedCandidate = { candidate ->
                                    config.navigationPolicy.allowNavigation ||
                                        isSameDocumentIgnoringFragment(config.url.trim(), candidate)
                                },
                            )
                        } else {
                            null
                        }
                    recreateWebView(
                        restoreUrl = restoreUrl,
                        loadAfterRecreate = shouldRecover,
                        allowLockRetry = shouldRecover,
                        reportFailureEvents = shouldRecover,
                    )
                    if (!shouldRecover) {
                        mainFrameLoadFailed = true
                        handleWatchdogAction(action)
                    }
                    notifyNavigationState(force = true)
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (destroyed) return
                    super.onPageStarted(view, url, favicon)
                    advanceMainFrameNavigationEpoch()
                    clearSpeculativeMainFrameLoading(stopLoadingState = false)
                    val target = url.orEmpty()
                    if (target.equals(ABOUT_BLANK_URL, ignoreCase = true) && loadedSrc.isBlank()) {
                        currentLoading = false
                        return
                    }
                    if (isRecentlyHostCancelled(target)) {
                        view?.stopLoading()
                        currentLoading = false
                        notifyNavigationState()
                        return
                    }
                    jsDialogTracker.cancelActive()
                    fullscreenController.hide()
                    audioPermissionController.cancelAll()
                    jsbDispatcher?.cancelInFlight("main_frame_navigation")
                    if (target.isNotEmpty() && !target.equals(ABOUT_BLANK_URL, ignoreCase = true)) {
                        val isConfiguredInitialDocument =
                            loadedSrc.isNotBlank() && isSameDocumentIgnoringFragment(loadedSrc, target)
                        val fence =
                            evaluateMainFrameNavigation(
                                targetUrl = target,
                                initialUrl = config.url,
                                policy = config.navigationPolicy,
                                method = "GET",
                                requestCarriesScopedHeader = chainState.carriesScopedHeader,
                                chainState = chainState,
                                isRedirect = true,
                                committedDocumentUrl = committedDocumentUrl,
                                catchesMainFrameNavigation = events.catchesMainFrameNavigation,
                                routesMainFrameNavigation =
                                    events.routesMainFrameNavigation.takeUnless { isConfiguredInitialDocument },
                                routesMainFrameNavigationWithContext =
                                    events.routesMainFrameNavigationWithContext.takeUnless { isConfiguredInitialDocument },
                                mutateChainState = false,
                            )
                        when (fence) {
                            is WebNavigationDecision.Block -> {
                                view?.stopLoading()
                                currentLoading = false
                                notifyNavigationBlocked(fence.url, fence.reason)
                                notifyNavigationState()
                                return
                            }
                            is WebNavigationDecision.InterceptedByHost -> {
                                emitInAppBrowserNavTelemetry(action = "page_started_intercept", rawUrl = fence.url)
                                markHostCancelledNavigation(view = view, targetUrl = fence.url, stopLoading = true)
                                return
                            }
                            else -> Unit
                        }
                    }
                    chainState.clearReissued()
                    if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
                        chainState.recordHop(target)
                        emitInAppBrowserNavTelemetry(action = "page_started", rawUrl = target)
                    }
                    hostCancelledLoadGeneration = -1
                    hostCancelledIntermediateUrl = ""
                    abortPendingShares("main_frame_navigation")
                    currentUrl = target
                    currentTitle = ""
                    currentProgress = 0
                    currentLoading = true
                    mainFrameLoadFailed = false
                    lastSuccessfulUrl = ""
                    loadGeneration += 1
                    consoleErrorsLogged = 0
                    loadHostTrail.reset()
                    resetSampledSafeAreaColors()
                    watchdog.onEvent(
                        WebContainerWatchdogEvent.LoadStarted(loadGeneration),
                        nowMs(),
                    )
                    events.onUrlChange(target)
                    notifyNavigationState()
                }

                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    if (destroyed) return
                    super.onPageCommitVisible(view, url)
                    advanceMainFrameNavigationEpoch()
                    clearSpeculativeMainFrameLoading(stopLoadingState = false)
                    val target = url.orEmpty()
                    if (target.equals(ABOUT_BLANK_URL, ignoreCase = true) && loadedSrc.isBlank()) {
                        currentLoading = false
                        return
                    }
                    if (isCurrentLoadHostCancelled(target)) {
                        currentLoading = false
                        notifyNavigationState()
                        return
                    }
                    currentUrl = target.ifBlank { currentUrl }
                    currentTitle = view?.title.orEmpty().ifBlank { currentTitle }
                    events.onUrlChange(currentUrl)
                    if (!mainFrameLoadFailed) {
                        committedDocumentUrl = currentUrl
                        emitInAppBrowserNavTelemetry(action = "page_commit", rawUrl = currentUrl)
                        markPagePainted()
                        chainState.markCommitted()
                        watchdog.onEvent(
                            WebContainerWatchdogEvent.PageCommitted(loadGeneration),
                            nowMs(),
                        )
                        events.onLoadCommit()
                        scheduleSafeAreaColorProbes(ANDROID_SAFE_AREA_COLOR_COMMIT_DELAYS_MS)
                    }
                    notifyNavigationState()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (destroyed) return
                    super.onPageFinished(view, url)
                    advanceMainFrameNavigationEpoch()
                    clearSpeculativeMainFrameLoading(stopLoadingState = false)
                    val target = url.orEmpty()
                    if (target.equals(ABOUT_BLANK_URL, ignoreCase = true) && loadedSrc.isBlank()) {
                        currentLoading = false
                        return
                    }
                    if (isCurrentLoadHostCancelled(target)) {
                        currentLoading = false
                        notifyNavigationState()
                        return
                    }
                    if (chainState.awaitingReissuedLoad) {
                        // The finish of the load cancelled for a re-issue (e.g. a launch redirect re-issued with
                        // Raft-Host): nothing committed and the re-issued load is still on its way. Marking the chain
                        // committed here would turn its Launch starter into Page with no committed page, so the App's
                        // own sign-in redirect that follows was refused as other_site (Hands 2b62b65d).
                        emitInAppBrowserNavTelemetry(action = "page_finished_reissued", rawUrl = target)
                        return
                    }
                    currentUrl = target.ifBlank { currentUrl }
                    currentTitle = view?.title.orEmpty().ifBlank { currentTitle }
                    currentProgress = 100
                    currentLoading = false
                    if (!mainFrameLoadFailed) {
                        committedDocumentUrl = currentUrl
                        markPagePainted()
                        chainState.markCommitted()
                        val action =
                            watchdog.onEvent(
                                WebContainerWatchdogEvent.PageFinished(loadGeneration),
                                nowMs(),
                            )
                        handleWatchdogAction(action)
                        if (lastSuccessfulUrl != currentUrl) {
                            lastSuccessfulUrl = currentUrl
                            events.onLoadSuccess()
                        }
                        scheduleSafeAreaColorProbes(ANDROID_SAFE_AREA_COLOR_FINISH_DELAYS_MS)
                        if (parkedForKeepAlive) {
                            WebContainerAndroidKeepAlive.onParkedLoadFinished(this@WebContainerAndroidView)
                        }
                    }
                    syncWebViewPauseState()
                    events.onUrlChange(currentUrl)
                    notifyNavigationState()
                }

                override fun onLoadResource(view: WebView?, url: String?) {
                    super.onLoadResource(view, url)
                    if (destroyed || url.isNullOrBlank()) return
                    if (webContainerLogsMainFrameNavigations(config.surfaceId)) loadHostTrail.record(url)
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    if (destroyed) return true
                    val target = url.orEmpty()
                    return evaluateAndApplyOverride(
                        view = view,
                        target = target,
                        method = "GET",
                        carriesHeader = chainState.carriesScopedHeader,
                        isUserGesture = false,
                        isRedirect = false,
                    )
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    if (destroyed) return true
                    val target = request?.url?.toString().orEmpty()
                    if (request?.isForMainFrame != true) {
                        return !isAllowedSubframeUrl(target, config.navigationPolicy)
                    }
                    val headerRule = config.navigationPolicy.requestHeaderRule
                    val carriesHeader =
                        headerRule != null &&
                            request.requestHeaders?.entries?.any { (k, v) ->
                                k.equals(headerRule.headerName, ignoreCase = true) && v.isNotBlank()
                            } == true
                    val isRedirect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) request.isRedirect else false
                    return evaluateAndApplyOverride(
                        view = view,
                        target = target,
                        method = request.method ?: "GET",
                        carriesHeader = carriesHeader,
                        isUserGesture = request.hasGesture(),
                        isRedirect = isRedirect,
                        requestHeaders = request.requestHeaders,
                    )
                }

                override fun doUpdateVisitedHistory(
                    view: WebView?,
                    url: String?,
                    isReload: Boolean,
                ) {
                    if (destroyed) return
                    super.doUpdateVisitedHistory(view, url, isReload)
                    val target = url.orEmpty()
                    if (target.isBlank() || target.equals(ABOUT_BLANK_URL, ignoreCase = true)) return
                    if (isRecentlyHostCancelled(target) || isHostCancelledIntermediate(target)) return
                    val scheme = extractUrlScheme(target) ?: return
                    val allowedSchemes = config.navigationPolicy.normalizedAllowedSchemes
                    if (allowedSchemes.isNotEmpty() && scheme !in allowedSchemes) return
                    val locked = config.navigationPolicy.lockedMainFrameOrigin
                    if (locked != null && parseWebContainerOrigin(target) != locked) return
                    if (!config.navigationPolicy.allowNavigation && !isSameDocumentIgnoringFragment(config.url.trim(), target)) {
                        return
                    }
                    currentUrl = target
                    currentTitle = view?.title.orEmpty().ifBlank { currentTitle }
                    events.onUrlChange(target)
                    notifyNavigationState()
                    scheduleSafeAreaColorProbes(ANDROID_SAFE_AREA_COLOR_SPA_DELAYS_MS)
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    if (destroyed || request == null) return null
                    val cfg = config
                    val url = request.url?.toString().orEmpty()
                    val headers = request.requestHeaders ?: emptyMap()
                    if (request.isForMainFrame) {
                        if (url.equals(ABOUT_BLANK_URL, ignoreCase = true)) {
                            return super.shouldInterceptRequest(view, request)
                        }
                        if (isRecentlyHostCancelled(url)) {
                            return emptyBlockedResponse()
                        }
                        val method = request.method ?: "GET"
                        val decision =
                            evaluateMainFrameNavigation(
                                targetUrl = url,
                                initialUrl = cfg.url,
                                policy = cfg.navigationPolicy,
                                method = method,
                                requestCarriesScopedHeader = false,
                                chainState = null,
                            )
                        if (decision is WebNavigationDecision.Block) {
                            mainHandler.post {
                                if (!destroyed) notifyNavigationBlocked(decision.url, decision.reason)
                            }
                            return emptyBlockedResponse()
                        }
                        // Android WebView skips shouldOverrideUrlLoading for <form method="post">
                        // submissions; start immediate speculative loading guarded by epoch so fast
                        // responses that already fired onPageStarted/onPageFinished never stick.
                        if (
                            !method.equals("GET", ignoreCase = true) &&
                            !method.equals("HEAD", ignoreCase = true) &&
                            (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))
                        ) {
                            val capturedEpoch = mainFrameNavigationEpoch
                            mainHandler.post {
                                if (!destroyed && !parkedForKeepAlive && mainFrameNavigationEpoch == capturedEpoch) {
                                    emitInAppBrowserNavTelemetry(action = "post_submit", rawUrl = url, method = method)
                                    startSpeculativeMainFrameLoading()
                                }
                            }
                        }
                    } else {
                        val dest =
                            headers.entries
                                .firstOrNull { it.key.equals("Sec-Fetch-Dest", ignoreCase = true) }
                                ?.value
                                ?.lowercase()
                        if (dest != null && dest in SubframeSecFetchDestinations) {
                            if (!isAllowedSubframeUrl(url, cfg.navigationPolicy)) {
                                return emptyBlockedResponse()
                            }
                        } else {
                            val scheme = extractUrlScheme(url)
                            val allowedSchemes = cfg.navigationPolicy.normalizedAllowedSchemes
                            if (
                                scheme == null ||
                                (allowedSchemes.isNotEmpty() && scheme !in allowedSchemes && scheme !in SubresourceSafeBuiltInSchemes)
                            ) {
                                return emptyBlockedResponse()
                            }
                        }
                    }
                    val interceptor = resourceInterceptor ?: return super.shouldInterceptRequest(view, request)
                    val req =
                        build.raft.webcontainer.resource.WebResourceRequest(
                            url = url,
                            method = request.method ?: "GET",
                            isMainFrame = request.isForMainFrame,
                            headers = headers,
                        )
                    val intercepted =
                        runCatching { interceptor.intercept(req) }.getOrNull()
                            ?: return super.shouldInterceptRequest(view, request)
                    return WebResourceResponse(
                        intercepted.mimeType,
                        intercepted.encoding,
                        intercepted.statusCode,
                        intercepted.reasonPhrase,
                        intercepted.headers,
                        ByteArrayInputStream(intercepted.body),
                    )
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (destroyed) return
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        advanceMainFrameNavigationEpoch()
                        clearSpeculativeMainFrameLoading(stopLoadingState = false)
                        if (isCurrentLoadHostCancelled(request.url?.toString().orEmpty())) {
                            currentLoading = false
                            notifyNavigationState()
                            return
                        }
                        mainFrameLoadFailed = true
                        lastSuccessfulUrl = ""
                        currentLoading = false
                        val reason =
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "webview_load_failed"
                            } else {
                                "webview_load_failed"
                            }
                        watchdog.onEvent(
                            WebContainerWatchdogEvent.LoadFailed(loadGeneration, reason),
                            nowMs(),
                        )
                        events.onLoadFailure(reason)
                        notifyNavigationState()
                        if (parkedForKeepAlive) {
                            WebContainerAndroidKeepAlive.dropIfSame(this@WebContainerAndroidView)
                        }
                    }
                }

                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?,
                ) {
                    handler?.cancel()
                    if (destroyed) return
                    advanceMainFrameNavigationEpoch()
                    clearSpeculativeMainFrameLoading(stopLoadingState = false)
                    mainFrameLoadFailed = true
                    lastSuccessfulUrl = ""
                    currentLoading = false
                    val reason = "ssl_error_${error?.primaryError ?: -1}"
                    watchdog.onEvent(
                        WebContainerWatchdogEvent.LoadFailed(loadGeneration, reason),
                        nowMs(),
                    )
                    events.onLoadFailure(reason)
                    notifyNavigationState()
                    if (parkedForKeepAlive) {
                        WebContainerAndroidKeepAlive.dropIfSame(this@WebContainerAndroidView)
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    if (destroyed || request?.isForMainFrame != true) return
                    val statusCode = errorResponse?.statusCode ?: -1
                    if (statusCode >= 400) {
                        mainFrameLoadFailed = true
                        lastSuccessfulUrl = ""
                        watchdog.onEvent(
                            WebContainerWatchdogEvent.LoadFailed(loadGeneration, "http_$statusCode"),
                            nowMs(),
                        )
                        if (parkedForKeepAlive) {
                            WebContainerAndroidKeepAlive.dropIfSame(this@WebContainerAndroidView)
                        }
                    }
                }
            }
        configuredWebView.setDownloadListener(
            DownloadListener { url, _, contentDisposition, mimeType, _ ->
                if (destroyed) return@DownloadListener
                // A re-issued load that turned out to be a download never starts a page: its finish is its own.
                chainState.clearReissued()
                advanceMainFrameNavigationEpoch()
                if (speculativeLinkLoading) {
                    clearSpeculativeMainFrameLoading(stopLoadingState = true)
                }
                if (events.onDownloadRequested == null) {
                    notifyNavigationBlocked(url.orEmpty(), "download_unhandled")
                    return@DownloadListener
                }
                startPageDownload(url.orEmpty(), contentDisposition, mimeType)
            },
        )
    }

    private fun advanceMainFrameNavigationEpoch() {
        mainFrameNavigationEpoch += 1
        mainHandler.removeCallbacks(speculativeLoadingTimeoutRunnable)
    }

    private fun startSpeculativeMainFrameLoading() {
        if (destroyed || parkedForKeepAlive || currentLoading) return
        mainHandler.removeCallbacks(speculativeLoadingTimeoutRunnable)
        speculativeLinkLoading = true
        currentProgress = 0
        currentLoading = true
        mainHandler.postDelayed(speculativeLoadingTimeoutRunnable, SPECULATIVE_LOADING_TIMEOUT_MS)
        notifyNavigationState()
    }

    private fun clearSpeculativeMainFrameLoading(stopLoadingState: Boolean) {
        mainHandler.removeCallbacks(speculativeLoadingTimeoutRunnable)
        val wasSpeculative = speculativeLinkLoading
        speculativeLinkLoading = false
        if (stopLoadingState && wasSpeculative) {
            currentLoading = false
            notifyNavigationState()
        }
    }

    private fun emitInAppBrowserNavTelemetry(
        action: String,
        rawUrl: String,
        method: String = "GET",
        isRedirect: Boolean = false,
        carriesHeader: Boolean = false,
    ) {
        if (!webContainerLogsMainFrameNavigations(config.surfaceId)) return
        telemetrySink?.onEvent(
            WebContainerTelemetryEvent.MainFrameNavigation(
                surfaceId = config.surfaceId,
                action = action,
                sanitizedUrl =
                    if (config.surfaceId.startsWith("in_app_browser")) {
                        sanitizeUrlForTelemetry(rawUrl)
                    } else {
                        sanitizeUrlForTelemetryFirstSegment(rawUrl)
                    },
                method = method,
                isRedirect = isRedirect,
                carriesHeader = carriesHeader,
            ),
        )
    }

    private fun isRecentlyHostCancelled(url: String): Boolean {
        val recent = lastHostCancellation ?: return false
        return url.isNotEmpty() &&
            url == recent.url &&
            (nowMs() - recent.atMs) in 0L..HOST_CANCELLED_WINDOW_MS
    }

    private fun isHostCancelledIntermediate(url: String): Boolean =
        hostCancelledLoadGeneration > 0 &&
            hostCancelledLoadGeneration == loadGeneration &&
            hostCancelledIntermediateUrl.isNotEmpty() &&
            url == hostCancelledIntermediateUrl

    private fun isCurrentLoadHostCancelled(url: String): Boolean =
        isRecentlyHostCancelled(url) ||
            (hostCancelledLoadGeneration > 0 && hostCancelledLoadGeneration == loadGeneration)

    private fun clearHostCancellationState() {
        lastHostCancellation = null
        hostCancelledLoadGeneration = -1
        hostCancelledIntermediateUrl = ""
    }

    private fun markHostCancelledNavigation(
        view: WebView?,
        targetUrl: String,
        stopLoading: Boolean,
    ) {
        val wasSpeculative = speculativeLinkLoading
        advanceMainFrameNavigationEpoch()
        speculativeLinkLoading = false
        if (stopLoading) view?.stopLoading()
        lastHostCancellation = HostCancellation(url = targetUrl, atMs = nowMs())
        if (currentLoading && !wasSpeculative && loadGeneration > 0) {
            hostCancelledLoadGeneration = loadGeneration
            hostCancelledIntermediateUrl = currentUrl.takeUnless { it == committedDocumentUrl }.orEmpty()
            watchdog.onEvent(WebContainerWatchdogEvent.LoadCancelled(loadGeneration), nowMs())
            if (committedDocumentUrl.isNotEmpty()) {
                currentUrl = committedDocumentUrl
            }
        }
        currentLoading = false
        notifyNavigationState()
    }

    private fun evaluateAndApplyOverride(
        view: WebView?,
        target: String,
        method: String,
        carriesHeader: Boolean,
        isUserGesture: Boolean,
        isRedirect: Boolean,
        requestHeaders: Map<String, String>? = null,
    ): Boolean {
        if (!isRedirect) {
            val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
            chainState.startChain(
                carriesHeader = carriesHeader,
                reissueBudget = budget,
                starter =
                    when {
                        isUserGesture -> WebNavigationStarter.Link
                        chainState.hasCommittedDocument -> WebNavigationStarter.Page
                        else -> WebNavigationStarter.Other
                    },
            )
        }
        val decision =
            evaluateMainFrameNavigation(
                targetUrl = target,
                initialUrl = config.url,
                policy = config.navigationPolicy,
                method = method,
                requestCarriesScopedHeader = carriesHeader,
                chainState = chainState,
                isUserGesture = isUserGesture,
                isRedirect = isRedirect,
                committedDocumentUrl = committedDocumentUrl,
                catchesMainFrameNavigation = events.catchesMainFrameNavigation,
                routesMainFrameNavigation = events.routesMainFrameNavigation,
                routesMainFrameNavigationWithContext = events.routesMainFrameNavigationWithContext,
            )
        return when (decision) {
            WebNavigationDecision.Allow -> {
                if (isRedirect) {
                    emitInAppBrowserNavTelemetry(
                        action = "override_redirect",
                        rawUrl = target,
                        method = method,
                        isRedirect = true,
                        carriesHeader = carriesHeader,
                    )
                }
                if (
                    (isUserGesture || isRedirect) &&
                    !currentLoading &&
                    (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) &&
                    !isSameDocumentIgnoringFragment(currentUrl, target) &&
                    !isRecentlyHostCancelled(target)
                ) {
                    startSpeculativeMainFrameLoading()
                }
                false
            }
            is WebNavigationDecision.InterceptedByHost -> {
                emitInAppBrowserNavTelemetry(
                    action = "override_intercept",
                    rawUrl = decision.url,
                    method = method,
                    isRedirect = isRedirect,
                )
                chainState.clearReissued()
                markHostCancelledNavigation(view = view, targetUrl = decision.url, stopLoading = false)
                true
            }
            is WebNavigationDecision.Block -> {
                chainState.clearReissued()
                advanceMainFrameNavigationEpoch()
                if (speculativeLinkLoading) {
                    clearSpeculativeMainFrameLoading(stopLoadingState = true)
                }
                notifyNavigationBlocked(decision.url, decision.reason, isUserGesture = isUserGesture)
                true
            }
            is WebNavigationDecision.ReissueWithHeader -> {
                emitInAppBrowserNavTelemetry(
                    action = "override_reissue_header",
                    rawUrl = decision.url,
                    method = method,
                    isRedirect = isRedirect,
                    carriesHeader = true,
                )
                if (
                    !currentLoading &&
                    (decision.url.startsWith("http://", ignoreCase = true) || decision.url.startsWith("https://", ignoreCase = true)) &&
                    !isSameDocumentIgnoringFragment(currentUrl, decision.url)
                ) {
                    startSpeculativeMainFrameLoading()
                }
                chainState.markReissued()
                view?.loadUrl(
                    decision.url,
                    buildReissueWithHeaderHeaders(decision.headerName, decision.headerValue, requestHeaders),
                )
                true
            }
            is WebNavigationDecision.ReissueWithoutHeader -> {
                emitInAppBrowserNavTelemetry(
                    action = "override_strip_header",
                    rawUrl = decision.url,
                    method = method,
                    isRedirect = isRedirect,
                )
                if (
                    !currentLoading &&
                    (decision.url.startsWith("http://", ignoreCase = true) || decision.url.startsWith("https://", ignoreCase = true)) &&
                    !isSameDocumentIgnoringFragment(currentUrl, decision.url)
                ) {
                    startSpeculativeMainFrameLoading()
                }
                chainState.markReissued()
                view?.loadUrl(decision.url)
                true
            }
        }
    }

    private fun isForegroundVisibleAndActive(configuredWebView: WebView?): Boolean =
        !destroyed &&
            !parkedForKeepAlive &&
            configuredWebView != null &&
            configuredWebView === webView &&
            isAttachedToWindow &&
            lastWindowVisibility == View.VISIBLE

    private fun activeTransportProfileName(): String? =
        when (val scope = isolationScope) {
            WebIsolationScope.Default -> null
            WebIsolationScope.Ephemeral -> activeEphemeralProfileName
            is WebIsolationScope.Named -> AndroidWebContainerProfileStore.profileNameFor(scope)
        }

    internal fun handleAndroidNewWindowUrl(
        configuredWebView: WebView,
        rawUrl: String,
    ) {
        if (destroyed || parkedForKeepAlive || isolatedProfileUnavailable || configuredWebView !== webView) return
        val target = rawUrl.trim()
        if (target.isEmpty() || target.equals(ABOUT_BLANK_URL, ignoreCase = true)) return
        val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
        chainState.startChain(
            carriesHeader = false,
            reissueBudget = budget,
            starter = WebNavigationStarter.Link,
        )
        val decision =
            evaluateMainFrameNavigation(
                targetUrl = target,
                initialUrl = config.url,
                policy = config.navigationPolicy,
                method = "GET",
                requestCarriesScopedHeader = false,
                chainState = chainState,
                isUserGesture = true,
                isRedirect = false,
                committedDocumentUrl = committedDocumentUrl,
                catchesMainFrameNavigation = events.catchesMainFrameNavigation,
                routesMainFrameNavigation = events.routesMainFrameNavigation,
                routesMainFrameNavigationWithContext = events.routesMainFrameNavigationWithContext,
            )
        when (decision) {
            WebNavigationDecision.Allow -> configuredWebView.loadUrl(target)
            is WebNavigationDecision.ReissueWithHeader ->
                configuredWebView.loadUrl(decision.url, mapOf(decision.headerName to decision.headerValue))
            is WebNavigationDecision.ReissueWithoutHeader -> configuredWebView.loadUrl(decision.url)
            is WebNavigationDecision.InterceptedByHost ->
                markHostCancelledNavigation(view = configuredWebView, targetUrl = decision.url, stopLoading = false)
            is WebNavigationDecision.Block ->
                notifyNavigationBlocked(decision.url, decision.reason, isUserGesture = true)
        }
    }

    private fun handleAndroidJsDialog(
        configuredWebView: WebView,
        kind: WebJsDialogKind,
        url: String?,
        message: String?,
        defaultPromptText: String?,
        onConfirm: (String?) -> Unit,
        onCancel: () -> Unit,
    ): Boolean {
        val visibleAndActive = isForegroundVisibleAndActive(configuredWebView)
        val handler = events.onJsDialog
        if (!config.allowJsDialogs && handler == null) {
            if (!visibleAndActive) {
                runCatching { onCancel() }
                return true
            }
            return false
        }
        if (!isWebJsDialogPermitted(config.allowJsDialogs, visibleAndActive, handler != null)) {
            runCatching { onCancel() }
            return true
        }
        val originUrl = url?.trim()?.takeIf { it.isNotEmpty() } ?: currentUrl
        var requestRef: WebJsDialogRequest? = null
        val request =
            WebJsDialogRequest(
                kind = kind,
                originUrl = originUrl,
                message = message,
                defaultPromptText = defaultPromptText,
                onSettled = { requestRef?.let(jsDialogTracker::clearIfSame) },
                onResult = { dialogResult ->
                    val deliver = {
                        runCatching {
                            when (dialogResult) {
                                WebJsDialogResult.AlertDismissed -> onConfirm(null)
                                is WebJsDialogResult.Confirm -> if (dialogResult.confirmed) onConfirm(null) else onCancel()
                                is WebJsDialogResult.Prompt ->
                                    if (dialogResult.value != null) onConfirm(dialogResult.value) else onCancel()
                            }
                        }
                        Unit
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        deliver()
                    } else {
                        mainHandler.post { deliver() }
                    }
                },
            )
        requestRef = request
        jsDialogTracker.begin(request)
        val presented = runCatching { handler!!.invoke(request) }.isSuccess
        if (!presented) {
            request.cancel()
        }
        return true
    }

    private fun emptyBlockedResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun rebindDocumentStartScripts() {
        clearDocumentStartScripts()
        if (!config.allowScripts || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return
        }
        val defaultOriginSet =
            buildSet {
                parseWebContainerOrigin(config.url)?.let(::add)
                config.navigationPolicy.lockedMainFrameOrigin?.let(::add)
            }
        val defaultOriginStrings = defaultOriginSet.mapTo(LinkedHashSet()) { it.asOriginString() }

        if (config.backgroundArgb != 0) {
            val rules = defaultOriginStrings.ifEmpty { setOf("*") }
            registerDocumentStartScript(
                JsbBootstrapScripts.buildFirstPaintThemeScript(config.backgroundArgb, config.isDarkTheme),
                rules,
            )
        }
        if (config.desktopViewportMode) {
            val rules = defaultOriginStrings.ifEmpty { setOf("*") }
            registerDocumentStartScript(JsbBootstrapScripts.DesktopViewportMetaScript, rules)
        }
        config.offlineBundle?.let { bundle ->
            if (defaultOriginSet.isNotEmpty()) {
                registerDocumentStartScript(
                    JsbBootstrapScripts.buildOfflineBundleScript(bundle, allowedOrigins = defaultOriginSet),
                    defaultOriginStrings,
                )
            }
        }
        if (config.jsbPolicy.isEffectivelyEnabled) {
            val originRules = config.jsbPolicy.allowedOrigins.mapTo(LinkedHashSet()) { it.asOriginString() }
            registerDocumentStartScript(
                JsbBootstrapScripts.buildPageBridgeScript(config.jsbPolicy.portName, config.jsbPolicy.allowedOrigins),
                originRules,
            )
        }
        for (script in config.documentStartScripts) {
            val originRules =
                if (script.allowedOrigins.isNotEmpty()) {
                    script.allowedOrigins.mapTo(LinkedHashSet()) { it.asOriginString() }
                } else {
                    defaultOriginStrings
                }
            if (originRules.isNotEmpty() && script.source.isNotBlank()) {
                // addDocumentStartJavaScript also injects into same-origin subframes; wrap with
                // mainFrameOnly check when requested so top-frame-only scripts never run in iframes.
                val wrapped =
                    JsbBootstrapScripts.wrapDocumentStartScript(
                        source = script.source,
                        allowedOrigins = emptySet(),
                        mainFrameOnly = script.mainFrameOnly,
                    )
                registerDocumentStartScript(wrapped, originRules)
            }
        }
    }

    private fun registerDocumentStartScript(
        source: String,
        allowedOriginRules: Set<String>,
    ) {
        val activeWebView = webView ?: return
        if (source.isBlank()) return
        runCatching {
            val handler = WebViewCompat.addDocumentStartJavaScript(activeWebView, source, allowedOriginRules)
            documentStartHandlers += handler
        }
    }

    private fun clearDocumentStartScripts() {
        for (handler in documentStartHandlers) {
            runCatching { handler.remove() }
        }
        documentStartHandlers.clear()
    }

    private fun rebuildJsbDispatcher() {
        jsbDispatcher?.cancelInFlight("jsb_rebound")
        val policy = config.jsbPolicy
        jsbDispatcher =
            if (!destroyed && !parkedForKeepAlive && config.allowScripts && policy.isEffectivelyEnabled) {
                JsbDispatcher(
                    policy = policy,
                    registry = jsbRegistry,
                    scope = hostScope,
                    surfaceId = config.surfaceId,
                    isolationScope = isolationScope,
                    telemetrySinkProvider = { telemetrySink },
                )
            } else {
                null
            }
    }

    private fun rebindJsbBridge() {
        val policy = config.jsbPolicy
        if (!config.allowScripts || !policy.isEffectivelyEnabled) {
            removeJsbBridge()
            return
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            removeJsbBridge()
            return
        }
        val allowedOriginRules = policy.allowedOrigins.mapTo(LinkedHashSet()) { it.asOriginString() }
        if (activeJsbPortName == policy.portName && activeJsbOriginRules == allowedOriginRules) {
            rebuildJsbDispatcher()
            return
        }
        removeJsbBridge()
        rebuildJsbDispatcher()
        val listener =
            WebViewCompat.WebMessageListener { view, message, sourceOrigin, isMainFrame, replyProxy ->
                if (destroyed || parkedForKeepAlive) {
                    runCatching {
                        replyProxy.postMessage(
                            JsbWireCodec.encodeResponse(
                                null,
                                JsbResult.Failure(JsbErrorCode.BRIDGE_DISABLED, "Container is inactive"),
                            ),
                        )
                    }
                    return@WebMessageListener
                }
                if (message.type != WebMessageCompat.TYPE_STRING) {
                    runCatching {
                        replyProxy.postMessage(
                            JsbWireCodec.encodeResponse(
                                null,
                                JsbResult.Failure(JsbErrorCode.INVALID_MESSAGE, "Binary WebMessage payload is not supported"),
                            ),
                        )
                    }
                    return@WebMessageListener
                }
                val raw = runCatching { message.data }.getOrNull() ?: return@WebMessageListener
                val dispatcher = jsbDispatcher
                if (dispatcher == null) {
                    val quickId = JsbWireCodec.extractBestEffortCallId(raw)
                    runCatching {
                        replyProxy.postMessage(
                            JsbWireCodec.encodeResponse(
                                quickId,
                                JsbResult.Failure(JsbErrorCode.BRIDGE_DISABLED, "JSB disabled"),
                            ),
                        )
                    }
                    return@WebMessageListener
                }
                val activeUrl = view.url.orEmpty()
                val rawOrigin = parseWebContainerOrigin(sourceOrigin.toString())
                val fencedDocumentAllowed =
                    config.navigationPolicy.allowNavigation ||
                        (activeUrl.isNotEmpty() && isSameDocumentIgnoringFragment(config.url.trim(), activeUrl))
                val verifiedOrigin = if (isMainFrame && !fencedDocumentAllowed) null else rawOrigin
                val docUrl = activeUrl.ifBlank { currentUrl }
                dispatcher.dispatch(
                    rawPayload = raw,
                    origin = verifiedOrigin,
                    documentUrl = docUrl,
                    isMainFrame = isMainFrame,
                ) { replyJson ->
                    if (!destroyed && !parkedForKeepAlive) {
                        runCatching { replyProxy.postMessage(replyJson) }
                    }
                }
            }
        val activeWebView = webView ?: return
        runCatching {
            WebViewCompat.addWebMessageListener(activeWebView, policy.portName, allowedOriginRules, listener)
            activeJsbPortName = policy.portName
            activeJsbOriginRules = allowedOriginRules
        }
    }

    private fun removeJsbBridge() {
        jsbDispatcher?.cancelInFlight("bridge_rebound")
        jsbDispatcher = null
        activeJsbOriginRules = emptySet()
        val port = activeJsbPortName ?: return
        activeJsbPortName = null
        val activeWebView = webView ?: return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            runCatching { WebViewCompat.removeWebMessageListener(activeWebView, port) }
        }
    }

    private fun resolveDesiredDownloadOrigin(cfg: WebContainerConfig = config): String? {
        val shouldInstall =
            cfg.allowScripts &&
                (events.onDownloadRequested != null ||
                    !cfg.keepAliveKey.isNullOrBlank() ||
                    cfg.navigationPolicy.lockedMainFrameOrigin != null)
        if (!shouldInstall) return null
        val candidate = parseWebContainerOrigin(cfg.url) ?: return null
        if (candidate.scheme != "http" && candidate.scheme != "https") return null
        val locked = cfg.navigationPolicy.lockedMainFrameOrigin
        if (locked != null && candidate != locked) return null
        return candidate.asOriginString()
    }

    private fun rebindDownloadBridge() {
        val originRule = resolveDesiredDownloadOrigin()
        if (originRule == null) {
            removeDownloadBridge()
            return
        }
        if (downloadBridgeOrigin == originRule) return
        removeDownloadBridge()
        if (
            !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) {
            return
        }
        val targetWebView = webView ?: return
        runCatching {
            val session =
                WebContainerAndroidShareSession(
                    defaultShareRoot = File(appCacheDir, shareConfig.stagingDirName),
                )
            val listener =
                WebViewCompat.WebMessageListener { view, message, sourceOrigin, isMainFrame, _ ->
                    if (view !== webView || message.type != WebMessageCompat.TYPE_STRING) {
                        return@WebMessageListener
                    }
                    val raw = runCatching { message.data }.getOrNull() ?: return@WebMessageListener
                    dispatchDownloadPortMessage(
                        session = session,
                        expectedOriginRule = originRule,
                        sourceOrigin = sourceOrigin.toString(),
                        isMainFrame = isMainFrame,
                        raw = raw,
                    )
                }
            WebViewCompat.addWebMessageListener(
                targetWebView,
                WEB_CONTAINER_DOWNLOAD_PORT_NAME,
                setOf(originRule),
                listener,
            )
            downloadBridgeOrigin = originRule
            shareSession = session
            shareSessionWebView = targetWebView
            downloadNameScriptHandler =
                WebViewCompat.addDocumentStartJavaScript(
                    targetWebView,
                    WEB_CONTAINER_DOWNLOAD_NAME_HOOK_SCRIPT + "\n" + buildWebContainerShareShimScript(),
                    setOf(originRule),
                )
        }.onFailure {
            removeDownloadBridge()
        }
    }

    internal fun dispatchDownloadPortMessage(
        session: WebContainerAndroidShareSession,
        expectedOriginRule: String,
        sourceOrigin: String,
        isMainFrame: Boolean,
        raw: String,
    ) {
        if (destroyed || parkedForKeepAlive || !isMainFrame || !config.allowScripts) return
        val normalizedSource = parseWebContainerOrigin(sourceOrigin)?.asOriginString()
        if (normalizedSource != expectedOriginRule) return
        if (webContainerIsShareMessage(raw)) {
            acceptShareMessage(session, raw)
            return
        }
        if (events.onDownloadRequested == null) return
        handleDownloadMessage(raw)
    }

    private fun removeDownloadBridge() {
        val activeWebView = webView
        if (downloadBridgeOrigin != null && activeWebView != null && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            runCatching { WebViewCompat.removeWebMessageListener(activeWebView, WEB_CONTAINER_DOWNLOAD_PORT_NAME) }
        }
        downloadBridgeOrigin = null
        runCatching { downloadNameScriptHandler?.remove() }
        downloadNameScriptHandler = null
        pendingBlobDownloads.clear()
        shareExpiryCheck?.let { mainHandler.removeCallbacks(it) }
        shareExpiryCheck = null
        val hadWork = shareWorkSubmitted
        shareWorkSubmitted = false
        val targetWebView = shareSessionWebView
        shareSessionWebView = null
        shareSession?.let { session ->
            shareSession = null
            if (hadWork) {
                runShareIo(session, targetWebView) { session.close() }
            } else {
                runCatching { shareExecutor.execute { runCatching { session.close() } } }
            }
        }
    }

    private fun acceptShareMessage(
        session: WebContainerAndroidShareSession,
        raw: String,
    ) {
        if (destroyed || parkedForKeepAlive || shareSession !== session) return
        val targetWebView = shareSessionWebView ?: webView
        val shareRoot = File(appCacheDir, shareConfig.stagingDirName)
        shareWorkSubmitted = true
        scheduleShareExpiry(session, targetWebView)
        runShareIo(session, targetWebView) { session.accept(raw, shareRoot) }
    }

    private fun abortPendingShares(reason: String) {
        shareExpiryCheck?.let { mainHandler.removeCallbacks(it) }
        shareExpiryCheck = null
        if (!shareWorkSubmitted) return
        shareWorkSubmitted = false
        val session = shareSession ?: return
        val targetWebView = shareSessionWebView ?: webView
        runShareIo(session, targetWebView) { session.abortPending(reason) }
    }

    private fun runShareIo(
        session: WebContainerAndroidShareSession,
        targetWebView: WebView?,
        rearmExpiry: Boolean = false,
        work: () -> List<WebContainerAndroidStagedShareSignal>?,
    ) {
        runCatching {
            shareExecutor.execute {
                val signals =
                    runCatching(work).getOrElse {
                        runCatching { session.abortPending("internal") }.getOrDefault(emptyList())
                    }
                if (!signals.isNullOrEmpty()) {
                    mainHandler.post { deliverShareSignals(session, targetWebView, signals) }
                }
                if (rearmExpiry && runCatching { session.hasPending() }.getOrDefault(false)) {
                    mainHandler.post {
                        if (!destroyed && !parkedForKeepAlive && shareSession === session && shareExpiryCheck == null) {
                            scheduleShareExpiry(session, targetWebView, WEB_CONTAINER_SHARE_EXPIRY_RECHECK_MS)
                        }
                    }
                }
            }
        }
    }

    private fun deliverShareSignals(
        session: WebContainerAndroidShareSession,
        targetWebView: WebView?,
        signals: List<WebContainerAndroidStagedShareSignal>,
    ) {
        val current =
            !destroyed &&
                !parkedForKeepAlive &&
                config.allowScripts &&
                shareSession === session &&
                targetWebView === webView
        signals.forEach { staged ->
            runCatching {
                when (val signal = staged.signal) {
                    is WebContainerShareSignal.Ack ->
                        if (current) targetWebView?.evaluateJavascript(buildWebContainerShareAckScript(signal.id), null)
                    is WebContainerShareSignal.Failed -> settleShare(targetWebView, signal.id, signal.errorName)
                    is WebContainerShareSignal.Ready ->
                        if (current) {
                            presentShare(targetWebView, signal.request, staged.folder)
                        } else {
                            discardShareFolder(staged.folder)
                            settleShare(targetWebView, signal.request.id, "AbortError")
                        }
                }
                Unit
            }
        }
    }

    private fun scheduleShareExpiry(
        session: WebContainerAndroidShareSession,
        targetWebView: WebView?,
        delayMs: Long = WEB_CONTAINER_SHARE_IDLE_TIMEOUT_MS + 1_000L,
    ) {
        shareExpiryCheck?.let { mainHandler.removeCallbacks(it) }
        val check =
            Runnable {
                shareExpiryCheck = null
                if (!destroyed && !parkedForKeepAlive && shareSession === session) {
                    runShareIo(session, targetWebView, rearmExpiry = true) { session.expire() }
                }
            }
        shareExpiryCheck = check
        mainHandler.postDelayed(check, delayMs)
    }

    private fun discardShareFolder(folder: File?) {
        if (folder == null) return
        runCatching { shareExecutor.execute { runCatching { folder.deleteRecursively() } } }
    }

    private fun presentShare(
        targetWebView: WebView?,
        request: WebContainerShareRequest,
        folder: File?,
    ) {
        val shareContext = targetWebView?.context ?: webView?.context ?: context
        val result = presentAndroidWebContainerShare(shareContext, request, folder, shareConfig)
        if (result.isSuccess) {
            settleShare(targetWebView, request.id, null)
        } else {
            discardShareFolder(folder)
            settleShare(targetWebView, request.id, "AbortError")
        }
    }

    private fun settleShare(
        targetWebView: WebView?,
        id: String,
        errorName: String?,
    ) {
        if (destroyed || !config.allowScripts || targetWebView == null || targetWebView !== webView) return
        targetWebView.evaluateJavascript(buildWebContainerShareSettleScript(id, errorName), null)
    }

    internal fun attachTestShareSession(
        session: WebContainerAndroidShareSession,
        originRule: String? = resolveDesiredDownloadOrigin(),
    ) {
        shareSession = session
        shareSessionWebView = webView
        downloadBridgeOrigin = originRule
    }

    private fun startPageDownload(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
    ) {
        val activeWebView = webView ?: return
        val report = events.onDownloadRequested ?: return
        val pageOrigin = parseWebContainerOrigin(currentUrl.ifBlank { loadedSrc })
        val liveOrigin = parseWebContainerOrigin(activeWebView.url.orEmpty())
        val locked = config.navigationPolicy.lockedMainFrameOrigin
        val trustedPage =
            pageOrigin != null &&
                liveOrigin != null &&
                liveOrigin == pageOrigin &&
                (locked == null || liveOrigin == locked)
        val lower = url.lowercase()
        when {
            lower.startsWith("blob:") || lower.startsWith("data:") -> {
                if (
                    !trustedPage ||
                    !config.allowScripts ||
                    downloadBridgeOrigin == null ||
                    liveOrigin.asOriginString() != downloadBridgeOrigin
                ) {
                    report(WebDownloadResult.Failed("no_port"))
                    return
                }
                val token = "d" + Random.nextLong().toULong().toString(16)
                if (pendingBlobDownloads.size >= 4) {
                    pendingBlobDownloads.remove(pendingBlobDownloads.keys.first())
                }
                pendingBlobDownloads[token] = WebContainerBlobDownloadAssembler(token, url)
                activeWebView.evaluateJavascript(buildWebContainerBlobReadScript(url, token), null)
            }
            (lower.startsWith("https:") || lower.startsWith("http:")) &&
                trustedPage && parseWebContainerOrigin(url) == liveOrigin -> {
                if (!config.allowScripts) {
                    report(WebDownloadResult.Url(url, null, contentDisposition, mimeType))
                    return
                }
                val urlLiteral = JsonPrimitive(url).toString()
                val queryScript =
                    "(function(){var n=window.__raftWcDownloadNames||window.__raftDownloadNames;return (n&&n[$urlLiteral])||'';})()"
                activeWebView.evaluateJavascript(queryScript) { value ->
                    if (destroyed) return@evaluateJavascript
                    val pageName =
                        value?.let { raw ->
                            runCatching {
                                (downloadJson.parseToJsonElement(raw) as? JsonPrimitive)
                                    ?.takeIf { it.isString }
                                    ?.contentOrNull
                                    ?.takeIf { it.isNotBlank() }
                            }.getOrNull()
                        }
                    events.onDownloadRequested?.invoke(
                        WebDownloadResult.Url(url, pageName, contentDisposition, mimeType),
                    )
                }
            }
            else -> notifyNavigationBlocked(url, "download_off_origin")
        }
    }

    private fun handleDownloadMessage(raw: String) {
        val root = runCatching { downloadJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return
        val token = (root["t"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return
        val assembler = pendingBlobDownloads[token] ?: return
        val result = assembler.accept(root) ?: return
        pendingBlobDownloads.remove(token)
        events.onDownloadRequested?.invoke(result)
    }

    private fun applyDesktopModeScale() {
        val activeWebView = webView ?: return
        if (destroyed) return
        if (!config.desktopViewportMode) {
            if (desktopModeScaleApplied) {
                activeWebView.setInitialScale(0)
                activeWebView.zoomOut()
                desktopModeScaleApplied = false
            }
            return
        }
        val viewWidthPx = activeWebView.width
        if (viewWidthPx <= 0) {
            if (!desktopModeScaleRetryScheduled) {
                desktopModeScaleRetryScheduled = true
                activeWebView.post {
                    desktopModeScaleRetryScheduled = false
                    applyDesktopModeScale()
                }
            }
            return
        }
        val density = resources.displayMetrics.density
        if (density <= 0f) return
        val widthDp = viewWidthPx / density
        val percent = ((widthDp * 100.0) / 1280.0).roundToInt().coerceIn(20, 100)
        activeWebView.setInitialScale(percent)
        desktopModeScaleApplied = true
    }

    private fun loadConfiguredUrl(overrideUrl: String?) {
        val activeWebView = webView ?: return
        val target = (overrideUrl ?: config.url).trim()
        if (isolatedProfileUnavailable) {
            currentLoading = false
            mainFrameLoadFailed = true
            notifyNavigationState(force = true)
            if (target.isNotEmpty()) events.onLoadFailure("isolated_profile_unavailable")
            return
        }
        if (target.isEmpty()) {
            loadedSrc = ""
            currentUrl = ""
            currentLoading = false
            activeWebView.loadUrl(ABOUT_BLANK_URL)
            notifyNavigationState(force = true)
            return
        }
        val decision =
            evaluateMainFrameNavigation(
                targetUrl = target,
                initialUrl = config.url,
                policy = config.navigationPolicy,
                method = "GET",
                requestCarriesScopedHeader = false,
                chainState = null,
            )
        when (decision) {
            is WebNavigationDecision.Block -> {
                currentLoading = false
                notifyNavigationBlocked(decision.url, decision.reason)
                notifyNavigationState(force = true)
                return
            }
            is WebNavigationDecision.InterceptedByHost -> {
                currentLoading = false
                notifyNavigationState(force = true)
                return
            }
            is WebNavigationDecision.ReissueWithHeader -> {
                loadedSrc = target
                committedDocumentUrl = ""
                advanceMainFrameNavigationEpoch()
                clearSpeculativeMainFrameLoading(stopLoadingState = false)
                clearHostCancellationState()
                val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
                chainState.startChain(
                    carriesHeader = true,
                    reissueBudget = budget,
                    starter = WebNavigationStarter.Launch,
                    initialHop = target,
                )
                emitInAppBrowserNavTelemetry(action = "launch", rawUrl = target, carriesHeader = true)
                resumeWebViewIfEligibleForLoad()
                activeWebView.loadUrl(target, mapOf(decision.headerName to decision.headerValue))
            }
            else -> {
                loadedSrc = target
                committedDocumentUrl = ""
                advanceMainFrameNavigationEpoch()
                clearSpeculativeMainFrameLoading(stopLoadingState = false)
                clearHostCancellationState()
                val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
                chainState.startChain(
                    carriesHeader = false,
                    reissueBudget = budget,
                    starter = WebNavigationStarter.Launch,
                    initialHop = target,
                )
                emitInAppBrowserNavTelemetry(action = "launch", rawUrl = target, carriesHeader = false)
                resumeWebViewIfEligibleForLoad()
                activeWebView.loadUrl(target)
            }
        }
    }

    private fun executeCommand(command: WebContainerCommand) {
        if (destroyed) {
            (command as? WebContainerCommand.CheckBeforeUnload)?.check?.settle(false)
            return
        }
        val activeWebView = webView
        if (activeWebView == null) {
            when (command) {
                WebContainerCommand.Reload -> {
                    if (webViewInitPendingOnForeground && isAttachedToWindow && lastWindowVisibility == View.VISIBLE) {
                        pendingWebViewInitLoadAfterInit = true
                        flushPendingWebViewInitRetryIfForeground()
                        return
                    }
                    if (isWebViewInitRetryScheduled) {
                        pendingWebViewInitLoadAfterInit = true
                        currentLoading = true
                        notifyNavigationState(force = true)
                        return
                    }
                    val targetRestoreUrl = pendingWebViewInitRestoreUrl
                    val targetControllerUrl = pendingWebViewInitControllerUrl
                    webViewInitRetryAttempt = 0
                    webViewInitFailureReason = null
                    mainFrameLoadFailed = false
                    currentLoading = (targetControllerUrl ?: targetRestoreUrl ?: config.url).trim().isNotEmpty()
                    tryCreateAndAttachWebView(
                        restoreUrl = targetRestoreUrl,
                        controllerLoadUrl = targetControllerUrl,
                        loadAfterInit = true,
                        configureFull = true,
                    )
                    syncWatchdogLifecycle()
                }
                WebContainerCommand.Stop -> {
                    cancelPendingWebViewInitRetry()
                    advanceMainFrameNavigationEpoch()
                    clearSpeculativeMainFrameLoading(stopLoadingState = false)
                    currentLoading = false
                    notifyNavigationState()
                }
                is WebContainerCommand.LoadUrl -> {
                    val target = command.url.trim()
                    if (target.isEmpty()) return
                    val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
                    val starter =
                        if (chainState.hasCommittedDocument) WebNavigationStarter.Page else WebNavigationStarter.Launch
                    chainState.startChain(
                        carriesHeader = false,
                        reissueBudget = budget,
                        starter = starter,
                        initialHop = target,
                    )
                    val preflightDecision =
                        evaluateMainFrameNavigation(
                            targetUrl = target,
                            initialUrl = config.url,
                            policy = config.navigationPolicy,
                            method = "GET",
                            chainState = chainState,
                            committedDocumentUrl = committedDocumentUrl,
                            catchesMainFrameNavigation = events.catchesMainFrameNavigation,
                            routesMainFrameNavigation = events.routesMainFrameNavigation,
                            routesMainFrameNavigationWithContext = events.routesMainFrameNavigationWithContext,
                        )
                    when (preflightDecision) {
                        is WebNavigationDecision.Block -> {
                            advanceMainFrameNavigationEpoch()
                            clearSpeculativeMainFrameLoading(stopLoadingState = false)
                            currentLoading = false
                            notifyNavigationBlocked(preflightDecision.url, preflightDecision.reason, isUserGesture = false)
                            notifyNavigationState(force = true)
                            return
                        }
                        is WebNavigationDecision.InterceptedByHost -> {
                            markHostCancelledNavigation(view = null, targetUrl = preflightDecision.url, stopLoading = false)
                            return
                        }
                        else -> Unit
                    }
                    if (webViewInitPendingOnForeground && isAttachedToWindow && lastWindowVisibility == View.VISIBLE) {
                        pendingWebViewInitRestoreUrl = null
                        pendingWebViewInitControllerUrl = target
                        pendingWebViewInitLoadAfterInit = true
                        currentUrl = target
                        flushPendingWebViewInitRetryIfForeground()
                        return
                    }
                    if (isWebViewInitRetryScheduled) {
                        pendingWebViewInitRestoreUrl = null
                        pendingWebViewInitControllerUrl = target
                        pendingWebViewInitLoadAfterInit = true
                        currentUrl = target
                        currentLoading = true
                        notifyNavigationState(force = true)
                        return
                    }
                    webViewInitRetryAttempt = 0
                    webViewInitFailureReason = null
                    mainFrameLoadFailed = false
                    currentUrl = target
                    currentLoading = true
                    tryCreateAndAttachWebView(
                        restoreUrl = null,
                        controllerLoadUrl = target,
                        loadAfterInit = true,
                        configureFull = true,
                    )
                    syncWatchdogLifecycle()
                }
                is WebContainerCommand.CheckBeforeUnload -> command.check.settle(false)
                else -> Unit
            }
            return
        }
        when (command) {
            WebContainerCommand.GoBack ->
                if (activeWebView.canGoBack()) {
                    hostCancelledLoadGeneration = -1
                    hostCancelledIntermediateUrl = ""
                    val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
                    chainState.startChain(carriesHeader = false, reissueBudget = budget, starter = WebNavigationStarter.BackForward)
                    emitInAppBrowserNavTelemetry(action = "cmd_go_back", rawUrl = currentUrl)
                    activeWebView.goBack()
                }
            WebContainerCommand.GoForward ->
                if (activeWebView.canGoForward()) {
                    hostCancelledLoadGeneration = -1
                    hostCancelledIntermediateUrl = ""
                    val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
                    chainState.startChain(carriesHeader = false, reissueBudget = budget, starter = WebNavigationStarter.BackForward)
                    emitInAppBrowserNavTelemetry(action = "cmd_go_forward", rawUrl = currentUrl)
                    activeWebView.goForward()
                }
            WebContainerCommand.Reload -> {
                hostCancelledLoadGeneration = -1
                hostCancelledIntermediateUrl = ""
                val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
                chainState.startChain(carriesHeader = false, reissueBudget = budget, starter = WebNavigationStarter.Reload)
                mainFrameLoadFailed = false
                emitInAppBrowserNavTelemetry(action = "cmd_reload", rawUrl = currentUrl)
                startSpeculativeMainFrameLoading()
                resumeWebViewIfEligibleForLoad()
                activeWebView.reload()
            }
            WebContainerCommand.Stop -> {
                activeWebView.stopLoading()
                advanceMainFrameNavigationEpoch()
                clearSpeculativeMainFrameLoading(stopLoadingState = false)
                currentLoading = false
                notifyNavigationState()
            }
            is WebContainerCommand.LoadUrl -> executeLiveLoadUrl(activeWebView, command.url)
            is WebContainerCommand.EvaluateJavaScript -> {
                if (!config.allowScripts || command.script.isBlank()) return
                if (command.script.length > config.maxRuntimeJavaScriptLength) return
                val activeUrl = activeWebView.url.orEmpty()
                val activeOrigin = parseWebContainerOrigin(activeUrl) ?: return
                val locked = config.navigationPolicy.lockedMainFrameOrigin
                if (locked != null && activeOrigin != locked) return
                val initialOrigin = parseWebContainerOrigin(config.url)
                if (initialOrigin != null && activeOrigin != initialOrigin) return
                if (!config.navigationPolicy.allowNavigation && !isSameDocumentIgnoringFragment(config.url.trim(), activeUrl)) return
                activeWebView.evaluateJavascript(command.script, null)
            }
            WebContainerCommand.ProbeContent -> probeDocumentContent(loadGeneration)
            is WebContainerCommand.CheckBeforeUnload -> checkBeforeUnload(command.check, loadGeneration)
            is WebContainerCommand.EmitJsbEvent -> {
                val script = jsbDispatcher?.buildEventDispatchScript(command.name, command.payload) ?: return
                if (config.allowScripts) {
                    activeWebView.evaluateJavascript(script, null)
                }
            }
        }
    }

    private fun executeLiveLoadUrl(
        activeWebView: WebView,
        rawUrl: String,
    ) {
        val target = rawUrl.trim()
        if (target.isEmpty()) return
        if (isolatedProfileUnavailable) {
            currentLoading = false
            mainFrameLoadFailed = true
            notifyNavigationState(force = true)
            events.onLoadFailure("isolated_profile_unavailable")
            return
        }
        clearHostCancellationState()
        mainFrameLoadFailed = false
        val budget = config.navigationPolicy.requestHeaderRule?.maxSameOriginReissues ?: 0
        val starter =
            if (chainState.hasCommittedDocument) WebNavigationStarter.Page else WebNavigationStarter.Launch
        chainState.startChain(
            carriesHeader = false,
            reissueBudget = budget,
            starter = starter,
            initialHop = target,
        )
        val decision =
            evaluateMainFrameNavigation(
                targetUrl = target,
                initialUrl = config.url,
                policy = config.navigationPolicy,
                method = "GET",
                chainState = chainState,
                committedDocumentUrl = committedDocumentUrl,
                catchesMainFrameNavigation = events.catchesMainFrameNavigation,
                routesMainFrameNavigation = events.routesMainFrameNavigation,
                routesMainFrameNavigationWithContext = events.routesMainFrameNavigationWithContext,
            )
        when (decision) {
            WebNavigationDecision.Allow -> {
                emitInAppBrowserNavTelemetry(action = "cmd_load_url", rawUrl = target)
                if (
                    !currentLoading &&
                    (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) &&
                    !isSameDocumentIgnoringFragment(currentUrl, target)
                ) {
                    startSpeculativeMainFrameLoading()
                }
                resumeWebViewIfEligibleForLoad()
                activeWebView.loadUrl(target)
            }
            is WebNavigationDecision.ReissueWithHeader -> {
                emitInAppBrowserNavTelemetry(action = "cmd_load_url", rawUrl = decision.url, carriesHeader = true)
                if (
                    !currentLoading &&
                    (decision.url.startsWith("http://", ignoreCase = true) || decision.url.startsWith("https://", ignoreCase = true)) &&
                    !isSameDocumentIgnoringFragment(currentUrl, decision.url)
                ) {
                    startSpeculativeMainFrameLoading()
                }
                resumeWebViewIfEligibleForLoad()
                activeWebView.loadUrl(decision.url, mapOf(decision.headerName to decision.headerValue))
            }
            is WebNavigationDecision.ReissueWithoutHeader -> {
                emitInAppBrowserNavTelemetry(action = "cmd_load_url", rawUrl = decision.url)
                if (
                    !currentLoading &&
                    (decision.url.startsWith("http://", ignoreCase = true) || decision.url.startsWith("https://", ignoreCase = true)) &&
                    !isSameDocumentIgnoringFragment(currentUrl, decision.url)
                ) {
                    startSpeculativeMainFrameLoading()
                }
                resumeWebViewIfEligibleForLoad()
                activeWebView.loadUrl(decision.url)
            }
            is WebNavigationDecision.Block -> {
                advanceMainFrameNavigationEpoch()
                if (speculativeLinkLoading) {
                    clearSpeculativeMainFrameLoading(stopLoadingState = true)
                } else {
                    currentLoading = false
                    notifyNavigationState(force = true)
                }
                notifyNavigationBlocked(decision.url, decision.reason, isUserGesture = false)
            }
            is WebNavigationDecision.InterceptedByHost ->
                markHostCancelledNavigation(view = activeWebView, targetUrl = decision.url, stopLoading = false)
        }
    }

    private fun cancelPendingSafeAreaColorProbes() {
        for (runnable in pendingSafeAreaColorProbes) {
            mainHandler.removeCallbacks(runnable)
        }
        pendingSafeAreaColorProbes.clear()
    }

    private fun resetSampledSafeAreaColors() {
        cancelPendingSafeAreaColorProbes()
        if (sampledSafeAreaColors != WebPageSafeAreaColors.Unspecified) {
            sampledSafeAreaColors = WebPageSafeAreaColors.Unspecified
            events.onPageSafeAreaColorsChanged(WebPageSafeAreaColors.Unspecified)
        }
    }

    private fun scheduleSafeAreaColorProbes(delaysMs: LongArray) {
        cancelPendingSafeAreaColorProbes()
        if (destroyed || parkedForKeepAlive || !config.allowScripts || !config.safeAreaPolicy.wantsAutoPageColors) {
            return
        }
        val expectedGen = loadGeneration
        for (delayMs in delaysMs) {
            var runnableRef: Runnable? = null
            val runnable =
                Runnable {
                    runnableRef?.let(pendingSafeAreaColorProbes::remove)
                    if (destroyed || parkedForKeepAlive || expectedGen != loadGeneration) return@Runnable
                    probeSafeAreaColors(expectedGen)
                }
            runnableRef = runnable
            pendingSafeAreaColorProbes += runnable
            mainHandler.postDelayed(runnable, delayMs)
        }
    }

    private fun probeSafeAreaColors(expectedGeneration: Int) {
        if (destroyed || parkedForKeepAlive || !config.allowScripts || !config.safeAreaPolicy.wantsAutoPageColors) {
            return
        }
        val activeView = webView ?: return
        runCatching {
            activeView.evaluateJavascript(WebContainerSafeAreaColorProbeScript) { raw ->
                if (destroyed || parkedForKeepAlive || expectedGeneration != loadGeneration || activeView !== webView) {
                    return@evaluateJavascript
                }
                val decoded = decodeWebContainerSafeAreaColorProbe(raw)
                if (decoded.isSpecified && decoded != sampledSafeAreaColors) {
                    sampledSafeAreaColors = decoded
                    events.onPageSafeAreaColorsChanged(decoded)
                }
            }
        }
    }

    private fun probeDocumentContent(expectedGeneration: Int) {
        val activeView = webView ?: return
        if (!config.allowScripts) {
            events.onContentProbe(null)
            val action =
                watchdog.onEvent(
                    WebContainerWatchdogEvent.DomProbeResult(expectedGeneration, null),
                    nowMs(),
                )
            handleWatchdogAction(action)
            return
        }
        activeView.evaluateJavascript(JsbBootstrapScripts.ContentVisibilityProbeScript) { raw ->
            if (destroyed || expectedGeneration != loadGeneration) return@evaluateJavascript
            val hasContent = JsbBootstrapScripts.decodeContentProbeResult(raw)
            events.onContentProbe(hasContent)
            val action =
                watchdog.onEvent(
                    WebContainerWatchdogEvent.DomProbeResult(expectedGeneration, hasContent),
                    nowMs(),
                )
            handleWatchdogAction(action)
        }
    }

    /**
     * Dispatches a standard `beforeunload` event in the current top-level document and reports
     * whether the page asks to confirm leaving. Always fails open (`false`) when unavailable,
     * navigating away, or throwing.
     */
    private fun checkBeforeUnload(
        check: WebBeforeUnloadCheck,
        expectedGeneration: Int,
    ) {
        val activeView = webView
        if (destroyed || parkedForKeepAlive || isolatedProfileUnavailable || !config.allowScripts || mainFrameLoadFailed || activeView == null) {
            check.settle(false)
            return
        }
        val dispatched =
            runCatching {
                activeView.evaluateJavascript(WEB_BEFORE_UNLOAD_CHECK_SCRIPT) { raw ->
                    if (destroyed || parkedForKeepAlive || expectedGeneration != loadGeneration || activeView !== webView) {
                        check.settle(false)
                    } else {
                        check.settle(decodeWebBeforeUnloadResult(raw))
                    }
                }
                true
            }.getOrDefault(false)
        if (!dispatched) {
            check.settle(false)
        }
    }

    private fun handleWatchdogAction(action: WebContainerWatchdogAction) {
        when (action) {
            WebContainerWatchdogAction.None -> Unit
            is WebContainerWatchdogAction.RequestDomProbe -> probeDocumentContent(action.generation)
            is WebContainerWatchdogAction.TriggerRecoveryReload -> Unit
            is WebContainerWatchdogAction.EmitTerminalError -> {
                runCatching {
                    telemetrySink?.onEvent(
                        WebContainerTelemetryEvent.WatchdogTerminalError(
                            surfaceId = config.surfaceId,
                            reason = action.reason,
                            engine = ANDROID_WEBVIEW_ENGINE,
                            requestedHosts = loadHostTrail.requestedHosts,
                            lastRequestedHost = loadHostTrail.lastHost,
                        ),
                    )
                }
                events.onWatchdogTerminalError(action.reason)
            }
        }
    }

    private fun markPagePainted() {
        if (pagePainted) return
        pagePainted = true
        webView?.setBackgroundColor(
            resolveWebContainerBackgroundArgb(
                backgroundArgb = config.backgroundArgb,
                painted = true,
                persistAfterPaint = config.persistBackgroundAfterPaint,
            ),
        )
    }

    private fun notifyNavigationBlocked(
        url: String,
        reason: String,
        isUserGesture: Boolean = false,
    ) {
        telemetrySink?.onEvent(
            WebContainerTelemetryEvent.NavigationBlocked(
                surfaceId = config.surfaceId,
                sanitizedUrl = sanitizeUrlForTelemetry(url),
                reason = reason,
            ),
        )
        events.onNavigationBlocked(url, reason)
        events.onNavigationBlockedWithGesture?.invoke(url, reason, isUserGesture)
    }

    private fun notifyNavigationState(force: Boolean = false) {
        navigationStateRelay.notify(
            force = force,
            isActive = { !destroyed },
            readState = {
                val activeWebView = webView
                WebNavigationState(
                    url = currentUrl,
                    title = currentTitle,
                    canGoBack = activeWebView?.canGoBack() == true,
                    canGoForward = activeWebView?.canGoForward() == true,
                    isLoading = currentLoading,
                    progress = currentProgress.coerceIn(0, 100),
                    loadGeneration = loadGeneration,
                    historyIndex = activeWebView?.copyBackForwardList()?.currentIndex ?: -1,
                )
            },
            deliver = { state -> events.onNavigationStateChange(state) },
        )
    }
}

private val ANDROID_SAFE_AREA_COLOR_COMMIT_DELAYS_MS: LongArray = longArrayOf(120L)
private val ANDROID_SAFE_AREA_COLOR_FINISH_DELAYS_MS: LongArray = longArrayOf(120L, 750L)
private val ANDROID_SAFE_AREA_COLOR_SPA_DELAYS_MS: LongArray = longArrayOf(150L, 600L)

internal actual val webContainerPlatformAppliesNativeAndroidInsets: Boolean = true

/**
 * Filters Android `WindowInsetsCompat` handed to Chromium `WebView.onApplyWindowInsets` according
 * to [mode] (`android_webview/docs/insets.md`).
 *
 * Host-handled inset types are explicitly zeroed via `Insets.NONE` instead of returning `CONSUMED`
 * so dynamic transitions clear any cached insets inside Chromium WebView.
 */
fun filterWebContainerAndroidInsets(
    insets: WindowInsetsCompat,
    mode: WebContainerAndroidInsetMode,
): WindowInsetsCompat {
    val builder = WindowInsetsCompat.Builder(insets)
    when (mode) {
        WebContainerAndroidInsetMode.HostHandled -> {
            val clearedMask =
                WindowInsetsCompat.Type.ime() or
                    WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            val clearedIgnoringVisibilityMask =
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            builder.setInsets(clearedMask, Insets.NONE)
            builder.setInsetsIgnoringVisibility(clearedIgnoringVisibilityMask, Insets.NONE)
            builder.setDisplayCutout(null)
        }
        WebContainerAndroidInsetMode.NativeImeHostNavBar -> {
            // Preserve ime() unconsumed for Chromium visualViewport resizing; host owns systemBars/cutout.
            val clearedMask =
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            builder.setInsets(clearedMask, Insets.NONE)
            builder.setInsetsIgnoringVisibility(clearedMask, Insets.NONE)
            builder.setDisplayCutout(null)
        }
        WebContainerAndroidInsetMode.NativeImeAndBottomSystemBars -> {
            // Host owns top status bar / header; preserve ime() and bottom/horizontal navigation & cutout.
            val topBarsMask =
                WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.captionBar()
            builder.setInsets(topBarsMask, Insets.NONE)
            builder.setInsetsIgnoringVisibility(topBarsMask, Insets.NONE)

            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            builder.setInsets(
                WindowInsetsCompat.Type.navigationBars(),
                Insets.of(nav.left, 0, nav.right, nav.bottom),
            )
            val navIgnoring = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars())
            builder.setInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.navigationBars(),
                Insets.of(navIgnoring.left, 0, navIgnoring.right, navIgnoring.bottom),
            )

            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            builder.setInsets(
                WindowInsetsCompat.Type.displayCutout(),
                Insets.of(cutout.left, 0, cutout.right, cutout.bottom),
            )
            val cutoutIgnoring = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout())
            builder.setInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.displayCutout(),
                Insets.of(cutoutIgnoring.left, 0, cutoutIgnoring.right, cutoutIgnoring.bottom),
            )
            if (cutout.left == 0 && cutout.right == 0 && cutout.bottom == 0) {
                builder.setDisplayCutout(null)
            }
        }
    }
    return builder.build()
}
