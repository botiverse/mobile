package build.raft.app.model

import build.raft.app.RaftCoreInternalApi

import build.raft.app.toRaftAvatarLabel
import build.raft.app.canonical.message.CanonicalMessageCarry
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.network.sync.ReplyPreview
import build.raft.designsystem.tokens.RaftThemeId

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

// Session and Server Models
@Serializable
data class SessionSnapshot(
    val currentServerId: ServerId,
    val currentMember: MemberProfile,
    val availableServers: List<ServerSummary>
)

@Serializable
data class ServerSummary(
    val id: ServerId,
    val name: String,
    val slug: String? = null,
    val role: String? = null,
    val plan: String? = null,
    val onboardingAgentId: String? = null,
    val officialOnboardingAgentId: String? = null,
    val description: String? = null,
    val avatarUrl: String? = null,
    val unreadCount: Int = 0,
    val permissions: ServerPermissions = ServerPermissions(),
    val hideHumansFromMembers: Boolean = false,
    /** See [build.raft.app.data.StoredAuthServer.publicPageLive]. */
    val publicPageLive: Boolean = false,
    /**
     * The member's own theme choice on this server; null is the default, Raft Yellow. This is
     * the stored choice, not what is shown: a Pro theme on a Free server shows as Raft Yellow
     * (see [themeLook]). From [build.raft.app.data.StoredAuthServer.theme].
     */
    @Serializable(with = RaftThemeIdWireSerializer::class)
    val theme: RaftThemeId? = null,
    /** Whether the member keeps the theme's decorations on; on by default. */
    val themeDecor: Boolean = true
)

@Serializable
data class ServerPermissions(
    val canCreateChannel: Boolean = true,
    val canInviteMember: Boolean = true,
    val canManageSettings: Boolean = false,
    val canManageMachines: Boolean = false
)

@RaftCoreInternalApi fun serverPermissionsForRole(role: String?): ServerPermissions {
    val canAdministerServer = role == "owner" || role == "admin"
    return ServerPermissions(
        canCreateChannel = serverRoleCanCreateChannel(role),
        // Web `serverPermissions.ts`: `inviteMembers` is owner/admin only.
        canInviteMember = canAdministerServer,
        canManageSettings = canAdministerServer,
        canManageMachines = canAdministerServer
    )
}

/**
 * Web `canCreateAnyChannel(getServerCapabilities(role))` (`serverPermissions.ts`): owners,
 * admins, and members hold `createPublicChannels` / `createPrivateChannels`; guests and unknown
 * roles hold neither.
 */
@RaftCoreInternalApi fun serverRoleCanCreateChannel(role: String?): Boolean =
    role == "owner" || role == "admin" || role == "member"

/**
 * Web `canOpenSettingsTab("billing", capabilities)` (settingsNavigation.ts): the `viewBilling`
 * capability, which serverPermissions.ts grants owners and admins (members and guests have none).
 */
@RaftCoreInternalApi fun serverRoleCanViewBillingSettings(role: String?): Boolean = role.isServerOwnerOrAdmin()

/**
 * Web `canOpenSettingsTab("administration", capabilities)`: `changeMemberRoles ||
 * changeChannelVisibility || inviteMembers || editServerSettings`. In serverPermissions.ts each is
 * an owner/admin capability, none a member's or a guest's.
 */
@RaftCoreInternalApi fun serverRoleCanViewAdministrationSettings(role: String?): Boolean = role.isServerOwnerOrAdmin()

/**
 * Web `capabilities.manageIntegrations` (`serverPermissions.ts`): owners and admins manage Apps and
 * review pending App permission updates (`GET /integrations/permission-updates`).
 */
@RaftCoreInternalApi fun serverRoleCanManageIntegrations(role: String?): Boolean = role.isServerOwnerOrAdmin()

private fun String?.isServerOwnerOrAdmin(): Boolean =
    when (this?.trim()?.lowercase()) {
        "owner", "admin" -> true
        else -> false
    }

fun ServerSummary.hidesHumanDirectoryForViewer(): Boolean =
    hideHumansFromMembers && role != "owner" && role != "admin"

// Conversation Models
@Serializable
enum class ConversationKind {
    Channel,
    Joint,
    Thread,
    DirectMessage,
    Inbox,
    System,
    /**
     * Task v2: a task's own conversation (slock `channels.type = 'task'`). A flat stream with no
     * root message whose parent is the task (and the task's channel); it renders on the channel
     * surface with route channel kind `task`.
     */
    Task
}

@Serializable
data class ThreadConversation(
    val parentChannelId: ChannelId,
    val parentMessageId: MessageId,
    val streamChannelId: ChannelId? = null,
    val parentSurfaceKind: String? = null,
    val parentChannelKind: String? = null
)

/**
 * Per-receiver notification preference for channel activity promotion.
 *
 * The server resolves these fields for the current receiver; callers should
 * treat the three wire fields as one domain value instead of independent row
 * flags. This mirrors the web channel-store `mute` gate while keeping scalar
 * read projections available for existing UI surfaces.
 */
@Serializable
data class ChannelActivityNotificationPreference(
    val activityMuted: Boolean = false,
    val muteFromSeq: Long? = null,
    val activityMuteSupported: Boolean = false
) {
    companion object {
        val Unsupported = ChannelActivityNotificationPreference()
    }
}

/**
 * Why a bridged channel's sync stopped, as its header and sidebar row say it (botiverse/slock
 * packages/web/src/components/channel/bridgeSyncHeaderState.ts `BridgeSyncState["kind"]`,
 * features/channel/ChannelBridgeSyncBadge.tsx; Slack since #16042, Feishu since #17858):
 * [Paused] (the pair or its bridge app stopped), [Waiting] (Raft messages held for the chat app),
 * [Stalled] (held too long / unconfirmed, or a quarantined Feishu pair). No value while it syncs
 * or while a pair waits for its first enable (`provisioning_*`). Derived from `channel.bridge` by
 * [build.raft.app.data.bridgeSyncStateOrNull].
 */
@Serializable
enum class RaftBridgeSyncProblem { Paused, Waiting, Stalled }

/**
 * Provider-specific stopped-sync reason carried for the badge's tooltip (botiverse/slock #17858
 * `bridgeSyncHeaderState.ts` / `feishuSyncHeaderState`): Feishu distinguishes each pause reason,
 * waiting, and stalled/quarantined, with separate manager vs member wording so members are not
 * pointed at Settings › IM Bridges they cannot open.
 */
@Serializable
enum class RaftBridgeSyncReason {
    FeishuManagerPaused,
    FeishuBotRemoved,
    FeishuDisbanded,
    FeishuExternal,
    FeishuReauthorize,
    FeishuOther,
    FeishuWaiting,
    FeishuStalled,
    /**
     * Raft messages held for Slack (`bridge.outbound.status == "waiting"`), with why (web
     * `slackPairWaitingReasonId`, botiverse/slock #12616): the hold's `reason`, or
     * [SlackWaitingConfirming] whenever it carries a `detail` (Raft can't confirm yet that an
     * earlier message reached Slack). [SlackWaiting] is a reason the app does not know.
     */
    SlackWaiting,
    SlackWaitingConnection,
    SlackWaitingCredentials,
    SlackWaitingConfiguration,
    SlackWaitingInviteApp,
    SlackWaitingReauthorize,
    SlackWaitingUnarchive,
    SlackWaitingCheckChannel,
    SlackWaitingConfirming,
}

/**
 * Who is reading a bridged channel's sync tooltip (web `bridgeSyncHeaderState` `audience`,
 * botiverse/slock #17858): [Manager] (server owners and admins) sees Settings › IM Bridges
 * guidance; [Member] is told to ask a server owner or admin.
 */
enum class RaftBridgeSyncAudience { Manager, Member }

@Serializable
data class ConversationSummary(
    val threadId: ThreadId,
    val channelId: ChannelId? = null,
    val channelType: String? = null,
    val thread: ThreadConversation? = null,
    val kind: ConversationKind,
    val name: String,
    val subtitle: String? = null,
    val directMessagePeerType: String? = null,
    val directMessagePeerAvatarWireValue: String? = null,
    val unreadCount: Int = 0,
    val unreadCountKnown: Boolean = false,
    val mentionCount: Int = 0,
    val mentionCountKnown: Boolean = false,
    val lastMessageId: MessageId? = null,
    val lastMessageSeq: Long? = null,
    val firstUnreadMessageId: MessageId? = null,
    val readStateMaxReadSeq: Long? = null,
    val lastMessagePreview: String? = null,
    val lastMessageAt: String? = null,
    val lastMessageSenderName: String? = null,
    val presenceMemberId: MemberId? = null,
    val hasDraft: Boolean = false,
    val hasDraftKnown: Boolean = false,
    val joined: Boolean = true,
    val archived: Boolean = false,
    val memberCount: Int? = null,
    val jointChannelId: String? = null,
    val jointRole: String? = null,
    val jointPeerServerId: ServerId? = null,
    val jointPeerServerName: String? = null,
    val jointPeerServerSlug: String? = null,
    val jointPeerStatus: String? = null,
    /** Connected servers of a joint channel (`jointServers[]`, slock #15809) with each server's logo. */
    val jointServers: List<MemberServerRef> = emptyList(),
    /** Server ids from `jointServers[]` whose `status == "active"` (slock #17716 peer-view card carrier check). */
    val activeJointServerIds: Set<String> = emptySet(),
    val jointBillingLocked: Boolean? = null,
    val jointOverLimitGraceEndsAt: String? = null,
    val externalFreezeAt: String? = null,
    val bridgeProvider: String? = null,
    /** A bridged channel's stopped sync (see [RaftBridgeSyncProblem]); null while it syncs. */
    @SerialName("slackSyncProblem")
    val bridgeSyncProblem: RaftBridgeSyncProblem? = null,
    /** Provider-specific tooltip reason for [bridgeSyncProblem] (see [RaftBridgeSyncReason]). */
    val bridgeSyncReason: RaftBridgeSyncReason? = null,
    /**
     * Channel row `guestVisible` (see [build.raft.app.data.HomeChannelWireDto.guestVisible]).
     * Only meaningful for `type == "channel"`; never true for DMs / threads.
     */
    val guestVisible: Boolean = false,
    /** Channel row `hasExternalRelation` (see [build.raft.app.data.HomeChannelWireDto.hasExternalRelation]). */
    val hasExternalRelation: Boolean = false,
    /** Whether this channel or DM has a pinned announcement (slock #17116, height reservation before load). */
    val hasAnnouncement: Boolean = false,
    val activityNotificationPreference: ChannelActivityNotificationPreference = ChannelActivityNotificationPreference.Unsupported,
    val permissions: ConversationPermissions = ConversationPermissions(),
    /**
     * Server-resolved channel-level capabilities for the current receiver
     * (web `channelCapabilities` on the channel record). `null` when the wire
     * payload never carried the object — consumers must treat that as "unknown"
     * and hide capability-gated affordances rather than assume permission.
     */
    val channelCapabilities: ChannelCapabilities? = null,
    /**
     * Agent Lounge v0: the agent this channel is the Lounge of (web `Channel.loungeAgentId`).
     * Null: not a Lounge. A Lounge is a plain channel on the wire, kept out of every channel list.
     */
    val loungeAgentId: String? = null,
    /**
     * Whether [joined] / write permissions on this summary were attested by an authoritative
     * membership source. False for synthetic `type = "thread"` channel details (which have no
     * `channel_humans` rows on the server) and for task conversations whose parent channel detail
     * could not be fetched: callers must preserve any already-known membership or stay fail-closed
     * without showing a "Join channel" prompt (web tri-state `parentJoined === undefined`).
     */
    val membershipKnown: Boolean = true
) {
    val activityMuted: Boolean
        get() = activityNotificationPreference.activityMuted
    val muteFromSeq: Long?
        get() = activityNotificationPreference.muteFromSeq
    val activityMuteSupported: Boolean
        get() = activityNotificationPreference.activityMuteSupported
}

@Serializable
data class ConversationPermissions(
    val canRead: Boolean = true,
    val canSend: Boolean = true,
    val canAttach: Boolean = true,
    val canCreateTask: Boolean = true
)

/**
 * Channel-scoped capabilities resolved server-side for the current member
 * (web parity: `channelCapabilities` consumed by `canUseChannelMemberAction` in
 * ChannelMembers.tsx). Unlike [ConversationPermissions], every field is
 * nullable: `null` means the server did not resolve it, which gates the
 * affordance OFF — the members page only shows add/remove when the value is
 * explicitly `true`.
 */
@Serializable
data class ChannelCapabilities(
    val addChannelMembers: Boolean? = null,
    val removeChannelMembers: Boolean? = null,
    val changeChannelMemberRoles: Boolean? = null,
    /** Channel settings (web EditChannelDialog `effectiveCapabilities`): rename / describe. */
    val editChannelMetadata: Boolean? = null,
    val archiveChannels: Boolean? = null,
    val deleteChannels: Boolean? = null,
    val changeChannelVisibility: Boolean? = null,
    val federateChannels: Boolean? = null,
    /** Server owners and admins only (web `EditChannelDialog` `showVisitorVisible`, slock #13860). */
    val manageVisitorAccess: Boolean? = null,
)

/**
 * The viewer's own authority on one channel: what the server says this person may do there
 * (web `ChannelAuthority` in `packages/web/src/store/channelAuthorityStore.ts`, slock #17055).
 * It is per viewer, so it lives in [build.raft.app.data.SharedChannelAuthorityStore] and is
 * written only by per-viewer HTTP answers (`GET /api/channels`, `GET /api/channels/:id`,
 * `POST /api/channels`). Broadcast `channel:updated` rows carry none of it and can neither set
 * nor erase it.
 */
@Serializable
data class ChannelViewerAuthority(
    val role: String? = null,
    val adminBasis: String? = null,
    val capabilities: ChannelCapabilities,
    /**
     * The viewer's membership row's `authority_revision`; `null` when there is no membership row.
     * Only orders role changes within one membership row (it restarts at 1 after leave + re-join),
     * so HTTP answers are ordered by request start `observedSeq`, never by [revision].
     */
    val revision: Long? = null,
)

/**
 * What readers see for the viewer's authority on a channel (web `ChannelAuthorityView`,
 * slock #17055): [Loading] until a per-viewer answer has said (entries it gates stay hidden —
 * fail closed, never falling back to the viewer's own-server role/capabilities).
 */
sealed interface ChannelViewerAuthorityView {
    data object Loading : ChannelViewerAuthorityView
    data class Known(val authority: ChannelViewerAuthority) : ChannelViewerAuthorityView
}

/** What the server said yes and no to; empty (all null / denied) while [ChannelViewerAuthorityView.Loading]. */
fun ChannelViewerAuthorityView.knownCapabilities(): ChannelCapabilities =
    (this as? ChannelViewerAuthorityView.Known)?.authority?.capabilities ?: ChannelCapabilities()

/** Whether the server explicitly allowed [capability]; `false` while [ChannelViewerAuthorityView.Loading]. */
fun ChannelViewerAuthorityView.allows(capability: (ChannelCapabilities) -> Boolean?): Boolean =
    (this as? ChannelViewerAuthorityView.Known)?.let { capability(it.authority.capabilities) == true } == true

