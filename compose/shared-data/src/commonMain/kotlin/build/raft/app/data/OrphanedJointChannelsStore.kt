package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Data boundary for Settings › Server's Orphaned joint channels section (web
 * `components/settings/OrphanedJointChannelsSection.tsx`).
 */
@RaftCoreInternalApi interface OrphanedJointChannelsDataSource {
    suspend fun listJointConnections(serverId: ServerId): DataResult<List<ServerJointConnection>>
    suspend fun disconnect(serverId: ServerId, channelId: ChannelId): DataResult<Unit>
}

@RaftCoreInternalApi class NetworkOrphanedJointChannelsDataSource(
    private val networkClient: RaftNetworkClient,
) : OrphanedJointChannelsDataSource {
    private val repository = RealJointChannelRepository(networkClient)

    override suspend fun listJointConnections(serverId: ServerId): DataResult<List<ServerJointConnection>> =
        repository.listServerJointConnections(serverId = serverId, priority = DataRequestPriority.Visible)

    override suspend fun disconnect(serverId: ServerId, channelId: ChannelId): DataResult<Unit> =
        repository.disconnect(channelId = channelId, serverIdOverride = serverId)
}

@RaftCoreInternalApi data class OrphanedJointDisconnectedToast(
    val id: Long,
    val channelId: String,
    val channelName: String,
)

@RaftCoreInternalApi data class SharedOrphanedJointChannelsState(
    val serverId: String? = null,
    val orphaned: List<ServerJointConnection> = emptyList(),
    val confirmingChannelId: String? = null,
    val disconnectingChannelId: String? = null,
    val disconnectError: String? = null,
    val disconnectFailedGeneric: Boolean = false,
    val disconnectedToast: OrphanedJointDisconnectedToast? = null,
) {
    val confirmingChannel: ServerJointConnection?
        get() = confirmingChannelId?.let { id -> orphaned.firstOrNull { it.channelId == id } }
}

@RaftCoreInternalApi sealed interface SharedOrphanedJointChannelsIntent {
    data class Load(val serverId: String?, val canFederate: Boolean) : SharedOrphanedJointChannelsIntent
    data class OpenConfirm(val channelId: String) : SharedOrphanedJointChannelsIntent
    data object DismissConfirm : SharedOrphanedJointChannelsIntent
    data object ConfirmDisconnect : SharedOrphanedJointChannelsIntent
    data class ConsumeToast(val id: Long) : SharedOrphanedJointChannelsIntent
}

/**
 * Web `OrphanedJointChannelsSection.tsx`: advisory server-level list of participant joint channels
 * whose local member count dropped to zero (`memberCount == 0 && role != Host`), sorted
 * case-insensitively by channel name. A failed fetch keeps the section hidden; a failed disconnect
 * closes the confirmation dialog and surfaces either a 4xx server refusal sentence or the generic
 * localized failure copy (never a raw 5xx message).
 */
