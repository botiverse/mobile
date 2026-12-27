package build.raft.webcontainer

import android.app.Activity
import android.content.MutableContextWrapper
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.pool.WebContainerTelemetrySink
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Hands 1c102e84: guards real user-facing `WebView(context)` construction against Chromium's
 * `AwDataDirLock` (immediately after a previous process exits) and provider-unavailable failures,
 * verifying non-blocking retries, foreground gating, teardown cancellation, and recoverable reload.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidWebViewCreationGuardTest {
    private val createdHosts = mutableListOf<WebContainerAndroidView>()

    @Before
    fun setUp() {
        WebContainerAndroidKeepAlive.clearAll()
    }

    @After
    fun tearDown() {
        for (host in createdHosts) {
            host.destroy()
        }
        createdHosts.clear()
        WebContainerAndroidKeepAlive.clearAll()
    }

    private fun dataDirLockException(): RuntimeException =
        RuntimeException(
            "Using WebView from more than one process at once with the same data directory is not supported. " +
                "https://crbug.com/558377 : Current process build.raft.app (pid 24234), " +
                "lock owner build.raft.app (pid 18675) is a zombie",
        )

    private fun providerUnavailableException(): RuntimeException =
        RuntimeException("MissingWebViewPackageException: Failed to load WebView provider: No WebView installed")

    private fun defaultConfig(
        url: String = "https://app.raft.build/artifacts/test",
        keepAliveKey: String? = null,
    ): WebContainerConfig =
        WebContainerConfig(
            url = url,
            allowScripts = false,
            keepAliveKey = keepAliveKey,
        )

    @Test
    fun exceptionClassificationAndRecentExitBackoffCalculation() {
        assertTrue(isAndroidWebViewDataDirLockException(dataDirLockException()))
        assertEquals(ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON, classifyAndroidWebViewCreationFailure(dataDirLockException()))

        // Wrapped cause chain with AwDataDirLock stack frame only (no message text).
        val frameOnly =
            RuntimeException("lock busy").apply {
                stackTrace =
                    arrayOf(
                        StackTraceElement("org.chromium.android_webview.AwDataDirLock", "a", "AwDataDirLock.java", 42),
                    )
            }
        val wrapped = IllegalStateException("outer", frameOnly)
        assertTrue(isAndroidWebViewDataDirLockException(wrapped))
        assertEquals(ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON, classifyAndroidWebViewCreationFailure(wrapped))

        // Suppressed exception detection and cycle safety.
        val withSuppressed = RuntimeException("wrapper").apply { addSuppressed(dataDirLockException()) }
        assertTrue(isAndroidWebViewDataDirLockException(withSuppressed))

        assertFalse(isAndroidWebViewDataDirLockException(providerUnavailableException()))
        assertEquals(
            ANDROID_WEBVIEW_PROVIDER_UNAVAILABLE_REASON,
            classifyAndroidWebViewCreationFailure(providerUnavailableException()),
        )
        // Non-lock storage I/O error thrown from AwDataDirLock must not be misclassified as a lock race.
        val diskFullFromLock =
            RuntimeException("Cannot create lock file: ENOSPC (No space left on device)").apply {
                stackTrace =
                    arrayOf(
                        StackTraceElement("org.chromium.android_webview.AwDataDirLock", "lock", "AwDataDirLock.java", 55),
                    )
            }
        assertFalse(isAndroidWebViewDataDirLockException(diskFullFromLock))
        assertEquals(ANDROID_WEBVIEW_INIT_FAILED_REASON, classifyAndroidWebViewCreationFailure(diskFullFromLock))

        val packageNotFound =
            android.content.pm.PackageManager.NameNotFoundException("com.google.android.webview")
        assertEquals(
            ANDROID_WEBVIEW_PROVIDER_UNAVAILABLE_REASON,
            classifyAndroidWebViewCreationFailure(packageNotFound),
        )
        assertEquals(
            ANDROID_WEBVIEW_INIT_FAILED_REASON,
            classifyAndroidWebViewCreationFailure(IllegalStateException("generic boom")),
        )

        // Recent process exit backoff boundaries.
        assertEquals(2_720L, computeRecentProcessExitBackoffMillis(lastExitTimestampMillis = 10_000L, nowMillis = 11_280L))
        assertEquals(4_000L, computeRecentProcessExitBackoffMillis(lastExitTimestampMillis = 10_000L, nowMillis = 10_000L))
        assertEquals(0L, computeRecentProcessExitBackoffMillis(lastExitTimestampMillis = 10_000L, nowMillis = 14_000L))
        assertEquals(0L, computeRecentProcessExitBackoffMillis(lastExitTimestampMillis = 10_000L, nowMillis = 9_500L))
        assertEquals(0L, computeRecentProcessExitBackoffMillis(lastExitTimestampMillis = 0L, nowMillis = 10_000L))
        assertEquals(0L, computeRecentProcessExitBackoffMillis(lastExitTimestampMillis = -1L, nowMillis = 10_000L))
    }

    @Test
    fun dataDirLockOnInitialConstructionRetriesAndLoadsOnceLockClears() {
        val failures = mutableListOf<String>()
        val telemetry = mutableListOf<WebContainerTelemetryEvent>()
        val navStates = mutableListOf<WebNavigationState>()
        var attempts = 0
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val config = defaultConfig(keepAliveKey = "artifact:lock-retry")
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events =
                    WebContainerEvents(
                        onLoadFailure = { failures += it },
                        onNavigationStateChange = { navStates += it },
                    ),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = WebContainerTelemetrySink { telemetry += it },
                nowMs = SystemClock::uptimeMillis,
                webViewFactory = { ctx ->
                    attempts += 1
                    if (attempts == 1) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(800L, 1_200L),
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()

        assertEquals(1, attempts)
        assertFalse(host.hasLiveWebView)
        assertTrue(host.isWebViewInitRetryScheduled)
        assertFalse(host.isHealthy(), "host without a live WebView must not be eligible for keep-alive parking")
        assertTrue(failures.isEmpty())
        assertTrue(telemetry.isEmpty())
        assertTrue(navStates.last().isLoading)

        // CheckBeforeUnload fails open immediately while WebView is absent.
        var settledBeforeUnload: Boolean? = null
        val webController = WebContainerController()
        host.bindController(webController)
        assertTrue(webController.checkBeforeUnload(WebBeforeUnloadCheck { settledBeforeUnload = it }))
        assertEquals(false, settledBeforeUnload)

        // Advance past first backoff delay -> second attempt constructs WebView and loads configured URL.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(850))

        assertEquals(2, attempts)
        assertTrue(host.hasLiveWebView)
        assertFalse(host.isWebViewInitRetryScheduled)
        assertTrue(host.isHealthy())
        assertTrue(failures.isEmpty())
        val attached = host.getChildAt(0) as WebView
        assertEquals(config.url, shadowOf(attached).lastLoadedUrl)
    }

    @Test
    fun dataDirLockExhaustionEmitsRecoverableFailureAndReloadRecovers() {
        val failures = mutableListOf<String>()
        val telemetry = mutableListOf<WebContainerTelemetryEvent>()
        var attempts = 0
        var shouldFail = true
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val config = defaultConfig(keepAliveKey = "artifact:lock-exhaust")
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events = WebContainerEvents(onLoadFailure = { failures += it }),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = WebContainerTelemetrySink { telemetry += it },
                nowMs = SystemClock::uptimeMillis,
                webViewFactory = { ctx ->
                    attempts += 1
                    if (shouldFail) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(800L, 1_200L),
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        val webController = WebContainerController()
        host.bindController(webController)

        // Exhaust attempt 1 (800ms) and attempt 2 (1200ms) -> total 3 attempts.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(850))
        assertEquals(2, attempts)
        assertTrue(failures.isEmpty())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_250))

        assertEquals(3, attempts)
        assertFalse(host.hasLiveWebView)
        assertFalse(host.isWebViewInitRetryScheduled)
        assertFalse(host.isHealthy())
        assertEquals(listOf(ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON), failures)
        val startupFailed = telemetry.filterIsInstance<WebContainerTelemetryEvent.StartupFailed>().single()
        assertEquals(ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON, startupFailed.reason)
        assertEquals(ANDROID_WEBVIEW_ENGINE, startupFailed.engine)

        // Unhealthy host must not park into keep-alive.
        assertFalse(WebContainerAndroidKeepAlive.park(host))

        // Recomposition with identical config must not re-emit failure or loop factory calls.
        host.applyConfig(config)
        assertEquals(3, attempts)
        assertEquals(1, failures.size)

        // User taps Reload once lock clears -> recovers cleanly and loads the page.
        shouldFail = false
        webController.reload()
        assertEquals(4, attempts)
        assertTrue(host.hasLiveWebView)
        assertTrue(host.isHealthy())
        val attached = host.getChildAt(0) as WebView
        assertEquals(config.url, shadowOf(attached).lastLoadedUrl)
    }

    @Test
    fun nonLockProviderFailureFailsImmediatelyWithoutRetryAndRecoversOnReload() {
        val failures = mutableListOf<String>()
        var attempts = 0
        var shouldFail = true
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val config = defaultConfig()
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events = WebContainerEvents(onLoadFailure = { failures += it }),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                nowMs = SystemClock::uptimeMillis,
                webViewFactory = { ctx ->
                    attempts += 1
                    if (shouldFail) throw providerUnavailableException()
                    WebView(ctx)
                },
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        val webController = WebContainerController()
        host.bindController(webController)

        assertEquals(1, attempts)
        assertFalse(host.isWebViewInitRetryScheduled)
        assertEquals(listOf(ANDROID_WEBVIEW_PROVIDER_UNAVAILABLE_REASON), failures)

        // Simulated Compose update with the same config must not duplicate failure.
        host.applyConfig(config)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(1, attempts)
        assertEquals(1, failures.size)

        // Reload after provider update completes succeeds.
        shouldFail = false
        webController.reload()
        assertEquals(2, attempts)
        assertTrue(host.hasLiveWebView)
        assertEquals(config.url, shadowOf(host.getChildAt(0) as WebView).lastLoadedUrl)
    }

    @Test
    fun destroyCancelsPendingDataDirLockRetryAndBackgroundWindowDefersUntilVisible() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()

        // 1. destroy() cancels scheduled retry so zero further factory calls run.
        var destroyedAttempts = 0
        val destroyedHost =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = defaultConfig(),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                webViewFactory = {
                    destroyedAttempts += 1
                    throw dataDirLockException()
                },
                dataDirLockRetryDelaysMs = longArrayOf(800L, 1_200L),
            )
        assertEquals(1, destroyedAttempts)
        assertTrue(destroyedHost.isWebViewInitRetryScheduled)
        destroyedHost.destroy()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(1, destroyedAttempts)

        // 2. Backgrounded window defers retry until visible again.
        var bgAttempts = 0
        val bgHost =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = defaultConfig(),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                webViewFactory = { ctx ->
                    bgAttempts += 1
                    if (bgAttempts == 1) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(800L, 1_200L),
            )
        createdHosts += bgHost
        activity.setContentView(bgHost)
        controller.start().resume().visible()
        bgHost.dispatchWindowVisibilityChanged(View.GONE)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(1, bgAttempts, "must not construct WebView while window is hidden")
        assertTrue(bgHost.isWebViewInitRetryScheduled)

        bgHost.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertEquals(2, bgAttempts)
        assertTrue(bgHost.hasLiveWebView)
    }

    @Test
    fun dataDirLockDuringRenderProcessGoneRecreationRecoversWithoutCrashing() {
        val failures = mutableListOf<String>()
        var attempts = 0
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val config = defaultConfig()
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events = WebContainerEvents(onLoadFailure = { failures += it }),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                nowMs = SystemClock::uptimeMillis,
                webViewFactory = { ctx ->
                    attempts += 1
                    if (attempts == 2) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L),
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()

        val firstWebView = host.getChildAt(0) as WebView
        val client = shadowOf(firstWebView).webViewClient
        client.onPageStarted(firstWebView, config.url, null)
        client.onPageFinished(firstWebView, config.url)
        val detail =
            object : RenderProcessGoneDetail() {
                override fun didCrash(): Boolean = true

                override fun rendererPriorityAtExit(): Int = WebView.RENDERER_PRIORITY_BOUND
            }
        assertTrue(client.onRenderProcessGone(firstWebView, detail))
        assertEquals(2, attempts)
        assertFalse(host.hasLiveWebView)
        assertTrue(host.isWebViewInitRetryScheduled)
        assertTrue(failures.isEmpty())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(550))
        assertEquals(3, attempts)
        assertTrue(host.hasLiveWebView)
        assertEquals(config.url, shadowOf(host.getChildAt(0) as WebView).lastLoadedUrl)
    }

    @Test
    fun renderProcessGoneBeforeCommitEmitsSingleTerminalErrorWithoutEagerRetryAndReloadRecovers() {
        val failures = mutableListOf<String>()
        val terminalErrors = mutableListOf<String>()
        var attempts = 0
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val config = defaultConfig()
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events =
                    WebContainerEvents(
                        onLoadFailure = { failures += it },
                        onWatchdogTerminalError = { terminalErrors += it },
                    ),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                nowMs = SystemClock::uptimeMillis,
                webViewFactory = { ctx ->
                    attempts += 1
                    if (attempts == 2) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L),
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        val webController = WebContainerController()
        host.bindController(webController)

        // Crash during initial load (before commit): watchdog trips CrashedTerminal (!shouldRecover).
        // Even if recreating the replacement WebView throws AwDataDirLock, must not crash, schedule
        // spurious retries, emit duplicate onLoadFailure, or overwrite CrashedTerminal watchdog phase.
        val firstWebView = host.getChildAt(0) as WebView
        val detail =
            object : RenderProcessGoneDetail() {
                override fun didCrash(): Boolean = true

                override fun rendererPriorityAtExit(): Int = WebView.RENDERER_PRIORITY_BOUND
            }
        assertTrue(shadowOf(firstWebView).webViewClient.onRenderProcessGone(firstWebView, detail))
        assertEquals(2, attempts)
        assertFalse(host.hasLiveWebView)
        assertFalse(host.isWebViewInitRetryScheduled, "terminal crash must not schedule lock retries")
        assertTrue(failures.isEmpty(), "terminal crash must not emit duplicate onLoadFailure")
        assertEquals(listOf("render_process_crashed_during_load"), terminalErrors)
        assertEquals(build.raft.webcontainer.resilience.WebContainerPhase.CrashedTerminal, host.watchdogPhase)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(2, attempts)

        // User taps Reload -> constructs fresh WebView and loads URL cleanly.
        webController.reload()
        assertEquals(3, attempts)
        assertTrue(host.hasLiveWebView)
        assertEquals(config.url, shadowOf(host.getChildAt(0) as WebView).lastLoadedUrl)
    }

    @Test
    fun loadUrlWhileWebViewAbsentEnforcesFullFencePreservesTargetAcrossReloadAndDetachedViewDefersRetry() {
        val caughtUrls = mutableListOf<String>()
        val blockedUrls = mutableListOf<Pair<String, String>>()
        val navStates = mutableListOf<WebNavigationState>()
        var attempts = 0
        var shouldFail = true
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val config =
            WebContainerConfig(
                url = "https://app.raft.build/start",
                allowScripts = false,
                navigationPolicy =
                    WebNavigationPolicy(
                        allowNavigation = true,
                        allowedSchemes = setOf("https"),
                    ),
            )
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events =
                    WebContainerEvents(
                        onNavigationStateChange = { navStates += it },
                        onNavigationBlocked = { url, reason -> blockedUrls += url to reason },
                        catchesMainFrameNavigation = { ctx ->
                            if (ctx.url.contains("/oauth/authorize")) {
                                caughtUrls += ctx.url
                                true
                            } else {
                                false
                            }
                        },
                    ),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                nowMs = SystemClock::uptimeMillis,
                webViewFactory = { ctx ->
                    attempts += 1
                    if (shouldFail) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L),
            )
        createdHosts += host
        val container = android.widget.FrameLayout(activity)
        activity.setContentView(container)
        controller.start().resume().visible()

        // Host is NOT attached yet -> pending retry must defer rather than constructing while detached.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(1, attempts, "detached host must defer retry until attached and visible")
        assertTrue(host.isWebViewInitRetryScheduled)

        val webController = WebContainerController()
        host.bindController(webController)

        // Blocked scheme and caught OAuth URL via LoadUrl while webView == null must obey full fence.
        webController.loadUrl("javascript:alert(1)")
        assertEquals(1, blockedUrls.size)
        assertEquals("javascript:alert(1)", blockedUrls.single().first)
        assertFalse(navStates.last().isLoading)

        webController.loadUrl("https://app.raft.build/oauth/authorize?code=1")
        assertEquals(listOf("https://app.raft.build/oauth/authorize?code=1"), caughtUrls)
        assertFalse(navStates.last().isLoading)

        // Allowed LoadUrl target is preserved across retry exhaustion and restored by Reload.
        val nextTarget = "https://app.raft.build/deep/page"
        webController.loadUrl(nextTarget)
        assertEquals(nextTarget, navStates.last().url)

        // Attach to visible window -> deferred retry runs (attempt 2, still fails -> exhausted).
        container.addView(host)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, attempts)
        assertFalse(host.hasLiveWebView)

        // User taps Reload once lock clears -> loads nextTarget (not initial config.url).
        shouldFail = false
        webController.reload()
        assertEquals(3, attempts)
        assertTrue(host.hasLiveWebView)
        assertEquals(nextTarget, shadowOf(host.getChildAt(0) as WebView).lastLoadedUrl)
    }
}
