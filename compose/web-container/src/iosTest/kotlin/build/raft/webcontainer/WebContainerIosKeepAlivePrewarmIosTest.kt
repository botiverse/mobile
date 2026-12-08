@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.webcontainer

import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.pool.WebContainerPoolKey
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.pool.WebContainerTelemetrySink
import build.raft.webcontainer.pool.WebMemoryTrimLevel
import platform.WebKit.WKWebView
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebContainerIosKeepAlivePrewarmIosTest {
    private val origin = "https://app.raft.build"
    private val scopePrefix = "artifact-viewer|$origin|env|user-1|server-1"
    private val artifactPrefix = "$scopePrefix|artifact="
    private val warmUrl = "$origin/artifacts/raft-app-warm?embed=raft-settings-v1&shell=host"

    private fun configFor(
        key: String?,
        url: String = warmUrl,
        surfaceId: String = "artifact_viewer",
        isolationScope: WebIsolationScope = WebIsolationScope.Default,
        isDarkTheme: Boolean = false,
    ): WebContainerConfig =
        WebContainerConfig(
            url = url,
            surfaceId = surfaceId,
            isolationScope = isolationScope,
            keepAliveKey = key,
            isDarkTheme = isDarkTheme,
            allowPinchZoom = true,
        )

    @BeforeTest
    fun setUp() {
        WebContainerIosKeepAlive.clearAll()
        WebContainerIosKeepAlive.isAppBackgrounded = { false }
    }

    @AfterTest
    fun tearDown() {
        WebContainerIosKeepAlive.clearAll()
        WebContainerIosKeepAlive.resetTestHooks()
    }

    @Test
    fun prewarmEvictsEldestPrefixWhenFullAndPromotesWarmSlotToArtifactSlot() {
        val keyA = "${artifactPrefix}pt_a"
        val keyB = "${artifactPrefix}pt_b"
        val keyC = "${artifactPrefix}pt_c"

        assertTrue(WebContainerIosKeepAlive.prewarm(configFor(keyA, url = "$origin/artifacts/pt_a")))
        assertTrue(WebContainerIosKeepAlive.prewarm(configFor(keyB, url = "$origin/artifacts/pt_b")))
        assertTrue(WebContainerIosKeepAlive.prewarm(configFor(keyC, url = "$origin/artifacts/pt_c")))
        assertEquals(3, WebContainerIosKeepAlive.poolSize)

        // Pool is full (3 entries): evictEldestWithPrefixIfFull evicts eldest artifact slot (keyA).
        val evicted =
            WebContainerIosKeepAlive.evictEldestWithPrefixIfFull(
                prefix = artifactPrefix,
                isolationScope = WebIsolationScope.Default,
                isDarkTheme = false,
            )
        assertEquals(keyA, evicted)
        assertNull(WebContainerIosKeepAlive.keptDocument(keyA))
        assertEquals(2, WebContainerIosKeepAlive.poolSize)

        // Prewarm shared warm slot into the freed slot, then promote it to keyD.
        assertTrue(WebContainerIosKeepAlive.prewarm(configFor(scopePrefix, url = warmUrl)))
        assertNotNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
        assertEquals(3, WebContainerIosKeepAlive.poolSize)

        val keyD = "${artifactPrefix}pt_d"
        assertTrue(
            WebContainerIosKeepAlive.promote(
                fromKey = scopePrefix,
                toKey = keyD,
                isolationScope = WebIsolationScope.Default,
                isDarkTheme = false,
            ),
        )
        assertNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
        assertNotNull(WebContainerIosKeepAlive.keptDocument(keyD))
        assertNotNull(WebContainerIosKeepAlive.keptDocument(keyB))
        assertNotNull(WebContainerIosKeepAlive.keptDocument(keyC))
    }

    @Test
    fun abortInFlightPrewarmForForegroundYieldsUnfinishedAndPreservesFinishedOrMatchingKey() {
        val events = mutableListOf<WebContainerTelemetryEvent.PoolEvent>()
        val sink =
            WebContainerTelemetrySink { event ->
                if (event is WebContainerTelemetryEvent.PoolEvent) events += event
            }

        assertTrue(WebContainerIosKeepAlive.prewarm(configFor(scopePrefix), telemetrySink = sink))
        val sameKey = WebContainerPoolKey(scopePrefix, WebIsolationScope.Default, isDarkTheme = false)
        assertEquals(
            0,
            WebContainerIosKeepAlive.abortInFlightPrewarmForForeground(
                foregroundSurface = "artifact_viewer",
                exceptKey = sameKey,
                telemetrySink = sink,
            ),
        )
        assertNotNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))

        val aborted =
            WebContainerIosKeepAlive.abortInFlightPrewarmForForeground(
                foregroundSurface = "settings_marketplace",
                exceptKey = null,
                telemetrySink = sink,
            )
        assertEquals(1, aborted)
        assertNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
        assertTrue(
            events.any { it.action == "prewarm_aborted_for_foreground" && it.keepAliveKey == "settings_marketplace" },
            events.joinToString("\n"),
        )

        // Finished container survives foreground abort.
        val container =
            WebContainerIosContainerView(
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = sink,
            )
        container.host.applyConfig(configFor(scopePrefix))
        val webView = container.subviews.single() as WKWebView
        container.host.didStartProvisional(webView)
        container.host.didCommit(webView)
        container.host.didFinish(webView)
        assertTrue(WebContainerIosKeepAlive.park(container.host, telemetrySink = sink))
        assertEquals(
            0,
            WebContainerIosKeepAlive.abortInFlightPrewarmForForeground(
                foregroundSurface = "settings_marketplace",
                exceptKey = null,
                telemetrySink = sink,
            ),
        )
        assertNotNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
    }

    @Test
    fun rejectsEphemeralBlankOrBackgroundPrewarmAndEvictsOnCriticalMemoryPressure() {
        assertFalse(WebContainerIosKeepAlive.prewarm(configFor(key = null)))
        assertFalse(WebContainerIosKeepAlive.prewarm(configFor(key = "   ")))
        assertFalse(WebContainerIosKeepAlive.prewarm(configFor(scopePrefix, isolationScope = WebIsolationScope.Ephemeral)))
        WebContainerIosKeepAlive.isAppBackgrounded = { true }
        assertFalse(WebContainerIosKeepAlive.prewarm(configFor(scopePrefix)))
        WebContainerIosKeepAlive.isAppBackgrounded = { false }

        assertTrue(WebContainerIosKeepAlive.prewarm(configFor(scopePrefix)))
        assertEquals(1, WebContainerIosKeepAlive.poolSize)
        assertEquals(1, WebContainerIosKeepAlive.onMemoryPressure(WebMemoryTrimLevel.CRITICAL))
        assertEquals(0, WebContainerIosKeepAlive.poolSize)
        assertNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
    }

    @Test
    fun resumeSettleDefersExpiredTimeoutAndProcessGoneDisposalWhileBlockingReuse() {
        assertEquals(4.5, WebContainerIosSparePool.WARM_DELAY_SECONDS)

        var fakeNowMs = 1_000L
        WebContainerIosKeepAlive.nowMs = { fakeNowMs }

        // 1. TTL expiry during resume settle: expired entry is unlinked and never reused, while
        //    synchronous dispose() waits until the 3.5s settle grace passes.
        val expiringContainer =
            WebContainerIosContainerView(
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
            )
        expiringContainer.host.applyConfig(configFor(scopePrefix))
        val expiringWebView = expiringContainer.subviews.single() as WKWebView
        expiringContainer.host.didStartProvisional(expiringWebView)
        expiringContainer.host.didCommit(expiringWebView)
        expiringContainer.host.didFinish(expiringWebView)
        assertTrue(WebContainerIosKeepAlive.park(expiringContainer.host))

        fakeNowMs += 10 * 60_000L + 1_000L
        WebContainerIosKeepAlive.onAppResuming()
        assertNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
        assertEquals(0, WebContainerIosKeepAlive.poolSize)
        assertFalse(expiringContainer.host.isDisposed)
        assertEquals(1, WebContainerIosKeepAlive.deferredDisposeCount)

        fakeNowMs += WebContainerIosKeepAlive.RESUME_SETTLE_GRACE_MS
        WebContainerIosKeepAlive.flushDeferredDisposalsIfReady()
        assertTrue(expiringContainer.host.isDisposed)
        assertEquals(0, WebContainerIosKeepAlive.deferredDisposeCount)

        // 2. Prewarm timeout during resume settle unlinks immediately and defers dispose().
        val timedOutContainer =
            WebContainerIosContainerView(
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
            )
        timedOutContainer.host.applyConfig(configFor(scopePrefix))
        assertTrue(WebContainerIosKeepAlive.park(timedOutContainer.host))
        WebContainerIosKeepAlive.onAppResuming()
        assertTrue(WebContainerIosKeepAlive.abortInFlightPrewarmOnTimeout(timedOutContainer.host))
        assertNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
        assertFalse(timedOutContainer.host.isDisposed)
        assertEquals(1, WebContainerIosKeepAlive.deferredDisposeCount)

        fakeNowMs += WebContainerIosKeepAlive.RESUME_SETTLE_GRACE_MS
        WebContainerIosKeepAlive.flushDeferredDisposalsIfReady()
        assertTrue(timedOutContainer.host.isDisposed)
        assertEquals(0, WebContainerIosKeepAlive.deferredDisposeCount)

        // 3. Background jetsam content_process_gone during resume settle unlinks immediately and
        //    defers dispose() until settle passes (or critical memory pressure flushes it).
        val jetsamedContainer =
            WebContainerIosContainerView(
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
            )
        jetsamedContainer.host.applyConfig(configFor(scopePrefix))
        val jetsamedWebView = jetsamedContainer.subviews.single() as WKWebView
        assertTrue(WebContainerIosKeepAlive.park(jetsamedContainer.host))
        WebContainerIosKeepAlive.onAppResuming()
        jetsamedContainer.host.contentProcessDidTerminate(jetsamedWebView)
        assertNull(WebContainerIosKeepAlive.keptDocument(scopePrefix))
        assertFalse(jetsamedContainer.host.isDisposed)
        assertEquals(1, WebContainerIosKeepAlive.deferredDisposeCount)

        WebContainerIosKeepAlive.onMemoryPressure(WebMemoryTrimLevel.CRITICAL)
        assertTrue(jetsamedContainer.host.isDisposed)
        assertEquals(0, WebContainerIosKeepAlive.deferredDisposeCount)
    }
}
