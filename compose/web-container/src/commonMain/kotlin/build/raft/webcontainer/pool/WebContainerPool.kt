package build.raft.webcontainer.pool

import build.raft.webcontainer.WebIsolationScope
import build.raft.webcontainer.sanitizeUrlForTelemetryFirstSegment
import build.raft.webcontainer.resource.WebResourceSource
import build.raft.webcontainer.webContainerMonotonicMillis

/** Memory pressure severity used to trim pooled/kept-alive WebView instances. */
enum class WebMemoryTrimLevel {
    MODERATE,
    CRITICAL,
}

/** Key matching a pooled container by caller key, isolation boundary, and color-scheme mode. */
data class WebContainerPoolKey(
    val keepAliveKey: String,
    val isolationScope: WebIsolationScope,
    val isDarkTheme: Boolean,
) {
    init {
        require(keepAliveKey.isNotBlank()) { "keepAliveKey must not be blank." }
    }
}

/** Read-only snapshot of a parked keep-alive container's active document state. */
data class WebContainerKeptSnapshot(
    val configuredUrl: String,
    val currentUrl: String,
    val loaded: Boolean,
)

/** Platform container instance that can be parked in [WebContainerKeepAlivePool]. */
interface WebPooledContainer {
    val isolationScope: WebIsolationScope
    val isDarkTheme: Boolean

    /** Anti-zombie health probe checked before vending a pooled instance. */
    fun isHealthy(): Boolean

    /**
     * Whether this pooled container still has a main-frame load in flight (not yet finished).
     * Used on single-renderer platforms (Android) so an actively loading background prewarm
     * yields immediately when a foreground WebView opens instead of starving it.
     */
    fun isLoadInFlight(): Boolean = false

    /** Permanently tears down the underlying platform WebView and releases resources. */
    fun destroy()
}

/**
 * LRU + TTL keep-alive pool for platform WebView instances.
 *
 * Guarantees:
 * - Never vends an expired or unhealthy (zombie / crashed / load-failed) instance.
 * - Matches strictly on `(keepAliveKey, isolationScope, isDarkTheme)`.
 * - Supports targeted [evictScope] so platform profile deletion never collides with idle views.
 */
