@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import build.raft.app.thread.key
import build.raft.webcontainer.IosWebContainerDataStoreRegistry
import build.raft.webcontainer.WebContainerIosKeepAlive
import build.raft.webcontainer.WebContainerIosSparePool
import build.raft.webcontainer.WebIsolationScope
import build.raft.webcontainer.parseWebContainerOrigin
import build.raft.webcontainer.pool.WebMemoryTrimLevel
import kotlin.coroutines.resume
import kotlin.time.TimeSource
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.Foundation.NSTimer
import platform.Foundation.NSUUID
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIColor
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebsiteDataRecord
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * iOS keep-alive pool for [RaftWebViewConfig.keepAliveKey] on the default `RaftIosSandboxWebView`
 * path (main thread only):
 * - Up to [RAFT_APP_BROWSER_LIVE_POOL_SIZE] LRU suspended installed Raft App `WKWebView` containers
 *   (`keepAliveKey` prefixed with [RAFT_APP_BROWSER_KEEP_ALIVE_PREFIX]).
 * - One parked Artifact viewer / prewarm `WKWebView` container (matching Android's
 *   `RaftAndroidWebViewKeepAlive`), bounded by [KEEP_ALIVE_MS] idle TTL, [PREWARM_LOAD_TIMEOUT_MS]
 *   in-flight prewarm safety timeout, theme-mode validation, memory warning eviction, and
 *   `webViewWebContentProcessDidTerminate` eviction.
 */
internal object RaftIosWebViewKeepAlive {
    private const val LOG_TAG = "SlockWebViewKeepAlive"
    internal const val KEEP_ALIVE_MS = 5 * 60 * 1000L
    /**
     * Safety ceiling for a parked background prewarm (e.g. `raft-app-warm`) to reach `didFinish`.
     * If it has not finished by then, abort and dispose it so a stuck background load cannot linger.
     */
    internal const val PREWARM_LOAD_TIMEOUT_MS = 12_000L
    /**
     * Grace window after `UIApplicationWillEnterForegroundNotification` /
     * `UIApplicationDidBecomeActiveNotification` during which overdue expiry, prewarm-timeout, and
     * background-jetsam `WKWebView` disposals are deferred off the 0-3.0s resume frame window
     * (`RaftIosResumeFrameSessionTracker`). Evicted entries are still unlinked immediately and
     * strictly rejected on [take] / [kept] via monotonic time so expired containers are never reused.
     */
    internal const val RESUME_SETTLE_GRACE_MS = 3_500L

    private val monotonicClock = TimeSource.Monotonic.markNow()
    private val appTabPool = LinkedHashMap<String, RaftIosSandboxWebViewContainer>()
    private var parked: RaftIosSandboxWebViewContainer? = null
    private var parkedAtMs: Long? = null
    private var expireTimer: NSTimer? = null
    private var prewarmLoadTimeoutTimer: NSTimer? = null
    private var parkedPrewarmStartedAtMs: Long = 0L
    private var parkedPrewarmTraceHandle: MobileWebViewLoadAttemptHandle? = null
    private var memoryWarningObserver: NSObjectProtocol? = null
    private var willEnterForegroundObserver: NSObjectProtocol? = null
    private var didBecomeActiveObserver: NSObjectProtocol? = null
    private var resumeSettleUntilMs: Long? = null
    private val deferredDisposeQueue = mutableListOf<RaftIosSandboxWebViewContainer>()
    private var deferredDisposeTimer: NSTimer? = null

    private fun isAppTabKey(key: String?): Boolean =
        key != null && key.startsWith(RAFT_APP_BROWSER_KEEP_ALIVE_PREFIX)

    internal var nowMs: () -> Long = { monotonicClock.elapsedNow().inWholeMilliseconds }
    internal var keepAliveTtlMs: Long = KEEP_ALIVE_MS
    internal var prewarmLoadTimeoutMs: Long = PREWARM_LOAD_TIMEOUT_MS
    internal var resumeSettleGraceMs: Long = RESUME_SETTLE_GRACE_MS
    internal var logInfo: (String) -> Unit = { message -> raftLogInfo(LOG_TAG, message) }
    internal var startPrewarmTrace: (diagnosticsSurface: String?) -> MobileWebViewLoadAttemptHandle = { surface ->
        MobileWebViewLoadTrace.startPrewarm(diagnosticsSurface = surface, useWebContainer = false)
    }
    internal var isAppBackgrounded: () -> Boolean = {
        UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground
    }

    /** Total parked containers (app tabs + Artifact slot), for the process-gone census. */
    val parkedCount: Int get() = appTabPool.size + if (parked != null) 1 else 0

    /** Parked installed Raft App containers. */
    val appTabCount: Int get() = appTabPool.size

    /** Evicted containers awaiting post-resume teardown once the settle window elapses. */
    internal val deferredDisposeCount: Int get() = deferredDisposeQueue.size

    private fun ensureLifecycleObservers() {
        val center = NSNotificationCenter.defaultCenter
        if (memoryWarningObserver == null) {
            memoryWarningObserver =
                center.addObserverForName(
                    name = UIApplicationDidReceiveMemoryWarningNotification,
                    `object` = null,
                    queue = NSOperationQueue.mainQueue,
                ) { _ ->
                    raftWebViewKeepAliveOnMemoryPressure(critical = true)
                }
        }
        if (willEnterForegroundObserver == null) {
            willEnterForegroundObserver =
                center.addObserverForName(
                    name = UIApplicationWillEnterForegroundNotification,
                    `object` = null,
                    queue = NSOperationQueue.mainQueue,
                ) { _ ->
                    onAppResuming()
                }
        }
        if (didBecomeActiveObserver == null) {
            didBecomeActiveObserver =
                center.addObserverForName(
                    name = UIApplicationDidBecomeActiveNotification,
                    `object` = null,
                    queue = NSOperationQueue.mainQueue,
                ) { _ ->
                    onAppResuming()
                }
        }
    }

