package build.raft.app.agents

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import build.raft.app.data.AGENT_SERVER_MOVE_POLL_MS
import build.raft.app.data.AgentServerMoveDataSource
import build.raft.app.data.AgentServerMoveView
import build.raft.app.data.AgentServerMoveWatcher
import build.raft.app.model.MemberId

/** Observed server-move state for an agent profile (web `useAgentServerMove` parity). */
internal data class AgentServerMoveWatchState(
    val move: AgentServerMoveView?,
    val refresh: () -> Unit,
)

/**
 * Watches [agentId]'s latest move to another server while [enabled] is true:
 * - Re-reads when [rowMoving] flips (e.g. via realtime `agent:updated`) or [AgentServerMoveWatchState.refresh] runs.
 * - Polls every [pollMs] while active or while a transient error leaves a running move unknown.
 * - Makes zero network requests when [enabled] is false or [dataSource] is null.
 */
@Composable
internal fun rememberAgentServerMoveState(
    agentId: MemberId,
    enabled: Boolean,
    rowMoving: Boolean,
    dataSource: AgentServerMoveDataSource?,
    pollMs: Long = AGENT_SERVER_MOVE_POLL_MS,
): AgentServerMoveWatchState {
    val scope = rememberCoroutineScope()
    val watcher =
        remember(dataSource, scope, pollMs) {
            dataSource?.let { AgentServerMoveWatcher(dataSource = it, scope = scope, pollMs = pollMs) }
        }
    DisposableEffect(watcher) {
        onDispose { watcher?.stop() }
    }
    LaunchedEffect(watcher, agentId, enabled, rowMoving) {
        watcher?.bind(agentId = agentId, enabled = enabled, rowMoving = rowMoving)
    }
    val snapshot by (watcher?.state?.collectAsState() ?: remember { androidx.compose.runtime.mutableStateOf(null) })
    val move =
        if (enabled && snapshot != null && snapshot?.agentId == agentId) {
            snapshot?.move
        } else {
            null
        }
    val refresh =
        remember(watcher) {
            { watcher?.refresh(); Unit }
        }
    return AgentServerMoveWatchState(move = move, refresh = refresh)
}
