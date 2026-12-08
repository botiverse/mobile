@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.RaftWebSpanRecord
import build.raft.app.network.RaftTraceIds
import build.raft.webcontainer.WebContainerIosKeepAlive
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorDomain
import platform.UIKit.UIUserInterfaceStyle
import platform.WebKit.WKUserScript
import platform.WebKit.WKWebView
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * iOS counterpart of `RaftAndroidWebViewKeepAlivePrewarmYieldTest` covering both page-level
 * Artifact `WKWebView` prewarm (`/artifacts/raft-app-warm`) and the default production reuse pool
 * ([RaftIosWebViewKeepAlive] + [RaftIosSandboxWebView]).
 */
class RaftIosWebViewKeepAlivePrewarmIosTest {
    private val warmOrigin = "https://app.raft.build"
    private val envId = "https://api.raft.build/api"
    private val scope = RaftArtifactViewerScope(warmOrigin, envId, "user-1", "server-1")
    private val otherScope = RaftArtifactViewerScope(warmOrigin, envId, "user-2", "server-1")
    private val artifactA = ArtifactLinkTarget("pt_d65a0269-1111-4000-8000-000000000001")
    private val warmUrl = raftArtifactViewerWarmUrl(warmOrigin)
    private val artifactAUrl = raftArtifactViewerEmbeddedPageUrl(warmOrigin, artifactA)
    private val keepAliveKey = scope.keepAliveKey
    private val logs = mutableListOf<String>()
    private var fakeNowMs = 1_000L
    private var initialAppearance = RaftAppAppearance.Light

    private fun artifactConfig(
        url: String = warmUrl,
        key: String? = keepAliveKey,
        injectedJavaScript: String = "",
        ephemeral: Boolean = false,
        storagePartition: RaftWebViewStoragePartition? = null,
    ): RaftWebViewConfig =
        RaftWebViewConfig(
            url = url,
            allowScripts = true,
            allowNavigation = true,
            domStorageEnabled = true,
            useWideViewPort = false,
            cacheEnabled = true,
            ephemeral = ephemeral,
            injectedJavaScript = injectedJavaScript,
            allowedNavigationSchemes = setOf("http", "https"),
            hostEventsEnabled = false,
            mainFrameOrigin = warmOrigin,
            keepAliveKey = key,
            backgroundArgb = 0xFFFFFFFF.toInt(),
            persistBackgroundAfterPaint = true,
            diagnosticsSurface = RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE,
            allowPinchZoom = true,
            storagePartition = storagePartition,
        )

    @BeforeTest
    fun setUp() {
        initialAppearance = RaftAppThemeState.appearance
        RaftAppThemeState.apply(RaftAppAppearance.Light)
        RaftIosWebViewKeepAlive.clearAll("test_setup")
        WebContainerIosKeepAlive.clearAll()
        logs.clear()
        fakeNowMs = 1_000L
        RaftIosWebViewKeepAlive.nowMs = { fakeNowMs }
        RaftIosWebViewKeepAlive.logInfo = { message -> logs += message }
        RaftIosWebViewKeepAlive.isAppBackgrounded = { false }
    }

    @AfterTest
    fun tearDown() {
        RaftIosWebViewKeepAlive.clearAll("test_cleanup")
        RaftIosWebViewKeepAlive.resetTestHooks()
        WebContainerIosKeepAlive.clearAll()
        RaftAppThemeState.apply(initialAppearance)
    }