    internal fun onAppResuming() {
        val graceMs = resumeSettleGraceMs.coerceAtLeast(0L)
        if (graceMs <= 0L) return
        val candidateUntil = nowMs() + graceMs
        val currentUntil = resumeSettleUntilMs
        resumeSettleUntilMs = if (currentUntil == null || candidateUntil > currentUntil) candidateUntil else currentUntil
        if (deferredDisposeQueue.isNotEmpty()) {
            rescheduleDeferredDisposeTimer()
        }
    }

    private fun remainingResumeSettleMs(): Long {
        val until = resumeSettleUntilMs ?: return 0L
        val remaining = until - nowMs()
        if (remaining <= 0L) {
            resumeSettleUntilMs = null
            return 0L
        }
        return remaining
    }

    private fun disposeContainer(
        container: RaftIosSandboxWebViewContainer,
        deferDuringResume: Boolean,
    ) {
        if (deferDuringResume && remainingResumeSettleMs() > 0L) {
            if (!container.webViewHost.isDisposed && deferredDisposeQueue.none { it === container }) {
                deferredDisposeQueue += container
            }
            if (deferredDisposeTimer == null && deferredDisposeQueue.isNotEmpty()) {
                rescheduleDeferredDisposeTimer()
            }
            return
        }
        container.webViewHost.dispose()
    }

    private fun rescheduleDeferredDisposeTimer() {
        deferredDisposeTimer?.invalidate()
        deferredDisposeTimer = null
        if (deferredDisposeQueue.isEmpty()) return
        val delaySeconds = (remainingResumeSettleMs().coerceAtLeast(50L)) / 1_000.0
        deferredDisposeTimer =
            NSTimer.scheduledTimerWithTimeInterval(delaySeconds, repeats = false) { _ ->
                deferredDisposeTimer = null
                flushDeferredDisposalsIfReady()
            }
    }

