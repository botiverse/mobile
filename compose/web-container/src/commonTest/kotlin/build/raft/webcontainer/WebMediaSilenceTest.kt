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

    @Test
    fun framesScriptPausesThenPostsOnlyThePauseRequestIntoEveryFrame() {
        assertTrue(WEB_MEDIA_PAUSE_FRAMES_SCRIPT.startsWith(WEB_MEDIA_PAUSE_SCRIPT), "the page's own media is paused first")
        val posting = WEB_MEDIA_PAUSE_FRAMES_SCRIPT.removePrefix(WEB_MEDIA_PAUSE_SCRIPT)
        assertTrue(posting.contains("postMessage({type:'raft:pause-media'},'*')"))
        assertTrue(posting.contains(".frames"), "frames at every depth, cross-origin ones included")
        assertFalse(posting.contains(".play("))
        assertEquals("raft:pause-media", WEB_MEDIA_PAUSE_MESSAGE_TYPE)
    }

    @Test
    fun frameListenerOnlyPausesOnTheParentsPauseRequest() {
        val script = WEB_MEDIA_FRAME_PAUSE_LISTENER_SCRIPT
        assertTrue(script.contains("if(window.top===window)return;"), "nothing in a top-level document")
        assertTrue(script.contains("e.source!==window.parent&&e.source!==window.top"), "only from the parent (or the top window)")
        assertTrue(script.contains("d.type!=='raft:pause-media'"), "only that message type")
        assertTrue(script.contains(".pause()"))
        assertFalse(script.contains(".play("), "never plays")
        assertFalse(script.contains("postMessage"), "answers nothing and posts nothing")
        assertFalse(script.contains("stopPropagation"), "the page still sees its messages")
        assertFalse(script.contains("eval("))
        assertFalse(script.contains("innerHTML"))
    }

    @Test
    fun frameListenerOriginRulesCoverEachHostAndItsSubdomainsOverHttps() {
        assertEquals(
            setOf("https://raftusercontent.com", "https://*.raftusercontent.com"),
            webMediaFramePauseListenerOriginRules(setOf("raftusercontent.com")),
        )
        assertEquals(
            setOf("https://raftusercontent.com", "https://*.raftusercontent.com"),
            webMediaFramePauseListenerOriginRules(setOf(" RaftUserContent.com ")),
        )
        assertEquals(
            emptySet(),
            webMediaFramePauseListenerOriginRules(
                setOf("", "localhost", "*.raftusercontent.com", "https://raftusercontent.com", "raftusercontent.com:8443", "raftusercontent.com/x", ".raftusercontent.com", "a..b"),
            ),
            "only plain dotted hostnames make rules",
        )
    }
}
