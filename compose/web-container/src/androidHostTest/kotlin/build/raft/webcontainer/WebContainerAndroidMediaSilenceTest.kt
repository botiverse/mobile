package build.raft.webcontainer

import android.app.Activity
import android.content.MutableContextWrapper
import android.os.Looper
import android.os.SystemClock
import android.webkit.WebView
import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.pool.WebContainerPoolKey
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** #222: a parked WebContainer (closed Artifact viewer) is muted at once, paused after the grace, unmuted when shown. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebContainerAndroidMediaSilenceTest {
    private val muteCalls = mutableListOf<Pair<WebView, Boolean>>()
    private val pauseRuns = mutableListOf<WebView>()
    private val createdHosts = mutableListOf<WebContainerAndroidView>()
    private lateinit var activity: Activity

    @Before
    fun setUp() {
        WebContainerAndroidKeepAlive.clearAll()
        WebMediaSilencerAndroid.setAudioMuted = { view, muted -> muteCalls += view to muted }
        WebMediaSilencerAndroid.runPauseScript = { view, _ -> pauseRuns += view }
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        activity = controller.get()
        controller.start().resume().visible()
        idleFor(34)
    }

    @After
    fun tearDown() {
        createdHosts.forEach { it.destroy() }
        createdHosts.clear()
        WebContainerAndroidKeepAlive.clearAll()
        WebMediaSilencerAndroid.resetTestHooks()
    }

    private fun idleFor(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private val config =
        WebContainerConfig(
            url = "https://app.raft.build/artifacts/pt_media?embed=raft-settings-v1&shell=host",
            surfaceId = "artifact_viewer",
            isolationScope = WebIsolationScope.Default,
            allowScripts = true,
            domStorageEnabled = true,
            cacheEnabled = true,
            keepAliveKey = "artifact-viewer|https://app.raft.build|env|u1|s1|artifact=pt_media|conv=c1|head=|lang=en",
            isDarkTheme = false,
            navigationPolicy =
                WebNavigationPolicy(
                    allowNavigation = true,
                    allowedSchemes = setOf("https"),
                    lockedMainFrameOrigin = WebContainerOrigin("https", "app.raft.build"),
                ),
        )

    @Test
    fun parkMutesThenPausesAndReopenUnmutesWithoutPlaying() {
        val host =
            WebContainerAndroidView(
                context = MutableContextWrapper(activity),
                initialConfig = config,
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                fileChooser = null,
                watchdogPolicy = WebContainerWatchdogPolicy(),
                nowMs = SystemClock::uptimeMillis,
            )
        createdHosts += host
        activity.setContentView(host)
        idleFor(34)
        val webView = host.getChildAt(0) as WebView
        val client = shadowOf(webView).webViewClient
        client.onPageStarted(webView, config.url, null)
        client.onPageCommitVisible(webView, config.url)
        client.onPageFinished(webView, config.url)
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS * 2)
        assertFalse(host.isMediaSilenced, "a shown page is heard")
        muteCalls.clear()
        pauseRuns.clear()

        assertTrue(WebContainerAndroidKeepAlive.park(host))
        assertTrue(host.isMediaSilenced)
        assertEquals(listOf(webView to true), muteCalls, "closing mutes at once")
        assertTrue(pauseRuns.isEmpty())
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS + 50)
        assertEquals(listOf(webView), pauseRuns, "still parked after the grace: media paused")

        val taken =
            WebContainerAndroidKeepAlive.take(
                key = WebContainerPoolKey(config.keepAliveKey!!, WebIsolationScope.Default, isDarkTheme = false),
                hostContext = activity,
                events = WebContainerEvents(),
                jsbRegistry = JsbRegistry.Empty,
                resourceInterceptor = null,
                telemetrySink = null,
                fileChooser = null,
                incomingConfig = config,
            )
        assertSame(host, taken)
        activity.setContentView(host)
        idleFor(WEB_MEDIA_PAUSE_GRACE_MS * 2)
        assertFalse(host.isMediaSilenced)
        assertEquals(listOf(webView to true, webView to false), muteCalls, "shown again: unmuted")
        assertEquals(1, pauseRuns.size, "nothing is played or paused again")
    }
}
