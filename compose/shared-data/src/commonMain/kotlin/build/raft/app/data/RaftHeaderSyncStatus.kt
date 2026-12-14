package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Telegram-style header connection / sync status ladder (#proj-mobile:#653):
 * - [WaitingForNetwork]: host OS reports offline (`"Waiting for network…"`).
 * - [Connecting]: host is online, active server realtime socket is down/reconnecting (`"Connecting…"`).
 * - [Updating]: host is online and socket is connected/idle, active surface is running a
 *   reconnect/foreground catch-up or a silent pull with no spinner of its own (`"Updating…"`).
 */
@RaftCoreInternalApi
enum class RaftHeaderSyncStatus {
    WaitingForNetwork,
    Connecting,
    Updating,
}

/**
 * Pure priority resolver for [RaftHeaderSyncStatus].
 *
 * A user-visible pull-to-refresh (`pullRefreshing == true`) already owns the refresh spinner on the
 * list, so it suppresses [RaftHeaderSyncStatus.Updating] while still allowing [WaitingForNetwork]
 * and [Connecting] to surface connection problems.
 */
@RaftCoreInternalApi
fun resolveRaftHeaderSyncStatus(
    hostOnline: Boolean,
    socketConnecting: Boolean,
    updating: Boolean,
    pullRefreshing: Boolean = false,
): RaftHeaderSyncStatus? =
    when {
        !hostOnline -> RaftHeaderSyncStatus.WaitingForNetwork
        socketConnecting -> RaftHeaderSyncStatus.Connecting
        updating && !pullRefreshing -> RaftHeaderSyncStatus.Updating
        else -> null
    }

/**
 * Process-wide host OS network availability fed by [RaftHostNetworkEvents] and the Android/iOS
 * platform network monitors so surfaces outside `RaftAppShellSurface` (such as a pushed phone
 * Thread) and cold-launch offline paths observe the same offline signal as Home and Activity.
 */
object ProcessRaftHostNetworkState {
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    fun update(online: Boolean) {
        if (_online.value != online) {
            _online.value = online
        }
    }

    fun resetForTests() {
        _online.value = true
    }
}