/**
 * Any of web `CHANNEL_MANAGE_ENTRY_CAPABILITIES` lets the viewer manage the channel; `false` while
 * [ChannelViewerAuthorityView.Loading].
 */
fun ChannelViewerAuthorityView.canManageChannel(): Boolean {
    val caps = (this as? ChannelViewerAuthorityView.Known)?.authority?.capabilities ?: return false
    return caps.editChannelMetadata == true ||
        caps.changeChannelVisibility == true ||
        caps.archiveChannels == true ||
        caps.deleteChannels == true ||
        caps.addChannelMembers == true ||
        caps.removeChannelMembers == true ||
        caps.changeChannelMemberRoles == true ||
        caps.federateChannels == true
}

// Member Models
@Serializable
enum class MemberKind {
    Human,
    Agent,
    System,
    /** Slack-bridge / provider external projection: never a Raft member, never
     *  in member-detail or roster flows; surfaces read [Message.externalAuthor]. */
    External,
}

/**
 * RFC 077: the personal assistant that sent a message for its owner (the
 * message's `senderType=user` sender). Projection of the server's
 * `DelegatedByLabel` the same way web `delegatedMessage.ts` `readDelegatedBy`
 * reads it: [name] is the display name, falling back to the handle; a label with
 * no name left reads as [deleted] so "sent by" never goes blank.
 */
@Serializable
data class MessageDelegatedBy(
    /** The assistant's agent id; also the grouping key ([delegatedGroupKey]). */
    val id: String,
    val name: String,
    val avatarUrl: String? = null,
    /** The assistant has been deleted: "sent by a deleted assistant". */
    val deleted: Boolean = false,
)

/** Web `delegatedGroupKey`: a delegated message never continues its sender's own run. */
fun MessageDelegatedBy?.delegatedGroupKey(): String = this?.id.orEmpty()

/**
 * Immutable, human-facing attribution frozen on a `senderType=external_projection`
 * message (Web parity: `ExternalMessageAuthorProjection` in
 * `packages/shared/src/externalProjection.ts`). It is display/search data only —
 * never a Raft principal, member, task assignee, or mention handle.
 */
@Serializable
data class ExternalMessageAuthor(
    val displayName: String,
    val provider: String,
    val actorKind: String,
    val avatarUrl: String? = null,
    val avatarDigest: String? = null,
    val projectionId: String? = null,
    val externalActorId: String? = null,
    val externalConversationId: String? = null,
    val externalMessageId: String? = null,
    val workspaceId: String? = null,
    val installId: String? = null,
    val appRegistrationId: String? = null,
    val actorProjectionRevision: Long? = null,
    /** The external workspace's name ("Acme" for a Slack workspace); the identity card's "From …". */
    val workspaceName: String? = null,
    /**
     * The wire carried no display name (no `externalAuthor.displayName`, no `senderName`):
     * [displayName] is an English stand-in, and every surface that shows the sender name shows
     * the localized "External user" instead (`shownAuthorName()` / `localizedAuthorName()`).
     */
    val displayNameIsFallback: Boolean = false,
)

/** Provider subtitle label, web parity (`formatExternalProviderLabel`, slock #17777): Slack and
 *  Feishu localized, other providers pass through verbatim, blank is null ([externalProviderLabel]). */
fun ExternalMessageAuthor.providerLabel(): String? = build.raft.app.externalProviderLabel(provider)

@Serializable
enum class Presence {
    Active,
    Away,
    Offline
}

/** Wire runtime id of external agents (parity with shared `EXTERNAL_AGENT_RUNTIME_ID`). */
const val ExternalAgentRuntimeId: String = "external"

/** Parity with shared `isExternalAgentRuntime`: exact match, no trimming or casing. */
fun isExternalAgentRuntime(runtime: String?): Boolean = runtime == ExternalAgentRuntimeId

/** Web keeps the projected boolean and the runtime sentinel as parallel sources. */
fun isExternalAgent(external: Boolean?, runtime: String?): Boolean =
    external == true || isExternalAgentRuntime(runtime)

@Serializable
enum class AgentStatus {
    Online,
    Working,
    Thinking,
    Idle,
    Disconnected,
    Offline,
    Error;

    val label: String
        get() = when (this) {
            Online -> "Online"
            Working -> "Working"
            Thinking -> "Thinking"
            Idle -> "Idle"
            Disconnected -> "Disconnected"
            Offline -> "Offline"
            Error -> "Error"
        }

    val presence: Presence
        get() = when (this) {
            Online, Working, Thinking -> Presence.Active
            Idle -> Presence.Away
            Disconnected, Offline, Error -> Presence.Offline
        }

    companion object {
        fun fromWireValue(value: String?): AgentStatus? =
            when (value?.trim()?.lowercase()?.replace('-', '_')) {
                "online", "active", "available", "connected" -> Online
                "working", "running", "running_extension", "busy", "compacting", "compacting_context" -> Working
                "thinking" -> Thinking
                "idle", "away" -> Idle
                "disconnected", "not_connected", "notconnected" -> Disconnected
                "offline", "inactive" -> Offline
                "error", "failed", "failure" -> Error
                else -> null
            }

        fun fromAgentActivityWireValue(value: String?): AgentStatus? =
            when (value?.trim()?.lowercase()?.replace('-', '_')) {
                "online" -> Online
                "thinking" -> Thinking
                "working" -> Working
                "error" -> Error
                "offline" -> Offline
                else -> null
            }
    }
}

// Avatar Models
@Serializable
sealed class AvatarReference {
    abstract val wireValue: String

    @Serializable
    data class Url(val url: String) : AvatarReference() {
        override val wireValue: String = url
    }

    @Serializable
    data class Pixel(val key: String) : AvatarReference() {
        override val wireValue: String = "pixel:$key"
    }

    @Serializable
    data class Random(val seed: String) : AvatarReference() {
        override val wireValue: String = "pixel:random:$seed"
    }

    /** The person's or agent's own uploaded avatar URL, not a render fallback. */
    val isConcrete: Boolean
        get() = this is Url

    companion object {
        fun fromWireValue(value: String?): AvatarReference? {
            val normalized = value?.trim()?.takeIf { it.isNotBlank() } ?: return null
            return when {
                normalized.startsWith("pixel:random:") ->
                    normalized
                        .removePrefix("pixel:random:")
                        .takeIf { it.isNotBlank() }
                        ?.let(::Random)
                normalized.startsWith("pixel:") ->
                    Pixel(normalized.removePrefix("pixel:").ifBlank { "robot" })
                normalized.startsWith("http://") || normalized.startsWith("https://") ->
                    normalized.takeUnless { it.isLegacyGravatarAvatarUrl() }?.let(::Url)
                normalized.isRelativeAppAvatarPath() -> Url(normalized)
                else -> null
            }
        }
    }
}

/** A server a person participates through in a channel (server `ChannelMemberServer`). */
@Serializable
data class MemberServerRef(
    val id: String,
    val name: String = "",
    val slug: String = "",
    /** The server's logo as the server sent it (`servers[].avatarUrl` or `jointServers[].serverAvatarUrl`); null when absent. */
    val avatarUrl: String? = null,
    /** That server's local name for a joint channel (`jointServers[].channelName`, slock #18644); null when absent. */
    val channelName: String? = null,
)

/**
 * A Guest's bound channel (slock shared `GuestChannelField.guestChannel`): set only for a Guest,
 * and only for a viewer who may read that channel, so a private channel's name never leaks.
 */
@Serializable
data class MemberGuestChannelRef(
    val id: String,
    val name: String = "",
)

@Serializable
data class MemberProfile(
    val id: MemberId,
    val displayName: String,
    val handle: String,
    val kind: MemberKind,
    val description: String? = null,
    val roleDescription: String? = null,
    val serverRole: String? = null,
    val email: String? = null,
    val gravatarHash: String? = null,
    /**
     * The person's one avatar (uploaded image URL or pixel face). There is deliberately no second
     * `avatarUrl` field: a URL-only copy was null for pixel avatars, and screens reading it drew
     * initials. Render through [avatarWireValueForRenderedAvatar] / `RaftMemberAvatar`.
     */
    val avatar: AvatarReference? = null,
    val avatarLabel: String = displayName.toRaftAvatarLabel(),
    val presence: Presence = Presence.Offline,
    val agentStatus: AgentStatus? = null,
    /**
     * The agent row's raw lifecycle `status` (`active` / `inactive` / `stopped` ...), trimmed and
     * lowercased; null on humans and identity seeds. [agentStatus] deliberately reads `active` as
     * unknown (it is lifecycle, not liveness), and the roster presence projection never turns it
     * into a presence fact (it only logs it in its `skipped=` samples). Its one display use is
     * the "Likely online" fallback (artin, #triage:#97; web botiverse/slock #11642): when the
     * member status read finds no presence fact at all for a managed agent and this is `active`,
     * it shows a green "Likely online" guess that any real fact replaces
     * (`likelyOnlineMemberStatusOrNull` in SharedServerMembersStore).
     */
    val agentLifecycleStatus: String? = null,
    /**
     * The agent list's `blockedReason` (`GET /agents` and its incremental-sync rows; never
     * `GET /agents/:id`): why the server runs this agent nowhere, raw. Only
     * `computer_access_revoked` changes what the app shows ([build.raft.app.data.agentBlockedState]);
     * any other value keeps the agent's ordinary state, as the web does for one it doesn't know.
     */
    val agentBlockedReason: String? = null,
    /**
     * `GET /agents` `lastRuntimeError.spawnFailureReason` (slock #15273/#15282/#17124): kept
     * failed-start reason (e.g. `runtime_login_required`, `model_unsupported`), cleared by the
     * server on the next successful start.
     */
    val lastRuntimeErrorSpawnFailureReason: String? = null,
    /**
     * `GET /agents` `lastRuntimeError.message` (slock #17124): fallback detail for a stored
     * non-retryable failed start before live activity has loaded.
     */
    val lastRuntimeErrorMessage: String? = null,
    /**
     * `GET /agents` server-composed `readiness` (botiverse/slock `f43f9245` `routes/agents.ts` /
     * `packages/shared/src/readiness.ts`), already trimmed per viewer. Carries holding states such
     * as `quota_exhausted`, `rate_limited`, `verification_required`, `computer_restarting`, etc.
     * Cleared by `withoutVolatileStatus()` so disk caches never flash stale holds on cold start.
     */
    val agentReadiness: AgentReadiness? = null,
    /**
     * The daemon holds this agent's deliveries (`GET /agents` `deliveryHold`, botiverse/slock #16333):
     * credential invalid or provider limit. Cleared by `withoutVolatileStatus()` / durable caches so
     * disk caches never flash stale holds on cold start.
     */
    val agentDeliveryHold: AgentDeliveryHold? = null,
    /**
     * Running Workers count on this agent's current Computer (`GET /agents`, `GET /channels/:id/members`
     * `runningWorkers`, botiverse/slock #16819; joint-channel peer is 1 or absent). Positive whole
     * count only; cleared by `withoutVolatileStatus()` / durable caches so disk caches never flash
     * stale busy state on cold start.
     */
    val agentRunningWorkers: Int? = null,
    /**
     * Live session service tier reported by the daemon (`GET /agents`, `GET /channels/:id/members`
     * `serviceTier`, botiverse/slock #16868, e.g. `default`, `priority`, `fast`, `flex`). Cleared
     * by `withoutVolatileStatus()` / durable caches so disk caches never flash stale live tiers.
     */
    val agentServiceTier: String? = null,
    /**
     * Live session applied reasoning effort reported by the daemon (`GET /agents`,
     * `GET /channels/:id/members` `appliedReasoningEffort`, botiverse/slock #18001, e.g. `medium`,
     * `high`). Cleared by `withoutVolatileStatus()` / durable caches so disk caches never flash
     * stale live effort values.
     */
    val agentAppliedReasoningEffort: String? = null,
    /** `GET /agents` `liveWait` of this answer (botiverse/slock #19834), for the presence registry only; never persisted. */
    @Transient
    val agentLiveWait: AgentLiveWaitReadBack = AgentLiveWaitReadBack(),
    /**
     * `GET /agents` / `GET /agents/:id` `moving: true` (botiverse/slock #19915/#19917): whether
     * this agent is currently moving to another Computer or to the cloud (only sent to viewers who
     * may read its move). Updated in place by realtime `agent:migration-updated`; cleared by
     * `withoutVolatileStatus()` so durable caches never flash a stale Moving state.
     */
    val agentMoving: Boolean = false,
    /**
     * External agents (runtime `external`) have no managed liveness. Web keeps
     * `agent.external === true || runtime === "external"` as parallel sources
     * (agentStore.ts resolveAgentDisplayState); producers fold both via
     * [isExternalAgent] so a payload missing one key cannot silently demote the
     * agent to a managed one.
     *
     * Defaulted on purpose — boundary (task #1119): every producer whose wire
     * payload carries `external`/`runtime` sets it explicitly
     * (MemberAgentParser agent mappers, [AgentProfile.toMemberProfile],
     * MembersPage static conversions, Settings JSON profiles). The remaining
     * constructors are identity seeds (message authors, DM peers, task
     * assignees, auth session user, visual fixtures) whose payloads carry
     * neither key; they are never a status source — the status dot reads the
     * roster/detail profile through SharedServerMembersStore, where the flag
     * is required downstream ([build.raft.app.data.SharedServerMemberStatus]).
     */
    val isExternal: Boolean = false,
    /**
     * Agent model id (e.g. `claude-sonnet-4-6`). Mirrors Web `agent.model`.
     * Resolved at render time via the members store (Web `store.agents`
     * lookup by `senderId`); paired with [roleDescription] (which carries
     * the runtime) to produce `getModelLabel(runtime, model)`.
     * `null` on humans, system senders, and identity seeds whose payloads
     * never carried a model — the header label stays absent, never a raw id.
     */
    val model: String? = null,
    /**
     * The agent's runtime and reasoning effort as its profile reads them, from `GET /agents` and its
     * sync rows ([build.raft.app.data.hydrateAgentReasoningSetting]): what the Members list's
     * Reasoning shows (botiverse/slock #15691). Null when the payload carried no agent row (humans,
     * identity seeds); the list then shows none.
     */
    val agentReasoning: AgentReasoningSetting? = null,
    val joinedAt: String? = null,
    val membershipStatus: String? = null,
    val agentDeletedAt: String? = null,
    /**
     * `GET /api/servers/:id/agents` `computerHidden` (slock #20326): true when the agent runs on a
     * limited Computer this viewer may not see (`machineId` is null). Never read as "no computer".
     */
    val agentComputerHidden: Boolean = false,
    /**
     * External agents only: `lastSeenAt` from `GET /agents` — when the agent's
     * credential was last used (ISO-8601). Presence is derived from it:
     * online while `now - lastSeenAt < 120s` (web `EXTERNAL_AGENT_ONLINE_WINDOW_MS`),
     * otherwise "Last active {time}". Realtime `agent:seen` updates it.
     */
    val lastSeenAt: String? = null,
    /**
     * A personal assistant paused by a server owner or admin: `assistantPausedAt` (ISO-8601) from
     * `GET /agents` / `GET /agents/:id`; null while it runs. `agent:updated` refreshes the roster.
     */
    val assistantPausedAt: String? = null,
    /**
     * Who paused it (`assistantPausedBy.name`), for the viewers the server tells; null otherwise.
     * The owner's paused notice names them (web `useAssistantPausedLine`).
     */
    val assistantPausedByName: String? = null,
    /**
     * A personal assistant's owner (`assistantOwnerUserId` on `GET /agents`); null for every other
     * agent and on payloads without it. The message author row shows no model for one (web
     * MessageItem `isPersonalAssistantSender`).
     */
    val assistantOwnerUserId: String? = null,
    /** Raftbench service agent (`raftbenchService` on `GET /agents`): not a chat/send-prompt recipient. */
    val raftbenchService: Boolean = false,
    /**
     * App-managed bot (botiverse/slock `agents.managed_by_app_install_id`, sent as
     * `managedByAppInstallId` on `GET /agents` and `GET /agents/:id` for non-guests). Web hides
     * the read_receipts_v0 mention badge for these (`MentionLink.tsx` `isManagedBot`).
     */
    val managedByAppInstallId: String? = null,
    /**
     * The person who created this agent (`creatorId` on `GET /agents` when `creatorType` is
     * `user`); null for an agent made by an agent and on payloads without it. The Members page's
     * row menu reads it for the creator's rights (web `canViewAgentPrivateSurfaces`).
     */
    val agentCreatorUserId: String? = null,
    /** Normalized creator kind (`"human"` or `"agent"`) from `GET /agents` `creator.type` / `creatorType`; null when absent. */
    val agentCreatorType: String? = null,
    /** Creator entity id (`creator.id` or `creatorId` on `GET /agents`); null when absent. */
    val agentCreatorId: String? = null,
    /** Creator display name (`creator.displayName ?: creator.name` from `GET /agents` `creator` summary); null when the server sent no summary. */
    val agentCreatorName: String? = null,
    /**
     * App Bots only: the owning App's row id (`managedByApp.clientId`, which is `oauth_clients.id`,
     * NOT public `client_id`; botiverse/slock #14286). Used for `?installed_app=` links.
     */
    val managedByAppClientId: String? = null,
    /**
     * App Bots only: the owning App's name (`managedByApp.name` on `GET /agents` and
     * `GET /agents/:id`, botiverse/slock #11273). Web `AppBadge` reads it for "App · <App>".
     */
    val managedByAppName: String? = null,
    /** App Bots only: the owning App's logo URL (`managedByApp.logoUrl`, botiverse/slock #14286). */
    val managedByAppLogoUrl: String? = null,
    /** App Bots only: the app-published status line (`managedByApp.botStatusText`). */
    val managedByAppBotStatusText: String? = null,
    /**
     * Bounded public profile projection marker (`profileProjection`, e.g. `"channel_summary"` on
     * server `routes/agents.ts`); null for full profiles.
     */
    val profileProjection: String? = null,
    /**
     * App Bots only: `inMemberLists` from the agent directory (botiverse/slock #11295). `false`
     * while the Bot is removed from this server: member lists leave it out and its DM is
     * read-only. `null` for ordinary agents (the server omits the key).
     */
    val inMemberLists: Boolean? = null,
    val createdAgents: List<AgentProfile> = emptyList(),
    val permissionBadges: List<String> = emptyList(),
    val serverId: ServerId? = null,
    val serverName: String? = null,
    val serverSlug: String? = null,
    /**
     * The servers the person is from in a channel, as the server answers them, an empty list
     * included (the channel lists them through no server): a human profile read from a channel
     * (`GET /servers/:id/members/:memberId/profile?channelId=`) or a joint channel roster row
     * (`GET /channels/:id/members` humans). Null otherwise (or an older server); then the single
     * [serverId] / [serverName] / [serverSlug] stand. Read through [build.raft.app.data.memberOrigin].
     */
    val servers: List<MemberServerRef>? = null,
    /**
     * The channel a Guest belongs to (`guestChannel` on `GET /servers/:id/members` rows and the
     * member profile), shown as "Guest in #x" in the profile's Info. Null for anyone else, or a
     * channel the viewer may not read.
     */
    val guestChannel: MemberGuestChannelRef? = null,
    /**
     * Joint channel roster rows only (`GET /channels/:id/members`, slock `getChannelMembers`):
     * the server's own answer to "is this one of the viewed server's members". Authoritative over
     * [serverId], which on computed joint rows is only the person's first source. Null elsewhere
     * and on older servers.
     */
    val inViewerServer: Boolean? = null,
    /**
     * Joint channel roster rows only (`buildChannelMembersView` `canRemoveFromChannel`, sent when
     * the viewer has joint authority): whether the viewer may remove this member. Null elsewhere;
     * then only the viewed server's own members are removable. Never stored offline.
     */
    val canRemoveFromChannel: Boolean? = null,
    /**
     * Channel-membership projection (web `channel_members` join row fields on
     * `useChannelMembers` results): the role the member effectively has inside
     * THIS channel after admin-basis resolution. Only populated by channel
     * member snapshots — server-roster producers leave it null.
     */
    val effectiveChannelRole: String? = null,
    /** Raw `channel_role` the member holds in this channel, before effective-role resolution. */
    val channelRole: String? = null,
    /** Why a channel admin is an admin (`server_role` | `channel_role` | `both`); display-only. */
    val channelAdminBasis: String? = null,
    /**
     * Server-resolved "may the current member change THIS member's channel
     * role" (web `canChangeChannelRole`). Drives the flag-gated role-action UI;
     * kept as data so the gate can be enabled without another wire change.
     */
    val canChangeChannelRole: Boolean? = null,
    /**
     * Only on the answer of an agent profile update (`PATCH /agents/:id` `configApply`): how the
     * server applies a runtime config change. Never stored or cached (web #13372 keeps it off the
     * agent too): stores drop it with [withoutConfigApply].
     */
    @Transient
    val configApply: build.raft.app.data.AgentConfigApply? = null,
    /**
     * Only on the answer of an agent profile update (`PATCH /agents/:id` `configApplyNewSession`,
     * botiverse/slock #15669): whether the server decided the saved change starts a new session.
     * Never stored or cached; stores drop it with [withoutConfigApply].
     */
    @Transient
    val configApplyNewSession: Boolean? = null,
    /**
     * Only on the answer of an agent profile update (`PATCH /agents/:id` `warnings`, botiverse/slock
     * #15236): links in a new description some of its readers can't open; the save stands. For the
     * editor that saved; stores drop it with [withoutConfigApply], like [configApply].
     */
    @Transient
    val descriptionLinkWarnings: List<build.raft.app.data.DescriptionLinkWarning> = emptyList(),
) {
    /** This profile as stored: without the update answer's [configApply], [configApplyNewSession], and [descriptionLinkWarnings]. */
    fun withoutConfigApply(): MemberProfile =
        if (configApply == null && configApplyNewSession == null && descriptionLinkWarnings.isEmpty()) this
        else copy(configApply = null, configApplyNewSession = null, descriptionLinkWarnings = emptyList())
}

