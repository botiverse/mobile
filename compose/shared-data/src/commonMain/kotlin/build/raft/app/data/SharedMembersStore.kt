package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.toRaftAvatarLabel
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberServerRef
import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

enum class SharedMembersLoadStatus {
    Idle,
    InFlight,
    Loaded,
    Error
}

data class SharedMembersMemberSuggestion(
    val displayName: String,
    val handle: String,
    val inMentionChannel: Boolean = true,
    val sourceServerId: String? = null,
    val isLocalServer: Boolean = true,
    val sourceServerLabel: String? = null,
    val kind: MemberKind = MemberKind.Human,
    val description: String? = null,
    val avatarWireValue: String? = null,
    val avatarLabel: String = displayName.toRaftAvatarLabel(),
    val memberId: String? = null,
    /** Someone from another server ([memberOrigin]): carries `servers[].avatarUrl` for the @ badge. */
    val originServers: List<MemberServerRef> = emptyList(),
    /** An External member's IM (`slack`, `feishu`) for the @ list's kind tag (web `externalProvider`). */
    val externalProvider: String? = null,
)

data class SharedMembersChannelSuggestion(
    val name: String,
    val subtitle: String? = null,
    /** The channel's id and wire type (`channel` / `private` / `joint`), for its kind glyph. */
    val channelId: String? = null,
    val channelType: String? = null,
    /** Archived: still offered (web MessageInput `#` list), with an "Archived" badge. */
    val archived: Boolean = false,
)

data class SharedMembersMentionScope(
    val serverId: String,
    val mentionChannelId: String? = null,
    val memberScopedMentions: Boolean = false,
    /**
     * `private_mention_add_v0` (botiverse/slock #16718 / #16726): when a private or joint channel
     * opens its `@` list server-wide for a viewer with `canAddMembers`, outsider server Guests are
     * still excluded (a Guest can join only its bound channel).
     */
    val excludeOutsiderGuests: Boolean = false,
)

data class SharedMembersMemberSuggestionSlice(
    val suggestions: List<SharedMembersMemberSuggestion> = emptyList(),
    val status: SharedMembersLoadStatus = SharedMembersLoadStatus.Idle,
    val errorCode: String? = null
)

data class SharedMembersChannelSuggestionSlice(
    val suggestions: List<SharedMembersChannelSuggestion> = emptyList(),
    val status: SharedMembersLoadStatus = SharedMembersLoadStatus.Idle,
    val errorCode: String? = null
)

data class SharedMembersState(
    val serverId: String? = null,
    val channelSuggestions: List<SharedMembersChannelSuggestion> = emptyList(),
    val channelStatus: SharedMembersLoadStatus = SharedMembersLoadStatus.Idle,
    val channelErrorCode: String? = null
)

fun SharedMembersState.selectChannelSuggestionSlice(): SharedMembersChannelSuggestionSlice =
    SharedMembersChannelSuggestionSlice(
        suggestions = channelSuggestions,
        status = channelStatus,
        errorCode = channelErrorCode
    )

sealed interface SharedMembersIntent {
    data object EnsureChannelSuggestions : SharedMembersIntent

    data object RefreshChannelSuggestions : SharedMembersIntent

    data object Clear : SharedMembersIntent
}