@RaftCoreInternalApi class SharedOrphanedJointChannelsStore(
    private val dataSource: OrphanedJointChannelsDataSource,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(SharedOrphanedJointChannelsState())
    val state: StateFlow<SharedOrphanedJointChannelsState> = mutableState.asStateFlow()

    private var loadJob: Job? = null
    private var nextToastId: Long = 1L

    fun dispatch(intent: SharedOrphanedJointChannelsIntent) {
        when (intent) {
            is SharedOrphanedJointChannelsIntent.Load -> load(intent.serverId, intent.canFederate)
            is SharedOrphanedJointChannelsIntent.OpenConfirm -> openConfirm(intent.channelId)
            SharedOrphanedJointChannelsIntent.DismissConfirm -> dismissConfirm()
            SharedOrphanedJointChannelsIntent.ConfirmDisconnect -> confirmDisconnect()
            is SharedOrphanedJointChannelsIntent.ConsumeToast -> consumeToast(intent.id)
        }
    }

    private fun load(serverId: String?, canFederate: Boolean) {
        loadJob?.cancel()
        if (serverId != mutableState.value.serverId) {
            mutableState.value = SharedOrphanedJointChannelsState(serverId = serverId)
        }
        val cleanId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanId == null || !canFederate) {
            mutableState.value =
                mutableState.value.copy(
                    orphaned = emptyList(),
                    confirmingChannelId = null,
                    disconnectingChannelId = null,
                )
            return
        }
        loadJob =
            scope.launch {
                val connections =
                    (dataSource.listJointConnections(ServerId(cleanId)) as? DataResult.Content)?.data.orEmpty()
                if (mutableState.value.serverId != serverId) return@launch
                val orphaned = filterAndSortOrphanedJointConnections(connections)
                val current = mutableState.value
                val validConfirm =
                    current.confirmingChannelId?.takeIf { id -> orphaned.any { it.channelId == id } }
                mutableState.value =
                    current.copy(
                        orphaned = orphaned,
                        confirmingChannelId = validConfirm,
                    )
            }
    }

    private fun openConfirm(channelId: String) {
        val current = mutableState.value
        if (current.disconnectingChannelId != null) return
        if (current.orphaned.none { it.channelId == channelId }) return
        mutableState.value =
            current.copy(
                confirmingChannelId = channelId,
                disconnectError = null,
                disconnectFailedGeneric = false,
            )
    }

    private fun dismissConfirm() {
        val current = mutableState.value
        if (current.disconnectingChannelId != null) return
        if (current.confirmingChannelId == null) return
        mutableState.value = current.copy(confirmingChannelId = null)
    }

    private fun confirmDisconnect() {
        val current = mutableState.value
        val serverId = current.serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val target = current.confirmingChannel ?: return
        if (current.disconnectingChannelId != null) return
        mutableState.value =
            current.copy(
                disconnectingChannelId = target.channelId,
                disconnectError = null,
                disconnectFailedGeneric = false,
            )
        scope.launch {
            val result = dataSource.disconnect(ServerId(serverId), ChannelId(target.channelId))
            val latest = mutableState.value
            if (latest.serverId?.trim() != serverId) return@launch
            mutableState.value =
                when (result) {
                    is DataResult.Content ->
                        latest.copy(
                            orphaned = latest.orphaned.filterNot { it.channelId == target.channelId },
                            confirmingChannelId = null,
                            disconnectingChannelId = null,
                            disconnectError = null,
                            disconnectFailedGeneric = false,
                            disconnectedToast =
                                OrphanedJointDisconnectedToast(
                                    id = nextToastId++,
                                    channelId = target.channelId,
                                    channelName = target.name,
                                ),
                        )
                    else -> {
                        val refusal = result.orphanedJointClientRefusalMessageOrNull()
                        latest.copy(
                            confirmingChannelId = null,
                            disconnectingChannelId = null,
                            disconnectError = refusal,
                            disconnectFailedGeneric = refusal == null,
                        )
                    }
                }
        }
    }

    private fun consumeToast(id: Long) {
        val current = mutableState.value
        if (current.disconnectedToast?.id == id) {
            mutableState.value = current.copy(disconnectedToast = null)
        }
    }
}

@RaftCoreInternalApi fun filterAndSortOrphanedJointConnections(
    connections: List<ServerJointConnection>,
): List<ServerJointConnection> =
    connections
        .filter { it.memberCount == 0 && it.role != JointChannelRole.Host }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

/**
 * Web `refusalSentenceOf(err)`: surface the server's own sentence only for 4xx client refusals
 * (403 [DataResult.NoPermission] or non-5xx/non-network [DataResult.Error]) when the server sent
 * a human sentence rather than a raw error-code token; 5xx, 401, and transport errors fall back
 * to the localized generic message.
 */
internal fun DataResult<Unit>.orphanedJointClientRefusalMessageOrNull(): String? {
    val raw =
        when (this) {
            is DataResult.NoPermission ->
                if (blocker.code == "auth_session_required") null else blocker.serverMessage
            is DataResult.Error -> {
                val code = error.code
                if (
                    code == "server_unavailable" ||
                    code == "network_unavailable" ||
                    code == "joint_response_parse_failed" ||
                    code == "auth_session_required"
                ) {
                    null
                } else {
                    error.serverMessage
                }
            }
            else -> null
        }
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!trimmed.any { it.isWhitespace() } && trimmed.all { it.isLowerCase() || it.isDigit() || it in "_.-" }) {
        return null
    }
    return trimmed
}