    internal fun flushDeferredDisposalsIfReady() {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { flushDeferredDisposalsIfReady() }
            return
        }
        if (deferredDisposeQueue.isEmpty()) return
        if (remainingResumeSettleMs() > 0L) {
            rescheduleDeferredDisposeTimer()
            return
        }
        flushDeferredDisposalsNow()
    }

    private fun flushDeferredDisposalsNow() {
        deferredDisposeTimer?.invalidate()
        deferredDisposeTimer = null
        if (deferredDisposeQueue.isEmpty()) return
        val pending = deferredDisposeQueue.toList()
        deferredDisposeQueue.clear()
        pending.forEach { it.webViewHost.dispose() }
    }

    /** Takes the healthy container parked under [key] (now owned by the caller), or null. */
    fun take(
        key: String,
        events: RaftWebViewEvents,
        storagePartition: RaftWebViewStoragePartition = RaftWebViewStoragePartition.Default,
    ): RaftIosSandboxWebViewContainer? {
        if (!NSThread.isMainThread) return null
        if (storagePartition != RaftWebViewStoragePartition.Default) return null
        if (isAppTabKey(key)) {
            dropAppTabsIfOtherThemeMode()
            val container = appTabPool.remove(key) ?: return null
            if (!container.webViewHost.isHealthyForKeepAlive(requireLoaded = true)) {
                container.webViewHost.dispose()
                logInfo("keep_alive result=dropped scope=app_tab reason=unhealthy")
                return null
            }
            container.webViewHost.attachFromKeepAlive(events)
            logInfo("ios_app_pool result=reused remaining=${appTabPool.size}")
            return container
        }
        dropIfOtherThemeMode()
        dropIfExpired()
        val container = parked ?: return null
        val prewarmHandle = parkedPrewarmTraceHandle
        cancelParkedTimers()
        parked = null
        parkedAtMs = null
        parkedPrewarmStartedAtMs = 0L
        parkedPrewarmTraceHandle = null
        val host = container.webViewHost
        if (
            !host.isHealthyForKeepAlive(requireLoaded = false) ||
            host.keepAliveKey != key ||
            host.storagePartitionForKeepAlive != RaftWebViewStoragePartition.Default
        ) {
            val reason =
                when {
                    host.mainFrameLoadFailed -> "load_error"
                    host.isDisposed -> "disposed"
                    else -> "other_key"
                }
            finishPrewarmHandleForDrop(prewarmHandle, reason)
            host.dispose()
            logInfo("keep_alive result=dropped reason=$reason")
            return null
        }
        if (!host.isMainFrameLoadInFlight) {
            prewarmHandle?.finish(
                outcome = MobileWebViewLoadOutcome.Ok,
                errorCode = MobileWebViewLoadErrorCode.None,
                uiErrorShown = false,
            )
        }
        host.attachFromKeepAlive(events)
        logInfo("keep_alive result=reused")
        return container
    }

    /** Parks [container] when it has a valid default-partition key and is healthy; false when caller must dispose it. */
    fun park(container: RaftIosSandboxWebViewContainer): Boolean {
        if (!NSThread.isMainThread) return false
        val host = container.webViewHost
        val key = host.keepAliveKey ?: return false
        ensureLifecycleObservers()
        if (isAppTabKey(key)) {
            if (
                !host.isHealthyForKeepAlive(requireLoaded = true) ||
                host.builtDark != RaftAppThemeState.isDark ||
                !RaftMobileWebPanelCoordinator.process.isKeepAliveEligible(key)
            ) {
                if (appTabPool[key] === container) appTabPool.remove(key)
                return false
            }
            dropAppTabsIfOtherThemeMode()
            appTabPool.remove(key)?.takeIf { it !== container }?.webViewHost?.dispose()
            while (appTabPool.size >= RAFT_APP_BROWSER_LIVE_POOL_SIZE) {
                val eldestKey = appTabPool.keys.firstOrNull() ?: break
                appTabPool.remove(eldestKey)?.webViewHost?.dispose()
            }
            host.detachForKeepAlive()
            appTabPool[key] = container
            logInfo("ios_app_pool result=parked size=${appTabPool.size}")
            return true
        }
        if (
            !host.isHealthyForKeepAlive(requireLoaded = false) ||
            host.builtDark != RaftAppThemeState.isDark ||
            host.storagePartitionForKeepAlive != RaftWebViewStoragePartition.Default
        ) {
            if (parked === container) {
                val prewarmHandle = parkedPrewarmTraceHandle
                cancelParkedTimers()
                parked = null
                parkedAtMs = null
                parkedPrewarmStartedAtMs = 0L
                parkedPrewarmTraceHandle = null
                val reason = if (host.mainFrameLoadFailed) "load_error" else "refused"
                finishPrewarmHandleForDrop(prewarmHandle, reason)
            }
            if (host.mainFrameLoadFailed) {
                logInfo("keep_alive result=refused reason=load_error")
            }
            return false
        }
        val previous = parked
        if (previous != null && previous !== container) {
            val previousHandle = parkedPrewarmTraceHandle
            parkedPrewarmTraceHandle = null
            if (previous.webViewHost.isMainFrameLoadInFlight) {
                finishPrewarmHandleForDrop(previousHandle, "other_key")
            }
            previous.webViewHost.dispose()
        }
        host.detachForKeepAlive()
        parked = container
        parkedAtMs = nowMs()
        cancelParkedTimers()
        val ttlSeconds = (keepAliveTtlMs.coerceAtLeast(1L)) / 1_000.0
        expireTimer =
            NSTimer.scheduledTimerWithTimeInterval(ttlSeconds, repeats = false) { _ ->
                expireTimer = null
                drop("expired", deferDisposeDuringResume = true)
            }
        if (host.isMainFrameLoadInFlight) {
            parkedPrewarmStartedAtMs = nowMs()
            val timeoutSeconds = (prewarmLoadTimeoutMs.coerceAtLeast(1L)) / 1_000.0
            prewarmLoadTimeoutTimer =
                NSTimer.scheduledTimerWithTimeInterval(timeoutSeconds, repeats = false) { _ ->
                    prewarmLoadTimeoutTimer = null
                    abortInFlightPrewarmOnTimeout()
                }
        } else {
            parkedPrewarmStartedAtMs = 0L
        }
        logInfo("keep_alive result=parked")
        return true
    }

    /** Creates and parks a warm `WKWebView` container for [config] (e.g. `/artifacts/raft-app-warm`). */
    fun prewarm(config: RaftWebViewConfig): Boolean {
        if (!NSThread.isMainThread) return false
        if (isAppBackgrounded()) return false
        val key = config.keepAliveKey?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (config.effectiveStoragePartition != RaftWebViewStoragePartition.Default) return false
        if (isAppTabKey(key)) return false
        dropIfOtherThemeMode()
        dropIfExpired()
        dropIfLoadFailed()
        val current = parked
        if (
            current != null &&
            current.webViewHost.isHealthyForKeepAlive(requireLoaded = false) &&
            current.webViewHost.keepAliveKey == key
        ) {
            return true
        }
        val prewarmHandle = startPrewarmTrace(config.diagnosticsSurface)
        val container = RaftIosSandboxWebViewContainer(RaftWebViewEvents())
        container.webViewHost.applyInitialBackground(config.backgroundArgb)
        container.webViewHost.applyConfig(config)
        return if (park(container)) {
            if (container.webViewHost.isMainFrameLoadInFlight) {
                parkedPrewarmTraceHandle = prewarmHandle
            } else {
                prewarmHandle.finish(
                    outcome = MobileWebViewLoadOutcome.Ok,
                    errorCode = MobileWebViewLoadErrorCode.None,
                    uiErrorShown = false,
                )
            }
            logInfo("keep_alive result=prewarmed")
            true
        } else {
            val errorCode =
                if (container.webViewHost.mainFrameLoadFailed) {
                    MobileWebViewLoadErrorCode.NetworkError
                } else {
                    MobileWebViewLoadErrorCode.Other
                }
            prewarmHandle.finish(
                outcome = MobileWebViewLoadOutcome.Failed,
                errorCode = errorCode,
                uiErrorShown = false,
            )
            container.webViewHost.dispose()
            false
        }
    }

    /**
     * Yields any still-loading parked prewarm when a user-initiated foreground WebView opens.
     * Cleanly finished parked views (`!isMainFrameLoadInFlight`) are preserved for warm-hit reuse,
     * and a foreground page opening for [foregroundKeepAliveKey] keeps its own entry to adopt via [take].
     */
    fun abortInFlightPrewarmForForeground(
        foregroundSurface: String,
        foregroundKeepAliveKey: String? = null,
    ): Boolean {
        if (!NSThread.isMainThread) return false
        val container = parked ?: return false
        if (foregroundKeepAliveKey != null && container.webViewHost.keepAliveKey == foregroundKeepAliveKey) return false
        if (!container.webViewHost.isMainFrameLoadInFlight) return false
        val elapsedMs =
            if (parkedPrewarmStartedAtMs > 0L) (nowMs() - parkedPrewarmStartedAtMs).coerceAtLeast(0L) else -1L
        val prewarmHandle = parkedPrewarmTraceHandle
        cancelParkedTimers()
        parked = null
        parkedAtMs = null
        parkedPrewarmStartedAtMs = 0L
        parkedPrewarmTraceHandle = null
        prewarmHandle?.finish(
            outcome = MobileWebViewLoadOutcome.CancelledForForeground,
            errorCode = MobileWebViewLoadErrorCode.Other,
            uiErrorShown = false,
        )
        container.webViewHost.dispose()
        logInfo(
            "keep_alive result=aborted_for_foreground reason=prewarm_aborted_for_foreground " +
                "surface=${sanitizeKeepAliveSurfaceToken(foregroundSurface)} elapsedMs=$elapsedMs",
        )
        return true
    }

    /** Clears the prewarm load timeout once a parked view finishes its main-frame load cleanly. */
    fun onParkedLoadFinished(container: RaftIosSandboxWebViewContainer) {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { onParkedLoadFinished(container) }
            return
        }
        if (parked !== container) return
        val prewarmHandle = parkedPrewarmTraceHandle
        prewarmLoadTimeoutTimer?.invalidate()
        prewarmLoadTimeoutTimer = null
        parkedPrewarmStartedAtMs = 0L
        parkedPrewarmTraceHandle = null
        prewarmHandle?.finish(
            outcome = MobileWebViewLoadOutcome.Ok,
            errorCode = MobileWebViewLoadErrorCode.None,
            uiErrorShown = false,
        )
    }

    internal fun abortInFlightPrewarmOnTimeout() {
        val container = parked ?: return
        if (!container.webViewHost.isMainFrameLoadInFlight) {
            parkedPrewarmStartedAtMs = 0L
            return
        }
        val elapsedMs =
            if (parkedPrewarmStartedAtMs > 0L) (nowMs() - parkedPrewarmStartedAtMs).coerceAtLeast(0L) else -1L
        val prewarmHandle = parkedPrewarmTraceHandle
        cancelParkedTimers()
        parked = null
        parkedAtMs = null
        parkedPrewarmStartedAtMs = 0L
        parkedPrewarmTraceHandle = null
        prewarmHandle?.finish(
            outcome = MobileWebViewLoadOutcome.Timeout,
            errorCode = MobileWebViewLoadErrorCode.Timeout,
            uiErrorShown = false,
        )
        disposeContainer(container, deferDuringResume = true)
        logInfo("keep_alive result=aborted_timeout reason=prewarm_load_timeout elapsedMs=$elapsedMs")
    }

    fun kept(key: String): RaftIosSandboxWebViewContainer? {
        if (!NSThread.isMainThread) return null
        dropIfOtherThemeMode()
        dropIfExpired()
        dropIfLoadFailed()
        return parked?.takeIf {
            it.webViewHost.isHealthyForKeepAlive(requireLoaded = false) &&
                it.webViewHost.keepAliveKey == key
        }
    }

    fun hasPrefix(prefix: String): Boolean {
        if (!NSThread.isMainThread) return false
        val trimmed = prefix.trim()
        if (trimmed.isEmpty()) return false
        dropIfOtherThemeMode()
        dropIfExpired()
        dropIfLoadFailed()
        val key = parked?.takeIf { it.webViewHost.isHealthyForKeepAlive(requireLoaded = false) }?.webViewHost?.keepAliveKey
        return key != null && key.startsWith(trimmed)
    }

    fun dropIfSame(container: RaftIosSandboxWebViewContainer, reason: String) {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { dropIfSame(container, reason) }
            return
        }
        val deferDuringResume = reason == "content_process_gone"
        val matchingTabKey = appTabPool.entries.firstOrNull { it.value === container }?.key
        if (matchingTabKey != null) {
            appTabPool.remove(matchingTabKey)
            disposeContainer(container, deferDuringResume = deferDuringResume)
            RaftMobileWebPanelCoordinator.process.onTabKeepAliveDropped(matchingTabKey)
            logInfo("ios_app_pool result=dropped reason=$reason")
            return
        }
        if (parked !== container) return
        val prewarmHandle = parkedPrewarmTraceHandle
        cancelParkedTimers()
        parked = null
        parkedAtMs = null
        parkedPrewarmStartedAtMs = 0L
        parkedPrewarmTraceHandle = null
        finishPrewarmHandleForDrop(prewarmHandle, reason)
        disposeContainer(container, deferDuringResume = deferDuringResume)
        logInfo("keep_alive result=dropped reason=$reason")
    }

    fun dropIfKey(key: String, reason: String) {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { dropIfKey(key, reason) }
            return
        }
        if (appTabPool.containsKey(key)) {
            evict(key, reason)
        }
        if (parked?.webViewHost?.keepAliveKey == key) {
            drop(reason)
        }
    }

    fun evict(key: String, reason: String = "evicted") {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { evict(key, reason) }
            return
        }
        appTabPool.remove(key)?.let { container ->
            container.webViewHost.dispose()
            logInfo("ios_app_pool result=dropped reason=$reason")
        }
        if (parked?.webViewHost?.keepAliveKey == key) {
            drop(reason)
        }
    }

    fun dropAppTabs(reason: String) {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { dropAppTabs(reason) }
            return
        }
        if (appTabPool.isEmpty()) return
        val containers = appTabPool.values.toList()
        appTabPool.clear()
        containers.forEach { it.webViewHost.dispose() }
        logInfo("ios_app_pool result=cleared count=${containers.size} reason=$reason")
    }

    fun drop(
        reason: String,
        deferDisposeDuringResume: Boolean = false,
    ) {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { drop(reason, deferDisposeDuringResume) }
            return
        }
        if (reason == "memory_warning") {
            flushDeferredDisposalsNow()
        }
        val prewarmHandle = parkedPrewarmTraceHandle
        cancelParkedTimers()
        parkedAtMs = null
        parkedPrewarmStartedAtMs = 0L
        parkedPrewarmTraceHandle = null
        val container = parked ?: return
        parked = null
        finishPrewarmHandleForDrop(prewarmHandle, reason)
        disposeContainer(container, deferDuringResume = deferDisposeDuringResume)
        logInfo("keep_alive result=dropped reason=$reason")
    }

    fun clearAll(reason: String) {
        if (!NSThread.isMainThread) {
            dispatch_async(dispatch_get_main_queue()) { clearAll(reason) }
            return
        }
        dropAppTabs(reason)
        drop(reason)
        flushDeferredDisposalsNow()
    }

    internal fun resetTestHooks() {
        flushDeferredDisposalsNow()
        nowMs = { monotonicClock.elapsedNow().inWholeMilliseconds }
        keepAliveTtlMs = KEEP_ALIVE_MS
        prewarmLoadTimeoutMs = PREWARM_LOAD_TIMEOUT_MS
        resumeSettleGraceMs = RESUME_SETTLE_GRACE_MS
        resumeSettleUntilMs = null
        parkedAtMs = null
        logInfo = { message -> raftLogInfo(LOG_TAG, message) }
        parkedPrewarmTraceHandle = null
        startPrewarmTrace = { surface ->
            MobileWebViewLoadTrace.startPrewarm(diagnosticsSurface = surface, useWebContainer = false)
        }
        isAppBackgrounded = {
            UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground
        }
    }

    private fun cancelParkedTimers() {
        expireTimer?.invalidate()
        expireTimer = null
        prewarmLoadTimeoutTimer?.invalidate()
        prewarmLoadTimeoutTimer = null
    }

    private fun dropIfOtherThemeMode() {
        val container = parked ?: return
        if (container.webViewHost.builtDark != RaftAppThemeState.isDark) {
            drop("theme_mode_changed")
        }
    }

    private fun isParkedExpired(): Boolean {
        if (parked == null) return false
        val startedAt = parkedAtMs ?: return false
        return nowMs() - startedAt >= keepAliveTtlMs.coerceAtLeast(1L)
    }

    private fun dropIfExpired() {
        if (isParkedExpired()) {
            drop("expired", deferDisposeDuringResume = true)
        }
    }

    private fun dropIfLoadFailed() {
        val container = parked ?: return
        if (container.webViewHost.mainFrameLoadFailed) {
            drop("load_error")
        }
    }

    private fun dropAppTabsIfOtherThemeMode() {
        val stale =
            appTabPool.entries
                .filter { (_, container) ->
                    container.webViewHost.builtDark != RaftAppThemeState.isDark ||
                        !container.webViewHost.isHealthyForKeepAlive(requireLoaded = true)
                }
                .map { it.key }
        for (key in stale) {
            appTabPool.remove(key)?.webViewHost?.dispose()
            RaftMobileWebPanelCoordinator.process.onTabKeepAliveDropped(key)
        }
    }

    private fun finishPrewarmHandleForDrop(
        handle: MobileWebViewLoadAttemptHandle?,
        reason: String,
    ) {
        if (handle == null) return
        when (reason) {
            "content_process_gone", "render_process_gone" ->
                handle.finish(
                    outcome = MobileWebViewLoadOutcome.Failed,
                    errorCode = MobileWebViewLoadErrorCode.RenderProcessGone,
                    uiErrorShown = false,
                )
            "ssl_error" ->
                handle.finish(
                    outcome = MobileWebViewLoadOutcome.Failed,
                    errorCode = MobileWebViewLoadErrorCode.SslError,
                    uiErrorShown = false,
                )
            "http_error" ->
                handle.finish(
                    outcome = MobileWebViewLoadOutcome.Failed,
                    errorCode = MobileWebViewLoadErrorCode.HttpError,
                    uiErrorShown = false,
                )
            "load_error" ->
                handle.finish(
                    outcome = MobileWebViewLoadOutcome.Failed,
                    errorCode = MobileWebViewLoadErrorCode.NetworkError,
                    uiErrorShown = false,
                )
            "other_key" ->
                handle.finish(
                    outcome = MobileWebViewLoadOutcome.CancelledForForeground,
                    errorCode = MobileWebViewLoadErrorCode.Other,
                    uiErrorShown = false,
                )
            else -> Unit
        }
    }

    private fun sanitizeKeepAliveSurfaceToken(surface: String): String =
        surface.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' }.ifEmpty { "unknown" }
}