class WebContainerKeepAlivePool<T : WebPooledContainer>(
    private val maxEntries: Int = 3,
    private val ttlMs: Long = 10 * 60_000L,
    private val nowMs: () -> Long = ::webContainerMonotonicMillis,
    private val telemetrySink: WebContainerTelemetrySink? = null,
    private val destroyExpired: (T) -> Unit = { it.destroy() },
) {
    init {
        require(maxEntries >= 0) { "maxEntries must be >= 0." }
        require(ttlMs > 0L) { "ttlMs must be > 0." }
    }

    private data class Entry<T : WebPooledContainer>(
        val key: WebContainerPoolKey,
        val container: T,
        val parkedAtMs: Long,
    )

    private val entries = LinkedHashMap<WebContainerPoolKey, Entry<T>>()

    val size: Int
        get() = entries.size

    /**
     * Parks [container] under [key]. Returns `true` if parked, or `false` if rejected (destroyed
     * immediately) due to unhealthy state, key mismatch, or zero capacity.
     */
    fun park(
        key: WebContainerPoolKey,
        container: T,
    ): Boolean {
        val now = nowMs()
        pruneExpired(now)
        if (
            maxEntries == 0 ||
            !container.isHealthy() ||
            container.isolationScope != key.isolationScope ||
            container.isDarkTheme != key.isDarkTheme
        ) {
            container.destroy()
            emitPoolEvent("park_rejected", key.keepAliveKey)
            return false
        }
        entries.remove(key)?.let { replaced ->
            replaced.container.destroy()
            emitPoolEvent("evict_replaced", key.keepAliveKey)
        }
        while (entries.size >= maxEntries) {
            val eldestKey = entries.keys.firstOrNull() ?: break
            entries.remove(eldestKey)?.let { evicted ->
                evicted.container.destroy()
                emitPoolEvent("evict_lru", eldestKey.keepAliveKey)
            }
        }
        entries[key] = Entry(key = key, container = container, parkedAtMs = now)
        emitPoolEvent("parked", key.keepAliveKey)
        return true
    }

    /** Inspects a healthy parked container matching [key] without removing it from the pool. */
    fun peek(key: WebContainerPoolKey): T? {
        val now = nowMs()
        pruneExpired(now)
        val entry = entries[key] ?: return null
        if (!entry.container.isHealthy()) {
            entries.remove(key)
            entry.container.destroy()
            emitPoolEvent("evict_unhealthy_on_peek", key.keepAliveKey)
            return null
        }
        return entry.container
    }

    /** Takes a live, healthy container matching [key], or `null` if absent, expired, or unhealthy. */
    fun take(
        key: WebContainerPoolKey,
        emitReusedEvent: Boolean = true,
    ): T? {
        val now = nowMs()
        pruneExpired(now)
        val entry = entries.remove(key) ?: return null
        if (!entry.container.isHealthy()) {
            entry.container.destroy()
            emitPoolEvent("evict_unhealthy_on_take", key.keepAliveKey)
            return null
        }
        if (emitReusedEvent) {
            emitPoolEvent("reused", key.keepAliveKey)
        }
        return entry.container
    }

    /** Removes and destroys the entry matching [key], if present. Returns `true` if removed. */
    fun drop(key: WebContainerPoolKey): Boolean {
        val removed = entries.remove(key) ?: return false
        removed.container.destroy()
        emitPoolEvent("dropped", key.keepAliveKey)
        return true
    }

    /**
     * Evicts and destroys every entry whose `keepAliveKey` equals [prefix] or starts with
     * `"$prefix|"`. Returns the number destroyed.
     */
    fun evictByKeyPrefix(prefix: String): Int {
        if (prefix.isBlank()) return 0
        val boundaryPrefix = "$prefix|"
        val matchingKeys =
            entries.keys.filter { key ->
                key.keepAliveKey == prefix || key.keepAliveKey.startsWith(boundaryPrefix)
            }
        for (key in matchingKeys) {
            entries.remove(key)?.let { removed ->
                removed.container.destroy()
                emitPoolEvent("evict_prefix", key.keepAliveKey)
            }
        }
        return matchingKeys.size
    }

    /**
     * Returns `true` when at least one non-expired, healthy parked entry matches [predicate].
     * Unhealthy matching entries encountered are evicted immediately.
     */
    fun hasAnyMatching(predicate: (WebContainerPoolKey) -> Boolean): Boolean {
        val now = nowMs()
        pruneExpired(now)
        val candidates = entries.entries.filter { (key, _) -> predicate(key) }.map { it.key }
        for (key in candidates) {
            val entry = entries[key] ?: continue
            if (!entry.container.isHealthy()) {
                entries.remove(key)
                entry.container.destroy()
                emitPoolEvent("evict_unhealthy_on_peek", key.keepAliveKey)
            } else {
                return true
            }
        }
        return false
    }

    /**
     * Makes room for one more parked entry: when the pool is full (after dropping expired
     * entries), evicts and destroys the least-recently parked entry whose key matches
     * [predicate]. Only parked entries are candidates: a container taken out for a page on screen
     * is not in the pool. Returns the evicted key, or `null` when the pool was not full or no
     * entry matched (then [park] evicts the overall eldest as usual).
     */
    fun evictEldestMatchingIfFull(predicate: (WebContainerPoolKey) -> Boolean): WebContainerPoolKey? {
        pruneExpired(nowMs())
        if (maxEntries == 0 || entries.size < maxEntries) return null
        val eldestKey = entries.keys.firstOrNull(predicate) ?: return null
        entries.remove(eldestKey)?.let { evicted ->
            evicted.container.destroy()
            emitPoolEvent("evict_lru_for_prewarm", eldestKey.keepAliveKey)
        }
        return eldestKey
    }

    /**
     * Atomically re-keys a healthy, non-expired parked entry from [fromKey] to [toKey] without
     * destroying its underlying WebView (e.g. promoting a shared prewarm slot to a concrete
     * per-artifact slot). Requires matching isolation scope and theme. Returns the promoted
     * container, or `null` if [fromKey] was absent, expired, unhealthy, or incompatible.
     */
    fun promote(
        fromKey: WebContainerPoolKey,
        toKey: WebContainerPoolKey,
    ): T? {
        if (fromKey.isolationScope != toKey.isolationScope || fromKey.isDarkTheme != toKey.isDarkTheme) {
            return null
        }
        if (fromKey == toKey) return peek(fromKey)
        val now = nowMs()
        pruneExpired(now)
        val entry = entries.remove(fromKey) ?: return null
        if (!entry.container.isHealthy()) {
            entry.container.destroy()
            emitPoolEvent("evict_unhealthy_on_take", fromKey.keepAliveKey)
            return null
        }
        entries.remove(toKey)?.let { replaced ->
            replaced.container.destroy()
            emitPoolEvent("evict_replaced", toKey.keepAliveKey)
        }
        entries[toKey] = entry.copy(key = toKey)
        emitPoolEvent("promoted", toKey.keepAliveKey)
        return entry.container
    }

    /** Removes and destroys the entry if it holds the exact [container] instance. */
    fun dropIfSame(container: T): Boolean {
        val targetKey = entries.entries.firstOrNull { it.value.container === container }?.key ?: return false
        entries.remove(targetKey)?.let { removed ->
            removed.container.destroy()
            emitPoolEvent("dropped", targetKey.keepAliveKey)
        }
        return true
    }

    /** Removes the entry holding the exact [container] instance without calling [WebPooledContainer.destroy]. */
    fun detachIfSame(container: T): Boolean {
        val targetKey = entries.entries.firstOrNull { it.value.container === container }?.key ?: return false
        entries.remove(targetKey) ?: return false
        emitPoolEvent("dropped", targetKey.keepAliveKey)
        return true
    }

    /**
     * Evicts and destroys any parked containers whose main-frame load is still in flight
     * (except [exceptKey] when the foreground caller is adopting that exact entry). Already
     * finished containers stay parked so warm-hit reuse is preserved. Returns count aborted.
     */
    fun abortInFlightLoads(exceptKey: WebContainerPoolKey? = null): Int {
        val inFlightKeys =
            entries.entries
                .filter { (key, entry) -> key != exceptKey && entry.container.isLoadInFlight() }
                .map { it.key }
        for (key in inFlightKeys) {
            entries.remove(key)?.let { removed ->
                removed.container.destroy()
                emitPoolEvent("aborted_for_foreground", key.keepAliveKey)
            }
        }
        return inFlightKeys.size
    }

    /** Evicts and destroys all pooled instances whose [WebContainerPoolKey.keepAliveKey] matches [keepAliveKey]. */
    fun evictKey(keepAliveKey: String): Int {
        val clean = keepAliveKey.trim()
        if (clean.isEmpty()) return 0
        val matchingKeys = entries.keys.filter { it.keepAliveKey == clean }
        for (key in matchingKeys) {
            entries.remove(key)?.let { removed ->
                removed.container.destroy()
                emitPoolEvent("evict_key", key.keepAliveKey)
            }
        }
        return matchingKeys.size
    }

    /** Evicts and destroys all pooled instances bound to [scope]. Returns the number destroyed. */
    fun evictScope(scope: WebIsolationScope): Int {
        val matchingKeys = entries.keys.filter { it.isolationScope == scope }
        for (key in matchingKeys) {
            entries.remove(key)?.let { removed ->
                removed.container.destroy()
                emitPoolEvent("evict_scope", key.keepAliveKey)
            }
        }
        return matchingKeys.size
    }

    /** Responds to OS memory pressure by evicting expired/oldest entries (or all on [WebMemoryTrimLevel.CRITICAL]). */
    fun onMemoryPressure(level: WebMemoryTrimLevel): Int {
        val now = nowMs()
        var evicted = pruneExpired(now)
        when (level) {
            WebMemoryTrimLevel.CRITICAL -> {
                evicted += clearAll()
            }
            WebMemoryTrimLevel.MODERATE -> {
                val targetRemaining = entries.size / 2
                while (entries.size > targetRemaining) {
                    val eldestKey = entries.keys.firstOrNull() ?: break
                    entries.remove(eldestKey)?.let { removed ->
                        removed.container.destroy()
                        evicted += 1
                        emitPoolEvent("evict_memory_moderate", eldestKey.keepAliveKey)
                    }
                }
            }
        }
        return evicted
    }

    /** Evicts and destroys every pooled instance. Returns count destroyed. */
    fun clearAll(): Int {
        val all = entries.values.toList()
        entries.clear()
        for (entry in all) {
            entry.container.destroy()
            emitPoolEvent("evict_clear_all", entry.key.keepAliveKey)
        }
        return all.size
    }

    private fun pruneExpired(now: Long): Int {
        val expiredKeys = entries.entries.filter { now - it.value.parkedAtMs >= ttlMs }.map { it.key }
        for (key in expiredKeys) {
            entries.remove(key)?.let { removed ->
                destroyExpired(removed.container)
                emitPoolEvent("evict_ttl", key.keepAliveKey)
            }
        }
        return expiredKeys.size
    }

    private fun emitPoolEvent(action: String, key: String) {
        runCatching {
            telemetrySink?.onEvent(
                WebContainerTelemetryEvent.PoolEvent(
                    action = action,
                    keepAliveKey = key,
                    poolSizeAfter = entries.size,
                ),
            )
        }
    }
}

