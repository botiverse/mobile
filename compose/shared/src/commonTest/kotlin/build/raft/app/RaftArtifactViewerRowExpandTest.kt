package build.raft.app

import build.raft.app.data.ArtifactLinkTarget
import build.raft.designsystem.components.RaftPaneGridExpand
import build.raft.designsystem.components.RaftPaneGridExpandControl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#636 (agreed with the web owner): the Artifact column's Expand is the row's (#189 rule 5), drawn by the
 * page after its ⋯ once it draws the only bar. `hostMenu` names `row-expand` in the column only (where `hostHead` is
 * sent); a tap asks the App with `#host=row-expand`; the state is `hostExpanded=on|off` (absent: not offered now),
 * replaced in the address in place as `hostDesktop` is, so expanding and restoring never reload the document.
 */
class RaftArtifactViewerRowExpandTest {
    private val web = "https://app.raft.build"
    private val channel = "c0c0c0c0-0000-4000-8000-000000000001"
    private val artifact = ArtifactLinkTarget("pt_d65a0269-1111-4000-8000-000000000001")

    @Test
    fun rowExpandIsNamedInTheColumnOnly() {
        assertEquals("desktop-mode,copy-link,share-link,row-expand", raftArtifactViewerHostMenu(true, floatWindowOffered = false, rowExpandOffered = true))
        assertEquals("copy-link,share-link,row-expand", raftArtifactViewerHostMenu(false, floatWindowOffered = false, rowExpandOffered = true))
        assertFalse("row-expand" in raftArtifactViewerHostMenu(true))
        assertFalse("row-expand" in RAFT_ARTIFACT_VIEWER_HOST_MENU)
        assertFalse("row-expand" in RaftArtifactViewerEmbedQuery)
        // In the column (the head height sent): the page, a prewarm and a kept page moved to another Artifact.
        val column = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 56, langTag = "zh-CN", desktopModeOffered = false, floatWindowOffered = false)
        assertTrue("hostMenu=copy-link,share-link,row-expand&" in column)
        assertTrue("row-expand" in raftArtifactViewerWarmUrl(web, channel, 44, "zh-CN", false, floatWindowOffered = false))
        assertTrue("row-expand" in raftArtifactViewerNavigateScript(web, "", artifact, channel, 56))
        // A page of its own (a phone, the float window): none.
        val page = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, langTag = "zh-CN")
        assertFalse("row-expand" in page)
        assertFalse("row-expand" in raftArtifactViewerWarmUrl(web, channel))
        assertFalse("row-expand" in raftArtifactViewerNavigateScript(web, "", artifact, channel))
    }

    @Test
    fun thePagesRowExpandRequestIsRead() {
        val page = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 56)
        assertEquals(RaftArtifactViewerHostAction.RowExpand, raftArtifactViewerHostAction("$page#host=row-expand"))
        assertNull(raftArtifactViewerHostAction("$page#host=row-expanded"))
        assertNull(raftArtifactViewerHostAction("$page#row-expand"))
    }

    @Test
    fun hostExpandedFollowsTheRowsExpand() {
        val state = RaftPaneGridExpand()
        assertNull(raftArtifactViewerHostExpanded(null), "outside a planned row")
        // A row with no other column: no Expand (web useRowExpand `shown`).
        assertNull(raftArtifactViewerHostExpanded(RaftPaneGridExpandControl("artifact", shown = false, pressed = false, state = state)))
        assertEquals(false, raftArtifactViewerHostExpanded(RaftPaneGridExpandControl("artifact", shown = true, pressed = false, state = state)))
        assertEquals(true, raftArtifactViewerHostExpanded(RaftPaneGridExpandControl("artifact", shown = true, pressed = true, state = state)))
        // The page's tap toggles the shell's state for the column's region, and again restores it.
        RaftPaneGridExpandControl("artifact", shown = true, pressed = false, state = state).toggle()
        assertEquals("artifact", state.region)
        RaftPaneGridExpandControl("artifact", shown = true, pressed = true, state = state).toggle()
        assertNull(state.region)
    }

    @Test
    fun hostExpandedIsWrittenInPlace() {
        val page = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 56) + "&hostToolbar=1#panel=comments"
        val on = raftArtifactViewerWithHostExpanded(page, true)
        assertTrue(on.endsWith("&hostToolbar=1&hostExpanded=on#panel=comments"), on)
        assertTrue(raftArtifactViewerAddressSaysExpanded(on, true))
        assertFalse(raftArtifactViewerAddressSaysExpanded(on, false))
        assertFalse(raftArtifactViewerAddressSaysExpanded(page, false))
        assertTrue(raftArtifactViewerAddressSaysExpanded(page, null))
        val off = raftArtifactViewerWithHostExpanded(on, false)
        assertEquals(page.replace("#panel", "&hostExpanded=off#panel"), off)
        assertEquals(page, raftArtifactViewerWithHostExpanded(off, null))
        // The page's address is replaced and the page told: no history entry, no load.
        val script = raftArtifactViewerHostExpandedScript(web, true)
        assertTrue("\"hostExpanded\"" in script)
        assertTrue("\"on\"" in script)
        assertTrue("history.replaceState" in script)
        assertTrue("raft:host-state" in script)
        assertFalse("reload" in script)
        assertFalse("location.assign" in script)
        assertFalse("location.href =" in script)
        assertTrue("var value = null;" in raftArtifactViewerHostExpandedScript(web, null))
    }

    @Test
    fun expandingNeverChangesWhetherAKeptDocumentIsReused() {
        val booted = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 56, desktopModeOffered = false, floatWindowOffered = false)
        for (expanded in listOf(true, false, null)) {
            val now = raftArtifactViewerWithHostExpanded("$booted&hostToolbar=1", expanded)
            val kept = RaftWebViewKeptDocument(src = booted, currentUrl = now, loaded = true)
            assertTrue(raftArtifactViewerKeptDocumentHostMenuMatches(kept, desktopModeOffered = false, floatWindowOffered = false))
            val noSrc = RaftWebViewKeptDocument(src = "", currentUrl = now, loaded = true)
            assertTrue(raftArtifactViewerKeptDocumentHostMenuMatches(noSrc, desktopModeOffered = false, floatWindowOffered = false))
        }
    }
}