    @Test
    fun prewarmParksWarmDocumentMarksLoadedOnFinishAndReusesWithoutRebuild() {
        val spans = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileWebViewLoadTraceRecorder(
                nowEpochMs = { 1_795_500_000_000L + fakeNowMs },
                resolveServerId = { "srv-1" },
                resolveBaseRate = { _, _ -> 1.0 },
                newTraceIds = { RaftTraceIds("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7") },
                emitSpan = { _, span -> spans += span },
            )
        RaftIosWebViewKeepAlive.startPrewarmTrace = { surface ->
            MobileWebViewLoadAttemptHandle(
                kind = MobileWebViewLoadKind.Prewarm,
                surface = normalizeMobileWebViewSurface(surface, MobileWebViewLoadKind.Prewarm),
                engine = MobileWebViewLoadEngine.SandboxWebView,
                prewarmHit = null,
                startedAtEpochMs = 1_795_500_000_000L + fakeNowMs,
                recorder = recorder,
            )
        }

        val initialScript = raftArtifactViewerInjectedScript(warmOrigin, "window.__tok = '1';", desktopMode = false)
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig(injectedJavaScript = initialScript)))
        val parked = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val webView = parked.subviews.single() as WKWebView
        assertEquals(UIUserInterfaceStyle.UIUserInterfaceStyleLight, parked.overrideUserInterfaceStyle)
        assertTrue(parked.webViewHost.isMainFrameLoadInFlight)
        val inflightDoc = assertNotNull(raftWebViewKeptDocument(keepAliveKey))
        assertEquals(warmUrl, inflightDoc.src)
        assertFalse(inflightDoc.loaded)
        assertEquals(0, spans.size)

        // Complete the parked warm load -> loaded flips true and prewarm trace records ok/none.
        parked.webViewHost.didStartProvisional(webView)
        parked.webViewHost.didCommit(webView)
        parked.webViewHost.didFinish(webView)
        assertFalse(parked.webViewHost.isMainFrameLoadInFlight)
        val readyDoc = assertNotNull(raftWebViewKeptDocument(keepAliveKey))
        assertTrue(readyDoc.loaded)
        assertEquals(1, spans.size)
        assertEquals("prewarm", spans[0].attrs.getValue("kind").jsonPrimitive.content)
        assertEquals("ok", spans[0].attrs.getValue("outcome").jsonPrimitive.content)
        assertEquals("none", spans[0].attrs.getValue("error_code").jsonPrimitive.content)

        // Duplicate prewarm for the same key is a no-op and preserves the existing container.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig(injectedJavaScript = initialScript)))
        assertSame(parked, RaftIosWebViewKeepAlive.kept(keepAliveKey))

        // Take transfers ownership once; a second take returns null (no double-claim).
        var loadSuccessCalls = 0
        val events = RaftWebViewEvents().apply { onLoadSuccess = { loadSuccessCalls += 1 } }
        val taken = assertNotNull(RaftIosWebViewKeepAlive.take(keepAliveKey, events))
        assertSame(parked, taken)
        assertNull(RaftIosWebViewKeepAlive.take(keepAliveKey, RaftWebViewEvents()))
        assertEquals(1, loadSuccessCalls)

        // Updating injectedJavaScript on reattach (e.g. rotated access token) must rebind
        // WKUserScripts in-place WITHOUT rebuilding or replacing the WKWebView.
        val refreshedScript = raftArtifactViewerInjectedScript(warmOrigin, "window.__tok = '2';", desktopMode = false)
        taken.webViewHost.applyConfig(artifactConfig(injectedJavaScript = refreshedScript))
        val afterUpdateWebView = taken.subviews.single() as WKWebView
        assertTrue(raftIsSameObjCObject(webView, afterUpdateWebView), "token script update must not rebuild WKWebView")
        val scripts = afterUpdateWebView.configuration.userContentController.userScripts.filterIsInstance<WKUserScript>()
        assertTrue(scripts.any { it.source == refreshedScript && it.forMainFrameOnly })
        assertFalse(scripts.any { it.source == initialScript })

        taken.webViewHost.dispose()
    }

    @Test
    fun reopeningSameArtifactHitsReusePoolAndResolvesWarmSlot() {
        val container = RaftIosSandboxWebViewContainer(RaftWebViewEvents())
        container.webViewHost.applyConfig(artifactConfig(url = artifactAUrl))
        val webView = container.subviews.single() as WKWebView
        container.webViewHost.didStartProvisional(webView)
        container.webViewHost.didCommit(webView)
        container.webViewHost.didFinish(webView)

        assertTrue(RaftIosWebViewKeepAlive.park(container))
        val keptDoc = assertNotNull(raftWebViewKeptDocument(keepAliveKey))
        assertTrue(keptDoc.loaded)
        assertEquals(artifactAUrl, keptDoc.src)

        val cache = RaftArtifactViewerCache(onKeptSlotDropped = ::raftWebViewKeepAliveDrop, onKeptDocumentDropped = ::raftWebViewKeepAliveClear)
        cache.rememberKeptDocument(scope, artifactA, artifactAUrl, "access-token-1", slotKey = keepAliveKey, renderedArtifact = true)
        cache.noteKeptBoot(scope, conversationId = null, hostHead = null, langTag = null, slotKey = keepAliveKey)

        val resolution =
            resolveRaftArtifactViewerKeptSlot(
                scope = scope,
                target = artifactA,
                accessToken = "access-token-1",
                useMultiSlot = false,
                cache = cache,
            )
        assertNotNull(resolution.document)
        assertTrue(resolution.showsTarget)
        assertTrue(resolution.alreadyNavigated)
        assertTrue(resolution.renderedArtifact)

        val reused = assertNotNull(RaftIosWebViewKeepAlive.take(keepAliveKey, RaftWebViewEvents()))
        assertSame(container, reused)
        reused.webViewHost.dispose()
    }

    @Test
    fun evaluateInKeptRejectsUnloadedCrossOriginAndContentDomainDocuments() {
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val parked = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val webView = parked.subviews.single() as WKWebView

        // Still loading -> refused.
        assertFalse(raftWebViewEvaluateInKept(keepAliveKey, warmOrigin, "void 0"))

        parked.webViewHost.didStartProvisional(webView)
        parked.webViewHost.didCommit(webView)
        parked.webViewHost.didFinish(webView)

        // Blank, oversized, content-domain, and cross-origin scripts are always refused.
        assertFalse(raftWebViewEvaluateInKept(keepAliveKey, warmOrigin, ""))
        assertFalse(raftWebViewEvaluateInKept(keepAliveKey, "https://evil.w.raftusercontent.com", "void 0"))
        assertFalse(raftWebViewEvaluateInKept(keepAliveKey, "https://evil.example", "void 0"))
        assertFalse(
            raftWebViewEvaluateInKept(
                keepAliveKey,
                warmOrigin,
                "a".repeat(RaftWebViewMaxRuntimeJavaScriptLength + 1),
            ),
        )
    }

    @Test
    fun foregroundOpenYieldsInFlightPrewarmWhilePreservingFinishedAndMatchingKey() {
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val inFlight = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val inFlightWebView = inFlight.subviews.single() as WKWebView
        assertTrue(inFlight.webViewHost.isMainFrameLoadInFlight)

        // Matching keepAliveKey must NOT abort its own in-flight prewarm.
        assertFalse(
            RaftIosWebViewKeepAlive.abortInFlightPrewarmForForeground(
                foregroundSurface = RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE,
                foregroundKeepAliveKey = keepAliveKey,
            ),
        )
        assertFalse(inFlight.webViewHost.isDisposed)

        // Unrelated foreground surface aborts in-flight prewarm and tears down delegates cleanly.
        fakeNowMs += 2_500L
        assertTrue(
            RaftIosWebViewKeepAlive.abortInFlightPrewarmForForeground(
                foregroundSurface = "settings_marketplace",
                foregroundKeepAliveKey = null,
            ),
        )
        assertTrue(inFlight.webViewHost.isDisposed)
        assertNull(inFlightWebView.navigationDelegate)
        assertNull(inFlightWebView.UIDelegate)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertTrue(
            logs.any { it.contains("keep_alive result=aborted_for_foreground") && it.contains("surface=settings_marketplace") && it.contains("elapsedMs=2500") },
            logs.joinToString("\n"),
        )

        // Cleanly finished prewarm survives unrelated foreground opens.
        logs.clear()
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val finished = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val finishedWebView = finished.subviews.single() as WKWebView
        finished.webViewHost.didStartProvisional(finishedWebView)
        finished.webViewHost.didCommit(finishedWebView)
        finished.webViewHost.didFinish(finishedWebView)
        assertFalse(finished.webViewHost.isMainFrameLoadInFlight)

        assertFalse(
            RaftIosWebViewKeepAlive.abortInFlightPrewarmForForeground(
                foregroundSurface = "settings_marketplace",
                foregroundKeepAliveKey = null,
            ),
        )
        assertSame(finished, RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertFalse(finished.webViewHost.isDisposed)
    }

    @Test
    fun safetyTimeoutAbortsStuckPrewarmButPreservesFinishedPrewarm() {
        val spans = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileWebViewLoadTraceRecorder(
                nowEpochMs = { 1_795_500_000_000L + fakeNowMs },
                resolveServerId = { "srv-1" },
                resolveBaseRate = { _, _ -> 1.0 },
                newTraceIds = { RaftTraceIds("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7") },
                emitSpan = { _, span -> spans += span },
            )
        RaftIosWebViewKeepAlive.startPrewarmTrace = { surface ->
            MobileWebViewLoadAttemptHandle(
                kind = MobileWebViewLoadKind.Prewarm,
                surface = normalizeMobileWebViewSurface(surface, MobileWebViewLoadKind.Prewarm),
                engine = MobileWebViewLoadEngine.SandboxWebView,
                prewarmHit = null,
                startedAtEpochMs = 1_795_500_000_000L + fakeNowMs,
                recorder = recorder,
            )
        }

        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val stuck = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        fakeNowMs += RaftIosWebViewKeepAlive.PREWARM_LOAD_TIMEOUT_MS
        RaftIosWebViewKeepAlive.abortInFlightPrewarmOnTimeout()

        assertTrue(stuck.webViewHost.isDisposed)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertEquals(1, spans.size)
        assertEquals("timeout", spans[0].attrs.getValue("outcome").jsonPrimitive.content)
        assertEquals("timeout", spans[0].attrs.getValue("error_code").jsonPrimitive.content)
        assertTrue(logs.any { it.contains("keep_alive result=aborted_timeout") }, logs.joinToString("\n"))

        // Finished prewarm ignores timeout trigger.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val ready = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val readyWebView = ready.subviews.single() as WKWebView
        ready.webViewHost.didStartProvisional(readyWebView)
        ready.webViewHost.didCommit(readyWebView)
        ready.webViewHost.didFinish(readyWebView)
        RaftIosWebViewKeepAlive.abortInFlightPrewarmOnTimeout()
        assertFalse(ready.webViewHost.isDisposed)
        assertSame(ready, RaftIosWebViewKeepAlive.kept(keepAliveKey))
    }

    @Test
    fun isolationEvictionHandlesScopeSwitchThemeChangeMemoryWarningErrorsAndPartitions() {
        // Non-default partitions (Ephemeral / IsolatedThirdParty) and backgrounded app never prewarm.
        assertFalse(RaftIosWebViewKeepAlive.prewarm(artifactConfig(ephemeral = true)))
        assertFalse(
            RaftIosWebViewKeepAlive.prewarm(
                artifactConfig(storagePartition = RaftWebViewStoragePartition.IsolatedThirdParty),
            ),
        )
        RaftIosWebViewKeepAlive.isAppBackgrounded = { true }
        assertFalse(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        RaftIosWebViewKeepAlive.isAppBackgrounded = { false }

        // 1. Account / scope switch: taking with another scope's key drops & disposes prior view (cold fallback).
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val user1View = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertNull(RaftIosWebViewKeepAlive.take(otherScope.keepAliveKey, RaftWebViewEvents()))
        assertTrue(user1View.webViewHost.isDisposed)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))

        // 2. Theme mode switch drops stale parked view built in the previous theme.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val lightView = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        RaftAppThemeState.apply(RaftAppAppearance.Dark)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertTrue(lightView.webViewHost.isDisposed)

        // 3. Memory warning clears parked Artifact view cleanly.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val darkView = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertEquals(UIUserInterfaceStyle.UIUserInterfaceStyleDark, darkView.overrideUserInterfaceStyle)
        raftWebViewKeepAliveOnMemoryPressure(critical = true)
        assertTrue(darkView.webViewHost.isDisposed)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))

        // 4. Logout clear drops parked view cleanly.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val logoutView = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        raftWebViewKeepAliveClear()
        assertTrue(logoutView.webViewHost.isDisposed)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))

        // 5. Load failure while parked drops & disposes view and emits network_error prewarm span.
        val spans = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileWebViewLoadTraceRecorder(
                nowEpochMs = { 1_795_500_000_000L + fakeNowMs },
                resolveServerId = { "srv-1" },
                resolveBaseRate = { _, _ -> 1.0 },
                newTraceIds = { RaftTraceIds("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7") },
                emitSpan = { _, span -> spans += span },
            )
        RaftIosWebViewKeepAlive.startPrewarmTrace = { surface ->
            MobileWebViewLoadAttemptHandle(
                kind = MobileWebViewLoadKind.Prewarm,
                surface = normalizeMobileWebViewSurface(surface, MobileWebViewLoadKind.Prewarm),
                engine = MobileWebViewLoadEngine.SandboxWebView,
                prewarmHit = null,
                startedAtEpochMs = 1_795_500_000_000L + fakeNowMs,
                recorder = recorder,
            )
        }
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val failedView = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val failedWebView = failedView.subviews.single() as WKWebView
        failedView.webViewHost.didFail(
            failedWebView,
            NSError.errorWithDomain(NSURLErrorDomain, NSURLErrorCannotFindHost, null),
        )
        assertTrue(failedView.webViewHost.isDisposed)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertEquals(1, spans.size)
        assertEquals("failed", spans[0].attrs.getValue("outcome").jsonPrimitive.content)
        assertEquals("network_error", spans[0].attrs.getValue("error_code").jsonPrimitive.content)

        // 6. webViewWebContentProcessDidTerminate while parked drops & disposes view with render_process_gone.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val crashedView = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val crashedWebView = crashedView.subviews.single() as WKWebView
        crashedView.webViewHost.contentProcessDidTerminate(crashedWebView)
        assertTrue(crashedView.webViewHost.isDisposed)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertEquals(2, spans.size)
        assertEquals("failed", spans[1].attrs.getValue("outcome").jsonPrimitive.content)
        assertEquals("render_process_gone", spans[1].attrs.getValue("error_code").jsonPrimitive.content)
    }

    @Test
    fun resumeSettleDefersExpiredTimeoutAndProcessGoneDisposalWhileBlockingReuse() {
        assertEquals(4.5, RaftIosWebViewSpare.WARM_DELAY_SECONDS)

        // 1. Overdue expiry during the 3.5s resume settle window: take()/kept() strictly reject
        //    the expired entry via monotonic time, while synchronous dispose() waits until settle passes.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val expiredContainer = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val expiredWebView = expiredContainer.subviews.single() as WKWebView
        expiredContainer.webViewHost.didStartProvisional(expiredWebView)
        expiredContainer.webViewHost.didCommit(expiredWebView)
        expiredContainer.webViewHost.didFinish(expiredWebView)

        fakeNowMs += RaftIosWebViewKeepAlive.KEEP_ALIVE_MS + 1_000L
        RaftIosWebViewKeepAlive.onAppResuming()
        assertNull(RaftIosWebViewKeepAlive.take(keepAliveKey, RaftWebViewEvents()))
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertFalse(expiredContainer.webViewHost.isDisposed, "dispose() must be deferred during resume settle")
        assertEquals(1, RaftIosWebViewKeepAlive.deferredDisposeCount)

        // Still inside settle window -> flush does not dispose yet.
        fakeNowMs += RaftIosWebViewKeepAlive.RESUME_SETTLE_GRACE_MS - 1L
        RaftIosWebViewKeepAlive.flushDeferredDisposalsIfReady()
        assertFalse(expiredContainer.webViewHost.isDisposed)

        // Once settle window passes -> deferred dispose executes cleanly.
        fakeNowMs += 1L
        RaftIosWebViewKeepAlive.flushDeferredDisposalsIfReady()
        assertTrue(expiredContainer.webViewHost.isDisposed)
        assertEquals(0, RaftIosWebViewKeepAlive.deferredDisposeCount)

        // 2. Overdue prewarm timeout during resume settle unlinks immediately and defers dispose().
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val timedOutContainer = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        fakeNowMs += RaftIosWebViewKeepAlive.PREWARM_LOAD_TIMEOUT_MS
        RaftIosWebViewKeepAlive.onAppResuming()
        RaftIosWebViewKeepAlive.abortInFlightPrewarmOnTimeout()
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertFalse(timedOutContainer.webViewHost.isDisposed)
        assertEquals(1, RaftIosWebViewKeepAlive.deferredDisposeCount)

        fakeNowMs += RaftIosWebViewKeepAlive.RESUME_SETTLE_GRACE_MS
        RaftIosWebViewKeepAlive.flushDeferredDisposalsIfReady()
        assertTrue(timedOutContainer.webViewHost.isDisposed)
        assertEquals(0, RaftIosWebViewKeepAlive.deferredDisposeCount)

        // 3. Background jetsam content_process_gone during resume settle unlinks immediately,
        //    defers dispose(), and flushes immediately on critical memory pressure.
        assertTrue(RaftIosWebViewKeepAlive.prewarm(artifactConfig()))
        val jetsamedContainer = assertNotNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        val jetsamedWebView = jetsamedContainer.subviews.single() as WKWebView
        RaftIosWebViewKeepAlive.onAppResuming()
        jetsamedContainer.webViewHost.contentProcessDidTerminate(jetsamedWebView)
        assertNull(RaftIosWebViewKeepAlive.kept(keepAliveKey))
        assertFalse(jetsamedContainer.webViewHost.isDisposed)
        assertEquals(1, RaftIosWebViewKeepAlive.deferredDisposeCount)

        raftWebViewKeepAliveOnMemoryPressure(critical = true)
        assertTrue(jetsamedContainer.webViewHost.isDisposed)
        assertEquals(0, RaftIosWebViewKeepAlive.deferredDisposeCount)
    }
}
