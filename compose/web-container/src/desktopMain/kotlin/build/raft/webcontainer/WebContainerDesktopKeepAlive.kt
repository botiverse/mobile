package build.raft.webcontainer

import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.pool.WebContainerKeepAlivePool
import build.raft.webcontainer.pool.WebContainerKeptSnapshot
import build.raft.webcontainer.pool.WebContainerPoolKey
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.pool.WebContainerTelemetrySink
import build.raft.webcontainer.pool.WebMemoryTrimLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Process-wide Desktop keep-alive pool for parked native WebView container hosts
 * (`MacOsNativeWebSession` / macOS `WKWebView`; Wry sessions report `supportsKeepAlive = false`
 * and continue creating/disposing per page).
 *
 * Guarantees:
 * - Strict `(keepAliveKey, isolationScope, isDarkTheme)` separation (never mixes light/dark or
 *   different accounts/servers/isolation scopes).
 * - Anti-zombie health checks on peek, take, park, and promote (drops failed loads, fatal process
 *   terminations, and sessions whose host window closed).
 * - Thread-safe across the AWT EDT and background logout/storage-cleanup coroutines.
 */
object WebContainerDesktopKeepAlive {
    private const val DEFAULT_MAX_ENTRIES: Int = 3
    private const val DEFAULT_TTL_MS: Long = 10 * 60_000L
    private const val DESKTOP_ENGINE_FALLBACK: String = "macos_wkwebview"

    private val lock = Any()
    private val prewarmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var poolTelemetrySink: WebContainerTelemetrySink? = null

    private var pool: WebContainerKeepAlivePool<DesktopWebContainerHostController> = createPool()

    private fun createPool(
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: () -> Long = ::webContainerMonotonicMillis,
    ): WebContainerKeepAlivePool<DesktopWebContainerHostController> =
        WebContainerKeepAlivePool(
            maxEntries = maxEntries,
            ttlMs = ttlMs,
            nowMs = nowMs,
            telemetrySink =
                WebContainerTelemetrySink { event ->
                    runCatching {
                        val attributed =
                            if (event is WebContainerTelemetryEvent.PoolEvent && event.engine == null) {
                                event.copy(engine = DESKTOP_ENGINE_FALLBACK)
                            } else {
                                event
                            }
                        poolTelemetrySink?.onEvent(attributed)
                    }
                },
        )

    /** Test-only hook to configure deterministic pool capacity, TTL, and clock. */
    internal fun resetForTest(
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        ttlMs: Long = DEFAULT_TTL_MS,
        nowMs: () -> Long = ::webContainerMonotonicMillis,
    ) {
        synchronized(lock) {
            pool.clearAll()
            poolTelemetrySink = null
            pool = createPool(maxEntries = maxEntries, ttlMs = ttlMs, nowMs = nowMs)
        }
    }

    internal val poolSizeForTest: Int
        get() = synchronized(lock) { pool.size }

    internal fun take(
        key: WebContainerPoolKey,
        events: WebContainerEvents,
        jsbRegistry: JsbRegistry,
        telemetrySink: WebContainerTelemetrySink?,
        scope: CoroutineScope,
        onReadyChanged: (Boolean) -> Unit,
        incomingConfig: WebContainerConfig,
        deferInitialEvents: Boolean = false,
    ): DesktopWebContainerHostController? {
        val host: DesktopWebContainerHostController
        val poolSizeAfter: Int
        synchronized(lock) {
            if (telemetrySink != null) poolTelemetrySink = telemetrySink
            host = pool.take(key, emitReusedEvent = false) ?: return null
            poolSizeAfter = pool.size
        }
        if (!host.isCompatibleForReuse(incomingConfig)) {
            host.destroy()
            return null
        }
        val willReload = host.willReloadForConfig(incomingConfig)
        runCatching {
            (telemetrySink ?: poolTelemetrySink)?.onEvent(
                WebContainerTelemetryEvent.PoolEvent(
                    action = "reused",
                    keepAliveKey = key.keepAliveKey,
                    poolSizeAfter = poolSizeAfter,
                    engine = host.activeEngineName,
                    reloaded = willReload,
                    surfaceId = incomingConfig.surfaceId,
                ),
            )
        }
        host.attachFromKeepAlive(
            nextEvents = events,
            nextRegistry = jsbRegistry,
            nextTelemetrySink = telemetrySink,
            nextScope = scope,
            nextOnReadyChanged = onReadyChanged,
            incomingConfig = incomingConfig,
            willReload = willReload,
            deferInitialEvents = deferInitialEvents,
        )
        return host
    }

