@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.app

import build.raft.webcontainer.WebContainerIosKeepAlive
import platform.WebKit.WKWebView
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #222: closing the Artifact viewer parks its WKWebView; nothing paused its media, so the
 * Artifact's sound kept playing. Parked, the page's media is suspended (then paused); taken again,
 * the suspension is lifted.
 */
class RaftIosSandboxWebViewMediaSilenceIosTest {
    private val origin = "https://app.raft.build"
    private val key = "artifact:test:ios-media-silence"
    private val url = "$origin/artifacts/pt_media?embed=raft-settings-v1&shell=host"

    @BeforeTest
    fun setUp() {
        RaftIosWebViewKeepAlive.clearAll("test_setup")
        WebContainerIosKeepAlive.clearAll()
    }

    @AfterTest
    fun tearDown() {
        RaftIosWebViewKeepAlive.clearAll("test_cleanup")
        RaftIosWebViewKeepAlive.resetTestHooks()
        WebContainerIosKeepAlive.clearAll()
    }

    @Test
    fun parkSilencesAndTakeLiftsIt() {
        val container = RaftIosSandboxWebViewContainer(RaftWebViewEvents())
        container.webViewHost.applyConfig(
            RaftWebViewConfig(
                url = url,
                allowScripts = true,
                allowNavigation = true,
                domStorageEnabled = true,
                useWideViewPort = false,
                cacheEnabled = true,
                ephemeral = false,
                injectedJavaScript = "",
                allowedNavigationSchemes = setOf("https"),
                hostEventsEnabled = false,
                mainFrameOrigin = origin,
                keepAliveKey = key,
                diagnosticsSurface = RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE,
            ),
        )
        val webView = container.subviews.single() as WKWebView
        container.webViewHost.didStartProvisional(webView)
        container.webViewHost.didCommit(webView)
        container.webViewHost.didFinish(webView)
        // A test host may run in the background state; a shown page is heard unless the app is.
        val host = container.webViewHost
        assertEquals(host.isAppInBackground, host.isMediaSilenced, "a shown page is heard")

        assertTrue(RaftIosWebViewKeepAlive.park(container))
        assertTrue(container.webViewHost.isMediaSilenced, "a closed (parked) viewer is silenced at once")

        val taken = RaftIosWebViewKeepAlive.take(key, RaftWebViewEvents())
        assertSame(container, taken)
        assertEquals(host.isAppInBackground, host.isMediaSilenced, "shown again, the suspension is lifted")
    }
}
