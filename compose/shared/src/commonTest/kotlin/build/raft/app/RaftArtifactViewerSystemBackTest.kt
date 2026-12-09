package build.raft.app

import build.raft.app.data.ArtifactLinkTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #proj-workspace:#512 / slock#18756: system Back in the Artifact viewer goes back in the page's
 * history (its full-screen table's `pushState` entry) before it closes the viewer.
 */
class RaftArtifactViewerSystemBackTest {
    private val webOrigin = "https://app.raft.build"

    @Test
    fun backAsksThePageOnlyWithHistoryAndAReadyPage() {
        assertTrue(raftArtifactViewerSystemBackAsksPage(canGoBack = true, pageReady = true))
        assertFalse(raftArtifactViewerSystemBackAsksPage(canGoBack = false, pageReady = true))
        assertFalse(raftArtifactViewerSystemBackAsksPage(canGoBack = true, pageReady = false))
    }

    @Test
    fun withPageHistoryBackGoesToThePageAndDoesNotClose() {
        val asked = mutableListOf<Unit>()
        val back = RaftArtifactViewerSystemBack().apply {
            canGoBack = true
            pageReady = true
            askPage = { asked += Unit; true }
        }
        assertTrue(back.goBackInPage())
        assertEquals(1, asked.size)
    }

    @Test
    fun withoutHistoryOrPageBackCloses() {
        var asked = 0
        val back = RaftArtifactViewerSystemBack().apply { askPage = { asked++; true } }
        back.pageReady = true
        assertFalse(back.goBackInPage()) // no history
        back.canGoBack = true
        back.pageReady = false
        assertFalse(back.goBackInPage()) // loading / error / left
        assertEquals(0, asked)
        // The page could not be reached (no top document to run in): close, never a dead Back.
        back.pageReady = true
        back.askPage = { false }
        assertFalse(back.goBackInPage())
    }

    @Test
    fun backScriptGoesBackPastTheSessionEntryAndClosesOnIt() {
        val script = raftArtifactViewerSystemBackScript(webOrigin)
        // Guarded to the top-level document of the web origin.
        assertTrue("window.top !== window" in script)
        assertTrue("window.history.back()" in script)
        assertTrue("__raftViewerBase" in script)
        assertTrue("window.location.hash = 'host=close'" in script)
        // The close it asks for is the page's own Back, which the viewer acts on.
        assertTrue(raftArtifactViewerAsksHostClose("$webOrigin/embed/artifacts/pt_abc#host=close"))
    }

    @Test
    fun theSessionEntryIsMarkedKeepingThePagesState() {
        val mark = raftArtifactViewerMarkHistoryBaseScript(webOrigin)
        assertTrue("window.top !== window" in mark)
        assertTrue("raftNext.__raftViewerBase = 1" in mark)
        assertTrue("window.history.replaceState(raftNext, '', window.location.href)" in mark)
        // A kept document routed to this Artifact marks the entry it lands on (after its pushState).
        val navigate =
            raftArtifactViewerNavigateScript(webOrigin, "", ArtifactLinkTarget("pt_abc", null), null, null, null)
        assertTrue(navigate.indexOf("pushState") < navigate.indexOf("__raftViewerBase = 1"), navigate)
        assertTrue(navigate.indexOf("__raftViewerBase = 1") < navigate.indexOf("new PopStateEvent"), navigate)
    }
}