    internal fun emitCreated(
        key: WebContainerPoolKey,
        surfaceId: String,
        engineName: String,
        telemetrySink: WebContainerTelemetrySink?,
    ) {
        val sizeNow =
            synchronized(lock) {
                if (telemetrySink != null) poolTelemetrySink = telemetrySink
                pool.size
            }
        runCatching {
            (telemetrySink ?: poolTelemetrySink)?.onEvent(
                WebContainerTelemetryEvent.PoolEvent(
                    action = "created",
                    keepAliveKey = key.keepAliveKey,
                    poolSizeAfter = sizeNow,
                    engine = engineName,
                    reloaded = true,
                    surfaceId = surfaceId,
                ),
            )
        }
    }

    internal fun park(
        host: DesktopWebContainerHostController,
        telemetrySink: WebContainerTelemetrySink? = null,
    ): Boolean {
        val key = host.currentPoolKey() ?: return false
        if (!host.isHealthy()) return false
        host.ensureTelemetrySink(telemetrySink)
        host.detachForKeepAlive()
        return synchronized(lock) {
            if (telemetrySink != null) poolTelemetrySink = telemetrySink
            pool.park(key, host)
        }
    }

    /**
     * Pre-warms a hidden native desktop WebView for [config] and parks it immediately under its
     * [WebContainerConfig.keepAliveKey] so a subsequent foreground open promotes and reuses it
     * without paying WebKit or web-app cold boot cost. Returns `true` when a new prewarm started.
     */
    fun prewarm(
        config: WebContainerConfig,
        engine: DesktopWebEngine,
        jsbRegistry: JsbRegistry = JsbRegistry.Empty,
        telemetrySink: WebContainerTelemetrySink? = null,
        scope: CoroutineScope = prewarmScope,
    ): Boolean {
        val trimmedKey = config.keepAliveKey?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val key = WebContainerPoolKey(trimmedKey, config.isolationScope, config.isDarkTheme)
        synchronized(lock) {
            if (telemetrySink != null) poolTelemetrySink = telemetrySink
            if (pool.peek(key) != null) return false
        }
        val prewarmConfig = config.copy(keepAliveKey = trimmedKey, coverActive = true)
        val host =
            DesktopWebContainerHostController(
                config = prewarmConfig,
                engine = engine,
                events = WebContainerEvents(),
                jsbRegistry = jsbRegistry,
                scope = scope,
                telemetrySink = telemetrySink,
                onParkedUnhealthy = { unhealthy -> dropIfSame(unhealthy) },
            )
        if (!host.isHealthy()) {
            host.dispose()
            return false
        }
        host.start()
        if (!host.isHealthy()) {
            host.dispose()
            return false
        }
        host.detachForKeepAlive()
        return synchronized(lock) {
            if (pool.peek(key) != null) {
                host.dispose()
                false
            } else {
                pool.park(key, host)
            }
        }
    }

    internal fun dropIfSame(host: DesktopWebContainerHostController): Boolean =
        synchronized(lock) { pool.dropIfSame(host) }