/**
 * An agent's runtime and reasoning effort as shared `hydrateRuntimeConfig` reads them (web
 * `hydrateRuntimeConfigForm`, which the profile and the Members list read through): built by
 * [build.raft.app.data.hydrateAgentReasoningSetting].
 */
@Serializable
data class AgentReasoningSetting(
    val runtime: String,
    /** The saved level, raw: a shared id (`xhigh`) or a runtime's own (Kimi Code's); null when none is set. */
    val reasoningEffort: String? = null,
)

/**
 * Slack-bridge (or future provider) participant projected into a channel's
 * member roster (web parity: `externalMembers` in ChannelMembers.tsx).
 * Display-only rows — never selectable, never removable, never a member-detail
 * target; [MemberKind.External] remains the message-attribution kind, this is
 * the roster-side sibling.
 */
@Serializable
data class ChannelExternalMemberProfile(
    val id: String,
    val provider: String? = null,
    val displayName: String,
    val handles: List<String> = emptyList(),
    val actorKind: String? = null,
    val avatarUrl: String? = null,
    val avatarLabel: String = displayName.toRaftAvatarLabel(),
    /** External-agent credential last use; Web considers this online for 120s. */
    val lastSeenAt: String? = null,
    /** The member's workspace (Slack) or tenant (Feishu) name (slock `getChannelExternalMembers` `workspaceName`). */
    val workspaceName: String? = null,
    /**
     * Whether the @ picker offers them (slock #17777 `mentionable`): another IM's non-human member
     * is sent `false`; absent offers them, as on the web (`member.mentionable !== false`).
     */
    val mentionable: Boolean? = null,
)

@Serializable
data class AgentProfile(
    val id: MemberId,
    val userId: String,
    val displayName: String,
    val handle: String,
    val description: String? = null,
    val roleDescription: String? = null,
    val avatar: AvatarReference? = null,
    val avatarLabel: String = displayName.toRaftAvatarLabel(),
    val presence: Presence = Presence.Offline,
    val agentStatus: AgentStatus? = null,
    val statusLabel: String? = null,
    val runtime: String? = null,
    val isExternal: Boolean = false,
    val model: String? = null,
    val reasoning: String? = null,
    val hasOnlineMachine: Boolean = false,
    val permissionBadges: List<String> = emptyList()
)

// Message Models

/**
 * Server-provided conversation identity attached to realtime `message:*`
 * events (server task #86, mobile task #425). Identity only, no display
 * state. Null on payloads from servers that pre-date the field; consumers
 * must keep the projection-wait path as fallback while those exist.
 */
@Serializable
data class MessageConversationContext(
    val channelKind: ConversationKind? = null,
    val parentMessageId: MessageId? = null,
    val parentChannelId: ChannelId? = null,
    val parentChannelKind: ConversationKind? = null,
    /** Task v2: the task a `channelType: "task"` conversation belongs to (slock `buildFrontendConversationContext`). */
    val taskId: TaskId? = null,
    /**
     * slock#19646: a reply under a private channel or a DM names the server it is on, as it reaches the person's
     * sockets on their other servers too. Absent: any other message, or an older server.
     */
    val serverId: ServerId? = null,
)

@Serializable
data class Message(
    val id: MessageId,
    val threadId: ThreadId,
    val channelId: ChannelId? = null,
    val threadChannelId: ChannelId? = null,
    val seq: Long? = null,
    val author: MemberProfile,
    val timestampLabel: String,
    val body: String,
    val messageType: MessageType = MessageType.Chat,
    val systemEventType: String? = null,
    val metadata: Map<String, String> = emptyMap(),
    val attachments: List<Attachment> = emptyList(),
    val deliveryState: MessageDeliveryState = MessageDeliveryState.Sent,
    val task: TaskSummary? = null,
    val replyCount: Int = 0,
    val unreadReplyCount: Int = 0,
    val firstUnreadReplyMessageId: MessageId? = null,
    val isThreadFollowed: Boolean = false,
    val isSaved: Boolean = false,
    val parentMessageId: MessageId? = null,
    val updatedAtLabel: String? = null,
    val reactions: List<MessageReaction>? = null,
    val senderMembershipStatus: String? = null,
    val commentRef: MessageCommentRef? = null,
    val forwardBundle: ForwardMessageBundle? = null,
    val conversationContext: MessageConversationContext? = null,
    /** Set when `author.kind == MemberKind.External` (senderType=external_projection). */
    val externalAuthor: ExternalMessageAuthor? = null,
    /** RFC 077: set when the sender's assistant sent this message for them (wire `delegatedBy`). */
    val delegatedBy: MessageDelegatedBy? = null,
    /**
     * RFC 077 PR 2b: set (ISO time) when the owner retracted this delegated message. The server
     * keeps the row and replaces `content` with a fixed placeholder (wire `deletedAt`).
     */
    val deletedAt: String? = null,
    /**
     * Message edit & delete (slock #17863, `message_edit_delete_v0`): who deleted it, `author` (the
     * sender, within the window) or `owner` (RFC 077); null on rows that predate the field.
     */
    val deletedBy: String? = null,
    /** When the author last edited the text (wire `editedAt`, ISO); null when never edited. */
    val editedAt: String? = null,
    /**
     * The body version (wire `bodyRevision`), 1 for the text as sent; null when the server didn't say,
     * which is the usual case: lists don't carry it, only a mutation's `message:updated` echo does.
     * Used only to keep a late older frame from winning; an edit reads it from `GET .../edit`.
     */
    val bodyRevision: Long? = null,
    /** The end of the author's edit / delete window by the server's clock (wire `mutableUntil`, ISO). */
    val mutableUntil: String? = null,
    /**
     * Delete for me (slock #18123): the server's placeholder for a thread root this viewer hid that
     * keeps its replies (`id`, `channelId`, `seq`, `createdAt`, `threadId`, `hiddenForMe: true`,
     * `content: ""`). Drawn as one muted line with no author, avatar, actions or Undo.
     */
    val hiddenForMe: Boolean = false,
    /** Server-authored Codex Realtime voice call UUID (`messages.voice_call_id`, `#wg-live:#80`). */
    val voiceCallId: String? = null,
    val randomId: String? = null,
    /** Canonical numeric creation time used for ordering; never derived from localized display text. */
    @Transient val createdAtEpochMillis: Long? = null,
    /** Wire `mentions` of `message:*` emits; empty when the payload carried none. */
    val mentions: List<MessageMention> = emptyList(),
    /**
     * IM-bridge external mention spans (`externalMentionSpans`, slock #17299 / #17989 / #17991):
     * exact UTF-16 `[start, end)` spans in [body] for Slack/Feishu members picked in the IM
     * (`external_projection` rows) or `@`-mentioned by a Raft human or agent in a bridged channel.
     * Absent on system rows and older servers; kept separate from [mentions].
     */
    val externalMentionSpans: List<ExternalMentionSpan> = emptyList(),
    /**
     * The message's quote replies the server verified for this viewer, by quote block index (wire
     * `resolvedQuotes`). Empty: a read that attaches them resolved none, so every quote block shows
     * as a plain blockquote. Null: this copy came from where they never are (a realtime event, the
     * sync log), so they are read on their own ([build.raft.app.data.SharedResolvedQuotesStore]).
     */
    val resolvedQuotes: Map<String, ResolvedInlineQuote>? = null,
    /**
     * Per-viewer status of quote blocks whose quoted message was deleted, hidden, edited out, or
     * cannot be shown (wire `quoteStatuses`, botiverse/slock #18101 / #18122). Empty: a read that
     * attaches them reported no non-normal statuses. Null: this copy came from where they never are
     * (a realtime broadcast, the sync log, an older cache).
     */
    val quoteStatuses: Map<String, QuoteBlockStatus>? = null,
    /**
     * Notifications noise cut step 1a (slock #16667 `messages.counts_unread`): false on
     * history-only / skip system notices that stay in history without counting as unread or
     * bumping badges (a personal mention of the viewer still lights `@`). Absent on older
     * servers and cached rows, which default to `true`.
     */
    val countsUnread: Boolean = true,
    /**
     * Notifications noise cut step 2c (raft-design #1440, slock #16828 `messages.quiet_for_people`):
     * true on task lifecycle lines that are not a person's activity (do not count, move, preview,
     * or revive a Done task row) unless they personally mention the person. Absent on older
     * servers and cached rows, which default to `false`.
     */
    val quietForPeople: Boolean = false,
    /** Server-authored system row subtype (`worker.ended`, etc.); null for chat or untyped system rows. */
    val systemSubtype: String? = null,
)

