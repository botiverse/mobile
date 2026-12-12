package build.raft.webcontainer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #222: a closed (parked) or off-screen page is silenced once and heard again once shown. */
class WebMediaSilenceTest {
    @Test
    fun gateIsEdgeTriggered() {
        val gate = WebMediaSilenceGate()
        assertFalse(gate.silenced)
        assertNull(gate.sync(false), "an unsilenced page has nothing to lift")

        assertEquals(WebMediaSilenceTransition.Silence, gate.sync(true))
        assertTrue(gate.silenced)
        assertNull(gate.sync(true), "silencing twice calls the native APIs once")

        assertEquals(WebMediaSilenceTransition.Unsilence, gate.sync(false))
        assertFalse(gate.silenced)
        assertNull(gate.sync(false))
    }

    @Test
    fun resetForgetsWithoutATransition() {
        val gate = WebMediaSilenceGate()
        gate.sync(true)
        gate.reset()
        assertFalse(gate.silenced)
        assertEquals(WebMediaSilenceTransition.Silence, gate.sync(true), "a rebuilt WebView is silenced again")
    }

    @Test
    fun parkedOrOffScreenPagesAreSilenced() {
        assertTrue(webMediaShouldSilence(destroyed = false, parkedForKeepAlive = true, onVisibleWindow = false))
        assertTrue(webMediaShouldSilence(destroyed = false, parkedForKeepAlive = true, onVisibleWindow = true))
        assertTrue(webMediaShouldSilence(destroyed = false, parkedForKeepAlive = false, onVisibleWindow = false))
        assertFalse(webMediaShouldSilence(destroyed = false, parkedForKeepAlive = false, onVisibleWindow = true))
        assertFalse(webMediaShouldSilence(destroyed = true, parkedForKeepAlive = true, onVisibleWindow = false))
    }

    @Test
    fun pauseScriptOnlyPausesAndNeverPlays() {
        assertTrue(WEB_MEDIA_PAUSE_SCRIPT.contains("querySelectorAll('audio,video')"))
        assertTrue(WEB_MEDIA_PAUSE_SCRIPT.contains(".pause()"))
        assertTrue(WEB_MEDIA_PAUSE_SCRIPT.contains("contentDocument"), "same-origin frames are reached too")
        assertFalse(WEB_MEDIA_PAUSE_SCRIPT.contains(".play("), "shown again, nothing is played for the page")
        assertTrue(WEB_MEDIA_PAUSE_GRACE_MS in 1L..1_000L)
    }
}
