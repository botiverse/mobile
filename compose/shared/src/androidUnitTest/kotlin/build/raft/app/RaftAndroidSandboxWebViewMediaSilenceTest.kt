package build.raft.app

import android.app.Activity
import android.os.Looper
import android.view.View
import android.webkit.WebView
import build.raft.app.data.ARTIFACT_CONTENT_DOMAIN
import build.raft.webcontainer.WEB_MEDIA_PAUSE_FRAMES_SCRIPT
import build.raft.webcontainer.WEB_MEDIA_PAUSE_GRACE_MS
import build.raft.webcontainer.WEB_MEDIA_PAUSE_SCRIPT
import build.raft.webcontainer.WebMediaFramePauseListenerAndroid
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
import kotlin.test.assertNotSame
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
    private val pauseScripts = mutableListOf<String>()
    private val listenerInstalls = mutableListOf<Pair<WebView, Set<String>>>()
    private val listenerRemovals = mutableListOf<WebView>()

    @Before
    fun setUp() {
        RaftAndroidWebViewKeepAlive.drop("test_setup")
        WebMediaSilencerAndroid.setAudioMuted = { view, muted -> muteCalls += view to muted }
        WebMediaSilencerAndroid.runPauseScript = { view, script ->
            pauseRuns += view
            pauseScripts += script
        }
        WebMediaFramePauseListenerAndroid.install = { view, rules ->
            listenerInstalls += view to rules
            val remove: () -> Unit = { listenerRemovals += view }
            remove
        }
    }

    @After
    fun tearDown() {
        RaftAndroidWebViewKeepAlive.drop("test_cleanup")
        WebMediaSilencerAndroid.resetTestHooks()
        WebMediaFramePauseListenerAndroid.resetTestHooks()
    }

    private fun artifactConfig(
        frameHosts: Set<String> = setOf(ARTIFACT_CONTENT_DOMAIN),
        allowScripts: Boolean = true,
    ): RaftWebViewConfig =
        RaftWebViewConfig(
            url = artifactUrl,
            allowScripts = allowScripts,
            allowNavigation = true,
            domStorageEnabled = true,
            useWideViewPort = false,
            cacheEnabled = true,
            ephemeral = false,
            injectedJavaScript = "",
            allowedNavigationSchemes = setOf("https"),
            hostEventsEnabled = false,
            mainFrameOrigin = webOrigin,
            frameHosts = frameHosts,
            keepAliveKey = keepAliveKey,
            diagnosticsSurface = RAFT_ARTIFACT_VIEWER_WEBVIEW_SURFACE,
        )

    private fun shownArtifact(
        config: RaftWebViewConfig = artifactConfig(),
        recoverInBackground: Boolean = false,
    ): Triple<Activity, RaftAndroidSandboxWebView, WebView> {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        val host =
            if (recoverInBackground) {
                RaftAndroidSandboxWebView(activity, RaftWebViewEvents(), isForegroundWindowForRecovery = { true })
            } else {
                RaftAndroidSandboxWebView(activity, RaftWebViewEvents())
            }
        activity.setContentView(host)
        controller.start().resume().visible()
        idleFor(34)
        host.applyConfig(config)
        val webView = host.getChildAt(0) as WebView
        val client = shadowOf(webView).webViewClient
        client.onPageStarted(webView, artifactUrl, null)
        client.onPageFinished(webView, artifactUrl)
        muteCalls.clear()
        pauseRuns.clear()
        pauseScripts.clear()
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

    @Test
    fun theArtifactContentFramePausesItsOwnMedia() {
        val (_, host, webView) = shownArtifact()
        assertEquals(
            listOf(webView to setOf("https://$ARTIFACT_CONTENT_DOMAIN", "https://*.$ARTIFACT_CONTENT_DOMAIN")),
            listenerInstalls,
            "the content frame's origin gets the pause listener at document start, once",
        )

        assertTrue(RaftAndroidWebViewKeepAlive.park(host))
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS + 50)
        assertEquals(
            listOf(WEB_MEDIA_PAUSE_FRAMES_SCRIPT),
            pauseScripts,
            "the pause step posts the request into every frame",
        )
    }

    @Test
    fun noFrameHostsOrNoScriptsRegistersNoListener() {
        val (_, host, _) = shownArtifact(config = artifactConfig(frameHosts = emptySet()))
        assertTrue(listenerInstalls.isEmpty())
        assertTrue(RaftAndroidWebViewKeepAlive.park(host))
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS + 50)
        assertEquals(listOf(WEB_MEDIA_PAUSE_SCRIPT), pauseScripts, "nothing is posted into frames")
        RaftAndroidWebViewKeepAlive.drop("test_reset")

        listenerInstalls.clear()
        shownArtifact(config = artifactConfig(allowScripts = false))
        assertTrue(listenerInstalls.isEmpty(), "scripts off: no document-start script")
    }

    @Test
    fun scriptsTurnedOffDropTheListener() {
        val (_, host, webView) = shownArtifact()
        assertEquals(1, listenerInstalls.size)
        host.applyConfig(artifactConfig(allowScripts = false))
        assertEquals(listOf(webView), listenerRemovals)
        host.applyConfig(artifactConfig(allowScripts = false))
        assertEquals(1, listenerInstalls.size, "unchanged config registers nothing again")
    }

    @Test
    fun aWebViewRebuiltInTheBackgroundStartsSilencedWithTheListener() {
        val (_, host, webView) = shownArtifact(recoverInBackground = true)
        host.dispatchWindowVisibilityChanged(View.GONE)
        assertTrue(host.isMediaSilenced)
        muteCalls.clear()

        // Render process gone while in the background: the WebView is rebuilt at once.
        assertTrue(shadowOf(webView).webViewClient.onRenderProcessGone(webView, null))
        val rebuilt = host.getChildAt(0) as WebView
        assertNotSame(webView, rebuilt)

        assertTrue(host.isMediaSilenced, "the rebuilt WebView is silenced, not heard")
        assertEquals(listOf(rebuilt to true), muteCalls, "the new WebView is muted once it is created")
        assertEquals(listOf(webView), listenerRemovals, "the dead WebView's listener is removed")
        assertEquals(rebuilt, listenerInstalls.last().first, "the rebuilt WebView gets the listener")

        host.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertFalse(host.isMediaSilenced)
        assertEquals(listOf(rebuilt to true, rebuilt to false), muteCalls)
    }

    @Test
    fun destroyingTheHostRemovesTheListener() {
        val (_, host, webView) = shownArtifact()
        host.destroy()
        assertEquals(listOf(webView), listenerRemovals)
    }
}
