package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.isRaftFeishuChannel
import build.raft.app.isRaftSlackChannel
import build.raft.app.reportProjectionRowDropped
import build.raft.app.reportUnknownTypeDropped
import build.raft.app.toRaftAvatarLabel
import build.raft.app.MemberKindWireContract
import build.raft.app.strictMemberKindOrNull
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.model.AvatarReference
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.ChannelViewerAuthority
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberId
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberServerRef
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Canonical Slock home parser.
 *
 * Mirrors the React server contracts directly. [RaftHomeApiClient.homePayload]
 * owns the API boundary and decodes strict typed DTOs with no envelope
 * unwrapping and no field aliasing before this parser maps them into domain
 * state.
 *
 *   GET /api/.../channels      -> Array<Channel>             (channelService.listChannels)
 *   GET /api/.../channels/dm   -> Array<DMChannel>           (channelService.listDMChannels)
 *   GET /api/.../channels/unread?summary=1 -> { channels, threadUnread } (channelService.getUnreadSummary)
 *
 * See packages/server/src/services/channelService.ts for the source of truth.
 */
private val homeJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/**
 * task #396 / botiverse/slock #17858: presentation-only external bridge metadata attached by the
 * server's `channelService.attachExternalBridgeMetadata` to `GET /channels` and `GET /channels/:id`
 * (web packages/web/src/store/channelStore.ts `Channel.bridge`):
 * `bridge?: { provider: "slack" | "feishu"; providerConversationId; state: "active" | "paused" |
 * "quarantined"; stateReason?; outbound?; installState? }`. Secret-free. [provider] picks the
 * channel's glyph and External section; the rest says whether its sync stopped
 * ([bridgeSyncStateOrNull]).
 */
@Serializable
data class HomeChannelBridgeWireDto(
    val provider: String? = null,
    val providerConversationId: String? = null,
    val state: String? = null,
    /** Why sync stopped; present only while the binding is not active. */
    val stateReason: String? = null,
    /** Present only while Raft messages for the chat app are held (`slackPairOutboundHold` / `listFeishuPairOutboundHolds`). */
    val outbound: HomeChannelBridgeOutboundWireDto? = null,
    /** The bridge installation's state, present only while it is not active (`reauth_required`, ...). */
    val installState: String? = null,
)

/**
 * `bridge.outbound` (botiverse/slock packages/server/src/services/slackBridgePairQueue.ts
 * `SlackPairOutboundHold`, feishuBridgeQueueSummary.ts `FeishuPairOutboundHold`):
 * `{ status: "waiting"; reason; detail?; since }` or `{ status: "stalled"; since }`.
 */
@Serializable
data class HomeChannelBridgeOutboundWireDto(
    val status: String? = null,
    val reason: String? = null,
    val detail: String? = null,
    val since: String? = null,
)

/**
 * Resolved stopped-sync state of a bridged channel (botiverse/slock #17858
 * `bridgeSyncHeaderState.ts`): [problem] picks the shared warning Badge label (`Sync paused` /
 * `Sync waiting` / `Sync blocked`), and [reason] carries the provider-specific tooltip cause.
 */
@RaftCoreInternalApi data class RaftBridgeSyncState(
    val problem: RaftBridgeSyncProblem,
    val reason: RaftBridgeSyncReason? = null,
)

/**
 * The sync state worth the warning Badge on a bridged channel's header and sidebar row, whichever
 * chat app it is connected to (botiverse/slock #17858
 * packages/web/src/components/channel/bridgeSyncHeaderState.ts `bridgeSyncHeaderState`):
 * - Slack keeps [slackSyncStateOrNull] unchanged;
 * - Feishu uses [feishuSyncStateOrNull] (never-synced `provisioning_*` pairs show no badge even
 *   while the install needs new credentials; `quarantined` and `outbound.status == "stalled"` map
 *   to [RaftBridgeSyncProblem.Stalled]; `outbound.status == "waiting"` maps to
 *   [RaftBridgeSyncProblem.Waiting]).
 * An `outbound.status` the app does not know draws no badge, as on the web, and is logged.
 */
@RaftCoreInternalApi fun HomeChannelBridgeWireDto?.bridgeSyncStateOrNull(): RaftBridgeSyncState? {
    val bridge = this ?: return null
    return when {
        isRaftSlackChannel(bridge.provider) -> bridge.slackSyncStateOrNull()
        isRaftFeishuChannel(bridge.provider) -> bridge.feishuSyncStateOrNull()
        else -> null
    }
}

/** Convenience accessor returning only [RaftBridgeSyncState.problem]. */
@RaftCoreInternalApi fun HomeChannelBridgeWireDto?.bridgeSyncProblemOrNull(): RaftBridgeSyncProblem? =
    bridgeSyncStateOrNull()?.problem

/** Slack-only sync state (web `slackSyncHeaderState`). */
@RaftCoreInternalApi fun HomeChannelBridgeWireDto?.slackSyncStateOrNull(): RaftBridgeSyncState? {
    val bridge = this ?: return null
    if (!isRaftSlackChannel(bridge.provider)) return null
    // An installation that is not active stops every pair it carries.
    if (!bridge.installState.isNullOrEmpty()) return RaftBridgeSyncState(RaftBridgeSyncProblem.Paused)
    if (bridge.state == "quarantined") return RaftBridgeSyncState(RaftBridgeSyncProblem.Paused)
    if (bridge.state == "paused") {
        val reason = bridge.stateReason
        if (reason.isNullOrEmpty() || reason.startsWith("provisioning_")) return null
        return RaftBridgeSyncState(RaftBridgeSyncProblem.Paused)
    }
    return when (val status = bridge.outbound?.status) {
        null -> null
        "waiting" -> RaftBridgeSyncState(RaftBridgeSyncProblem.Waiting, bridge.outbound?.slackWaitingReason())
        "stalled" -> RaftBridgeSyncState(RaftBridgeSyncProblem.Stalled)
        else -> {
            reportUnknownTypeDropped("home_channel_bridge", "outbound_status", status, fallback = "no_sync_badge")
            null
        }
    }
}

/**
 * Why Raft messages wait for Slack (web `slackPairWaitingReasonId`, botiverse/slock #12616): a hold
 * with a `detail` (`history_limited`, `metadata_missing`, `marker_unconfirmed`) is one Raft can't
 * confirm yet, whatever its `reason` (still `configuration` for older clients); otherwise the
 * `reason`. A reason the app does not know keeps the generic tooltip and is logged.
 */