internal actual fun raftWebViewKeptDocument(key: String): RaftWebViewKeptDocument? =
    if (!NSThread.isMainThread) {
        null
    } else {
        RaftIosWebViewKeepAlive.kept(key)?.webViewHost?.keptDocument()
            ?: WebContainerIosKeepAlive.keptDocument(
                keepAliveKey = key,
                isolationScope = WebIsolationScope.Default,
                isDarkTheme = RaftAppThemeState.isDark,
            )?.let { snapshot ->
                RaftWebViewKeptDocument(
                    src = snapshot.configuredUrl,
                    currentUrl = snapshot.currentUrl,
                    loaded = snapshot.loaded,
                )
            }
    }

internal actual fun raftWebViewEvaluateInKept(key: String, origin: String, script: String): Boolean {
    if (!NSThread.isMainThread) return false
    if (RaftIosWebViewKeepAlive.kept(key)?.webViewHost?.evaluateInTopDocument(origin, script) == true) {
        return true
    }
    val expectedOrigin = parseWebContainerOrigin(origin) ?: return false
    return WebContainerIosKeepAlive.evaluateInKept(
        keepAliveKey = key,
        expectedOrigin = expectedOrigin,
        script = script,
        isolationScope = WebIsolationScope.Default,
        isDarkTheme = RaftAppThemeState.isDark,
    )
}

