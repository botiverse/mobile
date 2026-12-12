package build.raft.app

import android.app.Activity
import android.os.Looper
import android.view.View
import android.webkit.WebView
import build.raft.webcontainer.WEB_MEDIA_PAUSE_GRACE_MS
import build.raft.webcontainer.WebMediaSilencerAndroid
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #222: closing the Artifact viewer parks its WebView for a warm reopen; `onPause()` alone left
 * the Artifact's sound playing. A parked or backgrounded page is muted at once and its media paused
 * after the grace; shown again it is unmuted and nothing is played for it.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftAndroidSandboxWebViewMediaSilenceTest {
    private val webOrigin = "https://app.raft.build"
    private val artifactUrl = "$webOrigin/artifacts/pt_media_1?embed=raft-settings-v1&shell=host"
    private val keepAliveKey = "artifact:test:media-silence"
    private val muteCalls = mutableListOf<Pair<WebView, Boolean>>()
    private val pauseRuns = mutableListOf<WebView>()

    @Before
    fun setUp() {
        RaftAndroidWebViewKeepAlive.drop("test_setup")
        WebMediaSilencerAndroid.setAudioMuted = { view, muted -> muteCalls += view to muted }
        WebMediaSilencerAndroid.runPauseScript = { view -> pauseRuns += view }
    }

    @After
    fun tearDown() {
        RaftAndroidWebViewKeepAlive.drop("test_cleanup")
        WebMediaSilencerAndroid.resetTestHooks()
    }

    private fun artifactConfig(): RaftWebViewConfig =
        RaftWebViewConfig(
            url = artifactUrl,
            allowScripts = true,
            allowNavigation = true,
            domStorageEnabled = true,
            useWideViewPort = false,
            cacheEnabled = true,
            ephemeral = false,
            injectedJavaScript = "",
            allowedNavigationSchemes = setOf("https"),
            hostEventsEnabled = false,
            mainFrameOrigin = webOrigin,
            keepAliveKey = keepAliveKey,
            diagnosticsSurface = RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE,
        )

    private fun shownArtifact(): Triple<Activity, RaftAndroidSandboxWebView, WebView> {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val host = RaftAndroidSandboxWebView(activity, RaftWebViewEvents())
        activity.setContentView(host)
        controller.start().resume().visible()
        idleFor(34)
        host.applyConfig(artifactConfig())
        val webView = host.getChildAt(0) as WebView
        val client = shadowOf(webView).webViewClient
        client.onPageStarted(webView, artifactUrl, null)
        client.onPageFinished(webView, artifactUrl)
        muteCalls.clear()
        pauseRuns.clear()
        return Triple(activity, host, webView)
    }

    private fun idleFor(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @Test
    fun closingTheViewerMutesAtOnceAndPausesAfterTheGrace() {
        val (_, host, webView) = shownArtifact()
        assertFalse(host.isMediaSilenced, "a shown Artifact is heard")

        assertTrue(RaftAndroidWebViewKeepAlive.park(host))
        assertTrue(host.isMediaSilenced)
        assertEquals(listOf(webView to true), muteCalls, "parking mutes the WebView at once")
        assertTrue(pauseRuns.isEmpty(), "media is paused only after the grace")

        idleFor(WEB_MEDIA_PAUSE_GRACE_MS + 50)
        assertEquals(listOf(webView), pauseRuns, "still parked after the grace: its media is paused")

        idleFor(WEB_MEDIA_PAUSE_GRACE_MS * 4)
        assertEquals(1, pauseRuns.size, "paused once")
        assertEquals(listOf(webView to true), muteCalls)
    }

    @Test
    fun reopeningUnmutesAndPlaysNothing() {
        val (activity, host, webView) = shownArtifact()
        assertTrue(RaftAndroidWebViewKeepAlive.park(host))
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS + 50)
        assertEquals(1, pauseRuns.size)

        val taken = RaftAndroidWebViewKeepAlive.take(keepAliveKey, activity, RaftWebViewEvents())
        assertSame(host, taken)
        activity.setContentView(host)
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS * 2)

        assertFalse(host.isMediaSilenced)
        assertEquals(listOf(webView to true, webView to false), muteCalls, "shown again: unmuted")
        assertEquals(1, pauseRuns.size, "nothing else runs in the page")
    }

    @Test
    fun aHandOverWithinTheGraceKeepsPlaying() {
        val (activity, host, webView) = shownArtifact()
        assertTrue(RaftAndroidWebViewKeepAlive.park(host))
        val taken = RaftAndroidWebViewKeepAlive.take(keepAliveKey, activity, RaftWebViewEvents())
        assertSame(host, taken)
        activity.setContentView(host)
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS * 2)

        assertFalse(host.isMediaSilenced)
        assertEquals(listOf(webView to true, webView to false), muteCalls)
        assertTrue(pauseRuns.isEmpty(), "viewer -> mini window hand-over does not pause the page")
    }

    @Test
    fun appInTheBackgroundSilencesTheShownViewer() {
        val (_, host, webView) = shownArtifact()

        host.dispatchWindowVisibilityChanged(View.GONE)
        assertTrue(host.isMediaSilenced)
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS + 50)
        assertEquals(listOf(webView), pauseRuns)

        host.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertFalse(host.isMediaSilenced)
        assertEquals(listOf(webView to true, webView to false), muteCalls)
    }

    @Test
    fun destroyingAParkedViewCancelsThePendingPause() {
        val (_, host, _) = shownArtifact()
        assertTrue(RaftAndroidWebViewKeepAlive.park(host))
        RaftAndroidWebViewKeepAlive.drop("test_drop")
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS * 2)

        assertTrue(host.isDestroyed)
        assertFalse(host.isMediaSilenced)
        assertTrue(pauseRuns.isEmpty(), "a destroyed WebView runs nothing")
    }
}
