package build.raft.app.members

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.data.AGENT_LOUNGE_SLUG_PREFIX
import build.raft.app.data.AgentActivityOverviewRepository
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentNowConversationPlaceLoader
import build.raft.app.data.AgentSentMessagePreviewReader
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.RaftLocalMessageDeleteOverlay
import build.raft.app.data.RaftLocalMessageDeleteOverlayState
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RealtimeGuardedActiveThreadSink
import build.raft.app.data.SentMessagePlace
import build.raft.app.data.SentMessagePreview
import build.raft.app.data.SharedConversationIdentityProvider
import build.raft.app.data.SharedRealtimeDomainEventOwner
import build.raft.app.data.fetchAgentNowConversationPlaceInfo
import build.raft.app.data.loungeAgentDisplayName
import build.raft.app.data.resolveSentMessagePlace
import build.raft.app.data.toAgentNowConversationPlaceInfo
import build.raft.app.model.MessageHidden
import build.raft.app.model.MessageId
import build.raft.app.model.MessageUpdated
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Live sent-message preview binding attached to [MembersAgentActivityOverviewBinding] (`slock#19515`
 * + `slock#19525`). Keeps [AgentProfileV2NowCard] and [MembersAgentRecentActivity] wired without
 * adding parameters to `MembersAgentProfileTab`.
 */
internal class MembersAgentNowSentPreviewsBinding(
    val previews: StateFlow<Map<MessageId, SentMessagePreview>>,
    val localDeletes: StateFlow<RaftLocalMessageDeleteOverlayState> = MutableStateFlow(RaftLocalMessageDeleteOverlayState()),
    val followTurns: (List<AgentActivityTurn>) -> Unit = {},
    val resolveAgentName: (String) -> String? = { null },
)

/**
 * Formats a channel label across Now Card sent-message previews and Working Now trigger lines:
 * Agent Lounges always render as `"{Name}'s Lounge"` (or bare `"Lounge"`), never `#_lounge-...`.
 */
@Composable
internal fun membersChannelDisplayLabel(
    channelId: String?,
    channelName: String,
    loungeAgentId: String? = null,
    serverId: String? = null,
    resolveAgentName: ((String) -> String?)? = null,
): String {
    val knownLounges by RaftAgentLounges.lounges.collectAsState()
    val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanChannelId = channelId?.trim()?.takeIf { it.isNotEmpty() }
    val knownLounge =
        cleanChannelId?.let { id ->
            if (cleanServer != null) {
                knownLounges[cleanServer]?.get(id)
                    ?: knownLounges.values.firstNotNullOfOrNull { it[id] }
            } else {
                knownLounges.values.firstNotNullOfOrNull { it[id] }
            }
        }
    val resolvedLoungeAgentId =
        loungeAgentId?.trim()?.takeIf { it.isNotEmpty() }
            ?: knownLounge?.agentId
    val isLounge = resolvedLoungeAgentId != null || channelName.startsWith(AGENT_LOUNGE_SLUG_PREFIX)
    if (isLounge) {
        val agentName =
            resolvedLoungeAgentId?.let { id -> resolveAgentName?.invoke(id) }?.let(::loungeAgentDisplayName)
                ?: knownLounge?.displayAgentName?.let(::loungeAgentDisplayName)
        return if (agentName != null) {
            stringResource(Res.string.agent_lounge_title, agentName)
        } else {
            stringResource(Res.string.agent_lounge_label)
        }
    }
    return "#$channelName"
}

@Composable
internal fun membersSentMessagePlaceLabel(
    place: SentMessagePlace?,
    serverId: String? = null,
    resolveAgentName: ((String) -> String?)? = null,
): String? =
    when (place) {
        null -> null
        SentMessagePlace.Dm -> stringResource(Res.string.agent_now_sent_in_dm)
        is SentMessagePlace.Channel ->
            membersChannelDisplayLabel(
                channelId = place.id,
                channelName = place.name,
                loungeAgentId = place.loungeAgentId,
                serverId = serverId,
                resolveAgentName = resolveAgentName,
            )
    }

/**
 * Mounts an [AgentSentMessagePreviewReader] for the open Member Detail route (`slock#19515` +
 * `slock#19525`): shows each finished turn's last readable sent message as the turn brings it, or
 * reads it by id at most every 30 s, tracks
 * live `message:updated` / `message:hidden` realtime events, and filters local deletes immediately.
 */
@Composable
internal fun rememberMembersAgentNowSentPreviewsBinding(
    serverId: String?,
    activityOverviewRepository: AgentActivityOverviewRepository?,
    conversationIdentityProvider: SharedConversationIdentityProvider?,
    networkClient: RaftNetworkClient?,
    realtimeDomainEventOwner: SharedRealtimeDomainEventOwner?,
    localMessageDeleteOverlay: RaftLocalMessageDeleteOverlay?,
    resolveAgentName: (String) -> String?,
): MembersAgentNowSentPreviewsBinding? {
    val repo = activityOverviewRepository ?: return null
    val scope = rememberCoroutineScope()
    val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val reader =
        remember(cleanServer, repo, conversationIdentityProvider, networkClient, scope) {
            val placeLoader =
                AgentNowConversationPlaceLoader(
                    scope = scope,
                    fetchRemote = { id ->
                        networkClient?.let { client -> fetchAgentNowConversationPlaceInfo(client, cleanServer, id) }
                    },
                )
            AgentSentMessagePreviewReader(
                scope = scope,
                loadReply = { id -> repo.loadReply(DataRequestPriority.Background, id) },
                resolvePlace = { channelId ->
                    resolveSentMessagePlace(
                        channelId = channelId,
                        lookupLocal = { id ->
                            cleanServer?.let { sid ->
                                conversationIdentityProvider
                                    ?.resolveProjection(ServerId(sid), id)
                                    ?.toAgentNowConversationPlaceInfo()
                            }
                        },
                        fetchRemote = placeLoader::load,
                    )
                },
            )
        }
    DisposableEffect(reader) {
        onDispose {
            reader.clear()
        }
    }
    DisposableEffect(reader, realtimeDomainEventOwner, cleanServer) {
        val sink =
            realtimeDomainEventOwner?.let { owner ->
                RealtimeGuardedActiveThreadSink { eventServerId, event ->
                    if (cleanServer != null && eventServerId != cleanServer) return@RealtimeGuardedActiveThreadSink
                    when (event) {
                        is MessageUpdated -> {
                            val msg = event.message
                            reader.onMessageChanged(
                                messageId = msg.id,
                                content = msg.body,
                                metadata = msg.metadata,
                                retracted = !msg.deletedAt.isNullOrBlank() || msg.hiddenForMe,
                            )
                        }
                        is MessageHidden -> {
                            reader.onMessageChanged(
                                messageId = event.messageId,
                                content = null,
                                retracted = true,
                            )
                        }
                        else -> Unit
                    }
                }.also { registered ->
                    owner.registerGuardedActiveThreadSink(registered, onMain = true)
                }
            }
        onDispose {
            if (sink != null) {
                realtimeDomainEventOwner?.unregisterGuardedActiveThreadSink(sink)
            }
        }
    }
    val latestResolveAgentName by rememberUpdatedState(resolveAgentName)
    return remember(reader, localMessageDeleteOverlay) {
        MembersAgentNowSentPreviewsBinding(
            previews = reader.previews,
            localDeletes = localMessageDeleteOverlay?.state ?: MutableStateFlow(RaftLocalMessageDeleteOverlayState()),
            followTurns = reader::follow,
            resolveAgentName = { targetId -> latestResolveAgentName(targetId) },
        )
    }
}