/** Result of requesting data-store / profile deletion for an isolation scope. */
enum class WebIsolationClearResult {
    CLEARED,
    DEFERRED_ACTIVE_INSTANCES,
    FAILED,
}

/**
 * Coordinates isolation-scope teardown across pooled and active foreground WebViews.
 *
 * Android `ProfileStore.deleteProfile(name)` fails if ANY live `WebView` (including idle pooled
 * instances) is still bound to that profile. This manager enforces the contract:
 * 1. Evict & destroy all pooled instances bound to `scope` first.
 * 2. If foreground active instances remain (`activeCount(scope) > 0`), defer platform deletion until
 *    the final active instance unregisters.
 * 3. Otherwise invoke platform deletion immediately.
 */
class WebIsolationScopeManager(
    private val telemetrySink: WebContainerTelemetrySink? = null,
) {
    private val activeCounts = LinkedHashMap<WebIsolationScope, Int>()
    private val deferredDeletions = LinkedHashMap<WebIsolationScope, Pair<(WebIsolationScope) -> Int, (WebIsolationScope) -> Boolean>>()

    fun activeCount(scope: WebIsolationScope): Int = activeCounts[scope] ?: 0

    fun hasPendingDeletion(scope: WebIsolationScope): Boolean = scope in deferredDeletions

    fun registerActive(scope: WebIsolationScope) {
        activeCounts[scope] = (activeCounts[scope] ?: 0) + 1
    }

    /**
     * Unregisters one active foreground instance. If count reaches 0 and a deferred deletion was
     * queued for [scope], runs pool eviction followed by platform deletion automatically.
     */
    fun unregisterActive(scope: WebIsolationScope): WebIsolationClearResult? {
        val current = activeCounts[scope] ?: 0
        val next = (current - 1).coerceAtLeast(0)
        if (next == 0) {
            activeCounts.remove(scope)
        } else {
            activeCounts[scope] = next
            return null
        }
        val deferred = deferredDeletions.remove(scope) ?: return null
        val evicted = deferred.first(scope)
        val deleted = runCatching { deferred.second(scope) }.getOrDefault(false)
        val result = if (deleted) WebIsolationClearResult.CLEARED else WebIsolationClearResult.FAILED
        telemetrySink?.onEvent(
            WebContainerTelemetryEvent.IsolationScopeCleared(
                scope = scope,
                evictedPooledCount = evicted,
                result = result,
            ),
        )
        return result
    }

    fun clearIsolationScope(
        scope: WebIsolationScope,
        evictPooled: (WebIsolationScope) -> Int,
        deletePlatformStore: (WebIsolationScope) -> Boolean,
    ): WebIsolationClearResult {
        val evicted = evictPooled(scope)
        if (activeCount(scope) > 0) {
            deferredDeletions[scope] = evictPooled to deletePlatformStore
            telemetrySink?.onEvent(
                WebContainerTelemetryEvent.IsolationScopeCleared(
                    scope = scope,
                    evictedPooledCount = evicted,
                    result = WebIsolationClearResult.DEFERRED_ACTIVE_INSTANCES,
                ),
            )
            return WebIsolationClearResult.DEFERRED_ACTIVE_INSTANCES
        }
        deferredDeletions.remove(scope)
        val deleted = runCatching { deletePlatformStore(scope) }.getOrDefault(false)
        val result = if (deleted) WebIsolationClearResult.CLEARED else WebIsolationClearResult.FAILED
        telemetrySink?.onEvent(
            WebContainerTelemetryEvent.IsolationScopeCleared(
                scope = scope,
                evictedPooledCount = evicted,
                result = result,
            ),
        )
        return result
    }
}