private fun HomeChannelBridgeOutboundWireDto.slackWaitingReason(): RaftBridgeSyncReason {
    if (!detail.isNullOrEmpty()) return RaftBridgeSyncReason.SlackWaitingConfirming
    // No reason and no detail is a plain hold, not an unknown wire value: nothing to report.
    val wire = reason ?: return RaftBridgeSyncReason.SlackWaiting
    return when (wire) {
        "connection" -> RaftBridgeSyncReason.SlackWaitingConnection
        "credentials" -> RaftBridgeSyncReason.SlackWaitingCredentials
        "configuration" -> RaftBridgeSyncReason.SlackWaitingConfiguration
        "invite_app" -> RaftBridgeSyncReason.SlackWaitingInviteApp
        "reauthorize" -> RaftBridgeSyncReason.SlackWaitingReauthorize
        "unarchive" -> RaftBridgeSyncReason.SlackWaitingUnarchive
        "check_channel" -> RaftBridgeSyncReason.SlackWaitingCheckChannel
        else -> {
            reportUnknownTypeDropped("home_channel_bridge", "outbound_reason", wire, fallback = "generic_waiting_tooltip")
            RaftBridgeSyncReason.SlackWaiting
        }
    }
}

/**
 * Feishu-only sync state (botiverse/slock #17858 `bridgeSyncHeaderState.ts`
 * `feishuSyncHeaderState`): paused after it ran (admin pause, bot removed, group disbanded or
 * turned external, other), App Secret refused, quarantined, or Raft messages held for Feishu.
 * Null while syncing and while waiting for first enable (`provisioning_*`), even when the install
 * needs new credentials (peng #74).
 */
@RaftCoreInternalApi fun HomeChannelBridgeWireDto?.feishuSyncStateOrNull(): RaftBridgeSyncState? {
    val bridge = this ?: return null
    if (!isRaftFeishuChannel(bridge.provider)) return null
    if (bridge.state == "paused" && bridge.stateReason?.startsWith("provisioning_") == true) return null
    if (bridge.installState == "reauth_required") {
        return RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuReauthorize)
    }
    if (!bridge.installState.isNullOrEmpty()) {
        return RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuOther)
    }
    if (bridge.state == "quarantined") {
        return RaftBridgeSyncState(RaftBridgeSyncProblem.Stalled, RaftBridgeSyncReason.FeishuStalled)
    }
    if (bridge.state == "paused") {
        val reason = bridge.stateReason
        if (reason.isNullOrEmpty() || reason.startsWith("provisioning_")) return null
        val mapped =
            when (reason) {
                "manager_paused" -> RaftBridgeSyncReason.FeishuManagerPaused
                "provider_bot_removed" -> RaftBridgeSyncReason.FeishuBotRemoved
                "provider_channel_deleted" -> RaftBridgeSyncReason.FeishuDisbanded
                "provider_conversation_external" -> RaftBridgeSyncReason.FeishuExternal
                else -> RaftBridgeSyncReason.FeishuOther
            }
        return RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, mapped)
    }
    return when (val status = bridge.outbound?.status) {
        null -> null
        "waiting" -> RaftBridgeSyncState(RaftBridgeSyncProblem.Waiting, RaftBridgeSyncReason.FeishuWaiting)
        "stalled" -> RaftBridgeSyncState(RaftBridgeSyncProblem.Stalled, RaftBridgeSyncReason.FeishuStalled)
        else -> {
            reportUnknownTypeDropped("home_channel_bridge", "outbound_status", status, fallback = "no_sync_badge")
            null
        }
    }
}

/** One server connected to a joint channel (`jointServers[]`, slock #15809 `JointServerMetadata`). */
@Serializable
data class HomeJointServerWireDto(
    val serverId: String,
    val serverName: String? = null,
    val serverSlug: String? = null,
    val serverAvatarUrl: String? = null,
    val status: String? = null,
    val channelName: String? = null,
)

@Serializable
data class HomeChannelWireDto(
    val id: String,
    val name: String,
    val type: String,
    val description: String? = null,
    val archivedAt: String? = null,
    val joined: Boolean = true,
    val lastMessageAt: String? = null,
    val jointChannelId: String? = null,
    val jointRole: String? = null,
    val jointPeerServerId: String? = null,
    val jointPeerServerName: String? = null,
    val jointPeerServerSlug: String? = null,
    val jointPeerStatus: String? = null,
    val jointServers: List<HomeJointServerWireDto>? = null,
    val jointBillingLocked: Boolean? = null,
    val jointOverLimitGraceEndsAt: String? = null,
    /**
     * Free plan external channel freeze deadline (ISO, botiverse/slock #15653): read-only from
     * this time on any channel type, an upcoming notice before it; null otherwise.
     */
    val externalFreezeAt: String? = null,
    val bridge: HomeChannelBridgeWireDto? = null,
    /**
     * Full `channels` db row column (botiverse/slock@9df0d1b3f packages/server/src/db/schema.ts:1801,
     * `guest_visible boolean not null default false`). `GET /api/channels` selects the whole row
     * (packages/server/src/services/channelService.ts:1964 `db.select().from(channels)`), so the
     * field is present on list and detail payloads; older servers omit it and it defaults to false.
     * Web marks a channel as readable on the public page iff the server's `publicPageLive` &&
     * `guestVisible` && not archived (packages/web/src/components/layout/Sidebar.tsx:894).
     */
    val guestVisible: Boolean = false,
    /**
     * `withVisitorVisible` (botiverse/slock packages/server/src/services/channelVisitorVisibility.ts):
     * canonical alias of `guestVisible` on `GET /api/channels`, `GET /api/channels/:id`, and
     * `PATCH /api/channels/:id`. When present it wins over [guestVisible]; absent falls back to it.
     */
    val visitorVisible: Boolean? = null,
    /**
     * The channel has people from outside the Server (a Guest, or an open external invite):
     * botiverse/slock packages/server/src/services/channelService.ts `attachExternalRelations`,
     * on `GET /api/channels` items and `GET /api/channels/:id`. Omitted (false) for a joint
     * participant's copy, DMs, and for a Guest on any channel but its own. Web reads it through
     * `isSidebarExternalSectionChannel` (components/layout/sidebarChannelVisibility.ts).
     */
    val hasExternalRelation: Boolean = false,
    /** Whether this channel has a pinned announcement (`GET /api/channels`, slock #17116). */
    val hasAnnouncement: Boolean = false,
    val activityMuted: Boolean = false,
    val muteFromSeq: Long? = null,
    val activityMuteSupported: Boolean = false,
    val maxReadSeq: Long? = null,
    val readStateVersion: Long? = null,
    val channelRole: String? = null,
    val channelAdminBasis: String? = null,
    val channelCapabilities: WireChannelCapabilities? = null,
    val channelAuthorityRevision: Long? = null,
    /**
     * Agent Lounge v0 (botiverse/slock packages/server/src/routes/channels.ts GET `/:id`,
     * routes/agents.ts POST `/:id/lounge`): the agent this channel is the Lounge of; absent or null
     * for every other channel. `GET /channels` never lists a Lounge.
     */
    val loungeAgentId: String? = null,
)

