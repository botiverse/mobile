package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #proj-workspace:#512 / slock#18756: system Back in the Artifact viewer goes back in the page's
 * history (its full-screen table's `pushState` entry) before it closes the viewer, and never past
 * the WebView history entry the session started on.
 */
class RaftArtifactViewerSystemBackTest {
    private val webOrigin = "https://app.raft.build"

    /** A body attached to [back], with a recorder for the page's history Back. */
    private class Body(val back: RaftArtifactViewerSystemBack) {
        val owner = Any()
        var asked = 0

        init {
            back.attach(owner)
            ready(true)
        }

        fun ready(pageReady: Boolean, reached: Boolean = true) =
            back.update(owner, pageReady) {
                asked++
                reached
            }

        fun history(index: Int, sessionEntry: Boolean = true) = back.onHistory(owner, index, sessionEntry)
    }

    @Test
    fun decisionGoesBackOnlyPastTheAnchorOnAReadyPage() {
        assertTrue(raftArtifactViewerSystemBackGoesBackInPage(historyIndex = 3, anchorIndex = 2, pageReady = true))
        assertFalse(raftArtifactViewerSystemBackGoesBackInPage(historyIndex = 2, anchorIndex = 2, pageReady = true))
        assertFalse(raftArtifactViewerSystemBackGoesBackInPage(historyIndex = 1, anchorIndex = 2, pageReady = true))
        assertFalse(raftArtifactViewerSystemBackGoesBackInPage(historyIndex = 3, anchorIndex = 2, pageReady = false))
        // Anchor or index unknown (a host that does not tell): close.
        assertFalse(raftArtifactViewerSystemBackGoesBackInPage(historyIndex = 3, anchorIndex = -1, pageReady = true))
        assertFalse(raftArtifactViewerSystemBackGoesBackInPage(historyIndex = -1, anchorIndex = -1, pageReady = true))
    }

    @Test
    fun keptDocumentBackClosesAtTheSessionEntryNotTheWarmRouteBehindIt() {
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        // A kept document: warm route at 0, an earlier Artifact at 1 (not this session's entry).
        body.history(1, sessionEntry = false)
        assertEquals(-1, back.anchorIndex)
        assertFalse(back.goBackInPage())
        // Routed to this Artifact (pushState): the session starts at 2.
        body.history(2)
        assertEquals(2, back.anchorIndex)
        // On the session entry Back closes, even though the WebView could go back (to 1, 0).
        assertFalse(back.goBackInPage())
        assertEquals(0, body.asked)
        // The page's full-screen table pushes 3: Back goes back in the page.
        body.history(3)
        assertTrue(back.goBackInPage())
        assertEquals(1, body.asked)
        // popstate back on 2: the next Back closes.
        body.history(2)
        assertFalse(back.goBackInPage())
        assertEquals(1, body.asked)
    }

    @Test
    fun aRouterReplaceOnTheSessionEntryDoesNotMoveTheAnchor() {
        // React Router `replace` writes fresh history.state on the same entry: the index stays, the
        // anchor (the WebView's own index) is not in the page's state, so Back still closes there.
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        body.history(4)
        body.history(4) // replaceState: same entry
        assertFalse(back.goBackInPage())
        body.history(5)
        body.history(5) // replace on the table's entry
        assertTrue(back.goBackInPage())
    }

    @Test
    fun theAnchorIsTheFirstSessionEntryOnly() {
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        body.history(2)
        // An in-page switch to another Artifact pushes 3, still this session: the anchor stays at 2.
        body.history(3)
        assertEquals(2, back.anchorIndex)
        assertTrue(back.goBackInPage())
    }

    @Test
    fun notReadyOrUnreachablePageCloses() {
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        body.history(0)
        body.history(1)
        body.ready(false)
        assertFalse(back.goBackInPage()) // loading / error / left
        assertEquals(0, body.asked)
        // The page could not be reached (no top document to run in): close, never a dead Back.
        body.ready(true, reached = false)
        assertFalse(back.goBackInPage())
        assertEquals(1, body.asked)
    }

    @Test
    fun anOldBodysLateDisposeOrStateNeverClobbersTheNewBody() {
        val back = RaftArtifactViewerSystemBack()
        val old = Body(back)
        old.history(1)
        old.history(2)
        // Re-key: the new body attaches first, then the old one's dispose and late callbacks arrive.
        val new = Body(back)
        assertEquals(-1, back.anchorIndex) // the new body starts its own session
        new.history(5)
        new.history(6)
        back.detach(old.owner)
        old.ready(false)
        old.history(9)
        assertEquals(5, back.anchorIndex)
        assertTrue(back.goBackInPage())
        assertEquals(1, new.asked)
        assertEquals(0, old.asked)
        // The new body leaving clears it: Back closes.
        back.detach(new.owner)
        assertFalse(back.goBackInPage())
    }

    @Test
    fun twoBacksBeforeTheNextStateGoBackOnceThenClose() {
        // Back twice in a row on the table's entry (anchor + 1), the page's popstate not yet reported:
        // the first goes back in the page, the second closes instead of asking the page past the anchor.
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        body.history(2)
        body.history(3)
        assertTrue(back.goBackInPage())
        assertFalse(back.goBackInPage())
        assertEquals(1, body.asked)
        // The page's state then confirms the entry: still closes there.
        body.history(2)
        assertFalse(back.goBackInPage())
        assertEquals(1, body.asked)
    }

    @Test
    fun aBackThePageCouldNotTakeLeavesTheIndexAlone() {
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        body.history(2)
        body.history(4)
        body.ready(true, reached = false)
        assertFalse(back.goBackInPage())
        body.ready(true)
        assertTrue(back.goBackInPage())
        assertTrue(back.goBackInPage())
        assertFalse(back.goBackInPage())
        assertEquals(3, body.asked) // the unreachable ask, then two that went back
    }

    @Test
    fun aRebuiltWebViewAfterTheRendererIsGoneAnchorsAgain() {
        // Android renderer gone: the WebView is rebuilt and its history starts again at 0.
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        body.history(3)
        body.history(5)
        back.onDocumentReset(body.owner)
        assertEquals(-1, back.anchorIndex)
        assertFalse(back.goBackInPage())
        assertEquals(0, body.asked)
        // The restored document's first state is not yet a session entry (not armed): no anchor.
        body.history(0, sessionEntry = false)
        assertEquals(-1, back.anchorIndex)
        // Armed on this Artifact again: anchored at the new list's index, not the old 3.
        body.history(0)
        assertEquals(0, back.anchorIndex)
        assertFalse(back.goBackInPage())
        body.history(1)
        assertTrue(back.goBackInPage())
        assertEquals(1, body.asked)
    }

    @Test
    fun aNewDocumentLoadAnchorsAgainOnItsSessionEntry() {
        val back = RaftArtifactViewerSystemBack()
        val body = Body(back)
        body.history(1)
        body.history(2)
        // A full document load commits: the old anchor no longer applies.
        back.onDocumentReset(body.owner)
        assertFalse(back.goBackInPage())
        body.history(3)
        assertEquals(3, back.anchorIndex)
        assertFalse(back.goBackInPage())
        assertEquals(0, body.asked)
    }

    @Test
    fun anOldBodysDocumentResetNeverClearsTheNewBodysAnchor() {
        val back = RaftArtifactViewerSystemBack()
        val old = Body(back)
        old.history(1)
        val new = Body(back)
        new.history(4)
        new.history(5)
        back.onDocumentReset(old.owner)
        assertEquals(4, back.anchorIndex)
        assertTrue(back.goBackInPage())
    }

    @Test
    fun canGoBackInPageTracksAnchorMultiHopSwitchAndCleanup() {
        val back = RaftArtifactViewerSystemBack()
        assertFalse(back.canGoBackInPage)
        val body = Body(back)
        // Before the session anchors, and on the Feed's own anchor entry: native edge swipe closes.
        body.history(1, sessionEntry = false)
        assertFalse(back.canGoBackInPage)
        body.history(2)
        assertFalse(back.canGoBackInPage)
        // Feed -> Artifact B -> Artifact C: edge swipe / system Back stays inside the page.
        body.history(3)
        assertTrue(back.canGoBackInPage)
        body.history(4)
        assertTrue(back.canGoBackInPage)
        // First Back (C -> B): still past anchor, so canGoBackInPage stays true.
        assertTrue(back.goBackInPage())
        assertTrue(back.canGoBackInPage)
        // Second Back (B -> Feed): back on anchor, immediately drops to false so the next swipe closes.
        assertTrue(back.goBackInPage())
        assertFalse(back.canGoBackInPage)
        assertFalse(back.goBackInPage())
        assertEquals(2, body.asked)

        // Turning pageReady off, resetting the document, or detaching immediately drops canGoBackInPage.
        body.history(3)
        assertTrue(back.canGoBackInPage)
        body.ready(false)
        assertFalse(back.canGoBackInPage)
        body.ready(true)
        assertTrue(back.canGoBackInPage)
        back.onDocumentReset(body.owner)
        assertFalse(back.canGoBackInPage)

        body.history(0)
        body.history(1)
        assertTrue(back.canGoBackInPage)
        back.detach(body.owner)
        assertFalse(back.canGoBackInPage)
    }

    @Test
    fun takesBackSwipeOnlyForFullScreenOverlayOrInPageHistory() {
        assertFalse(raftArtifactViewerTakesBackSwipe(inColumn = false, overlayTakesBack = false, canGoBackInPage = false))
        assertTrue(raftArtifactViewerTakesBackSwipe(inColumn = false, overlayTakesBack = false, canGoBackInPage = true))
        assertTrue(raftArtifactViewerTakesBackSwipe(inColumn = false, overlayTakesBack = true, canGoBackInPage = false))
        assertTrue(raftArtifactViewerTakesBackSwipe(inColumn = false, overlayTakesBack = true, canGoBackInPage = true))
        assertFalse(raftArtifactViewerTakesBackSwipe(inColumn = true, overlayTakesBack = false, canGoBackInPage = false))
        assertFalse(raftArtifactViewerTakesBackSwipe(inColumn = true, overlayTakesBack = true, canGoBackInPage = true))
    }

    @Test
    fun historyBackScriptIsGuardedToTheTopLevelWebDocument() {
        val script = raftArtifactViewerHistoryBackScript(webOrigin)
        assertTrue("window.top !== window" in script)
        assertTrue("window.history.back()" in script)
    }
}
