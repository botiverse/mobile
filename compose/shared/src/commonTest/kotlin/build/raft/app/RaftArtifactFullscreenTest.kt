package build.raft.app

import build.raft.app.shell.RaftArtifactExpandControl
import build.raft.app.shell.RaftArtifactFullscreenState
import build.raft.app.shell.RaftWideSideColumns
import build.raft.app.shell.raftAppShellTopBarShown
import build.raft.app.shell.toArtifactExpandControl
import build.raft.designsystem.components.RaftPaneGridExpand
import build.raft.designsystem.components.RaftPaneGridExpandControl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftArtifactFullscreenTest {
    @Test
    fun fullscreenStateTracksOwnerAndReleasesCleanly() {
        val state = RaftArtifactFullscreenState()
        val chatOwner = Any()
        val activityOwner = Any()

        assertFalse(state.isActive)
        assertFalse(state.isOwner(chatOwner))
        assertFalse(state.exit())
        assertFalse(state.exitIf(chatOwner))

        assertTrue(state.toggle(chatOwner))
        assertTrue(state.isActive)
        assertTrue(state.isOwner(chatOwner))
        assertFalse(state.isOwner(activityOwner))

        // Another owner cannot accidentally exit chatOwner's full screen.
        assertFalse(state.exitIf(activityOwner))
        assertTrue(state.isActive)
        assertTrue(state.isOwner(chatOwner))

        // Toggling with the same owner exits.
        assertFalse(state.toggle(chatOwner))
        assertFalse(state.isActive)
        assertFalse(state.isOwner(chatOwner))

        // Entering with activityOwner and exiting unconditionally works.
        state.enter(activityOwner)
        assertTrue(state.isOwner(activityOwner))
        assertTrue(state.exit())
        assertFalse(state.isActive)
    }

    @Test
    fun topBarHidesForArtifactFullscreenUnlessWindowTitleBarOwnsTheBand() {
        assertTrue(raftAppShellTopBarShown(hasTopBar = true, keyboardUp = false, artifactFullscreen = false, hasWindowTitleBar = false))
        assertFalse(raftAppShellTopBarShown(hasTopBar = true, keyboardUp = false, artifactFullscreen = true, hasWindowTitleBar = false))
        assertTrue(raftAppShellTopBarShown(hasTopBar = true, keyboardUp = false, artifactFullscreen = true, hasWindowTitleBar = true))
        assertFalse(raftAppShellTopBarShown(hasTopBar = true, keyboardUp = true, artifactFullscreen = true, hasWindowTitleBar = true))
        assertFalse(raftAppShellTopBarShown(hasTopBar = false, keyboardUp = false, artifactFullscreen = true, hasWindowTitleBar = true))
    }

    @Test
    fun hostExpandedFollowsArtifactExpandControlAndPaneGridAdapter() {
        assertNull(raftArtifactViewerHostExpanded(null as RaftArtifactExpandControl?))
        assertNull(raftArtifactViewerHostExpanded(RaftArtifactExpandControl(shown = false, pressed = false) {}))
        assertEquals(false, raftArtifactViewerHostExpanded(RaftArtifactExpandControl(shown = true, pressed = false) {}))
        assertEquals(true, raftArtifactViewerHostExpanded(RaftArtifactExpandControl(shown = true, pressed = true) {}))

        val gridExpand = RaftPaneGridExpand()
        val adapted = RaftPaneGridExpandControl("artifact", shown = true, pressed = false, state = gridExpand).toArtifactExpandControl()
        assertEquals(false, raftArtifactViewerHostExpanded(adapted))
        adapted.toggle()
        assertEquals("artifact", gridExpand.region)
    }

    @Test
    fun wideSideColumnsBackExitsArtifactFullscreenBeforeRowExpandOrClosing() {
        val columns = RaftWideSideColumns()
        val owner = Any()
        columns.artifactFullscreen.enter(owner)
        val logs = mutableListOf<String>()

        assertTrue(columns.back(overlayOpen = false, source = "top_bar") { logs += it })
        assertFalse(columns.artifactFullscreen.isActive)
        assertEquals(listOf("wide_history_back source=top_bar pops=artifact_fullscreen"), logs)

        // Cleared also releases full screen.
        columns.artifactFullscreen.enter(owner)
        columns.cleared()
        assertFalse(columns.artifactFullscreen.isActive)
    }
}