internal actual fun raftWebViewKeepAliveDrop(key: String) {
    RaftIosWebViewKeepAlive.dropIfKey(key, "dropped")
    runCatching { WebContainerIosKeepAlive.dropAllThemes(key, WebIsolationScope.Default) }
}

internal actual fun raftWebViewKeepAliveHasPrefix(prefix: String): Boolean =
    if (!NSThread.isMainThread) {
        false
    } else {
        RaftIosWebViewKeepAlive.hasPrefix(prefix) ||
            WebContainerIosKeepAlive.hasAnyWithPrefix(
                prefix = prefix,
                isolationScope = WebIsolationScope.Default,
                isDarkTheme = RaftAppThemeState.isDark,
            )
    }

internal actual fun raftWebViewKeepAliveEvictEldestWithPrefixIfFull(prefix: String): String? =
    if (!NSThread.isMainThread) {
        null
    } else {
        WebContainerIosKeepAlive.evictEldestWithPrefixIfFull(
            prefix = prefix,
            isolationScope = WebIsolationScope.Default,
            isDarkTheme = RaftAppThemeState.isDark,
        )
    }

internal actual fun raftWebViewKeepAlivePromote(fromKey: String, toKey: String): Boolean =
    if (!NSThread.isMainThread) {
        false
    } else {
        WebContainerIosKeepAlive.promote(
            fromKey = fromKey,
            toKey = toKey,
            isolationScope = WebIsolationScope.Default,
            isDarkTheme = RaftAppThemeState.isDark,
        )
    }

