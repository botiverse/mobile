package build.raft.app.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.RaftBackHandler
import build.raft.app.shell.RaftArtifactColumnPane
import build.raft.app.shell.RaftProfileColumnPanes

/**
 * Deterministic wide-screen Back / Esc / `Cmd+[` arbitration step (#proj-mobile:#774 PR 5).
 *
 * Precedence (after top-page internal handlers such as dialogs, inline editors, and WebView history,
 * which register inside the active page after the enclosing arbiter):
 * 1. [ExitArtifactFullscreen] — exit in-window Artifact fullscreen
 * 2. [RestoreRowExpand] — restore an expanded `RaftPaneGrid` row
 * 3. [PopArtifactColumn] / [PopProfileColumn] — pop/close the top visible Supporting pane
 *    (`LocalRaftPaneGridColumnShown`-aware; last-opened wins across Artifact vs Profile/Details)
 * 4. [PopDetailSubStack] — pop a visible main detail sub-stack (`depth > 1`)
 * 5. [Existing] — hand off to the enclosing shell history / platform Back
 */
internal enum class RaftBackArbiterAction(val diagnosticsName: String) {
    ExitArtifactFullscreen("artifact_fullscreen"),
    RestoreRowExpand("row_expand"),
    PopArtifactColumn("artifact_column"),
    PopProfileColumn("profile_column"),
    PopDetailSubStack("detail_sub_stack"),
    Existing("existing"),
}

/**
 * Pure snapshot of wide-screen Back arbitration inputs.
 *
 * Every column visibility flag ([profileShown], [artifactShown], [detailSubStackShown]) comes from
 * `LocalRaftPaneGridColumnShown` (or equivalent visible-pane reporting) so columns hidden behind
 * `RaftPaneGrid` row tabs never intercept Back.
 */
@Immutable
internal data class RaftBackArbiterState(
    val active: Boolean = true,
    val overlayOpen: Boolean = false,
    val artifactFullscreenActive: Boolean = false,
    val rowExpanded: Boolean = false,
    val profile: RaftProfileColumnPanes = RaftProfileColumnPanes(),
    val profileShown: Boolean = false,
    val artifact: RaftArtifactColumnPane = RaftArtifactColumnPane(),
    val artifactShown: Boolean = false,
    val detailSubStackDepth: Int = 1,
    val detailSubStackShown: Boolean = false,
)

/**
 * Resolves the single next Back action for wide-screen multi-pane layouts.
 */
internal fun raftArbitrateWideBack(state: RaftBackArbiterState): RaftBackArbiterAction {
    if (!state.active || state.overlayOpen) return RaftBackArbiterAction.Existing
    if (state.artifactFullscreenActive) return RaftBackArbiterAction.ExitArtifactFullscreen
    if (state.rowExpanded) return RaftBackArbiterAction.RestoreRowExpand
    val profileVisible = state.profileShown && state.profile.isOpen
    val artifactVisible = state.artifactShown && state.artifact.isOpen
    if (artifactVisible && (state.artifact.isOnTopOf(state.profile) || !profileVisible)) {
        return RaftBackArbiterAction.PopArtifactColumn
    }
    if (profileVisible) {
        return RaftBackArbiterAction.PopProfileColumn
    }
    if (raftPaneNavHandlesBack(active = state.active, columnShown = state.detailSubStackShown, depth = state.detailSubStackDepth)) {
        return RaftBackArbiterAction.PopDetailSubStack
    }
    return RaftBackArbiterAction.Existing
}

/**
 * Single wide-screen [RaftBackHandler] governed by [raftArbitrateWideBack].
 *
 * Composed BEFORE `RaftPaneGrid` / pane content so top-page internal handlers (dialogs, inline
 * editors, WebView history) naturally run first. Re-keys on the resolved [RaftBackArbiterAction]
 * when active so escalating into fullscreen or row-expand reliably takes priority over older
 * non-modal handlers in the main pane, while any modal opened afterward still wins Step 1.
 */
@Composable
internal fun RaftBackArbiter(
    state: () -> RaftBackArbiterState,
    onExitArtifactFullscreen: () -> Unit = {},
    onRestoreRowExpand: () -> Unit = {},
    onPopArtifactColumn: () -> Unit = {},
    onPopProfileColumn: () -> Unit = {},
    onPopDetailSubStack: () -> Unit = {},
    labelPrefix: String = "raft_back_arbiter",
) {
    val currentState by rememberUpdatedState(state)
    val currentExitFullscreen by rememberUpdatedState(onExitArtifactFullscreen)
    val currentRestoreExpand by rememberUpdatedState(onRestoreRowExpand)
    val currentPopArtifact by rememberUpdatedState(onPopArtifactColumn)
    val currentPopProfile by rememberUpdatedState(onPopProfileColumn)
    val currentPopDetail by rememberUpdatedState(onPopDetailSubStack)
    val action = raftArbitrateWideBack(state())
    if (action == RaftBackArbiterAction.Existing) return
    key(action) {
        RaftBackHandler(
            enabled = true,
            label = "${labelPrefix}_${action.diagnosticsName}",
            blocksBackSwipe = false,
        ) {
            when (raftArbitrateWideBack(currentState())) {
                RaftBackArbiterAction.ExitArtifactFullscreen -> currentExitFullscreen()
                RaftBackArbiterAction.RestoreRowExpand -> currentRestoreExpand()
                RaftBackArbiterAction.PopArtifactColumn -> currentPopArtifact()
                RaftBackArbiterAction.PopProfileColumn -> currentPopProfile()
                RaftBackArbiterAction.PopDetailSubStack -> currentPopDetail()
                RaftBackArbiterAction.Existing -> Unit
            }
        }
    }
}