/** Structured container observability events (never contain raw query tokens or user PII). */
sealed interface WebContainerTelemetryEvent {
    data class StartupCompleted(
        val elapsedMs: Long,
        val engine: String? = null,
    ) : WebContainerTelemetryEvent

    data class StartupFailed(
        val reason: String,
        val engine: String? = null,
    ) : WebContainerTelemetryEvent

    data class NavigationBlocked(
        val surfaceId: String,
        val sanitizedUrl: String,
        val reason: String,
    ) : WebContainerTelemetryEvent

    data class RenderProcessGone(
        val surfaceId: String,
        val didCrash: Boolean,
        val recovered: Boolean,
        val attempt: Int,
        val rendererPriorityAtExit: Int? = null,
        val parked: Boolean = false,
        val engine: String? = null,
    ) : WebContainerTelemetryEvent

    data class WatchdogTerminalError(
        val surfaceId: String,
        val reason: String,
        val engine: String? = null,
        /**
         * Hosts the page requested resources from during the load, in first-request order
         * ([WebContainerLoadHostTrail]; [webContainerLogsMainFrameNavigations] surfaces on Android
         * only): a stylesheet host that never answered (fonts.googleapis.com from mainland China)
         * shows up here when the page stays blank.
         */
        val requestedHosts: List<String> = emptyList(),
        /** The host of the last resource request the page started, or null. */
        val lastRequestedHost: String? = null,
    ) : WebContainerTelemetryEvent