    /** Returns a read-only snapshot of the healthy parked document matching the given pool key. */
    fun keptDocument(
        keepAliveKey: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Ephemeral,
        isDarkTheme: Boolean = false,
    ): WebContainerKeptSnapshot? {
        val trimmedKey = keepAliveKey.trim()
        if (trimmedKey.isEmpty()) return null
        val key = WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme)
        return synchronized(lock) { pool.peek(key)?.keptSnapshot() }
    }

    /** Evaluates [script] in the top-level document of a healthy parked container matching [expectedOrigin]. */
    fun evaluateInKept(
        keepAliveKey: String,
        expectedOrigin: WebContainerOrigin,
        script: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Ephemeral,
        isDarkTheme: Boolean = false,
    ): Boolean {
        val trimmedKey = keepAliveKey.trim()
        if (trimmedKey.isEmpty()) return false
        val key = WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme)
        val host = synchronized(lock) { pool.peek(key) } ?: return false
        return host.evaluateInTopDocument(expectedOrigin, script)
    }

    /** Removes and destroys any parked container matching [keepAliveKey] across light and dark modes. */
    fun dropAllThemes(
        keepAliveKey: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Ephemeral,
    ): Int {
        val trimmedKey = keepAliveKey.trim()
        if (trimmedKey.isEmpty()) return 0
        return synchronized(lock) {
            var dropped = 0
            if (pool.drop(WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme = false))) dropped += 1
            if (pool.drop(WebContainerPoolKey(trimmedKey, isolationScope, isDarkTheme = true))) dropped += 1
            dropped
        }
    }

    /** Returns `true` when any healthy parked container matches [prefix], [isolationScope], and [isDarkTheme]. */
    fun hasAnyWithPrefix(
        prefix: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Ephemeral,
        isDarkTheme: Boolean = false,
    ): Boolean {
        val trimmed = prefix.trim()
        if (trimmed.isEmpty()) return false
        return synchronized(lock) {
            pool.hasAnyMatching { key ->
                key.isolationScope == isolationScope &&
                    key.isDarkTheme == isDarkTheme &&
                    key.keepAliveKey.startsWith(trimmed)
            }
        }
    }

    /**
     * When the keep-alive pool is full, evicts the least-recently parked container whose key starts
     * with [prefix] under [isolationScope] and [isDarkTheme]. Returns the evicted key, or `null`.
     */
    fun evictEldestWithPrefixIfFull(
        prefix: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Ephemeral,
        isDarkTheme: Boolean = false,
    ): String? {
        val trimmed = prefix.trim()
        if (trimmed.isEmpty()) return null
        return synchronized(lock) {
            pool.evictEldestMatchingIfFull { key ->
                key.isolationScope == isolationScope &&
                    key.isDarkTheme == isDarkTheme &&
                    key.keepAliveKey.startsWith(trimmed)
            }?.keepAliveKey
        }
    }

    /** Atomically re-keys a healthy parked container from [fromKey] to [toKey]. */
    fun promote(
        fromKey: String,
        toKey: String,
        isolationScope: WebIsolationScope = WebIsolationScope.Ephemeral,
        isDarkTheme: Boolean = false,
    ): Boolean {
        val trimmedFrom = fromKey.trim()
        val trimmedTo = toKey.trim()
        if (trimmedFrom.isEmpty() || trimmedTo.isEmpty()) return false
        val src = WebContainerPoolKey(trimmedFrom, isolationScope, isDarkTheme)
        val dst = WebContainerPoolKey(trimmedTo, isolationScope, isDarkTheme)
        return synchronized(lock) {
            val promoted = pool.promote(src, dst) ?: return@synchronized false
            promoted.updateKeepAliveKey(trimmedTo)
            true
        }
    }

    /** Evicts and destroys any pooled hosts matching [keepAliveKey] across themes and scopes. */
    fun evictKey(keepAliveKey: String): Int {
        val clean = keepAliveKey.trim()
        if (clean.isEmpty()) return 0
        return synchronized(lock) { pool.evictKey(clean) }
    }

    /** Evicts and destroys all pooled instances bound to [scope]. */
    fun evictScope(scope: WebIsolationScope): Int = synchronized(lock) { pool.evictScope(scope) }

    /** Evicts pooled views under memory pressure. */
    fun onMemoryPressure(level: WebMemoryTrimLevel): Int = synchronized(lock) { pool.onMemoryPressure(level) }

    /** Destroys all pooled views immediately. */
    fun clearAll(): Int =
        synchronized(lock) {
            val cleared = pool.clearAll()
            poolTelemetrySink = null
            cleared
        }
}
