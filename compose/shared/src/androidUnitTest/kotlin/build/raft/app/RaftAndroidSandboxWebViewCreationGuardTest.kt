package build.raft.app

import android.app.Activity
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import build.raft.webcontainer.ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON
import build.raft.webcontainer.ANDROID_WEBVIEW_PROVIDER_UNAVAILABLE_REASON
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Hands 1c102e84: verifies that [RaftAndroidSandboxWebView] catches Chromium `AwDataDirLock` and
 * provider startup failures during initial construction and renderer-gone recreation without
 * crashing, retries non-blockingly, refuses keep-alive parking while unavailable, and recovers on
 * user Reload.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftAndroidSandboxWebViewCreationGuardTest {
    private val testUrl = "https://app.raft.build/artifacts/sandbox-lock-test"
    private val createdHosts = mutableListOf<RaftAndroidSandboxWebView>()

    @Before
    fun setUp() {
        RaftWebViewRendererGone.resetForTest()
        RaftAndroidWebViewKeepAlive.drop("test_setup")
    }

    @After
    fun tearDown() {
        for (host in createdHosts) {
            host.destroy()
        }
        createdHosts.clear()
        RaftAndroidWebViewKeepAlive.drop("test_cleanup")
        RaftWebViewRendererGone.resetForTest()
    }

    private fun dataDirLockException(): RuntimeException =
        RuntimeException(
            "Using WebView from more than one process at once with the same data directory is not supported. " +
                "https://crbug.com/558377 : Current process build.raft.app (pid 24234), " +
                "lock owner build.raft.app (pid 18675) is a zombie",
        )

    private fun providerUnavailableException(): RuntimeException =
        RuntimeException("MissingWebViewPackageException: WebView package updating")

    private fun testConfig(
        url: String = testUrl,
        keepAliveKey: String? = "artifact:sandbox-lock",
    ): RaftWebViewConfig =
        RaftWebViewConfig(
            url = url,
            allowScripts = false,
            allowNavigation = false,
            domStorageEnabled = false,
            useWideViewPort = false,
            cacheEnabled = true,
            ephemeral = false,
            injectedJavaScript = "",
            allowedNavigationSchemes = setOf("https"),
            hostEventsEnabled = false,
            mainFrameOrigin = "https://app.raft.build",
            keepAliveKey = keepAliveKey,
        )

    @Test
    fun dataDirLockDuringInitRetriesAndLoadsConfiguredUrlOnceLockClears() {
        val failures = mutableListOf<String>()
        var attempts = 0
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val host =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents().apply { onLoadFailure = { failures += it } },
                webViewFactory = { ctx ->
                    attempts += 1
                    if (attempts == 1) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(600L, 1_000L),
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        host.applyConfig(testConfig())

        assertEquals(1, attempts)
        assertFalse(host.hasLiveWebView)
        assertTrue(host.isWebViewInitRetryScheduled)
        assertTrue(failures.isEmpty())
        assertFalse(RaftAndroidWebViewKeepAlive.park(host), "host awaiting WebView init must not park")

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(650))

        assertEquals(2, attempts)
        assertTrue(host.hasLiveWebView)
        assertFalse(host.isWebViewInitRetryScheduled)
        assertTrue(failures.isEmpty())
        val attached = host.getChildAt(0) as WebView
        assertEquals(testUrl, shadowOf(attached).lastLoadedUrl)
    }

    @Test
    fun dataDirLockExhaustionEmitsLoadFailureAndReloadRecovers() {
        val failures = mutableListOf<String>()
        var attempts = 0
        var shouldFail = true
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val host =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents().apply { onLoadFailure = { failures += it } },
                webViewFactory = { ctx ->
                    attempts += 1
                    if (shouldFail) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L, 700L),
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        val config = testConfig()
        host.applyConfig(config)
        val webController = RaftWebViewController()
        host.bindController(webController)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(550))
        assertEquals(2, attempts)
        assertTrue(failures.isEmpty())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(750))
        assertEquals(3, attempts)
        assertFalse(host.hasLiveWebView)
        assertFalse(host.isWebViewInitRetryScheduled)
        assertTrue(host.mainFrameLoadFailed)
        assertEquals(listOf(ANDROID_WEBVIEW_DATA_DIR_LOCK_REASON), failures)
        assertFalse(RaftAndroidWebViewKeepAlive.park(host))

        // Recomposition with same config does not re-fail or re-invoke factory.
        host.applyConfig(config)
        assertEquals(3, attempts)
        assertEquals(1, failures.size)

        // Reload retries WebView construction fresh and loads the document.
        shouldFail = false
        webController.reload()
        assertEquals(4, attempts)
        assertTrue(host.hasLiveWebView)
        assertFalse(host.mainFrameLoadFailed)
        assertEquals(testUrl, shadowOf(host.getChildAt(0) as WebView).lastLoadedUrl)
    }

    @Test
    fun nonLockProviderFailureReportsOnceOnApplyConfigAndRecoversOnReload() {
        val failures = mutableListOf<String>()
        var attempts = 0
        var shouldFail = true
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val host =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents().apply { onLoadFailure = { failures += it } },
                webViewFactory = { ctx ->
                    attempts += 1
                    if (shouldFail) throw providerUnavailableException()
                    WebView(ctx)
                },
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        val config = testConfig()
        val webController = RaftWebViewController()
        host.bindController(webController)

        host.applyConfig(config)
        assertEquals(1, attempts)
        assertEquals(listOf(ANDROID_WEBVIEW_PROVIDER_UNAVAILABLE_REASON), failures)

        // Second applyConfig with same URL must not re-invoke factory or duplicate failure.
        host.applyConfig(config)
        assertEquals(1, attempts)
        assertEquals(1, failures.size)

        shouldFail = false
        webController.reload()
        assertEquals(2, attempts)
        assertTrue(host.hasLiveWebView)
        assertEquals(testUrl, shadowOf(host.getChildAt(0) as WebView).lastLoadedUrl)
    }

    @Test
    fun dataDirLockDuringRenderProcessGoneRecreationRecoversAndDestroyCancelsPendingRetry() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()

        // 1. RenderProcessGone recreation encountering AwDataDirLock retries and recovers.
        var attempts = 0
        val host =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents(),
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
        host.applyConfig(testConfig(keepAliveKey = null))

        val initialWebView = host.getChildAt(0) as WebView
        val detail =
            object : RenderProcessGoneDetail() {
                override fun didCrash(): Boolean = true

                override fun rendererPriorityAtExit(): Int = WebView.RENDERER_PRIORITY_BOUND
            }
        assertTrue(shadowOf(initialWebView).webViewClient.onRenderProcessGone(initialWebView, detail))
        assertEquals(2, attempts)
        assertFalse(host.hasLiveWebView)
        assertTrue(host.isWebViewInitRetryScheduled)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(550))
        assertEquals(3, attempts)
        assertTrue(host.hasLiveWebView)
        assertEquals(testUrl, shadowOf(host.getChildAt(0) as WebView).lastLoadedUrl)

        // 2. destroy() cancels pending retry cleanly.
        var destroyedAttempts = 0
        val destroyedHost =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents(),
                webViewFactory = {
                    destroyedAttempts += 1
                    throw dataDirLockException()
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L),
            )
        assertEquals(1, destroyedAttempts)
        assertTrue(destroyedHost.isWebViewInitRetryScheduled)
        destroyedHost.destroy()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(1, destroyedAttempts)
    }

    @Test
    fun stopPreventsRecompositionRetryAndDetachedOrHiddenWindowDefersUntilVisible() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val container = android.widget.FrameLayout(activity)
        activity.setContentView(container)
        controller.start().resume().visible()

        // 1. Explicit COMMAND_STOP while retry is pending must not be undone by recomposition applyConfig.
        var stopAttempts = 0
        val stopHost =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents(),
                webViewFactory = { ctx ->
                    stopAttempts += 1
                    if (stopAttempts == 1) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L),
            )
        createdHosts += stopHost
        container.addView(stopHost)
        shadowOf(Looper.getMainLooper()).idle()
        val config = testConfig(keepAliveKey = null)
        val stopController = RaftWebViewController()
        stopHost.bindController(stopController)
        stopHost.applyConfig(config)
        assertEquals(1, stopAttempts)
        assertTrue(stopHost.isWebViewInitRetryScheduled)

        stopController.stop()
        assertFalse(stopHost.isWebViewInitRetryScheduled)
        // Recomposition with unchanged config must keep the view stopped.
        stopHost.applyConfig(config)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(1, stopAttempts)
        assertFalse(stopHost.hasLiveWebView)

        // Explicit Reload recovers cleanly.
        stopController.reload()
        assertEquals(2, stopAttempts)
        assertTrue(stopHost.hasLiveWebView)
        assertEquals(testUrl, shadowOf(stopHost.getChildAt(0) as WebView).lastLoadedUrl)

        // 2. Detached / hidden window defers pending retry until re-attached and visible.
        var bgAttempts = 0
        val bgHost =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents(),
                webViewFactory = { ctx ->
                    bgAttempts += 1
                    if (bgAttempts == 1) throw dataDirLockException()
                    WebView(ctx)
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L),
            )
        createdHosts += bgHost
        bgHost.applyConfig(config)
        // Not attached yet -> timer fires and defers until attached + visible.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(1, bgAttempts)
        assertTrue(bgHost.isWebViewInitRetryScheduled)

        container.addView(bgHost)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, bgAttempts)
        assertTrue(bgHost.hasLiveWebView)
        assertEquals(testUrl, shadowOf(bgHost.getChildAt(0) as WebView).lastLoadedUrl)

        // 3. Switching to IsolatedThirdParty without MULTI_PROFILE cancels pending init retry.
        var isoAttempts = 0
        val isoHost =
            RaftAndroidSandboxWebView(
                context = activity,
                events = RaftWebViewEvents(),
                supportsMultiProfile = { false },
                webViewFactory = {
                    isoAttempts += 1
                    throw dataDirLockException()
                },
                dataDirLockRetryDelaysMs = longArrayOf(500L),
            )
        createdHosts += isoHost
        container.addView(isoHost)
        shadowOf(Looper.getMainLooper()).idle()
        isoHost.applyConfig(
            config.copy(storagePartition = RaftWebViewStoragePartition.IsolatedThirdParty),
        )
        assertFalse(isoHost.isWebViewInitRetryScheduled)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(1, isoAttempts)
    }
}