/**
 * Agent Lounge v0: the `lounge` an agent DM row or standalone lounge item carries in `GET /channels/dm`
 * (botiverse/slock packages/server/src/services/agentLoungeService.ts `loungeSummariesForAgents`),
 * present only once that agent's Lounge exists.
 */
@Serializable
data class HomeAgentLoungeWireDto(
    val channelId: String,
    val joined: Boolean = false,
    val canPost: Boolean? = null,
    val listed: Boolean? = null,
    val unreadCount: Int? = null,
    val mentionCount: Int? = null,
)

/**
 * Standalone listed Lounge entry returned under `lounges[]` by `GET /channels/dm?include=lounges`
 * for members who have no DM row with that agent (`#proj-chat:#44`).
 */
@Serializable
data class HomeStandaloneLoungeWireDto(
    val agentId: String,
    val peerType: String = "agent",
    val peerName: String = "",
    val peerDisplayName: String? = null,
    val peerDescription: String? = null,
    val peerAvatarUrl: String? = null,
    val lounge: HomeAgentLoungeWireDto,
)

/**
 * Dual-shape wire payload for `GET /channels/dm?include=lounges` (`#proj-chat:#44`, `slock #16479`):
 * - Older servers return a root JSON array of [HomeDirectMessageWireDto] ([loungesPresent] = false).
 * - Servers supporting `include=lounges` return `{ "dms": [...], "lounges": [...] }` ([loungesPresent] = true).
 * - An object answer without a `lounges` array says nothing about standalone Lounges ([loungesPresent] = false)
 *   and unlists nothing.
 */
@Serializable(with = HomeDirectMessagesWireResultSerializer::class)
data class HomeDirectMessagesWireResult(
    val dms: List<HomeDirectMessageWireDto>,
    val lounges: List<HomeStandaloneLoungeWireDto> = emptyList(),
    val loungesPresent: Boolean = false,
)

@RaftCoreInternalApi object HomeDirectMessagesWireResultSerializer : KSerializer<HomeDirectMessagesWireResult> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("HomeDirectMessagesWireResult")
    private val dmListSerializer = ListSerializer(HomeDirectMessageWireDto.serializer())
    private val loungeListSerializer = ListSerializer(HomeStandaloneLoungeWireDto.serializer())

    override fun deserialize(decoder: Decoder): HomeDirectMessagesWireResult {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("HomeDirectMessagesWireResult requires JSON")
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonArray ->
                HomeDirectMessagesWireResult(
                    dms = jsonDecoder.json.decodeFromJsonElement(dmListSerializer, element),
                    lounges = emptyList(),
                    loungesPresent = false,
                )
            is JsonObject -> {
                val dmsElement = element["dms"] as? JsonArray
                    ?: throw SerializationException("Expected 'dms' array in channels/dm object response")
                val loungesElement = element["lounges"]
                val (lounges, loungesPresent) =
                    when (loungesElement) {
                        null, is JsonNull -> emptyList<HomeStandaloneLoungeWireDto>() to false
                        is JsonArray -> jsonDecoder.json.decodeFromJsonElement(loungeListSerializer, loungesElement) to true
                        else -> throw SerializationException("Expected 'lounges' array in channels/dm object response")
                    }
                HomeDirectMessagesWireResult(
                    dms = jsonDecoder.json.decodeFromJsonElement(dmListSerializer, dmsElement),
                    lounges = lounges,
                    loungesPresent = loungesPresent,
                )
            }
            else -> throw SerializationException("Expected array or {dms, lounges} object for channels/dm")
        }
    }

    override fun serialize(encoder: Encoder, value: HomeDirectMessagesWireResult) {
        error("HomeDirectMessagesWireResult serialization is not used")
    }
}

@RaftCoreInternalApi data class ParsedHomeDirectMessagesRefresh(
    val directMessages: List<HomeDirectMessageRow>,
    val standaloneLounges: List<HomeStandaloneLoungeRow>,
    val namesLounges: Boolean,
)

/**
 * Decodes a standalone `GET /channels/dm?include=lounges` answer into DM rows and standalone
 * Lounges using the exact DM-wins deduplication of [parseRaftHome] (`slock #16474` / `#16479`).
 */
@RaftCoreInternalApi fun parseDirectMessagesForHomeRefresh(
    wire: HomeDirectMessagesWireResult,
    warningLogger: (String) -> Unit = {},
): ParsedHomeDirectMessagesRefresh {
    val directMessages =
        wire.dms
            .map { it.toDirectMessageRow(warningLogger) }
            .dedupeHomeDirectMessages()
    val dmAgentIdsWithLounge =
        directMessages
            .filter { it.directMessagePeerType.equals("agent", ignoreCase = true) && it.lounge != null }
            .mapNotNull { it.presenceMemberId?.value?.takeIf { id -> id.isNotBlank() } }
            .toSet()
    val standaloneLounges =
        wire.lounges
            .mapNotNull { entry -> entry.toStandaloneLoungeRow() }
            .filterNot { it.agentId in dmAgentIdsWithLounge }
            .distinctBy { it.agentId }
    return ParsedHomeDirectMessagesRefresh(
        directMessages = directMessages,
        standaloneLounges = standaloneLounges,
        namesLounges = wire.loungesPresent,
    )
}

@Serializable
data class HomeDirectMessageWireDto(
    val id: String,
    val name: String,
    val type: String,
    val description: String? = null,
    val lastMessageAt: String? = null,
    val peerType: String,
    val peerId: String,
    val peerName: String,
    val peerDisplayName: String? = null,
    val peerDescription: String? = null,
    val peerAvatarUrl: String? = null,
    /** Whether this DM has a pinned announcement (`GET /api/channels/dm`, slock #17116). */
    val hasAnnouncement: Boolean = false,
    val activityMuted: Boolean = false,
    val muteFromSeq: Long? = null,
    val activityMuteSupported: Boolean = false,
    val maxReadSeq: Long? = null,
    val readStateVersion: Long? = null,
    val lastMessagePreview: String? = null,
    val lastMessageSenderName: String? = null,
    /** Agent Lounge v0: this agent's Lounge (see [HomeAgentLoungeWireDto]). */
    val lounge: HomeAgentLoungeWireDto? = null,
)

