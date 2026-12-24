package build.raft.app.shell

import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import build.raft.designsystem.components.RaftPaneGridExpandControl

/**
 * In-window full screen for an Artifact opened in a wide split layout (Chat, Activity, Artifacts).
 *
 * One [owner] token per [RaftArtifactColumnCell] claims full screen: while claimed, the shell
 * lays aside its chrome (top bar where no window title bar owns the band, left rail, sidebar /
 * Activity list, and sibling pane-grid columns) without reparenting or reloading the WebView.
 * Closing the Artifact, opening a supporting pane, switching tabs, or leaving the wide layout
 * releases the owner so full screen can never linger.
 */
@Stable
internal class RaftArtifactFullscreenState {
    private var owner by mutableStateOf<Any?>(null)

    val isActive: Boolean
        get() = owner != null

    fun isOwner(token: Any): Boolean = owner === token

    fun enter(token: Any) {
        owner = token
    }

    fun exit(): Boolean {
        if (owner == null) return false
        owner = null
        return true
    }

    fun exitIf(token: Any): Boolean {
        if (owner !== token) return false
        owner = null
        return true
    }

    fun toggle(token: Any): Boolean =
        if (owner === token) {
            owner = null
            false
        } else {
            owner = token
            true
        }
}

/**
 * The shell's in-window Artifact full-screen state; provided by [RaftAppShellSurface] (and
 * standalone dual-pane Activity routers). Null in isolated pane-grid tests without a shell, where
 * [RaftArtifactColumnCell] falls back to the row's [build.raft.designsystem.components.RaftPaneGridExpand].
 */
internal val LocalRaftArtifactFullscreen = compositionLocalOf<RaftArtifactFullscreenState?> { null }

/**
 * The Expand / Restore control offered to an embedded Artifact viewer (`#host=row-expand`,
 * `hostExpanded=on|off`): backed by [RaftArtifactFullscreenState] inside the shell so Expand
 * covers the whole window across Chat, Activity, and Artifacts, or by [RaftPaneGridExpandControl]
 * outside a shell.
 */
internal data class RaftArtifactExpandControl(
    val shown: Boolean,
    val pressed: Boolean,
    private val onToggle: () -> Unit,
) {
    fun toggle() = onToggle()
}

internal fun RaftPaneGridExpandControl.toArtifactExpandControl(): RaftArtifactExpandControl =
    RaftArtifactExpandControl(shown = shown, pressed = pressed, onToggle = ::toggle)
