package build.raft.app.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.RaftBackHandler
import build.raft.app.shell.RaftArtifactColumnPane
import build.raft.app.shell.RaftProfileColumnPanes
import build.raft.designsystem.components.LocalRaftPaneGridColumnShown

/**
 * Deterministic wide-screen Back / Esc / `Cmd+[` arbitration step (#proj-mobile:#774 PR 5).
 *
 * Arbitration is split cleanly across two cooperating layers that both evaluate
 * [raftArbitrateWideBack]:
 * - Outer [RaftWideOverlayBackArbiter]: handles ONLY [ExitArtifactFullscreen] and
 *   [RestoreRowExpand], re-keyed on active overlay step so it never re-registers supporting-pane
 *   handlers above open in-page steps.
 * - Cell-level persistent [RaftSupportingCellBackHandler]: composed inside each supporting cell
 *   BEFORE [RaftPaneNavDisplay] (which sets `handlesBack = false`), delegating to
 *   [raftArbitrateWideBack] so top-page internal handlers (dialogs, inline editors, WebView
 *   history) always register AFTER the cell handler and win Step 1.
 *
 * Precedence (after top-page internal handlers):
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
 * Returns [RaftBackArbiterAction.ExitArtifactFullscreen] or [RaftBackArbiterAction.RestoreRowExpand]
 * when [raftArbitrateWideBack] resolves to an outer overlay/expand step; null otherwise.
 */
internal fun raftArbitrateWideOverlayBack(state: RaftBackArbiterState): RaftBackArbiterAction? =
    when (val action = raftArbitrateWideBack(state)) {
        RaftBackArbiterAction.ExitArtifactFullscreen,
        RaftBackArbiterAction.RestoreRowExpand -> action
        else -> null
    }

/**
 * Outer wide-screen overlay/expand [RaftBackHandler] governed by [raftArbitrateWideBack].
 *
 * Handles ONLY [RaftBackArbiterAction.ExitArtifactFullscreen] and
 * [RaftBackArbiterAction.RestoreRowExpand]. Re-keys on [action] while active so activating
 * fullscreen or row-expand always takes priority over older non-modal handlers in the row, and
 * disposes cleanly on restore without ever re-registering supporting-pane handlers above open
 * in-page steps.
 */
@Composable
internal fun RaftWideOverlayBackArbiter(
    state: () -> RaftBackArbiterState,
    onExitArtifactFullscreen: () -> Unit = {},
    onRestoreRowExpand: () -> Unit = {},
    labelPrefix: String = "raft_back_arbiter",
) {
    val currentState by rememberUpdatedState(state)
    val currentExitFullscreen by rememberUpdatedState(onExitArtifactFullscreen)
    val currentRestoreExpand by rememberUpdatedState(onRestoreRowExpand)
    val action = raftArbitrateWideOverlayBack(state()) ?: return
    key(action) {
        RaftBackHandler(
            enabled = true,
            label = "${labelPrefix}_${action.diagnosticsName}",
            blocksBackSwipe = false,
        ) {
            when (raftArbitrateWideOverlayBack(currentState())) {
                RaftBackArbiterAction.ExitArtifactFullscreen -> currentExitFullscreen()
                RaftBackArbiterAction.RestoreRowExpand -> currentRestoreExpand()
                else -> Unit
            }
        }
    }
}

/**
 * Persistent supporting-cell [RaftBackHandler] composed inside a supporting pane cell BEFORE
 * [RaftPaneNavDisplay] / page content.
 *
 * Enabled strictly by `active && LocalRaftPaneGridColumnShown.current` (never re-keyed and never
 * toggled by row-expand, fullscreen, or sibling-column open/close) so any in-page step mounted
 * inside the cell's page content stays registered AFTER this handler across expand/restore,
 * row-tab switches, and sibling Artifact open/close. On press, invokes [onArbitrateBack] which
 * evaluates [raftArbitrateWideBack] on live state.
 */
@Composable
internal fun RaftSupportingCellBackHandler(
    active: Boolean,
    label: String,
    onArbitrateBack: () -> Unit,
) {
    val shown = LocalRaftPaneGridColumnShown.current
    RaftBackHandler(
        enabled = active && shown,
        label = label,
        blocksBackSwipe = false,
        onBack = onArbitrateBack,
    )
}
