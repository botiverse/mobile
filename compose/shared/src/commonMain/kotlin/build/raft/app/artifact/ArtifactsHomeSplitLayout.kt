package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.nav.RaftBackArbiterAction
import build.raft.app.nav.RaftBackArbiterState
import build.raft.app.nav.RaftSupportingPaneSlot
import build.raft.app.nav.RaftWideOverlayBackArbiter
import build.raft.app.nav.raftArbitrateWideBack
import build.raft.app.resources.*
import build.raft.app.shell.LocalRaftArtifactFullscreen
import build.raft.app.shell.RAFT_ARTIFACT_COLUMN_CELL
import build.raft.app.shell.RaftArtifactColumnCell
import build.raft.app.shell.RaftArtifactColumnPane
import build.raft.app.shell.RaftChildPage
import build.raft.app.shell.RaftColumnCellShownReport
import build.raft.app.shell.RaftPaneEntry
import build.raft.app.shell.RaftPaneGrid
import build.raft.app.shell.RaftPaneHost
import build.raft.app.shell.RaftShownCells
import build.raft.app.shell.raftArtifactColumn
import build.raft.designsystem.components.RaftPaneGridExpand
import build.raft.designsystem.focus.RaftFocusRegion
import build.raft.designsystem.focus.RaftFocusRegionHost
import kotlinx.serialization.json.JsonObject

/*
 * Wide split-column Artifact viewer layout for the Artifacts home page (web `ArtifactsRoute.tsx` +
 * `ArtifactsDashboard.tsx`, botiverse/slock #16418):
 * - On wide windows (`wide == true`), clicking an Artifact tile or row opens the viewer in a split
 *   column right of the list using the shared `RaftPaneGridColumns.Artifact` width (480dp default,
 *   480dp contentMin, 160dp min, persisted under `raftPaneGrid:width:artifact` shared with the
 *   conversation's Artifact column). The list keeps its own main-pane bounds (`ArtifactsList`,
 *   contentMin 360dp) and stays interactive beside the viewer.
 * - Focus Mode / Expand (#189 rule 5, [expand]): expanding the `"artifact"` region fills the row,
 *   leaving the list at 160dp. First Back restores side-by-side without closing the viewer; second
 *   Back closes the viewer column (`RaftArtifactColumnCell`). Opening another Artifact while
 *   expanded restores side-by-side so the list and viewer stay in view.
 * - On narrow / phone viewports (`wide == false`), no split column is mounted and the caller pushes
 *   the full-screen viewer page as before while keeping the list mounted underneath.
 */

internal object ArtifactsHomeSplitTags {
    const val Viewer = "artifacts-dashboard-viewer"
}

/** The Artifact id currently shown in this split column, or null when closed. */
internal fun RaftArtifactColumnPane.currentArtifactIdOrNull(): String? =
    entry?.pageData?.toKuiklyJson()?.raftArtifactViewerTargetOrNull()?.id