/**
 * A same-conversation quote in a message, as the server verified it for this viewer (botiverse/slock
 * `packages/shared/src/quoteReply.ts` `ResolvedInlineQuote`): which message it quotes, who wrote that
 * message and when. Attached on reads only, never in a realtime event.
 */
@Serializable
data class ResolvedInlineQuote(
    /** The quoted message's id: what a tap on the quote jumps to. */
    val messageId: String,
    /** Its 8-character short id, as the quote's `msg=` line names it. */
    val shortId: String = "",
    /** The quoted message's author, as the server names them for this viewer. */
    val authorName: String = "",
    /** The author's `type` as sent (`user`, `agent`, `external_projection`, `system`); display only. */
    val authorType: String = "",
    /** When the quoted message was sent (ISO-8601). */
    val createdAt: String = "",
    /** A passage of the message rather than its opening. */
    val isPartial: Boolean = false,
)

/**
 * Display status of a same-conversation quote block (botiverse/slock #18101 / #18122, `#proj-chat:#64`):
 * - [Deleted]: the quoted message was deleted (`"deleted"`) or hidden for this viewer (`"hidden"`).
 * - [Edited]: a passage quote whose quoted words were edited out of the target message (`"edited"`).
 * - [Unavailable]: this viewer cannot view the quoted message (`"unavailable"`).
 */
@Serializable
enum class QuoteBlockStatusKind {
    Deleted,
    Edited,
    Unavailable,
}

/**
 * One `quoteStatuses[index]` entry (botiverse/slock #18101 / #18122): the 0-based quote block
 * [index], the target [msgId] (short id or UUID as written in `msg=`), and its mapped [status].
 */
@Serializable
data class QuoteBlockStatus(
    val index: Int,
    val msgId: String,
    val status: QuoteBlockStatusKind,
)

/**
 * One Slack-bridged external member mention's exact location in [Message.body]
 * (botiverse/slock #17299 `ExternalMentionSpan`: `{ id, label, start, end }`).
 *
 * [id] is the external member's projection id (`external_actor_projections.id`).
 * [label] is the exact Markdown text stored in [Message.body] at UTF-16 code-unit
 * range `[start, end)` (`start` inclusive, `end` exclusive).
 */
@Serializable
data class ExternalMentionSpan(
    val id: String,
    val label: String,
    val start: Int,
    val end: Int,
)

/**
 * One `mentions[]` entry of a message payload (botiverse/slock `packages/web/src/store/messageStore.ts`
 * `MessageMention`: `{ type: "user" | "agent" | "external"; id; name; displayName? }`; server
 * `messageRealtimeProducerRegistry.ts` lists `mentions` among the `message:new` payload keys).
 */
@Serializable
data class MessageMention(
    val type: String,
    val id: String,
    val name: String = "",
)

/** Web `mentionsCurrentUser`: a `user` mention of the signed-in human. */
fun List<MessageMention>.mentionsUser(userId: String): Boolean =
    userId.isNotBlank() && any { it.type == "user" && it.id == userId }

@Serializable
data class ForwardMessageBundle(
    val id: String? = null,
    val title: String = "",
    val sourceTitle: String = "",
    val totalCount: Int? = null,
    val messages: List<ForwardMessageItem> = emptyList(),
    /**
     * The source the card may name (web ForwardedBundleCard `sourceLabel`): set only when the
     * first item's provenance is available and its target is a public, non-DM conversation.
     */
    val visibleSource: ForwardMessageSource? = null
)

@Serializable
data class ForwardMessageSource(
    val label: String,
    val thread: Boolean = false,
    /** A public task discussion source's title (slock #12620 `sourceTaskTitle`). */
    val taskTitle: String? = null,
    /** Where the source opens (web `canOpenSourceLabel`): the conversation and message, or null. */
    val channelId: String? = null,
    val messageId: String? = null
)

@Serializable
data class ForwardMessageItem(
    val id: String,
    val authorId: String,
    val authorName: String,
    val authorKind: String = "",
    val avatarLabel: String = "",
    val avatarWireValue: String? = null,
    val timestampLabel: String = "",
    val body: String = "",
    val attachmentCount: Int = 0,
    // Snapshot metadata (filename + mime) when the wire provides it; the web
    // ForwardedBundleCard renders these as per-file chips. Legacy payloads
    // carry only a count and leave this empty.
    val attachments: List<ForwardMessageAttachment> = emptyList(),
    // web `attachmentPolicy === "projected"`: the files were copied with the forward, so the
    // card may load them (images as a gallery) by their snapshot ids.
    val attachmentsProjected: Boolean = false
)

@Serializable
data class ForwardMessageAttachment(
    val filename: String = "",
    val mimeType: String? = null,
    val id: String? = null,
    val width: Int? = null,
    val height: Int? = null
)

@Serializable
data class MessageReaction(
    val emoji: String,
    val count: Int,
    val reactorIds: List<String> = emptyList(),
    val reactorNames: List<String> = emptyList()
)

@Serializable
enum class MessageType {
    Chat,
    System
}

@Serializable
enum class MessageDeliveryState {
    Sending,
    Sent,
    Failed
}

@Serializable
data class Attachment(
    val id: AttachmentId,
    val name: String,
    val mimeType: String,
    /** Compatibility-only display value for old snapshots/callers that do not carry [sizeBytes]. */
    val sizeLabel: String,
    /** Raw wire fact. Presentation layers format this value for display. */
    val sizeBytes: Long = 0L,
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val commentCount: Int = 0,
    val rasterPreviewUrl: String? = null,
    val hasThumbnail: Boolean? = null,
    /** Declared video encoding (`"client_compressed"` | `"original"` | unknown future values, #raft-architecture:#85). */
    val videoEncoding: String? = null,
)

@Serializable
data class MessageCommentRef(
    val attachmentId: AttachmentId,
    val filename: String,
    val hostMessageId: MessageId? = null,
    val hostSource: MessageCommentHostSource? = null,
    val anchorLabel: String? = null
)

@Serializable
data class MessageCommentHostSource(
    val type: String,
    val routeKind: String,
    val channelId: ChannelId,
    val parentMessageId: MessageId? = null,
    val threadChannelId: ChannelId? = null,
    val rootThreadChannelId: ChannelId? = null
)

// Task Models
/**
 * Task status. Wire values are slock `packages/shared` `TASK_STATUSES`
 * (`"backlog" | "todo" | "in_progress" | "in_review" | "done" | "closed"`, slock #12962);
 * entries run in board order (raft-ui `TASK_STATUS_IDS`: Backlog to Closed).
 *
 * [Backlog] ("not now", raft-design decision 0042) is task v2 only and not active work.
 * [Unknown] is never sent by the server today: it holds a status a newer server added that
 * this build does not know, so the task keeps showing (neutral, last) instead of dropping
 * out of every list. It is never written back and never offered as a choice.
 */
@Serializable
enum class TaskStatus {
    Backlog,
    Todo,
    InProgress,
    InReview,
    Done,
    Closed,
    Unknown;

    fun toWireValue(): String =
        when (this) {
            Backlog -> "backlog"
            Todo -> "todo"
            InProgress -> "in_progress"
            InReview -> "in_review"
            Done -> "done"
            Closed -> "closed"
            Unknown -> UNKNOWN_WIRE_VALUE
        }

    /** A status the server knows and the app may write or filter by ([Unknown] is not one). */
    val isKnown: Boolean
        get() = this != Unknown

    companion object {
        /** App-side token for [Unknown]; not a server status. */
        const val UNKNOWN_WIRE_VALUE = "unknown"

        /** Statuses the server knows, in board order (excludes [Unknown]). */
        val known: List<TaskStatus> = entries.filter { it.isKnown }

        /** Exact wire values only; null for anything else (see [fromWireValueOrUnknown]). */
        fun fromWireValue(value: String?): TaskStatus? =
            when (value?.trim()?.lowercase()) {
                "backlog" -> Backlog
                "todo" -> Todo
                "in_progress" -> InProgress
                "in_review" -> InReview
                "done" -> Done
                "closed" -> Closed
                else -> null
            }

        /**
         * A present status string the app does not know (a status added on the server after
         * this build) reads as [Unknown], so the task stays visible; a missing or blank one is
         * still null.
         */
        fun fromWireValueOrUnknown(value: String?): TaskStatus? =
            fromWireValue(value) ?: value?.takeIf { it.isNotBlank() }?.let { Unknown }
    }
}

@Serializable
data class TaskSummary(
    val id: TaskId,
    val title: String,
    val status: TaskStatus,
    val taskNumber: Int? = null,
    val messageId: MessageId? = null,
    val parentMessageId: MessageId? = null,
    val channelId: ChannelId? = null,
    val threadId: ThreadId? = null,
    val isThreadTask: Boolean = false,
    val assignee: MemberProfile? = null,
    /** Task creator (sender of the original task message). Mirrors React `createdBy*`
     *  fields so the Tasks panel can show a Creator filter chip. Nullable for
     *  backward-compat with cached snapshots that pre-date this field. */
    val creator: MemberProfile? = null,
    val channelName: String? = null,
    val updatedAtLabel: String,
    val canClaim: Boolean = true,
    val description: String? = null,
    /** Monotonic revision of the canonical task fact. Projection-local channel fields are not part of it. */
    val revision: Long? = null,
    /**
     * Projection-local authority from the server (e.g. "historical_joint_task" for a pre-conversion
     * task seen from a joint participant). Non-null means read-only: no claim, status or assignee
     * changes, matching web's authorizeTaskAction / canChangeTaskStatus.
     */
    val readOnlyReason: String? = null,
    /** Raw wire kind of the task's channel (`channel` / `private` / `dm` / `joint`). */
    val channelType: String? = null,
    /** Task v2: the pre-v2 host message (its thread is the earlier discussion); null for a v2 task. */
    val hostMessageId: MessageId? = null,
    /**
     * Task v2: the message the task hangs under (slock `taskService.ts` `sourceMessageId`: the
     * message it was created from, or a pre-v2 task's host message). Null: none (a channel-only
     * task, or [sourceMessageReported] false: an older server or frame).
     */
    val sourceMessageId: MessageId? = null,
    /**
     * The DTO carried `sourceMessageId` (even as null). Web reads an explicit null as "hangs under no
     * message" and only a missing field as "fall back to the host message".
     */
    val sourceMessageReported: Boolean = false,
    /**
     * Task v2 (slock `taskService.ts` `sourceRecorded`): whether the server recorded a source
     * message for this task. Non-null `false` renders "Not recorded" on the Source row instead of
     * hiding it; `null` keeps legacy omission semantics for older servers / cached rows.
     */
    val sourceRecorded: Boolean? = null,
    /** Task v2: the task's CANONICAL conversation channel (`channels.type = 'task'`), when it exists. */
    val conversationChannelId: ChannelId? = null,
    /** Task v2: the discussion is the task's own conversation (exists, or is created on first use). */
    val conversationAnchored: Boolean = false,
    /**
     * Task v2: number of messages in the task's own conversation. `null` = omitted/unknown
     * (`GET /api/tasks/channel/:id` and `sync/changes` task rows since slock#19439); `0` =
     * explicitly zero. Kept nullable so channel refreshes preserve already-known counts.
     */
    val conversationReplyCount: Int? = null,
    /** A pre-message orphan task: neither a host message nor a conversation. */
    val isLegacy: Boolean = false,
    /**
     * Task v2: whether the reader follows the task's conversation as seen through this surface
     * (slock `routes/tasks.ts` `withConversationFollowed`, joint: the local projection). Only the
     * per-reader task lists carry it; `task:*` realtime frames do not, so null = unknown.
     */
    val conversationFollowed: Boolean? = null,
    /** The task DTO's `createdAt` (ISO), as the server sent it; null from a source without it. */
    val createdAt: String? = null,
    /**
     * The task DTO's `claimedAt` (ISO), set whenever the task is claimed or assigned; null when
     * unassigned or from a source without it. Changes on a fresh assignment even to the same user.
     */
    val claimedAt: String? = null,
    /**
     * False for a `detail=summary` row that has a description it did not send (`hasDescription`
     * without `description`): [description] null does not mean "none" there, so the head must not
     * offer to add one over it (web TaskModalHead `descriptionLoaded`).
     */
    val descriptionLoaded: Boolean = true,
    /**
     * False for a `detail=summary` row from `GET /api/tasks/server?detail=summary` (slock
     * `toServerTaskSummary`), which omits `conversationChannelId`, `conversationAnchored`, and
     * `hostMessageId` (web `isSummaryOnlyTask`). A null [conversationChannelId] on such a row does
     * not mean the task has no discussion yet — fetch the full row via
     * `GET /api/tasks/channel/:channelId/number/:taskNumber` before treating it as pending.
     */
    val conversationDetailsLoaded: Boolean = true,
    /**
     * When the task last moved (slock `activityAt`: lastActivityAt ?? updatedAt), what the Tasks
     * page's `sort=activity` orders by; null from a source without it.
     */
    val activityAt: String? = null,
    /**
     * Who sent the task v2 source message (slock `ServerTaskSummary.sourceSenderType` /
     * `sourceSenderId`: `user` / `agent` / `external_projection`, null for none or a deleted one),
     * what the Tasks page's `from_my_message` relation reads. Only `detail=summary` rows carry it:
     * [sourceSenderReported] false means unknown (a socket frame, a full row).
     */
    val sourceSenderType: String? = null,
    val sourceSenderId: String? = null,
    val sourceSenderReported: Boolean = false,
    /**
     * When the task was done (slock `completedAt`, ISO; set only while it is done), what the Tasks
     * page's `completed_since` bound reads; null from a source without it.
     */
    val completedAt: String? = null,
    /**
     * The reader's unread in the task's conversation (slock #17919 `conversationUnreadCount`, board
     * pages only): set while the reader follows it, 0 = read; null = not followed, or not known.
     * Lowered to 0 here when the reader reads the conversation.
     */
    val conversationUnreadCount: Int? = null,
    /**
     * A board page sent this row, so [conversationUnreadCount] null means "not followed". Other
     * sources (a socket frame, a channel list, a write's answer) never carry the field: false.
     */
    val conversationUnreadReported: Boolean = false,
    /**
     * Task dependencies (`botiverse/slock` #19962 / #19969): tasks of this board that this task
     * starts after. Empty when none or omitted by an older server.
     */
    val after: List<TaskAfterRef> = emptyList(),
    /**
     * Tasks of this board that start after this task: present on single-task reads and live
     * `task:updated` frames; `null` on list rows (which carry [beforeCount]) or older servers.
     */
    val before: List<TaskAfterRef>? = null,
    /** Count of tasks starting after this task, as list rows and detail reads report it. */
    val beforeCount: Int? = null,
    /** True when the source explicitly reported `after` (even as empty), false when omitted. */
    val afterReported: Boolean = false,
    /** True when the source explicitly reported `before` (even as empty), false when omitted. */
    val beforeReported: Boolean = false,
)

/**
 * A task as a dependency names it (`botiverse/slock` `packages/shared/src/taskAfter.ts`
 * `TaskAfterRef`): its number on the same board, title, status, and optional holder handle.
 */