    data class JsbCallCompleted(
        val surfaceId: String,
        val method: String,
        val success: Boolean,
        val errorCode: String?,
        val durationMs: Long,
    ) : WebContainerTelemetryEvent

    data class ResourceIntercepted(
        val surfaceId: String,
        val sanitizedUrl: String,
        val hit: Boolean,
        val source: WebResourceSource?,
        val fallbackReason: String?,
    ) : WebContainerTelemetryEvent

    data class PoolEvent(
        val action: String,
        val keepAliveKey: String,
        val poolSizeAfter: Int,
        val engine: String? = null,
        val reloaded: Boolean? = null,
        val surfaceId: String? = null,
    ) : WebContainerTelemetryEvent

    data class IsolationScopeCleared(
        val scope: WebIsolationScope,
        val evictedPooledCount: Int,
        val result: WebIsolationClearResult,
    ) : WebContainerTelemetryEvent

    data class MediaCapturePermission(
        val surfaceId: String,
        val kind: String,
        val grantedPrompt: Boolean,
        val reason: String?,
        val missingKeys: List<String>,
        val origin: String,
        val isMainFrame: Boolean,
    ) : WebContainerTelemetryEvent

    /**
     * Sanitized main-frame navigation breadcrumb (`scheme://host[:port]/path`, never query or
     * fragment) for diagnosing in-app browser redirect, POST, and host-interception lifecycles.
     */
    data class MainFrameNavigation(
        val surfaceId: String,
        val action: String,
        val sanitizedUrl: String,
        val method: String = "GET",
        val isRedirect: Boolean = false,
        val carriesHeader: Boolean = false,
    ) : WebContainerTelemetryEvent

    /**
     * One of the page's first [WEB_CONTAINER_CONSOLE_ERROR_LOG_LIMIT] console errors of a load, on
     * [webContainerLogsConsoleErrors] surfaces only: [message] on one line, cut to
     * [WEB_CONTAINER_CONSOLE_ERROR_MESSAGE_CHARS]; [sanitizedSource] is the script URL without query or fragment.
     */
    data class ConsoleError(
        val surfaceId: String,
        val message: String,
        val sanitizedSource: String,
        val line: Int,
    ) : WebContainerTelemetryEvent
}

/**
 * The distinct hosts (never paths or queries) one main-frame load requested resources from, in
 * first-request order, at most [WEB_CONTAINER_LOAD_HOST_TRAIL_LIMIT], plus the last one requested.
 * Fed from the engine's resource-load callback; [reset] at each main-frame load start.
 */