@Composable
internal fun ArtifactsHomeSplitLayout(
    wide: Boolean,
    artifact: () -> RaftArtifactColumnPane,
    onArtifactChange: (RaftArtifactColumnPane) -> Unit,
    active: Boolean,
    expand: RaftPaneGridExpand = remember { RaftPaneGridExpand() },
    modifier: Modifier = Modifier,
    page: @Composable (entry: RaftPaneEntry, active: Boolean) -> Unit = { entry, pageActive ->
        val pageData = remember(entry) { entry.pageData.toKuiklyJson() }
        RaftChildPage(pageName = entry.pageName, pageData = pageData, modifier = Modifier.fillMaxSize(), active = pageActive)
    },
    list: @Composable () -> Unit,
) {
    if (!wide) {
        Box(modifier) {
            CompositionLocalProvider(LocalRaftArtifactOpenInColumn provides false) {
                list()
            }
        }
        return
    }
    val currentActive by rememberUpdatedState(active)
    val currentArtifact by rememberUpdatedState(artifact)
    val currentOnArtifactChange by rememberUpdatedState(onArtifactChange)
    val artifactShownCells = remember { RaftShownCells() }
    val changeArtifact: (RaftArtifactColumnPane) -> Unit =
        remember(expand) {
            { next: RaftArtifactColumnPane ->
                val opened = next.entry != null && next.entry.id != currentArtifact().entry?.id
                if (opened) expand.restore()
                currentOnArtifactChange(next)
            }
        }
    val openArtifact: (String, JsonObject) -> Unit =
        remember(changeArtifact) {
            { name: String, data: JsonObject ->
                changeArtifact(currentArtifact().open(name, data))
            }
        }
    val shellHost = LocalRaftHost.current
    val fullscreen = LocalRaftArtifactFullscreen.current
    val currentFullscreen by rememberUpdatedState(fullscreen)
    val artifactFullscreenOwner = remember { Any() }
    val artifactOpen = artifact().isOpen
    val artifactFilling = artifactOpen && fullscreen?.isOwner(artifactFullscreenOwner) == true
    val backArbiterState: () -> RaftBackArbiterState = {
        val now = currentArtifact()
        val fullscreenActive = now.isOpen && currentFullscreen?.isOwner(artifactFullscreenOwner) == true
        RaftBackArbiterState(
            active = currentActive,
            artifactFullscreenActive = fullscreenActive,
            rowExpanded = expand.region != null,
            artifact = now,
            artifactShown = artifactShownCells.isShown,
        )
    }
    val arbitrateSupportingBack: () -> Unit = {
        when (raftArbitrateWideBack(backArbiterState())) {
            RaftBackArbiterAction.ExitArtifactFullscreen -> currentFullscreen?.exitIf(artifactFullscreenOwner)
            RaftBackArbiterAction.RestoreRowExpand -> expand.restore()
            RaftBackArbiterAction.PopArtifactColumn -> {
                currentFullscreen?.exitIf(artifactFullscreenOwner)
                changeArtifact(currentArtifact().cleared())
            }
            else -> Unit
        }
    }
    // Outer overlay/expand Back arbiter (#proj-mobile:#774 PR 5): handles ONLY Artifact fullscreen
    // and row expand; the Artifact cell's persistent RaftSupportingCellBackHandler handles column close.
    RaftWideOverlayBackArbiter(
        state = backArbiterState,
        onExitArtifactFullscreen = { currentFullscreen?.exitIf(artifactFullscreenOwner) },
        onRestoreRowExpand = { expand.restore() },
        labelPrefix = "artifacts_home_split",
    )
    val artifactColumn =
        if (artifactOpen) {
            raftArtifactColumn {
                RaftColumnCellShownReport(host = false, key = RAFT_ARTIFACT_COLUMN_CELL, cells = artifactShownCells, report = {})
                CompositionLocalProvider(LocalRaftHost provides shellHost) {
                    RaftFocusRegionHost(
                        region = RaftFocusRegion.SupportingPane,
                        modifier = Modifier.fillMaxSize().testTag(ArtifactsHomeSplitTags.Viewer),
                    ) {
                        RaftArtifactColumnCell(
                            pane = artifact,
                            active = active,
                            onChange = changeArtifact,
                            openArtifact = openArtifact,
                            openSupporting = { name, data -> shellHost.navigator.openPage(name, data) },
                            fullscreenOwner = artifactFullscreenOwner,
                            onEnterFullscreen = { expand.restore() },
                            handlesOverlayBack = false,
                            onArbitrateBack = arbitrateSupportingBack,
                            page = page,
                        )
                    }
                }
            }
        } else {
            null
        }
    val mainTabLabel = stringResource(Res.string.artifacts_dashboard_title)
    RaftPaneHost(
        wide = true,
        openInPane = { supporting, pageName, pageData ->
            if (supporting.slot == RaftSupportingPaneSlot.Artifact && pageName == RAFT_ARTIFACT_VIEWER_PAGE) {
                openArtifact(pageName, pageData)
            } else {
                shellHost.navigator.openPage(pageName, pageData)
            }
        },
    ) {
        CompositionLocalProvider(LocalRaftArtifactOpenInColumn provides true) {
            RaftPaneGrid(
                columns = listOfNotNull(artifactColumn),
                modifier = modifier,
                fillColumn = RaftPaneGridColumns.Artifact.id.takeIf { artifactFilling },
                mainBounds = RaftPaneGridColumns.ArtifactsList,
                mainTabLabel = mainTabLabel,
                expand = expand,
                main = list,
            )
        }
    }
}