@Serializable
data class TaskAfterRef(
    val taskNumber: Int,
    val title: String,
    val status: TaskStatus,
    val claimedByName: String? = null,
)

/**
 * The pink unread pixel by the task's reply count (web TaskChipList `ReplyCount`): something new
 * in a task conversation the reader follows. Unfollowed here since the page read: none.
 */
val TaskSummary.showsConversationUnread: Boolean
    get() = conversationFollowed != false && (conversationUnreadCount ?: 0) > 0

// Inbox Models
@Serializable
enum class InboxItemKind {
    Channel,
    DirectMessage,
    Thread,
    MentionAction,
    System,
    /**
     * A first-party object's row (slock `activityObjectsContract.ts` `ObjectInboxItem`, Artifacts):
     * [build.raft.app.data.InboxItem.activityObject] carries it; its `channelId` names no conversation.
     */
    Object
}

// Realtime Event Models
@Serializable
sealed interface RealtimeEvent

@Serializable
data class MessageNew(
    val message: Message,
    // In-process carry (sync-core messages): the raw-wire canonical decode produced ONCE by the
    // projection gateway (MessageShadowObserver), threaded to the SharedRealtimeDomainEventOwner
    // shadow fold+persist lane so it is not re-decoded there. @Transient — never serialized (not part of the
    // wire/cache shape), so a deserialized event carries null and the shadow lane simply skips it (fail-open).
    @Transient val decodedCanonical: CanonicalMessageCarry? = null,
    /**
     * The persisted row's provenance columns when the frame carries them (rich `message:new`
     * payloads keep `systemSubtype` / `causalActorType` / `causalActorId`; the allowlisted
     * projection drops them). Null: the frame had no `systemSubtype` key, so a system message's
     * unread on a thread row cannot be judged here (web `threadSystemMessageCounts`). In-process
     * only, like [decodedCanonical].
     */
    @Transient val systemProvenance: MessageSystemProvenance? = null,
) : RealtimeEvent

/** Wire `systemSubtype` / `causalActorType` / `causalActorId` / `countsUnread` / `agentOnly` / `quietForPeople` of a `message:new` frame (each may be null). */
data class MessageSystemProvenance(
    val systemSubtype: String?,
    val causalActorType: String?,
    val causalActorId: String?,
    val countsUnread: Boolean? = null,
    val agentOnly: Boolean? = null,
    val quietForPeople: Boolean? = null,
)

@Serializable
data class MessageUpdated(
    val message: Message,
    @Transient val decodedCanonical: CanonicalMessageCarry? = null,
) : RealtimeEvent

/**
 * Delete for me (slock #18123): emitted to the viewer's own `user:<id>` sockets when they hide a
 * message (`PUT /api/messages/:id/hidden`), and synthesized from incremental sync `message` deletes.
 * When [hiddenForMe] is true, the message is a thread root that keeps its replies as a placeholder.
 */
@Serializable
data class MessageHidden(
    val messageId: MessageId,
    val channelId: ChannelId,
    val hiddenForMe: Boolean = false,
) : RealtimeEvent

/**
 * `dm:new`. [serverId] (slock#19646) names the DM's server: the event also goes to the person's `user:<id>` room,
 * which spans their servers. Null from an older server: taken as the connection's.
 */
@Serializable
data class DirectMessageCreated(val channelId: ChannelId, val serverId: ServerId? = null) : RealtimeEvent

@Serializable
data class ThreadFollowersUpdated(val threadChannelId: ChannelId) : RealtimeEvent

/** Read receipts (`read_receipts_v0`) peer kind; the server exposes only agents. */
@Serializable
enum class ReadReceiptPeerKind { Human, Agent }

/**
 * `scope_read:updated` (botiverse/slock `services/readReceiptService.ts` `emitScopeReadUpdated`):
 * either one peer's advanced watermark ([peerKind], [peerId], [maxReadSeq] all set) or, for a scope
 * above the per-peer limit, [summaryChanged] (re-fetch the anonymous summary). The mapper only
 * builds those two shapes.
 */
@Serializable
data class ScopeReadUpdated(
    val scopeId: String,
    val peerKind: ReadReceiptPeerKind? = null,
    val peerId: String? = null,
    val maxReadSeq: Long? = null,
    val summaryChanged: Boolean = false,
) : RealtimeEvent

/** `agent:typing` `state`: a live call (`start`, also its refreshes) or its end. */
@Serializable
enum class AgentTypingPhase { Start, End }

/**
 * Closed failure-class wire union for `failed_turn_notice` (botiverse/slock
 * `packages/shared/src/failedTurnNotice.ts` `FailedTurnWireFailureClass`): the 12 stored runtime
 * classes plus the opaque outsider-collapsed class `manager_action_required`.
 */
@Serializable
enum class AgentFailedTurnFailureClass(val wireValue: String) {
    ProviderConnectionError("ProviderConnectionError"),
    ProviderStreamError("ProviderStreamError"),
    ProviderServerError("ProviderServerError"),
    TimeoutError("TimeoutError"),
    RateLimitError("RateLimitError"),
    QuotaExhausted("quota_exhausted"),
    AuthError("AuthError"),
    BillingError("BillingError"),
    ModelConfigError("ModelConfigError"),
    InputTooLargeError("InputTooLargeError"),
    MessageTooLargeError("MessageTooLargeError"),
    ModelRefusedError("ModelRefusedError"),
    RuntimeError("RuntimeError"),
    ManagerActionRequired("manager_action_required"),
    /** Forward-compatible fallback when a newer server sends an unrecognized failure class. */
    Unknown("unknown");

    val isImmediatelyRetryable: Boolean
        get() =
            this == ProviderConnectionError ||
                this == ProviderStreamError ||
                this == ProviderServerError ||
                this == TimeoutError ||
                this == RateLimitError ||
                this == RuntimeError

    companion object {
        fun fromWireOrNull(raw: String?): AgentFailedTurnFailureClass? =
            entries.firstOrNull { it != Unknown && it.wireValue == raw }
    }
}

/**
 * Closed safety-policy refusal categories accepted on `ModelRefusedError` turns
 * (botiverse/slock #20313 `FailedTurnRefusalCategory`). Unrecognized wire strings normalize to null.
 */
@Serializable
enum class AgentFailedTurnRefusalCategory(val wireValue: String) {
    Cyber("cyber"),
    Bio("bio");

    companion object {
        fun fromWireOrNull(raw: String?): AgentFailedTurnRefusalCategory? =
            entries.firstOrNull { it.wireValue == raw }
    }
}

/**
 * Auth failure kind populated on non-collapsed `AuthError` notices (slock #17936
 * `FailedTurnAuthKind`): distinguishes a machine-shared CLI sign-in from an agent-owned API key.
 */
@Serializable
enum class AgentFailedTurnAuthKind(val wireValue: String) {
    MachineSignIn("machine_sign_in"),
    ApiKey("api_key");

    companion object {
        fun fromWireOrNull(raw: String?): AgentFailedTurnAuthKind? =
            entries.firstOrNull { it.wireValue == raw }
    }
}

/**
 * One active failed-turn notice projected per viewer by `GET /api/channels/:id/failed-turns` or
 * `agent:turn_failed` (slock `AgentFailedTurnNoticeWire`). Never carries `rawDetail` on the wire.
 */
@Serializable
data class AgentFailedTurnNotice(
    val turnId: String,
    val agentId: MemberId,
    val serverId: ServerId,
    val channelId: ChannelId,
    val parentMessageId: MessageId? = null,
    val failureClass: AgentFailedTurnFailureClass,
    val refusalCategory: AgentFailedTurnRefusalCategory? = null,
    val resetsAt: String? = null,
    val partialOutput: Boolean,
    val canRetry: Boolean,
    val canManage: Boolean,
    val managerDisplayName: String? = null,
    val providerName: String? = null,
    val runtimeName: String? = null,
    val authKind: AgentFailedTurnAuthKind? = null,
    val createdAt: String,
    /**
     * Optional `canDismiss` (botiverse/slock `AgentFailedTurnNoticeWire`, `#proj-runtime:#173`): true only
     * on channel main-timeline projections the viewer may hide for themselves. Absent on older servers.
     */
    val canDismiss: Boolean = false,
)

/** `agent:turn_failed` pushed to a viewer's socket when a failed-turn notice appears or updates. */
@Serializable
data class AgentTurnFailedUpdated(
    val notice: AgentFailedTurnNotice,
) : RealtimeEvent

/** `agent:turn_failed_cleared` pushed when a failed-turn notice clears from a conversation. */
@Serializable
data class AgentTurnFailedCleared(
    val agentId: MemberId,
    val turnId: String,
    val channelId: ChannelId,
    val parentMessageId: MessageId? = null,
    val reason: String,
) : RealtimeEvent

/**
 * `agent:typing` (botiverse/slock `packages/shared/src/agentTyping.ts` `AgentTypingEvent`), emitted
 * to `channel:<channelId>`: an agent is about to post there. For a thread reply [channelId] is the
 * parent channel and [parentMessageId] the thread's root message; null means the channel itself.
 * [taskId] is set only for a task v2 reply. [expiresAtEpochMillis] is the server's clock (0 when
 * the frame carried none).
 */
@Serializable
data class AgentTypingUpdated(
    val agentId: MemberId,
    val serverId: ServerId,
    val channelId: ChannelId,
    val parentMessageId: MessageId?,
    val callId: String,
    val phase: AgentTypingPhase,
    val expiresAtEpochMillis: Long,
    val taskId: String? = null,
) : RealtimeEvent

/**
 * `agent:codex_realtime:event` (`codex_realtime_voice_v0`, botiverse/slock `packages/shared/src/agentCodexRealtime.ts`
 * `AgentCodexRealtimeSocketEvent`), emitted to `user:<callerId>` only: a live caption, an error, or the close of a
 * Codex Realtime voice call this person started. Heartbeats never reach the caller.
 */
@Serializable
data class AgentCodexRealtimeEventReceived(
    val agentId: String,
    val callId: String,
    val event: AgentCodexRealtimeSideband,
) : RealtimeEvent

/** slock `AgentCodexRealtimeSocketPayload`, by `kind`. */
@Serializable
sealed interface AgentCodexRealtimeSideband {
    /** `transcript_delta`: more text of the open line of [role] (`"user"` is the caller; anything else the agent). */
    @Serializable
    data class TranscriptDelta(val role: String, val delta: String) : AgentCodexRealtimeSideband

    /** `transcript_done`: the finished line of [role]; empty [text] withdraws it. */
    @Serializable
    data class TranscriptDone(val role: String, val text: String) : AgentCodexRealtimeSideband

    /** `error`: a redacted diagnostic; the call goes on (the web ignores it too). */
    @Serializable
    data class Error(val message: String) : AgentCodexRealtimeSideband

    /** `closed`: the server or the agent's Computer ended the call ([reason] e.g. `max_duration`, `caller_disconnected`). */
    @Serializable
    data class Closed(val reason: String?) : AgentCodexRealtimeSideband
}

/** `conversation:worker:state` `state` closed union (slock `CONVERSATION_WORKER_STATES`). */
@Serializable
enum class ConversationWorkerStateKind { Handling, Stalled, Waiting, HandedBack, None }

/**
 * `conversation:worker:state` (worker_v1, slock `packages/shared/src/workerEvents.ts`
 * `ConversationWorkerState`), emitted to `channel:<channelId>` and returned by
 * `GET /api/conversations/worker-state`: who handles a thread or task conversation through a Worker.
 */
@Serializable
data class ConversationWorkerStateUpdated(
    val channelId: ChannelId,
    val parentMessageId: MessageId? = null,
    val taskId: String? = null,
    val agentId: MemberId,
    val worker: String? = null,
    val state: ConversationWorkerStateKind,
    val sinceAt: String,
    val waitingSinceAt: String? = null,
    val waitingFrom: String? = null,
    val doing: String? = null,
    val tool: String? = null,
    val quietSinceAt: String? = null,
) : RealtimeEvent

/**
 * `thread:reply_updated` (slock `messageService.emitExternalLinkedMessageUpdateToFrontend`, sent to the
 * parent channel's room when a bridged (Slack) thread reply is edited): the edited reply, for the
 * parent's inline replies. Never a new reply, never a count change.
 */
@Serializable
data class ThreadReplyUpdated(
    val parentMessageId: MessageId,
    val parentChannelId: ChannelId,
    val parentChannelType: String,
    val threadChannelId: ChannelId,
    val messageId: MessageId,
    val seq: Long,
    val content: String,
    val updatedAt: String,
    /**
     * The reply's attachments now, when the payload carried the list; null says nothing about the
     * count (web consumeThreadReplyUpdateWithSyncCore).
     */
    val attachmentCount: Int? = null,
) : RealtimeEvent

@Serializable
data class ThreadUpdated(
    val parentMessageId: MessageId,
    val threadChannelId: ChannelId,
    val replyCount: Int,
    val lastReplyAt: String?,
    val participantIds: List<MemberId>,
    val unreadCount: Int? = null,
    val firstUnreadMessageId: MessageId? = null,
    /** Server-derived bounded reply-window delta; not canonical message authority. */
    val latestReply: ReplyPreview? = null,
    /** Existing replies SyncCore v1 producer envelope; validated again against local identity by the domain host. */
    val syncCoreReplyWindow: build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope? = null,
    /** `latestReply.mentions` (the reply is the full message payload); feeds Home's thread @ mark. */
    val latestReplyMentions: List<MessageMention> = emptyList(),
    /**
     * Parent channel the thread hangs off, when the frame carried it (`latestReply.conversationContext.parentChannelId`
     * or `syncCoreReplyWindow.discussion.parentScopeKey.scopeId`). Used to identify Lounge threads (`slock #16493`).
     */
    val parentChannelId: ChannelId? = null,
    /** Wire `latestReply.conversationContext.parentChannelType` (`channel` | `private` | `dm` | `joint`), when carried. */
    val parentChannelType: String? = null,
    /** Wire `latestReply.conversationContext.channelType` (`"thread"`), when carried. */
    val latestReplyChannelType: String? = null,
    /** Wire `latestReply.messageType`, when carried. */
    val latestReplyMessageType: MessageType = MessageType.Chat,
    /** RFC 077 `latestReply.delegatedBy`, when carried. */
    val latestReplyDelegatedBy: MessageDelegatedBy? = null,
    /** RFC 077 PR 2b: `latestReply.deletedAt` present on the reply. */
    val latestReplyRetracted: Boolean = false,
    /** Notifications noise cut step 1a (slock #16667): `latestReply.countsUnread`; absent defaults to true. */
    val latestReplyCountsUnread: Boolean = true,
    /** Notifications noise cut step 2c (slock #16828/#16837): `latestReply.quietForPeople`; absent defaults to false. */
    val latestReplyQuietForPeople: Boolean = false,
) : RealtimeEvent

@Serializable
data class TaskCreated(val tasks: List<TaskSummary>) : RealtimeEvent

@Serializable
data class TaskUpdated(val task: TaskSummary) : RealtimeEvent

@Serializable
/**
 * `task:deleted` (slock `taskRealtimeEvents.ts`). [conversationChannelId]: task v2, the task's
 * conversation as this surface saw it (joint: its local projection), deleted with the task.
 */
data class TaskDeleted(val taskId: TaskId, val conversationChannelId: ChannelId? = null) : RealtimeEvent

