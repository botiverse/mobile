package build.raft.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import build.raft.app.data.ProcessRaftHostNetworkState
import build.raft.app.data.RaftHeaderSyncStatus
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.resolveRaftHeaderSyncStatus
import build.raft.app.resources.Res
import build.raft.app.resources.header_status_connecting
import build.raft.app.resources.header_status_updating
import build.raft.app.resources.header_status_waiting_for_network
import build.raft.app.resources.stringResource
import build.raft.designsystem.components.RaftHeaderStatusTitleDefaults
import build.raft.designsystem.components.rememberRaftHeaderStatus
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Resolved UI parameters for [build.raft.designsystem.components.RaftHeaderStatusTitle] and the
 * iOS native nav bar title status slot (#proj-mobile:#653).
 */
internal data class RaftHeaderSyncStatusUi(
    val status: RaftHeaderSyncStatus? = null,
    val text: String? = null,
    val showDelayMillis: Long = RaftHeaderStatusTitleDefaults.ShowDelayMillis,
)

internal fun raftHeaderSyncStatusShowDelayMillis(status: RaftHeaderSyncStatus?): Long =
    when (status) {
        RaftHeaderSyncStatus.WaitingForNetwork,
        RaftHeaderSyncStatus.Connecting,
        -> RaftHeaderStatusTitleDefaults.ConnectingShowDelayMillis
        RaftHeaderSyncStatus.Updating,
        null,
        -> RaftHeaderStatusTitleDefaults.ShowDelayMillis
    }

/**
 * Test-only override for [RaftHeaderSyncStatusUi.showDelayMillis] (e.g. `0L` in screenshot tests
 * so [build.raft.designsystem.components.RaftHeaderStatusTitle] renders the active status on frame
 * 0 without wall-clock `delay` races). Production always leaves this `null`.
 */
internal val LocalRaftHeaderStatusShowDelayOverride = compositionLocalOf<Long?> { null }

@Composable
internal fun rememberRaftHeaderSyncStatusUi(
    serverId: String?,
    updating: Boolean,
    pullRefreshing: Boolean = false,
): RaftHeaderSyncStatusUi {
    val hostOnline by ProcessRaftHostNetworkState.online.collectAsState()
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val socketConnectingFlow =
        remember(cleanServerId) {
            if (cleanServerId == null) {
                flowOf(false)
            } else {
                ProcessRaftSocketDowntime.disconnectedServerIds
                    .map { cleanServerId in it }
                    .distinctUntilChanged()
            }
        }
    val socketConnecting by
        key(cleanServerId) {
            socketConnectingFlow.collectAsState(
                initial = cleanServerId != null && cleanServerId in ProcessRaftSocketDowntime.disconnectedServerIds.value,
            )
        }
    val delayOverride = LocalRaftHeaderStatusShowDelayOverride.current
    val resolved =
        resolveRaftHeaderSyncStatus(
            hostOnline = hostOnline,
            socketConnecting = socketConnecting,
            updating = updating,
            pullRefreshing = pullRefreshing,
        )
    val text =
        when (resolved) {
            RaftHeaderSyncStatus.WaitingForNetwork -> stringResource(Res.string.header_status_waiting_for_network)
            RaftHeaderSyncStatus.Connecting -> stringResource(Res.string.header_status_connecting)
            RaftHeaderSyncStatus.Updating -> stringResource(Res.string.header_status_updating)
            null -> null
        }
    return RaftHeaderSyncStatusUi(
        status = resolved,
        text = text,
        showDelayMillis = delayOverride ?: raftHeaderSyncStatusShowDelayMillis(resolved),
    )
}

/**
 * Runs the same [build.raft.designsystem.components.RaftHeaderStatusTimer] delay and minimum dwell
 * for the iOS native navigation bar title slot so native and Compose headers show and clear status
 * at the exact same times.
 */
@Composable
internal fun rememberRaftNativeHeaderStatusText(
    status: String?,
    showDelayMillis: Long = RaftHeaderStatusTitleDefaults.ShowDelayMillis,
): String? = rememberRaftHeaderStatus(status = status, showDelayMillis = showDelayMillis).shown