class WebContainerLoadHostTrail {
    private val hosts = LinkedHashSet<String>()

    var lastHost: String? = null
        private set

    val requestedHosts: List<String> get() = hosts.toList()

    fun record(url: String) {
        val host = parseWebContainerOriginHost(url) ?: return
        lastHost = host
        if (host !in hosts && hosts.size < WEB_CONTAINER_LOAD_HOST_TRAIL_LIMIT) hosts += host
    }

    fun reset() {
        hosts.clear()
        lastHost = null
    }
}

/** Hosts kept by [WebContainerLoadHostTrail] per load. */
const val WEB_CONTAINER_LOAD_HOST_TRAIL_LIMIT: Int = 8

private fun parseWebContainerOriginHost(url: String): String? =
    build.raft.webcontainer.parseWebContainerOrigin(url)?.host?.takeIf { it.isNotBlank() }

/** Console errors per main-frame load reported as [WebContainerTelemetryEvent.ConsoleError]. */
const val WEB_CONTAINER_CONSOLE_ERROR_LOG_LIMIT: Int = 5

/** Characters of a console error's message kept in [WebContainerTelemetryEvent.ConsoleError]. */
const val WEB_CONTAINER_CONSOLE_ERROR_MESSAGE_CHARS: Int = 160

/**
 * Surfaces whose main-frame navigations ([WebContainerTelemetryEvent.MainFrameNavigation]) reach the
 * diagnostics log: the in-app browser and the top-level App tab (`mobile_app_tab`), which load pages
 * Raft does not own and would otherwise leave no trace of what was loaded.
 */
fun webContainerLogsMainFrameNavigations(surfaceId: String): Boolean =
    surfaceId.startsWith("in_app_browser") || surfaceId == "mobile_app_tab"

/**
 * Surfaces whose page console errors ([WebContainerTelemetryEvent.ConsoleError]) reach the
 * diagnostics log: the top-level App tab (`mobile_app_tab`), where a third-party app whose script
 * fails on an older WebView would otherwise just stay blank.
 */
fun webContainerLogsConsoleErrors(surfaceId: String): Boolean = surfaceId == "mobile_app_tab"

/**
 * [raw] console message for a log line: on one line; every URL in it reduced to origin and first
 * path segment ([sanitizeUrlForTelemetryFirstSegment]: no query, fragment or deeper path, which can
 * carry tokens); email addresses and long token-like runs masked; cut to
 * [WEB_CONTAINER_CONSOLE_ERROR_MESSAGE_CHARS].
 */
fun webContainerConsoleErrorMessage(raw: String): String =
    raw.replace('\n', ' ')
        .replace('\r', ' ')
        .replace(ConsoleUrlPattern) { sanitizeUrlForTelemetryFirstSegment(it.value) }
        .replace(ConsoleEmailPattern, "<email>")
        .replace(ConsoleTokenPattern, "<token>")
        .trim()
        .take(WEB_CONTAINER_CONSOLE_ERROR_MESSAGE_CHARS)

private val ConsoleUrlPattern = Regex("""[A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>()]+""")
private val ConsoleEmailPattern = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
private val ConsoleTokenPattern = Regex("""\b[A-Za-z0-9_\-]{32,}\b""")

/** Host-provided sink receiving [WebContainerTelemetryEvent]s for logging or metrics export. */
fun interface WebContainerTelemetrySink {
    fun onEvent(event: WebContainerTelemetryEvent)
}

/** Blank warm-up document URL loaded by platform spare WebViews to spin up the engine process. */
const val WEB_CONTAINER_SPARE_BLANK_URL: String = "about:blank"

/**
 * Pure single-slot warm spare state machine shared by platform spare pools (such as iOS
 * `WebContainerIosSparePool`).
 *
 * Guarantees:
 * - Hands out a spare only after its warm-up load matches the current generation AND has not
 *   exceeded [maxIdleMs] (anti-stale / anti-zombie TTL).
 * - Immediately retires a spare when its content process dies while idle ([invalidateIfSame]).
 * - Retires any replaced or dropped spare cleanly so native delegates/views never leak.
 */