@Serializable
data class RealtimeAgentActivityDetail(
    val label: String,
    val value: String
)

@Serializable
data class RealtimeAgentActivityEntry(
    val id: String,
    val type: String,
    val title: String,
    val body: String? = null,
    val timestamp: String? = null,
    val details: List<RealtimeAgentActivityDetail> = emptyList(),
    val toolName: String? = null,
    val toolInput: String? = null,
    val statusActivity: String? = null,
    val statusDetail: String? = null,
    val isSubagent: Boolean = false,
    val subagentType: String? = null,
    val expandable: Boolean = false,
    val refTextEnabled: Boolean = false,
    /** Server `detailKind` of a status entry (`subagent_activity` marks a sub-agent's lifecycle row). */
    val statusDetailKind: String? = null,
    /** A `tool_start`'s call id; a sub-agent's lineage names the call that started it. */
    val callId: String? = null,
    /** The row's sub-agent lineage marker; null for the agent's own rows. */
    val subagent: AgentActivitySubagentLineage? = null,
    /** Typed server delivery-hold log event (`system` rows, slock #18636); null otherwise. */
    val deliveryHold: AgentDeliveryHoldLogEvent? = null,
)

/**
 * slock `SubagentLineage.subagent` (packages/shared/src/index.ts): the explicit marker a
 * sub-agent's activity rows carry. Every field is a bounded id or token, never content.
 * [phase]: `started` / `progress` / `notification` / `active` / `ended`; [outcome]: `done` /
 * `failed` / `stopped` / `ceiling`.
 */
@Serializable
data class AgentActivitySubagentLineage(
    val parentToolUseId: String? = null,
    val subagentType: String? = null,
    /** Model reported in effect for this subagent (bounded id, omitted when unknown; slock #16323). */
    val model: String? = null,
    val taskId: String? = null,
    val phase: String? = null,
    val outcome: String? = null,
    /**
     * Short label of what the subagent was asked (`task_started.description` only, never the
     * prompt; capped at 100 chars; slock #19869). Preserved across 500-row activity eviction.
     */
    val title: String? = null,
    /**
     * Epoch ms when this `(parentToolUseId, taskId)` run first started (slock #19869). Preserved
     * across 500-row activity eviction.
     */
    val startedAt: Long? = null,
)

@Serializable
data class MemberPresenceUpdated(
    val memberId: MemberId,
    val presence: Presence,
    val kind: MemberKind? = null,
    val agentStatus: AgentStatus? = null,
    val statusLabel: String? = null,
    /** agent:activity `detailKind` behind [statusLabel] ("starting", "compacting_context", ...). */
    val detailKind: String? = null,
    /** Normalized tool name when [statusLabel] is a client-built tool label (a `tool_start` entry). */
    val activityToolName: String? = null,
    val serverSeq: Long? = null,
    val activityEntries: List<RealtimeAgentActivityEntry> = emptyList(),
    /**
     * `agent:seen` carries the server's `lastSeenAt` (ISO-8601) for an external
     * agent — the credential-use timestamp that drives the online window.
     * Seq-less and merged onto the registered presence fact (see
     * [ProcessMemberPresenceRegistry]): it updates presence to Active and
     * this field, never displacing a seq-carrying fact.
     */
    val lastSeenAt: String? = null,
    /**
     * Why automatic wakes are paused, with [detailKind] `wake_crash_loop_blocked` (the
     * `wakeCrashLoop` carrier of `agent:activity`); null for every other status.
     */
    val wakeCrashLoop: AgentWakeCrashLoop? = null,
    /**
     * Why the last start failed, with [detailKind] `runtime_unavailable` (the `spawnFailure`
     * carrier of `agent:activity`); null for every other status.
     */
    val spawnFailure: AgentSpawnFailure? = null,
    /**
     * The agent is stuck on one tool call (the `toolStuck` carrier of `agent:activity`). The daemon
     * attaches it to every frame while that is true, so a frame without it means "not stuck".
     */
    val toolStuck: AgentToolStuck? = null,
    /**
     * What the agent waits on (the `liveWait` carrier of `agent:activity`, botiverse/slock #19834). Every
     * detailed frame states it, so a frame without it means nothing to show. The coarse
     * `agent:activity_state` never carries it.
     */
    val liveWait: AgentLiveWait? = null,
    /**
     * Why the daemon holds the agent for an unusable sign-in another agent on the same credential
     * saw rejected, with [detailKind] `idle` (the `credentialHold` carrier of `agent:activity`,
     * botiverse/slock #13276); null for every other status, and from older daemons.
     */
    val credentialHold: AgentCredentialHoldReason? = null,
    /**
     * The server refuses the agent's Raft credential and its Computer could not get it a new one,
     * with [detailKind] `idle` (the `raftCredentialHold` carrier of `agent:activity`, botiverse/slock
     * #18895). False for every other status, and from older servers and daemons.
     */
    val raftCredentialRefused: Boolean = false,
    /**
     * The daemon holds this agent's deliveries on any activity frame or coarse `agent:activity_state`
     * (the `deliveryHold` carrier, botiverse/slock #16333); absent means "not held" (or older daemon).
     */
    val deliveryHold: AgentDeliveryHold? = null,
    /**
     * How many of this agent's Workers are currently running on its current Computer (carried on
     * both `agent:activity` and `agent:activity_state`, botiverse/slock #16819; joint-channel peer
     * carries 1 or absent). Positive integer when some are running; null means none.
     */
    val runningWorkers: Int? = null,
    /**
     * Live service tier reported by this agent's active session (carried on both `agent:activity`
     * and `agent:activity_state`, botiverse/slock #16868, e.g. `default`, `priority`, `fast`,
     * `flex`); null when unknown or absent.
     */
    val serviceTier: String? = null,
    /**
     * Live applied reasoning effort reported by this agent's active session (carried on both
     * `agent:activity` and `agent:activity_state`, botiverse/slock #18001, e.g. `medium`, `high`);
     * null when unknown, absent, or offline.
     */
    val appliedReasoningEffort: String? = null,
    /**
     * The code of the runtime error this frame shows (the `errorCode` carrier of `agent:activity`,
     * web #13985), only with [agentStatus] Error; null otherwise or for an unknown code.
     */
    val errorCode: build.raft.app.data.AgentRuntimeErrorCode? = null,
    /**
     * From `agent:activity_state` (botiverse/slock 968d102d): the coarse state of the detailed frame with
     * the same [serverSeq], without its label or entries. It never replaces that frame or a newer one
     * (see `shouldReplaceRegisteredPresenceFact`).
     */
    val coarseState: Boolean = false,
    /** Daemon heartbeat keepalive on `agent:activity` (`slock#19525`): never signals a new turn. */
    val isHeartbeat: Boolean = false,
    /** Refresh replay frame on `agent:activity` (`slock#19525`): never signals a new turn. */
    val isRefreshOnly: Boolean = false,
) : RealtimeEvent

/**
 * `agent:activity:subscribed` (botiverse/slock 968d102d `socket/index.ts` `subscribeSocketToAgentActivity`): the
 * answer to one `agent:activity:subscribe`, naming the ids this socket now gets detailed `agent:activity` for
 * (ids it may not see are left out).
 */
@Serializable
data class AgentActivitySubscribed(
    val agentIds: List<String>
) : RealtimeEvent

/**
 * Why an agent cannot run until someone fixes its provider credential (shared
 * `CredentialHoldReason`, botiverse/slock #13276 packages/shared/src/index.ts): its sign-in needs
 * renewing, its plan does not include its model, or the provider balance is exhausted. The same
 * values name an own error's `lastRuntimeError.requiredAction` (`user_reauth`,
 * `user_model_access`).
 */
@Serializable
enum class AgentCredentialHoldReason(val wireValue: String) {
    UserReauth("user_reauth"),
    UserModelAccess("user_model_access"),
    Billing("billing");

    companion object {
        /** Shared `isCredentialHoldReason`: a known reason, else null (a newer daemon's: no reason). */
        fun fromWireValue(value: String?): AgentCredentialHoldReason? =
            value?.let { wire -> entries.firstOrNull { it.wireValue == wire } }
    }
}

/**
 * Why the daemon holds an agent's deliveries (shared `DELIVERY_HOLD_REASONS`, botiverse/slock #16333):
 * its credential is invalid (`credential_invalid`) or a provider limit on its credential is waiting out
 * (`provider_limit`).
 */
@Serializable
enum class AgentDeliveryHoldReason(val wireValue: String) {
    CredentialInvalid("credential_invalid"),
    ProviderLimit("provider_limit");

    companion object {
        fun fromWireValue(value: String?): AgentDeliveryHoldReason? =
            value?.let { wire -> entries.firstOrNull { it.wireValue == wire } }
    }
}

/**
 * Which provider limit holds the agent's deliveries (shared `PROVIDER_LIMIT_HOLD_KINDS`,
 * botiverse/slock #16333): a used-up quota or a rate-limit wait.
 */
@Serializable
enum class AgentProviderLimitHoldKind(val wireValue: String) {
    QuotaExhausted("quota_exhausted"),
    TransientRateLimit("transient_rate_limit");

    companion object {
        fun fromWireValue(value: String?): AgentProviderLimitHoldKind? =
            value?.let { wire -> entries.firstOrNull { it.wireValue == wire } }
    }
}

/**
 * Which provider limit window holds the agent's deliveries (shared `PROVIDER_LIMIT_WINDOWS`,
 * botiverse/slock #16629): Claude Code's `rateLimitType` values. A reader drops an unknown
 * window and keeps the hold.
 */
@Serializable
enum class AgentProviderLimitWindow(val wireValue: String) {
    FiveHour("five_hour"),
    SevenDay("seven_day"),
    SevenDayOpus("seven_day_opus"),
    SevenDaySonnet("seven_day_sonnet"),
    SevenDayOverageIncluded("seven_day_overage_included"),
    Overage("overage");

    companion object {
        fun fromWireValue(value: String?): AgentProviderLimitWindow? =
            value?.let { wire -> entries.firstOrNull { it.wireValue == wire } }
    }
}

/**
 * Typed carrier on every `agent:activity` frame, coarse `agent:activity_state`, and REST
 * `GET /agents` / `GET /agents/:id` response while the daemon holds the agent's deliveries
 * (shared `DeliveryHoldActivityDiagnostic`, botiverse/slock #16333, #16629). Not tied to a detail
 * kind, so a working frame does not clear it; a frame without it means "not held".
 */
@Serializable
data class AgentDeliveryHold(
    val reason: AgentDeliveryHoldReason,
    /** Credential sub-reason when [reason] is [AgentDeliveryHoldReason.CredentialInvalid]; null when absent/unknown. */
    val credentialDetail: AgentCredentialHoldReason? = null,
    /** Provider-limit sub-reason when [reason] is [AgentDeliveryHoldReason.ProviderLimit]; null when absent/unknown. */
    val providerLimitDetail: AgentProviderLimitHoldKind? = null,
    /** When a provider-limit wait ends (daemon clock, epoch ms); always null for [AgentDeliveryHoldReason.CredentialInvalid]. */
    val untilMs: Long? = null,
    /** When the record holding the agent was made (daemon clock, epoch ms). */
    val since: Long,
    /**
     * The model whose own window is used up (Claude's per-model window, e.g. `"Fable"`,
     * botiverse/slock #16629); only that model's agents are held. Always null for
     * [AgentDeliveryHoldReason.CredentialInvalid] or when absent/invalid.
     */
    val model: String? = null,
    /**
     * The limiting window the provider named (`PROVIDER_LIMIT_WINDOWS`, botiverse/slock #16629).
     * Always null for [AgentDeliveryHoldReason.CredentialInvalid] or when absent/unknown.
     */
    val window: AgentProviderLimitWindow? = null,
    /**
     * The reset the provider reported (daemon clock, epoch ms, botiverse/slock #16629); [untilMs]
     * may wait a little past it (jitter), so UI shows this one when present and still in the future.
     * Always null for [AgentDeliveryHoldReason.CredentialInvalid] or when absent/invalid.
     */
    val resetsAtMs: Long? = null,
) {
    /**
     * Shared `sameDeliveryHold`: compares reason, detail and (for `provider_limit`) `untilMs`,
     * `model`, `window` and `resetsAtMs`. `since` is deliberately ignored because re-recording
     * the same hold moves `since` without changing what holds the agent.
     */
    fun sameHoldAs(other: AgentDeliveryHold?): Boolean {
        if (other == null) return false
        if (
            reason != other.reason ||
            credentialDetail != other.credentialDetail ||
            providerLimitDetail != other.providerLimitDetail
        ) {
            return false
        }
        if (reason != AgentDeliveryHoldReason.ProviderLimit) return true
        return untilMs == other.untilMs &&
            model == other.model &&
            window == other.window &&
            resetsAtMs == other.resetsAtMs
    }
}

/** Shared `sameDeliveryHold` (absent equals absent). */
fun sameAgentDeliveryHold(a: AgentDeliveryHold?, b: AgentDeliveryHold?): Boolean =
    if (a == null || b == null) a == null && b == null else a.sameHoldAs(b)

/** State of a delivery-hold activity log entry (`DeliveryHoldLogEvent.state`, botiverse/slock #18636). */
@Serializable
enum class AgentDeliveryHoldLogState {
    Held,
    Released,
}

/**
 * Shared `DeliveryHoldLogEvent` (`packages/shared/src/index.ts`, botiverse/slock #18636):
 * a delivery hold beginning (or naming another cause: [AgentDeliveryHoldLogState.Held] with [hold])
 * or ending ([AgentDeliveryHoldLogState.Released]), riding a `system` activity log entry.
 */
@Serializable
data class AgentDeliveryHoldLogEvent(
    val state: AgentDeliveryHoldLogState,
    val hold: AgentDeliveryHold? = null,
)

/**
 * Why an agent's start failed (shared `SpawnFailureActivityDiagnostic`, botiverse/slock task #1123):
 * the fields the client shows. [lookupReason] says how the Computer's lookup for the runtime ended
 * (`not_on_path`, `lookup_timed_out`, ...), only with [reason] `runtime_not_found`; absent means
 * no verdict (an older daemon), never "confirmed missing".
 */
@Serializable
data class AgentSpawnFailure(
    val reason: String,
    val lookupReason: String? = null,
    /** The agent's model the start failed on (`model_not_found`, `model_unsupported`); null when not sent. */
    val model: String? = null,
    /** The server paused automatic restarts after this failure (shared `autoRestartPaused`). */
    val autoRestartPaused: Boolean = false,
    /**
     * When the paused agent's next automatic try starts, epoch ms (shared `pauseRetryAtMs`,
     * botiverse/slock #13460): server-written, only while a pause that retries by itself is in
     * effect; null when no time is known.
     */
    val pauseRetryAtMs: Long? = null
)

/**
 * The server paused automatic wakes after the agent stopped several times in a row (shared
 * `WakeCrashLoopActivityDiagnostic`, botiverse/slock 24873fd5be37 packages/shared/src/index.ts):
 * the fields the client shows. [lastExitReason] is `memory_limit` when the last counted stop was
 * at the Computer's per-agent memory limit (#10860); absent from older servers.
 */
