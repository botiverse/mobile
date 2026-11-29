package build.raft.webcontainer

import android.app.Activity
import android.content.MutableContextWrapper
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.pool.WebContainerPoolKey
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.pool.WebContainerTelemetrySink
import build.raft.webcontainer.resilience.WebContainerPhase
import build.raft.webcontainer.resilience.WebContainerWatchdogPolicy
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

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidWebContainerWatchdogLifecycleTest {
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

    private fun createAttachedHost(
        events: WebContainerEvents,
        config: WebContainerConfig =
            WebContainerConfig(
                url = "https://app.raft.build/oauth-handoff",
                allowScripts = false,
            ),
        policy: WebContainerWatchdogPolicy =
            WebContainerWatchdogPolicy(
                stallTimeoutMs = 15_000L,
                blankProbeDelayMs = 1_500L,
            ),
        telemetrySink: WebContainerTelemetrySink? = null,
    ): Pair<Activity, WebContainerAndroidView> {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events = events,
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = telemetrySink,
                fileChooser = null,
                watchdogPolicy = policy,
                nowMs = SystemClock::uptimeMillis,
            )
        createdHosts += host
        activity.setContentView(host)
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(34))
        return activity to host
    }

    @Test
    fun windowVisibilityGonePausesWatchdogAndVisibleResumesRemainingBudget() {
        val terminalErrors = mutableListOf<String>()
        val events = WebContainerEvents(onWatchdogTerminalError = { terminalErrors += it })
        val (_, host) = createAttachedHost(events)
        val webView = host.getChildAt(0) as WebView

        // Start a main-frame load and spend 5s in foreground (10s stall budget remaining).
        assertFalse(
            host.isWatchdogBackgrounded,
            "attached=${host.isAttachedToWindow} winVis=${host.windowVisibility} bg=${host.isWatchdogBackgrounded} sched=${host.isWatchdogTickScheduled} hostVis=${host.visibility} decorVis=${host.rootView.visibility}",
        )
        assertTrue(host.isWatchdogTickScheduled, "attached visible host must schedule watchdog ticks")
        shadowOf(webView).webViewClient.onPageStarted(webView, "https://app.raft.build/oauth-handoff", null)
        assertEquals(WebContainerPhase.Loading, host.watchdogPhase, "onPageStarted must enter Loading phase")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertTrue(terminalErrors.isEmpty())

        // Window goes invisible/backgrounded (e.g. OAuth browser handoff or screen lock) for 60s.
        host.dispatchWindowVisibilityChanged(View.GONE)
        assertTrue(host.isWatchdogBackgrounded, "View.GONE must pause watchdog")
        assertFalse(host.isWatchdogTickScheduled, "View.GONE must cancel scheduled watchdog tick")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertTrue(terminalErrors.isEmpty(), "watchdog must not fire load_stall_timeout while window is GONE")

        // Return to visible window (including duplicate VISIBLE signal): background dwell excluded.
        host.dispatchWindowVisibilityChanged(View.VISIBLE)
        host.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertFalse(host.isWatchdogBackgrounded, "View.VISIBLE must resume watchdog")
        assertTrue(host.isWatchdogTickScheduled, "View.VISIBLE must re-schedule watchdog tick")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
        assertTrue(terminalErrors.isEmpty(), "remaining foreground budget must not expire prematurely after resume")

        // Exceed remaining foreground budget -> watchdog resumes and fires load_stall_timeout once.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(
            listOf("load_stall_timeout"),
            terminalErrors,
            "attached=${host.isAttachedToWindow} winVis=${host.windowVisibility} phase=${host.watchdogPhase} bg=${host.isWatchdogBackgrounded} sched=${host.isWatchdogTickScheduled} t=${SystemClock.uptimeMillis()}",
        )
    }

    @Test
    fun windowVisibilityGoneSuppressesDomProbeUntilForegroundDelayElapses() {
        val probeResults = mutableListOf<Boolean?>()
        val terminalErrors = mutableListOf<String>()
        val events =
            WebContainerEvents(
                onContentProbe = { probeResults += it },
                onWatchdogTerminalError = { terminalErrors += it },
            )
        val (_, host) = createAttachedHost(events)
        val webView = host.getChildAt(0) as WebView
        val client = shadowOf(webView).webViewClient

        client.onPageStarted(webView, "https://app.raft.build/oauth-handoff", null)
        client.onPageFinished(webView, "https://app.raft.build/oauth-handoff")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertTrue(probeResults.isEmpty())

        // Hide window before blankProbeDelayMs (1500ms) finishes and dwell for 30s.
        host.dispatchWindowVisibilityChanged(View.GONE)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertTrue(probeResults.isEmpty(), "DOM probe must not run while window is GONE")
        assertTrue(terminalErrors.isEmpty())

        // Resume visible window: probe waits for remaining ~1000ms of foreground delay then runs once.
        host.dispatchWindowVisibilityChanged(View.VISIBLE)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertTrue(probeResults.isEmpty())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(1, probeResults.size)
        assertTrue(terminalErrors.isEmpty())
    }

    @Test
    fun keepAliveParkAndReattachPreservesWatchdogForegroundBudget() {
        val terminalErrors = mutableListOf<String>()
        val events = WebContainerEvents(onWatchdogTerminalError = { terminalErrors += it })
        val config =
            WebContainerConfig(
                url = "https://app.raft.build/kept-page",
                allowScripts = false,
                keepAliveKey = "watchdog-bg-test",
            )
        val (activity, host) = createAttachedHost(events, config = config)
        val webView = host.getChildAt(0) as WebView

        shadowOf(webView).webViewClient.onPageStarted(webView, config.url, null)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))

        // Park for keep-alive and idle 60s off-window -> zero false stall errors.
        host.detachForKeepAlive()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertTrue(terminalErrors.isEmpty())

        // Re-attach from keep-alive back into a visible Activity window.
        host.attachFromKeepAlive(
            hostContext = activity,
            nextEvents = events,
            nextRegistry = JsbRegistry.Empty,
            nextInterceptor = null,
            nextTelemetry = null,
            nextFileChooser = null,
        )
        activity.setContentView(host)
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertTrue(terminalErrors.isEmpty(), "parked keep-alive dwell must not consume stall budget")

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(
            listOf("load_stall_timeout"),
            terminalErrors,
            "attached=${host.isAttachedToWindow} winVis=${host.windowVisibility} phase=${host.watchdogPhase} bg=${host.isWatchdogBackgrounded} sched=${host.isWatchdogTickScheduled} t=${SystemClock.uptimeMillis()}",
        )
    }

    @Test
    fun renderProcessGoneEmitsPriorityParkedAndEngineForForegroundAndParkedContainers() {
        val telemetry = mutableListOf<WebContainerTelemetryEvent>()
        val terminalErrors = mutableListOf<String>()
        val config =
            WebContainerConfig(
                url = "https://app.raft.build/artifacts/t1",
                surfaceId = "artifact_viewer",
                isolationScope = WebIsolationScope.Default,
                allowScripts = false,
                keepAliveKey = "rp-telemetry-test",
            )
        val (_, host) =
            createAttachedHost(
                events = WebContainerEvents(onWatchdogTerminalError = { terminalErrors += it }),
                config = config,
                telemetrySink = WebContainerTelemetrySink { telemetry += it },
            )
        val webView = host.getChildAt(0) as WebView
        val client = shadowOf(webView).webViewClient
        client.onPageStarted(webView, config.url, null)
        client.onPageFinished(webView, config.url)

        val fgCrash =
            object : RenderProcessGoneDetail() {
                override fun didCrash(): Boolean = true

                override fun rendererPriorityAtExit(): Int = WebView.RENDERER_PRIORITY_IMPORTANT
            }
        assertTrue(client.onRenderProcessGone(webView, fgCrash))
        val fgEvent = telemetry.filterIsInstance<WebContainerTelemetryEvent.RenderProcessGone>().single()
        assertEquals("artifact_viewer", fgEvent.surfaceId)
        assertTrue(fgEvent.didCrash)
        assertTrue(fgEvent.recovered)
        assertEquals(1, fgEvent.attempt)
        assertEquals(WebView.RENDERER_PRIORITY_IMPORTANT, fgEvent.rendererPriorityAtExit)
        assertFalse(fgEvent.parked)
        assertEquals("android_webview", fgEvent.engine)

        // Park the recreated view in the real keep-alive pool and verify parked renderer death
        // evicts & destroys it cleanly while emitting parked=true and PoolEvent("dropped").
        val sink = WebContainerTelemetrySink { telemetry += it }
        assertTrue(WebContainerAndroidKeepAlive.park(host, telemetrySink = sink))
        assertTrue(WebContainerAndroidKeepAlive.keptDocument(config.keepAliveKey!!) != null)
        telemetry.clear()
        val parkedView = host.getChildAt(0) as WebView
        val parkedKill =
            object : RenderProcessGoneDetail() {
                override fun didCrash(): Boolean = false

                override fun rendererPriorityAtExit(): Int = WebView.RENDERER_PRIORITY_WAIVED
            }
        assertTrue(shadowOf(parkedView).webViewClient.onRenderProcessGone(parkedView, parkedKill))
        val parkedEvent = telemetry.filterIsInstance<WebContainerTelemetryEvent.RenderProcessGone>().single()
        assertFalse(parkedEvent.didCrash)
        assertTrue(parkedEvent.recovered)
        assertEquals(0, parkedEvent.attempt)
        assertEquals(WebView.RENDERER_PRIORITY_WAIVED, parkedEvent.rendererPriorityAtExit)
        assertTrue(parkedEvent.parked)
        assertEquals("android_webview", parkedEvent.engine)
        val droppedPool = telemetry.filterIsInstance<WebContainerTelemetryEvent.PoolEvent>().single()
        assertEquals("dropped", droppedPool.action)
        assertEquals("android_webview", droppedPool.engine)
        assertTrue(WebContainerAndroidKeepAlive.keptDocument(config.keepAliveKey!!) == null)
        assertTrue(shadowOf(parkedView).wasDestroyCalled())
        assertTrue(terminalErrors.isEmpty())
    }

    @Test
    fun windowVisibilityGonePausesWebViewAndVisibleResumes() {
        val (_, host) = createAttachedHost(WebContainerEvents())
        val webView = host.getChildAt(0) as WebView
        val client = shadowOf(webView).webViewClient
        client.onPageStarted(webView, "https://app.raft.build/oauth-handoff", null)
        client.onPageFinished(webView, "https://app.raft.build/oauth-handoff")

        assertFalse(host.isWebViewPaused, "foreground visible WebView must start unpaused")
        assertFalse(shadowOf(webView).wasOnPauseCalled())

        host.dispatchWindowVisibilityChanged(View.GONE)
        assertTrue(host.isWebViewPaused, "View.GONE must pause WebView")
        assertTrue(shadowOf(webView).wasOnPauseCalled())

        host.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertFalse(host.isWebViewPaused, "View.VISIBLE must resume WebView")
        assertTrue(shadowOf(webView).wasOnResumeCalled())

        host.dispatchWindowVisibilityChanged(View.INVISIBLE)
        assertTrue(host.isWebViewPaused, "View.INVISIBLE must pause WebView")

        host.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertFalse(host.isWebViewPaused, "returning to View.VISIBLE must resume WebView again")
    }

    @Test
    fun prewarmStaysUnpausedUntilFinishedThenPausesAndResumesOnTapAheadOrReattach() {
        val url = "https://app.raft.build/artifacts/prewarm-1"
        val key = "pause-prewarm-test"
        val config =
            WebContainerConfig(
                url = url,
                isolationScope = WebIsolationScope.Default,
                allowScripts = true,
                keepAliveKey = key,
                isDarkTheme = false,
                navigationPolicy =
                    WebNavigationPolicy(
                        allowNavigation = true,
                        allowedSchemes = setOf("https"),
                        lockedMainFrameOrigin = WebContainerOrigin("https", "app.raft.build"),
                    ),
            )
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(34))

        // Verify prewarm stays unpaused while load is in flight, then pauses immediately on onPageFinished.
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config.copy(keepAliveKey = "$key-direct"),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                fileChooser = null,
                nowMs = SystemClock::uptimeMillis,
            )
        createdHosts += host
        val webView = host.getChildAt(0) as WebView
        val client = shadowOf(webView).webViewClient

        assertTrue(WebContainerAndroidKeepAlive.park(host))
        assertTrue(host.isLoadInFlight(), "newly prewarmed parked view must still have load in flight")
        assertFalse(host.isWebViewPaused, "in-flight parked prewarm must stay unpaused until loaded")

        client.onPageStarted(webView, url, null)
        assertFalse(host.isWebViewPaused, "prewarm must remain unpaused while main frame loads")
        client.onPageFinished(webView, url)
        assertTrue(host.isWebViewPaused, "parked prewarm must pause immediately after onPageFinished")
        assertTrue(shadowOf(webView).wasOnPauseCalled())

        // Tap-ahead evaluateInTopDocument resumes the parked WebView without pause/resume flicker on take.
        assertTrue(
            host.evaluateInTopDocument(
                expectedOrigin = WebContainerOrigin("https", "app.raft.build"),
                script = "window.__nav = 1;",
            ),
        )
        assertFalse(host.isWebViewPaused, "evaluateInTopDocument must resume a paused parked WebView")
        assertTrue(shadowOf(webView).wasOnResumeCalled())

        // Parking a loaded view pauses it immediately; taking + reattaching resumes on attach.
        val loadedKey = "$key-loaded"
        val (reattachActivity, loadedHost) =
            createAttachedHost(
                events = WebContainerEvents(),
                config = config.copy(keepAliveKey = loadedKey),
            )
        val loadedWebView = loadedHost.getChildAt(0) as WebView
        val loadedClient = shadowOf(loadedWebView).webViewClient
        loadedClient.onPageStarted(loadedWebView, url, null)
        loadedClient.onPageFinished(loadedWebView, url)
        assertFalse(loadedHost.isWebViewPaused)

        assertTrue(WebContainerAndroidKeepAlive.park(loadedHost))
        assertTrue(loadedHost.isWebViewPaused, "parking a finished WebView must pause immediately")
        assertTrue(shadowOf(loadedWebView).wasOnPauseCalled())

        val taken =
            WebContainerAndroidKeepAlive.take(
                key = WebContainerPoolKey(loadedKey, WebIsolationScope.Default, isDarkTheme = false),
                hostContext = reattachActivity,
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                fileChooser = null,
                incomingConfig = config.copy(keepAliveKey = loadedKey),
            )
        assertTrue(taken === loadedHost)
        reattachActivity.setContentView(loadedHost)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(loadedHost.isWebViewPaused, "reattaching a taken WebView to a visible window must resume it")
        assertTrue(shadowOf(loadedWebView).wasOnResumeCalled())
    }
}
