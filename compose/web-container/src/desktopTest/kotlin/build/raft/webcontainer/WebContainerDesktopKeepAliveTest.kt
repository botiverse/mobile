@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.webcontainer

import build.raft.webcontainer.jsb.JsbPolicy
import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.pool.WebContainerPoolKey
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.pool.WebContainerTelemetrySink
import build.raft.webcontainer.pool.WebMemoryTrimLevel
import java.awt.Component
import javax.swing.JPanel
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class WebContainerDesktopKeepAliveTest {
    private class FakeKeepAliveSession(
        override val engineName: String = "macos_wkwebview",
        override var supportsKeepAlive: Boolean = true,
        var windowCompatible: Boolean = true,
    ) : DesktopWebSession {
        override val component: Component = JPanel()
        var started = false
        var disposed = false
        val visibilityHistory = mutableListOf<Boolean>()
        val loadedUrls = mutableListOf<String>()
        val evaluatedScripts = mutableListOf<String>()

        override fun isCompatibleWithAttachedWindow(): Boolean = windowCompatible

        override fun start() {
            started = true
        }

        override fun setVisible(visible: Boolean) {
            visibilityHistory += visible
        }

        override fun loadUrl(url: String) {
            loadedUrls += url
        }

        override fun goBack() = Unit

        override fun goForward() = Unit

        override fun reload() = Unit

        override fun stopLoading() = Unit

        override fun evaluateJavaScript(
            script: String,
            callback: ((String?) -> Unit)?,
        ) {
            evaluatedScripts += script
            callback?.invoke(null)
        }

        override fun dispose() {
            disposed = true
        }
    }

    private var nowMs: Long = 10_000L

    @BeforeTest
    fun setUp() {
        nowMs = 10_000L
        WebContainerDesktopKeepAlive.resetForTest(maxEntries = 3, ttlMs = 10 * 60_000L, nowMs = { nowMs })
    }

    @AfterTest
    fun tearDown() {
        WebContainerDesktopKeepAlive.clearAll()
    }

    private fun artifactConfig(
        url: String = "https://app.raft.build/artifacts/warm",
        keepAliveKey: String? = "artifact|origin|u1|s1|warm",
        isolationScope: WebIsolationScope = WebIsolationScope.Ephemeral,
        isDarkTheme: Boolean = false,
        allowScripts: Boolean = true,
        allowNavigation: Boolean = true,
        coverActive: Boolean = false,
    ): WebContainerConfig {
        val origin = parseWebContainerOrigin("https://app.raft.build")!!
        return WebContainerConfig(
            url = url,
            surfaceId = "artifact_viewer",
            isolationScope = isolationScope,
            allowScripts = allowScripts,
            isDarkTheme = isDarkTheme,
            coverActive = coverActive,
            keepAliveKey = keepAliveKey,
            navigationPolicy =
                WebNavigationPolicy(
                    allowNavigation = allowNavigation,
                    allowedSchemes = setOf("https"),
                    lockedMainFrameOrigin = origin,
                ),
            jsbPolicy = JsbPolicy(enabled = false),
        )
    }

    @Test
    fun parkAndTakeReusesWarmSessionWithoutReloadingAndRestoresVisibilityAndEvents() = runTest {
        val session = FakeKeepAliveSession()
        var callbacks: DesktopWebSessionCallbacks? = null
        val engine = DesktopWebEngine { _, cb ->
            callbacks = cb
            session
        }
        val telemetry = mutableListOf<WebContainerTelemetryEvent.PoolEvent>()
        val sink = WebContainerTelemetrySink { if (it is WebContainerTelemetryEvent.PoolEvent) telemetry += it }
        val key = "artifact|origin|u1|s1|art-1"
        val config = artifactConfig(url = "https://app.raft.build/artifacts/art-1", keepAliveKey = key)

        val host =
            DesktopWebContainerHostController(
                config = config,
                engine = engine,
                events = WebContainerEvents(),
                scope = this,
                telemetrySink = sink,
                nowMs = { nowMs },
            )
        host.start()
        val cb = requireNotNull(callbacks)
        cb.onLoadStarted(config.url)
        cb.onLoadCommit(config.url)
        cb.onLoadFinished(config.url)
        assertEquals(listOf(true), session.visibilityHistory)

        // Park when page disposes -> hides native WKWebView without disposing it.
        assertTrue(WebContainerDesktopKeepAlive.park(host, telemetrySink = sink))
        assertFalse(session.disposed)
        assertEquals(listOf(true, false), session.visibilityHistory)
        val snapshot = WebContainerDesktopKeepAlive.keptDocument(key, WebIsolationScope.Ephemeral, isDarkTheme = false)
        assertNotNull(snapshot)
        assertEquals(config.url, snapshot.configuredUrl)
        assertEquals(config.url, snapshot.currentUrl)
        assertTrue(snapshot.loaded)

        // Re-open same Artifact -> reuses same host & session with zero reload and immediate callbacks.
        var commits = 0
        var successes = 0
        val urls = mutableListOf<String>()
        val navStates = mutableListOf<WebNavigationState>()
        var readyFromTake = false
        val reused =
            WebContainerDesktopKeepAlive.take(
                key = WebContainerPoolKey(key, WebIsolationScope.Ephemeral, isDarkTheme = false),
                events =
                    WebContainerEvents(
                        onLoadCommit = { commits += 1 },
                        onLoadSuccess = { successes += 1 },
                        onUrlChange = { urls += it },
                        onNavigationStateChange = { navStates += it },
                    ),
                jsbRegistry = JsbRegistry.Empty,
                telemetrySink = sink,
                scope = this,
                onReadyChanged = { readyFromTake = it },
                incomingConfig = config,
            )

        assertSame(host, reused)
        assertTrue(readyFromTake)
        assertEquals(1, commits)
        assertEquals(1, successes)
        assertEquals(listOf(config.url), urls)
        assertTrue(navStates.isNotEmpty())
        assertTrue(session.loadedUrls.isEmpty())
        assertEquals(listOf(true, false, true), session.visibilityHistory)
        assertTrue(telemetry.any { it.action == "reused" && it.reloaded == false && it.keepAliveKey == key })
    }

    @Test
    fun prewarmPromoteAndEvaluateInKeptNavigatesAndReusesSession() = runTest {
        val session = FakeKeepAliveSession()
        var callbacks: DesktopWebSessionCallbacks? = null
        val engine = DesktopWebEngine { _, cb ->
            callbacks = cb
            session
        }
        val prewarmKey = "artifact|origin|u1|s1|warm"
        val slotKey = "artifact|origin|u1|s1|art-42"
        val warmConfig = artifactConfig(url = "https://app.raft.build/artifacts/warm", keepAliveKey = prewarmKey)

        assertTrue(WebContainerDesktopKeepAlive.prewarm(config = warmConfig, engine = engine, scope = this))
        assertTrue(session.started)
        assertFalse(WebContainerDesktopKeepAlive.keptDocument(prewarmKey)!!.loaded)
        // Idempotent second prewarm while warm slot already exists.
        assertFalse(WebContainerDesktopKeepAlive.prewarm(config = warmConfig, engine = engine, scope = this))

        // Background warm load finishes while hidden.
        val cb = requireNotNull(callbacks)
        cb.onLoadStarted(warmConfig.url)
        cb.onLoadCommit(warmConfig.url)
        cb.onLoadFinished(warmConfig.url)
        assertTrue(session.visibilityHistory.none { it })
        assertTrue(WebContainerDesktopKeepAlive.keptDocument(prewarmKey)!!.loaded)
        assertTrue(WebContainerDesktopKeepAlive.hasAnyWithPrefix("artifact|origin|u1|s1|"))

        // Tap promotes prewarm -> concrete slot and runs SPA navigation script.
        assertTrue(WebContainerDesktopKeepAlive.promote(prewarmKey, slotKey))
        assertNull(WebContainerDesktopKeepAlive.keptDocument(prewarmKey))
        assertNotNull(WebContainerDesktopKeepAlive.keptDocument(slotKey))

        val origin = parseWebContainerOrigin("https://app.raft.build")!!
        val navScript = "window.__raftNavigate('/artifacts/art-42');"
        assertTrue(WebContainerDesktopKeepAlive.evaluateInKept(slotKey, origin, navScript))
        assertEquals(listOf(navScript), session.evaluatedScripts)

        // Foreground page adopts promoted slot using kept.src (warmConfig.url) with zero reload.
        val adopted =
            WebContainerDesktopKeepAlive.take(
                key = WebContainerPoolKey(slotKey, WebIsolationScope.Ephemeral, isDarkTheme = false),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                telemetrySink = null,
                scope = this,
                onReadyChanged = {},
                incomingConfig = warmConfig.copy(keepAliveKey = slotKey, coverActive = false),
            )
        assertNotNull(adopted)
        assertSame(session, adopted.session)
        assertTrue(session.loadedUrls.isEmpty())
    }

    @Test
    fun evaluateInKeptFailsClosedOnWrongOriginLoadingDisabledScriptsOrUrlDrift() = runTest {
        val session = FakeKeepAliveSession()
        var callbacks: DesktopWebSessionCallbacks? = null
        val engine = DesktopWebEngine { _, cb ->
            callbacks = cb
            session
        }
        val key = "artifact|origin|u1|s1|fence"
        val cfg = artifactConfig(url = "https://app.raft.build/artifacts/warm", keepAliveKey = key, allowNavigation = false)

        assertTrue(WebContainerDesktopKeepAlive.prewarm(config = cfg, engine = engine, scope = this))
        val raftOrigin = parseWebContainerOrigin("https://app.raft.build")!!
        val evilOrigin = parseWebContainerOrigin("https://evil.example")!!

        // Still loading -> fail closed.
        val cb = requireNotNull(callbacks)
        cb.onLoadStarted(cfg.url)
        assertFalse(WebContainerDesktopKeepAlive.evaluateInKept(key, raftOrigin, "1+1"))

        // Finished -> wrong origin fails closed; matching origin succeeds.
        cb.onLoadCommit(cfg.url)
        cb.onLoadFinished(cfg.url)
        assertFalse(WebContainerDesktopKeepAlive.evaluateInKept(key, evilOrigin, "1+1"))
        assertTrue(WebContainerDesktopKeepAlive.evaluateInKept(key, raftOrigin, "1+1"))

        // URL drift under allowNavigation=false -> fail closed.
        cb.onUrlChanged("https://app.raft.build/other-route")
        assertFalse(WebContainerDesktopKeepAlive.evaluateInKept(key, raftOrigin, "1+1"))
        assertEquals(listOf("1+1"), session.evaluatedScripts)
    }

    @Test
    fun poolStrictlySeparatesIsolationScopesAndLightDarkThemes() = runTest {
        val engine = DesktopWebEngine { _, _ -> FakeKeepAliveSession() }
        val key = "artifact|origin|u1|s1|shared-key"

        assertTrue(
            WebContainerDesktopKeepAlive.prewarm(
                config = artifactConfig(keepAliveKey = key, isolationScope = WebIsolationScope.Ephemeral, isDarkTheme = false),
                engine = engine,
                scope = this,
            ),
        )
        assertNotNull(WebContainerDesktopKeepAlive.keptDocument(key, WebIsolationScope.Ephemeral, isDarkTheme = false))
        assertNull(WebContainerDesktopKeepAlive.keptDocument(key, WebIsolationScope.Ephemeral, isDarkTheme = true))
        assertNull(WebContainerDesktopKeepAlive.keptDocument(key, WebIsolationScope.Default, isDarkTheme = false))
    }

    @Test
    fun unhealthyOrNonKeepAliveSessionsAreNeverParkedAndParkedCrashEvictsImmediately() = runTest {
        // 1. Engine without keep-alive (e.g. Wry) is rejected cleanly by prewarm and park.
        val wrySession = FakeKeepAliveSession(engineName = "desktop_wry", supportsKeepAlive = false)
        val wryEngine = DesktopWebEngine { _, _ -> wrySession }
        assertFalse(WebContainerDesktopKeepAlive.prewarm(artifactConfig(keepAliveKey = "k-wry"), wryEngine, scope = this))
        assertTrue(wrySession.disposed)

        // 2. Parked native session that crashes is immediately evicted and destroyed (no zombie reuse).
        val nativeSession = FakeKeepAliveSession()
        var callbacks: DesktopWebSessionCallbacks? = null
        val nativeEngine = DesktopWebEngine { _, cb ->
            callbacks = cb
            nativeSession
        }
        val key = "artifact|origin|u1|s1|crash"
        assertTrue(WebContainerDesktopKeepAlive.prewarm(artifactConfig(keepAliveKey = key), nativeEngine, scope = this))
        assertNotNull(WebContainerDesktopKeepAlive.keptDocument(key))

        callbacks!!.onProcessTerminated(didCrash = true)
        assertNull(WebContainerDesktopKeepAlive.keptDocument(key))
        assertTrue(nativeSession.disposed)

        // 3. Incompatible host window drops entry on peek/take.
        val windowSession = FakeKeepAliveSession()
        val windowEngine = DesktopWebEngine { _, _ -> windowSession }
        val keyWin = "artifact|origin|u1|s1|win"
        assertTrue(WebContainerDesktopKeepAlive.prewarm(artifactConfig(keepAliveKey = keyWin), windowEngine, scope = this))
        windowSession.windowCompatible = false
        assertNull(WebContainerDesktopKeepAlive.keptDocument(keyWin))
        assertTrue(windowSession.disposed)
    }

    @Test
    fun lruCapEvictEldestWithPrefixDropAllThemesMemoryPressureAndClearAll() = runTest {
        val sessions = mutableListOf<FakeKeepAliveSession>()
        val engine = DesktopWebEngine { _, _ -> FakeKeepAliveSession().also { sessions += it } }

        assertTrue(WebContainerDesktopKeepAlive.prewarm(artifactConfig(keepAliveKey = "artifact|s1|a1"), engine, scope = this))
        assertTrue(WebContainerDesktopKeepAlive.prewarm(artifactConfig(keepAliveKey = "artifact|s1|a2"), engine, scope = this))
        assertTrue(WebContainerDesktopKeepAlive.prewarm(artifactConfig(keepAliveKey = "artifact|s1|a3"), engine, scope = this))
        assertEquals(3, WebContainerDesktopKeepAlive.poolSizeForTest)

        // Pool full: evictEldestWithPrefixIfFull drops a1 to make room for warm slot.
        assertEquals("artifact|s1|a1", WebContainerDesktopKeepAlive.evictEldestWithPrefixIfFull("artifact|s1|"))
        assertTrue(sessions[0].disposed)
        assertEquals(2, WebContainerDesktopKeepAlive.poolSizeForTest)

        // Moderate memory pressure trims half (1 of 2 -> eldest a2 dropped).
        assertEquals(1, WebContainerDesktopKeepAlive.onMemoryPressure(WebMemoryTrimLevel.MODERATE))
        assertTrue(sessions[1].disposed)
        assertEquals(1, WebContainerDesktopKeepAlive.poolSizeForTest)

        // dropAllThemes removes a3.
        assertEquals(1, WebContainerDesktopKeepAlive.dropAllThemes("artifact|s1|a3", WebIsolationScope.Ephemeral))
        assertTrue(sessions[2].disposed)
        assertEquals(0, WebContainerDesktopKeepAlive.poolSizeForTest)

        // ClearAll wipes remaining entries cleanly across themes.
        assertTrue(WebContainerDesktopKeepAlive.prewarm(artifactConfig(keepAliveKey = "artifact|s1|dark", isDarkTheme = true), engine, scope = this))
        assertEquals(1, WebContainerDesktopKeepAlive.clearAll())
        assertTrue(sessions[3].disposed)
        assertEquals(0, WebContainerDesktopKeepAlive.poolSizeForTest)
    }

    @Test
    fun reAttachWithDifferentUrlReloadsInPlaceAndIncompatibleConfigDestroysAndMisses() = runTest {
        val session1 = FakeKeepAliveSession()
        var callbacks1: DesktopWebSessionCallbacks? = null
        val engine1 = DesktopWebEngine { _, cb ->
            callbacks1 = cb
            session1
        }
        val key = "artifact|origin|u1|s1|reload-test"
        val cfg1 = artifactConfig(url = "https://app.raft.build/artifacts/v1", keepAliveKey = key)
        assertTrue(WebContainerDesktopKeepAlive.prewarm(cfg1, engine1, scope = this))
        val cb1 = requireNotNull(callbacks1)
        cb1.onLoadStarted(cfg1.url)
        cb1.onLoadCommit(cfg1.url)
        cb1.onLoadFinished(cfg1.url)

        // Different URL on same keepAliveKey -> reuses session and navigates in place.
        val cfg2 = cfg1.copy(url = "https://app.raft.build/artifacts/v2")
        val reused =
            WebContainerDesktopKeepAlive.take(
                key = WebContainerPoolKey(key, WebIsolationScope.Ephemeral, isDarkTheme = false),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                telemetrySink = null,
                scope = this,
                onReadyChanged = {},
                incomingConfig = cfg2,
            )
        assertNotNull(reused)
        assertEquals(listOf("https://app.raft.build/artifacts/v2"), session1.loadedUrls)

        // Re-park and take with incompatible allowScripts -> destroys old session and returns null.
        assertTrue(WebContainerDesktopKeepAlive.park(reused))
        val mismatch =
            WebContainerDesktopKeepAlive.take(
                key = WebContainerPoolKey(key, WebIsolationScope.Ephemeral, isDarkTheme = false),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                telemetrySink = null,
                scope = this,
                onReadyChanged = {},
                incomingConfig = cfg2.copy(allowScripts = false),
            )
        assertNull(mismatch)
        assertTrue(session1.disposed)
    }

    @Test
    fun prewarmReusesWhenDocumentStartScriptsDifferAndInPlaceKeepAliveKeyUpdateParksUnderNewSlot() = runTest {
        val session = FakeKeepAliveSession()
        var callbacks: DesktopWebSessionCallbacks? = null
        val engine = DesktopWebEngine { _, cb ->
            callbacks = cb
            session
        }
        val origin = parseWebContainerOrigin("https://app.raft.build")!!
        val prewarmKey = "artifact|origin|u1|s1|warm"
        val slotA = "artifact|origin|u1|s1|art-a"
        val slotB = "artifact|origin|u1|s1|art-b"
        val warmConfig =
            artifactConfig(url = "https://app.raft.build/artifacts/warm", keepAliveKey = prewarmKey).copy(
                documentStartScripts =
                    listOf(
                        WebDocumentStartScript(
                            id = "auth_seed",
                            source = "window.__token='prewarm-nonce-1';",
                            allowedOrigins = setOf(origin),
                        ),
                    ),
            )

        assertTrue(WebContainerDesktopKeepAlive.prewarm(warmConfig, engine, scope = this))
        val cb = requireNotNull(callbacks)
        cb.onLoadStarted(warmConfig.url)
        cb.onLoadCommit(warmConfig.url)
        cb.onLoadFinished(warmConfig.url)
        assertTrue(WebContainerDesktopKeepAlive.promote(prewarmKey, slotA))

        // Foreground Artifact viewer passes a fresh auth-binding document-start script (different nonce/token).
        val foregroundConfig =
            warmConfig.copy(
                keepAliveKey = slotA,
                coverActive = false,
                documentStartScripts =
                    listOf(
                        WebDocumentStartScript(
                            id = "auth_seed",
                            source = "window.__token='foreground-nonce-2';",
                            allowedOrigins = setOf(origin),
                        ),
                    ),
            )
        val adopted =
            WebContainerDesktopKeepAlive.take(
                key = WebContainerPoolKey(slotA, WebIsolationScope.Ephemeral, isDarkTheme = false),
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                telemetrySink = null,
                scope = this,
                onReadyChanged = {},
                incomingConfig = foregroundConfig,
            )
        assertNotNull(adopted)
        assertSame(session, adopted.session)
        assertTrue(session.loadedUrls.isEmpty())

        // User switches Artifact in-place (title menu): keepAliveKey moves slotA -> slotB without recreating session.
        adopted.applyConfigUpdate(foregroundConfig.copy(keepAliveKey = slotB))
        assertTrue(WebContainerDesktopKeepAlive.park(adopted))
        assertNull(WebContainerDesktopKeepAlive.keptDocument(slotA))
        assertNotNull(WebContainerDesktopKeepAlive.keptDocument(slotB))
    }
}