@Serializable
data class AgentWakeCrashLoop(
    val earlyExitCount: Int,
    val lastExitReason: String? = null
) {
    /** Web AgentStatusBadge: paused after repeated stops at the per-agent memory limit. */
    val pausedAtMemoryLimit: Boolean
        get() = lastExitReason == "memory_limit"
}

/**
 * The agent is stuck on one tool call: no output for the daemon's threshold, so new messages queue
 * behind it (shared `ToolStuckActivityDiagnostic`, botiverse/slock #10409; shown since web #10446).
 * Not tied to a detail kind. Times are the agent's Computer clock (ms).
 */
@Serializable
data class AgentToolStuck(
    val toolName: String,
    val toolDetailKind: String? = null,
    val startedAtMs: Long = 0L,
    val quietSinceMs: Long,
    val thresholdMs: Long = 0L,
    val queuedMessages: Int = 0,
    /**
     * How long the call had been quiet when the server sent this frame (the frame's server
     * `timestamp` minus [quietSinceMs]), and when this device received it ([receivedAtMs], its
     * own clock). The shown minutes add the time since receipt, so this device's clock never
     * meets the agent's Computer clock (Lagoon's review). Null: not known (a REST snapshot).
     */
    val quietMillisAtFrame: Long? = null,
    val receivedAtMs: Long = 0L,
    /**
     * The runtime does not report what a running call prints (slock #19639), so this says only that
     * the call has been running since [startedAtMs], not that it printed nothing: it may be healthy.
     */
    val outputUnreported: Boolean = false
)

@Serializable
data class RealtimeRefreshRequired(
    val scope: RealtimeRefreshScope,
    val reason: String,
    val serverId: ServerId? = null,
    val channelId: ChannelId? = null,
    val memberId: MemberId? = null,
    val subjectId: String? = null,
    /**
     * Incremental sync (`mobile_sync_changes_v0`): the change behind this refresh may be newer than
     * a reload already in flight, and it will not come again, so that reload is replaced instead of
     * joined (latest request wins, Tenny 10-27). Realtime socket refreshes keep coalescing.
     */
    val supersedesInFlightLoad: Boolean = false,
    /**
     * `channel:updated` carrying the channel's row (slock channelRealtimeEvents.ts
     * publishChannelUpdate, emitted by archive and unarchive): whether [channelId] is archived
     * (`archivedAt` set). Null when the frame did not say (an id-only `{ channelId }` frame).
     */
    val channelArchived: Boolean? = null,
    /**
     * `channel:updated` carrying the channel's row with its conversion (slock routes/channels.ts
     * `emitChannelConversionState` after every phase, `emitChannelConversionCompletion` when the
     * job ends): [channelId]'s conversion as the row says it. Null when the frame carried none
     * (an id-only frame, or a row without the conversion fields).
     */
    val channelConversion: build.raft.app.data.RaftChannelConversion? = null,
    /**
     * `channel:updated` carrying the channel's row: the announcement the row names (its stored
     * `announcementArtifactId`, on every row of a `PATCH channels/:id`). Null when the frame says
     * nothing about it (an id-only frame, a row without the field).
     */
    val channelAnnouncement: build.raft.app.data.RaftChannelRowAnnouncement? = null,
    /**
     * `channel:updated` carrying the channel's row: the channel's trimmed non-blank `name` when
     * present. Null when the frame carried none (an id-only frame, or a row without `name`).
     */
    val channelName: String? = null,
    /**
     * `channel:updated` carrying the channel's row: the channel's trimmed `description` when
     * [channelDescriptionPresent] is true (null when cleared to JSON `null` or blank, or when
     * omitted from the row).
     */
    val channelDescription: String? = null,
    /**
     * True when the `channel:updated` row explicitly included a `description` field (including
     * JSON `null` to clear a description), distinguishing "cleared" from "omitted".
     */
    val channelDescriptionPresent: Boolean = false,
    /**
     * `channel:updated` carrying the channel's row: wire `type` (`channel` / `private` / `joint`)
     * so visibility transitions propagate reactively across Home, headers, and caches.
     */
    val channelType: String? = null,
    /**
     * `channel:updated` carrying the channel's row: `visitorVisible` / `guestVisible` boolean
     * when present on the wire row (null when omitted).
     */
    val channelGuestVisible: Boolean? = null,
    /**
     * `machine:upgrade-request` carrying `{ machineId, upgradeRequest }` (`slock#20321`):
     * the Computer's current upgrade request state so rows update in place before the throttled
     * `/machines` re-read lands. Null when absent on older servers or unrelated refresh events.
     */
    val machineUpgradeRequest: build.raft.app.data.SettingsComputerUpgradeRequestSnapshot? = null,
) : RealtimeEvent

/**
 * `channel:authority-updated` (`{ channelId, channelRole, authorityRevision }`, botiverse/slock
 * `services/channelMembershipRoleOutbox.ts` / `#17055`): the viewer's role on [channelId] changed.
 * Emitted to the viewer's `user:<id>` room (spans all their servers) and carries no
 * `channelCapabilities`; clients re-read `GET /api/channels/:id` for a held channel when
 * [authorityRevision] is newer than what [build.raft.app.data.SharedChannelAuthorityStore] holds.
 */
@Serializable
data class ChannelAuthorityUpdated(
    val channelId: ChannelId,
    val channelRole: String? = null,
    val authorityRevision: Long,
) : RealtimeEvent

@Serializable
data class ServerMembershipRemoved(
    val serverId: ServerId
) : RealtimeEvent

@Serializable
data class ServerDeleted(
    val serverId: ServerId
) : RealtimeEvent

/**
 * `computer:restart:done` (slock packages/server/src/services/agentOrchestrator.ts relays the
 * Computer's frame to the `server:<id>` room with the machine id added): the result of a web
 * restart, correlated by [requestId].
 */
@Serializable
data class ComputerRestartDone(
    val machineId: String,
    val requestId: String,
    val ok: Boolean,
    val error: String? = null
) : RealtimeEvent

/** Which `computer_pairing:*` event arrived (slock docs/contracts/computer-pairing.md "Realtime"). */
@Serializable
enum class ComputerPairingChangeKind { Requested, Voided, AlreadyAttached }

/**
 * `computer_pairing:requested | voided | already_attached`, sent to the pairing owner's own sockets
 * (`user:<id>`) only, with the pairing's row id ([pairingRef], never the raw id); [reason]
 * (`conflict`) on a voided one. Add Computer reads its pairing's status on it (AddComputerPairing.kt).
 */
@Serializable
data class ComputerPairingChanged(
    val kind: ComputerPairingChangeKind,
    val pairingRef: String,
    val reason: String? = null
) : RealtimeEvent

@Serializable
data class ServerPlanUpdated(
    val serverId: ServerId,
    val plan: String
) : RealtimeEvent

/**
 * `appearance:updated` (botiverse/slock@aed2ba714 packages/server/src/routes/servers.ts:2010-2012):
 * the member changed their own theme or decorations on [serverId] on another tab or device.
 * Sent to the member's `user:<id>` room only (themes are per member per server), with the
 * saved `{ theme, themeDecor }` of `PATCH /api/servers/:id/appearance-settings`.
 * [theme] is the wire id (`null` = Raft Yellow); [themeDecor] null keeps the stored value.
 */
@Serializable
data class ServerAppearanceUpdated(
    val serverId: ServerId,
    val theme: String?,
    val themeDecor: Boolean?
) : RealtimeEvent

/**
 * `user:profile-updated` (botiverse/slock d311e6f0f9 #12688, `packages/shared/src/actorResolveContract.ts`
 * `userProfileUpdatedEventSchema`, sent by `services/userProfileEvents.ts`): the person [userId]
 * changed their name or avatar. Exactly the public profile a server's member list shows (never
 * email), sent per server to the viewers who may see them in [serverId]'s member list. Clients
 * patch that one member in place; the member list is not read again.
 */
@Serializable
data class UserProfileUpdated(
    val serverId: ServerId,
    val userId: MemberId,
    val name: String,
    val displayName: String?,
    val avatarUrl: String?,
    val gravatarHash: String,
) : RealtimeEvent

/**
 * `link_card.operation_changed` `{ operation_id, receipt_revision }` (RFC 076 §6.8; botiverse/slock
 * `services/linkCardReceiptHints.ts`): one of the viewer's link card operations on the connection's
 * server has a new receipt. A hint only, no state: a card following [operationId] reads
 * `POST /link-cards/status` again when [receiptRevision] is newer than what it showed (web
 * `linkCardExecute.tsx` `onOperationChanged`).
 */
@Serializable
data class LinkCardOperationChanged(
    val operationId: String,
    val receiptRevision: Long,
) : RealtimeEvent

/**
 * `link_card.changed` `{ app, object_key_sha256 }` (botiverse/slock shared `LinkCardChangedEvent`,
 * `services/linkCardChangedHints.ts`): an App told Raft the object behind one of the cards this
 * viewer read on the connection's server changed. A nudge only, no content: the cards that carry
 * [objectKeySha256] (the digest their read item carried) are read again (web
 * `linkCardChangedRereads.ts`). [app] is the App's id; the digest already names it, so only the
 * digest is compared.
 */
@Serializable
data class LinkCardChanged(
    val app: String,
    val objectKeySha256: String,
) : RealtimeEvent

/**
 * `actor:updated` (botiverse/slock `actorResolveContract.ts` `actorUpdatedEventSchema`): an agent whose
 * home is another server, seen through a joint channel, changed its display identity. Exactly the
 * external projection `POST /api/actors/resolve` gives; only agents emit it today.
 */
/**
 * `message_display_prefs:updated` (botiverse/slock `routes/channels.ts`): the person's display
 * preferences of conversation [scopeId] on [serverId] changed elsewhere (today only "Collapse long
 * messages"). Applied like web `setMessageDisplayPrefsState`, never older than the held version.
 */
@Serializable
data class MessageDisplayPrefsChanged(
    val serverId: ServerId,
    val scopeId: String,
    val collapseLongMessages: Boolean,
    val prefsVersion: Long?,
) : RealtimeEvent

@Serializable
data class ActorUpdated(
    val kind: MemberKind,
    val id: String,
    val homeServerId: String,
    val name: String,
    val displayName: String?,
    val avatarUrl: String?,
) : RealtimeEvent

@Serializable
data class ActorInvalidatedRef(
    val kind: MemberKind,
    val id: String,
)

/**
 * `actor:invalidated` (botiverse/slock #18482 `ACTOR_INVALIDATED_EVENT`): refs of peer joint-channel
 * actors whose cached resolved rows should be dropped and re-resolved via `POST /api/actors/resolve`.
 */
@Serializable
data class ActorInvalidated(
    val actors: List<ActorInvalidatedRef>,
) : RealtimeEvent

/**
 * `agent:workers:changed` (botiverse/slock `packages/shared/src/workersSnapshot.ts`
 * `AgentWorkersChangedEvent`, docs/contracts/worker-snapshot.md): a snapshot of [agentId]'s
 * Computer arrived with changed Worker rows ([digest] is the server's `workersRowsDigest`).
 * Carries no content: the open Workers panel reads `GET /api/agents/:id/workers` again when
 * [digest] differs from its latest read.
 */
@Serializable
data class AgentWorkersChanged(
    val agentId: MemberId,
    val digest: String,
    val receivedAt: String,
) : RealtimeEvent

/**
 * `agent:migration-updated` (botiverse/slock #19915/#19917, `agentMigrationUpdatedPayloadSchema`):
 * pushed to members who may read [agentId]'s move (`migrateAgents` or its creator) whenever a
 * migration transitions state or revision.
 */
@Serializable
data class AgentMigrationUpdated(
    val agentId: MemberId,
    val migrationRef: String,
    val revision: Int,
    val state: String,
) : RealtimeEvent

/**
 * The person's product-feedback unread total (unread public replies on their own tickets) in one
 * Hands app (botiverse/slock f0f773995 `packages/shared/src/productFeedbackUnread.ts`, sent by
 * `services/productFeedbackUnreadRealtime.ts` to their own `user:<id>` room):
 * - `product_feedback:unread` `{ userId, unreadTotal }`: the web app's total ([source] [WebSource],
 *   [userId] set). The desktop app files into the web app, so it is the desktop app's.
 * - `product_feedback:app_unread` `{ source, unreadTotal }`: a mobile app's ([source] `android`,
 *   `ios` or `ohos`; [userId] null: the room says whose).
 * Always one app's whole total, never a change. Every connection of the person receives every
 * one; the dot sums every app (slock #14722 / #14732), so each of the person's own replaces that
 * app's total in the dot (build.raft.app.data.feedbackUnreadEventIsMine, RaftFeedbackUnreadStore).
 */
@Serializable
data class ProductFeedbackUnreadUpdated(
    val source: String,
    val userId: String?,
    val unreadTotal: Int,
) : RealtimeEvent {
    companion object {
        /** [source] of `product_feedback:unread` (the web app's Hands source name). */
        const val WebSource = "web"
    }
}

/**
 * `feedback_report:session_record` (botiverse/slock `packages/shared/src/feedbackReportSessionRecord.ts`
 * `FeedbackReportSessionRecordEvent`, sent by `routes/servers.ts` to the reporter's own `user:<id>`
 * room): what the agent's Computer answered about the session record of the report
 * [feedbackReportId], once and only when it gave a typed answer. [attached] is true for
 * `attached`, false for `not_attached`; any other answer is dropped by the mapper. No event means
 * nothing is known.
 */
@Serializable
data class FeedbackReportSessionRecord(
    val feedbackReportId: String,
    val attached: Boolean,
) : RealtimeEvent

/**
 * `server:features-changed` (botiverse/slock `packages/shared/src/featuresChanged.ts`
 * `ServerFeaturesChangedEvent`, sent by `services/featureFlagChangeNotifier.ts`): this Server's
 * feature flags may have changed. A refetch signal, not values: [keys] is only a hint (never
 * treat a key missing from it as unchanged), and a missed one is never replayed.
 */
@Serializable
data class ServerFeaturesChanged(
    val serverId: ServerId,
    val keys: List<String>,
) : RealtimeEvent

/** Object row reference carried by `activity:changed` (`botiverse/slock` `#17040`). */
@Serializable
data class ActivityChangedObjectRef(
    val objectKind: String,
    val objectId: String,
)

/**
 * `activity:changed` (botiverse/slock `packages/shared/src/activityObjectsContract.ts`
 * `ActivityChangedEvent`, `#17040`), to the person's own room: their Activity in [serverId]
 * changed (an object event, or their own Done / undo / read of an object row or mark-all-read).
 * [cause], [objectRef] and [requestId] are optional additive fields from `#17040`.
 */
@Serializable
data class ActivityChanged(
    val serverId: ServerId,
    val source: String,
    val cause: String? = null,
    val objectRef: ActivityChangedObjectRef? = null,
    val requestId: String? = null,
) : RealtimeEvent

/** The Activity row kinds named by `activity_done:updated` (botiverse/slock #16816 `ActivityDoneRowKind`). */
@Serializable
enum class ActivityDoneRowKind(val wireValue: String) {
    Channel("channel"),
    Dm("dm"),
    Thread("thread"),
    Task("task"),
    Object("object");