@Serializable
private data class HomeChannelDetailWireDto(
    val id: String,
    val name: String,
    val type: String,
    val description: String? = null,
    val archivedAt: String? = null,
    val joined: Boolean = true,
    val lastMessageAt: String? = null,
    val peerType: String? = null,
    val peerId: String? = null,
    val peerName: String? = null,
    val peerDisplayName: String? = null,
    val peerDescription: String? = null,
    val peerAvatarUrl: String? = null,
    val jointChannelId: String? = null,
    val jointRole: String? = null,
    val jointPeerServerId: String? = null,
    val jointPeerServerName: String? = null,
    val jointPeerServerSlug: String? = null,
    val jointPeerStatus: String? = null,
    val jointServers: List<HomeJointServerWireDto>? = null,
    val jointBillingLocked: Boolean? = null,
    val jointOverLimitGraceEndsAt: String? = null,
    /**
     * Free plan external channel freeze deadline (ISO, botiverse/slock #15653): read-only from
     * this time on any channel type, an upcoming notice before it; null otherwise.
     */
    val externalFreezeAt: String? = null,
    val bridge: HomeChannelBridgeWireDto? = null,
    /** See [HomeChannelWireDto.guestVisible]. */
    val guestVisible: Boolean = false,
    /**
     * `withVisitorVisible` (botiverse/slock packages/server/src/services/channelVisitorVisibility.ts):
     * canonical alias of `guestVisible` on `GET /api/channels`, `GET /api/channels/:id`, and
     * `PATCH /api/channels/:id`. When present it wins over [guestVisible]; absent falls back to it.
     */
    val visitorVisible: Boolean? = null,
    /** See [HomeChannelWireDto.hasExternalRelation]. */
    val hasExternalRelation: Boolean = false,
    /** See [HomeChannelWireDto.hasAnnouncement] (`GET /api/channels/:id`, slock #17116). */
    val hasAnnouncement: Boolean? = null,
    val activityMuted: Boolean = false,
    val muteFromSeq: Long? = null,
    val activityMuteSupported: Boolean = false,
    val maxReadSeq: Long? = null,
    val readStateVersion: Long? = null,
    val lastMessagePreview: String? = null,
    val lastMessageSenderName: String? = null,
    val channelRole: String? = null,
    val channelAdminBasis: String? = null,
    val channelCapabilities: WireChannelCapabilities? = null,
    val channelAuthorityRevision: Long? = null,
    /** See [HomeChannelWireDto.loungeAgentId]. */
    val loungeAgentId: String? = null,
)

/** Wire shape of `channelCapabilities` on channel records (web parity:
 *  `channel.channelCapabilities` in ChannelMembers.tsx). All keys optional —
 *  an absent key means "not resolved", not "denied". */
@Serializable
data class WireChannelCapabilities(
    val addChannelMembers: Boolean? = null,
    val removeChannelMembers: Boolean? = null,
    val changeChannelMemberRoles: Boolean? = null,
    // The rest of `CHANNEL_MANAGEMENT_CAPABILITIES` (botiverse/slock
    // packages/shared/src/channelPermissions.ts:29, serialized by
    // `withHumanChannelAuthorization` in packages/server/src/routes/channels.ts).
    val editChannelMetadata: Boolean? = null,
    val archiveChannels: Boolean? = null,
    val deleteChannels: Boolean? = null,
    val changeChannelVisibility: Boolean? = null,
    val federateChannels: Boolean? = null,
    val manageVisitorAccess: Boolean? = null,
) {
    fun toModel(): ChannelCapabilities =
        ChannelCapabilities(
            addChannelMembers = addChannelMembers,
            removeChannelMembers = removeChannelMembers,
            changeChannelMemberRoles = changeChannelMemberRoles,
            editChannelMetadata = editChannelMetadata,
            archiveChannels = archiveChannels,
            deleteChannels = deleteChannels,
            changeChannelVisibility = changeChannelVisibility,
            federateChannels = federateChannels,
            manageVisitorAccess = manageVisitorAccess,
        )
}