class WebContainerSpareSlot<T : Any>(
    private val nowMs: () -> Long = ::webContainerMonotonicMillis,
    private val retire: (T) -> Unit,
) {
    private var item: T? = null
    private var ready: Boolean = false
    private var readyAt: Long = 0L
    private var generation: Int = 0

    val hasItem: Boolean
        get() = item != null

    val isReady: Boolean
        get() = item != null && ready

    val readyAtMs: Long?
        get() = if (item != null && ready) readyAt else null

    /** Installs [next] as the warming spare (retiring any previous one) and returns its generation. */
    fun put(next: T): Int {
        item?.let(retire)
        item = next
        ready = false
        readyAt = 0L
        generation += 1
        return generation
    }

    /** Marks the warming spare ready if [generation] matches the currently held instance. */
    fun markReady(
        generation: Int,
        atMs: Long = nowMs(),
    ): Boolean {
        if (generation != this.generation || item == null) return false
        ready = true
        readyAt = atMs
        return true
    }

    /**
     * Retires the held spare if [predicate] matches it (used when the OS terminates a parked
     * spare's WebContent process while idle).
     */
    fun invalidateIf(predicate: (T) -> Boolean): Boolean {
        val current = item ?: return false
        if (!predicate(current)) return false
        item = null
        ready = false
        readyAt = 0L
        generation += 1
        retire(current)
        return true
    }

    /**
     * Retires the held spare if [sameInstance] confirms it matches [target] (used when the OS
     * terminates a parked spare's WebContent process while idle).
     */
    fun invalidateIfSame(
        target: T,
        sameInstance: (T, T) -> Boolean = { a, b -> a === b },
    ): Boolean = invalidateIf { current -> sameInstance(current, target) }

    /**
     * Takes the ready spare if healthy, within [maxIdleMs], and matching [predicate], or returns
     * `null`. An expired ready spare is retired immediately; a healthy spare that does not match
     * [predicate] remains parked for a compatible caller.
     */
    fun take(
        maxIdleMs: Long = Long.MAX_VALUE,
        predicate: (T) -> Boolean = { true },
    ): T? {
        val current = item ?: return null
        if (!ready) return null
        val idleMs = nowMs() - readyAt
        if (maxIdleMs < Long.MAX_VALUE && idleMs >= maxIdleMs) {
            item = null
            ready = false
            readyAt = 0L
            generation += 1
            retire(current)
            return null
        }
        if (!predicate(current)) return null
        item = null
        ready = false
        readyAt = 0L
        return current
    }

    /** Retires the held spare (ready or warming) and returns `1` if one was retired, else `0`. */
    fun drop(): Int {
        val current = item ?: return 0
        item = null
        ready = false
        readyAt = 0L
        generation += 1
        retire(current)
        return 1
    }
}

/**
 * Determines whether an iOS container creation may consume the warmed `Default`-scope spare.
 *
 * Excludes non-Default partitions, script-disabled surfaces, custom-scheme bundles, recovery
 * rebuilds, and surfaces with `allowsBackForwardNavigationGestures = true` (so native left-edge
 * swipe can never navigate back into the spare's initial `about:blank` entry). Zoom compatibility
 * (`ignoresViewportScaleLimits`) is matched strictly against the parked spare on `take()`.
 */
fun isIosWarmSpareEligible(
    isolationScope: WebIsolationScope,
    allowScripts: Boolean,
    hasCustomScheme: Boolean,
    allowsBackForwardNavigationGestures: Boolean,
    isRecoveryOrRebuild: Boolean,
): Boolean =
    isolationScope == WebIsolationScope.Default &&
        allowScripts &&
        !hasCustomScheme &&
        !allowsBackForwardNavigationGestures &&
        !isRecoveryOrRebuild

/**
 * Returns `true` when [navigationUrl] is a leftover callback from a warm spare's initial
 * `about:blank` warm-up document rather than the surface's configured document.
 */
fun shouldIgnoreWarmSpareBlankNavigation(
    usingSpare: Boolean,
    navigationUrl: String?,
    configuredUrl: String,
): Boolean {
    if (!usingSpare || navigationUrl != WEB_CONTAINER_SPARE_BLANK_URL) return false
    val trimmed = configuredUrl.trim()
    return trimmed.isNotEmpty() && trimmed != WEB_CONTAINER_SPARE_BLANK_URL
}