    companion object {
        fun fromWire(value: String): ActivityDoneRowKind? =
            entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * `activity_done:updated` (botiverse/slock #16816 `packages/shared/src/activityDoneEvent.ts`
 * `ActivityDoneUpdatedEvent`), sent to the person's own room (`user:<id>`) after their Done or
 * undo of one Activity row committed, so their other devices drop or re-read that row alone.
 */
@Serializable
data class ActivityDoneUpdated(
    val serverId: ServerId,
    val rowKind: ActivityDoneRowKind,
    val rowId: String,
    val objectKind: String? = null,
    val done: Boolean,
    val position: String? = null,
) : RealtimeEvent

/**
 * `activity_pins:updated` (`#proj-chat:#78`, botiverse/slock `packages/shared/src/activityPins.ts`
 * `ActivityPinsUpdatedEvent`): the person's Activity pins on [serverId] changed on one of their
 * devices. Sent to `user:<id>` with `{ serverId }` only; clients refetch `GET /api/activity/pins`.
 */
@Serializable
data class ActivityPinsUpdated(
    val serverId: ServerId,
) : RealtimeEvent

/** What `to-answer:changed` says happened to the card (botiverse/slock `packages/shared/src/toAnswer.ts`). */
@Serializable
enum class ToAnswerChangeKind(val wireValue: String) {
    Opened("opened"),
    Ended("ended");

    companion object {
        fun fromWire(value: String): ToAnswerChangeKind? =
            entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * `to-answer:changed` (botiverse/slock #17252 / #17261, `packages/shared/src/toAnswer.ts`,
 * `docs/contracts/to-answer.md`): sent to the `user:<id>:server:<id>` room of each person who may
 * list an action card when one is posted (`opened`) or stops waiting (`ended`, carrying [state] and
 * optionally [byUserId] / [byName]). Carries no card content and is not replayed on reconnect.
 */
@Serializable
data class ToAnswerChanged(
    val serverId: ServerId,
    val messageId: MessageId,
    val change: ToAnswerChangeKind,
    val state: String? = null,
    val byUserId: String? = null,
    val byName: String? = null,
) : RealtimeEvent

/**
 * `joint-invites:changed` (botiverse/slock #12939 `listChangedEvents.ts`): the pending joint-channel
 * invites to this person on [serverId] changed (web `usePendingJointInvites` reads them again).
 */
@Serializable
data class JointInvitesChanged(
    val serverId: ServerId,
) : RealtimeEvent

/**
 * `permission-updates:changed` (botiverse/slock `listChangedEvents.ts`): installed App permission
 * updates or admin review state on [serverId] changed (web `useAppPermissionUpdatesSummary` reads
 * `GET /integrations/permission-updates` again).
 */
@Serializable
data class PermissionUpdatesChanged(
    val serverId: ServerId,
) : RealtimeEvent

/**
 * `seat-join-blocks:changed` (botiverse/slock `#11576` `listChangedEvents.ts`): who a full invite
 * or join link turned away on [serverId] may have changed (web `useSeatJoinBlocks` reads
 * `GET /servers/:id/seat-join-blocks` again).
 */
@Serializable
data class SeatJoinBlocksChanged(
    val serverId: ServerId,
) : RealtimeEvent

/**
 * `rail_places:updated` (botiverse/slock #16682 + #16773 `routes/servers.ts`
 * `emitRailPlacesUpdated`), sent to the person's own room (`user:<id>`) when their per-server
 * desktop rail places change on any client (`desktopPlaces`, falling back to `places` with kept
 * Chat/Activity first on pre-#16773 servers).
 */
@Serializable
data class RailPlacesUpdated(
    val serverId: ServerId,
    val places: List<build.raft.app.data.RaftRailPlace>,
    val placesVersion: Int,
) : RealtimeEvent

/**
 * `mobile_places:updated` (botiverse/slock #16964 + #17449 `routes/servers.ts`
 * `emitMobilePlacesUpdated`), sent to the person's own room (`user:<id>`) when their per-server
 * phone/tablet navigation places or phone bar count change on any client.
 */
@Serializable
data class MobilePlacesUpdated(
    val serverId: ServerId,
    val mobilePlaces: List<build.raft.app.data.RaftRailPlace>,
    val mobilePlacesVersion: Int,
    val mobileBarCount: Int? = null,
    /**
     * Whether the wire `mobile_places:updated` payload explicitly included a valid `mobileBarCount`
     * field (any whole integer `>= 1` or JSON `null`, as emitted by `slock#17449+` / `#17482`).
     * False on older servers (e.g. prod `v1.45.0`) that omit `"mobileBarCount"`.
     */
    val serverSupportsMobileBarCount: Boolean = mobileBarCount != null,
) : RealtimeEvent

/**
 * `rail_places:apps_changed` (botiverse/slock #17449 `listChangedEvents.ts`): the Apps a member
 * may put in their rail or mobile places on [serverId] may have changed; clients re-read
 * `GET /servers/:id/sidebar-order`.
 */
@Serializable
data class RailPlacesAppsChanged(
    val serverId: ServerId,
) : RealtimeEvent

@Serializable
data class AgentCreated(
    val agent: AgentProfile
) : RealtimeEvent

@Serializable
enum class RealtimeRefreshScope {
    Home,
    ChannelMembers,
    ServerMembers,
    Agents,
    Machines,
    Announcements,
    Reminders,
    Settings
}

@Serializable
data class SyncResumeResponse(
    val messages: List<Message>,
    val currentSeq: Long,
    val hasMore: Boolean,
    /**
     * The read's sync horizon (decimal xid8 text, never a number); null from a server that predates it.
     * See `build.raft.app.data.realtime.RealtimeSyncHorizon`.
     */
    val horizon: String? = null,
    /** More late messages qualified than the server sends: the client re-fetches its visible scope. */
    val horizonReset: Boolean = false,
    /**
     * Held messages changed in place since `sinceHorizon` (`slock#19142` / `#19146`, `#triage:#853`).
     * Null when the server omitted `updated` (older server, `refreshUnavailable: true`, or no
     * `refreshIds` asked); non-null (possibly empty) when the server vouched for the refresh arm.
     */
    val updated: List<Message>? = null,
    /**
     * True when the server could not evaluate `refreshIds` (horizon predates `change_log` retention,
     * horizon above current resume horizon after restore/failover, or server refresh error).
     */
    val refreshUnavailable: Boolean = false,
    /**
     * Message storage Phase 3b: the raw-wire canonical decode of each message the response carries (in order; a
     * row the decoder refuses is absent). The server's resume rows carry neither `conversationContext` nor
     * `randomId` (slock `syncMessagesWithHorizon`), so these carries have no context and a null randomId: the
     * durable writer supplies the context from the stored scope header. In-process only, never serialized.
     */
    @Transient val decodedCanonical: List<CanonicalMessageCarry> = emptyList(),
    /**
     * Phase 3b: one entry per row the canonical decode refused — its channel id when the row names one, else
     * `null`. Those rows can never be stored, so the durable writer reports them as continuity holes.
     */
    @Transient val canonicalDecodeMisses: List<String?> = emptyList(),
    /**
     * Canonical decodes for [updated] rows (fail-open, in order), so SyncCore durable/shadow paths
     * stay consistent when `updated` rows arrive. In-process only, never serialized.
     */
    @Transient val decodedUpdatedCanonical: List<CanonicalMessageCarry> = emptyList(),
    /**
     * Visible/open conversation IDs whose held rows should be refreshed in place after this resume
     * settles (`refreshUnavailable`, partial-fit under the 200-ID cap, or first no-horizon resume).
     * Populated only when `mobile_sync_resume_refresh_v0` is enabled. In-process only, never serialized.
     */
    @Transient val refreshHeldRowsConversationIds: Set<String> = emptySet(),
) : RealtimeEvent

@Serializable
data class Heartbeat(
    val seq: Long,
    /**
     * Per-visible-scope max seqs reported by the server for the socket's registered `heartbeat:scopes`
     * (botiverse/slock #18418). Null when omitted by an older server or Redis error; a missing key
     * or null map must fail safe to the server-wide [seq].
     */
    val scopeSeqs: Map<String, Long>? = null,
) : RealtimeEvent

/**
 * RFC 041 per-receiver read-state push (server PR #4175,
 * `routes/channels.ts::emitReadStateUpdated[Bulk]`). Identity-only per §2.3:
 * the payload carries the watermark (`maxReadSeq`) and its version. Server
 * PR #9113 additionally supplies an optional unread count for incomplete reply projections. The receiving member is implied by the user-room the
 * socket is joined to, so no memberId travels on the wire; `readStateVersion`
 * is per-(user, channel) — `user_channel_read_cursors.read_state_version`,
 * PK (user_id, channel_id) — so version gating must key on the scope, not the
 * family (see [build.raft.app.data.realtime.PerReceiverStateVersionStore]).
 */
@Serializable
data class PerReceiverReadStateScope(
    val scopeId: ChannelId,
    val maxReadSeq: Long?,
    val readStateVersion: Long,
    val unreadCount: Int? = null,
    /**
     * botiverse/slock #11795 (`emitReadStateUpdated[Bulk]`): the scope is marked unread with nothing
     * countable ("unread, no number"). Sent only when true; a newer version without it clears the mark.
     */
    val markedUnread: Boolean = false
)

@Serializable
data class PerReceiverReadStateChanged(
    val serverId: ServerId? = null,
    val scopes: List<PerReceiverReadStateScope>
) : RealtimeEvent

/**
 * RFC 041 per-receiver notification-prefs push (server PR #4175,
 * `routes/channels.ts::emitNotificationPrefsUpdated`). `prefsVersion` is
 * per-(user, scope) like the read-state version.
 */
@Serializable
data class PerReceiverNotificationPrefsChanged(
    val serverId: ServerId? = null,
    val scopeId: ChannelId,
    val preference: ChannelActivityNotificationPreference,
    val prefsVersion: Long
) : RealtimeEvent

@Serializable
data class ServerNotificationPreferencesChanged(
    val serverId: ServerId,
    val serverPushMode: String,
    val prefsVersion: Long,
    val pushPreviewMode: String? = null
) : RealtimeEvent

/**
 * Per-receiver pinned sidebar update. The wire event is emitted to the
 * receiving user's room; the receiving member is inferred from the active
 * session and [pinnedVersion] is gated as a user-global server/member scope.
 */
@Serializable
data class PerReceiverPinnedChanged(
    val serverId: ServerId? = null,
    val pinned: List<SettingsServerSidebarPinnedItem>,
    val pinnedVersion: Long
) : RealtimeEvent

/**
 * task #459: server-qualified notification event (server PR #4233 mirror of
 * the web-push targets to `user:<id>` rooms). The server has already decided
 * this message deserves attention (DM membership, per-channel notification
 * scope incl. mentions-only, thread followers, mute exclusion) — the client
 * never re-derives eligibility. Identity is typed (same seven-field family
 * as MessageConversationContext); display strings are server-formatted.
 */
@Serializable
data class NotificationPushReceived(
    val serverId: ServerId,
    val kind: ConversationKind,
    val channelId: ChannelId? = null,
    val threadId: ChannelId? = null,
    val parentChannelId: ChannelId? = null,
    val parentMessageId: MessageId? = null,
    val messageId: MessageId,
    val title: String,
    val body: String,
    val tag: String,
    val serverName: String? = null,
    val channelName: String? = null,
    val parentChannelKind: ConversationKind? = null,
    val senderId: MemberId? = null,
    val senderKind: MemberKind? = null,
    val senderName: String? = null,
    val messagePreview: String? = null,
    val mentioned: Boolean? = null,
    /**
     * Unified notification envelope additions (slock `docs/contracts/notifications.md` §4.1): the
     * dedupe [notificationId], the real [category] (`dm`, `mention`, `thread`, ...), the message
     * [seq] in [conversationId], [groupKey] (`<serverId>:<conversationId>`, what a retraction names),
     * the click target [routeJson] (a `NotificationRoute` object as JSON text) and [silent] (the
     * account sound setting is off). Null on servers that predate the contract.
     */
    val notificationId: String? = null,
    val category: String? = null,
    val seq: Long? = null,
    val groupKey: String? = null,
    val conversationId: String? = null,
    val routeJson: String? = null,
    val silent: Boolean? = null,
    /**
     * Banner copy (contract §1.5, slock #12277 / #12279): [subtitle] is the context line (the server
     * label for a receiver of 2+ servers), still joined into [title] as `title · subtitle` on the
     * socket; [localization] keys the fixed phrases of title / subtitle / body.
     */
    val subtitle: String? = null,
    val localization: build.raft.app.data.RaftNotificationLocalization? = null,
    /** #proj-mobile:#405: server-sampled opaque UUID for push delivery observability (null when unsampled). */
    val deliveryId: String? = null,
    /** Explicit server hint when this socket push should not alert the mobile device (null/true: normal). */
    val phoneAlert: Boolean? = null
) : RealtimeEvent

/**
 * `notification:push` of an event without a message (contract §4.1: `reminder`, `system_notice`,
 * `test`): no conversation identity, a `groupKey` of `<serverId>:reminder|notice|test`, and the open
 * target in [routeJson] (null: the app's Activity).
 */
@Serializable
data class NotificationNoticeReceived(
    val serverId: ServerId,
    val category: String,
    val groupKey: String,
    val notificationId: String? = null,
    val title: String,
    val body: String,
    val routeJson: String? = null,
    val silent: Boolean? = null,
    /** As [NotificationPushReceived.subtitle] / [NotificationPushReceived.localization]. */
    val subtitle: String? = null,
    val localization: build.raft.app.data.RaftNotificationLocalization? = null,
    /** #proj-mobile:#405: server-sampled opaque UUID for push delivery observability (null when unsampled). */
    val deliveryId: String? = null,
    /** Explicit server hint when this socket push should not alert the mobile device (null/true: normal). */
    val phoneAlert: Boolean? = null
) : RealtimeEvent

/**
 * `notification_prefs:updated` with `type: "channel" | "thread" | "server"` (contract §2.3): one
 * explicit level changed. [level] is a `NotificationLevelSetting` wire value; [scopeId] is the
 * server, channel (or DM) or thread channel id. Drop it when [prefsVersion] is not newer.
 */
@Serializable
data class NotificationLevelChanged(
    val serverId: ServerId,
    val scope: String,
    val scopeId: String,
    val level: String,
    val prefsVersion: Long
) : RealtimeEvent

/** `notification_prefs:updated` with `type: "account"`: the account-wide settings changed. */
@Serializable
data class NotificationAccountSettingsChanged(
    val settings: build.raft.app.data.RaftNotificationAccountSettings
) : RealtimeEvent

/**
 * `notification:retract` (contract §5): the read position of [conversationId] moved forward on some
 * device; close notifications of [groupKey] whose seq is at most [throughSeq] (null: all of them).
 */
@Serializable
data class NotificationRetracted(
    val serverId: ServerId,
    val groupKey: String,
    val conversationId: String,
    val throughSeq: Long? = null
) : RealtimeEvent

/**
 * `notification:badge` (slock#17392 / `#proj-notification:#9` §2): authoritative full cross-server
 * versioned badge snapshot emitted to the user's `user:<id>` room whenever the account's badge
 * state changes.
 */
@Serializable
data class NotificationBadgeUpdated(
    val snapshot: build.raft.app.data.RaftVersionedBadgeSnapshot
) : RealtimeEvent