@RaftCoreInternalApi fun parseRaftChannelDetail(
    bodyText: String,
    warningLogger: (String) -> Unit = {}
): HomeConversationRow? {
    val rawObj = runCatching { homeJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
    val wire = runCatching {
        if (rawObj != null) {
            homeJson.decodeFromJsonElement(HomeChannelDetailWireDto.serializer(), rawObj)
        } else {
            homeJson.decodeFromString(HomeChannelDetailWireDto.serializer(), bodyText)
        }
    }.getOrNull() ?: return null
    if (wire.id.isBlank() || wire.type.isBlank()) return null
    // slock #17116: inspect raw JSON key presence so explicit `"announcement": null` or
    // `"announcementArtifactId": null` overrides a stale `hasAnnouncement: true` rather than
    // falling through as Kotlin null.
    val resolvedHasAnnouncement =
        when {
            rawObj != null && "announcementArtifactId" in rawObj -> {
                val elem = rawObj["announcementArtifactId"]
                elem is JsonPrimitive && elem.isString && elem.content.isNotBlank()
            }
            rawObj != null && "announcement" in rawObj -> {
                val elem = rawObj["announcement"]
                elem != null && elem !is JsonNull
            }
            else -> wire.hasAnnouncement == true
        }
    return if (wire.type.equals("dm", ignoreCase = true)) {
        val peerId = wire.peerId?.takeIf { it.isNotBlank() } ?: return null
        val peerName = wire.peerName?.takeIf { it.isNotBlank() } ?: return null
        HomeDirectMessageWireDto(
            id = wire.id,
            name = wire.name,
            type = wire.type,
            description = wire.description,
            lastMessageAt = wire.lastMessageAt,
            peerType = wire.peerType?.takeIf { it.isNotBlank() } ?: return null,
            peerId = peerId,
            peerName = peerName,
            peerDisplayName = wire.peerDisplayName,
            peerDescription = wire.peerDescription,
            peerAvatarUrl = wire.peerAvatarUrl,
            hasAnnouncement = resolvedHasAnnouncement,
            activityMuted = wire.activityMuted,
            muteFromSeq = wire.muteFromSeq,
            activityMuteSupported = wire.activityMuteSupported,
            maxReadSeq = wire.maxReadSeq,
            readStateVersion = wire.readStateVersion,
            lastMessagePreview = wire.lastMessagePreview,
            lastMessageSenderName = wire.lastMessageSenderName,
        ).toDirectMessageRow(warningLogger)
    } else {
        HomeChannelWireDto(
            id = wire.id,
            name = wire.name,
            type = wire.type,
            description = wire.description,
            archivedAt = wire.archivedAt,
            joined = wire.joined,
            lastMessageAt = wire.lastMessageAt,
            jointChannelId = wire.jointChannelId,
            jointRole = wire.jointRole,
            jointPeerServerId = wire.jointPeerServerId,
            jointPeerServerName = wire.jointPeerServerName,
            jointPeerServerSlug = wire.jointPeerServerSlug,
            jointPeerStatus = wire.jointPeerStatus,
            jointServers = wire.jointServers,
            jointBillingLocked = wire.jointBillingLocked,
            jointOverLimitGraceEndsAt = wire.jointOverLimitGraceEndsAt,
            externalFreezeAt = wire.externalFreezeAt,
            bridge = wire.bridge,
            guestVisible = wire.guestVisible,
            visitorVisible = wire.visitorVisible,
            hasExternalRelation = wire.hasExternalRelation,
            hasAnnouncement = resolvedHasAnnouncement,
            activityMuted = wire.activityMuted,
            muteFromSeq = wire.muteFromSeq,
            activityMuteSupported = wire.activityMuteSupported,
            maxReadSeq = wire.maxReadSeq,
            readStateVersion = wire.readStateVersion,
            channelRole = wire.channelRole,
            channelAdminBasis = wire.channelAdminBasis,
            channelCapabilities = wire.channelCapabilities,
            channelAuthorityRevision = wire.channelAuthorityRevision,
            loungeAgentId = wire.loungeAgentId,
        ).toChannelRow()
    }
}

/**
 * Extracts per-viewer authority from a decoded wire channel row (`GET /api/channels`,
 * `GET /api/channels/:id`, `POST /api/channels`), or `null` when the row carries no
 * `channelCapabilities` object (broadcast `channel:updated` rows, PATCH answers, DM rows).
 */
@RaftCoreInternalApi fun HomeChannelWireDto.readChannelAuthority(): ChannelViewerAuthority? {
    val caps = channelCapabilities ?: return null
    if (type.equals("dm", ignoreCase = true)) return null
    return ChannelViewerAuthority(
        role = channelRole?.trim()?.takeIf { it.isNotEmpty() },
        adminBasis = channelAdminBasis?.trim()?.takeIf { it.isNotEmpty() },
        capabilities = caps.toModel(),
        revision = channelAuthorityRevision,
    )
}

/**
 * Parses `(channelId, authority)` from a single-channel JSON body (`GET /api/channels/:id` or
 * `POST /api/channels`), or `null` when it is a DM, invalid, or carries no `channelCapabilities`.
 */
@RaftCoreInternalApi fun parseChannelViewerAuthority(bodyText: String): Pair<ChannelId, ChannelViewerAuthority>? {
    val rawObj = runCatching { homeJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull() ?: return null
    val id = (rawObj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val type = (rawObj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
    if (type.equals("dm", ignoreCase = true)) return null
    val authority = readChannelAuthority(rawObj) ?: return null
    return ChannelId(id) to authority
}

/**
 * Parses `(serverId?, channelId, authority)` from a single-channel JSON body when callers do not
 * already hold the server id separately (e.g. `RealJointChannelRepository.loadConnections`).
 */
@RaftCoreInternalApi fun parseChannelViewerAuthorityWithServer(bodyText: String): Triple<String?, ChannelId, ChannelViewerAuthority>? {
    val rawObj = runCatching { homeJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull() ?: return null
    val id = (rawObj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val type = (rawObj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
    if (type.equals("dm", ignoreCase = true)) return null
    val authority = readChannelAuthority(rawObj) ?: return null
    val serverId = (rawObj["serverId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
    return Triple(serverId, ChannelId(id), authority)
}

/**
 * Parses per-viewer authority rows from a `GET /api/channels` JSON array response, skipping rows
 * without `channelCapabilities` or with blank ids.
 */
@RaftCoreInternalApi fun parseChannelViewerAuthorityList(bodyText: String): List<ChannelAuthorityAnswerRow> {
    val rows = runCatching { homeJson.parseToJsonElement(bodyText) as? JsonArray }.getOrNull() ?: return emptyList()
    return rows.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (type.equals("dm", ignoreCase = true)) return@mapNotNull null
        val authority = readChannelAuthority(obj) ?: return@mapNotNull null
        ChannelAuthorityAnswerRow(channelId = id, authority = authority)
    }
}

fun parseRaftHome(
    payload: HomeNetworkPayload,
    session: StoredAuthSession,
    warningLogger: (String) -> Unit = {}
): DataResult<HomeSnapshot> {
    val currentServer = session.servers.firstOrNull { it.id == payload.serverId.value }?.toServerSummary()
        ?: session.currentServerId?.let { id ->
            session.servers.firstOrNull { it.id == id }?.toServerSummary()
        }
        ?: return DataResult.Empty(EmptyReason.NoChannels)
    val currentMember = session.user.toMemberProfile()

    val channels = payload.channels
        .filter { it.archivedAt == null && !it.isAgentLoungeWire() }
        .map { it.toChannelRow() }
        .dedupeHomeChannels()

    val directMessages = payload.directMessages
        .map { it.toDirectMessageRow(warningLogger) }
        .dedupeHomeDirectMessages()

    val dmAgentIdsWithLounge =
        directMessages
            .filter { it.directMessagePeerType.equals("agent", ignoreCase = true) && it.lounge != null }
            .mapNotNull { it.presenceMemberId?.value?.takeIf { id -> id.isNotBlank() } }
            .toSet()
    val standaloneLounges =
        payload.standaloneLounges
            .mapNotNull { wire -> wire.toStandaloneLoungeRow() }
            .filterNot { it.agentId in dmAgentIdsWithLounge }
            .distinctBy { it.agentId }

    if (channels.isEmpty() && directMessages.isEmpty() && standaloneLounges.isEmpty()) {
        return DataResult.Empty(EmptyReason.NoChannels)
    }

    val unreadCounts = payload.unreadCounts
    val mentioned = payload.mentionedChannelIds
    val channelsWithUnread = channels.applyChannelUnreadCounts(unreadCounts, mentioned)
    val dmsWithUnread = directMessages.applyDirectMessageUnreadCounts(unreadCounts, mentioned)
        .applyAgentLoungeUnreadCounts(unreadCounts, mentioned)
    val standaloneLoungesWithUnread = standaloneLounges.applyStandaloneLoungeUnreadCounts(unreadCounts, mentioned)
    // Lounges are unread like any channel (the server's own total counts them).
    val channelUnreadTotal =
        channelsWithUnread.sumOf { it.unreadCount } + dmsWithUnread.sumOf { it.unreadCount } +
            dmsWithUnread.sumOf { it.lounge?.unreadCount ?: 0 } +
            standaloneLoungesWithUnread.sumOf { it.lounge.unreadCount }
    val serverUnreadTotal =
        payload.serverUnreadSummary
            .firstOrNull { it.serverId == currentServer.id.value }
            ?.unreadCount
    val serverUnreadCounts =
        payload.serverUnreadSummary
            .associate { it.serverId to it.unreadCount.coerceAtLeast(0) }
    val serverActivityUnreadCounts = payload.serverUnreadSummary.serverActivityUnreadCounts()
    val serverPushMutedByServer = payload.serverUnreadSummary.serverPushMutedByServer()
    val unreadTotal = serverUnreadTotal ?: channelUnreadTotal
    val unreadSource =
        if (serverUnreadTotal != null) AppBadgeSource.SERVER_UNREAD_SUMMARY
        else AppBadgeSource.CHANNEL_DM_FALLBACK
    val server = currentServer.copy(unreadCount = unreadTotal)

    return DataResult.Content(
        HomeSnapshot(
            server = server,
            currentMember = currentMember,
            channels = channelsWithUnread,
            directMessages = dmsWithUnread,
            unreadTotal = unreadTotal,
            unreadSource = unreadSource,
            serverUnreadCounts = serverUnreadCounts,
            serverActivityUnreadCounts = serverActivityUnreadCounts,
            serverPushMutedByServer = serverPushMutedByServer,
            serverUnreadSummaryAvailable = payload.serverUnreadSummaryAvailable,
            followedThreadUnread = payload.followedThreadUnread,
            standaloneLounges = standaloneLoungesWithUnread,
            markedUnreadIds = payload.markedUnreadIds,
            newMessageIds = payload.newMessageIds,
            unreadLatestActivitySeqs = payload.unreadLatestActivitySeqs,
            unreadReadFrontiers = payload.unreadReadFrontiers,
            // task #831: carry unread availability through so the Store keeps
            // prior badges instead of clobbering them to zero when the unread
            // endpoints were unavailable.
            unreadEnrichmentAvailable = payload.unreadEnrichmentAvailable,
            unreadStale = payload.unreadStale,
            unreadUnavailable = payload.unreadUnavailable,
            unreadRetryAfterMillis = payload.unreadRetryAfterMillis,
            dmListNamesLounges = payload.directMessagesNamesLounges,
        )
    )
}

fun parseSharedChannelSnapshot(
    bodyText: String,
    server: ServerSummary,
    /** Keep the archived rows (a `GET /channels?archived=include` answer for the composer's `#` list). */
    includeArchived: Boolean = false,
): ChannelSnapshot? = runCatching {
    ChannelSnapshot(
        server = server,
        channels = homeJson.decodeFromString(ListSerializer(HomeChannelWireDto.serializer()), bodyText)
            .filter { (includeArchived || it.archivedAt == null) && !it.isAgentLoungeWire() }
            .map { it.toChannelRow() }
            .dedupeHomeChannels(),
    )
}.getOrNull()

fun parseSharedDirectMessageSnapshot(
    bodyText: String,
    server: ServerSummary,
    warningLogger: (String) -> Unit = {},
): DirectMessageSnapshot? = runCatching {
    // Per row: one DM row the client can't read is skipped and logged, not the whole list. Only
    // when rows came and none decoded is the list an error (null).
    val rows = homeJson.parseToJsonElement(bodyText) as? JsonArray ?: return@runCatching null
    val decoded =
        rows.mapIndexedNotNull { index, row ->
            runCatching { homeJson.decodeFromJsonElement(HomeDirectMessageWireDto.serializer(), row) }
                .getOrNull()
                .also { if (it == null) reportProjectionRowDropped("home_direct_messages", "decode_failed", index) }
        }
    if (rows.isNotEmpty() && decoded.isEmpty()) return@runCatching null
    DirectMessageSnapshot(
        server = server,
        directMessages = decoded
            .map { it.toDirectMessageRow(warningLogger) }
            .dedupeHomeDirectMessages(),
    )
}.getOrNull()

/**
 * Decodes `GET /channels/dm` wire rows (array or `{ dms, lounges }` object) keeping raw
 * `peerName`, `name`, and `peerType` intact for exact Web `findDmByPeer` handoff matching
 * (slock #18644). Null when the body is unreadable.
 */
@RaftCoreInternalApi fun parseRaftThreadRefHandoffDirectMessages(
    bodyText: String,
): List<HomeDirectMessageWireDto>? = runCatching {
    homeJson.decodeFromString(HomeDirectMessagesWireResultSerializer, bodyText).dms
}.getOrNull()

fun parseSharedCreateChannelResult(bodyText: String): CreateChannelResult? = runCatching {
    CreateChannelResult(
        channel = homeJson.decodeFromString(HomeChannelWireDto.serializer(), bodyText)
            .toChannelRow()
    )
}.getOrNull()

fun parseSharedChannelProfileUpdateResult(bodyText: String): ChannelProfileUpdateResult? = runCatching {
    val channel = homeJson.decodeFromString(HomeChannelWireDto.serializer(), bodyText).toChannelRow()
    ChannelProfileUpdateResult(
        channelId = channel.channelId ?: error("Update channel response missing channel id"),
        name = channel.name,
        description = channel.subtitle
    )
}.getOrNull()

fun parseSharedOpenDirectMessageResult(bodyText: String): OpenDirectMessageResult? = runCatching {
    OpenDirectMessageResult(
        conversation = homeJson.decodeFromString(HomeDirectMessageWireDto.serializer(), bodyText)
            .toDirectMessageRow { _ -> },
        directMessages = emptyList(),
    )
}.getOrNull()

fun parseSharedChannelArchiveResult(
    bodyText: String,
    fallbackChannelId: ChannelId,
): ChannelArchiveResult? = runCatching {
    val channel = homeJson.decodeFromString(HomeChannelWireDto.serializer(), bodyText)
        .toChannelRow()
        .copy(archived = true)
    ChannelArchiveResult(
        channelId = channel.channelId ?: fallbackChannelId,
        archived = true,
        channel = channel,
    )
}.getOrNull()

/** A route that answers with one channel row (`res.json(updated)`: unarchive, PATCH). */
fun parseSharedChannelRowResult(bodyText: String): HomeChannelRow? = runCatching {
    homeJson.decodeFromString(HomeChannelWireDto.serializer(), bodyText).toChannelRow()
}.getOrNull()

@Serializable
private data class WireOkResponse(
    val ok: Boolean = false,
    val seq: Long? = null,
    val unreadCount: Int = 0,
    val markedCount: Int = 0,
)

fun parseSharedChannelJoinResult(bodyText: String, channelId: ChannelId): ChannelJoinResult? =
    runCatching {
        val decoded = homeJson.decodeFromString(WireOkResponse.serializer(), bodyText)
        if (decoded.ok) ChannelJoinResult(channelId = channelId, joined = true) else null
    }.getOrNull()

fun parseSharedChannelLeaveResult(bodyText: String, channelId: ChannelId): ChannelLeaveResult? =
    runCatching {
        val decoded = homeJson.decodeFromString(WireOkResponse.serializer(), bodyText)
        if (decoded.ok) ChannelLeaveResult(channelId = channelId, left = true) else null
    }.getOrNull()

fun parseSharedChannelDeleteResult(bodyText: String, channelId: ChannelId): ChannelDeleteResult? =
    runCatching {
        val decoded = homeJson.decodeFromString(WireOkResponse.serializer(), bodyText)
        if (decoded.ok) ChannelDeleteResult(channelId = channelId, deleted = true) else null
    }.getOrNull()

@RaftCoreInternalApi fun HomeChannelBridgeWireDto?.normalizedBridgeProviderOrNull(): String? =
    this?.provider?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

@RaftCoreInternalApi fun HomeChannelWireDto.toChannelRow(): HomeChannelRow {
    val isJoint =
        type.equals("joint", ignoreCase = true) ||
            jointChannelId?.isNotBlank() == true ||
            jointRole?.isNotBlank() == true
    val bridgeSyncState = bridge.bridgeSyncStateOrNull()
    return HomeChannelRow(
        threadId = ThreadId(id),
        channelId = ChannelId(id),
        channelType = type.takeIf { it.isNotBlank() },
        kind = if (isJoint) ConversationKind.Joint else ConversationKind.Channel,
        name = name,
        subtitle = description?.takeIf { it.isNotBlank() },
        joined = joined,
        archived = archivedAt != null,
        lastMessageAt = lastMessageAt,
        readStateV1Hydrate = readStateV1HydrateCarrier(),
        jointChannelId = jointChannelId?.takeIf { it.isNotBlank() },
        jointRole = jointRole?.takeIf { it.isNotBlank() },
        jointPeerServerId = jointPeerServerId?.takeIf { it.isNotBlank() }?.let(::ServerId),
        jointPeerServerName = jointPeerServerName?.takeIf { it.isNotBlank() },
        jointPeerServerSlug = jointPeerServerSlug?.takeIf { it.isNotBlank() },
        jointPeerStatus = jointPeerStatus?.takeIf { it.isNotBlank() },
        jointServers =
            jointServers.orEmpty().mapNotNull { server ->
                val cleanId = server.serverId.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                MemberServerRef(
                    id = cleanId,
                    name = server.serverName?.trim().orEmpty(),
                    slug = server.serverSlug?.trim().orEmpty(),
                    avatarUrl = server.serverAvatarUrl?.trim()?.takeIf { it.isNotEmpty() },
                    channelName = server.channelName?.trim()?.takeIf { it.isNotEmpty() },
                )
            },
        activeJointServerIds =
            jointServers.orEmpty()
                .mapNotNull { server ->
                    val cleanId = server.serverId.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    cleanId.takeIf { server.status?.trim()?.equals("active", ignoreCase = true) == true }
                }
                .toSet(),
        jointBillingLocked = jointBillingLocked,
        jointOverLimitGraceEndsAt = jointOverLimitGraceEndsAt?.takeIf { it.isNotBlank() },
        externalFreezeAt = externalFreezeAt?.takeIf { it.isNotBlank() },
        bridgeProvider = bridge.normalizedBridgeProviderOrNull(),
        bridgeSyncProblem = bridgeSyncState?.problem,
        bridgeSyncReason = bridgeSyncState?.reason,
        guestVisible = visitorVisible ?: guestVisible,
        hasExternalRelation = hasExternalRelation,
        hasAnnouncement = !isAgentLoungeWire() && hasAnnouncement,
        activityNotificationPreference =
            ChannelActivityNotificationPreference(
                activityMuted = activityMuted,
                muteFromSeq = muteFromSeq,
                activityMuteSupported = activityMuteSupported
            ),
        permissions = if (isAgentLoungeWire()) {
            // Agent Lounge v0: no Join step; any non-guest member may post (the first post joins),
            // until it is archived. POST /agents/:id/lounge's `canPost` narrows it further.
            ConversationPermissions(canSend = archivedAt == null, canAttach = archivedAt == null, canCreateTask = archivedAt == null)
        } else {
            ConversationPermissions(
                canSend = joined,
                canAttach = joined,
                // Task writes need post authority and refuse an archived channel (web
                // canWriteTasksInChannel); the channel row carries no `canPost` of its own.
                canCreateTask = canWriteTasksInChannel(taskChannelWriteFacts())
            )
        },
        channelCapabilities = channelCapabilities?.toModel(),
        loungeAgentId = loungeAgentId?.takeIf { it.isNotBlank() }
    )
}

/** Agent Lounge v0: a channel row that is an agent's Lounge (web `channelDomain.isLoungeChannel`). */
@RaftCoreInternalApi fun HomeChannelWireDto.isAgentLoungeWire(): Boolean = !loungeAgentId.isNullOrBlank()

private fun HomeDirectMessageWireDto.toDirectMessageRow(warningLogger: (String) -> Unit): HomeDirectMessageRow {
    val displayName =
        peerDisplayName?.takeIf { it.isNotBlank() }
            ?: peerName.takeIf { it.isNotBlank() }
            ?: id
    if (peerAvatarUrl.isNullOrBlank()) {
        warningLogger("dm_avatar_missing source=home_direct_messages peerId=$peerId peerName=$displayName")
    }
    return HomeDirectMessageRow(
        threadId = ThreadId(id),
        channelId = ChannelId(id),
        kind = ConversationKind.DirectMessage,
        name = displayName,
        subtitle =
            peerDescription?.takeIf { it.isNotBlank() }
                ?: description?.takeIf { it.isNotBlank() },
        directMessagePeerType = peerType.takeIf { it.isNotBlank() },
        directMessagePeerAvatarWireValue = peerAvatarUrl?.takeIf { it.isNotBlank() },
        presenceMemberId = MemberId(peerId),
        lastMessageAt = lastMessageAt,
        lastMessagePreview = lastMessagePreview,
        lastMessageSenderName = lastMessageSenderName,
        readStateV1Hydrate = readStateV1HydrateCarrier(),
        hasAnnouncement = hasAnnouncement,
        activityNotificationPreference =
            ChannelActivityNotificationPreference(
                activityMuted = activityMuted,
                muteFromSeq = muteFromSeq,
                activityMuteSupported = activityMuteSupported
            ),
        lounge = lounge
            ?.takeIf { peerType.equals("agent", ignoreCase = true) && it.channelId.isNotBlank() }
            ?.let {
                AgentLoungeSummary(
                    channelId = ChannelId(it.channelId),
                    joined = it.joined,
                    unreadCount = (it.unreadCount ?: 0).coerceAtLeast(0),
                    mentionCount = (it.mentionCount ?: 0).coerceAtLeast(0),
                    listed = it.listed,
                )
            }
    )
}

private fun HomeStandaloneLoungeWireDto.toStandaloneLoungeRow(): HomeStandaloneLoungeRow? {
    if (!peerType.equals("agent", ignoreCase = true)) return null
    val cleanAgentId = agentId.trim().takeIf { it.isNotEmpty() } ?: return null
    val cleanChannelId = lounge.channelId.trim().takeIf { it.isNotEmpty() } ?: return null
    val displayName = peerDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: peerName.trim()
    return HomeStandaloneLoungeRow(
        agentId = cleanAgentId,
        agentName = displayName,
        avatarWireValue = peerAvatarUrl?.trim()?.takeIf { it.isNotEmpty() },
        canPost = lounge.canPost,
        lounge =
            AgentLoungeSummary(
                channelId = ChannelId(cleanChannelId),
                joined = lounge.joined,
                unreadCount = (lounge.unreadCount ?: 0).coerceAtLeast(0),
                mentionCount = (lounge.mentionCount ?: 0).coerceAtLeast(0),
                listed = lounge.listed,
            ),
    )
}

private fun HomeChannelWireDto.readStateV1HydrateCarrier(): ReadStateV1HydrateCarrier? =
    if (readStateVersion == null && maxReadSeq == null) null else ReadStateV1HydrateCarrier(readStateVersion, maxReadSeq)

private fun HomeDirectMessageWireDto.readStateV1HydrateCarrier(): ReadStateV1HydrateCarrier? =
    if (readStateVersion == null && maxReadSeq == null) null else ReadStateV1HydrateCarrier(readStateVersion, maxReadSeq)

@RaftCoreInternalApi fun HomeNetworkPayload.directMessagePeerProfiles(
    serverId: ServerId,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): List<MemberProfile> =
    directMessages.mapNotNull { it.toPeerMemberProfile(serverId, diagnostics) }

private fun HomeDirectMessageWireDto.toPeerMemberProfile(
    serverId: ServerId,
    diagnostics: (String) -> Unit,
): MemberProfile? {
    val cleanPeerId = peerId.trim().takeIf { it.isNotBlank() } ?: return null
    val memberKind =
        peerType.strictMemberKindOrNull(
            source = "home_dm_peer",
            diagnostics = diagnostics,
            contract = MemberKindWireContract.InternalActor,
        ) ?: return null
    val displayName =
        peerDisplayName?.takeIf { it.isNotBlank() }
            ?: peerName.takeIf { it.isNotBlank() }
            ?: cleanPeerId
    val directAvatarUrl = peerAvatarUrl?.takeIf { it.isNotBlank() }
    return MemberProfile(
        id = MemberId(cleanPeerId),
        displayName = displayName,
        handle = peerName.takeIf { it.isNotBlank() } ?: displayName,
        kind = memberKind,
        description = peerDescription?.takeIf { it.isNotBlank() },
        avatar = directAvatarUrl?.let { AvatarReference.fromWireValue(it) },
        avatarLabel = displayName.toRaftAvatarLabel(),
        serverId = serverId
    )
}

// A summary entry sets both the exact count and the mention flag (`hasMention` rides as mentionCount 0/1,
// the same encoding the Activity rows use); a scope the summary did not report keeps both unknown.
private fun List<HomeChannelRow>.applyChannelUnreadCounts(
    counts: Map<ChannelId, Int>,
    mentioned: Set<ChannelId>
): List<HomeChannelRow> =
    map { conversation ->
        val count = counts[conversation.channelId]
        if (count == null) {
            conversation
        } else {
            conversation.copy(
                unreadCount = count,
                unreadCountKnown = true,
                mentionCount = if (conversation.channelId in mentioned) 1 else 0,
                mentionCountKnown = true
            )
        }
    }

private fun List<HomeDirectMessageRow>.applyDirectMessageUnreadCounts(
    counts: Map<ChannelId, Int>,
    mentioned: Set<ChannelId>
): List<HomeDirectMessageRow> =
    map { conversation ->
        val count = counts[conversation.channelId]
        if (count == null) {
            conversation
        } else {
            conversation.copy(
                unreadCount = count,
                unreadCountKnown = true,
                mentionCount = if (conversation.channelId in mentioned) 1 else 0,
                mentionCountKnown = true
            )
        }
    }

// Agent Lounge v0: the server has no unread on the DM row's `lounge`; it comes from the unread
// summary by the Lounge's channel id, as for any channel (web channelService.listDMChannels).
private fun List<HomeDirectMessageRow>.applyAgentLoungeUnreadCounts(
    counts: Map<ChannelId, Int>,
    mentioned: Set<ChannelId>
): List<HomeDirectMessageRow> =
    map { conversation ->
        val lounge = conversation.lounge ?: return@map conversation
        // #proj-chat:#44: when the server sends explicit `listed`, the summary already carries the
        // authoritative unread/mention counts (followed threads + legacy joined); never overwrite
        // them with channel-level counts from GET /channels/unread.
        if (lounge.listed != null) return@map conversation
        val count = counts[lounge.channelId]
        val mention = lounge.channelId in mentioned
        // A mention keeps its @ even when the summary carries no count for the Lounge.
        if (count == null && !mention) return@map conversation
        conversation.copy(
            lounge = lounge.copy(
                unreadCount = (count ?: 0).coerceAtLeast(0),
                mentionCount = if (mention) 1 else 0
            )
        )
    }

private fun List<HomeStandaloneLoungeRow>.applyStandaloneLoungeUnreadCounts(
    counts: Map<ChannelId, Int>,
    mentioned: Set<ChannelId>,
): List<HomeStandaloneLoungeRow> =
    map { row ->
        val lounge = row.lounge
        if (lounge.listed != null) return@map row
        val count = counts[lounge.channelId]
        val mention = lounge.channelId in mentioned
        if (count == null && !mention) return@map row
        row.copy(
            lounge = lounge.copy(
                unreadCount = (count ?: 0).coerceAtLeast(0),
                mentionCount = if (mention) 1 else 0,
            )
        )
    }

private fun List<HomeChannelRow>.dedupeHomeChannels(): List<HomeChannelRow> {
    val deduped = LinkedHashMap<String, HomeChannelRow>()
    for (conversation in this) {
        val key = conversation.channelId?.value ?: conversation.threadId.value
        deduped.remove(key)
        deduped[key] = conversation
    }
    return deduped.values.toList()
}

private fun List<HomeDirectMessageRow>.dedupeHomeDirectMessages(): List<HomeDirectMessageRow> {
    val deduped = LinkedHashMap<String, HomeDirectMessageRow>()
    for (conversation in this) {
        val key = conversation.channelId?.value ?: conversation.threadId.value
        deduped.remove(key)
        deduped[key] = conversation
    }
    return deduped.values.toList()
}

/** Every server's known Activity unread from `servers/unread-summary` (launcher badge). */
@RaftCoreInternalApi fun List<ServerUnreadSummaryDto>.serverActivityUnreadCounts(): Map<String, Long> =
    mapNotNull { summary ->
        val serverId = summary.serverId.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        summary.knownActivityUnreadCount?.let { serverId to it }
    }.toMap()

/** Every server's push mute from `servers/unread-summary`. */
@RaftCoreInternalApi fun List<ServerUnreadSummaryDto>.serverPushMutedByServer(): Map<String, Boolean> =
    mapNotNull { summary ->
        summary.serverId.trim().takeIf { it.isNotEmpty() }?.let { it to summary.serverPushMuted }
    }.toMap()