internal actual fun raftWebViewKeepAliveClear() {
    RaftIosWebViewKeepAlive.clearAll("cleared")
    runCatching { WebContainerIosKeepAlive.clearAll() }
}

internal actual fun raftWebViewKeepAliveEvict(key: String) {
    val clean = key.trim()
    if (clean.isEmpty()) return
    RaftIosWebViewKeepAlive.evict(clean, "evicted")
    runCatching { WebContainerIosKeepAlive.evictKey(clean) }
}

internal actual fun raftWebViewKeepAliveOnMemoryPressure(critical: Boolean) {
    RaftFloatingWindowCoordinator.process.hibernateBackgroundWindows()
    RaftIosWebViewKeepAlive.dropAppTabs("memory_warning")
    if (critical) {
        RaftIosWebViewKeepAlive.drop("memory_warning")
    }
    runCatching {
        WebContainerIosKeepAlive.onMemoryPressure(
            if (critical) WebMemoryTrimLevel.CRITICAL else WebMemoryTrimLevel.MODERATE,
        )
    }
}

internal actual suspend fun raftClearPlatformWebViewAuthStorage(origins: Set<String>) {
    val hosts =
        origins
            .mapNotNull { origin ->
                origin.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase().trimEnd('.').takeIf { it.isNotEmpty() }
            }
            .toSet()
    val runOnMain: suspend () -> Unit = {
        runCatching { RaftIosWebViewKeepAlive.clearAll("logout") }
        runCatching { RaftIosWebViewSpare.drop("logout") }
        runCatching { WebContainerIosSparePool.drop("logout") }
        runCatching { WebContainerIosKeepAlive.clearAll() }
        val epoch = NSDate.dateWithTimeIntervalSince1970(0.0)
        val allTypes = WKWebsiteDataStore.allWebsiteDataTypes()
        withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine<Unit> { cont ->
                runCatching {
                    val dataStore = WKWebsiteDataStore.defaultDataStore()
                    if (hosts.isEmpty()) {
                        dataStore.removeDataOfTypes(
                            dataTypes = allTypes,
                            modifiedSince = epoch,
                            completionHandler = {
                                if (cont.isActive) cont.resume(Unit)
                            },
                        )
                    } else {
                        dataStore.fetchDataRecordsOfTypes(allTypes) { records ->
                            val matched =
                                records
                                    ?.filterIsInstance<WKWebsiteDataRecord>()
                                    ?.filter { raftWebKitDisplayNameMatchesHosts(it.displayName, hosts) }
                                    .orEmpty()
                            if (matched.isEmpty()) {
                                if (cont.isActive) cont.resume(Unit)
                            } else {
                                dataStore.removeDataOfTypes(
                                    dataTypes = allTypes,
                                    forDataRecords = matched,
                                    completionHandler = {
                                        if (cont.isActive) cont.resume(Unit)
                                    },
                                )
                            }
                        }
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
        if (hosts.isEmpty()) {
            clearIosIsolatedThirdPartyDataStores(allTypes = allTypes, epoch = epoch)
        }
    }
    if (NSThread.isMainThread) {
        runOnMain()
    } else {
        withContext(Dispatchers.Main.immediate) { runOnMain() }
    }
}

private suspend fun clearIosIsolatedThirdPartyDataStores(
    allTypes: Set<*>,
    epoch: NSDate,
) {
    val majorVersion =
        runCatching {
            NSProcessInfo.processInfo.operatingSystemVersion.useContents { majorVersion }
        }.getOrDefault(0L)
    if (majorVersion < 17L) {
        // iOS 15–16 uses nonPersistentDataStore() for IsolatedThirdParty, which is already
        // destroyed when active web panels close.
        return
    }
    // 1. Clear :web-container's named third-party store through the registry's serialized await
    // helper so cache eviction and identifier removal never race with WKErrorDataStoreInUse.
    runCatching {
        IosWebContainerDataStoreRegistry.clearIsolationScopeAndAwait(
            scope = WebIsolationScope.Named(RAFT_THIRD_PARTY_STORAGE_SCOPE_ID),
            timeoutMs = 2_000L,
            osMajorVersion = majorVersion,
        )
    }
    // 2. Clear legacy RaftSandboxWebView's separate fixed-UUID third-party store.
    val legacyUuid = runCatching { NSUUID(uUIDString = RAFT_IOS_THIRD_PARTY_DATA_STORE_UUID) }.getOrNull() ?: return
    withTimeoutOrNull(2_000L) {
        suspendCancellableCoroutine<Unit> { cont ->
            runCatching {
                val legacyStore = WKWebsiteDataStore.dataStoreForIdentifier(legacyUuid)
                legacyStore.removeDataOfTypes(
                    dataTypes = allTypes,
                    modifiedSince = epoch,
                    completionHandler = {
                        WKWebsiteDataStore.removeDataStoreForIdentifier(legacyUuid) { _ ->
                            if (cont.isActive) cont.resume(Unit)
                        }
                    },
                )
            }.onFailure {
                if (cont.isActive) cont.resume(Unit)
            }
        }
    }
}

internal actual suspend fun raftClearPlatformInAppBrowserStorage(): Boolean {
    return try {
        raftClearPlatformWebViewAuthStorage(emptySet())
        true
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Throwable) {
        false
    }
}

@Composable
internal actual fun RaftWebViewPrewarmEffect(config: RaftWebViewConfig?) {
    val useWebContainer = rememberRaftWebContainerV1Enabled()
    val isDarkTheme = RaftAppThemeState.isDark
    val standardJsbHost = LocalRaftWebContainerJsbHost.current
    val offlineBundleSpec = LocalRaftWebContainerOfflineBundle.current
    val customResourceInterceptor = LocalRaftWebContainerResourceInterceptor.current
    val platformResourceInterceptor = rememberRaftWebContainerPlatformResourceInterceptor()
    LaunchedEffect(
        config,
        useWebContainer,
        isDarkTheme,
        standardJsbHost,
        offlineBundleSpec,
        customResourceInterceptor,
        platformResourceInterceptor,
    ) {
        if (config?.keepAliveKey != null) {
            if (useWebContainer) {
                val standardJsbCapabilities =
                    if (standardJsbHost != null) {
                        resolveRaftSurfaceStandardJsbCapabilities(
                            surfaceId = config.diagnosticsSurface,
                            partition = config.effectiveStoragePartition,
                        )
                    } else {
                        emptySet()
                    }
                val containerConfig =
                    config.toWebContainerConfig(
                        isDarkTheme = isDarkTheme,
                        standardJsbCapabilities = standardJsbCapabilities,
                        offlineBundle = offlineBundleSpec?.descriptor,
                    )
                val interceptor =
                    buildRaftWebContainerResourceInterceptor(
                        surfaceId = config.diagnosticsSurface,
                        offlineBundleInterceptor = if (containerConfig.offlineBundle != null) offlineBundleSpec?.interceptor else null,
                        customInterceptor = customResourceInterceptor,
                        platformInterceptor = platformResourceInterceptor,
                    )
                val jsbRegistry =
                    buildRaftWebContainerJsbRegistry(
                        hostEventsEnabled = config.hostEventsEnabled,
                        dispatchRawHostMessage = {},
                        standardHost = if (standardJsbCapabilities.isNotEmpty()) standardJsbHost else null,
                    )
                WebContainerIosKeepAlive.prewarm(
                    config = containerConfig,
                    jsbRegistry = jsbRegistry,
                    resourceInterceptor = interceptor,
                    telemetrySink = RaftWebContainerTelemetrySink,
                )
            } else {
                RaftIosWebViewKeepAlive.prewarm(config)
            }
        }
    }
}

/**
 * One spare WKWebView, made ahead of the first web page (Plans & Billing, Changelog, the in-app
 * browser, the Artifact viewer, ...), so that page does not pay WebKit's start-up when it opens:
 * the web content and networking processes, the default data store. iOS's counterpart of Android's
 * `RaftAndroidWebViewWarmup` (which only warms the provider); here the page takes the warm view
 * itself ([take]), when its configuration is the spare's ([raftIosWebViewConfiguration] with the
 * persistent store, scripts on, and default viewport scale limits — surfaces that set
 * `ignoresViewportScaleLimits = true`, such as the Artifact viewer, build their own WKWebView
 * while still reusing the warmed networking process and default data store). It carries no page
 * script, bridge or session: the page adds its own to the view's user content controller before
 * it loads anything.
 *
 * At most one spare exists. It is made once the app is active and settled ([schedule], after
 * [WARM_DELAY_SECONDS]), made again a while after a page takes it ([REFILL_DELAY_SECONDS]), and
 * dropped on a memory warning (made again on the next activation). It is handed out only after its
 * blank document finished loading ([RaftWebViewSpareSlot]), with its warm-up delegate detached:
 * none of that load's callbacks can reach the page. Main thread only.
 */
internal object RaftIosWebViewSpare {
    /** The spare's own document (an empty one: it only starts WebKit). */
    const val BLANK_URL = RAFT_WEB_VIEW_SPARE_BLANK_URL
    /**
     * Strictly past the 3.0s foreground-resume frame window (`RaftIosResumeFrameSessionTracker`)
     * and staggered from `RAFT_ARTIFACT_VIEWER_PREWARM_DELAY_MS` (3.5s) so `WKWebView` allocation
     * never competes with resume frames.
     */
    internal const val WARM_DELAY_SECONDS = 4.5
    private const val REFILL_DELAY_SECONDS = 5.0
    private const val LOG_TAG = "SlockWebViewWarmup"

    private val slot = RaftWebViewSpareSlot<RaftIosWebView> { view -> retire(view) }
    /** When the current spare became ready: `idleMs` at take (an idle spare's process may be suspended). */
    private var readyAt: TimeSource.Monotonic.ValueTimeMark? = null
    /** Retained while a spare warms up (WKWebView holds its navigation delegate weakly). */
    private var warmupDelegate: RaftIosWebViewSpareWarmupDelegate? = null
    private var timer: NSTimer? = null
    private var installed = false

    /** Whether a spare WKWebView exists (warming up or ready): the process-gone census. */
    val hasSpare: Boolean get() = !slot.isEmpty

    /** Makes the spare shortly after launch, once the app is active. Idempotent. */
    fun schedule() {
        if (installed) return
        installed = true
        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(UIApplicationDidReceiveMemoryWarningNotification, null, NSOperationQueue.mainQueue) { _ ->
            drop("memory_warning")
            raftWebViewKeepAliveOnMemoryPressure(critical = true)
        }
        center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
            if (slot.isEmpty) {
                timer?.invalidate()
                timer = null
                refillLater(WARM_DELAY_SECONDS)
            }
        }
        refillLater(WARM_DELAY_SECONDS)
    }

    /** The ready spare (now the caller's), or null (none, or still warming up); a new one is made later. */
    fun take(): RaftIosWebView? {
        val view = slot.take()
        if (view == null) {
            if (!slot.isEmpty) raftLogInfo(LOG_TAG, "webview_spare result=not_ready")
            return null
        }
        view.navigationDelegate = null
        warmupDelegate = null
        raftLogInfo(LOG_TAG, "webview_spare result=taken idleMs=${readyAt?.elapsedNow()?.inWholeMilliseconds ?: -1L}")
        readyAt = null
        if (installed) refillLater(REFILL_DELAY_SECONDS)
        return view
    }

    private fun refillLater(delaySeconds: Double) {
        if (!slot.isEmpty || timer != null) return
        timer =
            NSTimer.scheduledTimerWithTimeInterval(delaySeconds, repeats = false) { _ ->
                timer = null
                fill()
            }
    }

    private fun fill() {
        if (!slot.isEmpty) return
        // A background launch (a push, a background fetch) makes nothing; the next activation does.
        if (UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateActive) return
        val started = TimeSource.Monotonic.markNow()
        runCatching {
            val view =
                RaftIosWebView(
                    frame = CGRectMake(0.0, 0.0, 0.0, 0.0),
                    configuration = raftIosWebViewConfiguration(ephemeral = false, allowScripts = true),
                )
            // Transparent before its blank document paints, as a page's own new WKWebView is
            // (RaftIosSandboxWebView.applyBackground): no white layer left over for the page.
            view.opaque = false
            view.backgroundColor = UIColor.clearColor
            view.scrollView.backgroundColor = UIColor.clearColor
            val generation = slot.put(view)
            val delegate = RaftIosWebViewSpareWarmupDelegate { ended ->
                slot.markReady(generation)
                readyAt = TimeSource.Monotonic.markNow()
                raftLogInfo(LOG_TAG, "webview_spare result=ready load=$ended elapsedMs=${started.elapsedNow().inWholeMilliseconds}")
            }
            warmupDelegate = delegate
            view.navigationDelegate = delegate
            // An empty document starts the web content process; the page's load replaces it, and
            // the host does not count it as history (RaftIosSandboxWebView.canGoBack).
            view.loadHTMLString("", baseURL = null)
        }.onSuccess {
            raftLogInfo(LOG_TAG, "webview_spare result=created elapsedMs=${started.elapsedNow().inWholeMilliseconds}")
        }.onFailure { error ->
            raftLogWarn(LOG_TAG, "webview_spare result=failed errorType=${error::class.simpleName ?: "unknown"}")
        }
    }

    internal fun drop(reason: String) {
        timer?.invalidate()
        timer = null
        if (slot.drop()) raftLogInfo(LOG_TAG, "webview_spare result=dropped reason=$reason")
    }

    private fun retire(view: WKWebView) {
        view.navigationDelegate = null
        view.stopLoading()
        warmupDelegate = null
    }
}

/** Hears the end of the spare's blank warm-up load ([onEnded] once: `finished` / `failed`). */
private class RaftIosWebViewSpareWarmupDelegate(
    private val onEnded: (String) -> Unit,
) : NSObject(), WKNavigationDelegateProtocol {
    private var ended = false

    private fun end(how: String) {
        if (ended) return
        ended = true
        onEnded(how)
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) = end("finished")

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) = end("failed")

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) = end("failed")
}