class SharedMembersStore(
    private val authStore: RaftAuthSessionStore,
    private val channelRepository: ChannelRepository,
    private val scope: CoroutineScope,
    private val logger: (String) -> Unit = {}
) {
    private val _state = MutableStateFlow(SharedMembersState())
    val state: StateFlow<SharedMembersState> = _state.asStateFlow()

    fun channelSuggestionSliceFlow(): Flow<SharedMembersChannelSuggestionSlice> =
        state
            .map { state -> state.selectChannelSuggestionSlice() }
            .distinctUntilChanged()

    fun dispatch(intent: SharedMembersIntent) {
        when (intent) {
            SharedMembersIntent.EnsureChannelSuggestions -> launchChannelSuggestionsLoad(force = false)
            SharedMembersIntent.RefreshChannelSuggestions -> launchChannelSuggestionsLoad(force = true)
            SharedMembersIntent.Clear -> _state.value = SharedMembersState()
        }
    }

    suspend fun acceptRealtimeChannelSuggestionsRefresh() {
        loadChannelSuggestionsForCurrentSession(force = true)
    }

    private fun launchChannelSuggestionsLoad(force: Boolean) {
        scope.launch {
            loadChannelSuggestionsForCurrentSession(force)
        }
    }

    private suspend fun loadChannelSuggestionsForCurrentSession(force: Boolean) {
        val serverId = authStore.readSession()?.currentServerId?.trim().orEmpty()
        if (serverId.isBlank()) {
            _state.value = SharedMembersState()
            return
        }
        bindServer(serverId)
        val current = _state.value
        val shouldLoad =
            force ||
                (current.channelStatus != SharedMembersLoadStatus.Loaded &&
                    current.channelStatus != SharedMembersLoadStatus.InFlight)
        if (!shouldLoad) {
            logger("shared_members_channel_suggestions_skip serverId=$serverId reason=loaded_or_inflight")
            return
        }
        _state.value =
            _state.value.copy(
                channelStatus = SharedMembersLoadStatus.InFlight,
                channelErrorCode = null
            )
        loadChannelSuggestions(serverId)
    }

    private fun bindServer(serverId: String) {
        if (_state.value.serverId != serverId) {
            _state.value = SharedMembersState(serverId = serverId)
        }
    }

    private suspend fun loadChannelSuggestions(serverId: String) {
        val result =
            runCatchingPreservingCancellation {
                channelRepository.getChannelsIncludingArchived(ServerId(serverId))
            }.getOrElse { throwable ->
                logger("shared_members_channels_result serverId=$serverId result=exception message=${throwable.message.orEmpty()}")
                if (_state.value.serverId == serverId) {
                    _state.value =
                        _state.value.copy(
                            channelStatus = SharedMembersLoadStatus.Error,
                            channelErrorCode = "channels_exception"
                        )
                }
                return
            }
        if (_state.value.serverId != serverId) return
        when (result) {
            is DataResult.Content ->
                _state.value =
                    _state.value.copy(
                        channelSuggestions = result.data.channels.map { it.toConversationSummary() }.toSharedMembersChannelSuggestions(),
                        channelStatus = SharedMembersLoadStatus.Loaded,
                        channelErrorCode = null
                    )
            is DataResult.Empty ->
                _state.value =
                    _state.value.copy(
                        channelSuggestions = emptyList(),
                        channelStatus = SharedMembersLoadStatus.Loaded,
                        channelErrorCode = null
                    )
            is DataResult.Error ->
                _state.value =
                    _state.value.copy(
                        channelStatus = SharedMembersLoadStatus.Error,
                        channelErrorCode = result.error.code
                    )
            is DataResult.NoPermission ->
                _state.value =
                    _state.value.copy(
                        channelStatus = SharedMembersLoadStatus.Error,
                        channelErrorCode = result.blocker.code
                    )
        }
    }
}

/**
 * The composer's `#` list. Archived channels stay in it, in the server's order and with a badge,
 * as on the web (MessageInput `channelAutocompleteCandidates` keeps every channel, public, private
 * or joint, archived or not, and ranks them without a tier). A live channel wins a name it shares
 * with an archived one.
 */
@RaftCoreInternalApi fun List<ConversationSummary>.toSharedMembersChannelSuggestions(): List<SharedMembersChannelSuggestion> {
    val deduped = LinkedHashMap<String, SharedMembersChannelSuggestion>()
    for (channel in this) {
        if (channel.kind == ConversationKind.DirectMessage) continue
        val name = channel.name.trim().removePrefix("#").takeIf { it.isNotBlank() } ?: continue
        val key = name.lowercase()
        val existing = deduped[key]
        if (existing == null || (existing.archived && !channel.archived)) {
            deduped[key] =
                SharedMembersChannelSuggestion(
                    name = name,
                    subtitle = channel.subtitle?.trim()?.takeIf { it.isNotBlank() },
                    channelId = channel.channelId?.value,
                    channelType = if (channel.kind == ConversationKind.Joint) "joint" else channel.channelType,
                    archived = channel.archived,
                )
        }
    }
    return deduped.values.toList()
}
