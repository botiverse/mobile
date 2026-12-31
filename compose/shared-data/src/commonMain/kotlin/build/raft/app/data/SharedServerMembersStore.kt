package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.toRaftAvatarLabel
import build.raft.app.listedForMembersReader
import build.raft.app.listedForMembersReaderRole
import build.raft.app.membersShowGuests
import build.raft.app.isConversationAccessLost
import build.raft.app.base.putIfAbsent
import build.raft.app.parseExternalAgentTimestampOrNull
import build.raft.app.model.AvatarReference
import build.raft.app.model.appAvatarWireValueOrNull
import build.raft.app.composerMentionHandle
import build.raft.app.externalProviderLabel
import build.raft.app.RaftBridgeProviderSlack
import build.raft.app.model.ChannelExternalMemberProfile
import build.raft.app.model.ChannelId
import build.raft.app.model.AgentAttention
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentSpawnFailure
import build.raft.app.model.AgentStatus
import build.raft.app.model.AgentToolStuck
import build.raft.app.model.AgentWakeCrashLoop
import build.raft.app.model.attentionReadinessOrNull
import build.raft.app.model.holds
import build.raft.app.model.storedStartFailureAttentionOf
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberServerRef
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.UserProfileUpdated
import build.raft.app.model.avatarSlotResolution
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.model.hidesHumanDirectoryForViewer
import build.raft.app.model.isAgentFallbackAvatarWireValue
import build.raft.app.raftAvatarDiagnosticsHash
import build.raft.app.raftAvatarDiagnosticsSource
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

enum class SharedServerMembersLoadStatus {
    Idle,
    InFlight,
    Loaded,
    Error
}

data class SharedServerMembersEntry(
    val serverId: String,
    val ownerEnvironmentId: String? = null,
    val ownerAccountId: String? = null,
    val ownerWriteGeneration: Long = 0L,
    val server: ServerSummary? = null,
    val members: List<MemberProfile> = emptyList(),
    val status: SharedServerMembersLoadStatus = SharedServerMembersLoadStatus.Idle,
    val errorCode: String? = null,
    /**
     * Data-layer plan step 3: this roster was seeded from the durable store on a cold start (or on
     * the first visit of a server in this process) and has not been revalidated yet. It paints like
     * a loaded roster but never satisfies a load from cache: the next refresh goes to the network.
     */
    val seededFromDurable: Boolean = false
) {
    // task #329: memberId -> profile index, built once per entry instance so
    // per-member read edges (status/profile flows, sync lookups) stop paying an
    // O(N) linear scan per emission across every mounted row.
    val membersById: Map<String, MemberProfile> by lazy {
        members.associateBy { it.id.value.trim() }
    }

    fun snapshotOrNull(): MemberSnapshot? =
        server?.let { MemberSnapshot(server = it, members = members) }
}

data class SharedServerChannelMembersScope(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val channelId: String
) {
    @RaftCoreInternalApi constructor(serverId: String, channelId: String) : this(
        environmentId = "local",
        accountId = "local",
        serverId = serverId,
        channelId = channelId
    )
}

@RaftCoreInternalApi data class SharedServerChannelMembersOwnerBinding(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val writeGeneration: Long
) {
    fun scope(channelId: ChannelId): SharedServerChannelMembersScope? {
        val cleanEnvironmentId = environmentId.normalizedChannelMembersEnvironmentId() ?: return null
        val cleanAccountId = accountId.normalizedServerMembersId() ?: return null
        val cleanServerId = serverId.normalizedServerMembersId() ?: return null
        val cleanChannelId = channelId.value.normalizedServerMembersId() ?: return null
        return SharedServerChannelMembersScope(
            environmentId = cleanEnvironmentId,
            accountId = cleanAccountId,
            serverId = cleanServerId,
            channelId = cleanChannelId
        )
    }
}

data class SharedServerChannelMembersSlice(
    val environmentId: String? = null,
    val accountId: String? = null,
    val serverId: String? = null,
    val channelId: String,
    val ownerWriteGeneration: Long = 0L,
    val members: List<MemberProfile> = emptyList(),
    val externalMembers: List<ChannelExternalMemberProfile> = emptyList(),
    val canAddMembers: Boolean = false,
    val canRemoveMembers: Boolean = false,
    /** [ChannelMemberSnapshot.canChangeMemberRoles]; false on a stored stand-in. */
    val canChangeMemberRoles: Boolean = false,
    val canAddMembersKnown: Boolean = false,
    val status: SharedServerMembersLoadStatus = SharedServerMembersLoadStatus.Idle,
    val errorCode: String? = null,
    /** [ChannelMemberSnapshot.liveActivityAgentIds] of the response this slice holds. */
    val liveActivityAgentIds: Set<String> = emptySet(),
    /**
     * The rows are the stored (offline) copy, not yet confirmed by the network: shown read-only (the
     * permission flags stay false, so no add / remove / role action) until a fresh answer replaces them.
     */
    val storedStandIn: Boolean = false,
    /**
     * When the request this slice answers started (the offline cache's clock; 0 = unknown): its stored copy
     * is written under this instant, so an older answer (another store's, or a late one) never replaces a
     * newer one on disk.
     */
    val offlineAnswerStamp: Long = 0L,
    /** [ChannelMemberSnapshot.federateChannels]; null on a stored stand-in or when the server omitted it. */
    val federateChannels: Boolean? = null,
    /**
     * True when the server permanently refused/removed this channel (non-auth 403/404 via
     * [SharedServerMembersStore.dropLostChannel]): prevents whole-server sync from repeatedly
     * refetching a channel the viewer no longer has access to.
     */
    val accessLost: Boolean = false
) {
    fun snapshotOrNull(): ChannelMemberSnapshot? =
        channelId.takeIf { it.isNotBlank() }?.let {
            ChannelMemberSnapshot(
                channelId = ChannelId(it),
                members = members,
                externalMembers = externalMembers,
                canAddMembers = canAddMembers,
                canRemoveMembers = canRemoveMembers,
                canChangeMemberRoles = canChangeMemberRoles,
                liveActivityAgentIds = liveActivityAgentIds,
                federateChannels = federateChannels
            )
        }
}

@RaftCoreInternalApi sealed interface SharedServerChannelMembersHandoff {
    data class Accepted(val slice: SharedServerChannelMembersSlice) : SharedServerChannelMembersHandoff

    data object Unavailable : SharedServerChannelMembersHandoff

    data object Rejected : SharedServerChannelMembersHandoff
}

/**
 * Screen-level snapshot signal for member profile / avatar / model-label / App Bot resolvers
 * (#proj-mobile:#553). Collected once at the screen owner so per-row reads use Compose
 * `derivedStateOf` without allocating per-row `StateFlow`/`combine` coroutines.
 */
@RaftCoreInternalApi data class SharedServerMembersProfileSnapshot(
    val state: SharedServerMembersState,
    val channelMembersOwner: SharedServerChannelMembersOwnerBinding?,
)

/**
 * Screen-level snapshot signal for agent status resolvers (#proj-mobile:#553). Collected once at
 * the screen owner so per-row status dots read via Compose `derivedStateOf` instead of spawning
 * per-row multi-way `combine`/`flatMapLatest` coroutines.
 */
@RaftCoreInternalApi data class SharedServerMemberStatusSnapshot(
    val state: SharedServerMembersState,
    val channelMembersOwner: SharedServerChannelMembersOwnerBinding?,
    val presenceOwnerSnapshot: ProcessPresenceOwnerSnapshot,
    val viewerServerRole: String?,
)

data class SharedServerMembersState(
    val entriesByServerId: Map<String, SharedServerMembersEntry> = emptyMap(),
    /**
     * Conversation/profile metadata is not server-directory membership.
     *
     * Home DM peers and channel-local members may be visible in their owning
     * conversation even when the server-wide human directory is hidden. Keep
     * those profiles available to avatar/detail resolvers without unioning them
     * into [entriesByServerId].
     */
    val profileCacheByServerId: Map<String, Map<String, MemberProfile>> = emptyMap(),
    /**
     * Member ids in [profileCacheByServerId] confirmed by an authoritative server source
     * (directory, [SharedServerMembersStore.seedProfiles], or durable roster) rather than only a
     * message-author candidate ([SharedServerMembersStore.seedProfileCandidates]). Non-authoritative
     * candidates — notably joint-channel senders from another server whose message payloads omit
     * avatars — must not shadow channel rosters, block `POST /api/actors/resolve`, or synthesize a
     * default `pixel:robot` avatar.
     */
    val authoritativeProfileCacheIdsByServerId: Map<String, Set<String>> = emptyMap(),
    val memberSuggestionSlices: Map<SharedMembersMentionScope, SharedMembersMemberSuggestionSlice> = emptyMap(),
    val channelMemberSlices: Map<SharedServerChannelMembersScope, SharedServerChannelMembersSlice> = emptyMap(),
    /**
     * Deleted agents of each server (from `GET /api/agents`, incremental sync `agent` rows with
     * `deletedAt`, or in-process [SharedServerMembersStore.markAgentDeleted]), keyed by normalized
     * server id -> agent id. Kept out of [entriesByServerId] so active rosters, pickers, search,
     * and mentions never list them, while task rows (`slock#19382`) and avatar resolvers know they
     * are deleted and keep their greyed face.
     */
    val deletedAgentProfilesByServerId: Map<String, Map<String, MemberProfile>> = emptyMap(),
    val deletedAgentIdsByServerId: Map<String, Set<String>> = emptyMap(),
) {
    @RaftCoreInternalApi data class ResolvedMemberProfile(
        val profile: MemberProfile?,
        val authoritative: Boolean
    )
    fun entryFor(serverId: ServerId): SharedServerMembersEntry? =
        entriesByServerId[serverId.value.trim()]

    fun memberSuggestionSlice(
        serverId: ServerId,
        mentionChannelId: String? = null,
        memberScopedMentions: Boolean = false,
        excludeOutsiderGuests: Boolean = false,
    ): SharedMembersMemberSuggestionSlice {
        val serverKey = serverId.value.trim()
        val channelKey = mentionChannelId.normalizedServerMembersId()
        val slice =
            memberSuggestionSlices[
                SharedMembersMentionScope(
                    serverId = serverKey,
                    mentionChannelId = channelKey,
                    memberScopedMentions = memberScopedMentions,
                    excludeOutsiderGuests = excludeOutsiderGuests,
                )
            ] ?: SharedMembersMemberSuggestionSlice()
        return if (channelKey == null && entriesByServerId[serverKey]?.server.hidesHumanDirectoryFromViewer()) {
            slice.copy(suggestions = slice.suggestions.filter { it.kind == MemberKind.Agent })
        } else {
            slice
        }
    }

    @RaftCoreInternalApi fun channelMemberSlice(
        binding: SharedServerChannelMembersOwnerBinding,
        channelId: ChannelId
    ): SharedServerChannelMembersSlice {
        val scope = binding.scope(channelId)
        val slice = scope?.let(channelMemberSlices::get)
        if (slice != null && slice.ownerWriteGeneration == binding.writeGeneration) return slice
        return SharedServerChannelMembersSlice(
            environmentId = scope?.environmentId,
            accountId = scope?.accountId,
            serverId = scope?.serverId,
            channelId = scope?.channelId ?: channelId.value.trim(),
            ownerWriteGeneration = binding.writeGeneration
        )
    }

    fun memberStatus(
        serverId: ServerId?,
        memberId: String?
    ): SharedServerMemberStatus? {
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return null
        val cleanServerId = serverId?.value.normalizedServerMembersId() ?: return null
        val entries = listOfNotNull(entriesByServerId[cleanServerId])
        val rosterMember =
            entries
                .asSequence()
                .mapNotNull { it.membersById[cleanMemberId] }
                .firstOrNull { it.kind == MemberKind.Agent }
        val member =
            rosterMember
                ?: profileCacheByServerId
                    .asSequence()
                    .filter { it.key == cleanServerId }
                    .mapNotNull { it.value[cleanMemberId] }
                    .firstOrNull { it.kind == MemberKind.Agent }
        // task #136: presence facts live ONLY in the process registry — the
        // state carries rosters; status reads go through the store's
        // registry-backed APIs (memberStatusFlow / memberStatus).
        // task #253: same seed-cache fallback as memberStatusFlow, so same policy.
        // Narrower authority though: the flow also trusts channel slices, which need
        // the store's owner binding and are unreachable from state. A slice-only
        // member is therefore suppressed here and published there.
        // Web resolveAgentDisplayState: a held agent reads why, whatever its last activity.
        member.blockedMemberStatusOrNull()?.let { return it }
        val viewerIsGuest = isGuestServerRole(entriesByServerId[cleanServerId]?.server?.role)
        return applySeedOnlyOfflinePolicy(
            resolved =
                member.toSharedServerMemberStatus(
                    presenceFact = null,
                    viewerServerId = cleanServerId,
                    viewerIsGuest = viewerIsGuest,
                    authoritativeReadiness = rosterMember != null,
                ),
            seedOnly = rosterMember == null
        )
    }

    @RaftCoreInternalApi fun resolveMemberProfile(
        serverId: ServerId?,
        memberId: String?
    ): ResolvedMemberProfile {
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return ResolvedMemberProfile(null, authoritative = false)
        val cleanServerId = serverId?.value.normalizedServerMembersId() ?: return ResolvedMemberProfile(null, authoritative = false)
        val rosterMember = entriesByServerId[cleanServerId]?.membersById?.get(cleanMemberId)
        if (rosterMember != null) return ResolvedMemberProfile(rosterMember, authoritative = true)
        val cached = profileCacheByServerId[cleanServerId]?.get(cleanMemberId)
        if (cached != null && cleanMemberId in authoritativeProfileCacheIdsByServerId[cleanServerId].orEmpty()) {
            return ResolvedMemberProfile(cached, authoritative = true)
        }
        val matchingSlices =
            channelMemberSlices
                .asSequence()
                .filter { it.key.serverId == cleanServerId }
                .map { it.value }
        val liveChannelMember =
            matchingSlices
                .filterNot { it.storedStandIn }
                .flatMap { it.members.asSequence() }
                .firstOrNull { it.id.value.trim() == cleanMemberId }
        if (liveChannelMember != null) return ResolvedMemberProfile(liveChannelMember, authoritative = true)
        val standInChannelMember =
            matchingSlices
                .filter { it.storedStandIn }
                .flatMap { it.members.asSequence() }
                .firstOrNull { it.id.value.trim() == cleanMemberId }
        val fallback =
            when {
                standInChannelMember == null -> cached
                cached == null -> standInChannelMember
                standInChannelMember.avatarSlotResolution().displayAvatarWireValue != null -> standInChannelMember
                cached.avatarSlotResolution().displayAvatarWireValue != null -> cached
                else -> standInChannelMember
            }
        return ResolvedMemberProfile(fallback, authoritative = false)
    }

    fun memberProfile(
        serverId: ServerId?,
        memberId: String?
    ): MemberProfile? = resolveMemberProfile(serverId, memberId).profile

    @RaftCoreInternalApi fun canonicalMentionHandle(
        binding: SharedServerChannelMembersOwnerBinding?,
        serverId: ServerId,
        mentionChannelId: String?,
        memberId: String?,
        fallbackChannelId: String? = null
    ): String? {
        val cleanServerId = serverId.value.normalizedServerMembersId() ?: return null
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return null
        val channelHandle =
            listOfNotNull(
                mentionChannelId.normalizedServerMembersId(),
                fallbackChannelId.normalizedServerMembersId()
            )
                .distinct()
                .asSequence()
                .mapNotNull { channelId ->
                    binding
                        ?.scope(ChannelId(channelId))
                        ?.let(channelMemberSlices::get)
                        ?.takeIf { it.ownerWriteGeneration == binding.writeGeneration }
                }
                .flatMap { slice -> slice.members.asSequence() }
                .filter { member -> member.id.value.trim() == cleanMemberId }
                .mapNotNull { member -> member.handle.canonicalServerMembersMentionHandle(member.id.value) }
                .firstOrNull()
        if (channelHandle != null) return channelHandle
        return entriesByServerId[cleanServerId]
            ?.visibleDirectoryMembers()
            ?.asSequence()
            ?.filter { member -> member.id.value.trim() == cleanMemberId }
            ?.mapNotNull { member -> member.handle.canonicalServerMembersMentionHandle(member.id.value) }
            ?.firstOrNull()
    }

    @RaftCoreInternalApi fun canonicalMentionHandle(
        serverId: ServerId,
        mentionChannelId: String?,
        memberId: String?,
        fallbackChannelId: String? = null
    ): String? =
        canonicalMentionHandle(
            binding =
                SharedServerChannelMembersOwnerBinding(
                    environmentId = "local",
                    accountId = "local",
                    serverId = serverId.value.trim(),
                    writeGeneration = 0L
                ),
            serverId = serverId,
            mentionChannelId = mentionChannelId,
            memberId = memberId,
            fallbackChannelId = fallbackChannelId
        )
}

data class SharedServerMemberStatus(
    val status: AgentStatus?,
    val presence: Presence,
    val statusLabel: String? = null,
    /** agent:activity `detailKind` behind [statusLabel]; null when unknown. */
    val detailKind: String? = null,
    /** Normalized tool name when [statusLabel] is a client-built tool label. */
    val activityToolName: String? = null,
    /** Why automatic wakes are paused, with [detailKind] `wake_crash_loop_blocked`. */
    val wakeCrashLoop: AgentWakeCrashLoop? = null,
    /** The agent is stuck on one tool call (latest agent:activity frame); null when not. */
    val toolStuck: AgentToolStuck? = null,
    /** The code of the runtime error [status] Error shows (web `activityErrorCode`, #13985); null otherwise. */
    val errorCode: AgentRuntimeErrorCode? = null,
    /** The agent's runtime id (profile `roleDescription` for agents); null for humans/unknown. */
    val runtime: String? = null,
    /** The agent's configured model id (`MemberProfile.model`), for delivery-hold plan copy; null when unknown. */
    val model: String? = null,
    /**
     * External agents carry no managed liveness; the indicator must render them
     * as external regardless of [status]/[presence]. Required (no default) so a
     * producer that forgets it fails to compile instead of silently rendering
     * an external agent with a managed green dot (task #1119).
     */
    val external: Boolean,
    /**
     * External agents only (task #410): `lastSeenAt` — the credential's last
     * use (ISO-8601), sourced from `GET /agents*` and advanced by realtime
     * `agent:seen`. Presence derives from it: online while
     * `now - lastSeenAt < 120s` (web `EXTERNAL_AGENT_ONLINE_WINDOW_MS`).
     * Null on managed members.
     */
    val lastSeenAt: String? = null,
    /**
     * No presence fact at all for this agent (realtime, roster, detail, historical, or one
     * carried over a transport advance), only its lifecycle `status: "active"`: a display-only
     * guess, shown green as "Likely online" so it reads apart from a server-sent Online
     * (artin, #triage:#97; web botiverse/slock #11642 `AgentDisplayState.likelyOnline`).
     * Produced only by [likelyOnlineMemberStatusOrNull]; never written into the registry.
     */
    val likelyOnline: Boolean = false,
    /**
     * The server runs this agent nowhere (the agent list's `blockedReason`, web
     * `AgentDisplayState.blocked`): its status says why instead of its last activity. Produced
     * only by [blockedMemberStatusOrNull], from the authoritative profile; never a presence fact.
     */
    val blocked: AgentBlockedState? = null,
    /** Live failed-start reason from `agent:activity` `spawnFailure.reason` (slock #15282). */
    val spawnFailureReason: String? = null,
    /** Live or synthesized failed-start carrier (slock #17124, #17133). */
    val spawnFailure: AgentSpawnFailure? = null,
    /** Stored failed-start reason from `GET /agents` `lastRuntimeError.spawnFailureReason` (slock #15282). */
    val lastRuntimeErrorSpawnFailureReason: String? = null,
    /** Stored failed-start message from `GET /agents` `lastRuntimeError.message` (slock #17124). */
    val lastRuntimeErrorMessage: String? = null,
    /** Raw lifecycle status (`active` / `inactive` / `stopped`) from the authoritative profile. */
    val lifecycleStatus: String? = null,
    /** True while this personal assistant is paused (`assistantPausedAt` non-blank). */
    val paused: Boolean = false,
    /** The agent's Computer id from the roster (`computer-id:` badge), for runtime sign-in checks. */
    val machineId: String? = null,
    /** The agent's Computer display name from the roster (`computer:` badge), for sign-in detail copy. */
    val machineName: String? = null,
    /** Server-composed agent readiness from `GET /api/agents` (already trimmed per viewer). */
    val readiness: AgentReadiness? = null,
    /** Why this agent needs a person on every status dot (web `AgentDisplayState.attention`, slock #17124). */
    val attention: AgentAttention? = null,
    /** Older daemon idle credential hold (`agent:activity` `credentialHold`, botiverse/slock #13276). */
    val credentialHold: AgentCredentialHoldReason? = null,
    /** The agent's Raft credential is refused and could not be renewed (`raftCredentialHold`, idle only, slock #18895). */
    val raftCredentialRefused: Boolean = false,
    /** The daemon holds this agent's deliveries on any activity or coarse state (botiverse/slock #16333). */
    val deliveryHold: AgentDeliveryHold? = null,
    /**
     * Positive count of running Workers on this agent's current Computer (`runningWorkers`,
     * botiverse/slock #16819). For another server's agent in a joint channel, normalized to 1
     * with [runningWorkersPresenceOnly] = true.
     */
    val runningWorkers: Int? = null,
    /** Another server's agent (joint channel): only presence is known, never the count. */
    val runningWorkersPresenceOnly: Boolean = false,
    /** Live service tier reported by the agent's active session (`serviceTier`, botiverse/slock #16868). */
    val serviceTier: String? = null,
    /** Live applied reasoning effort reported by the agent's active session (`appliedReasoningEffort`, botiverse/slock #18001). */
    val appliedReasoningEffort: String? = null,
    /** Human creator user id from the roster (`creator.id` when `creatorType == "user"`). */
    val creatorUserId: String? = null,
    /** True when [status] comes from a pre-reconnect carried-over presence fact rather than a fresh post-connect event. */
    val carriedOver: Boolean = false,
    /**
     * Web `AgentDisplayState.moving` (botiverse/slock #19917): true when the agent is moving to
     * another Computer or the cloud and no higher-priority live work or attention state comes first.
     */
    val moving: Boolean = false,
    /** Raw authoritative `agent.moving` flag from `/agents` or `agent:migration-updated`. */
    val agentMoving: Boolean = false,
)

/**
 * The neutral marker `memberStatusFlow` already publishes when a native reconnect retires a
 * member's pre-connect status. It exists because [Presence] cannot express Unknown.
 */
@RaftCoreInternalApi const val NeutralAgentStatusLabel = "—"

/** Raw label of [SharedServerMemberStatus.likelyOnline]; UI localizes it (`member_row_status_likely_online`). */
@RaftCoreInternalApi const val LikelyOnlineAgentStatusLabel = "Likely online"

/**
 * The display-only "Likely online" guess (artin, #triage:#97; web botiverse/slock #11642
 * `resolveAgentDisplayState`), or null when it does not apply. Call it only when the member
 * has no presence fact. It applies to a managed agent whose authoritative profile has
 * lifecycle `active` and no runtime status of its own. Lifecycle is not liveness (an
 * `active` agent can be not running), so this never feeds [normalizedAgentRuntimeStatus],
 * the roster projection, or the registry; any real fact replaces it. `stopped` stays
 * Offline through [MemberProfile.agentStatus]; an unknown or missing lifecycle keeps the
 * neutral "—"; external agents keep their `lastSeenAt` tiers; App Bots and deleted agents
 * get no guess.
 */
@RaftCoreInternalApi fun MemberProfile?.likelyOnlineMemberStatusOrNull(): SharedServerMemberStatus? {
    val member = this ?: return null
    if (member.kind != MemberKind.Agent || member.isExternal) return null
    if (!member.managedByAppInstallId.isNullOrBlank()) return null
    if (!member.agentDeletedAt.isNullOrBlank() || member.membershipStatus == "deleted") return null
    if (member.agentMoving) return null
    if (member.agentStatus != null) return null
    if (member.agentLifecycleStatus != "active") return null
    return SharedServerMemberStatus(
        status = null,
        presence = Presence.Active,
        statusLabel = LikelyOnlineAgentStatusLabel,
        runtime = member.agentRuntimeOrNull(),
        external = false,
        likelyOnline = true,
        paused = !member.assistantPausedAt.isNullOrBlank(),
        readiness = member.agentReadiness,
    )
}

/** A scoped profile plus whether it came from an authoritative record or a message-author seed. */
private data class ScopedMemberProfileResolution(
    val profile: MemberProfile?,
    val authoritative: Boolean,
    val fromRoster: Boolean
)

/**
 * What to publish for an agent backed only by a status-stripped message-author seed.
 * [Presence] has no Unknown, so [withoutVolatileStatus] must write `Presence.Offline`, and on
 * cold start that forced value reached the indicator as a definite "Offline" (task #253).
 */
@RaftCoreInternalApi enum class SeedOnlyOfflinePolicy {
    /** The pre-task-#253 behaviour: publish the forced `Presence.Offline` unchanged. */
    PublishAsOffline,

    /** Rejected candidate: keep the dot, relabel it neutral, matching the reconnect branch. */
    PublishNeutralLabel,

    /** Publish nothing until an authoritative value exists. */
    PublishNothing
}

/**
 * The shipped policy (task #253): a stripped message-author seed publishes nothing until
 * something authoritative arrives. The other arms record what the rejected candidates would
 * publish; nothing constructs a different policy.
 */
@RaftCoreInternalApi val ActiveSeedOnlyOfflinePolicy: SeedOnlyOfflinePolicy = SeedOnlyOfflinePolicy.PublishNothing

/**
 * Applies [policy] to a status that is a forced-offline seed artefact rather than an
 * observation. Anything carrying a real status, a real label, or a non-Offline presence is
 * returned untouched, so a genuinely offline agent from the roster is never rewritten.
 */
@RaftCoreInternalApi fun applySeedOnlyOfflinePolicy(
    resolved: SharedServerMemberStatus?,
    seedOnly: Boolean,
    policy: SeedOnlyOfflinePolicy = ActiveSeedOnlyOfflinePolicy
): SharedServerMemberStatus? {
    val forcedOffline =
        seedOnly &&
            resolved != null &&
            resolved.status == null &&
            resolved.statusLabel == null &&
            resolved.presence == Presence.Offline
    if (!forcedOffline) return resolved
    return when (policy) {
        SeedOnlyOfflinePolicy.PublishAsOffline -> resolved
        SeedOnlyOfflinePolicy.PublishNeutralLabel -> resolved?.copy(statusLabel = NeutralAgentStatusLabel)
        SeedOnlyOfflinePolicy.PublishNothing -> null
    }
}

private fun ServerSummary?.hidesHumanDirectoryFromViewer(): Boolean =
    this?.hidesHumanDirectoryForViewer() == true

private fun SharedServerMembersEntry.visibleDirectoryMembers(): List<MemberProfile> =
    if (server.hidesHumanDirectoryFromViewer()) {
        members.filter { it.kind == MemberKind.Agent }
    } else {
        members
    }

private fun SharedServerMembersEntry.visibleDirectoryEntry(): SharedServerMembersEntry =
    if (server.hidesHumanDirectoryFromViewer()) copy(members = visibleDirectoryMembers()) else this

/**
 * Whether [this] member belongs to another server relative to [serverKey] (e.g. a joint-channel
 * peer): explicit `inViewerServer == false`, a non-blank `serverId` differing from [serverKey], or
 * (when `inViewerServer` is absent) a non-empty `servers` list that does not contain [serverKey].
 */
private fun MemberProfile.isOtherServerFor(serverKey: String): Boolean {
    val cleanServerKey = serverKey.normalizedServerMembersId() ?: return inViewerServer == false
    if (inViewerServer == false) return true
    val memberServerId = serverId?.value.normalizedServerMembersId()
    if (memberServerId != null && memberServerId != cleanServerKey) return true
    return inViewerServer == null &&
        !servers.isNullOrEmpty() &&
        servers.none { it.id.trim() == cleanServerKey }
}

private fun MemberProfile?.readinessAttentionMemberStatusOrNull(
    presenceFact: MemberPresenceUpdated?,
): SharedServerMemberStatus? {
    val member = this ?: return null
    if (member.kind != MemberKind.Agent || member.isExternal) return null
    if (!member.managedByAppInstallId.isNullOrBlank()) return null
    if (!member.agentDeletedAt.isNullOrBlank() || member.membershipStatus == "deleted") return null
    if (!member.assistantPausedAt.isNullOrBlank()) return null
    val attentionReadiness = member.agentReadiness.attentionReadinessOrNull() ?: return null
    val runtime = member.agentRuntimeOrNull()
    return SharedServerMemberStatus(
        status = AgentStatus.Error,
        presence = Presence.Offline,
        statusLabel = presenceFact?.statusLabel,
        detailKind = presenceFact?.detailKind,
        activityToolName = presenceFact?.activityToolName,
        runtime = runtime,
        model = member.model?.trim()?.takeIf { it.isNotBlank() },
        external = false,
        spawnFailureReason = presenceFact?.spawnFailure?.reason?.trim()?.takeIf { it.isNotBlank() },
        spawnFailure = presenceFact?.spawnFailure,
        lastRuntimeErrorSpawnFailureReason = member.lastRuntimeErrorSpawnFailureReason?.trim()?.takeIf { it.isNotBlank() },
        lastRuntimeErrorMessage = member.lastRuntimeErrorMessage?.trim()?.takeIf { it.isNotBlank() },
        lifecycleStatus = member.agentLifecycleStatus?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
        paused = false,
        machineId = member.agentComputerIdOrNull(),
        machineName = member.agentComputerNameOrNull(),
        readiness = attentionReadiness,
        attention = AgentAttention.Readiness(readiness = attentionReadiness, runtimeId = runtime),
        creatorUserId = member.agentCreatorUserId?.trim()?.takeIf { it.isNotBlank() },
    )
}

private fun MemberProfile?.startFailureAttentionMemberStatusOrNull(
    presenceFact: MemberPresenceUpdated?,
    resolvedStatus: AgentStatus?,
): SharedServerMemberStatus? {
    val member = this ?: return null
    if (member.kind != MemberKind.Agent || member.isExternal) return null
    if (!member.managedByAppInstallId.isNullOrBlank()) return null
    if (!member.agentDeletedAt.isNullOrBlank() || member.membershipStatus == "deleted") return null
    if (!member.assistantPausedAt.isNullOrBlank()) return null
    if (member.agentReadiness?.state == "blocked" && member.agentReadiness.primary?.code == "computer_offline") return null
    val lifecycle = member.agentLifecycleStatus?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
    if (lifecycle == "stopped") return null
    if (resolvedStatus != null && resolvedStatus != AgentStatus.Offline) return null
    val model = member.model?.trim()?.takeIf { it.isNotBlank() }
    val failure =
        storedStartFailureAttentionOf(
            lastRuntimeErrorSpawnFailureReason = member.lastRuntimeErrorSpawnFailureReason,
            liveSpawnFailure = presenceFact?.spawnFailure,
            model = model,
        ) ?: return null
    val keptMessage = member.lastRuntimeErrorMessage?.trim()?.takeIf { it.isNotBlank() }
    return SharedServerMemberStatus(
        status = AgentStatus.Error,
        presence = Presence.Offline,
        statusLabel = presenceFact?.statusLabel?.takeIf { it.isNotBlank() } ?: keptMessage,
        detailKind = presenceFact?.detailKind?.trim()?.takeIf { it.isNotBlank() } ?: AgentActivityDetailKindRuntimeUnavailable,
        runtime = member.agentRuntimeOrNull(),
        model = model,
        external = false,
        spawnFailureReason = failure.reason,
        spawnFailure = failure,
        lastRuntimeErrorSpawnFailureReason = member.lastRuntimeErrorSpawnFailureReason?.trim()?.takeIf { it.isNotBlank() },
        lastRuntimeErrorMessage = keptMessage,
        lifecycleStatus = lifecycle,
        paused = false,
        machineId = member.agentComputerIdOrNull(),
        machineName = member.agentComputerNameOrNull(),
        readiness = member.agentReadiness,
        attention = AgentAttention.StartFailure(spawnFailure = failure),
        creatorUserId = member.agentCreatorUserId?.trim()?.takeIf { it.isNotBlank() },
    )
}

@RaftCoreInternalApi fun isGuestServerRole(role: String?): Boolean =
    role?.trim()?.equals("guest", ignoreCase = true) == true

private fun MemberProfile?.toSharedServerMemberStatus(
    presenceFact: MemberPresenceUpdated?,
    viewerServerId: String? = null,
    viewerIsGuest: Boolean = false,
    authoritativeReadiness: Boolean = true,
): SharedServerMemberStatus? {
    val resolvedLastSeenAt =
        listOfNotNull(presenceFact?.lastSeenAt, this?.lastSeenAt)
            .filter { it.isNotBlank() }
            // The newest observation wins whichever channel delivered it:
            // realtime agent:seen fact or the REST roster profile.
            .maxByOrNull { parseExternalAgentTimestampOrNull(it) ?: Long.MIN_VALUE }
    val memberMachineId = this?.agentComputerIdOrNull()
    val memberMachineName = this?.agentComputerNameOrNull()
    val memberModel = this?.model?.trim()?.takeIf { it.isNotBlank() }
    val memberPaused = !this?.assistantPausedAt.isNullOrBlank()
    val keptSpawnFailureReason = this?.lastRuntimeErrorSpawnFailureReason?.trim()?.takeIf { it.isNotBlank() }
    val keptErrorMessage = this?.lastRuntimeErrorMessage?.trim()?.takeIf { it.isNotBlank() }
    val lifecycle = this?.agentLifecycleStatus?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
    val creatorUserId = this?.agentCreatorUserId?.trim()?.takeIf { it.isNotBlank() }
    val resolvedReadiness = if (authoritativeReadiness) this?.agentReadiness else null
    val resolvedProfileDeliveryHold = if (authoritativeReadiness) this?.agentDeliveryHold else null
    val cleanViewerServerId = viewerServerId.normalizedServerMembersId()
    val otherServer =
        when {
            this == null -> false
            cleanViewerServerId != null -> isOtherServerFor(cleanViewerServerId)
            else -> inViewerServer == false
        }
    // slock #17190: both joint-channel peers and Guests see an agent's running Workers as presence-only.
    val workersPresenceOnly = otherServer || viewerIsGuest
    if (
        presenceFact != null &&
        (
            presenceFact.kind == null ||
                presenceFact.kind == MemberKind.Agent ||
                this?.kind == MemberKind.Agent
        )
    ) {
        val resolvedStatus = presenceFact.agentStatus ?: this?.agentStatus
        if (authoritativeReadiness) {
            this.readinessAttentionMemberStatusOrNull(presenceFact)?.let { return it }
            this.startFailureAttentionMemberStatusOrNull(presenceFact = presenceFact, resolvedStatus = resolvedStatus)?.let { return it }
        }
        val rawRunningWorkers = normalizeAgentRunningWorkers(presenceFact.runningWorkers)
        val resolvedRunningWorkers =
            when {
                rawRunningWorkers == null -> null
                workersPresenceOnly -> 1
                else -> rawRunningWorkers
            }
        val authoritativeMoving = authoritativeReadiness && this?.agentMoving == true
        val liveSpawnFailureReason = presenceFact.spawnFailure?.reason?.trim()?.takeIf { it.isNotBlank() }
        val movingDisplay =
            isAgentMovingDisplay(
                agentMoving = authoritativeMoving,
                status = resolvedStatus,
                external = this?.isExternal == true,
                appBot = !this?.managedByAppInstallId.isNullOrBlank(),
                deleted = !this?.agentDeletedAt.isNullOrBlank() || this?.membershipStatus == "deleted",
                paused = memberPaused,
                blocked = null,
                attention = null,
                detailKind = presenceFact.detailKind,
                runningWorkers = resolvedRunningWorkers,
                // slock #18636: no client-side untilMs expiry on server delivery holds.
                deliveryHold = presenceFact.deliveryHold,
                credentialHold = presenceFact.credentialHold,
                raftCredentialRefused = presenceFact.raftCredentialRefused,
                runtimeSignInNeeded =
                    (resolvedStatus == null || resolvedStatus == AgentStatus.Offline || resolvedStatus == AgentStatus.Disconnected) &&
                        (liveSpawnFailureReason == "runtime_login_required" || keptSpawnFailureReason == "runtime_login_required"),
                heldByOfflineComputer = resolvedReadiness.isComputerOfflineBlocked(),
            )
        return SharedServerMemberStatus(
            status = resolvedStatus,
            presence = presenceFact.presence,
            statusLabel = if (movingDisplay) MovingAgentStatusLabel else presenceFact.statusLabel,
            detailKind = presenceFact.detailKind,
            activityToolName = presenceFact.activityToolName,
            wakeCrashLoop = presenceFact.wakeCrashLoop,
            toolStuck = presenceFact.toolStuck,
            errorCode = presenceFact.errorCode,
            runtime = this?.agentRuntimeOrNull(),
            model = memberModel,
            // A presence fact never carries external-ness; it comes from the
            // authoritative profile and must survive every liveness update.
            external = this?.isExternal == true,
            lastSeenAt = resolvedLastSeenAt,
            spawnFailureReason = liveSpawnFailureReason,
            spawnFailure = presenceFact.spawnFailure,
            lastRuntimeErrorSpawnFailureReason = keptSpawnFailureReason,
            lastRuntimeErrorMessage = keptErrorMessage,
            lifecycleStatus = lifecycle,
            paused = memberPaused,
            machineId = memberMachineId,
            machineName = memberMachineName,
            readiness = resolvedReadiness,
            credentialHold = presenceFact.credentialHold,
            raftCredentialRefused = presenceFact.raftCredentialRefused,
            deliveryHold = presenceFact.deliveryHold,
            runningWorkers = resolvedRunningWorkers,
            runningWorkersPresenceOnly = resolvedRunningWorkers != null && workersPresenceOnly,
            serviceTier = normalizeAgentServiceTier(presenceFact.serviceTier),
            appliedReasoningEffort =
                normalizeAgentAppliedReasoningEffort(presenceFact.appliedReasoningEffort)
                    .takeUnless { resolvedStatus == AgentStatus.Offline || resolvedStatus == AgentStatus.Disconnected },
            creatorUserId = creatorUserId,
            moving = movingDisplay,
            agentMoving = authoritativeMoving,
        )
    }
    if (this?.kind != MemberKind.Agent) return null
    if (authoritativeReadiness) {
        readinessAttentionMemberStatusOrNull(presenceFact = null)?.let { return it }
        if (lifecycle != "active" || agentStatus == AgentStatus.Offline) {
            startFailureAttentionMemberStatusOrNull(presenceFact = null, resolvedStatus = agentStatus)?.let { return it }
        }
    }
    val rawProfileRunningWorkers =
        if (authoritativeReadiness) normalizeAgentRunningWorkers(agentRunningWorkers) else null
    val resolvedProfileRunningWorkers =
        when {
            rawProfileRunningWorkers == null -> null
            workersPresenceOnly -> 1
            else -> rawProfileRunningWorkers
        }
    val authoritativeMoving = authoritativeReadiness && agentMoving
    val profileMovingDisplay =
        isAgentMovingDisplay(
            agentMoving = authoritativeMoving,
            status = agentStatus,
            external = isExternal,
            appBot = !managedByAppInstallId.isNullOrBlank(),
            deleted = !agentDeletedAt.isNullOrBlank() || membershipStatus == "deleted",
            paused = memberPaused,
            blocked = null,
            attention = null,
            detailKind = null,
            runningWorkers = resolvedProfileRunningWorkers,
            // slock #18636: no client-side untilMs expiry on server delivery holds.
            deliveryHold = resolvedProfileDeliveryHold,
            credentialHold = null,
            raftCredentialRefused = false,
            runtimeSignInNeeded =
                (agentStatus == null || agentStatus == AgentStatus.Offline || agentStatus == AgentStatus.Disconnected) &&
                    keptSpawnFailureReason == "runtime_login_required",
            heldByOfflineComputer = resolvedReadiness.isComputerOfflineBlocked(),
        )
    return SharedServerMemberStatus(
        status = agentStatus,
        presence = presence,
        statusLabel = if (profileMovingDisplay) MovingAgentStatusLabel else null,
        runtime = agentRuntimeOrNull(),
        model = memberModel,
        external = isExternal,
        lastSeenAt = resolvedLastSeenAt,
        lastRuntimeErrorSpawnFailureReason = keptSpawnFailureReason,
        lastRuntimeErrorMessage = keptErrorMessage,
        lifecycleStatus = lifecycle,
        paused = memberPaused,
        machineId = memberMachineId,
        machineName = memberMachineName,
        readiness = resolvedReadiness,
        deliveryHold = resolvedProfileDeliveryHold,
        runningWorkers = resolvedProfileRunningWorkers,
        runningWorkersPresenceOnly = resolvedProfileRunningWorkers != null && workersPresenceOnly,
        serviceTier = if (authoritativeReadiness) normalizeAgentServiceTier(agentServiceTier) else null,
        appliedReasoningEffort =
            if (authoritativeReadiness && agentStatus != AgentStatus.Offline && agentStatus != AgentStatus.Disconnected) {
                normalizeAgentAppliedReasoningEffort(agentAppliedReasoningEffort)
            } else {
                null
            },
        creatorUserId = creatorUserId,
        moving = profileMovingDisplay,
        agentMoving = authoritativeMoving,
    )
}

/** Agent profiles carry the runtime id in `roleDescription` (see `WireAgent.toMemberProfile`). */
private fun MemberProfile.agentRuntimeOrNull(): String? =
    roleDescription?.trim()?.takeIf { kind == MemberKind.Agent && it.isNotBlank() }

internal fun MemberProfile.agentComputerIdOrNull(): String? =
    permissionBadges.firstNotNullOfOrNull { badge ->
        badge.takeIf { it.startsWith("computer-id:") }?.removePrefix("computer-id:")?.trim()?.takeIf { it.isNotBlank() }
    }

internal fun MemberProfile.agentComputerNameOrNull(): String? =
    permissionBadges.firstNotNullOfOrNull { badge ->
        badge.takeIf { it.startsWith("computer:") }?.removePrefix("computer:")?.trim()?.takeIf { it.isNotBlank() }
    }

/**
 * Server-scoped members directory shared by surfaces that need server members.
 *
 * Channel/thread member lists remain channel-scoped. This store owns the full
 * server roster request so Thread, Search, Activity, Members, and add-member
 * flows do not each issue independent `getMembers(serverId)` calls.
 */
class SharedServerMembersStore @RaftCoreInternalApi constructor(
    private val memberRepository: MemberRepository,
    private val logger: (String) -> Unit = {},
    private val processCore: ProcessServerMembersCore =
        ProcessServerMembersCore(
            fetchMembers = memberRepository::getMembers,
            fetchAgents = memberRepository::getServerAgents,
            logger = logger
        ),
    private val processOwner: suspend (ServerId) -> ProcessServerMembersOwner? = { serverId ->
        ProcessServerMembersOwner(
            environmentId = "local",
            accountId = "local",
            serverId = serverId.value
        )
    },
    private val beforeProcessPublication: suspend () -> Unit = {},
    // task #136 locked SSOT: ONE process registry, owner-scoped keys, ZERO
    // per-shell mirrors. Presence is never copied into this store's state;
    // read edges cold-combine the registry partition for the owner tuple.
    // presenceOwner resolves the partition synchronously (provider supplies a
    // lambda backed by its auth-event cache; tests get a fixed local owner).
    private val presenceRegistry: ProcessMemberPresenceRegistry = ProcessMemberPresenceRegistry(),
    private val presenceOwner: (ServerId) -> ProcessServerMembersOwner? = { serverId ->
        ProcessServerMembersOwner(
            environmentId = "local",
            accountId = "local",
            serverId = serverId.value
        )
    },
    // Read edges flatMapLatest over this flow so mounted surfaces rebind on
    // login / account switch / environment change (review blocker: resolving
    // once at flow construction froze pre-auth mounts empty forever and left
    // A→B switches subscribed to A). Test default mirrors the sync resolver.
    private val presenceOwnerFlow: (ServerId) -> Flow<ProcessServerMembersOwner?> = { serverId ->
        flowOf(presenceOwner(serverId))
    },
    /** The viewer's server role for [ServerId] (used for Guest Workers presence-only, slock #17190). */
    private val viewerServerRole: (ServerId) -> String? = { null },
    private val viewerServerRoleFlow: (ServerId) -> Flow<String?> = { serverId ->
        flowOf(viewerServerRole(serverId))
    },
    // Write binding: owner + registry write generation frozen from ONE
    // immutable auth-context snapshot (post-merge audit on PR #1054 — owner
    // and generation must never be torn apart by a concurrent auth clear;
    // the registry re-checks the generation inside its CAS). Test default
    // mirrors the sync resolver against the live registry generation.
    private val presenceWrite: (ServerId) -> ProcessPresenceWrite? = { serverId ->
        presenceOwner(serverId)?.let { owner ->
            ProcessPresenceWrite(owner, presenceRegistry.writeGeneration)
        }
    },
    // Channel-member REST snapshots are account/environment-owned facts. Keep
    // the immutable owner tuple and the auth-clear generation together so a
    // same-principal relogin cannot revive or publish a pre-clear response.
    private val channelMembersOwner: (ServerId) -> SharedServerChannelMembersOwnerBinding? = { serverId ->
        presenceWrite(serverId)?.toChannelMembersOwnerBinding()
    },
    private val channelMembersOwnerFlow: (ServerId) -> Flow<SharedServerChannelMembersOwnerBinding?> = { serverId ->
        combine(
            presenceOwnerFlow(serverId),
            presenceRegistry.writeGenerationFlow()
        ) { _, _ ->
            val serverKey = serverId.value.normalizedServerMembersId()
            serverKey?.let { cleanServerId ->
                channelMembersOwner(ServerId(cleanServerId))
                    ?.takeIf { binding -> binding.serverId == cleanServerId }
            }
        }
            .distinctUntilChanged()
    },
    /**
     * Durable avatar references (Hands dd79da45): authoritative loads record each member's rendered
     * avatar so the avatar resolvers can paint it on a cold start before the directory refetch.
     * Null keeps the store memory-only (tests, fixtures).
     */
    private val avatarRefStore: RaftMemberAvatarRefStore? = null,
    /**
     * #proj-mobile:#290: durable resolved joint-channel actors so remote senders keep their real
     * avatars on frame 1 after restart without waiting for `POST /api/actors/resolve`.
     */
    private val jointActorRefStore: RaftJointActorRefStore? = null,
    /**
     * Durable rosters (data-layer plan step 3), keyed by environment + account + server. Null keeps
     * the store memory-only (tests, fixtures).
     */
    private val durableStore: RaftServerMembersDurableStore? = null,
    /** Tenny rule 3: rosters kept in memory, least recently refreshed / written evicted first. */
    private val maxCachedServers: Int = SharedServerMembersMaxCachedServers,
    /**
     * `POST /api/actors/resolve` for joint-channel senders of the other server ([jointActors]).
     * Null (tests, fixtures) keeps the directory off: such senders keep today's fallback face.
     */
    actorResolve: (suspend (ServerId, List<ActorResolveRef>) -> ActorResolveOutcome)? = null,
    /** Where [jointActors] runs its batches; required with [actorResolve]. */
    actorResolveScope: CoroutineScope? = null,
    /**
     * Offline-first channel members (artin: everything fetched is stored locally): loaded channel slices
     * are mirrored to disk (rows only, never permission flags) and read back as a read-only stand-in. Null
     * keeps channel members memory-only (tests, fixtures).
     */
    private val channelMembersOffline: SharedChannelMembersOffline? = null,
    /**
     * Incremental sync (`mobile_sync_changes_v0`) keeps this server's roster current: humans and
     * machines through the change log, agents through the (re)connect / foreground `/agents` read.
     * The provider answers with the same decision a (re)connect takes; tests and fixtures keep it off.
     */
    private val incrementalSyncCoversRoster: (ServerId) -> Boolean = { false },
    /** Wait before the one retry of a failed reconnect roster refill ([refreshAfterPresenceTransportConnected]). */
    private val presenceRefillRetryDelay: Duration = SharedServerMembersPresenceRefillRetryDelay,
    /** Clock of [agentLiveWaitFlow]: the one the parsers stamp `AgentLiveWait.receivedAtMonotonicMs` with. */
    private val liveWaitNowMillis: () -> Long = ::agentLiveWaitNowMillis,
    /** Move-event tracker reconciling `agent:migration-updated` against overlapping `/agents` reads (slock#19917). */
    private val movingTracker: AgentMovingTracker = AgentMovingTracker(),
) {
    private val mutex = Mutex()

    /**
     * Display identities of joint-channel senders no roster of this server carries. Kept apart
     * from the member directory and profile cache: they are not members of this server and must
     * not reach member lists, mentions or status. Read only as an avatar fallback.
     */
    val jointActors: SharedJointActorDirectory? =
        if (actorResolve != null && actorResolveScope != null) {
            SharedJointActorDirectory(
                coroutineScope = actorResolveScope,
                owner = { serverId -> presenceOwner(serverId) },
                ownerFlow = { serverId -> presenceOwnerFlow(serverId) },
                knownLocally = { serverId, ref -> knowsActorLocally(serverId, ref.id) },
                resolve = actorResolve,
                refStore = jointActorRefStore,
                logger = { message -> logger("joint_actor_directory $message") },
            )
        } else {
            null
        }

    /** This server's members, agents (deleted ones too) or channel rosters already know [memberId]. */
    private fun knowsActorLocally(serverId: ServerId, memberId: String): Boolean {
        val key = serverId.value.normalizedServerMembersId() ?: return false
        val id = memberId.normalizedServerMembersId() ?: return false
        return currentAvatarMemberProfileResolution(ServerId(key), id).authoritative ||
            id in deletedAgentIdsByServerId.value[key].orEmpty() ||
            id in _state.value.deletedAgentIdsByServerId[key].orEmpty()
    }

    /**
     * Presence transport each channel slice's peer-agent presence facts were written under.
     * A reconnect rebaseline clears those facts, so a cached slice holding peer-server agents
     * must refetch (and rewrite them) instead of being served from cache. Written under [mutex];
     * immutable map so the lock-free cache probe reads a consistent snapshot.
     */
    @Volatile
    private var channelPeerPresenceTransports:
        Map<SharedServerChannelMembersScope, ProcessPresenceTransportEpoch?> = emptyMap()

    // Reconnect peer-slice refresh coalescing: server keys with a run in flight, and the newest
    // transport a trigger asked for while it ran.
    private val peerRefreshLock = SynchronizedObject()
    private val peerRefreshActive = mutableSetOf<String>()
    private val peerRefreshPending = mutableMapOf<String, ProcessPresenceTransportEpoch>()
    private val recencyLock = SynchronizedObject()
    // Server ids, least recently used first. Guarded by [recencyLock].
    private val serverRecency = LinkedHashSet<String>()
    private val publishedProcessVersionsByOwner = mutableMapOf<SharedServerChannelMembersOwnerBinding, Long>()
    // Immutable snapshots behind an atomic reference: read off-thread by the joint actor
    // directory's batch loop (knowsActorLocally) while markAgentDeleted / dropServer write it.
    private val deletedAgentIdsByServerId = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private val _state = MutableStateFlow(SharedServerMembersState())
    val state: StateFlow<SharedServerMembersState> = _state.asStateFlow()

    private val channelMembersMirror =
        channelMembersOffline?.follow(
            changes = _state.map { it.channelMemberSlices }.distinctUntilChanged(),
            current = { _state.value.channelMemberSlices },
        )

    private val channelMemberObserversLock = SynchronizedObject()
    private val activeChannelMemberObservers = mutableMapOf<SharedServerChannelMembersScope, Int>()
    private var channelMembersFreshnessCoordinator: ChannelMembersLiveRefreshCoordinator? = null
    private var channelMembersFreshnessJob: Job? = null
    private val serverMembersSilentPullGates = mutableMapOf<String, RaftFreshnessGate>()

    /**
     * Records a realtime member/presence sync on [serverId] so silent pull-to-refresh on the
     * server Members list (#proj-mobile:#512) debounces within 10 s.
     */
    @RaftCoreInternalApi fun noteServerMembersRealtimeSync(serverId: String?) {
        val clean = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(channelMemberObserversLock) {
            serverMembersSilentPullGates.getOrPut(clean) {
                RaftFreshnessGate(nowMillis = ::raftForegroundGateNowMillis, trackOutcome = true)
            }.noteRealtimeSync()
        }
    }

    /**
     * Silent pull-to-refresh on the server Members list (#proj-mobile:#512): debounced 10 s per
     * server (counting realtime pushes & prior catch-ups) and executed at [DataRequestPriority.Background].
     */
    @RaftCoreInternalApi fun requestServerMembersSilentPull(
        serverId: ServerId,
        scope: CoroutineScope,
        nowMillis: () -> Long = ::raftForegroundGateNowMillis,
        beforeRefresh: (suspend () -> Unit)? = null,
        afterRefresh: (suspend () -> Unit)? = null,
    ) {
        val clean = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val started =
            synchronized(channelMemberObserversLock) {
                val gate =
                    serverMembersSilentPullGates.getOrPut(clean) {
                        RaftFreshnessGate(nowMillis = nowMillis, trackOutcome = true)
                    }
                gate.tryStartSilentPull(clean)
            }
        if (!started) return
        scope.launch {
            var succeeded = false
            var cancelled = false
            try {
                runCatchingPreservingCancellation { beforeRefresh?.invoke() }
                val result = refreshMembers(ServerId(clean), DataRequestPriority.Background, force = true)
                succeeded = result.syncSnapshotRead() != RaftSyncSnapshotRead.Failed
                runCatchingPreservingCancellation { afterRefresh?.invoke() }
            } catch (cancellation: CancellationException) {
                cancelled = true
                throw cancellation
            } finally {
                synchronized(channelMemberObserversLock) {
                    serverMembersSilentPullGates[clean]?.onCatchUpCompleted(
                        succeeded = if (cancelled) false else succeeded,
                        visible = false,
                    )
                }
            }
        }
    }

    /**
     * Silent pull-to-refresh on a channel's Members page (#proj-mobile:#512): routes through the
     * store's [ChannelMembersLiveRefreshCoordinator] (10 s debounce + `Background` priority).
     */
    @RaftCoreInternalApi fun noteChannelMembersRealtimeSync(serverId: String?, channelId: String?) {
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cleanChannel = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val (coordinator, targetScopes) =
            synchronized(channelMemberObserversLock) {
                channelMembersFreshnessCoordinator to
                    activeChannelMemberObservers.keys.filter {
                        it.serverId == cleanServer && it.channelId == cleanChannel
                    }
            }
        val activeCoordinator = coordinator ?: return
        targetScopes.forEach { targetScope ->
            activeCoordinator.noteRealtimeSync(targetScope)
        }
    }

    @RaftCoreInternalApi fun requestChannelMembersSilentPull(serverId: String?, channelId: String?) {
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cleanChannel = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val (coordinator, targetScopes) =
            synchronized(channelMemberObserversLock) {
                channelMembersFreshnessCoordinator to
                    activeChannelMemberObservers.keys.filter {
                        it.serverId == cleanServer && it.channelId == cleanChannel
                    }
            }
        val activeCoordinator = coordinator ?: return
        targetScopes.forEach { targetScope ->
            activeCoordinator.requestSilentPull(targetScope)
        }
    }

    /**
     * Subscribes this store to [freshness] so actively observed channel member rosters
     * ([channelMemberSliceFlow]) refresh automatically on Foreground / Reconnect / NetworkRestored
     * (#wg-mobile-feedback:#274 Phase 1). Calling again replaces any prior subscription.
     */
    @RaftCoreInternalApi fun startChannelMembersFreshness(
        scope: CoroutineScope,
        freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
        nowMillis: () -> Long = ::raftForegroundGateNowMillis,
        reconnectJitterMillis: () -> Long = { reconnectRefetchJitterMillis(Random.Default) },
        liveConnectionToken: (serverId: String) -> Long? = RaftRealtimeConnectionCauses::liveConnectionToken,
    ): Job {
        val coordinator =
            ChannelMembersLiveRefreshCoordinator(
                scope = scope,
                observedScopes = ::observedChannelMemberScopes,
                hasActiveObservers = ::hasActiveChannelMemberObservers,
                refreshChannelMembers = { targetScope, _ ->
                    val owner =
                        AuthenticatedRouteOwner(
                            environmentId = targetScope.environmentId,
                            accountId = targetScope.accountId,
                            serverId = targetScope.serverId,
                        )
                    val result =
                        loadChannelMembers(
                            owner = owner,
                            channelId = ChannelId(targetScope.channelId),
                            priority = DataRequestPriority.Background,
                            force = true,
                        )
                    result.syncSnapshotRead() != RaftSyncSnapshotRead.Failed
                },
                nowMillis = nowMillis,
                reconnectJitterMillis = reconnectJitterMillis,
                liveConnectionToken = liveConnectionToken,
                logger = logger,
            )
        val job = coordinator.startFreshness(freshness)
        val (previousCoordinator, previousJob) =
            synchronized(channelMemberObserversLock) {
                val prevCoord = channelMembersFreshnessCoordinator
                val prevJob = channelMembersFreshnessJob
                channelMembersFreshnessCoordinator = coordinator
                channelMembersFreshnessJob = job
                prevCoord to prevJob
            }
        previousJob?.cancel()
        previousCoordinator?.cancelAll()
        return job
    }

    @RaftCoreInternalApi fun observedChannelMemberScopes(): Set<SharedServerChannelMembersScope> =
        synchronized(channelMemberObserversLock) { activeChannelMemberObservers.keys.toSet() }

    @RaftCoreInternalApi fun hasActiveChannelMemberObservers(scope: SharedServerChannelMembersScope): Boolean =
        synchronized(channelMemberObserversLock) { (activeChannelMemberObservers[scope] ?: 0) > 0 }

    private fun addChannelMemberObserver(scope: SharedServerChannelMembersScope) {
        synchronized(channelMemberObserversLock) {
            activeChannelMemberObservers[scope] = (activeChannelMemberObservers[scope] ?: 0) + 1
        }
    }

    private fun removeChannelMemberObserver(scope: SharedServerChannelMembersScope) {
        val unobservedCoordinator =
            synchronized(channelMemberObserversLock) {
                val next = (activeChannelMemberObservers[scope] ?: 0) - 1
                if (next <= 0) {
                    activeChannelMemberObservers.remove(scope)
                    channelMembersFreshnessCoordinator
                } else {
                    activeChannelMemberObservers[scope] = next
                    null
                }
            }
        unobservedCoordinator?.onScopeUnobserved(scope)
    }

    /** This store is gone (its shell closed): its offline mirror and freshness subscription stop. */
    @RaftCoreInternalApi fun dispose() {
        channelMembersMirror?.cancel()
        val (coordinator, job) =
            synchronized(channelMemberObserversLock) {
                val coord = channelMembersFreshnessCoordinator
                val j = channelMembersFreshnessJob
                channelMembersFreshnessCoordinator = null
                channelMembersFreshnessJob = null
                serverMembersSilentPullGates.values.forEach { it.reset() }
                serverMembersSilentPullGates.clear()
                coord to j
            }
        job?.cancel()
        coordinator?.cancelAll()
    }

    /**
     * This store holds [channelId]'s list for its current owner (and for [expectedOwner], when given): loaded
     * (never a stored stand-in that is not loading), or loading — a reload, a first load, or a cold open that
     * shows the stored stand-in while its request runs. A loading list counts as held so that a
     * `channel:members-updated` arriving meanwhile schedules a reload after it (the answer in flight may
     * predate the change) instead of dropping the stored copy with nobody reloading.
     */
    @RaftCoreInternalApi fun holdsLoadedChannel(
        serverId: ServerId,
        channelId: ChannelId,
        expectedOwner: AuthenticatedRouteOwner? = null,
    ): Boolean {
        val scope = currentChannelScope(serverId, channelId, expectedOwner) ?: return false
        val binding = currentChannelMembersOwner(ServerId(scope.serverId)) ?: return false
        val slice = _state.value.channelMemberSlices[scope]?.takeIf { it.ownerWriteGeneration == binding.writeGeneration }
        return slice != null && slice.isHeldForMembersUpdated()
    }

    /** The channels of [serverId] this store holds (see [holdsLoadedChannel]) for its current owner. */
    @RaftCoreInternalApi fun heldChannelIds(serverId: ServerId, expectedOwner: AuthenticatedRouteOwner? = null): Set<String> {
        val binding = currentChannelMembersOwner(serverId) ?: return emptySet()
        if (expectedOwner != null && !binding.matches(expectedOwner)) return emptySet()
        return _state.value.channelMemberSlices
            .asSequence()
            .filter { (scope, slice) ->
                scope.matches(binding) && slice.ownerWriteGeneration == binding.writeGeneration && slice.isHeldForMembersUpdated()
            }
            .map { (scope, _) -> scope.channelId }
            .toSet()
    }

    /**
     * The channels of [serverId] with a stored list for this store's current owner; null when this store has
     * no owner for the server (or no offline mirror): another store must answer.
     */
    @RaftCoreInternalApi suspend fun storedChannelIds(serverId: ServerId, expectedOwner: AuthenticatedRouteOwner? = null): Set<String>? {
        val offline = channelMembersOffline ?: return null
        val binding = currentChannelMembersOwner(serverId) ?: return null
        if (expectedOwner != null && !binding.matches(expectedOwner)) return null
        return offline.storedChannelIds(binding.environmentId, binding.accountId, binding.serverId).toSet()
    }

    // Channel reloads asked by realtime `channel:members-updated`: scope -> "another one asked meanwhile".
    private val channelReloadLock = SynchronizedObject()
    private val channelReloads = mutableMapOf<SharedServerChannelMembersScope, Boolean>()

    /**
     * Reloads [channelId]'s list (realtime `channel:members-updated`). A burst coalesces: an event that
     * arrives while a reload runs schedules exactly one more after it, so the last change is never missed.
     * Every reload is pinned to the owner (account) the list was held for: after an account switch it is
     * refused, never sent for the new account.
     */
    @RaftCoreInternalApi suspend fun reloadLoadedChannel(
        serverId: ServerId,
        channelId: ChannelId,
        expectedOwner: AuthenticatedRouteOwner? = null,
    ) {
        if (!holdsLoadedChannel(serverId, channelId, expectedOwner)) return
        val scope = currentChannelScope(serverId, channelId, expectedOwner) ?: return
        val owner = AuthenticatedRouteOwner(environmentId = scope.environmentId, accountId = scope.accountId, serverId = scope.serverId)
        val starts =
            synchronized(channelReloadLock) {
                if (scope in channelReloads) {
                    channelReloads[scope] = true
                    false
                } else {
                    channelReloads[scope] = false
                    true
                }
            }
        if (!starts) return
        try {
            while (true) {
                loadChannelMembers(owner, ChannelId(scope.channelId), DataRequestPriority.Background, force = true)
                val again =
                    synchronized(channelReloadLock) {
                        (channelReloads[scope] == true).also { again ->
                            if (again) channelReloads[scope] = false else channelReloads.remove(scope)
                        }
                    }
                if (!again) break
                // The queued reload only while the list is still held: a lost channel (403 / 404 dropped it), a
                // failure, or an account switch meanwhile ends it (no second request, no re-created slice).
                if (!holdsLoadedChannel(ServerId(scope.serverId), ChannelId(scope.channelId), owner)) {
                    synchronized(channelReloadLock) { channelReloads.remove(scope) }
                    break
                }
            }
        } catch (error: Throwable) {
            // Failed / cancelled: the next event starts afresh.
            synchronized(channelReloadLock) { channelReloads.remove(scope) }
            throw error
        }
    }

    /**
     * Drops [channelId]'s stored list (no store holds it; the viewer may no longer belong to it). False when
     * this store has no owner for the server, or not [expectedOwner] (another store must do it).
     */
    @RaftCoreInternalApi suspend fun forgetStoredChannel(
        serverId: ServerId,
        channelId: ChannelId,
        expectedOwner: AuthenticatedRouteOwner? = null,
    ): Boolean {
        val scope = currentChannelScope(serverId, channelId, expectedOwner) ?: return false
        val offline = channelMembersOffline ?: return false
        offline.forget(scope)
        return true
    }

    private fun currentChannelScope(
        serverId: ServerId,
        channelId: ChannelId,
        expectedOwner: AuthenticatedRouteOwner?,
    ): SharedServerChannelMembersScope? =
        currentChannelScope(serverId, channelId)?.takeIf { scope ->
            expectedOwner == null ||
                (scope.environmentId == expectedOwner.environmentId &&
                    scope.accountId == expectedOwner.accountId &&
                    scope.serverId == expectedOwner.serverId)
        }

    private fun currentChannelScope(serverId: ServerId, channelId: ChannelId): SharedServerChannelMembersScope? {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return null
        val channelKey = channelId.value.normalizedServerMembersId() ?: return null
        return currentChannelMembersOwner(ServerId(serverKey))?.scope(ChannelId(channelKey))
    }

    // task #136 read edges: state carries wire-truth rosters ONLY; presence
    // is baked in AT READ TIME from the process registry's owner partition —
    // flows combine the partition flow, sync reads bake the current snapshot.
    // No presence copy ever sits in state, so no roster write can clobber it.
    private fun presenceFactsNow(serverId: ServerId): Map<String, MemberPresenceUpdated> =
        presenceOwner(serverId)?.let(presenceRegistry::current).orEmpty()

    /** Returns a profile only while it is still active in this server. */
    /**
     * The last authoritative avatar wire value persisted for [memberId] in [serverId], or null. Read
     * only as a fallback while the in-memory directory has no avatar for the member yet.
     */
    fun durableMemberAvatarWireValue(serverId: ServerId?, memberId: String?): String? {
        val refStore = avatarRefStore ?: return null
        val serverKey = serverId?.value?.normalizedServerMembersId() ?: return null
        // Retired Gravatar (`gravatar:<hash>`) and human pixel (`pixel-human:...`) values saved in older caches are no avatar.
        return refStore.avatarWireValue(serverKey, memberId, avatarRefOwnerKey(serverKey))?.appAvatarWireValueOrNull()
    }

    /** `environment|account` of the current auth binding for [serverKey], or null when not bound. */
    private fun avatarRefOwnerKey(serverKey: String): String? =
        presenceOwner(ServerId(serverKey))
            ?.takeIf { owner -> owner.serverId.trim() == serverKey }
            ?.let { owner -> "${owner.environmentId.trim()}|${owner.accountId.trim()}" }

    fun memberProfile(serverId: ServerId, memberId: String): MemberProfile? {
        val cleanServerId = serverId.value.normalizedServerMembersId() ?: return null
        val profile = _state.value.memberProfile(serverId, memberId) ?: return null
        return profile.takeUnless { it.isDeletedAgentProfile(cleanServerId) }
    }

    /**
     * The agents archived on [serverId] in this process ([markAgentDeleted], i.e. a successful
     * [deleteAgent]). The roster drops them itself; this is for a screen that also lists rows of
     * its own outside the roster (the Members page's just-created agents), so an archived agent
     * leaves at once there too -- web `deleteAgent` marks the agent and every list drops it.
     */
    fun deletedAgentIdsFlow(serverId: ServerId): Flow<Set<String>> {
        val serverKey = serverId.value.trim()
        return deletedAgentIdsByServerId.map { it[serverKey].orEmpty() }.distinctUntilChanged()
    }

    fun deletedAgentIds(serverId: ServerId): Set<String> =
        deletedAgentIdsByServerId.value[serverId.value.trim()].orEmpty()

    /**
     * Whether [memberId] is a known deleted agent on [serverId] (from `GET /api/agents`
     * `deletedAt`, incremental sync `agent` rows, or in-process [markAgentDeleted]).
     */
    @RaftCoreInternalApi fun isDeletedAgent(serverId: ServerId?, memberId: String?): Boolean {
        val cleanServerId = serverId?.value.normalizedServerMembersId() ?: return false
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return false
        if (cleanMemberId in deletedAgentIdsByServerId.value[cleanServerId].orEmpty()) return true
        val current = _state.value
        if (cleanMemberId in current.deletedAgentIdsByServerId[cleanServerId].orEmpty()) return true
        if (cleanMemberId in current.deletedAgentProfilesByServerId[cleanServerId].orEmpty()) return true
        val profile = currentScopedMemberProfileResolution(ServerId(cleanServerId), cleanMemberId).profile
        return profile?.kind == MemberKind.Agent &&
            (!profile.agentDeletedAt.isNullOrBlank() || profile.membershipStatus.equals("deleted", ignoreCase = true))
    }

    @RaftCoreInternalApi fun isDeletedAgentFlow(serverId: ServerId?, memberId: String?): Flow<Boolean> {
        val cleanServerId = serverId?.value.normalizedServerMembersId()?.let(::ServerId) ?: return flowOf(false)
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return flowOf(false)
        return combine(state, deletedAgentIdsFlow(cleanServerId), channelMembersOwnerFlow(cleanServerId)) { _, _, _ ->
            isDeletedAgent(cleanServerId, cleanMemberId)
        }.distinctUntilChanged()
    }

    /** Records deleted agent rows (e.g. from incremental sync `GET /api/sync/changes`). */
    @RaftCoreInternalApi suspend fun recordDeletedAgents(
        serverId: ServerId,
        deletedAgents: List<MemberProfile>,
    ) {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return
        mutex.withLock {
            mergeDeletedAgentsIntoState(serverKey, deletedAgents)
        }
    }

    /**
     * Presence-free member directory entry for [serverId]. Use this for callers that only read
     * handles, display names, or roles (e.g. mention/read-receipt directories or DM context
     * resolution) so agent activity/presence ticks do not recompose them.
     */
    fun currentServerDirectoryEntry(serverId: ServerId): SharedServerMembersEntry =
        state.value.entryFor(serverId)
            ?.visibleDirectoryEntry()
            ?: SharedServerMembersEntry(serverId = serverId.value.trim())

    fun serverDirectoryEntryFlow(serverId: ServerId): Flow<SharedServerMembersEntry> =
        state
            .map { current ->
                current.entryFor(serverId)
                    ?.visibleDirectoryEntry()
                    ?: SharedServerMembersEntry(serverId = serverId.value.trim())
            }
            .distinctUntilChanged()

    fun serverMembersEntryFlow(serverId: ServerId): Flow<SharedServerMembersEntry> {
        val entryFlow = serverDirectoryEntryFlow(serverId)
        val factsFlow =
            presenceOwnerFlow(serverId).flatMapLatest { owner ->
                owner?.let { presenceRegistry.factsFlow(it) } ?: flowOf(emptyMap())
            }
        return combine(entryFlow, factsFlow) { entry, facts ->
            if (facts.isEmpty()) entry
            else entry.copy(members = entry.members.withServerMemberPresenceFacts(facts))
        }.distinctUntilChanged()
    }

    /**
     * Live agent activity (Web `liveAgentActivityStore`, fed in `socketBridge` by `agent:activity`
     * and `agent:activity_state`): this server's agents whose presence fact says thinking or
     * working, with their name and face from what the app knows of the server's members. Read
     * from the same registry partition as every status light; no request of its own. Left out,
     * as on the Web: an agent the app has no profile for, another server's agent (a joint
     * channel's peer), an external agent (its presence is a last-seen time) and an App Bot.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun workingAgentsFlow(serverId: ServerId): Flow<List<RaftWorkingAgent>> {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return flowOf(emptyList())
        val scopedServerId = ServerId(serverKey)
        val factsFlow =
            presenceOwnerFlow(scopedServerId).flatMapLatest { owner ->
                owner?.let { presenceRegistry.factsFlow(it) } ?: flowOf(emptyMap())
            }
        return combine(state, factsFlow) { _, facts ->
            val working = facts.filterValues { it.agentStatus.isLiveWork() }
            if (working.isEmpty()) return@combine emptyList()
            val profiles = currentKnownMemberProfilesById(scopedServerId)
            working.mapNotNull { (memberId, fact) ->
                val profile = profiles[memberId.trim()] ?: return@mapNotNull null
                val otherServer = profile.isOtherServerFor(serverKey)
                if (
                    profile.kind != MemberKind.Agent ||
                    profile.isExternal ||
                    !profile.managedByAppInstallId.isNullOrBlank() ||
                    !profile.agentDeletedAt.isNullOrBlank() ||
                    profile.isDeletedAgentProfile(serverKey) ||
                    otherServer
                ) {
                    return@mapNotNull null
                }
                RaftWorkingAgent(
                    agentId = memberId.trim(),
                    name = profile.displayName.ifBlank { profile.handle },
                    avatarWireValue = profile.avatarWireValueForRenderedAvatar(),
                    status = fact.agentStatus ?: return@mapNotNull null,
                )
            }
        }.distinctUntilChanged()
    }

    /**
     * Local agents busy only through their Workers (Web `selectWorkerBusyAgentsKey`, botiverse/slock
     * #16819): online with `runningWorkers > 0`, and no higher-priority state (external, App Bot,
     * deleted, other server, paused, blocked, holding readiness, active delivery hold, or idle
     * credential hold). Merged ONLY into the workspace Working now summary — never into
     * [workingAgentsFlow] so a channel's "working here" line never counts Workers.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun workerBusyAgentsFlow(serverId: ServerId): Flow<List<RaftWorkingAgent>> {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return flowOf(emptyList())
        val scopedServerId = ServerId(serverKey)
        val factsFlow =
            presenceOwnerFlow(scopedServerId).flatMapLatest { owner ->
                owner?.let { presenceRegistry.factsFlow(it) } ?: flowOf(emptyMap())
            }
        return combine(state, factsFlow, viewerServerRoleFlow(scopedServerId)) { snapshot, facts, role ->
            val viewerIsGuest =
                isGuestServerRole(role?.takeIf { it.isNotBlank() } ?: snapshot.entriesByServerId[serverKey]?.server?.role)
            val profiles = currentKnownMemberProfilesById(scopedServerId)
            facts.mapNotNull { (memberId, fact) ->
                if (fact.agentStatus != AgentStatus.Online) return@mapNotNull null
                val count = normalizeAgentRunningWorkers(fact.runningWorkers) ?: return@mapNotNull null
                if (fact.credentialHold != null) return@mapNotNull null
                if (fact.raftCredentialRefused) return@mapNotNull null
                // slock #18636: the server's hold record is the sole source of truth (no client-side expiry).
                if (fact.deliveryHold != null) return@mapNotNull null
                val profile = profiles[memberId.trim()] ?: return@mapNotNull null
                val otherServer = profile.isOtherServerFor(serverKey)
                if (
                    profile.kind != MemberKind.Agent ||
                    profile.isExternal ||
                    !profile.managedByAppInstallId.isNullOrBlank() ||
                    !profile.agentDeletedAt.isNullOrBlank() ||
                    profile.isDeletedAgentProfile(serverKey) ||
                    otherServer ||
                    !profile.assistantPausedAt.isNullOrBlank() ||
                    profile.blockedMemberStatusOrNull() != null ||
                    profile.agentReadiness?.holds() == true
                ) {
                    return@mapNotNull null
                }
                RaftWorkingAgent(
                    agentId = memberId.trim(),
                    name = profile.displayName.ifBlank { profile.handle },
                    avatarWireValue = profile.avatarWireValueForRenderedAvatar(),
                    status = AgentStatus.Online,
                    runningWorkers = if (viewerIsGuest) 1 else count,
                    runningWorkersPresenceOnly = viewerIsGuest,
                )
            }
        }.distinctUntilChanged()
    }

    @RaftCoreInternalApi fun currentServerMembersEntry(owner: AuthenticatedRouteOwner): SharedServerMembersEntry {
        val normalizedOwner = owner.normalizedOrNull()
            ?: return SharedServerMembersEntry(serverId = owner.serverId.trim())
        val serverId = ServerId(normalizedOwner.serverId)
        val binding = currentDirectoryOwnerBinding(serverId)
            ?.takeIf { it.matches(normalizedOwner) }
            ?: return normalizedOwner.emptyServerMembersEntry()
        return _state.value.entryFor(serverId)
            ?.takeIf { it.matches(binding) }
            ?.visibleDirectoryEntry()
            ?: normalizedOwner.emptyServerMembersEntry(binding.writeGeneration)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @RaftCoreInternalApi fun serverMembersEntryFlow(owner: AuthenticatedRouteOwner): Flow<SharedServerMembersEntry> {
        val normalizedOwner = owner.normalizedOrNull()
            ?: return flowOf(SharedServerMembersEntry(serverId = owner.serverId.trim()))
        val serverId = ServerId(normalizedOwner.serverId)
        return channelMembersOwnerFlow(serverId)
            .flatMapLatest { binding ->
                if (binding == null || !binding.matches(normalizedOwner)) {
                    flowOf(normalizedOwner.emptyServerMembersEntry())
                } else {
                    state.map { current ->
                        current.entryFor(serverId)
                            ?.takeIf { it.matches(binding) }
                            ?.visibleDirectoryEntry()
                            ?: normalizedOwner.emptyServerMembersEntry(binding.writeGeneration)
                    }
                }
            }
            .distinctUntilChanged()
    }

    /** The value [serverMembersEntryFlow] (server-keyed) emits first; seeds a page's first frame. */
    fun currentServerMembersEntry(serverId: ServerId): SharedServerMembersEntry {
        val entry =
            _state.value.entryFor(serverId)?.visibleDirectoryEntry()
                ?: return SharedServerMembersEntry(serverId = serverId.value.trim())
        val facts = presenceFactsNow(serverId)
        return if (facts.isEmpty()) entry else entry.copy(members = entry.members.withServerMemberPresenceFacts(facts))
    }

    /** The value [channelMemberSliceFlow] (server-keyed) emits first; seeds a page's first frame. */
    fun currentChannelMemberSlice(
        serverId: ServerId,
        channelId: ChannelId
    ): SharedServerChannelMembersSlice {
        val binding =
            currentChannelMembersOwner(serverId)
                ?: return SharedServerChannelMembersSlice(
                    serverId = serverId.value.trim(),
                    channelId = channelId.value.trim()
                )
        return _state.value.channelMemberSlice(binding, channelId)
    }

    fun currentServerMembers(serverId: ServerId): List<MemberProfile> =
        _state.value.entryFor(serverId)?.visibleDirectoryMembers().orEmpty()
            .withServerMemberPresenceFacts(presenceFactsNow(serverId))

    /** Whether this server's reader sees guests in the directory (owner/admin, [membersShowGuests]). */
    private fun showsGuestsInDirectory(serverKey: String): Boolean =
        membersShowGuests(_state.value.entryFor(ServerId(serverKey))?.server?.role)

    /** The directory part of the `@` list: [currentServerMembers] under the Members page's guest rule. */
    private fun mentionDirectoryMembers(serverKey: String): List<MemberProfile> =
        currentServerMembers(ServerId(serverKey))
            .listedForMembersReaderRole(_state.value.entryFor(ServerId(serverKey))?.server?.role)

    /** A guest this reader may not see in the directory: out of the channel, it leaves the `@` list. */
    private fun hiddenFromDirectoryReader(
        serverKey: String,
        memberKey: String,
        excludeOutsiderGuests: Boolean = false,
    ): Boolean {
        if (!excludeOutsiderGuests && showsGuestsInDirectory(serverKey)) return false
        val member = currentKnownMemberProfilesById(ServerId(serverKey))[memberKey] ?: return false
        return !member.listedForMembersReader(showGuests = false)
    }

    fun currentServerMemberCount(serverId: ServerId): Int =
        currentServerMembers(serverId).size

    fun currentServerMemberProfilesById(serverId: ServerId): Map<String, MemberProfile> =
        currentServerMembers(serverId)
            .filter { it.id.value.trim().isNotBlank() }
            .associateBy { it.id.value.trim() }

    /** Profiles already disclosed by an owning conversation or directory response. */
    fun currentKnownMemberProfilesById(serverId: ServerId): Map<String, MemberProfile> =
        buildMap {
            currentServerMembers(serverId).forEach { member ->
                member.id.value.trim().takeIf { it.isNotBlank() }?.let { put(it, member) }
            }
            currentOwnerChannelMemberSlices(serverId)
                .asSequence()
                .flatMap { it.members.asSequence() }
                .forEach { member ->
                    member.id.value.trim().takeIf { it.isNotBlank() }?.let { put(it, member) }
                }
            _state.value.profileCacheByServerId[serverId.value.trim()].orEmpty().forEach { (memberId, member) ->
                putIfAbsent(memberId, member)
            }
        }

    fun currentMemberProfile(
        serverId: ServerId,
        memberId: String?
    ): MemberProfile? {
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return null
        return currentScopedMemberProfile(serverId, cleanMemberId)
    }

    /**
     * Account- and server-fenced candidate lookup for [RaftKnownEntityResolver]: returns [memberId]'s
     * active profile on [serverId] only when this store's live auth binding for [serverId] belongs to
     * [accountId] (never leaking across accounts or servers, and ignoring non-authoritative message-author
     * seeds or deleted agents).
     */
    @RaftCoreInternalApi fun knownMemberCandidate(
        accountId: String,
        serverId: ServerId,
        memberId: String,
    ): MemberProfile? {
        val cleanAccountId = accountId.normalizedServerMembersId() ?: return null
        val cleanServerId = serverId.value.normalizedServerMembersId() ?: return null
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return null
        val scopedServerId = ServerId(cleanServerId)
        val binding = currentDirectoryOwnerBinding(scopedServerId) ?: return null
        if (binding.accountId != cleanAccountId || binding.serverId != cleanServerId) return null
        val currentState = _state.value
        val rosterProfile =
            currentState.entryFor(scopedServerId)
                ?.takeIf { entry ->
                    entry.ownerAccountId == null ||
                        entry.ownerAccountId.normalizedServerMembersId() == cleanAccountId
                }
                ?.membersById
                ?.get(cleanMemberId)
        val sliceProfile =
            if (rosterProfile == null) {
                currentOwnerChannelMemberSlices(scopedServerId)
                    .asSequence()
                    .filterNot { it.storedStandIn }
                    .flatMap { it.members.asSequence() }
                    .firstOrNull { it.id.value.trim() == cleanMemberId }
            } else {
                null
            }
        val cachedProfile =
            if (rosterProfile == null && sliceProfile == null) {
                currentState.profileCacheByServerId[cleanServerId]
                    ?.get(cleanMemberId)
                    ?.takeIf { cleanMemberId in currentState.authoritativeProfileCacheIdsByServerId[cleanServerId].orEmpty() }
            } else {
                null
            }
        val resolved =
            (rosterProfile ?: sliceProfile ?: cachedProfile)
                ?.takeUnless {
                    !it.agentDeletedAt.isNullOrBlank() ||
                        it.membershipStatus.equals("deleted", ignoreCase = true) ||
                        it.isDeletedAgentProfile(cleanServerId)
                }
                ?.takeIf { profile ->
                    val profileServerId = profile.serverId?.value?.normalizedServerMembersId()
                    profileServerId == null || profileServerId == cleanServerId
                }
                ?: return null
        if (resolved.avatar != null) return resolved
        val durableAvatar =
            durableMemberAvatarWireValue(scopedServerId, cleanMemberId)
                ?.let(AvatarReference.Companion::fromWireValue)
                ?: return resolved
        return resolved.copy(avatar = durableAvatar)
    }

    private fun currentChannelMembersOwner(serverId: ServerId): SharedServerChannelMembersOwnerBinding? {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return null
        return channelMembersOwner(ServerId(serverKey))
            ?.takeIf { binding -> binding.serverId == serverKey }
    }

    private fun currentDirectoryOwnerBinding(serverId: ServerId): SharedServerChannelMembersOwnerBinding? =
        currentChannelMembersOwner(serverId)

    private fun currentOwnerChannelMemberSlices(serverId: ServerId): List<SharedServerChannelMembersSlice> {
        val binding = currentChannelMembersOwner(serverId) ?: return emptyList()
        return _state.value.channelMemberSlices
            .asSequence()
            .filter { (scope, slice) ->
                scope.matches(binding) && slice.ownerWriteGeneration == binding.writeGeneration
            }
            .map { it.value }
            .toList()
    }

    private fun currentScopedMemberProfile(
        serverId: ServerId,
        memberId: String
    ): MemberProfile? = currentScopedMemberProfileResolution(serverId, memberId).profile

    /**
     * Scoped member profile read matching [memberProfileFlow] (roster -> live channel slices ->
     * profile cache), safe to invoke synchronously inside Compose `derivedStateOf`.
     */
    @RaftCoreInternalApi fun currentScopedMemberProfileOrNull(
        serverId: ServerId?,
        memberId: String?,
    ): MemberProfile? {
        val cleanServerId = serverId?.value.normalizedServerMembersId() ?: return null
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return null
        return currentScopedMemberProfileResolution(ServerId(cleanServerId), cleanMemberId).profile
    }

    @RaftCoreInternalApi fun currentServerMembersProfileSnapshot(
        serverId: ServerId?,
    ): SharedServerMembersProfileSnapshot {
        val cleanServerId = serverId?.value.normalizedServerMembersId()?.let(::ServerId)
        return SharedServerMembersProfileSnapshot(
            state = _state.value,
            channelMembersOwner = cleanServerId?.let(::currentChannelMembersOwner),
        )
    }

    @RaftCoreInternalApi fun serverMembersProfileSnapshotFlow(
        serverId: ServerId?,
    ): Flow<SharedServerMembersProfileSnapshot> {
        val cleanServerId = serverId?.value.normalizedServerMembersId()?.let(::ServerId)
            ?: return flowOf(SharedServerMembersProfileSnapshot(state = _state.value, channelMembersOwner = null))
        return combine(state, channelMembersOwnerFlow(cleanServerId)) { snapshot, owner ->
            SharedServerMembersProfileSnapshot(state = snapshot, channelMembersOwner = owner)
        }.distinctUntilChanged()
    }

    /**
     * Resolves a scoped profile plus the provenance that tells an authoritative record apart
     * from a message-author seed, whose forced `Presence.Offline` is not an observation.
     */
    private fun currentScopedMemberProfileResolution(
        serverId: ServerId,
        memberId: String
    ): ScopedMemberProfileResolution {
        val rosterMember =
            _state.value.entryFor(serverId)
                ?.membersById
                ?.get(memberId)
        if (rosterMember != null) return ScopedMemberProfileResolution(rosterMember, authoritative = true, fromRoster = true)
        val channelMember =
            currentOwnerChannelMemberSlices(serverId)
                .asSequence()
                // A stored stand-in's rows are no authority (presence / liveness are not stored).
                .filterNot { it.storedStandIn }
                .flatMap { it.members.asSequence() }
                .firstOrNull { it.id.value.trim() == memberId }
        if (channelMember != null) return ScopedMemberProfileResolution(channelMember, authoritative = true, fromRoster = false)
        val cached = _state.value.profileCacheByServerId[serverId.value.trim()]?.get(memberId)
        return ScopedMemberProfileResolution(cached, authoritative = false, fromRoster = false)
    }

    fun currentChannelMembers(
        serverId: ServerId,
        channelId: ChannelId
    ): List<MemberProfile> {
        val binding = currentChannelMembersOwner(serverId) ?: return emptyList()
        return _state.value.channelMemberSlice(binding, channelId).members
            .withServerMemberPresenceFacts(presenceFactsNow(serverId))
    }

    @RaftCoreInternalApi fun currentChannelExternalMembers(
        serverId: ServerId,
        channelId: ChannelId
    ): List<ChannelExternalMemberProfile> {
        val binding = currentChannelMembersOwner(serverId) ?: return emptyList()
        return _state.value.channelMemberSlice(binding, channelId).externalMembers
    }

    @RaftCoreInternalApi fun currentChannelMemberSlice(
        owner: AuthenticatedRouteOwner,
        channelId: ChannelId
    ): SharedServerChannelMembersSlice {
        val normalizedOwner = owner.normalizedOrNull()
            ?: return SharedServerChannelMembersSlice(channelId = channelId.value.trim())
        val serverId = ServerId(normalizedOwner.serverId)
        val binding = currentChannelMembersOwner(serverId)
            ?.takeIf { it.matches(normalizedOwner) }
            ?: return normalizedOwner.emptyChannelMemberSlice(channelId)
        val slice = _state.value.channelMemberSlice(binding, channelId)
        return slice.copy(
            members =
                slice.members
                    .withServerMemberPresenceFacts(presenceFactsNow(serverId))
        )
    }

    @RaftCoreInternalApi fun currentChannelMembersHandoff(
        owner: AuthenticatedRouteOwner,
        channelId: ChannelId,
    ): SharedServerChannelMembersHandoff {
        val normalizedOwner = owner.normalizedOrNull()
            ?: return SharedServerChannelMembersHandoff.Rejected
        val serverId = ServerId(normalizedOwner.serverId)
        val binding = currentChannelMembersOwner(serverId)
            ?: return SharedServerChannelMembersHandoff.Unavailable
        if (!binding.matches(normalizedOwner)) return SharedServerChannelMembersHandoff.Rejected
        val scope = binding.scope(channelId)
            ?: return SharedServerChannelMembersHandoff.Rejected
        val slice = _state.value.channelMemberSlices[scope]
            ?: return SharedServerChannelMembersHandoff.Accepted(
                binding.emptyChannelMemberSlice(channelId)
            )
        if (slice.ownerWriteGeneration != binding.writeGeneration) {
            return SharedServerChannelMembersHandoff.Rejected
        }
        return SharedServerChannelMembersHandoff.Accepted(
            slice.copy(
                members = slice.members.withServerMemberPresenceFacts(presenceFactsNow(serverId))
            )
        )
    }

    fun currentCanonicalMentionHandle(
        serverId: ServerId,
        mentionChannelId: String?,
        memberId: String?,
        fallbackChannelId: String? = null
    ): String? =
        _state.value.canonicalMentionHandle(
            binding = currentChannelMembersOwner(serverId),
            serverId = serverId,
            mentionChannelId = mentionChannelId,
            fallbackChannelId = fallbackChannelId,
            memberId = memberId
        )

    fun currentServerMembersContent(
        serverId: ServerId,
        fallbackServer: ServerSummary? = null
    ): MemberSnapshot? {
        val entry = _state.value.entryFor(serverId)
        val server = entry?.server ?: fallbackServer ?: return null
        return MemberSnapshot(
            server = server,
            members = entry?.visibleDirectoryMembers().orEmpty().withServerMemberPresenceFacts(presenceFactsNow(serverId))
        )
    }

    fun memberSuggestionSliceFlow(
        serverId: ServerId,
        mentionChannelId: String? = null,
        memberScopedMentions: Boolean = false,
        excludeOutsiderGuests: Boolean = false,
    ): Flow<SharedMembersMemberSuggestionSlice> =
        state
            .map { current ->
                resolveMemberSuggestionSlice(
                    current = current,
                    serverId = serverId,
                    mentionChannelId = mentionChannelId,
                    memberScopedMentions = memberScopedMentions,
                    excludeOutsiderGuests = excludeOutsiderGuests,
                )
            }
            .distinctUntilChanged()

    private fun resolveMemberSuggestionSlice(
        current: SharedServerMembersState,
        serverId: ServerId,
        mentionChannelId: String? = null,
        memberScopedMentions: Boolean = false,
        excludeOutsiderGuests: Boolean = false,
    ): SharedMembersMemberSuggestionSlice {
        val slice =
            current.memberSuggestionSlice(
                serverId = serverId,
                mentionChannelId = mentionChannelId,
                memberScopedMentions = memberScopedMentions,
                excludeOutsiderGuests = excludeOutsiderGuests,
            )
        if (
            slice.suggestions.isNotEmpty() ||
            slice.status == SharedMembersLoadStatus.Loaded ||
            slice.status == SharedMembersLoadStatus.Error
        ) {
            return slice
        }
        val serverKey = serverId.value.trim()
        if (serverKey.isBlank()) return slice
        val normalizedChannelId = mentionChannelId.normalizedServerMembersId()
        val fallbackSuggestions =
            buildCurrentMemberSuggestions(
                suggestionScope =
                    SharedMembersMentionScope(
                        serverId = serverKey,
                        mentionChannelId = normalizedChannelId,
                        memberScopedMentions = memberScopedMentions,
                        excludeOutsiderGuests = excludeOutsiderGuests,
                    ),
                stateSnapshot = current,
            )
        if (fallbackSuggestions.isEmpty()) return slice
        val filtered =
            if (normalizedChannelId == null && current.entriesByServerId[serverKey]?.server.hidesHumanDirectoryFromViewer()) {
                fallbackSuggestions.filter { it.kind == MemberKind.Agent }
            } else {
                fallbackSuggestions
            }
        return if (filtered.isEmpty()) slice else slice.copy(suggestions = filtered)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun channelMemberSliceFlow(
        serverId: ServerId,
        channelId: ChannelId
    ): Flow<SharedServerChannelMembersSlice> =
        channelMembersOwnerFlow(serverId)
            .flatMapLatest { binding ->
                if (binding == null) {
                    flowOf(
                        SharedServerChannelMembersSlice(
                            serverId = serverId.value.trim(),
                            channelId = channelId.value.trim()
                        )
                    )
                } else {
                    val observedScope = binding.scope(channelId)
                    flow {
                        if (observedScope != null) addChannelMemberObserver(observedScope)
                        try {
                            state.map { current -> current.channelMemberSlice(binding, channelId) }.collect(::emit)
                        } finally {
                            if (observedScope != null) removeChannelMemberObserver(observedScope)
                        }
                    }
                }
            }
            .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    @RaftCoreInternalApi fun channelMemberSliceFlow(
        owner: AuthenticatedRouteOwner,
        channelId: ChannelId
    ): Flow<SharedServerChannelMembersSlice> {
        val normalizedOwner = owner.normalizedOrNull()
            ?: return flowOf(SharedServerChannelMembersSlice(channelId = channelId.value.trim()))
        val serverId = ServerId(normalizedOwner.serverId)
        return channelMembersOwnerFlow(serverId)
            .flatMapLatest { binding ->
                if (binding == null || !binding.matches(normalizedOwner)) {
                    flowOf(normalizedOwner.emptyChannelMemberSlice(channelId))
                } else {
                    val observedScope = binding.scope(channelId)
                    flow {
                        if (observedScope != null) addChannelMemberObserver(observedScope)
                        try {
                            state.map { current -> current.channelMemberSlice(binding, channelId) }.collect(::emit)
                        } finally {
                            if (observedScope != null) removeChannelMemberObserver(observedScope)
                        }
                    }
                }
            }
            .distinctUntilChanged()
    }

    // task #329: per-member read edges are memoized so a Members page mounting
    // hundreds of rows shares one upstream chain per memberId instead of each
    // row re-subscribing its own entryFlow/presence combine (O(N) flow mounts and
    // O(N) linear scans per update). Keyed on the normalized tuple; cleared with
    // the store's lifecycle (flows are cold, cached instance is just a recipe).
    private val memberReadFlowsLock = SynchronizedObject()
    private val memberStatusFlows = mutableMapOf<Pair<String, String>, Flow<SharedServerMemberStatus?>>()
    private val memberProfileFlows = mutableMapOf<Pair<String, String>, Flow<MemberProfile?>>()
    private val memberAvatarProfileResolutionFlows =
        mutableMapOf<Pair<String, String>, Flow<SharedServerMembersState.ResolvedMemberProfile>>()

    /**
     * Drops memoized per-member read flows. Call on session clear / account
     * switch / shell-scope release so a new owner generation never reuses a
     * recipe that was bound to a retired auth context (the flows are cold and
     * rebind through presenceOwnerFlow, but the recipe map itself must not grow
     * unbounded or leak cross-account memberIds).
     */
    fun clearScopedReadCaches() {
        synchronized(memberReadFlowsLock) {
            memberStatusFlows.clear()
            memberProfileFlows.clear()
            memberAvatarProfileResolutionFlows.clear()
        }
        // Same lifetime: resolved joint-channel senders belong to the retiring owner.
        jointActors?.clear()
    }

    fun memberStatusFlow(
        serverId: ServerId?,
        memberId: String?
    ): Flow<SharedServerMemberStatus?> {
        val cleanServerId = serverId?.value.normalizedServerMembersId()
        val cleanMemberId = memberId.normalizedServerMembersId()
        if (cleanServerId == null || cleanMemberId == null) return flowOf(null)
        return synchronized(memberReadFlowsLock) {
            memberStatusFlows.getOrPut(cleanServerId to cleanMemberId) {
                buildMemberStatusFlow(ServerId(cleanServerId), cleanMemberId)
            }
        }
    }

    private fun buildMemberStatusFlow(
        scopedServerId: ServerId,
        cleanMemberId: String
    ): Flow<SharedServerMemberStatus?> {
        // task #136: presence comes straight from the process registry's owner
        // partition — the SSOT read edge. flatMapLatest over the owner flow so
        // this mounted flow rebinds automatically on login / account switch /
        // environment change; no copy of presence ever sits in store state.
        val presenceOwnerSnapshotFlow: Flow<ProcessPresenceOwnerSnapshot> =
            presenceOwnerFlow(scopedServerId)
                .flatMapLatest { owner ->
                    owner?.let { presenceRegistry.ownerSnapshotFlow(it) }
                        ?: flowOf(ProcessPresenceOwnerSnapshot(emptyMap(), transport = null))
                }
                .distinctUntilChanged()
        val viewerIsGuestFlow: Flow<Boolean> =
            combine(viewerServerRoleFlow(scopedServerId), state) { role, snapshot ->
                isGuestServerRole(
                    role?.takeIf { it.isNotBlank() } ?: snapshot.entriesByServerId[scopedServerId.value]?.server?.role
                )
            }.distinctUntilChanged()
        return combine(
            scopedMemberProfileResolutionFlow(scopedServerId, cleanMemberId),
            presenceOwnerSnapshotFlow,
            viewerIsGuestFlow,
        ) { resolution, presenceOwnerSnapshot, viewerIsGuest ->
            memberStatusOf(
                resolution = resolution,
                presenceOwnerSnapshot = presenceOwnerSnapshot,
                memberId = cleanMemberId,
                viewerServerId = scopedServerId.value,
                viewerIsGuest = viewerIsGuest,
            )
        }.distinctUntilChanged()
    }

    /**
     * What [agentId] waits on now (`liveWait`, botiverse/slock #19834), from the same registry partition
     * as its status: a new value on every newer frame or read and whenever a shown minute turns; null
     * when it waits on nothing, the server reports nothing (an older one), or no news came for
     * [ACTIVITY_READ_STALE_SEC]. Ages run on the server's clock, never on this device's wall clock.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun agentLiveWaitFlow(serverId: ServerId?, agentId: String?): Flow<AgentLiveWaitView?> {
        val cleanServerId = serverId?.value.normalizedServerMembersId() ?: return flowOf(null)
        val cleanAgentId = agentId.normalizedServerMembersId() ?: return flowOf(null)
        return presenceOwnerFlow(ServerId(cleanServerId))
            .flatMapLatest { owner -> owner?.let { presenceRegistry.factsFlow(it) } ?: flowOf(emptyMap()) }
            .map { facts -> facts[cleanAgentId]?.liveWait }
            .distinctUntilChanged()
            .flatMapLatest { wait -> wait?.viewFlow(liveWaitNowMillis) ?: flowOf(null) }
            .distinctUntilChanged()
    }

    /** The value [agentLiveWaitFlow] emits first, read synchronously (a page's first frame). */
    fun currentAgentLiveWait(serverId: ServerId?, agentId: String?): AgentLiveWaitView? {
        val cleanServerId = serverId?.value.normalizedServerMembersId() ?: return null
        val owner = presenceOwner(ServerId(cleanServerId)) ?: return null
        return presenceRegistry.factFor(owner, agentId)?.liveWait?.viewAt(liveWaitNowMillis())
    }

    @RaftCoreInternalApi fun currentServerMemberStatusSnapshot(
        serverId: ServerId?,
    ): SharedServerMemberStatusSnapshot {
        val cleanServerId = serverId?.value.normalizedServerMembersId()?.let(::ServerId)
        val presenceOwnerSnapshot =
            cleanServerId?.let { presenceOwner(it) }?.let(presenceRegistry::currentOwnerSnapshot)
                ?: ProcessPresenceOwnerSnapshot(emptyMap(), transport = null)
        return SharedServerMemberStatusSnapshot(
            state = _state.value,
            channelMembersOwner = cleanServerId?.let(::currentChannelMembersOwner),
            presenceOwnerSnapshot = presenceOwnerSnapshot,
            viewerServerRole = cleanServerId?.let { viewerServerRole(it) },
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @RaftCoreInternalApi fun serverMemberStatusSnapshotFlow(
        serverId: ServerId?,
    ): Flow<SharedServerMemberStatusSnapshot> {
        val cleanServerId = serverId?.value.normalizedServerMembersId()?.let(::ServerId)
            ?: return flowOf(currentServerMemberStatusSnapshot(null))
        val presenceOwnerSnapshotFlow: Flow<ProcessPresenceOwnerSnapshot> =
            presenceOwnerFlow(cleanServerId)
                .flatMapLatest { owner ->
                    owner?.let { presenceRegistry.ownerSnapshotFlow(it) }
                        ?: flowOf(ProcessPresenceOwnerSnapshot(emptyMap(), transport = null))
                }
                .distinctUntilChanged()
        return combine(
            state,
            channelMembersOwnerFlow(cleanServerId),
            presenceOwnerSnapshotFlow,
            viewerServerRoleFlow(cleanServerId),
        ) { snapshot, owner, presenceSnapshot, viewerRole ->
            SharedServerMemberStatusSnapshot(
                state = snapshot,
                channelMembersOwner = owner,
                presenceOwnerSnapshot = presenceSnapshot,
                viewerServerRole = viewerRole,
            )
        }.distinctUntilChanged()
    }

    /**
     * The value [memberStatusFlow] emits first, read synchronously, so a status dot paints the
     * cached agent status on its first frame instead of starting empty (data-layer plan step 3).
     */
    fun currentMemberStatus(
        serverId: ServerId?,
        memberId: String?
    ): SharedServerMemberStatus? {
        val cleanServerId = serverId?.value.normalizedServerMembersId() ?: return null
        val cleanMemberId = memberId.normalizedServerMembersId() ?: return null
        val scopedServerId = ServerId(cleanServerId)
        val presenceOwnerSnapshot =
            presenceOwner(scopedServerId)?.let(presenceRegistry::currentOwnerSnapshot)
                ?: ProcessPresenceOwnerSnapshot(emptyMap(), transport = null)
        val viewerIsGuest =
            isGuestServerRole(
                viewerServerRole(scopedServerId)?.takeIf { it.isNotBlank() }
                    ?: state.value.entriesByServerId[cleanServerId]?.server?.role
            )
        return memberStatusOf(
            resolution = currentScopedMemberProfileResolution(scopedServerId, cleanMemberId),
            presenceOwnerSnapshot = presenceOwnerSnapshot,
            memberId = cleanMemberId,
            viewerServerId = cleanServerId,
            viewerIsGuest = viewerIsGuest,
        )
    }

    private fun memberStatusOf(
        resolution: ScopedMemberProfileResolution,
        presenceOwnerSnapshot: ProcessPresenceOwnerSnapshot,
        memberId: String,
        viewerServerId: String,
        viewerIsGuest: Boolean = false,
    ): SharedServerMemberStatus? {
        val member = resolution.profile
        val presenceFact = presenceOwnerSnapshot.facts[memberId]
        // Web resolveAgentDisplayState (botiverse/slock #13575, #17124): an agent its server runs
        // nowhere (revoked/too-old/retired) or whose readiness is blocked (except computer_offline)
        // reads why, before any guess or activity. Only an authoritative record carries it.
        if (resolution.authoritative) {
            member.blockedMemberStatusOrNull()?.let { return it }
            member.readinessAttentionMemberStatusOrNull(presenceFact)?.let { return it }
        }
        if (presenceFact == null && resolution.authoritative) {
            // No fact at all (a carried-over fact is still a fact): an `active` managed agent on
            // this server's roster reads "Likely online" rather than neutral or Offline (artin,
            // #triage:#97). Channel-members-only rows (joint-channel peer agents or guest
            // `channel_summary` rows without live activity) do not guess "Likely online"
            // (slock #17017).
            if (resolution.fromRoster && member?.isOtherServerFor(viewerServerId) != true) {
                member.likelyOnlineMemberStatusOrNull()?.let { return it }
            }
            // Web startFailureAttentionDisplay (#17124): an offline, non-stopped agent whose stored
            // failed start requires a person shows the error light even before activity loads.
            member.startFailureAttentionMemberStatusOrNull(presenceFact = null, resolvedStatus = member?.agentStatus)
                ?.let { return it }
        }
        return if (presenceOwnerSnapshot.transport != null && presenceFact == null) {
            val transportProfileStatus =
                if (resolution.authoritative && member?.agentMoving == true) {
                    member.toSharedServerMemberStatus(
                        presenceFact = null,
                        viewerServerId = viewerServerId,
                        viewerIsGuest = viewerIsGuest,
                        authoritativeReadiness = true,
                    )?.takeIf { it.moving }
                } else {
                    null
                }
            if (transportProfileStatus != null) {
                return transportProfileStatus
            }
            // A native transport is live and this member has no fact at all
            // (a reconnect carries known facts over, so this is a member never
            // observed in the registry). Publish an explicit neutral resolution (rather than null,
            // which UI consumers interpret as permission to fall back to
            // the stale profile) until the request-fenced forced roster
            // refresh, current detail, or realtime repopulates this member.
            SharedServerMemberStatus(
                status = null,
                presence = Presence.Offline,
                statusLabel = "—",
                external = member?.isExternal == true,
                // An external agent's presence is its credential's last use, a timestamp rather
                // than a pre-connect status, so it survives the rebaseline (web never resets it).
                // A joint channel's peer external agent may have no live-activity fact to wait for.
                lastSeenAt = member?.lastSeenAt?.takeIf { member.isExternal && it.isNotBlank() },
                paused = !member?.assistantPausedAt.isNullOrBlank(),
                readiness = if (resolution.authoritative) member?.agentReadiness else null,
            )
        } else {
            val carriedOver = presenceFact != null && memberId in presenceOwnerSnapshot.carriedOverMemberIds
            applySeedOnlyOfflinePolicy(
                resolved =
                    member.toSharedServerMemberStatus(
                        presenceFact,
                        viewerServerId = viewerServerId,
                        viewerIsGuest = viewerIsGuest,
                        authoritativeReadiness = resolution.authoritative,
                    ),
                seedOnly = !resolution.authoritative && presenceFact == null
            )?.let { resolved ->
                if (carriedOver) resolved.copy(carriedOver = true) else resolved
            }
        }
    }

    @RaftCoreInternalApi fun currentAvatarMemberProfileResolution(
        serverId: ServerId?,
        memberId: String?
    ): SharedServerMembersState.ResolvedMemberProfile {
        val cleanServerId = serverId?.value.normalizedServerMembersId()
            ?: return SharedServerMembersState.ResolvedMemberProfile(null, authoritative = false)
        val cleanMemberId = memberId.normalizedServerMembersId()
            ?: return SharedServerMembersState.ResolvedMemberProfile(null, authoritative = false)
        val current = _state.value
        val rosterMember = current.entriesByServerId[cleanServerId]?.membersById?.get(cleanMemberId)
        if (rosterMember != null) {
            return SharedServerMembersState.ResolvedMemberProfile(rosterMember, authoritative = true)
        }
        val cached = current.profileCacheByServerId[cleanServerId]?.get(cleanMemberId)
        if (cached != null && cleanMemberId in current.authoritativeProfileCacheIdsByServerId[cleanServerId].orEmpty()) {
            return SharedServerMembersState.ResolvedMemberProfile(cached, authoritative = true)
        }
        val slices = currentOwnerChannelMemberSlices(ServerId(cleanServerId))
        val liveChannelMember =
            slices
                .asSequence()
                .filterNot { it.storedStandIn }
                .flatMap { it.members.asSequence() }
                .firstOrNull { it.id.value.trim() == cleanMemberId }
        if (liveChannelMember != null) {
            return SharedServerMembersState.ResolvedMemberProfile(liveChannelMember, authoritative = true)
        }
        val deletedAgent = current.deletedAgentProfilesByServerId[cleanServerId]?.get(cleanMemberId)
        if (deletedAgent != null) {
            return SharedServerMembersState.ResolvedMemberProfile(deletedAgent, authoritative = true)
        }
        val standInChannelMember =
            slices
                .asSequence()
                .filter { it.storedStandIn }
                .flatMap { it.members.asSequence() }
                .firstOrNull { it.id.value.trim() == cleanMemberId }
        val fallback =
            when {
                standInChannelMember == null -> cached
                cached == null -> standInChannelMember
                standInChannelMember.avatarSlotResolution().displayAvatarWireValue != null -> standInChannelMember
                cached.avatarSlotResolution().displayAvatarWireValue != null -> cached
                else -> standInChannelMember
            }
        return SharedServerMembersState.ResolvedMemberProfile(fallback, authoritative = false)
    }

    @RaftCoreInternalApi fun memberAvatarProfileResolutionFlow(
        serverId: ServerId?,
        memberId: String?
    ): Flow<SharedServerMembersState.ResolvedMemberProfile> {
        val cleanServerId = serverId?.value.normalizedServerMembersId()
        val cleanMemberId = memberId.normalizedServerMembersId()
        if (cleanServerId == null || cleanMemberId == null) {
            return flowOf(SharedServerMembersState.ResolvedMemberProfile(null, authoritative = false))
        }
        return synchronized(memberReadFlowsLock) {
            memberAvatarProfileResolutionFlows.getOrPut(cleanServerId to cleanMemberId) {
                buildMemberAvatarProfileResolutionFlow(ServerId(cleanServerId), cleanMemberId)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun buildMemberAvatarProfileResolutionFlow(
        serverId: ServerId,
        memberId: String
    ): Flow<SharedServerMembersState.ResolvedMemberProfile> =
        flow {
            emit(currentAvatarMemberProfileResolution(serverId, memberId))
            emitAll(
                serverMembersEntryFlow(serverId)
                    .flatMapLatest { entry ->
                        val rosterMember = entry.membersById[memberId]
                        if (rosterMember != null) {
                            flowOf(SharedServerMembersState.ResolvedMemberProfile(rosterMember, authoritative = true))
                        } else {
                            combine(state, channelMembersOwnerFlow(serverId)) { _, _ ->
                                currentAvatarMemberProfileResolution(serverId, memberId)
                            }.distinctUntilChanged()
                        }
                    }
            )
        }.distinctUntilChanged()

    fun memberProfileFlow(
        serverId: ServerId?,
        memberId: String?
    ): Flow<MemberProfile?> {
        val cleanServerId = serverId?.value.normalizedServerMembersId()
        val cleanMemberId = memberId.normalizedServerMembersId()
        if (cleanServerId == null || cleanMemberId == null) return flowOf(null)
        return synchronized(memberReadFlowsLock) {
            memberProfileFlows.getOrPut(cleanServerId to cleanMemberId) {
                scopedMemberProfileFlow(ServerId(cleanServerId), cleanMemberId)
            }
        }
    }

    private fun scopedMemberProfileFlow(
        serverId: ServerId,
        memberId: String
    ): Flow<MemberProfile?> =
        scopedMemberProfileResolutionFlow(serverId, memberId)
            .map { it.profile }
            .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun scopedMemberProfileResolutionFlow(
        serverId: ServerId,
        memberId: String
    ): Flow<ScopedMemberProfileResolution> =
        flow {
            // `flatMapLatest` starts its inner collection asynchronously. Emit the
            // current cached profile first so a freshly opened Members row never
            // waits a frame (or loses its initial value) before the scoped flow is
            // attached.
            emit(currentScopedMemberProfileResolution(serverId, memberId))
            emitAll(
                serverMembersEntryFlow(serverId)
                    .flatMapLatest { entry ->
                        val rosterMember = entry.membersById[memberId]
                        if (rosterMember != null) {
                            flowOf(ScopedMemberProfileResolution(rosterMember, authoritative = true, fromRoster = true))
                        } else {
                            // Conversation/profile metadata can arrive before the canonical
                            // server directory. Observe that scoped cache without turning it
                            // into directory membership; normal Members rows remain on the
                            // narrow entry flow once the roster contains this member.
                            combine(state, channelMembersOwnerFlow(serverId)) { _, _ ->
                                currentScopedMemberProfileResolution(serverId, memberId)
                            }.distinctUntilChanged()
                        }
                    }
            )
        }.distinctUntilChanged()

    fun seed(snapshot: MemberSnapshot) {
        val key = snapshot.server.id.value.trim()
        if (key.isBlank()) return
        val directoryMembers =
            authoritativeProfilesForPublication(
                key = key,
                profiles =
                    snapshot.members
                        .filterServerRosterMembers(key)
                        .filterDeletedAgents(key)
            )
        cacheProfiles(key, directoryMembers, replaceReadiness = true)
        val binding = currentDirectoryOwnerBinding(ServerId(key))
        putEntry(
            key,
            SharedServerMembersEntry(
                serverId = key,
                ownerEnvironmentId = binding?.environmentId,
                ownerAccountId = binding?.accountId,
                ownerWriteGeneration = binding?.writeGeneration ?: 0L,
                server = snapshot.server,
                members = directoryMembers,
                status = SharedServerMembersLoadStatus.Loaded,
                errorCode = null
            )
        )
    }

    fun seedProfiles(
        serverId: ServerId,
        profiles: List<MemberProfile>,
        server: ServerSummary? = null
    ) {
        val key = serverId.value.trim()
        if (key.isBlank() || profiles.isEmpty()) return
        val eligibleProfiles =
            profiles
            .filter { it.id.value.trim().isNotBlank() }
            .filterServerRosterMembers(key)
            .filterNot { it.isDeletedAgentProfile(key) }
        if (eligibleProfiles.isEmpty()) return
        cacheProfiles(key, eligibleProfiles)
        val previous = _state.value.entriesByServerId[key]
        val incomingById = eligibleProfiles.associateBy { it.id.value.trim() }
        val enrichedDirectory =
            previous?.members.orEmpty().map { member ->
                incomingById[member.id.value.trim()]
                    ?.let { incoming ->
                        member.mergeAuthoritativeProfile(incoming).also { merged ->
                            logMemberAvatarUrlDropped(
                                serverKey = key,
                                existing = member,
                                incoming = incoming,
                                merged = merged,
                                source = "roster_merge"
                            )
                        }
                    }
                    ?: member
            }
        putEntry(
            key,
            (previous ?: SharedServerMembersEntry(serverId = key)).copy(
                server = previous?.server ?: server,
                members = enrichedDirectory
            )
        )
    }

    /**
     * Seeds lower-priority profile candidates without mutating an already hydrated directory or
     * channel-member profile. Message author snapshots use this lane: they can fill the scoped
     * cache before hydration, but a late/stale snapshot cannot overwrite authoritative member data.
     */
    fun seedProfileCandidates(
        serverId: ServerId,
        profiles: List<MemberProfile>
    ) {
        val key = serverId.value.trim()
        if (key.isBlank() || profiles.isEmpty()) return
        val eligibleProfiles =
            profiles
                .filter { it.id.value.trim().isNotBlank() }
                .filterServerRosterMembers(key)
                .filterNot { it.isDeletedAgentProfile(key) }
        cacheProfiles(
            key = key,
            profiles = eligibleProfiles.map(MemberProfile::withoutVolatileStatus),
            authoritativeAvatar = false
        )
    }

    /**
     * Shape-only diagnostic for the avatarUrl-loss lane behind task #344: logs whenever a
     * merge turns a previously concrete `avatarUrl`/`avatar` into null. Emits member/server
     * hashes plus the incoming avatar bucket — never the raw URL.
     */
    private fun logMemberAvatarUrlDropped(
        serverKey: String,
        existing: MemberProfile,
        incoming: MemberProfile,
        merged: MemberProfile,
        source: String
    ) {
        val hadConcrete = existing.avatar?.isConcrete == true
        val lostConcrete = merged.avatar?.isConcrete != true
        if (!hadConcrete || !lostConcrete) return
        if (
            existing.kind == MemberKind.Agent &&
            merged.avatar != null &&
            !merged.avatar.wireValue.isAgentFallbackAvatarWireValue()
        ) {
            return
        }
        val incomingAvatarKind =
            when {
                incoming.avatar is AvatarReference.Url -> "url"
                incoming.avatar != null -> "pixel"
                else -> "none"
            }
        logger(
            "member_avatar_url_dropped source=$source " +
                "serverHash=${serverKey.raftAvatarDiagnosticsHash()} " +
                "memberHash=${existing.id.value.raftAvatarDiagnosticsHash()} " +
                "incomingAvatar=$incomingAvatarKind"
        )
    }

    private fun cacheProfiles(
        key: String,
        profiles: List<MemberProfile>,
        authoritativeAvatar: Boolean = true,
        replaceReadiness: Boolean = false,
    ) {
        if (key.isBlank() || profiles.isEmpty()) return
        val current = _state.value
        val merged = current.profileCacheByServerId[key].orEmpty().toMutableMap()
        val authoritativeIds =
            if (authoritativeAvatar) {
                current.authoritativeProfileCacheIdsByServerId[key].orEmpty().toMutableSet()
            } else {
                null
            }
        profiles.forEach { profile ->
            val profileKey = profile.id.value.trim()
            if (profileKey.isNotBlank()) {
                authoritativeIds?.add(profileKey)
                merged[profileKey] =
                    merged[profileKey]?.let { existing ->
                        val next =
                            if (authoritativeAvatar) {
                                existing.mergeAuthoritativeProfile(profile, replaceReadiness = replaceReadiness)
                            } else {
                                existing.mergeSeedProfile(profile)
                            }
                        logMemberAvatarUrlDropped(
                            serverKey = key,
                            existing = existing,
                            incoming = profile,
                            merged = next,
                            source = if (authoritativeAvatar) "cache_authoritative" else "cache_seed"
                        )
                        next
                    } ?: profile
            }
        }
        val nextAuthoritativeByServerId =
            if (authoritativeIds != null) {
                current.authoritativeProfileCacheIdsByServerId + (key to authoritativeIds.toSet())
            } else {
                current.authoritativeProfileCacheIdsByServerId
            }
        _state.value =
            current.copy(
                profileCacheByServerId = current.profileCacheByServerId + (key to merged),
                authoritativeProfileCacheIdsByServerId = nextAuthoritativeByServerId
            )
        if (authoritativeAvatar) {
            recordDurableAvatarRefs(
                key = key,
                profiles = profiles.mapNotNull { profile -> merged[profile.id.value.trim()] },
                authoritativeAbsence = false
            )
        }
    }

    /**
     * Builds an authoritative directory/channel slice without letting its raw sparse avatar fields
     * hide a concrete value already known by the scoped cache. Only avatar fields are inherited:
     * names, handles, roles, membership and every other field remain owned by the authoritative
     * record being published. A concrete incoming avatar still replaces the cached value.
     */
    private fun authoritativeProfilesForPublication(
        key: String,
        profiles: List<MemberProfile>
    ): List<MemberProfile> {
        val cachedById = buildMap {
            putAll(_state.value.profileCacheByServerId[key].orEmpty())
            currentOwnerChannelMemberSlices(ServerId(key))
                .asSequence()
                .flatMap { it.members.asSequence() }
                .toList()
                .filterServerRosterMembers(key)
                .forEach { member ->
                    member.id.value.normalizedServerMembersId()?.let { memberId ->
                        put(memberId, member)
                    }
                }
        }
        if (cachedById.isEmpty()) return profiles
        return profiles.map { authoritative ->
            cachedById[authoritative.id.value.trim()]
                ?.let(authoritative::withCachedAvatarCandidate)
                ?: authoritative
        }
    }

    fun removeMember(
        serverId: ServerId,
        memberId: MemberId,
        memberKind: MemberKind? = null
    ): Boolean {
        val serverKey = serverId.value.trim()
        val memberKey = memberId.value.trim()
        if (serverKey.isBlank() || memberKey.isBlank()) return false
        val channelOwner = currentChannelMembersOwner(ServerId(serverKey))
        val current = _state.value
        var changed = false
        val nextEntry = current.entriesByServerId[serverKey]?.let { entry ->
            val nextMembers = entry.members.removeServerMember(memberKey, memberKind)
            if (nextMembers.size != entry.members.size) {
                changed = true
                entry.copy(members = nextMembers)
            } else {
                entry
            }
        }
        val nextEntries =
            if (nextEntry != null) {
                current.entriesByServerId + (serverKey to nextEntry)
            } else {
                current.entriesByServerId
            }
        val nextChannelSlices =
            current.channelMemberSlices.mapValues { (scope, slice) ->
                if (
                    channelOwner == null ||
                    !scope.matches(channelOwner) ||
                    slice.ownerWriteGeneration != channelOwner.writeGeneration
                ) {
                    slice
                } else {
                    val nextMembers = slice.members.removeServerMember(memberKey, memberKind)
                    if (nextMembers.size != slice.members.size) {
                        changed = true
                        slice.copy(members = nextMembers)
                    } else {
                        slice
                    }
                }
            }
        val nextSuggestionSlices =
            current.memberSuggestionSlices.mapValues { (scope, slice) ->
                if (scope.serverId != serverKey) {
                    slice
                } else {
                    val nextSuggestions =
                        slice.suggestions.removeOrMarkMemberSuggestionOutsideMentionChannel(
                            memberId = memberKey,
                            memberKind = memberKind,
                            remove = true
                        )
                    if (nextSuggestions.size != slice.suggestions.size) {
                        changed = true
                        slice.copy(suggestions = nextSuggestions)
                    } else {
                        slice
                    }
                }
            }
        var removedFromProfileCache = false
        val nextProfileCache =
            current.profileCacheByServerId[serverKey]
                ?.let { cache ->
                    val cached = cache[memberKey]
                    if (cached != null && (memberKind == null || cached.kind == memberKind)) {
                        changed = true
                        removedFromProfileCache = true
                        current.profileCacheByServerId + (serverKey to (cache - memberKey))
                    } else {
                        current.profileCacheByServerId
                    }
                }
                ?: current.profileCacheByServerId
        val nextAuthoritativeCacheIds =
            if (removedFromProfileCache) {
                current.authoritativeProfileCacheIdsByServerId[serverKey]
                    ?.let { ids ->
                        val remaining = ids - memberKey
                        if (remaining.isEmpty()) {
                            current.authoritativeProfileCacheIdsByServerId - serverKey
                        } else {
                            current.authoritativeProfileCacheIdsByServerId + (serverKey to remaining)
                        }
                    }
                    ?: current.authoritativeProfileCacheIdsByServerId
            } else {
                current.authoritativeProfileCacheIdsByServerId
            }
        // task #136: presence lives only in the registry — evict the deleted
        // member's fact from THIS server's owner partition (never cross-server).
        presenceWrite(serverId)?.let { write ->
            presenceRegistry.evict(
                owner = write.owner,
                memberId = memberKey,
                writeGeneration = write.writeGeneration
            )
        }
        // Tenny rule 2: the durable roster forgets the member too, so a cold start cannot bring it back.
        channelOwner?.let { owner -> durableStore?.removeMemberAsync(owner.durableKey(), memberKey) }
        // ... and so do the stored channel member lists of this server, loaded in this process or not.
        channelOwner?.let { owner -> channelMembersOffline?.removeMemberEverywhere(owner.accountId, serverKey, memberKey, memberKind) }
        if (!changed) return false
        _state.value =
            current.copy(
                entriesByServerId = nextEntries,
                profileCacheByServerId = nextProfileCache,
                authoritativeProfileCacheIdsByServerId = nextAuthoritativeCacheIds,
                memberSuggestionSlices = nextSuggestionSlices,
                channelMemberSlices = nextChannelSlices
            )
        return true
    }

    fun markAgentDeleted(
        serverId: ServerId,
        agentId: MemberId
    ): Boolean {
        val serverKey = serverId.value.trim()
        val agentKey = agentId.value.trim()
        if (serverKey.isBlank() || agentKey.isBlank()) return false
        val priorProfile =
            _state.value.resolveMemberProfile(ServerId(serverKey), agentKey).profile
                ?.takeIf { it.kind == MemberKind.Agent }
        deletedAgentIdsByServerId.update { current ->
            current + (serverKey to (current[serverKey].orEmpty() + agentKey))
        }
        val removed = removeMember(serverId = ServerId(serverKey), memberId = MemberId(agentKey), memberKind = MemberKind.Agent)
        _state.update { current ->
            val nextIds = current.deletedAgentIdsByServerId[serverKey].orEmpty() + agentKey
            val nextProfiles =
                if (priorProfile != null) {
                    val deletedProfile =
                        priorProfile.copy(
                            agentDeletedAt = priorProfile.agentDeletedAt?.takeIf { it.isNotBlank() } ?: "deleted",
                            membershipStatus = "deleted",
                            presence = Presence.Offline,
                            agentStatus = null,
                        )
                    current.deletedAgentProfilesByServerId +
                        (serverKey to (current.deletedAgentProfilesByServerId[serverKey].orEmpty() + (agentKey to deletedProfile)))
                } else {
                    current.deletedAgentProfilesByServerId
                }
            current.copy(
                deletedAgentIdsByServerId = current.deletedAgentIdsByServerId + (serverKey to nextIds),
                deletedAgentProfilesByServerId = nextProfiles,
            )
        }
        return removed
    }

    /** Captures the current move-event watermark before starting a single-agent detail fetch (`slock#19917`). */
    @RaftCoreInternalApi fun moveEventsSoFar(): Long = movingTracker.moveEventsSoFar()

    /** Clears tracked move events on account switch, logout, or server reset. */
    @RaftCoreInternalApi fun clearMovingTracker(serverId: ServerId? = null) {
        movingTracker.clear(serverId?.value)
    }

    /**
     * Records a realtime `agent:migration-updated` event in [movingTracker] and patches the stored
     * agent row in place when [AgentMoveEventDecision.moving] is non-null. Returns `null` when the
     * event changes nothing, or a decision with `moving == null` when an unknown move ended and the
     * caller must re-read the server's agent list (web `agentRowSocket.ts`, slock#19923).
     */
    @RaftCoreInternalApi fun applyAgentMigrationUpdated(
        serverId: ServerId,
        event: build.raft.app.model.AgentMigrationUpdated,
    ): AgentMoveEventDecision? {
        val decision = movingTracker.takeMoveEvent(serverId.value, event) ?: return null
        decision.moving?.let { moving ->
            applyAgentMovingFlag(ServerId(decision.serverId), MemberId(decision.agentId), moving)
        }
        return decision
    }

    /**
     * Reconciles a single-agent `GET /api/agents/:id` answer (`moving`) requested at [since]
     * against newer `agent:migration-updated` events (`withMovesSince`, web `agentErrorRecordRefresh.ts`,
     * slock#19923). Does not settle an open unknown-move `moving == null` state — only a full
     * server list refresh settles that.
     */
    @RaftCoreInternalApi fun applyAgentRecordMoving(
        serverId: ServerId,
        agentId: MemberId,
        moving: Boolean,
        since: Long,
    ) {
        val serverKey = serverId.value.trim()
        val agentKey = agentId.value.trim()
        if (serverKey.isBlank() || agentKey.isBlank()) return
        val probe =
            MemberProfile(
                id = MemberId(agentKey),
                displayName = "",
                handle = "",
                kind = MemberKind.Agent,
                agentMoving = moving,
            )
        val effectiveMoving = movingTracker.withMoveSince(serverKey, probe, since).agentMoving
        applyAgentMovingFlag(ServerId(serverKey), MemberId(agentKey), effectiveMoving)
    }

    /** Patches `agentMoving` in place across the server's directory, profile cache, and channel slices. */
    @RaftCoreInternalApi fun applyAgentMovingFlag(
        serverId: ServerId,
        agentId: MemberId,
        moving: Boolean,
    ): Boolean {
        val serverKey = serverId.value.trim()
        val agentKey = agentId.value.trim()
        if (serverKey.isBlank() || agentKey.isBlank()) return false
        var changed = false
        _state.update { current ->
            var stateChanged = false
            val existingEntry = current.entriesByServerId[serverKey]
            val nextEntries =
                if (existingEntry != null) {
                    var entryChanged = false
                    val nextMembers =
                        existingEntry.members.map { member ->
                            if (member.kind == MemberKind.Agent && member.id.value.trim() == agentKey && member.agentMoving != moving) {
                                entryChanged = true
                                member.copy(agentMoving = moving)
                            } else {
                                member
                            }
                        }
                    if (entryChanged) {
                        stateChanged = true
                        current.entriesByServerId + (serverKey to existingEntry.copy(members = nextMembers))
                    } else {
                        current.entriesByServerId
                    }
                } else {
                    current.entriesByServerId
                }
            val existingCache = current.profileCacheByServerId[serverKey]
            val cachedProfile = existingCache?.get(agentKey)
            val nextProfileCache =
                if (existingCache != null && cachedProfile != null && cachedProfile.kind == MemberKind.Agent && cachedProfile.agentMoving != moving) {
                    stateChanged = true
                    current.profileCacheByServerId + (serverKey to (existingCache + (agentKey to cachedProfile.copy(agentMoving = moving))))
                } else {
                    current.profileCacheByServerId
                }
            var slicesChanged = false
            val nextChannelSlices =
                current.channelMemberSlices.mapValues { (scope, slice) ->
                    if (scope.serverId != serverKey) {
                        slice
                    } else {
                        var sliceChanged = false
                        val nextSliceMembers =
                            slice.members.map { member ->
                                if (member.kind == MemberKind.Agent && member.id.value.trim() == agentKey && member.agentMoving != moving) {
                                    sliceChanged = true
                                    member.copy(agentMoving = moving)
                                } else {
                                    member
                                }
                            }
                        if (sliceChanged) {
                            slicesChanged = true
                            slice.copy(members = nextSliceMembers)
                        } else {
                            slice
                        }
                    }
                }
            if (slicesChanged) stateChanged = true
            if (!stateChanged) {
                current
            } else {
                changed = true
                current.copy(
                    entriesByServerId = nextEntries,
                    profileCacheByServerId = nextProfileCache,
                    channelMemberSlices = if (slicesChanged) nextChannelSlices else current.channelMemberSlices,
                )
            }
        }
        return changed
    }

    /**
     * Incremental sync (`GET /api/sync/changes` `server_member` / `agent` rows, each the item of its
     * list endpoint): patch the roster of [serverId] row by row instead of reloading it. [upserts]
     * replace the member of the same kind and id, or join the roster; [deletes] leave it as
     * [removeMember] does (memory, durable row, presence fact). A roster that is not loaded for the
     * current owner is left alone: its next load reads the server anyway.
     *
     * Synced `agent` rows carry server-resolved `activity` (slock `routes/sync.ts` `buildAgentRows`),
     * which is projected safely into [presenceRegistry] only for missing or stale carried-over slots
     * (never clobbering a live socket push or current REST projection).
     * Returns whether the roster changed.
     */
    @RaftCoreInternalApi suspend fun applySyncedRosterRows(
        serverId: ServerId,
        upserts: List<MemberProfile>,
        deletes: List<Pair<MemberId, MemberKind>>,
        movesAtRequest: Long? = null,
    ): Boolean {
        val key = serverId.value.normalizedServerMembersId() ?: return false
        val owner = processOwner(ServerId(key))
        val binding = currentDirectoryOwnerBinding(ServerId(key)) ?: return false
        if (upserts.isEmpty() && deletes.isEmpty()) return false
        // Before the rows land (Tenny 10-27): a roster or `/agents` read already in flight answers for
        // the list without them and would publish over them later; this retires it (its rejoin
        // reads again) and drops the process cache that still holds the pre-sync list.
        owner?.let { processCore.invalidate(it, reason = "sync_changes") }
        var changed = false
        deletes.forEach { (memberId, kind) ->
            if (removeMember(serverId = ServerId(key), memberId = memberId, memberKind = kind)) changed = true
        }
        val filteredAccepted = upserts.filterServerRosterMembers(key).filterDeletedAgents(key)
        val accepted =
            if (movesAtRequest != null) {
                movingTracker.withMovesSince(key, filteredAccepted, movesAtRequest)
            } else {
                filteredAccepted
            }
        val durableEpoch = durableStore?.epoch
        val persisted =
            if (accepted.isEmpty()) {
                null
            } else {
                mutex.withLock {
                    if (currentDirectoryOwnerBinding(ServerId(key)) != binding) {
                        return@withLock null
                    }
                    val entry =
                        _state.value.entriesByServerId[key]
                            ?.takeIf { it.matches(binding) && it.status == SharedServerMembersLoadStatus.Loaded }
                            ?: return@withLock null
                    val syncPresenceWrite =
                        owner?.let { expectedOwner ->
                            presenceWrite(ServerId(key))?.takeIf {
                                it.owner == expectedOwner && it.writeGeneration == binding.writeGeneration
                            }
                        }
                    if (syncPresenceWrite != null) {
                        applySyncedAgentPresence(syncPresenceWrite, accepted)
                    }
                    val incoming = accepted.associateBy { it.kind to it.id.value.trim() }
                    val replaced = mutableSetOf<Pair<MemberKind, String>>()
                    val nextMembers =
                        entry.members.map { member ->
                            val memberKey = member.kind to member.id.value.trim()
                            incoming[memberKey]?.also { replaced += memberKey } ?: member
                        } + accepted.filter { (it.kind to it.id.value.trim()) !in replaced }
                    if (nextMembers == entry.members) return@withLock null
                    putEntry(key, entry.copy(members = nextMembers))
                    changed = true
                    entry.server?.let { server -> MemberSnapshot(server = server, members = nextMembers) }
                }
            }
        if (persisted != null && durableEpoch != null) {
            durableStore?.write(binding.durableKey(), persisted, durableEpoch)
        }
        if (changed) {
            noteServerMembersRealtimeSync(key)
            logger(
                "shared_server_members_sync_apply serverId=$key upserts=${accepted.size} deletes=${deletes.size}"
            )
        }
        return changed
    }

    @RaftCoreInternalApi fun hasLoadedNonDurableRoster(serverId: ServerId): Boolean {
        val key = serverId.value.normalizedServerMembersId() ?: return false
        val owner = presenceOwner(ServerId(key)) ?: return false
        val binding = currentDirectoryOwnerBinding(ServerId(key))?.takeIf { it.matches(owner) } ?: return false
        return _state.value.entriesByServerId[key]?.let {
            it.matches(binding) && it.status == SharedServerMembersLoadStatus.Loaded && !it.seededFromDurable
        } == true
    }

    /**
     * #proj-mobile:#290: true once [serverId]'s live member/agent roster has finished loading
     * (either non-durable [SharedServerMembersLoadStatus.Loaded] or terminal [SharedServerMembersLoadStatus.Error]).
     * While false, an unknown agent id's missing avatar is still pending rather than confirmed absent.
     */
    @RaftCoreInternalApi fun isServerRosterSettled(serverId: ServerId): Boolean {
        val key = serverId.value.normalizedServerMembersId() ?: return true
        val owner = presenceOwner(ServerId(key))
        val binding = currentDirectoryOwnerBinding(ServerId(key))
        if (owner != null && binding != null && !binding.matches(owner)) return true
        val entry = _state.value.entriesByServerId[key] ?: return false
        if (binding != null && !entry.matches(binding)) return false
        return (entry.status == SharedServerMembersLoadStatus.Loaded && !entry.seededFromDurable) ||
            entry.status == SharedServerMembersLoadStatus.Error
    }

    @RaftCoreInternalApi fun serverRosterSettledFlow(serverId: ServerId): Flow<Boolean> {
        val key = serverId.value.normalizedServerMembersId() ?: return flowOf(true)
        return _state
            .map { current ->
                val owner = presenceOwner(ServerId(key))
                val binding = currentDirectoryOwnerBinding(ServerId(key))
                if (owner != null && binding != null && !binding.matches(owner)) return@map true
                val entry = current.entriesByServerId[key]
                entry != null &&
                    (binding == null || entry.matches(binding)) &&
                    ((entry.status == SharedServerMembersLoadStatus.Loaded && !entry.seededFromDurable) ||
                        entry.status == SharedServerMembersLoadStatus.Error)
            }
            .distinctUntilChanged()
    }

    private fun applySyncedAgentPresence(
        write: ProcessPresenceWrite,
        profiles: List<MemberProfile>,
    ) {
        profiles.forEach { profile ->
            if (profile.kind != MemberKind.Agent) return@forEach
            if (!profile.agentDeletedAt.isNullOrBlank()) return@forEach
            val status = profile.agentStatus ?: return@forEach
            presenceRegistry.applySyncedAgentProjection(
                owner = write.owner,
                event =
                    MemberPresenceUpdated(
                        memberId = profile.id,
                        presence = status.presence,
                        kind = MemberKind.Agent,
                        agentStatus = status,
                        statusLabel = status.label,
                        deliveryHold = profile.agentDeliveryHold,
                        runningWorkers = profile.agentRunningWorkers,
                        serviceTier = profile.agentServiceTier,
                        appliedReasoningEffort = profile.agentAppliedReasoningEffort,
                        liveWait = profile.agentLiveWait.liveWait,
                        serverSeq = null
                    ),
                writeGeneration = write.writeGeneration
            )
        }
    }

    /**
     * Realtime `user:profile-updated` (botiverse/slock #12688): the person [UserProfileUpdated.userId]
     * changed their name or avatar. That one person is patched in place wherever this store holds
     * them for [UserProfileUpdated.serverId] (the server roster, the profile cache, loaded channel
     * member lists) and their saved avatar reference follows; every other member keeps its object and
     * nothing is read from the network. A server whose roster is not held is left for its next load.
     * Returns whether anything changed.
     */
    @RaftCoreInternalApi suspend fun applyUserProfileUpdated(event: UserProfileUpdated): Boolean {
        val key = event.serverId.value.normalizedServerMembersId() ?: return false
        val userKey = event.userId.value.normalizedServerMembersId() ?: return false
        fun MemberProfile.isPerson(): Boolean = kind == MemberKind.Human && id.value.trim() == userKey
        fun MemberProfile.patched(): MemberProfile = withUserProfileUpdate(event)
        val binding = currentDirectoryOwnerBinding(ServerId(key))
        val durableEpoch = durableStore?.epoch
        var changed = false
        val persisted =
            mutex.withLock {
                val current = _state.value
                val entry = current.entriesByServerId[key]
                val nextMembers = entry?.members?.map { member -> if (member.isPerson()) member.patched() else member }
                val cache = current.profileCacheByServerId[key]
                val nextCache = cache?.mapValues { (_, profile) -> if (profile.isPerson()) profile.patched() else profile }
                val nextSlices =
                    current.channelMemberSlices.mapValues { (scope, slice) ->
                        if (scope.serverId != key || slice.members.none { it.isPerson() }) {
                            slice
                        } else {
                            slice.copy(members = slice.members.map { member -> if (member.isPerson()) member.patched() else member })
                        }
                    }
                val entryChanged = entry != null && nextMembers != entry.members
                val cacheChanged = cache != null && nextCache != cache
                val slicesChanged = nextSlices != current.channelMemberSlices
                val cacheMatchedHuman = cache?.get(userKey)?.isPerson() == true
                val currentAuthoritativeCacheIds = current.authoritativeProfileCacheIdsByServerId[key].orEmpty()
                val authoritativeCacheChanged = cacheMatchedHuman && userKey !in currentAuthoritativeCacheIds
                if (!entryChanged && !cacheChanged && !slicesChanged && !authoritativeCacheChanged) return@withLock null
                changed = true
                _state.value =
                    current.copy(
                        entriesByServerId =
                            if (entryChanged && entry != null && nextMembers != null) {
                                current.entriesByServerId + (key to entry.copy(members = nextMembers))
                            } else {
                                current.entriesByServerId
                            },
                        profileCacheByServerId =
                            if (cacheChanged && nextCache != null) {
                                current.profileCacheByServerId + (key to nextCache)
                            } else {
                                current.profileCacheByServerId
                            },
                        authoritativeProfileCacheIdsByServerId =
                            if (authoritativeCacheChanged) {
                                current.authoritativeProfileCacheIdsByServerId + (key to (currentAuthoritativeCacheIds + userKey))
                            } else {
                                current.authoritativeProfileCacheIdsByServerId
                            },
                        channelMemberSlices = nextSlices,
                    )
                val person =
                    nextMembers?.firstOrNull { it.isPerson() }
                        ?: nextCache?.get(userKey)
                        ?: nextSlices.values.firstNotNullOfOrNull { slice -> slice.members.firstOrNull { it.isPerson() } }
                // The event carries the whole public profile: no avatar here means the person has none.
                person?.let { recordDurableAvatarRefs(key, listOf(it), authoritativeAbsence = true) }
                entry
                    ?.takeIf { entryChanged && binding != null && it.matches(binding) && it.status == SharedServerMembersLoadStatus.Loaded }
                    ?.server
                    ?.let { server -> MemberSnapshot(server = server, members = nextMembers.orEmpty()) }
            }
        if (persisted != null && binding != null && durableEpoch != null) {
            durableStore?.write(binding.durableKey(), persisted, durableEpoch)
        }
        if (changed) {
            noteServerMembersRealtimeSync(key)
            logger("shared_server_members_profile_updated serverHash=${key.raftAvatarDiagnosticsHash()} memberHash=${userKey.raftAvatarDiagnosticsHash()}")
        }
        return changed
    }

    /**
     * Confirmed self description edit (`PATCH /api/auth/me` `{ description }`, botiverse/slock
     * #15664): updates or clears (`null`) the signed-in person's description everywhere this store
     * holds them (every loaded server roster, profile cache, and channel member slice) and writes
     * loaded rosters through to the durable store.
     */
    @RaftCoreInternalApi suspend fun updateHumanDescription(userId: MemberId, description: String?): Boolean {
        val userKey = userId.value.normalizedServerMembersId() ?: return false
        val normalized = description?.takeIf { it.isNotBlank() }
        fun MemberProfile.isPerson(): Boolean = kind == MemberKind.Human && id.value.trim() == userKey
        fun MemberProfile.patched(): MemberProfile = copy(description = normalized)
        val trackedServerKeys =
            _state.value.entriesByServerId.keys +
                _state.value.profileCacheByServerId.keys +
                _state.value.channelMemberSlices.keys.map { it.serverId } +
                _state.value.memberSuggestionSlices.keys.map { it.serverId }
        trackedServerKeys.forEach { serverKey ->
            processOwner(ServerId(serverKey))?.let { owner ->
                processCore.invalidate(owner, reason = "human_description_updated")
            }
        }
        val durableEpoch = durableStore?.epoch
        var changed = false
        val persistedEntries = mutableListOf<Pair<SharedServerChannelMembersOwnerBinding, MemberSnapshot>>()
        mutex.withLock {
            val current = _state.value
            val nextEntries =
                current.entriesByServerId.mapValues { (serverKey, entry) ->
                    if (entry.members.none { it.isPerson() && it.description != normalized }) {
                        entry
                    } else {
                        val nextMembers = entry.members.map { member -> if (member.isPerson()) member.patched() else member }
                        val binding = currentDirectoryOwnerBinding(ServerId(serverKey))
                        if (binding != null && entry.matches(binding) && entry.status == SharedServerMembersLoadStatus.Loaded) {
                            entry.server?.let { server ->
                                persistedEntries += binding to MemberSnapshot(server = server, members = nextMembers)
                            }
                        }
                        entry.copy(members = nextMembers)
                    }
                }
            val nextCaches =
                current.profileCacheByServerId.mapValues { (_, cache) ->
                    val existing = cache[userKey]
                    if (existing != null && existing.isPerson() && existing.description != normalized) {
                        cache + (userKey to existing.patched())
                    } else {
                        cache
                    }
                }
            val nextSlices =
                current.channelMemberSlices.mapValues { (_, slice) ->
                    if (slice.members.none { it.isPerson() && it.description != normalized }) {
                        slice
                    } else {
                        slice.copy(members = slice.members.map { member -> if (member.isPerson()) member.patched() else member })
                    }
                }
            val nextSuggestionSlices =
                current.memberSuggestionSlices.mapValues { (_, slice) ->
                    if (slice.suggestions.none { it.kind == MemberKind.Human && it.memberId?.trim() == userKey && it.description != normalized }) {
                        slice
                    } else {
                        slice.copy(
                            suggestions =
                                slice.suggestions.map { suggestion ->
                                    if (suggestion.kind == MemberKind.Human && suggestion.memberId?.trim() == userKey) {
                                        suggestion.copy(description = normalized)
                                    } else {
                                        suggestion
                                    }
                                }
                        )
                    }
                }
            if (nextEntries == current.entriesByServerId &&
                nextCaches == current.profileCacheByServerId &&
                nextSlices == current.channelMemberSlices &&
                nextSuggestionSlices == current.memberSuggestionSlices
            ) {
                return@withLock
            }
            changed = true
            _state.value =
                current.copy(
                    entriesByServerId = nextEntries,
                    profileCacheByServerId = nextCaches,
                    channelMemberSlices = nextSlices,
                    memberSuggestionSlices = nextSuggestionSlices,
                )
        }
        if (durableEpoch != null) {
            persistedEntries.forEach { (binding, snapshot) ->
                durableStore?.write(binding.durableKey(), snapshot, durableEpoch)
            }
        }
        return changed
    }

    /**
     * Confirmed self avatar upload (`POST /api/auth/me/avatar`): updates the signed-in person's
     * avatar across loaded rosters, profile caches, and channel member slices.
     */
    @RaftCoreInternalApi suspend fun updateHumanAvatar(userId: MemberId, avatarUrl: String?): Boolean {
        val userKey = userId.value.normalizedServerMembersId() ?: return false
        val nextAvatar = AvatarReference.fromWireValue(avatarUrl)
        val nextAvatarWireValue = nextAvatar?.wireValue
        fun MemberProfile.isPerson(): Boolean = kind == MemberKind.Human && id.value.trim() == userKey
        fun MemberProfile.patched(): MemberProfile = copy(avatar = nextAvatar)
        val trackedServerKeys =
            _state.value.entriesByServerId.keys +
                _state.value.profileCacheByServerId.keys +
                _state.value.channelMemberSlices.keys.map { it.serverId } +
                _state.value.memberSuggestionSlices.keys.map { it.serverId }
        trackedServerKeys.forEach { serverKey ->
            processOwner(ServerId(serverKey))?.let { owner ->
                processCore.invalidate(owner, reason = "human_avatar_updated")
            }
        }
        val durableEpoch = durableStore?.epoch
        var changed = false
        val persistedEntries = mutableListOf<Pair<SharedServerChannelMembersOwnerBinding, MemberSnapshot>>()
        mutex.withLock {
            val current = _state.value
            val updatedPersonByServer = linkedMapOf<String, MemberProfile>()
            val nextEntries =
                current.entriesByServerId.mapValues { (serverKey, entry) ->
                    if (entry.members.none { it.isPerson() && it.avatar != nextAvatar }) {
                        entry
                    } else {
                        val nextMembers = entry.members.map { member -> if (member.isPerson()) member.patched() else member }
                        nextMembers.firstOrNull { it.isPerson() }?.let { updatedPersonByServer[serverKey] = it }
                        val binding = currentDirectoryOwnerBinding(ServerId(serverKey))
                        if (binding != null && entry.matches(binding) && entry.status == SharedServerMembersLoadStatus.Loaded) {
                            entry.server?.let { server ->
                                persistedEntries += binding to MemberSnapshot(server = server, members = nextMembers)
                            }
                        }
                        entry.copy(members = nextMembers)
                    }
                }
            val nextCaches =
                current.profileCacheByServerId.mapValues { (serverKey, cache) ->
                    val existing = cache[userKey]
                    if (existing != null && existing.isPerson() && existing.avatar != nextAvatar) {
                        val patched = existing.patched()
                        if (serverKey !in updatedPersonByServer) updatedPersonByServer[serverKey] = patched
                        cache + (userKey to patched)
                    } else {
                        cache
                    }
                }
            val nextSlices =
                current.channelMemberSlices.mapValues { (scope, slice) ->
                    if (slice.members.none { it.isPerson() && it.avatar != nextAvatar }) {
                        slice
                    } else {
                        val nextMembers = slice.members.map { member -> if (member.isPerson()) member.patched() else member }
                        nextMembers.firstOrNull { it.isPerson() }?.let { person ->
                            if (scope.serverId !in updatedPersonByServer) updatedPersonByServer[scope.serverId] = person
                        }
                        slice.copy(members = nextMembers)
                    }
                }
            val nextSuggestionSlices =
                current.memberSuggestionSlices.mapValues { (_, slice) ->
                    if (slice.suggestions.none { it.kind == MemberKind.Human && it.memberId?.trim() == userKey && it.avatarWireValue != nextAvatarWireValue }) {
                        slice
                    } else {
                        slice.copy(
                            suggestions =
                                slice.suggestions.map { suggestion ->
                                    if (suggestion.kind == MemberKind.Human && suggestion.memberId?.trim() == userKey) {
                                        suggestion.copy(avatarWireValue = nextAvatarWireValue)
                                    } else {
                                        suggestion
                                    }
                                }
                        )
                    }
                }
            if (nextEntries == current.entriesByServerId &&
                nextCaches == current.profileCacheByServerId &&
                nextSlices == current.channelMemberSlices &&
                nextSuggestionSlices == current.memberSuggestionSlices
            ) {
                return@withLock
            }
            changed = true
            _state.value =
                current.copy(
                    entriesByServerId = nextEntries,
                    profileCacheByServerId = nextCaches,
                    channelMemberSlices = nextSlices,
                    memberSuggestionSlices = nextSuggestionSlices,
                )
            updatedPersonByServer.forEach { (serverKey, person) ->
                recordDurableAvatarRefs(serverKey, listOf(person), authoritativeAbsence = true)
            }
        }
        if (durableEpoch != null) {
            persistedEntries.forEach { (binding, snapshot) ->
                durableStore?.write(binding.durableKey(), snapshot, durableEpoch)
            }
        }
        return changed
    }

    /**
     * Incremental sync (`GET /api/sync/changes`), socket RE-connect or foreground return: agent
     * online state is not in the change log, so only `/agents` is read again (Ray / Tenny 10-27);
     * humans, machines and lists come from the pull. The fetched agents replace the loaded roster's
     * agents (humans keep their rows) and project their status through the same request-fenced
     * roster presence path as the forced roster refill.
     *
     * A roster change applied or a forced reload started after this read began moves the agents
     * generation: the late rows are then dropped (the presence projection, fenced on its own,
     * still applies). A roster not loaded (or only durable-seeded) takes the full forced load.
     */
    @RaftCoreInternalApi suspend fun refreshAgents(
        serverId: ServerId,
        reason: String,
        coalesceFreshWithin: Duration = Duration.ZERO,
        notStartedBefore: kotlin.time.ComparableTimeMark? = null,
    ): DataResult<Unit> {
        val key = serverId.value.normalizedServerMembersId()
            ?: return DataResult.Error(ScreenError(code = "server_missing", retryable = false))
        val owner = processOwner(ServerId(key)) ?: return authSessionRequiredResult()
        val binding =
            currentDirectoryOwnerBinding(ServerId(key))?.takeIf { it.matches(owner) } ?: return authSessionRequiredResult()
        val loaded =
            _state.value.entriesByServerId[key]?.takeIf {
                it.matches(binding) && it.status == SharedServerMembersLoadStatus.Loaded && !it.seededFromDurable
            }
        if (loaded == null) {
            logger("shared_server_members_agents_refresh serverId=$key result=roster_not_loaded fallback=roster reason=$reason")
            return refreshMembers(ServerId(key), DataRequestPriority.Background, force = true, reason = reason)
        }
        val presenceRequest =
            presenceWrite(ServerId(key))
                ?.takeIf { it.owner == owner }
                ?.let { write -> presenceRegistry.captureRosterProjectionRequest(write.owner, write.writeGeneration) }
        val loadResult =
            processCore.loadAgents(
                owner = owner,
                priority = DataRequestPriority.Background,
                reason = reason,
                coalesceFreshWithin = coalesceFreshWithin,
                notStartedBefore = notStartedBefore,
            )
        val agents =
            (loadResult.result as? DataResult.Content)?.data ?: run {
                logger("shared_server_members_agents_refresh serverId=$key result=not_content reason=$reason")
                return loadResult.result.map { Unit }
            }
        val durableEpoch = durableStore?.epoch
        var outcome = "unchanged"
        val persisted =
            mutex.withLock {
                if (currentDirectoryOwnerBinding(ServerId(key)) != binding) {
                    outcome = "owner_stale"
                    return@withLock null
                }
                val entry =
                    _state.value.entriesByServerId[key]
                        ?.takeIf { it.matches(binding) && it.status == SharedServerMembersLoadStatus.Loaded }
                        ?: run {
                            outcome = "not_loaded"
                            return@withLock null
                        }
                val (deletedAgents, rawActiveAgents) =
                    agents
                        .filter { it.kind == MemberKind.Agent }
                        .filterServerRosterMembers(key)
                        .partition { !it.agentDeletedAt.isNullOrBlank() || it.membershipStatus.equals("deleted", ignoreCase = true) }
                val fetched =
                    movingTracker.withMovesSince(
                        serverId = key,
                        members =
                            authoritativeProfilesForPublication(
                                key = key,
                                profiles =
                                    rawActiveAgents
                                        .filterDeletedAgents(key)
                                        .resolveComputerLabels(entry.members.knownComputerNames())
                            ),
                        since = loadResult.movesAtRequest,
                    )
                applyAuthoritativeRosterPresence(
                    request = presenceRequest,
                    serverId = key,
                    profiles = fetched,
                    completesRosterRefill = true,
                    freshRoster = loadResult.startedByCaller,
                    filteredOut = rawActiveAgents.rosterPresenceFilteredOut(fetched)
                )
                var current = false
                val snapshot =
                    processCore.commitAgentsIfCurrent(loadResult) {
                        current = true
                        val byId = fetched.associateBy { it.id.value.trim() }
                        mergeDeletedAgentsIntoState(key, deletedAgents, activeAgentIds = byId.keys)
                        // Agents keep their roster position; gone ones leave, new ones join at the end.
                        val kept =
                            entry.members.mapNotNull { member ->
                                if (member.kind != MemberKind.Agent) member else byId[member.id.value.trim()]
                            }
                        val keptAgentIds = kept.filter { it.kind == MemberKind.Agent }.mapTo(mutableSetOf()) { it.id.value.trim() }
                        val nextMembers = kept + fetched.filter { it.id.value.trim() !in keptAgentIds }
                        if (nextMembers == entry.members) return@commitAgentsIfCurrent null
                        putEntry(key, entry.copy(members = nextMembers))
                        cacheProfiles(key, fetched, replaceReadiness = true)
                        outcome = "changed"
                        entry.server?.let { server -> MemberSnapshot(server = server, members = nextMembers) }
                    }
                if (!current) outcome = "stale_generation"
                snapshot
            }
        if (persisted != null && durableEpoch != null) {
            durableStore?.write(binding.durableKey(), persisted, durableEpoch)
        }
        logger("shared_server_members_agents_refresh serverId=$key result=$outcome agents=${agents.size} reason=$reason")
        return DataResult.Content(Unit)
    }

    suspend fun deleteAgent(
        serverId: ServerId,
        agentId: MemberId,
        workspaceChoice: AgentArchiveWorkspaceChoice = AgentArchiveWorkspaceChoice.Keep,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<AgentLifecycleActionResult> {
        val result =
            try {
                memberRepository.deleteAgent(priority, agentId, workspaceChoice)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger("shared_server_members_delete_agent_result agentId=${agentId.value} result=exception type=${throwable::class.simpleName}")
                return DataResult.Error(ScreenError(code = "agent_delete_exception", retryable = true))
            }
        if (result is DataResult.Content && result.data.success) {
            markAgentDeleted(serverId = serverId, agentId = agentId)
        }
        return result
    }

    suspend fun updateAgentProfile(
        serverId: ServerId,
        request: AgentProfileUpdateRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<MemberProfile> {
        val result =
            try {
                memberRepository.updateAgentProfile(priority, request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger("shared_server_members_update_agent_profile_result agentId=${request.agentId.value} result=exception type=${throwable::class.simpleName}")
                return DataResult.Error(ScreenError(code = "agent_profile_update_exception", retryable = true))
            }
        if (result is DataResult.Content) {
            // The answer's `configApply` is for the caller only; the roster never keeps it.
            seedProfiles(serverId, listOf(result.data.withoutConfigApply()))
            processOwner(serverId)?.let { owner ->
                processCore.invalidateRecentAgents(owner, reason = "agent_profile_updated")
            }
        }
        return result
    }

    suspend fun uploadAgentAvatar(
        serverId: ServerId,
        request: AgentAvatarUploadRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<MemberProfile> =
        uploadAgentAvatarAndPublish(
            serverId = serverId,
            request = request,
            priority = priority
        )

    @RaftCoreInternalApi suspend fun uploadAgentAvatarWithAvatarCacheInvalidation(
        serverId: ServerId,
        request: AgentAvatarUploadRequest,
        avatarCacheRuntime: RaftAvatarCacheRuntime,
        avatarCacheNativeCache: RaftAvatarNativeCache,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<MemberProfile> {
        val serverKey = serverId.value.trim()
        val agentKey = request.agentId.value.trim()
        val retirement =
            if (serverKey.isNotBlank() && agentKey.isNotBlank()) {
                avatarCacheRuntime.captureCurrentSubjectRetirement(
                    subject = RaftAvatarCacheSubject.Member(MemberKind.Agent, agentKey),
                    serverId = serverKey
                )
            } else {
                null
            }
        return uploadAgentAvatarAndPublish(
            serverId = serverId,
            request = request,
            priority = priority,
            beforePublish = { profile ->
                val profileServerId = profile.serverId?.value?.trim()?.takeIf(String::isNotEmpty)
                if (
                    retirement != null &&
                    profile.kind == MemberKind.Agent &&
                    profile.id.value.trim() == agentKey &&
                    (profileServerId == null || profileServerId == serverKey)
                ) {
                    when (val receipt = avatarCacheRuntime.retireSubject(retirement, avatarCacheNativeCache)) {
                        RaftAvatarCacheClearReceipt.Success -> Unit
                        is RaftAvatarCacheClearReceipt.Failed ->
                            logger(
                                "shared_server_members_avatar_cache_retire result=failure " +
                                    "source=agent_avatar_upload stages=" +
                                    receipt.stages.joinToString(",") { it.name.lowercase() }
                            )
                    }
                }
            }
        )
    }

    private suspend fun uploadAgentAvatarAndPublish(
        serverId: ServerId,
        request: AgentAvatarUploadRequest,
        priority: DataRequestPriority,
        beforePublish: suspend (MemberProfile) -> Unit = {}
    ): DataResult<MemberProfile> {
        val result =
            try {
                memberRepository.uploadAgentAvatar(priority, request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger("shared_server_members_upload_agent_avatar_result agentId=${request.agentId.value} result=exception type=${throwable::class.simpleName}")
                return DataResult.Error(ScreenError(code = "agent_avatar_upload_exception", retryable = true))
            }
        if (result is DataResult.Content) {
            beforePublish(result.data)
            seedProfiles(serverId, listOf(result.data))
            processOwner(serverId)?.let { owner ->
                processCore.invalidateRecentAgents(owner, reason = "agent_avatar_uploaded")
            }
        }
        return result
    }

    suspend fun addChannelMember(
        serverId: ServerId,
        request: AddChannelMemberRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<ChannelMemberActionResult> =
        addChannelMember(serverId, request, priority, expectedOwner = null)

    @RaftCoreInternalApi suspend fun addChannelMember(
        owner: AuthenticatedRouteOwner,
        request: AddChannelMemberRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<ChannelMemberActionResult> {
        val normalizedOwner = owner.normalizedOrNull() ?: return staleChannelMembersOwnerResult()
        return addChannelMember(
            serverId = ServerId(normalizedOwner.serverId),
            request = request,
            priority = priority,
            expectedOwner = normalizedOwner
        )
    }

    private suspend fun addChannelMember(
        serverId: ServerId,
        request: AddChannelMemberRequest,
        priority: DataRequestPriority,
        expectedOwner: AuthenticatedRouteOwner?
    ): DataResult<ChannelMemberActionResult> {
        val serverKey = serverId.value.trim()
        val channelKey = request.channelId.value.trim()
        val binding = currentChannelMembersOwner(ServerId(serverKey)) ?: return authSessionRequiredResult()
        if (expectedOwner != null && !binding.matches(expectedOwner)) return staleChannelMembersOwnerResult()
        if (expectedOwner != null) {
            val permission = _state.value.channelMemberSlice(binding, ChannelId(channelKey))
            if (!permission.canAddMembersKnown || !permission.canAddMembers) {
                return DataResult.NoPermission(
                    PermissionBlocker(
                        code = "channel_member_add_not_allowed",
                        requiredCapability = "add_channel_members"
                    )
                )
            }
        }
        val result =
            try {
                memberRepository.addChannelMember(priority, request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger(
                    "shared_server_channel_member_add_result serverId=$serverKey channelId=$channelKey " +
                        "memberId=${request.memberId.value} result=exception type=${throwable::class.simpleName}"
                )
                return DataResult.Error(ScreenError(code = "channel_member_add_exception", retryable = true))
            }
        if (result is DataResult.Content) {
            if (currentChannelMembersOwner(ServerId(serverKey)) != binding) return staleChannelMembersOwnerResult()
            val member =
                result.data.member
                    ?: currentMemberProfile(serverId, request.memberId.value)
            if (member != null) {
                patchChannelMemberSlice(binding, channelKey, member, inMentionChannel = true, addedOnServer = serverId)
                patchMentionChannelMemberSuggestionSlices(serverKey, channelKey, member, inMentionChannel = true)
            }
        }
        return result
    }

    /**
     * Atomic batch add (task #352): the same owner-fence / capability gate as the
     * single add, but one request for mixed humans + agents. No per-member
     * fallback — the server validates the whole batch and rolls back on failure.
     */
    suspend fun addChannelMembersBatch(
        serverId: ServerId,
        request: AddChannelMembersBatchRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<AddChannelMembersBatchResult> =
        addChannelMembersBatch(serverId, request, priority, expectedOwner = null)

    @RaftCoreInternalApi suspend fun addChannelMembersBatch(
        owner: AuthenticatedRouteOwner,
        request: AddChannelMembersBatchRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<AddChannelMembersBatchResult> {
        val normalizedOwner = owner.normalizedOrNull() ?: return staleChannelMembersOwnerResult()
        return addChannelMembersBatch(
            serverId = ServerId(normalizedOwner.serverId),
            request = request,
            priority = priority,
            expectedOwner = normalizedOwner
        )
    }

    private suspend fun addChannelMembersBatch(
        serverId: ServerId,
        request: AddChannelMembersBatchRequest,
        priority: DataRequestPriority,
        expectedOwner: AuthenticatedRouteOwner?
    ): DataResult<AddChannelMembersBatchResult> {
        val serverKey = serverId.value.trim()
        val channelKey = request.channelId.value.trim()
        if (request.userIds.isEmpty() && request.agentIds.isEmpty()) {
            return DataResult.Error(ScreenError(code = "empty_member_batch", retryable = false))
        }
        val binding = currentChannelMembersOwner(ServerId(serverKey)) ?: return authSessionRequiredResult()
        if (expectedOwner != null && !binding.matches(expectedOwner)) return staleChannelMembersOwnerResult()
        if (expectedOwner != null) {
            val permission = _state.value.channelMemberSlice(binding, ChannelId(channelKey))
            if (!permission.canAddMembersKnown || !permission.canAddMembers) {
                return DataResult.NoPermission(
                    PermissionBlocker(
                        code = "channel_member_add_not_allowed",
                        requiredCapability = "add_channel_members"
                    )
                )
            }
        }
        val result =
            try {
                memberRepository.addChannelMembersBatch(priority, request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger(
                    "shared_server_channel_member_batch_add_result serverId=$serverKey channelId=$channelKey " +
                        "users=${request.userIds.size} agents=${request.agentIds.size} " +
                        "result=exception type=${throwable::class.simpleName}"
                )
                return DataResult.Error(ScreenError(code = "channel_member_batch_add_exception", retryable = true))
            }
        if (result is DataResult.Content) {
            if (currentChannelMembersOwner(ServerId(serverKey)) != binding) return staleChannelMembersOwnerResult()
            val addedIds = result.data.addedUserIds + result.data.addedAgentIds
            for (memberIdValue in addedIds) {
                val member = currentMemberProfile(serverId, memberIdValue) ?: continue
                patchChannelMemberSlice(binding, channelKey, member, inMentionChannel = true, addedOnServer = serverId)
                patchMentionChannelMemberSuggestionSlices(serverKey, channelKey, member, inMentionChannel = true)
            }
        }
        return result
    }

    suspend fun removeChannelMember(
        serverId: ServerId,
        request: RemoveChannelMemberRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<ChannelMemberActionResult> =
        removeChannelMember(serverId, request, priority, expectedOwner = null)

    @RaftCoreInternalApi suspend fun removeChannelMember(
        owner: AuthenticatedRouteOwner,
        request: RemoveChannelMemberRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<ChannelMemberActionResult> {
        val normalizedOwner = owner.normalizedOrNull() ?: return staleChannelMembersOwnerResult()
        return removeChannelMember(
            serverId = ServerId(normalizedOwner.serverId),
            request = request,
            priority = priority,
            expectedOwner = normalizedOwner
        )
    }

    private suspend fun removeChannelMember(
        serverId: ServerId,
        request: RemoveChannelMemberRequest,
        priority: DataRequestPriority,
        expectedOwner: AuthenticatedRouteOwner?
    ): DataResult<ChannelMemberActionResult> {
        val serverKey = serverId.value.trim()
        val channelKey = request.channelId.value.trim()
        val binding = currentChannelMembersOwner(ServerId(serverKey)) ?: return authSessionRequiredResult()
        if (expectedOwner != null && !binding.matches(expectedOwner)) return staleChannelMembersOwnerResult()
        if (expectedOwner != null) {
            val slice = _state.value.channelMemberSlice(binding, ChannelId(channelKey))
            val targetMember =
                slice.members.firstOrNull { member ->
                    member.id == request.memberId && member.kind == request.kind
                }
            val canRemoveTarget =
                !slice.storedStandIn &&
                    (targetMember?.canRemoveFromChannel ?: slice.canRemoveMembers)
            if (!canRemoveTarget) {
                return DataResult.NoPermission(PermissionBlocker(
                    code = "channel_member_remove_not_allowed",
                    requiredCapability = "remove_channel_members",
                ))
            }
        }
        val result =
            try {
                memberRepository.removeChannelMember(priority, request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger(
                    "shared_server_channel_member_remove_result serverId=$serverKey channelId=$channelKey " +
                        "memberId=${request.memberId.value} result=exception type=${throwable::class.simpleName}"
                )
                return DataResult.Error(ScreenError(code = "channel_member_remove_exception", retryable = true))
            }
        if (result is DataResult.Content) {
            if (currentChannelMembersOwner(ServerId(serverKey)) != binding) return staleChannelMembersOwnerResult()
            if (result.data.stillInChannel != null) {
                // Joint-channel human removal where the person remains in the channel through
                // another connected server: keep them in the roster (and @-mention suggestions)
                // and refresh the slice so server badges, origin, and removal capability reflect
                // the remaining servers.
                loadChannelMembers(
                    serverId = ServerId(serverKey),
                    channelId = request.channelId,
                    priority = priority,
                    force = true,
                    expectedOwner = expectedOwner,
                )
            } else {
                patchChannelMemberSlice(
                    binding = binding,
                    channelKey = channelKey,
                    memberId = request.memberId.value,
                    memberKind = request.kind,
                    inMentionChannel = false
                )
                removeMentionChannelMemberSuggestionSlices(
                    serverKey = serverKey,
                    channelKey = channelKey,
                    memberId = request.memberId.value,
                    memberKind = request.kind
                )
            }
        }
        return result
    }

    /**
     * Web `useChannelMembers.changeMemberRole`: the role write, then (on success) the channel's
     * roster read again so the row's tag and its next action follow the server's answer. A refused
     * write leaves the slice as it was.
     */
    @RaftCoreInternalApi suspend fun changeChannelMemberRole(
        owner: AuthenticatedRouteOwner,
        request: ChangeChannelMemberRoleRequest,
        priority: DataRequestPriority = DataRequestPriority.Foreground
    ): DataResult<ChannelMemberRoleChangeResult> {
        val normalizedOwner = owner.normalizedOrNull() ?: return staleChannelMembersOwnerResult()
        val serverKey = normalizedOwner.serverId
        val channelKey = request.channelId.value.trim()
        val binding = currentChannelMembersOwner(ServerId(serverKey)) ?: return authSessionRequiredResult()
        if (!binding.matches(normalizedOwner)) return staleChannelMembersOwnerResult()
        if (!_state.value.channelMemberSlice(binding, ChannelId(channelKey)).canChangeMemberRoles) {
            return DataResult.NoPermission(PermissionBlocker(
                code = "channel_member_role_not_allowed",
                requiredCapability = "change_channel_member_roles",
            ))
        }
        val result =
            try {
                memberRepository.changeChannelMemberRole(priority, request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                logger(
                    "shared_server_channel_member_role_result serverId=$serverKey channelId=$channelKey " +
                        "memberId=${request.memberId.value} result=exception type=${throwable::class.simpleName}"
                )
                return DataResult.Error(ScreenError(code = "channel_member_role_exception", retryable = true))
            }
        logger(
            "shared_server_channel_member_role_result serverId=$serverKey channelId=$channelKey " +
                "memberId=${request.memberId.value} role=${request.role.wireValue} result=${result::class.simpleName}"
        )
        if (result is DataResult.Content && currentChannelMembersOwner(ServerId(serverKey)) == binding) {
            loadChannelMembers(owner = normalizedOwner, channelId = request.channelId, priority = priority, force = true)
        }
        return result
    }

    fun applyPresence(serverId: ServerId, event: MemberPresenceUpdated) {
        // task #136: presence facts go ONLY to the process registry (the SSOT)
        // under this server's owner partition; readers combine the registry.
        // Owner + generation come from ONE frozen write binding — the
        // registry rejects the write if the generation was retired by a
        // concurrent auth clear.
        val write = presenceWrite(serverId) ?: return
        presenceRegistry.apply(write.owner, event, write.writeGeneration)
    }

    /** Capture before issuing a current agent-detail request. */
    @RaftCoreInternalApi fun beginAgentDetailPresenceProjection(
        serverId: ServerId,
        agentId: MemberId
    ): ProcessPresenceProjectionRequest? {
        val write = presenceWrite(serverId) ?: return null
        return presenceRegistry.captureDetailProjectionRequest(
            owner = write.owner,
            memberId = agentId.value,
            writeGeneration = write.writeGeneration
        )
    }

    /** Capture before issuing a durable Activity-history request. */
    @RaftCoreInternalApi fun beginAgentActivityPresenceProjection(
        serverId: ServerId,
        agentId: MemberId
    ): ProcessPresenceProjectionRequest? {
        val write = presenceWrite(serverId) ?: return null
        return presenceRegistry.captureHistoricalProjectionRequest(
            owner = write.owner,
            memberId = agentId.value,
            writeGeneration = write.writeGeneration
        )
    }

    @RaftCoreInternalApi fun applyAgentActivitySnapshot(
        request: ProcessPresenceProjectionRequest?,
        agentId: MemberId,
        activity: List<AgentActivityEntry>
    ) {
        if (request == null || request.source != ProcessPresenceProjectionSource.Historical) return
        val projection = activity.latestAgentActivityStatusProjection() ?: return
        applyAgentActivityProjection(request, agentId, projection)
    }

    @RaftCoreInternalApi fun applyAgentDetailSnapshot(
        request: ProcessPresenceProjectionRequest?,
        detail: AgentDetailSnapshot
    ) {
        if (request == null || request.source != ProcessPresenceProjectionSource.DetailCurrent) return
        // Agent detail summary.activity is the current server state. Prefer it
        // over the durable trajectory so an old run_command row cannot become
        // current after the agent stopped (or vice versa). Only this current
        // snapshot may replace a sequenced fact, and only under the request
        // fence captured before the network call.
        val currentProjection = detail.summary.agentActivityStatusFallbackProjection()
        val projection = currentProjection ?: detail.activity.latestAgentActivityStatusProjection() ?: return
        applyAgentActivityProjection(
            request =
                if (currentProjection != null) {
                    request
                } else {
                    request.copy(
                        source = ProcessPresenceProjectionSource.Historical,
                        requestVersion = 0L,
                        baseRequestVersion = null
                    )
                },
            agentId = detail.agentId,
            projection = projection
        )
    }

    private fun applyAgentActivityProjection(
        request: ProcessPresenceProjectionRequest,
        agentId: MemberId,
        projection: AgentActivityStatusProjection
    ) {
        val memberId = agentId.value.trim()
        if (memberId.isBlank() || memberId != request.memberId) return
        // Gap-fill path: never displaces a seq-carrying realtime fact, and
        // (task #137(b)) the registry's evidence watermark rejects a stale
        // or evidence-less snapshot once fresher evidence has been seen. A
        // current detail summary uses the stronger request-fenced path.
        presenceRegistry.applyProjection(
            request = request,
            event = projection.toMemberPresenceUpdated(agentId),
            evidenceTimestamp = projection.evidenceTimestamp
        )
    }

    suspend fun refreshMembers(
        serverId: ServerId,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        force: Boolean = false,
        reason: String = "unspecified"
    ): DataResult<Unit> {
        return loadMembersIntoStore(serverId, priority, force, reason, expectedOwner = null)
    }

    /**
     * The roster read behind Home's agent-status projection (every Home load). With incremental
     * sync on and the roster already held (loaded from the server, not only durable-seeded), Home
     * uses that roster: the change log and the jittered `/agents` refetch keep it current, so a
     * Home reload never reads `/members` + `/agents` + `/machines` again (a reconnect's Home
     * reloads otherwise undid the agents-only refetch, Tenny 10-27). Sync off, or nothing held
     * yet: the cached / network load as before.
     */
    @RaftCoreInternalApi suspend fun refreshMembersForHomeProjection(
        serverId: ServerId,
        priority: DataRequestPriority,
        reason: String,
    ): DataResult<Unit> {
        val key = serverId.value.normalizedServerMembersId()
        if (key != null && incrementalSyncCoversRoster(ServerId(key)) && holdsServerLoadedRoster(ServerId(key))) {
            logger("store_load domain=server_members serverId=$key result=sync_roster_held network=false reason=$reason")
            return DataResult.Content(Unit)
        }
        return refreshMembers(serverId, priority = priority, force = false, reason = reason)
    }

    /** Whether incremental sync keeps [serverId]'s lists current (the provider's per-server flag decision). */
    @RaftCoreInternalApi fun incrementalSyncCovers(serverId: ServerId): Boolean {
        val key = serverId.value.normalizedServerMembersId() ?: return false
        return incrementalSyncCoversRoster(ServerId(key))
    }

    /** A roster of the current owner loaded from the server (a durable seed alone does not count). */
    private fun holdsServerLoadedRoster(serverId: ServerId): Boolean {
        val binding = currentDirectoryOwnerBinding(serverId) ?: return false
        val entry = _state.value.entriesByServerId[serverId.value] ?: return false
        return entry.matches(binding) && entry.status == SharedServerMembersLoadStatus.Loaded && !entry.seededFromDurable
    }

    @RaftCoreInternalApi suspend fun refreshMembers(
        owner: AuthenticatedRouteOwner,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        force: Boolean = false,
        reason: String = "unspecified"
    ): DataResult<Unit> {
        val normalizedOwner = owner.normalizedOrNull()
            ?: return DataResult.Error(ScreenError(code = "members_owner_stale", retryable = true))
        return loadMembersIntoStore(
            serverId = ServerId(normalizedOwner.serverId),
            priority = priority,
            force = force,
            reason = reason,
            expectedOwner = normalizedOwner
        )
    }

    private suspend fun loadMembersIntoStore(
        serverId: ServerId,
        priority: DataRequestPriority,
        force: Boolean,
        reason: String,
        expectedOwner: AuthenticatedRouteOwner?
    ): DataResult<Unit> {
        val startedAt = TimeSource.Monotonic.markNow()
        val key = serverId.value.trim()
        if (key.isBlank()) {
            logger(
                "store_load domain=server_members serverId= result=error code=server_missing " +
                    "force=$force priority=${priority.name} reason=$reason " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
            return DataResult.Error(ScreenError(code = "server_missing", retryable = false))
        }
        val owner = processOwner(ServerId(key))
        if (owner == null) {
            logger(
                "store_load domain=server_members serverId=$key result=error code=members_owner_missing " +
                    "force=$force priority=${priority.name} reason=$reason " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
            return authSessionRequiredResult()
        }
        val directoryBinding = currentDirectoryOwnerBinding(ServerId(key))?.takeIf { it.matches(owner) }
        if (directoryBinding == null) {
            // Was silent: a Retry that ends here never reached the network and left no trace.
            logger(
                "store_load domain=server_members serverId=$key result=error code=members_binding_missing " +
                    "force=$force priority=${priority.name} reason=$reason " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
            return authSessionRequiredResult()
        }
        if (expectedOwner != null && !directoryBinding.matches(expectedOwner)) {
            return DataResult.Error(ScreenError(code = "members_owner_stale", retryable = true))
        }
        // Data-layer plan step 3: the epoch is captured before the request so a roster that lands
        // after sign-out / lost access is never persisted; then paint the durable roster (cold start,
        // first visit) before the network answers.
        val durableEpoch = durableStore?.epoch
        synchronized(recencyLock) {
            if (serverRecency.remove(key)) serverRecency.add(key)
        }
        hydrateFromDurable(ServerId(key))
        // The forced reconnect refill writes agent status back; so does any later load while a
        // transport advance's refill is still pending (that refill failed, e.g. cancelled in the
        // background: Hands 81ad5dae), or agents stay "offline" until their next realtime event.
        val presenceWriteBinding = presenceWrite(ServerId(key))?.takeIf { it.owner == owner }
        val rosterRefillPending =
            presenceWriteBinding?.let { presenceRegistry.needsRosterRefill(it.owner) } == true
        val rosterPresenceRequest =
            if (!force && !rosterRefillPending) {
                null
            } else {
                presenceWriteBinding
                    ?.let { write ->
                        presenceRegistry.captureRosterProjectionRequest(
                            owner = write.owner,
                            writeGeneration = write.writeGeneration
                        )
                    }
            }
        val localSeed =
            mutex.withLock {
                publishedProcessVersionsByOwner.keys.removeAll { binding ->
                    binding.serverId == key && binding != directoryBinding
                }
                if (publishedProcessVersionsByOwner[directoryBinding] == null) {
                    cachedLoadedSnapshot(key, directoryBinding, force = false)
                } else {
                    null
                }
            }
        if (localSeed != null) {
            val seedResult =
                processCore.seedIfAbsent(
                    owner = owner,
                    snapshot = localSeed,
                    ownerWriteGeneration = directoryBinding.writeGeneration
                )
            mutex.withLock {
                if (seedResult.inserted && publishedProcessVersionsByOwner[directoryBinding] == null) {
                    publishedProcessVersionsByOwner[directoryBinding] = seedResult.version
                }
            }
        }
        val loadFromProcess: suspend (Boolean) -> ProcessServerMembersLoadResult = { loadForce ->
            processCore.load(
                owner = owner,
                priority = priority,
                force = loadForce,
                reason = reason,
                ownerWriteGeneration = directoryBinding.writeGeneration,
                onFlight = { permit ->
                    mutex.withLock {
                        processCore.commitFlightIfCurrent(permit) {
                            if (currentDirectoryOwnerBinding(ServerId(key)) != directoryBinding) {
                                return@commitFlightIfCurrent
                            }
                            val previous = _state.value.entriesByServerId[key]
                                ?.takeIf { it.matches(directoryBinding) }
                            if (previous.keepsLoadedStatusDuring(priority)) {
                                // Task #60: a background revalidation (app resume, socket
                                // reconnect, Home agent-status projection) of a roster already on
                                // screen must not flip it to InFlight and back. Each flip replaced
                                // the whole members state and recomposed every roster reader, so
                                // an unchanged roster now publishes nothing.
                                return@commitFlightIfCurrent
                            }
                            putEntry(
                                key,
                                (previous ?: directoryBinding.emptyServerMembersEntry()).copy(
                                    status = SharedServerMembersLoadStatus.InFlight,
                                    errorCode = null
                                )
                            )
                        }
                    }
                }
            )
        }
        var processResult = loadFromProcess(force)
        // Hands 291310aa: a same-owner invalidation (presence transport reconnect right after a
        // server switch) retires the flight this load joined and starts a replacement. The retired
        // result is unpublishable, but the owner is still current: follow the replacement flight
        // (or its fresh cache) instead of surfacing members_owner_stale, which the Members page
        // showed as a load error on its first open.
        var supersededRetries = 0
        while (
            !processResult.publicationCurrent &&
            supersededRetries < SharedServerMembersSupersededFlightRetries &&
            processOwner(ServerId(key)) == owner &&
            currentDirectoryOwnerBinding(ServerId(key)) == directoryBinding
        ) {
            supersededRetries += 1
            logger(
                "store_load domain=server_members serverId=$key result=superseded_flight_rejoin " +
                    "attempt=$supersededRetries force=$force priority=${priority.name} reason=$reason " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
            processResult = loadFromProcess(false)
        }
        val currentOwner = processOwner(ServerId(key))
        if (
            !processResult.publicationCurrent ||
            currentOwner != owner ||
            currentDirectoryOwnerBinding(ServerId(key)) != directoryBinding
        ) {
            logger(
                "store_load domain=server_members serverId=$key result=stale_owner_ignored " +
                    "force=$force priority=${priority.name} reason=$reason " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
            return DataResult.Error(ScreenError(code = "members_owner_stale", retryable = true))
        }
        // A non-forced load may be answered from the process cache (or a durable seed) read before the
        // transport advance: that is not the server's current status, so it refills nothing.
        val rosterPresenceRequestForResult =
            rosterPresenceRequest?.takeIf { force || !processResult.cacheHit }
        if (rosterPresenceRequest != null && rosterPresenceRequestForResult == null) {
            logger(
                "store_load domain=server_members serverId=$key presence_refill=skipped cause=cache_hit " +
                    "force=$force reason=$reason"
            )
        }
        beforeProcessPublication()
        val publishStartedAt = TimeSource.Monotonic.markNow()
        var durableSnapshot: MemberSnapshot? = null
        var accessLost = false
        val publication = mutex.withLock {
            if (currentDirectoryOwnerBinding(ServerId(key)) != directoryBinding) {
                return@withLock DataResult.Error(ScreenError(code = "members_owner_stale", retryable = true))
            }
            processCore.commitIfCurrent(processResult) {
                if (
                    processResult.version > 0L &&
                    publishedProcessVersionsByOwner[directoryBinding] == processResult.version &&
                    // An LRU-evicted or durable-seeded roster must be republished from this result.
                    _state.value.entriesByServerId[key]
                        ?.takeIf { it.matches(directoryBinding) && !it.seededFromDurable } != null
                ) {
                    logger(
                        "store_load domain=server_members serverId=$key result=version_unchanged " +
                            "version=${processResult.version} force=$force priority=${priority.name} reason=$reason " +
                            "reduceMs=${processResult.reduceMs} publishMs=${publishStartedAt.elapsedNow().inWholeMilliseconds} " +
                            "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                    )
                    // A non-forced caller (Members page, Home) that joined this forced flight may
                    // have published the same version first, without a roster presence request.
                    // The reconnect rebaseline already cleared the owner's facts, so the forced
                    // caller must still project the roster's current status, or every agent stays
                    // "offline" until its next realtime event (Hands f75b5d1c, server switch).
                    val unchanged = processResult.result
                    if (unchanged is DataResult.Content && unchanged.data.deletedAgents.isNotEmpty()) {
                        val normalizedKey = unchanged.data.server.id.value.trim().ifBlank { key }
                        mergeDeletedAgentsIntoState(normalizedKey, unchanged.data.deletedAgents)
                    }
                    if (rosterPresenceRequestForResult != null && unchanged is DataResult.Content) {
                        val normalizedKey = unchanged.data.server.id.value.trim().ifBlank { key }
                        applyAuthoritativeRosterPresence(
                            request = rosterPresenceRequestForResult,
                            serverId = normalizedKey,
                            freshRoster = processResult.startedByCaller,
                            profiles =
                                unchanged.data.members
                                    .filterServerRosterMembers(normalizedKey)
                                    .filterDeletedAgents(normalizedKey),
                            completesRosterRefill = true,
                            filteredOut =
                                unchanged.data.members.rosterPresenceFilteredOut(
                                    unchanged.data.members
                                        .filterServerRosterMembers(normalizedKey)
                                        .filterDeletedAgents(normalizedKey)
                                )
                        )
                    }
                    processResult.result.map { Unit }
                } else {
                    val previous = _state.value.entriesByServerId[key]
                        ?.takeIf { it.matches(directoryBinding) }
                    val result = processResult.result
                    when (result) {
                        is DataResult.Content -> {
                            val normalizedKey = result.data.server.id.value.trim().ifBlank { key }
                            val snapshot =
                                result.data.copy(
                                    members =
                                        movingTracker.withMovesSince(
                                            serverId = normalizedKey,
                                            members =
                                                authoritativeProfilesForPublication(
                                                    key = normalizedKey,
                                                    profiles =
                                                        result.data.members
                                                            .filterServerRosterMembers(normalizedKey)
                                                            .filterDeletedAgents(normalizedKey)
                                                ),
                                            since = processResult.movesAtRequest,
                                        )
                                )
                            applyAuthoritativeRosterPresence(
                                request = rosterPresenceRequestForResult,
                                serverId = normalizedKey,
                                profiles = snapshot.members,
                                freshRoster = processResult.startedByCaller,
                                completesRosterRefill = true,
                                filteredOut = result.data.members.rosterPresenceFilteredOut(snapshot.members)
                            )
                            cacheProfiles(normalizedKey, snapshot.members, replaceReadiness = true)
                            // task #344 evidence lane: if this roster refresh replaced a member's
                            // concrete avatar with nothing, say which wire shape arrived. The
                            // `roster_merge`/`cache_*` lanes catch merge-path drops; this one
                            // catches a wholesale roster swap that carries a sparse member.
                            val previousById =
                                _state.value.entriesByServerId[normalizedKey]
                                    ?.members
                                    ?.associateBy { it.id.value.trim() }
                                    .orEmpty()
                            snapshot.members.forEach { next ->
                                val prior = previousById[next.id.value.trim()] ?: return@forEach
                                logMemberAvatarUrlDropped(
                                    serverKey = normalizedKey,
                                    existing = prior,
                                    incoming = next,
                                    merged = next,
                                    source = "roster_swap"
                                )
                            }
                            putEntry(
                                normalizedKey,
                                SharedServerMembersEntry(
                                    serverId = normalizedKey,
                                    ownerEnvironmentId = directoryBinding.environmentId,
                                    ownerAccountId = directoryBinding.accountId,
                                    ownerWriteGeneration = directoryBinding.writeGeneration,
                                    server = snapshot.server,
                                    members = snapshot.members,
                                    status = SharedServerMembersLoadStatus.Loaded,
                                    errorCode = null
                                )
                            )
                            val activeAgentIds =
                                snapshot.members
                                    .asSequence()
                                    .filter { it.kind == MemberKind.Agent }
                                    .mapNotNull { it.id.value.normalizedServerMembersId() }
                                    .toSet()
                            mergeDeletedAgentsIntoState(normalizedKey, result.data.deletedAgents, activeAgentIds = activeAgentIds)
                            if (normalizedKey != key) removeEntry(key)
                            if (normalizedKey == key) durableSnapshot = snapshot
                            logger(
                                "shared_server_members_load_result serverId=$normalizedKey result=content members=${snapshot.members.size}"
                            )
                            logger(
                                "store_load domain=server_members serverId=$normalizedKey result=content members=${snapshot.members.size} " +
                                    "version=${processResult.version} force=$force priority=${priority.name} reason=$reason " +
                                    "reduceMs=${processResult.reduceMs} publishMs=${publishStartedAt.elapsedNow().inWholeMilliseconds} " +
                                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                            )
                            publishedProcessVersionsByOwner[directoryBinding] = processResult.version
                        }
                        is DataResult.Empty -> {
                            putEntry(
                                key,
                                SharedServerMembersEntry(
                                    serverId = key,
                                    ownerEnvironmentId = directoryBinding.environmentId,
                                    ownerAccountId = directoryBinding.accountId,
                                    ownerWriteGeneration = directoryBinding.writeGeneration,
                                    server = previous?.server,
                                    members = emptyList(),
                                    status = SharedServerMembersLoadStatus.Loaded,
                                    errorCode = null
                                )
                            )
                            logger("shared_server_members_load_result serverId=$key result=empty")
                            logger(
                                "store_load domain=server_members serverId=$key result=empty code=${result.reason.name} " +
                                    "version=${processResult.version} force=$force priority=${priority.name} reason=$reason " +
                                    "reduceMs=${processResult.reduceMs} publishMs=${publishStartedAt.elapsedNow().inWholeMilliseconds} " +
                                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                            )
                            publishedProcessVersionsByOwner[directoryBinding] = processResult.version
                        }
                        is DataResult.Error -> if (previous.lostAccessOnValidation(result)) {
                            removeLostAccessRoster(key, directoryBinding)
                            accessLost = true
                        } else {
                            markFailure(key, previous, result.error.code)
                            logger("shared_server_members_load_result serverId=$key result=error code=${result.error.code}")
                        }
                        is DataResult.NoPermission -> if (previous.lostAccessOnValidation(result)) {
                            removeLostAccessRoster(key, directoryBinding)
                            accessLost = true
                        } else {
                            markFailure(key, previous, result.blocker.code)
                            logger("shared_server_members_load_result serverId=$key result=no_permission code=${result.blocker.code}")
                        }
                    }
                    result.map { Unit }
                }
            } ?: DataResult.Error(ScreenError(code = "members_owner_stale", retryable = true))
        }
        // Tenny rule 1: the roster belongs to the environment + account + server it was requested
        // for (directoryBinding), even if the user switched servers meanwhile; the epoch fences an
        // account boundary or eviction that happened during the request.
        val persisted = durableSnapshot
        if (persisted != null && durableEpoch != null) {
            durableStore?.write(directoryBinding.durableKey(), persisted, durableEpoch)
        }
        if (accessLost) {
            durableStore?.evictServer(key, directoryBinding.accountId)
            avatarRefStore?.forgetServer(key)
        }
        if (publication is DataResult.Content || publication is DataResult.Empty) {
            noteServerMembersRealtimeSync(key)
        }
        return publication
    }

    /**
     * Joint channels list peer-server agents. They are not on this server's roster, so after a
     * reconnect rebaseline the forced roster refill never repopulates them and every peer agent
     * rendered the neutral "—". The channel-members response carries their live `activity`
     * (non-guest projection only); write it through the roster refill's request-fenced current
     * projection. Agents of this server are left to the roster refill (unchanged behaviour), and
     * rows without live activity (guest projection, failed activity batch) write nothing.
     */
    private fun applyPeerAgentChannelPresence(
        request: ProcessPresenceRosterProjectionRequest?,
        serverId: String,
        profiles: List<MemberProfile>,
        liveActivityAgentIds: Set<String>
    ) {
        if (request == null || request.owner.serverId != serverId) return
        applyAuthoritativeRosterPresence(
            request = request,
            serverId = serverId,
            profiles =
                profiles.filter { profile ->
                    profile.isPeerServerLiveActivityAgent(serverId, liveActivityAgentIds)
                }
        )
    }

    /**
     * Reconnect repair for one store: the forced roster refill first (current-server presence is
     * not held behind peer slice reloads, which each hold [mutex] across their request), then the
     * peer-agent channel slices. A roster failure still lets the peer refresh run; the caller then
     * schedules [retryPresenceTransportRefill].
     */
    @RaftCoreInternalApi suspend fun refreshAfterPresenceTransportConnected(
        serverId: ServerId,
        transport: ProcessPresenceTransportEpoch,
        reason: String
    ): DataResult<Unit> {
        val roster =
            runCatchingPreservingCancellation {
                refreshMembers(serverId, DataRequestPriority.Background, force = true, reason = reason)
            }
        refreshPeerAgentChannelPresence(serverId, transport, reason)
        val result = roster.getOrThrow()
        if (result is DataResult.Error) {
            logger(
                "presence_transport_refill serverId=${serverId.value.trim()} epoch=${transport.epoch} " +
                    "result=refresh_failed attempt=1 code=${result.error.code} reason=$reason"
            )
        }
        return result
    }

    /**
     * The one retry of a failed reconnect roster refill (Hands 81ad5dae: the refill was cancelled
     * while the app went to the background, `http_0`, and agents stayed "offline"). Waits
     * [presenceRefillRetryDelay], then refetches only while [transport] is still the server's
     * current one (a newer connect owns its own refill) and the refill is still pending. Past that,
     * the next successful roster load of any kind writes the status back
     * ([ProcessMemberPresenceRegistry.needsRosterRefill]).
     */
    @RaftCoreInternalApi suspend fun retryPresenceTransportRefill(
        serverId: ServerId,
        transport: ProcessPresenceTransportEpoch,
        reason: String,
        /** Sync-on reconnect: the refill was the `/agents` read ([refreshAgents]). */
        agentsOnly: Boolean = false
    ): DataResult<Unit>? {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return null
        val requested = transport.normalizedOrNull() ?: return null
        delay(presenceRefillRetryDelay)
        if (currentPresenceTransport(ServerId(serverKey)) != requested) {
            logger(
                "presence_transport_refill serverId=$serverKey epoch=${requested.epoch} result=retry_skipped " +
                    "cause=transport_changed reason=$reason"
            )
            return null
        }
        if (presenceOwner(ServerId(serverKey))?.let(presenceRegistry::needsRosterRefill) != true) {
            logger(
                "presence_transport_refill serverId=$serverKey epoch=${requested.epoch} result=retry_skipped " +
                    "cause=not_pending reason=$reason"
            )
            return null
        }
        val retried =
            if (agentsOnly) refreshAgents(ServerId(serverKey), reason = reason)
            else refreshMembers(ServerId(serverKey), DataRequestPriority.Background, force = true, reason = reason)
        logger(
            "presence_transport_refill serverId=$serverKey epoch=${requested.epoch} attempt=2 " +
                (if (retried is DataResult.Error) "result=refresh_failed code=${retried.error.code}" else "result=refilled") +
                " reason=$reason"
        )
        return retried
    }

    /**
     * Background-refreshes the current owner's loaded channel slices that list peer-server agents
     * with live activity, so a reconnect rebaseline repopulates their presence facts.
     *
     * [transport] is the connect event's epoch: once the registry moved past it, a newer connect
     * owns the repair, so the run stops before its next slice. At most one run per server is in
     * flight; a trigger arriving meanwhile is coalesced into one follow-up run for the newest
     * transport (dropped when it is the transport already being repaired).
     */
    @RaftCoreInternalApi suspend fun refreshPeerAgentChannelPresence(
        serverId: ServerId,
        transport: ProcessPresenceTransportEpoch,
        reason: String
    ) {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return
        val requested = transport.normalizedOrNull() ?: return
        synchronized(peerRefreshLock) {
            // Connect handlers run concurrently, so triggers can arrive out of order. Only a
            // trigger for the CURRENT transport may start or become pending: a late stale one
            // must not overwrite a newer pending trigger (its follow-up would stop at the stale
            // check and the newest transport would never be repaired). Checked under the lock so
            // the check and the pending write are one decision.
            if (currentPresenceTransport(ServerId(serverKey)) != requested) return
            if (serverKey in peerRefreshActive) {
                peerRefreshPending[serverKey] = requested
                return
            }
            peerRefreshActive += serverKey
        }
        var target: ProcessPresenceTransportEpoch? = requested
        try {
            while (target != null) {
                val ran: ProcessPresenceTransportEpoch = target
                refreshPeerAgentChannelSlices(serverKey, ran, reason)
                target =
                    synchronized(peerRefreshLock) {
                        val next = peerRefreshPending.remove(serverKey)?.takeIf { it != ran }
                        if (next == null) peerRefreshActive -= serverKey
                        next
                    }
            }
        } finally {
            // Only reached with a target on cancellation / failure (store or scope teardown):
            // a pending trigger is dropped with the run, not handed on.
            if (target != null) {
                synchronized(peerRefreshLock) {
                    peerRefreshActive -= serverKey
                    peerRefreshPending.remove(serverKey)
                }
            }
        }
    }

    private suspend fun refreshPeerAgentChannelSlices(
        serverKey: String,
        transport: ProcessPresenceTransportEpoch,
        reason: String
    ) {
        val channelIds =
            currentOwnerChannelMemberSlices(ServerId(serverKey))
                .filter { slice -> slice.hasPeerServerPresenceAgents(serverKey) }
                .map { it.channelId }
                .distinct()
        for (channelId in channelIds) {
            // Checked before every slice (the first included): a newer connect owns the repair.
            if (currentPresenceTransport(ServerId(serverKey)) != transport) {
                logger("shared_server_channel_members_peer_refresh serverId=$serverKey result=stale_transport_stopped")
                return
            }
            refreshChannelMembersBestEffort(ServerId(serverKey), ChannelId(channelId), reason)
        }
    }

    /**
     * [completesRosterRefill]: [profiles] are the server's whole agent roster (`/members` or
     * `/agents`), so applying them ends a pending transport-advance refill. Peer-agent channel
     * slices carry other servers' agents only and leave it pending.
     */
    private fun applyAuthoritativeRosterPresence(
        request: ProcessPresenceRosterProjectionRequest?,
        serverId: String,
        profiles: List<MemberProfile>,
        completesRosterRefill: Boolean = false,
        filteredOut: List<MemberProfile> = emptyList(),
        /**
         * [profiles] came from a network read this caller started after capturing [request]: they may
         * replace a seq-carrying fact a missed push left stale (web `loadAgents`). A push during the
         * read still wins (the request's mutation fence). Cache hits and joined reads only fill gaps.
         */
        freshRoster: Boolean = false
    ) {
        if (request == null || request.owner.serverId != serverId) return
        if (completesRosterRefill) presenceRegistry.completeRosterRefill(request)
        val diagnostics = if (completesRosterRefill) RosterPresenceProjectionDiagnostics() else null
        profiles.forEach { profile ->
            if (profile.kind != MemberKind.Agent) return@forEach
            val memberId = profile.id.value.trim()
            if (!profile.agentDeletedAt.isNullOrBlank()) {
                diagnostics?.deleted?.add(memberId)
                return@forEach
            }
            // No usable roster status (e.g. lifecycle `active` with no runtime activity, which is
            // not liveness — Tenny, PR #3856): write nothing. The registry keeps the member's
            // fact carried over the transport advance, if any; with none it stays unknown.
            val status =
                profile.agentStatus ?: run {
                    diagnostics?.skipped?.add("$memberId:${profile.agentLifecycleStatus ?: "none"}")
                    return@forEach
                }
            val memberRequest = request.memberRequest(profile.id.value, freshRoster = freshRoster) ?: return@forEach
            if (status.presence == Presence.Offline) diagnostics?.offline?.add(memberId)
            diagnostics?.let { it.projected += 1 }
            presenceRegistry.applyProjection(
                request = memberRequest,
                event =
                    MemberPresenceUpdated(
                        memberId = profile.id,
                        presence = status.presence,
                        kind = MemberKind.Agent,
                        agentStatus = status,
                        statusLabel = status.label,
                        deliveryHold = profile.agentDeliveryHold,
                        runningWorkers = profile.agentRunningWorkers,
                        serviceTier = profile.agentServiceTier,
                        appliedReasoningEffort = profile.agentAppliedReasoningEffort,
                        liveWait = profile.agentLiveWait.liveWait,
                        serverSeq = null
                    )
            )
        }
        if (diagnostics != null) {
            val filteredAgents = filteredOut.filter { it.kind == MemberKind.Agent }
            val retained = presenceRegistry.carriedOverMemberIds(request.owner).sorted()
            logger(
                "roster_presence_projection serverId=$serverId agents=${profiles.count { it.kind == MemberKind.Agent }} " +
                    "projected=${diagnostics.projected} fresh=$freshRoster " +
                    "offline=${diagnostics.offline.size}${diagnostics.offline.rosterPresenceSample()} " +
                    "retained=${retained.size}${retained.rosterPresenceSample()} " +
                    "skipped=${diagnostics.skipped.size}${diagnostics.skipped.rosterPresenceSample()} " +
                    "deleted=${diagnostics.deleted.size}${diagnostics.deleted.rosterPresenceSample()} " +
                    "filtered=${filteredAgents.size}" +
                    filteredAgents
                        .map { "${it.id.value.trim()}:${it.serverId?.value?.trim().orEmpty().ifBlank { "none" }}" }
                        .rosterPresenceSample()
            )
        }
    }

    suspend fun loadChannelMembers(
        serverId: ServerId,
        channelId: ChannelId,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        force: Boolean = false
    ): DataResult<ChannelMemberSnapshot> =
        loadChannelMembers(serverId, channelId, priority, force, expectedOwner = null)

    @RaftCoreInternalApi suspend fun loadChannelMembers(
        owner: AuthenticatedRouteOwner,
        channelId: ChannelId,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        force: Boolean = false
    ): DataResult<ChannelMemberSnapshot> {
        val normalizedOwner = owner.normalizedOrNull() ?: return staleChannelMembersOwnerResult()
        return loadChannelMembers(
            serverId = ServerId(normalizedOwner.serverId),
            channelId = channelId,
            priority = priority,
            force = force,
            expectedOwner = normalizedOwner
        )
    }

    private suspend fun loadChannelMembers(
        serverId: ServerId,
        channelId: ChannelId,
        priority: DataRequestPriority,
        force: Boolean,
        expectedOwner: AuthenticatedRouteOwner?
    ): DataResult<ChannelMemberSnapshot> {
        val serverKey = serverId.value.trim()
        val channelKey = channelId.value.trim()
        if (serverKey.isBlank() || channelKey.isBlank()) {
            return DataResult.Error(ScreenError(code = "channel_members_scope_missing", retryable = false))
        }
        val initialBinding = currentChannelMembersOwner(ServerId(serverKey)) ?: return authSessionRequiredResult()
        if (expectedOwner != null && !initialBinding.matches(expectedOwner)) {
            return staleChannelMembersOwnerResult()
        }
        val scope = initialBinding.scope(ChannelId(channelKey))
            ?: return DataResult.Error(ScreenError(code = "channel_members_owner_missing", retryable = true))
        cachedLoadedChannelSnapshot(scope, initialBinding.writeGeneration, force)?.let {
            return DataResult.Content(it)
        }
        return mutex.withLock {
            val admittedBinding = currentChannelMembersOwner(ServerId(serverKey))
            if (admittedBinding != initialBinding) {
                return@withLock staleChannelMembersOwnerResult()
            }
            cachedLoadedChannelSnapshot(scope, admittedBinding.writeGeneration, force)?.let {
                return@withLock DataResult.Content(it)
            }
            val previous = _state.value.channelMemberSlices[scope]
            val previousInMemory = previous?.takeIf {
                it.ownerWriteGeneration == admittedBinding.writeGeneration
            }
            // Offline-first: nothing in memory for this channel yet: the stored rows stand in, read-only.
            val previousForBinding =
                if (previousInMemory == null || (previousInMemory.members.isEmpty() && previousInMemory.status != SharedServerMembersLoadStatus.Loaded)) {
                    channelMembersOffline?.read(scope)?.let { stored ->
                        SharedServerChannelMembersSlice(
                            environmentId = scope.environmentId,
                            accountId = scope.accountId,
                            serverId = scope.serverId,
                            channelId = scope.channelId,
                            ownerWriteGeneration = admittedBinding.writeGeneration,
                            members = authoritativeProfilesForPublication(key = serverKey, profiles = stored.members.filterDeletedAgents(serverKey)),
                            externalMembers = stored.externalMembers,
                            storedStandIn = true,
                        )
                    } ?: previousInMemory
                } else {
                    previousInMemory
                }
            putChannelSlice(
                scope,
                (previousForBinding ?: SharedServerChannelMembersSlice(
                    environmentId = scope.environmentId,
                    accountId = scope.accountId,
                    serverId = serverKey,
                    channelId = channelKey,
                    ownerWriteGeneration = admittedBinding.writeGeneration
                )).copy(
                    environmentId = scope.environmentId,
                    accountId = scope.accountId,
                    serverId = scope.serverId,
                    channelId = scope.channelId,
                    ownerWriteGeneration = admittedBinding.writeGeneration,
                    status = SharedServerMembersLoadStatus.InFlight,
                    errorCode = null
                )
            )
            // Same request-time fence as the forced roster refill: captured BEFORE the request so a
            // response that lands after a reconnect rebaseline, realtime write, or auth clear cannot
            // write peer-agent presence facts.
            val peerPresenceRequest =
                presenceWrite(ServerId(serverKey))
                    ?.takeIf { it.toChannelMembersOwnerBinding() == admittedBinding }
                    ?.let { write ->
                        presenceRegistry.captureRosterProjectionRequest(
                            owner = write.owner,
                            writeGeneration = write.writeGeneration
                        )
                    }
            val answerStamp = channelMembersOffline?.now() ?: 0L
            val result =
                try {
                    memberRepository.getChannelMembers(priority, ChannelId(channelKey))
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    logger(
                        "shared_server_channel_members_load_result serverId=$serverKey " +
                            "channelId=$channelKey result=exception type=${throwable::class.simpleName}"
                    )
                    val error = DataResult.Error(ScreenError(code = "channel_members_exception", retryable = true))
                    if (currentChannelMembersOwner(ServerId(serverKey)) != admittedBinding) {
                        return@withLock staleChannelMembersOwnerResult()
                    }
                    markChannelFailure(scope, previousForBinding, error.error.code)
                    return@withLock error
                }
            if (currentChannelMembersOwner(ServerId(serverKey)) != admittedBinding) {
                logger(
                    "shared_server_channel_members_load_result serverId=$serverKey " +
                        "channelId=$channelKey result=stale_owner_ignored"
                )
                return@withLock staleChannelMembersOwnerResult()
            }
            when (result) {
                is DataResult.Content -> {
                    val normalizedChannelId = result.data.channelId.value.trim().ifBlank { channelKey }
                    val normalizedScope = admittedBinding.scope(ChannelId(normalizedChannelId))
                        ?: return@withLock staleChannelMembersOwnerResult()
                    val members =
                        authoritativeProfilesForPublication(
                            key = serverKey,
                            profiles =
                                result.data.members
                                    .distinctBy { "${it.kind.name}:${it.id.value.trim()}" }
                                    .filterDeletedAgents(serverKey)
                        )
                    // A fresh answer: the offline mirror may store this channel again (after a lost-access drop).
                    channelMembersOffline?.reopen(normalizedScope)
                    putChannelSlice(
                        normalizedScope,
                        SharedServerChannelMembersSlice(
                            environmentId = normalizedScope.environmentId,
                            accountId = normalizedScope.accountId,
                            serverId = serverKey,
                            channelId = normalizedChannelId,
                            ownerWriteGeneration = admittedBinding.writeGeneration,
                            members = members,
                            externalMembers = result.data.externalMembers,
                            canAddMembers = result.data.canAddMembers,
                            canRemoveMembers = result.data.canRemoveMembers,
                            canChangeMemberRoles = result.data.canChangeMemberRoles,
                            canAddMembersKnown = true,
                            status = SharedServerMembersLoadStatus.Loaded,
                            errorCode = null,
                            liveActivityAgentIds = result.data.liveActivityAgentIds,
                            offlineAnswerStamp = answerStamp,
                            federateChannels = result.data.federateChannels
                        )
                    )
                    if (normalizedScope != scope) removeChannelSlice(scope)
                    applyPeerAgentChannelPresence(
                        request = peerPresenceRequest,
                        serverId = serverKey,
                        profiles = members,
                        liveActivityAgentIds = result.data.liveActivityAgentIds
                    )
                    channelPeerPresenceTransports =
                        channelPeerPresenceTransports + (normalizedScope to peerPresenceRequest?.transport)
                    logger(
                        "shared_server_channel_members_load_result serverId=$serverKey " +
                            "channelId=$normalizedChannelId result=content members=${members.size}"
                    )
                    return@withLock DataResult.Content(
                        ChannelMemberSnapshot(
                            channelId = ChannelId(normalizedChannelId),
                            members = members,
                            externalMembers = result.data.externalMembers,
                            canAddMembers = result.data.canAddMembers,
                            canRemoveMembers = result.data.canRemoveMembers,
                            canChangeMemberRoles = result.data.canChangeMemberRoles,
                            liveActivityAgentIds = result.data.liveActivityAgentIds,
                            federateChannels = result.data.federateChannels
                        )
                    )
                }
                is DataResult.Empty -> {
                    putChannelSlice(
                        scope,
                        SharedServerChannelMembersSlice(
                            environmentId = scope.environmentId,
                            accountId = scope.accountId,
                            serverId = serverKey,
                            channelId = channelKey,
                            ownerWriteGeneration = admittedBinding.writeGeneration,
                            members = emptyList(),
                            canAddMembers =
                                previousForBinding
                                    ?.takeIf { it.canAddMembersKnown }
                                    ?.canAddMembers
                                    ?: false,
                            canAddMembersKnown = previousForBinding?.canAddMembersKnown == true,
                            status = SharedServerMembersLoadStatus.Loaded,
                            errorCode = null,
                            offlineAnswerStamp = answerStamp,
                            federateChannels = previousForBinding?.takeUnless { it.storedStandIn }?.federateChannels
                        )
                    )
                    logger("shared_server_channel_members_load_result serverId=$serverKey channelId=$channelKey result=empty")
                }
                is DataResult.Error -> {
                    if (result.isConversationAccessLost()) {
                        dropLostChannel(scope, result.error.code)
                    } else {
                        markChannelFailure(scope, previousForBinding, result.error.code)
                    }
                    logger(
                        "shared_server_channel_members_load_result serverId=$serverKey " +
                            "channelId=$channelKey result=error code=${result.error.code}"
                    )
                }
                is DataResult.NoPermission -> {
                    if (result.isConversationAccessLost()) {
                        dropLostChannel(scope, result.blocker.code)
                    } else {
                        markChannelFailure(scope, previousForBinding, result.blocker.code)
                    }
                    logger(
                        "shared_server_channel_members_load_result serverId=$serverKey " +
                            "channelId=$channelKey result=no_permission code=${result.blocker.code}"
                    )
                }
            }
            result
        }
    }

    suspend fun ensureMemberSuggestionsForServer(
        serverId: ServerId,
        mentionChannelId: String? = null,
        memberScopedMentions: Boolean = false,
        force: Boolean = false,
        excludeOutsiderGuests: Boolean = false,
    ) {
        val key = serverId.value.trim()
        if (key.isBlank()) return
        val normalizedMentionChannelId = mentionChannelId.normalizedServerMembersId()
        val suggestionScope =
            SharedMembersMentionScope(
                serverId = key,
                mentionChannelId = normalizedMentionChannelId,
                memberScopedMentions = memberScopedMentions,
                excludeOutsiderGuests = excludeOutsiderGuests,
            )
        // Atomically claim the InFlight transition BEFORE any suspending call (`hydrateFromDurable`,
        // `refreshMembersForSuggestions`, or `loadChannelMembers`) so concurrent callers (such as
        // `ThreadPage` route mount + `@` trigger) never both pass the Idle check and double-fetch.
        var seededEmpty = false
        var previousStatus = SharedMembersLoadStatus.Idle
        while (true) {
            val snapshot = _state.value
            val currentSlice = snapshot.memberSuggestionSlices[suggestionScope] ?: SharedMembersMemberSuggestionSlice()
            if (
                !force &&
                (currentSlice.status == SharedMembersLoadStatus.Loaded ||
                    currentSlice.status == SharedMembersLoadStatus.InFlight)
            ) {
                logger("shared_server_members_suggestions_skip serverId=$key reason=loaded_or_inflight")
                return
            }
            val seededInMemory =
                if (currentSlice.suggestions.isNotEmpty()) {
                    currentSlice.suggestions
                } else {
                    buildCurrentMemberSuggestions(
                        suggestionScope = suggestionScope,
                        stateSnapshot = snapshot,
                    )
                }
            val nextSlice =
                currentSlice.copy(
                    suggestions = seededInMemory,
                    status = SharedMembersLoadStatus.InFlight,
                    errorCode = null,
                )
            val nextState =
                snapshot.copy(
                    memberSuggestionSlices = snapshot.memberSuggestionSlices + (suggestionScope to nextSlice)
                )
            if (_state.compareAndSet(snapshot, nextState)) {
                seededEmpty = seededInMemory.isEmpty()
                previousStatus = currentSlice.status
                break
            }
        }
        try {
            if (!memberScopedMentions) {
                hydrateFromDurable(ServerId(key))
            }
            if (seededEmpty) {
                val offlineChannelStored =
                    normalizedMentionChannelId?.let { channelId ->
                        val binding = currentChannelMembersOwner(ServerId(key))
                        val channelScope = binding?.scope(ChannelId(channelId))
                        val existingInMemory =
                            channelScope?.let { scope ->
                                _state.value.channelMemberSlices[scope]
                                    ?.takeIf { it.ownerWriteGeneration == binding.writeGeneration }
                            }
                        if (
                            channelScope != null &&
                            (existingInMemory == null || (existingInMemory.members.isEmpty() && existingInMemory.status != SharedServerMembersLoadStatus.Loaded))
                        ) {
                            channelMembersOffline?.read(channelScope)
                        } else {
                            null
                        }
                    }
                val hydratedSeed =
                    buildCurrentMemberSuggestions(
                        suggestionScope = suggestionScope,
                        offlineChannelStored = offlineChannelStored,
                    )
                if (hydratedSeed.isNotEmpty()) {
                    _state.update { current ->
                        val liveSlice = current.memberSuggestionSlices[suggestionScope] ?: return@update current
                        if (liveSlice.status != SharedMembersLoadStatus.InFlight || liveSlice.suggestions.isNotEmpty()) {
                            current
                        } else {
                            current.copy(
                                memberSuggestionSlices =
                                    current.memberSuggestionSlices + (suggestionScope to liveSlice.copy(suggestions = hydratedSeed))
                            )
                        }
                    }
                }
            }
            if (memberScopedMentions) {
                loadScopedMemberSuggestions(
                    serverId = key,
                    mentionChannelId = normalizedMentionChannelId,
                    suggestionScope = suggestionScope,
                    preserveExistingOnEmpty = force
                )
            } else {
                loadMemberSuggestions(
                    serverId = key,
                    mentionChannelId = normalizedMentionChannelId,
                    suggestionScope = suggestionScope,
                    preserveExistingOnEmpty = force
                )
            }
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) {
                val restoredStatus =
                    if (previousStatus == SharedMembersLoadStatus.Loaded) {
                        SharedMembersLoadStatus.Loaded
                    } else {
                        SharedMembersLoadStatus.Idle
                    }
                _state.update { current ->
                    val liveSlice = current.memberSuggestionSlices[suggestionScope] ?: return@update current
                    if (liveSlice.status == SharedMembersLoadStatus.InFlight) {
                        current.copy(
                            memberSuggestionSlices =
                                current.memberSuggestionSlices +
                                    (suggestionScope to liveSlice.copy(status = restoredStatus))
                        )
                    } else {
                        current
                    }
                }
            }
            throw cancellation
        } catch (throwable: Throwable) {
            logger("shared_server_members_suggestions_result serverId=$key result=exception message=${throwable.message.orEmpty()}")
            setMemberSuggestionFailure(suggestionScope, "suggestions_exception")
        }
    }

    fun patchMentionChannelMemberSuggestion(
        serverId: ServerId,
        mentionChannelId: String?,
        memberScopedMentions: Boolean,
        member: MemberProfile,
        inMentionChannel: Boolean
    ): Boolean {
        val serverKey = serverId.value.trim()
        val channelKey = mentionChannelId.normalizedServerMembersId()
        val memberKey = member.id.value.trim()
        if (serverKey.isBlank() || memberKey.isBlank()) return false
        val scope =
            SharedMembersMentionScope(
                serverId = serverKey,
                mentionChannelId = channelKey,
                memberScopedMentions = memberScopedMentions
            )
        val current = _state.value.memberSuggestionSlices[scope] ?: return false
        val suggestion =
            listOf(member)
                .filterDeletedAgents(serverKey)
                .toServerMembersMemberSuggestions(localServerId = serverKey, inMentionChannel = inMentionChannel)
                .firstOrNull()
                ?: return false
        val nextSuggestions =
            current.suggestions.patchMemberSuggestion(
                suggestion = suggestion,
                memberScopedMentions = memberScopedMentions,
                inMentionChannel = inMentionChannel
            )
        setMemberSuggestionSlice(
            scope = scope,
            slice =
                current.copy(
                    suggestions = nextSuggestions,
                    status = SharedMembersLoadStatus.Loaded,
                    errorCode = null
                )
        )
        currentChannelMembersOwner(ServerId(serverKey))?.let { binding ->
            patchChannelMemberSlice(binding, channelKey, member, inMentionChannel)
        }
        seedProfiles(ServerId(serverKey), listOf(member))
        return true
    }

    fun removeMentionChannelMemberSuggestion(
        serverId: ServerId,
        mentionChannelId: String?,
        memberScopedMentions: Boolean,
        memberId: String,
        memberKind: MemberKind? = null
    ): Boolean {
        val serverKey = serverId.value.trim()
        val channelKey = mentionChannelId.normalizedServerMembersId()
        val memberKey = memberId.trim()
        if (serverKey.isBlank() || memberKey.isBlank()) return false
        val scope =
            SharedMembersMentionScope(
                serverId = serverKey,
                mentionChannelId = channelKey,
                memberScopedMentions = memberScopedMentions
            )
        val current = _state.value.memberSuggestionSlices[scope] ?: return false
        val nextSuggestions =
            current.suggestions.removeOrMarkMemberSuggestionOutsideMentionChannel(
                memberId = memberKey,
                memberKind = memberKind,
                remove = memberScopedMentions || channelKey == null || hiddenFromDirectoryReader(serverKey, memberKey)
            )
        setMemberSuggestionSlice(
            scope = scope,
            slice =
                current.copy(
                    suggestions = nextSuggestions,
                    status = SharedMembersLoadStatus.Loaded,
                    errorCode = null
                )
        )
        currentChannelMembersOwner(ServerId(serverKey))?.let { binding ->
            patchChannelMemberSlice(
                binding,
                channelKey,
                memberId = memberKey,
                memberKind = memberKind,
                inMentionChannel = false
            )
        }
        return true
    }

    private fun cachedLoadedSnapshot(
        key: String,
        binding: SharedServerChannelMembersOwnerBinding,
        force: Boolean
    ): MemberSnapshot? {
        if (force) return null
        val entry = _state.value.entriesByServerId[key] ?: return null
        if (!entry.matches(binding)) return null
        if (entry.status != SharedServerMembersLoadStatus.Loaded) return null
        // A durable seed is last session's roster: it paints, but it must not satisfy the load.
        if (entry.seededFromDurable) return null
        return entry.snapshotOrNull()
    }

    private fun cachedLoadedChannelSnapshot(
        scope: SharedServerChannelMembersScope,
        ownerWriteGeneration: Long,
        force: Boolean
    ): ChannelMemberSnapshot? {
        if (force) return null
        val slice = _state.value.channelMemberSlices[scope] ?: return null
        if (slice.ownerWriteGeneration != ownerWriteGeneration) return null
        if (slice.status != SharedServerMembersLoadStatus.Loaded) return null
        // The stored stand-in (even when a realtime patch touched it) is no answer: load.
        if (slice.storedStandIn) return null
        if (
            slice.hasPeerServerPresenceAgents(scope.serverId) &&
            channelPeerPresenceTransports[scope] != currentPresenceTransport(ServerId(scope.serverId))
        ) {
            // The peer-agent facts this slice wrote belong to a retired transport.
            return null
        }
        return slice.snapshotOrNull()
    }

    private fun staleChannelMembersOwnerResult(): DataResult.Error =
        DataResult.Error(ScreenError(code = "channel_members_owner_stale", retryable = true))

    private fun buildCurrentMemberSuggestions(
        suggestionScope: SharedMembersMentionScope,
        stateSnapshot: SharedServerMembersState = _state.value,
        offlineChannelStored: StoredChannelMembers? = null,
    ): List<SharedMembersMemberSuggestion> {
        val serverKey = suggestionScope.serverId.normalizedServerMembersId() ?: return emptyList()
        val channelBinding = currentChannelMembersOwner(ServerId(serverKey))
        val channelSlice =
            suggestionScope.mentionChannelId?.let { channelId ->
                channelBinding
                    ?.scope(ChannelId(channelId))
                    ?.let { scope ->
                        stateSnapshot.channelMemberSlices[scope]
                            ?.takeIf { it.ownerWriteGeneration == channelBinding.writeGeneration && !it.accessLost }
                    }
            }
        val channelMembers =
            when {
                channelSlice != null && (channelSlice.members.isNotEmpty() || channelSlice.status == SharedServerMembersLoadStatus.Loaded) ->
                    channelSlice.members
                offlineChannelStored != null ->
                    authoritativeProfilesForPublication(
                        key = serverKey,
                        profiles = offlineChannelStored.members.filterDeletedAgents(serverKey)
                    )
                else -> emptyList()
            }
        val externalMembers =
            when {
                channelSlice != null && (channelSlice.externalMembers.isNotEmpty() || channelSlice.status == SharedServerMembersLoadStatus.Loaded) ->
                    channelSlice.externalMembers
                offlineChannelStored != null -> offlineChannelStored.externalMembers
                else -> emptyList()
            }
        if (suggestionScope.memberScopedMentions) {
            if (suggestionScope.mentionChannelId == null) return emptyList()
            return channelMembers.toServerMembersMemberSuggestions(localServerId = serverKey) +
                externalMembers.toExternalMemberMentionSuggestions(localServerId = serverKey)
        }
        val directoryBinding = currentDirectoryOwnerBinding(ServerId(serverKey))
        val matchingEntry =
            stateSnapshot.entryFor(ServerId(serverKey))
                ?.takeIf { entry -> directoryBinding == null || entry.matches(directoryBinding) }
        val serverMembers =
            if (matchingEntry != null) {
                matchingEntry
                    .visibleDirectoryMembers()
                    .withServerMemberPresenceFacts(presenceFactsNow(ServerId(serverKey)))
                    .listedForMembersReaderRole(matchingEntry.server?.role)
            } else {
                emptyList()
            }
        if (serverMembers.isEmpty() && channelMembers.isEmpty() && externalMembers.isEmpty()) {
            return emptyList()
        }
        val inChannelIds = channelMembers.map { it.id.value }.toSet()
        val directoryForSuggestions =
            if (suggestionScope.excludeOutsiderGuests) {
                serverMembers.filter { member ->
                    member.id.value in inChannelIds || member.listedForMembersReader(showGuests = false)
                }
            } else {
                serverMembers
            }
        return if (suggestionScope.mentionChannelId == null) {
            directoryForSuggestions.toServerMembersMemberSuggestions()
        } else {
            directoryForSuggestions.toServerMembersMemberSuggestions(
                localServerId = serverKey,
                inMentionChannelIds = inChannelIds
            ).mergeServerMembersMentionChannelSuggestions(
                channelMembers.toServerMembersMemberSuggestions(
                    localServerId = serverKey,
                    inMentionChannel = true
                )
            ) + externalMembers.toExternalMemberMentionSuggestions(localServerId = serverKey)
        }
    }

    private suspend fun refreshMembersForSuggestions(serverId: ServerId): DataResult<Unit> {
        val key = serverId.value.normalizedServerMembersId()
        if (key != null && incrementalSyncCoversRoster(ServerId(key)) && holdsServerLoadedRoster(ServerId(key))) {
            logger("store_load domain=server_members serverId=$key result=sync_roster_held network=false reason=member_suggestions")
            return DataResult.Content(Unit)
        }
        return refreshMembers(serverId, DataRequestPriority.Visible, reason = "member_suggestions")
    }

    private suspend fun loadMemberSuggestions(
        serverId: String,
        mentionChannelId: String?,
        suggestionScope: SharedMembersMentionScope,
        preserveExistingOnEmpty: Boolean
    ) {
        val result =
            runCatchingPreservingCancellation {
                refreshMembersForSuggestions(ServerId(serverId))
            }.getOrElse { throwable ->
                logger("shared_server_members_suggestions_members_result serverId=$serverId result=exception message=${throwable.message.orEmpty()}")
                setMemberSuggestionFailure(suggestionScope, "members_exception")
                return
            }
        when (result) {
            is DataResult.Content -> {
                // The directory part follows the Members page's guest rule; a guest still comes in
                // through the mention channel's own roster below (web: the server lists guests only
                // to owners and admins, a channel roster lists its guests to everyone in it).
                val serverMembers = mentionDirectoryMembers(serverId)
                val channelSnapshot =
                    mentionChannelId?.let { channelId ->
                        loadChannelMembersBestEffort(
                            serverId = serverId,
                            mentionChannelId = channelId
                        )
                    }
                val channelMembers = channelSnapshot?.members.orEmpty()
                val inChannelIds = channelMembers.map { it.id.value }.toSet()
                val directoryForSuggestions =
                    if (suggestionScope.excludeOutsiderGuests) {
                        // A Guest joins only its bound channel: never offered outside a private/joint channel.
                        serverMembers.filter { member ->
                            member.id.value in inChannelIds || member.listedForMembersReader(showGuests = false)
                        }
                    } else {
                        serverMembers
                    }
                val suggestions =
                    if (mentionChannelId == null) {
                        directoryForSuggestions.toServerMembersMemberSuggestions()
                    } else {
                        directoryForSuggestions.toServerMembersMemberSuggestions(
                            localServerId = serverId,
                            inMentionChannelIds = inChannelIds
                        ).mergeServerMembersMentionChannelSuggestions(
                            channelMembers.toServerMembersMemberSuggestions(
                                localServerId = serverId,
                                inMentionChannel = true
                            )
                        ) + channelSnapshot?.externalMembers.orEmpty().toExternalMemberMentionSuggestions(serverId)
                    }
                setMemberSuggestionSlice(
                    scope = suggestionScope,
                    slice = loadedMemberSuggestionSlice(suggestionScope, suggestions, preserveExistingOnEmpty)
                )
            }
            is DataResult.Empty -> {
                val channelSnapshot =
                    mentionChannelId?.let { channelId ->
                        loadChannelMembersBestEffort(
                            serverId = serverId,
                            mentionChannelId = channelId
                        )
                    }
                setMemberSuggestionSlice(
                    scope = suggestionScope,
                    slice =
                        loadedMemberSuggestionSlice(
                            scope = suggestionScope,
                            suggestions =
                                channelSnapshot?.members.orEmpty().toServerMembersMemberSuggestions(localServerId = serverId) +
                                    channelSnapshot?.externalMembers.orEmpty().toExternalMemberMentionSuggestions(serverId),
                            preserveExistingOnEmpty = preserveExistingOnEmpty
                        )
                )
            }
            is DataResult.Error -> setMemberSuggestionFailure(suggestionScope, result.error.code)
            is DataResult.NoPermission -> setMemberSuggestionFailure(suggestionScope, result.blocker.code)
        }
    }

    private suspend fun loadScopedMemberSuggestions(
        serverId: String,
        mentionChannelId: String?,
        suggestionScope: SharedMembersMentionScope,
        preserveExistingOnEmpty: Boolean
    ) {
        if (mentionChannelId == null) {
            setMemberSuggestionSlice(
                scope = suggestionScope,
                slice = SharedMembersMemberSuggestionSlice(status = SharedMembersLoadStatus.Loaded)
            )
            return
        }
        val result =
            runCatchingPreservingCancellation {
                loadChannelMembers(
                    serverId = ServerId(serverId),
                    channelId = ChannelId(mentionChannelId),
                    priority = DataRequestPriority.Visible,
                    force = preserveExistingOnEmpty
                )
            }.getOrElse { throwable ->
                logger(
                    "shared_server_members_suggestions_channel_members_result serverId=$serverId " +
                        "channelId=$mentionChannelId result=exception message=${throwable.message.orEmpty()}"
                )
                setMemberSuggestionFailure(suggestionScope, "channel_members_exception")
                return
            }
        when (result) {
            is DataResult.Content ->
                setMemberSuggestionSlice(
                    scope = suggestionScope,
                    slice =
                        loadedMemberSuggestionSlice(
                            scope = suggestionScope,
                            suggestions =
                                result.data.members.toServerMembersMemberSuggestions(localServerId = serverId) +
                                    result.data.externalMembers.toExternalMemberMentionSuggestions(serverId),
                            preserveExistingOnEmpty = preserveExistingOnEmpty
                        )
                )
            is DataResult.Empty ->
                setMemberSuggestionSlice(
                    scope = suggestionScope,
                    slice =
                        loadedMemberSuggestionSlice(
                            scope = suggestionScope,
                            suggestions = emptyList(),
                            preserveExistingOnEmpty = preserveExistingOnEmpty
                        )
                )
            is DataResult.Error -> setMemberSuggestionFailure(suggestionScope, result.error.code)
            is DataResult.NoPermission -> setMemberSuggestionFailure(suggestionScope, result.blocker.code)
        }
    }

    private suspend fun loadChannelMembersBestEffort(
        serverId: String,
        mentionChannelId: String
    ): ChannelMemberSnapshot? {
        val result =
            runCatchingPreservingCancellation {
                loadChannelMembers(
                    serverId = ServerId(serverId),
                    channelId = ChannelId(mentionChannelId),
                    priority = DataRequestPriority.Visible
                )
            }.getOrElse { throwable ->
                logger(
                    "shared_server_members_suggestions_channel_members_result serverId=$serverId " +
                        "channelId=$mentionChannelId result=exception message=${throwable.message.orEmpty()}"
                )
                return null
            }
        return when (result) {
            is DataResult.Content -> result.data
            is DataResult.Empty -> null
            is DataResult.Error -> {
                logger(
                    "shared_server_members_suggestions_channel_members_result serverId=$serverId " +
                        "channelId=$mentionChannelId result=error code=${result.error.code}"
                )
                null
            }
            is DataResult.NoPermission -> {
                logger(
                    "shared_server_members_suggestions_channel_members_result serverId=$serverId " +
                        "channelId=$mentionChannelId result=no_permission code=${result.blocker.code}"
                )
                null
            }
        }
    }

    private suspend fun refreshMembersBestEffort(
        serverId: ServerId,
        reason: String
    ) {
        val serverKey = serverId.value.trim()
        if (serverKey.isBlank()) return
        val result =
            runCatchingPreservingCancellation {
                refreshMembers(serverId, DataRequestPriority.Background, force = true)
            }.getOrElse { throwable ->
                logger("shared_server_members_refresh_after_mutation reason=$reason serverId=$serverKey result=exception type=${throwable::class.simpleName}")
                return
            }
        when (result) {
            is DataResult.Content,
            is DataResult.Empty -> Unit
            is DataResult.Error ->
                logger("shared_server_members_refresh_after_mutation reason=$reason serverId=$serverKey result=error code=${result.error.code}")
            is DataResult.NoPermission ->
                logger("shared_server_members_refresh_after_mutation reason=$reason serverId=$serverKey result=no_permission code=${result.blocker.code}")
        }
    }

    /**
     * Incremental sync (`channel_member` rows / the `channel_members` snapshot):
     * - Actively observed slices ([hasActiveChannelMemberObservers]) that are held or recovering
     *   from a transient error refetch immediately (`force = true`). Any observed channel whose
     *   refetch fails is returned so sync retakes only those specific channels instead of
     *   rescanning the whole server.
     * - Held channel slices with no active observers are evicted from memory instead of refetched
     *   in the background, preserving freshness-by-default (#wg-mobile-feedback:#274) so the next
     *   open fetches fresh data without triggering a serial storm over dozens of historically
     *   opened channels (Hands 5f4a14be).
     * - Channels not held in memory are untouched and not fetched.
     */
    @RaftCoreInternalApi suspend fun refreshLoadedChannelMembers(
        serverId: ServerId,
        channelIds: Set<String>?,
        reason: String
    ): Set<String> {
        val serverKey = serverId.value.normalizedServerMembersId() ?: return emptySet()
        val normalizedFilter =
            channelIds?.mapNotNullTo(LinkedHashSet()) { it.normalizedServerMembersId() }
        if (normalizedFilter != null && normalizedFilter.isEmpty()) return emptySet()
        val binding = currentChannelMembersOwner(ServerId(serverKey)) ?: return emptySet()
        val observedToRefresh = LinkedHashSet<String>()
        val unobservedToInvalidate = mutableListOf<SharedServerChannelMembersScope>()
        _state.value.channelMemberSlices.forEach { (scope, slice) ->
            if (!scope.matches(binding) || slice.ownerWriteGeneration != binding.writeGeneration) return@forEach
            if (normalizedFilter != null && scope.channelId !in normalizedFilter) return@forEach
            if (!slice.isEligibleForSyncRefresh()) return@forEach
            if (hasActiveChannelMemberObservers(scope)) {
                observedToRefresh += scope.channelId
            } else {
                unobservedToInvalidate += scope
            }
        }
        if (observedToRefresh.isEmpty() && unobservedToInvalidate.isEmpty()) return emptySet()

        var invalidatedCount = 0
        if (unobservedToInvalidate.isNotEmpty()) {
            mutex.withLock {
                if (currentChannelMembersOwner(ServerId(serverKey)) == binding) {
                    for (scope in unobservedToInvalidate) {
                        val currentSlice = _state.value.channelMemberSlices[scope] ?: continue
                        if (currentSlice.ownerWriteGeneration != binding.writeGeneration) continue
                        if (!currentSlice.isEligibleForSyncRefresh()) continue
                        if (hasActiveChannelMemberObservers(scope)) {
                            // Became observed while waiting for the lock: refetch instead of dropping.
                            observedToRefresh += scope.channelId
                        } else {
                            removeChannelSlice(scope)
                            invalidatedCount += 1
                        }
                    }
                }
            }
        }

        val failedChannelIds = LinkedHashSet<String>()
        for (channelId in observedToRefresh) {
            if (currentChannelMembersOwner(ServerId(serverKey)) != binding) break
            if (!refreshChannelMembersBestEffort(ServerId(serverKey), ChannelId(channelId), reason)) {
                failedChannelIds += channelId
            }
        }
        if (invalidatedCount > 0 || failedChannelIds.isNotEmpty()) {
            logger(
                "shared_server_channel_members_sync_refresh reason=$reason serverId=$serverKey " +
                    "observed=${observedToRefresh.size} invalidated=$invalidatedCount failed=${failedChannelIds.size}"
            )
        }
        return failedChannelIds
    }

    /** False when the refetch failed ([RaftSyncSnapshotRead.Failed]). */
    private suspend fun refreshChannelMembersBestEffort(
        serverId: ServerId,
        channelId: ChannelId,
        reason: String
    ): Boolean {
        val serverKey = serverId.value.trim()
        val channelKey = channelId.value.trim()
        if (serverKey.isBlank() || channelKey.isBlank()) return true
        val result =
            runCatchingPreservingCancellation {
                loadChannelMembers(serverId, channelId, DataRequestPriority.Background, force = true)
            }.getOrElse { throwable ->
                logger(
                    "shared_server_channel_members_refresh_after_mutation reason=$reason serverId=$serverKey " +
                        "channelId=$channelKey result=exception type=${throwable::class.simpleName}"
                )
                return false
            }
        when (result) {
            is DataResult.Content,
            is DataResult.Empty -> Unit
            is DataResult.Error ->
                logger(
                    "shared_server_channel_members_refresh_after_mutation reason=$reason serverId=$serverKey " +
                        "channelId=$channelKey result=error code=${result.error.code}"
                )
            is DataResult.NoPermission ->
                logger(
                    "shared_server_channel_members_refresh_after_mutation reason=$reason serverId=$serverKey " +
                        "channelId=$channelKey result=no_permission code=${result.blocker.code}"
                )
        }
        return result.syncSnapshotRead() != RaftSyncSnapshotRead.Failed || result.isConversationAccessLost()
    }

    private fun loadedMemberSuggestionSlice(
        scope: SharedMembersMentionScope,
        suggestions: List<SharedMembersMemberSuggestion>,
        preserveExistingOnEmpty: Boolean
    ): SharedMembersMemberSuggestionSlice {
        val retainedSuggestions =
            suggestions.ifEmpty {
                if (preserveExistingOnEmpty) {
                    _state.value.memberSuggestionSlices[scope]?.suggestions.orEmpty()
                } else {
                    emptyList()
                }
            }
        return SharedMembersMemberSuggestionSlice(
            suggestions = retainedSuggestions,
            status = SharedMembersLoadStatus.Loaded,
            errorCode = null
        )
    }

    private fun patchMentionChannelMemberSuggestionSlices(
        serverKey: String,
        channelKey: String,
        member: MemberProfile,
        inMentionChannel: Boolean
    ) {
        val memberKey = member.id.value.trim()
        if (serverKey.isBlank() || channelKey.isBlank() || memberKey.isBlank()) return
        val suggestion =
            listOf(member)
                .filterDeletedAgents(serverKey)
                .toServerMembersMemberSuggestions(localServerId = serverKey, inMentionChannel = inMentionChannel)
                .firstOrNull()
                ?: return
        val current = _state.value
        var changed = false
        val nextSlices =
            current.memberSuggestionSlices.mapValues { (scope, slice) ->
                if (scope.serverId != serverKey || scope.mentionChannelId != channelKey) {
                    slice
                } else {
                    val nextSuggestions =
                        slice.suggestions.patchMemberSuggestion(
                            suggestion = suggestion,
                            memberScopedMentions = scope.memberScopedMentions,
                            inMentionChannel = inMentionChannel
                        )
                    if (nextSuggestions != slice.suggestions) {
                        changed = true
                        slice.copy(
                            suggestions = nextSuggestions,
                            status = SharedMembersLoadStatus.Loaded,
                            errorCode = null
                        )
                    } else {
                        slice
                    }
                }
            }
        if (changed) {
            _state.value = current.copy(memberSuggestionSlices = nextSlices)
        }
    }

    private fun removeMentionChannelMemberSuggestionSlices(
        serverKey: String,
        channelKey: String,
        memberId: String,
        memberKind: MemberKind?
    ) {
        val memberKey = memberId.trim()
        if (serverKey.isBlank() || channelKey.isBlank() || memberKey.isBlank()) return
        val current = _state.value
        var changed = false
        val nextSlices =
            current.memberSuggestionSlices.mapValues { (scope, slice) ->
                if (scope.serverId != serverKey || scope.mentionChannelId != channelKey) {
                    slice
                } else {
                    val nextSuggestions =
                        slice.suggestions.removeOrMarkMemberSuggestionOutsideMentionChannel(
                            memberId = memberKey,
                            memberKind = memberKind,
                            remove =
                                scope.memberScopedMentions ||
                                    hiddenFromDirectoryReader(
                                        serverKey = serverKey,
                                        memberKey = memberKey,
                                        excludeOutsiderGuests = scope.excludeOutsiderGuests,
                                    )
                        )
                    if (nextSuggestions != slice.suggestions) {
                        changed = true
                        slice.copy(
                            suggestions = nextSuggestions,
                            status = SharedMembersLoadStatus.Loaded,
                            errorCode = null
                        )
                    } else {
                        slice
                    }
                }
            }
        if (changed) {
            _state.value = current.copy(memberSuggestionSlices = nextSlices)
        }
    }

    private fun setMemberSuggestionFailure(
        scope: SharedMembersMentionScope,
        errorCode: String?
    ) {
        val currentSlice = _state.value.memberSuggestionSlices[scope] ?: SharedMembersMemberSuggestionSlice()
        setMemberSuggestionSlice(
            scope = scope,
            slice =
                currentSlice.copy(
                    status = SharedMembersLoadStatus.Error,
                    errorCode = errorCode
                )
        )
    }

    private fun setMemberSuggestionSlice(
        scope: SharedMembersMentionScope,
        slice: SharedMembersMemberSuggestionSlice
    ) {
        _state.value =
            _state.value.copy(
                memberSuggestionSlices = _state.value.memberSuggestionSlices + (scope to slice)
            )
    }

    private fun markFailure(
        key: String,
        previous: SharedServerMembersEntry?,
        code: String
    ) {
        putEntry(
            key,
            (previous ?: SharedServerMembersEntry(serverId = key)).copy(
                status = SharedServerMembersLoadStatus.Error,
                errorCode = code
            )
        )
    }

    /**
     * Lost access to the channel (non-auth 403 / 404): its rows leave memory and disk, so neither the
     * page nor a cold start shows them again. Caller holds [mutex].
     */
    private suspend fun dropLostChannel(scope: SharedServerChannelMembersScope, code: String) {
        val current = _state.value.channelMemberSlices[scope]
        putChannelSlice(
            scope,
            SharedServerChannelMembersSlice(
                environmentId = scope.environmentId,
                accountId = scope.accountId,
                serverId = scope.serverId,
                channelId = scope.channelId,
                ownerWriteGeneration = current?.ownerWriteGeneration ?: 0L,
                status = SharedServerMembersLoadStatus.Error,
                errorCode = code,
                accessLost = true,
            )
        )
        channelMembersOffline?.forget(scope)
    }

    private fun markChannelFailure(
        scope: SharedServerChannelMembersScope,
        previous: SharedServerChannelMembersSlice?,
        code: String
    ) {
        putChannelSlice(
            scope,
            (previous ?: _state.value.channelMemberSlices[scope] ?: SharedServerChannelMembersSlice(
                environmentId = scope.environmentId,
                accountId = scope.accountId,
                serverId = scope.serverId,
                channelId = scope.channelId
            )).copy(
                status = SharedServerMembersLoadStatus.Error,
                errorCode = code
            )
        )
    }

    private fun putEntry(
        key: String,
        entry: SharedServerMembersEntry
    ) {
        _state.value =
            _state.value.copy(
                entriesByServerId = _state.value.entriesByServerId + (key to entry)
            )
        touchServer(key)
        if (
            entry.status == SharedServerMembersLoadStatus.Loaded &&
            entry.members.isNotEmpty() &&
            !entry.seededFromDurable
        ) {
            recordDurableAvatarRefs(key, entry.members, authoritativeAbsence = true)
        }
    }

    /**
     * Marks [key] most recently used and trims the in-memory rosters to [maxCachedServers] (Tenny
     * rule 3). The server just touched is never the victim. An evicted server keeps its durable row,
     * so revisiting it seeds from disk again.
     */
    private fun touchServer(key: String) {
        val victims =
            synchronized(recencyLock) {
                serverRecency.remove(key)
                serverRecency.add(key)
                val cap = maxCachedServers.coerceAtLeast(1)
                if (serverRecency.size <= cap) return
                serverRecency.take(serverRecency.size - cap).also { evicted -> serverRecency.removeAll(evicted.toSet()) }
            }
        if (victims.isEmpty()) return
        val victimSet = victims.toSet()
        _state.value =
            _state.value.let { current ->
                current.copy(
                    entriesByServerId = current.entriesByServerId - victimSet,
                    profileCacheByServerId = current.profileCacheByServerId - victimSet,
                    authoritativeProfileCacheIdsByServerId = current.authoritativeProfileCacheIdsByServerId - victimSet,
                    channelMemberSlices = current.channelMemberSlices.filterKeys { it.serverId !in victimSet },
                    memberSuggestionSlices = current.memberSuggestionSlices.filterKeys { it.serverId !in victimSet },
                    deletedAgentProfilesByServerId = current.deletedAgentProfilesByServerId - victimSet,
                    deletedAgentIdsByServerId = current.deletedAgentIdsByServerId - victimSet,
                )
            }
        pruneChannelPeerPresenceTransports()
        logger("shared_server_members_lru_evict servers=${victims.size}")
    }

    /** Test seam: channel scopes holding a peer-presence transport record. */
    @RaftCoreInternalApi fun channelPeerPresenceTransportScopesForTest(): Set<SharedServerChannelMembersScope> =
        channelPeerPresenceTransports.keys

    /** Test seam: server ids held in memory, least recently used first. */
    @RaftCoreInternalApi fun cachedServerIdsForTest(): List<String> =
        synchronized(recencyLock) { serverRecency.filter { it in _state.value.entriesByServerId }.toList() }

    private fun SharedServerChannelMembersOwnerBinding.durableKey(): RaftServerMembersDurableKey =
        RaftServerMembersDurableKey(environmentId = environmentId, accountId = accountId, serverId = serverId)

    /**
     * Cold-start / first-visit seed (data-layer plan step 3): when memory holds no roster for
     * [serverId] under the current owner, paint the durable roster of this environment + account +
     * server. The entry is `Loaded` (no spinner, no InFlight flip) but [SharedServerMembersEntry.seededFromDurable],
     * so the next refresh still goes to the network once. A network roster that landed first wins;
     * a read that straddles an account change is dropped.
     */
    suspend fun hydrateFromDurable(serverId: ServerId): Boolean {
        val durable = durableStore ?: return false
        val key = serverId.value.normalizedServerMembersId() ?: return false
        val binding = currentDirectoryOwnerBinding(ServerId(key)) ?: return false
        if (!needsDurableSeed(key, binding)) return false
        val snapshot = durable.read(binding.durableKey()) ?: return false
        return mutex.withLock {
            if (currentDirectoryOwnerBinding(ServerId(key)) != binding) return@withLock false
            if (!needsDurableSeed(key, binding)) return@withLock false
            val members =
                snapshot.members
                    .filterServerRosterMembers(key)
                    .filterDeletedAgents(key)
                    .map { member ->
                        if (
                            member.agentReadiness == null &&
                            member.agentDeliveryHold == null &&
                            member.agentRunningWorkers == null &&
                            member.agentServiceTier == null &&
                            member.agentAppliedReasoningEffort == null
                        ) {
                            member
                        } else {
                            member.copy(
                                agentReadiness = null,
                                agentDeliveryHold = null,
                                agentRunningWorkers = null,
                                agentServiceTier = null,
                                agentAppliedReasoningEffort = null,
                            )
                        }
                    }
            if (members.isEmpty()) return@withLock false
            cacheProfiles(key, members, replaceReadiness = true)
            putEntry(
                key,
                SharedServerMembersEntry(
                    serverId = key,
                    ownerEnvironmentId = binding.environmentId,
                    ownerAccountId = binding.accountId,
                    ownerWriteGeneration = binding.writeGeneration,
                    server = snapshot.server,
                    members = members,
                    status = SharedServerMembersLoadStatus.Loaded,
                    errorCode = null,
                    seededFromDurable = true
                )
            )
            logger("shared_server_members_durable_seed serverId=$key members=${members.size}")
            true
        }
    }

    private fun needsDurableSeed(key: String, binding: SharedServerChannelMembersOwnerBinding): Boolean {
        val entry = _state.value.entriesByServerId[key]?.takeIf { it.matches(binding) } ?: return true
        return entry.members.isEmpty() && entry.status != SharedServerMembersLoadStatus.Loaded
    }

    /**
     * Tenny rule 2, server scope: the account was removed from [serverId] or the server was deleted.
     * Drops the server's rosters, profile cache, channel slices and suggestions from memory, fences
     * in-flight roster loads and removes the durable row and avatar references.
     */
    suspend fun dropServer(serverId: ServerId) {
        val key = serverId.value.normalizedServerMembersId() ?: return
        val binding = currentDirectoryOwnerBinding(ServerId(key))
        synchronized(channelMemberObserversLock) { channelMembersFreshnessCoordinator }?.cancelServer(key)
        processOwner(ServerId(key))?.let { owner -> processCore.invalidate(owner, reason = "server_access_lost") }
        jointActors?.clearServer(ServerId(key))
        mutex.withLock {
            publishedProcessVersionsByOwner.keys.removeAll { it.serverId == key }
            deletedAgentIdsByServerId.update { it - key }
            _state.value =
                _state.value.let { current ->
                    current.copy(
                        entriesByServerId = current.entriesByServerId - key,
                        profileCacheByServerId = current.profileCacheByServerId - key,
                        authoritativeProfileCacheIdsByServerId = current.authoritativeProfileCacheIdsByServerId - key,
                        channelMemberSlices = current.channelMemberSlices.filterKeys { it.serverId != key },
                        memberSuggestionSlices = current.memberSuggestionSlices.filterKeys { it.serverId != key },
                        deletedAgentProfilesByServerId = current.deletedAgentProfilesByServerId - key,
                        deletedAgentIdsByServerId = current.deletedAgentIdsByServerId - key,
                    )
                }
            pruneChannelPeerPresenceTransports()
            synchronized(recencyLock) { serverRecency.remove(key) }
        }
        durableStore?.evictServer(key, binding?.accountId)
        avatarRefStore?.forgetServer(key)
        // The offline mirror forgets what it stored there (the rows go with the server's offline wipe), so a
        // regained server's unchanged lists are stored again.
        channelMembersOffline?.forgetServer(key)
        logger("shared_server_members_drop_server serverId=$key")
    }

    /**
     * Tenny rule 1, account / environment boundary (logout, account or environment switch): every
     * roster held in memory belongs to the retired owner, so none stays readable by server id. The
     * durable rows stay keyed by their owner (sign-out clears them separately).
     */
    fun retireAccountData(
        successorEnvironmentId: String? = null,
        successorAccountId: String? = null,
        successorWriteGeneration: Long? = null
    ) {
        // A roster the successor binding already published (this runs after the binding changed)
        // is kept; everything else belonged to the retired owner.
        val environment = successorEnvironmentId.normalizedChannelMembersEnvironmentId()
        val account = successorAccountId.normalizedServerMembersId()
        fun ownedBySuccessor(entryEnvironment: String?, entryAccount: String?, generation: Long): Boolean =
            environment != null &&
                account != null &&
                entryEnvironment.normalizedChannelMembersEnvironmentId() == environment &&
                entryAccount.normalizedServerMembersId() == account &&
                generation == successorWriteGeneration
        val current = _state.value
        val keptEntries =
            current.entriesByServerId.filterValues { entry ->
                ownedBySuccessor(entry.ownerEnvironmentId, entry.ownerAccountId, entry.ownerWriteGeneration)
            }
        deletedAgentIdsByServerId.update { existing -> existing.filterKeys { it in keptEntries.keys } }
        _state.value =
            SharedServerMembersState(
                entriesByServerId = keptEntries,
                channelMemberSlices =
                    current.channelMemberSlices.filter { (scope, slice) ->
                        ownedBySuccessor(scope.environmentId, scope.accountId, slice.ownerWriteGeneration)
                    },
                deletedAgentProfilesByServerId = current.deletedAgentProfilesByServerId.filterKeys { it in keptEntries.keys },
                deletedAgentIdsByServerId = current.deletedAgentIdsByServerId.filterKeys { it in keptEntries.keys },
            )
        synchronized(channelMemberObserversLock) { channelMembersFreshnessCoordinator }?.cancelWhere { scope ->
            environment == null ||
                account == null ||
                scope.environmentId.normalizedChannelMembersEnvironmentId() != environment ||
                scope.accountId.normalizedServerMembersId() != account
        }
        pruneChannelPeerPresenceTransports()
        synchronized(recencyLock) { serverRecency.retainAll(keptEntries.keys) }
        clearScopedReadCaches()
    }

    /**
     * [authoritativeAbsence]: a loaded directory is complete for its members, so a member whose
     * avatar resolves to nothing really has none (the stale reference is dropped). Sparse profile
     * sources only add or replace references.
     */
    private fun recordDurableAvatarRefs(
        key: String,
        profiles: Collection<MemberProfile>,
        authoritativeAbsence: Boolean
    ) {
        val refStore = avatarRefStore ?: return
        val avatars = LinkedHashMap<String, String?>()
        profiles.forEach { profile ->
            val memberId = profile.id.value.trim().takeIf { it.isNotEmpty() } ?: return@forEach
            // #proj-mobile:#290: when authoritativeAbsence is false (sparse/hydrated slices), only
            // persist an explicit avatar — never synthesize "pixel:robot" for an avatar-less agent
            // and overwrite a real cached avatar URL on disk.
            val avatar =
                if (authoritativeAbsence) {
                    profile.avatarWireValueForRenderedAvatar()?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    profile.avatarSlotResolution().displayAvatarWireValue?.trim()?.takeIf { it.isNotEmpty() }
                }
            if (avatar != null || authoritativeAbsence) avatars[memberId] = avatar
        }
        // A load that finishes after an auth change has no current owner binding: drop its write.
        refStore.record(key, avatarRefOwnerKey(key.trim()), avatars)
    }

    private fun putChannelSlice(
        scope: SharedServerChannelMembersScope,
        slice: SharedServerChannelMembersSlice
    ) {
        _state.value =
            _state.value.copy(
                channelMemberSlices = _state.value.channelMemberSlices + (scope to slice)
            )
    }

    /**
     * Tenny rule 2: validating a cached roster proved the account lost the server (non-auth 403 /
     * 404). The cached roster must not paint again. Caller holds [mutex].
     */
    private fun removeLostAccessRoster(key: String, binding: SharedServerChannelMembersOwnerBinding) {
        deletedAgentIdsByServerId.update { it - key }
        removeEntry(key)
        jointActors?.clearServer(ServerId(key))
        publishedProcessVersionsByOwner.remove(binding)
        synchronized(recencyLock) { serverRecency.remove(key) }
        logger("shared_server_members_load_result serverId=$key result=access_lost")
    }

    private fun SharedServerMembersEntry?.lostAccessOnValidation(result: DataResult<*>): Boolean =
        this != null && members.isNotEmpty() && result.isConversationAccessLost()

    private fun removeEntry(key: String) {
        _state.value =
            _state.value.copy(
                entriesByServerId = _state.value.entriesByServerId - key,
                profileCacheByServerId = _state.value.profileCacheByServerId - key,
                authoritativeProfileCacheIdsByServerId = _state.value.authoritativeProfileCacheIdsByServerId - key,
                deletedAgentProfilesByServerId = _state.value.deletedAgentProfilesByServerId - key,
                deletedAgentIdsByServerId = _state.value.deletedAgentIdsByServerId - key,
            )
    }

    private fun mergeDeletedAgentsIntoState(
        serverKey: String,
        deletedAgents: List<MemberProfile>,
        activeAgentIds: Set<String> = emptySet(),
    ) {
        val localDeletedIds = deletedAgentIdsByServerId.value[serverKey].orEmpty()
        val liveIdsToClear = activeAgentIds.filterTo(hashSetOf()) { it !in localDeletedIds }
        val normalizedDeleted =
            deletedAgents
                .asSequence()
                .filter { it.kind == MemberKind.Agent }
                .toList()
                .filterServerRosterMembers(serverKey)
                .mapNotNull { profile ->
                    val agentKey = profile.id.value.normalizedServerMembersId() ?: return@mapNotNull null
                    agentKey to
                        profile.copy(
                            agentDeletedAt = profile.agentDeletedAt?.takeIf { it.isNotBlank() } ?: "deleted",
                            membershipStatus = "deleted",
                            presence = Presence.Offline,
                            agentStatus = null,
                        )
                }
                .toMap()
        if (normalizedDeleted.isEmpty() && liveIdsToClear.isEmpty()) return
        if (normalizedDeleted.isNotEmpty()) {
            presenceWrite(ServerId(serverKey))?.let { write ->
                normalizedDeleted.keys.forEach { deletedId ->
                    presenceRegistry.evict(
                        owner = write.owner,
                        memberId = deletedId,
                        writeGeneration = write.writeGeneration,
                    )
                }
            }
        }
        _state.update { current ->
            val priorProfiles = current.deletedAgentProfilesByServerId[serverKey].orEmpty()
            val priorIds = current.deletedAgentIdsByServerId[serverKey].orEmpty()
            val nextServerProfiles = (priorProfiles - liveIdsToClear) + normalizedDeleted
            val nextServerIds = (priorIds - liveIdsToClear) + normalizedDeleted.keys
            val deletedKeys = normalizedDeleted.keys
            val existingProfileCache = current.profileCacheByServerId[serverKey]
            val nextProfileCache =
                if (deletedKeys.isNotEmpty() && existingProfileCache != null && deletedKeys.any { it in existingProfileCache }) {
                    val remaining = existingProfileCache - deletedKeys
                    if (remaining.isEmpty()) {
                        current.profileCacheByServerId - serverKey
                    } else {
                        current.profileCacheByServerId + (serverKey to remaining)
                    }
                } else {
                    current.profileCacheByServerId
                }
            val existingAuthIds = current.authoritativeProfileCacheIdsByServerId[serverKey]
            val nextAuthIds =
                if (deletedKeys.isNotEmpty() && existingAuthIds != null && deletedKeys.any { it in existingAuthIds }) {
                    val remaining = existingAuthIds - deletedKeys
                    if (remaining.isEmpty()) {
                        current.authoritativeProfileCacheIdsByServerId - serverKey
                    } else {
                        current.authoritativeProfileCacheIdsByServerId + (serverKey to remaining)
                    }
                } else {
                    current.authoritativeProfileCacheIdsByServerId
                }
            if (
                nextServerProfiles == priorProfiles &&
                nextServerIds == priorIds &&
                nextProfileCache === current.profileCacheByServerId &&
                nextAuthIds === current.authoritativeProfileCacheIdsByServerId
            ) {
                current
            } else {
                val nextProfilesByServer =
                    if (nextServerProfiles.isEmpty()) {
                        current.deletedAgentProfilesByServerId - serverKey
                    } else {
                        current.deletedAgentProfilesByServerId + (serverKey to nextServerProfiles)
                    }
                val nextIdsByServer =
                    if (nextServerIds.isEmpty()) {
                        current.deletedAgentIdsByServerId - serverKey
                    } else {
                        current.deletedAgentIdsByServerId + (serverKey to nextServerIds)
                    }
                current.copy(
                    profileCacheByServerId = nextProfileCache,
                    authoritativeProfileCacheIdsByServerId = nextAuthIds,
                    deletedAgentProfilesByServerId = nextProfilesByServer,
                    deletedAgentIdsByServerId = nextIdsByServer,
                )
            }
        }
    }

    private fun currentPresenceTransport(serverId: ServerId): ProcessPresenceTransportEpoch? =
        presenceOwner(serverId)?.let { presenceRegistry.currentOwnerSnapshot(it).transport }

    /** Drops transport records whose channel slice is gone (eviction / owner retirement). */
    private fun pruneChannelPeerPresenceTransports() {
        val slices = _state.value.channelMemberSlices
        channelPeerPresenceTransports = channelPeerPresenceTransports.filterKeys { it in slices }
    }

    private fun removeChannelSlice(scope: SharedServerChannelMembersScope) {
        channelPeerPresenceTransports = channelPeerPresenceTransports - scope
        _state.value =
            _state.value.copy(
                channelMemberSlices = _state.value.channelMemberSlices - scope
            )
    }

    private fun patchChannelMemberSlice(
        binding: SharedServerChannelMembersOwnerBinding,
        channelKey: String?,
        member: MemberProfile,
        inMentionChannel: Boolean,
        addedOnServer: ServerId? = null
    ) {
        val serverKey = binding.serverId
        val memberKey = member.id.value.trim()
        if (member.isDeletedAgentProfile(serverKey)) return
        if (channelKey == null || memberKey.isBlank()) return
        val scope = binding.scope(ChannelId(channelKey)) ?: return
        val current = _state.value.channelMemberSlices[scope] ?: return
        if (current.ownerWriteGeneration != binding.writeGeneration) return
        val nextMembers =
            if (addedOnServer != null) {
                // A joint channel's roster may hold this person only through the peer server; an
                // add writes this server's membership, so the row becomes local (the server's
                // merged roster prefers the viewed server's copy too).
                current.members.upsertServerMember(member).map { row ->
                    if (row.id.value.trim() == memberKey && row.kind == member.kind) row.copy(serverId = addedOnServer, serverName = null, serverSlug = null) else row
                }
            } else if (inMentionChannel) {
                current.members.upsertServerMember(member)
            } else {
                current.members.removeServerMember(memberKey, member.kind)
            }
        putChannelSlice(
            scope,
            current.copy(
                members = nextMembers,
                // A stand-in stays a stand-in (not a loaded answer) until its load answers.
                status = if (current.storedStandIn) current.status else SharedServerMembersLoadStatus.Loaded,
                errorCode = if (current.storedStandIn) current.errorCode else null
            )
        )
    }

    private fun patchChannelMemberSlice(
        binding: SharedServerChannelMembersOwnerBinding,
        channelKey: String?,
        memberId: String,
        memberKind: MemberKind?,
        inMentionChannel: Boolean
    ) {
        if (channelKey == null || inMentionChannel) return
        val scope = binding.scope(ChannelId(channelKey)) ?: return
        val current = _state.value.channelMemberSlices[scope] ?: return
        if (current.ownerWriteGeneration != binding.writeGeneration) return
        putChannelSlice(
            scope,
            current.copy(
                members = current.members.removeServerMember(memberId, memberKind),
                status = if (current.storedStandIn) current.status else SharedServerMembersLoadStatus.Loaded,
                errorCode = if (current.storedStandIn) current.errorCode else null
            )
        )
    }

    private fun List<MemberProfile>.filterDeletedAgents(serverKey: String): List<MemberProfile> {
        val deletedAgentIds = deletedAgentIdsByServerId.value[serverKey].orEmpty()
        if (deletedAgentIds.isEmpty()) return this
        return filterNot { it.kind == MemberKind.Agent && it.id.value.trim() in deletedAgentIds }
    }

    private fun List<MemberProfile>.filterServerRosterMembers(serverKey: String): List<MemberProfile> {
        val cleanServerKey = serverKey.trim()
        return filter { member ->
            val sourceServerId = member.serverId?.value?.trim().orEmpty()
            sourceServerId.isEmpty() || sourceServerId == cleanServerKey
        }
    }

    private fun MemberProfile.isDeletedAgentProfile(serverKey: String): Boolean {
        if (kind != MemberKind.Agent) return false
        val agentKey = id.value.trim()
        return agentKey in deletedAgentIdsByServerId.value[serverKey].orEmpty() ||
            agentKey in _state.value.deletedAgentIdsByServerId[serverKey].orEmpty()
    }
}

// task #136: presence replacement rules moved to ProcessMemberPresenceRegistry
// (shouldReplaceRegisteredPresenceFact / hasSameVisibleRegisteredPresenceAs) —
// the process-wide SSOT applies them once for every scope store. The bakes
// below run at READ edges only (never into state).

private fun List<MemberProfile>.withServerMemberPresenceFacts(
    presenceFacts: Map<String, MemberPresenceUpdated>
): List<MemberProfile> =
    if (presenceFacts.isEmpty()) this
    else map { member ->
        val event = presenceFacts[member.id.value.trim()]
            ?.takeIf { member.kind == MemberKind.Agent }
            ?: return@map member
        member.copy(
            presence = event.presence,
            agentStatus = event.agentStatus ?: member.agentStatus
        )
    }

private fun String?.normalizedServerMembersId(): String? =
    this?.trim()?.takeIf { it.isNotBlank() }

private fun String?.normalizedChannelMembersEnvironmentId(): String? =
    this?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }

/** A live agent of a peer server (joint channel) — never on [serverId]'s roster. */
private fun MemberProfile.isPeerServerLiveActivityAgent(
    serverId: String,
    liveActivityAgentIds: Set<String>
): Boolean {
    if (kind != MemberKind.Agent || !agentDeletedAt.isNullOrBlank()) return false
    val sourceServerId = this.serverId?.value?.trim().orEmpty()
    if (sourceServerId.isEmpty() || sourceServerId == serverId.trim()) return false
    return id.value.trim() in liveActivityAgentIds
}

/** An external agent of a peer server (joint channel): its presence is the row's `lastSeenAt`. */
private fun MemberProfile.isPeerServerExternalAgent(serverId: String): Boolean {
    if (kind != MemberKind.Agent || !isExternal || !agentDeletedAt.isNullOrBlank()) return false
    val sourceServerId = this.serverId?.value?.trim().orEmpty()
    return sourceServerId.isNotEmpty() && sourceServerId != serverId.trim()
}

/**
 * Slices whose peer-agent presence only a refetch repairs after a reconnect: live-activity peer
 * agents (their facts were rebaselined away) and peer external agents (`agent:seen` pushes missed
 * while disconnected; the roster's `lastSeenAt` catches up, botiverse/slock #11201).
 */
private fun SharedServerChannelMembersSlice.hasPeerServerPresenceAgents(serverId: String): Boolean =
    members.any {
        it.isPeerServerLiveActivityAgent(serverId, liveActivityAgentIds) || it.isPeerServerExternalAgent(serverId)
    }

private fun ProcessPresenceWrite.toChannelMembersOwnerBinding(): SharedServerChannelMembersOwnerBinding? {
    val environmentId = owner.environmentId.normalizedChannelMembersEnvironmentId() ?: return null
    val accountId = owner.accountId.normalizedServerMembersId() ?: return null
    val serverId = owner.serverId.normalizedServerMembersId() ?: return null
    return SharedServerChannelMembersOwnerBinding(
        environmentId = environmentId,
        accountId = accountId,
        serverId = serverId,
        writeGeneration = writeGeneration
    )
}

private fun SharedServerChannelMembersScope.matches(binding: SharedServerChannelMembersOwnerBinding): Boolean =
    environmentId == binding.environmentId &&
        accountId == binding.accountId &&
        serverId == binding.serverId

private fun SharedServerChannelMembersOwnerBinding.matches(owner: AuthenticatedRouteOwner): Boolean =
    environmentId == owner.environmentId &&
        accountId == owner.accountId &&
        serverId == owner.serverId

private fun SharedServerChannelMembersOwnerBinding.matches(owner: ProcessServerMembersOwner): Boolean =
    environmentId == owner.environmentId.normalizedChannelMembersEnvironmentId() &&
        accountId == owner.accountId.normalizedServerMembersId() &&
        serverId == owner.serverId.normalizedServerMembersId()

private fun SharedServerMembersEntry.matches(binding: SharedServerChannelMembersOwnerBinding): Boolean =
    ownerEnvironmentId.normalizedChannelMembersEnvironmentId() == binding.environmentId &&
        ownerAccountId.normalizedServerMembersId() == binding.accountId &&
        serverId.normalizedServerMembersId() == binding.serverId &&
        ownerWriteGeneration == binding.writeGeneration

private fun SharedServerChannelMembersOwnerBinding.emptyServerMembersEntry(): SharedServerMembersEntry =
    SharedServerMembersEntry(
        serverId = serverId,
        ownerEnvironmentId = environmentId,
        ownerAccountId = accountId,
        ownerWriteGeneration = writeGeneration
    )

private fun AuthenticatedRouteOwner.emptyServerMembersEntry(
    ownerWriteGeneration: Long = 0L
): SharedServerMembersEntry =
    SharedServerMembersEntry(
        serverId = serverId,
        ownerEnvironmentId = environmentId,
        ownerAccountId = accountId,
        ownerWriteGeneration = ownerWriteGeneration
    )

private fun AuthenticatedRouteOwner.emptyChannelMemberSlice(
    channelId: ChannelId
): SharedServerChannelMembersSlice =
    SharedServerChannelMembersSlice(
        environmentId = environmentId,
        accountId = accountId,
        serverId = serverId,
        channelId = channelId.value.trim()
    )

private fun SharedServerChannelMembersOwnerBinding.emptyChannelMemberSlice(
    channelId: ChannelId
): SharedServerChannelMembersSlice =
    SharedServerChannelMembersSlice(
        environmentId = environmentId,
        accountId = accountId,
        serverId = serverId,
        channelId = channelId.value.trim(),
        ownerWriteGeneration = writeGeneration,
        status = SharedServerMembersLoadStatus.InFlight
    )

private fun List<MemberProfile>.upsertServerMember(member: MemberProfile): List<MemberProfile> {
    val key = member.id.value.trim()
    if (key.isBlank()) return this
    var replaced = false
    val next =
        map { existing ->
            if (existing.id.value.trim() == key && existing.kind == member.kind) {
                replaced = true
                existing.mergeAuthoritativeProfile(member)
            } else {
                existing
            }
        }
    return if (replaced) next else next + member
}

private fun List<MemberProfile>.removeServerMember(memberId: String, memberKind: MemberKind?): List<MemberProfile> {
    val key = memberId.trim()
    if (key.isBlank()) return this
    return filterNot { member ->
        member.id.value.trim() == key && (memberKind == null || member.kind == memberKind)
    }
}

private fun MemberProfile.mergeSeedProfile(seed: MemberProfile): MemberProfile {
    val currentAvatarWireValue = avatar?.wireValue
    val seedAvatarWireValue = seed.avatar?.wireValue
    val preferSeedAvatar =
        currentAvatarWireValue?.isAgentFallbackAvatarWireValue() == true &&
            !seedAvatarWireValue.isNullOrBlank() &&
            !seedAvatarWireValue.isAgentFallbackAvatarWireValue()
    return copy(
        displayName = displayName.takeIf { it.isNotBlank() } ?: seed.displayName,
        handle = handle.takeIf { it.isNotBlank() } ?: seed.handle,
        description = description ?: seed.description,
        roleDescription = roleDescription ?: seed.roleDescription,
        serverRole = serverRole ?: seed.serverRole,
        email = email ?: seed.email,
        avatar = if (preferSeedAvatar) seed.avatar else avatar ?: seed.avatar,
        avatarLabel = avatarLabel.takeIf { it.isNotBlank() } ?: seed.avatarLabel,
        serverId = serverId ?: seed.serverId,
        serverName = serverName ?: seed.serverName,
        serverSlug = serverSlug ?: seed.serverSlug,
        servers = servers.mergeSeedServerRefs(seed.servers),
        inViewerServer = inViewerServer ?: seed.inViewerServer,
        agentCreatorUserId = agentCreatorUserId ?: seed.agentCreatorUserId,
        agentCreatorType = agentCreatorType ?: seed.agentCreatorType,
        agentCreatorId = agentCreatorId ?: seed.agentCreatorId,
        agentCreatorName = agentCreatorName ?: seed.agentCreatorName,
    )
}

private fun List<MemberServerRef>?.mergeSeedServerRefs(
    seed: List<MemberServerRef>?,
): List<MemberServerRef>? {
    if (this.isNullOrEmpty()) return seed ?: this
    if (seed.isNullOrEmpty()) return this
    return mergeOriginServerRefs(seed)
}

private fun List<MemberServerRef>.mergeOriginServerRefs(
    fallback: List<MemberServerRef>,
): List<MemberServerRef> {
    if (isEmpty()) return fallback
    if (fallback.isEmpty()) return this
    val fallbackById =
        buildMap {
            for (server in fallback) {
                val id = server.id.trim().takeIf { it.isNotEmpty() } ?: continue
                if (!containsKey(id)) put(id, server)
            }
        }
    return map { server ->
        val id = server.id.trim()
        val other = fallbackById[id] ?: return@map server
        server.copy(
            name = server.name.ifBlank { other.name },
            slug = server.slug.ifBlank { other.slug },
            avatarUrl = server.avatarUrl?.trim()?.takeIf { it.isNotEmpty() } ?: other.avatarUrl,
        )
    }
}

/** Agents of a roster read that its server/deleted filters kept out of [kept] (diagnostics only). */
private fun List<MemberProfile>.rosterPresenceFilteredOut(kept: List<MemberProfile>): List<MemberProfile> {
    val keptIds = kept.mapTo(HashSet()) { it.id.value.trim() }
    return filter { it.kind == MemberKind.Agent && it.id.value.trim() !in keptIds }
}

private class RosterPresenceProjectionDiagnostics {
    var projected: Int = 0
    val offline = mutableListOf<String>()
    val skipped = mutableListOf<String>()
    val deleted = mutableListOf<String>()
}

private const val RosterPresenceDiagnosticSampleLimit = 20

private fun List<String>.rosterPresenceSample(): String =
    if (isEmpty()) "" else take(RosterPresenceDiagnosticSampleLimit).joinToString(",", prefix = "[", postfix = "]")

private fun MemberProfile.withoutVolatileStatus(): MemberProfile =
    if (kind == MemberKind.Agent) {
        copy(
            presence = Presence.Offline,
            agentStatus = null,
            agentReadiness = null,
            agentDeliveryHold = null,
            agentRunningWorkers = null,
            agentServiceTier = null,
            agentAppliedReasoningEffort = null,
            agentMoving = false,
        )
    } else {
        this
    }

/**
 * Authoritative directory/channel/profile hydration may advance a concrete avatar, but a sparse
 * hydration must not erase a previously known value. Message-snapshot candidates never call this
 * merge; they remain fill-only through [MemberProfile.mergeSeedProfile].
 */
private fun MemberProfile.mergeAuthoritativeProfile(
    incoming: MemberProfile,
    replaceReadiness: Boolean = false,
): MemberProfile {
    val merged =
        mergeSeedProfile(incoming).copy(
            // Authoritative hydration may advance/replace origin metadata (`serverId`, `serverName`,
            // `serverSlug`, `servers` including `avatarUrl`, `inViewerServer`), while a sparse
            // incoming profile preserves what the cache already learned.
            serverId = incoming.serverId ?: serverId,
            serverName = incoming.serverName ?: serverName,
            serverSlug = incoming.serverSlug ?: serverSlug,
            servers = incoming.servers ?: servers,
            inViewerServer = incoming.inViewerServer ?: inViewerServer,
            agentReadiness = if (replaceReadiness) incoming.agentReadiness else incoming.agentReadiness ?: agentReadiness,
            agentDeliveryHold = if (replaceReadiness) incoming.agentDeliveryHold else incoming.agentDeliveryHold ?: agentDeliveryHold,
            agentRunningWorkers = if (replaceReadiness) incoming.agentRunningWorkers else incoming.agentRunningWorkers ?: agentRunningWorkers,
            agentServiceTier = if (replaceReadiness) incoming.agentServiceTier else incoming.agentServiceTier ?: agentServiceTier,
            agentAppliedReasoningEffort =
                if (replaceReadiness) incoming.agentAppliedReasoningEffort
                else incoming.agentAppliedReasoningEffort ?: agentAppliedReasoningEffort,
            agentMoving = if (replaceReadiness) incoming.agentMoving else incoming.agentMoving || agentMoving,
            agentComputerHidden =
                when {
                    incoming.permissionBadges.any { it.startsWith("computer-id:") && it.length > "computer-id:".length } -> false
                    replaceReadiness -> incoming.agentComputerHidden
                    else -> incoming.agentComputerHidden || agentComputerHidden
                },
            agentCreatorUserId = incoming.agentCreatorUserId ?: agentCreatorUserId,
            agentCreatorType = incoming.agentCreatorType ?: agentCreatorType,
            agentCreatorId = incoming.agentCreatorId ?: agentCreatorId,
            agentCreatorName = incoming.agentCreatorName ?: agentCreatorName,
        )
    val statusMerged =
        if (incoming.kind == MemberKind.Agent && incoming.agentStatus != null) {
            merged.copy(presence = incoming.presence, agentStatus = incoming.agentStatus)
        } else {
            merged
        }
    val incomingAvatar = AvatarReference.fromWireValue(incoming.avatar?.wireValue) ?: return statusMerged
    if (
        incoming.kind == MemberKind.Agent &&
        incomingAvatar.wireValue.isAgentFallbackAvatarWireValue()
    ) {
        return statusMerged
    }
    // An agent's explicit non-fallback pixel avatar (`pixel:ottie`, `pixel:pencil`,
    // `pixel:random:<seed>`, ...) is a server-authoritative identity change (for example,
    // migrating personal assistants from an earlier custom photo to `pixel:ottie` or switching an
    // agent from an uploaded photo to a pixel avatar on the web) and must replace a cached photo
    // URL. Fallback `pixel:robot` / legacy `random:` values are already filtered above, and a
    // person's concrete photo avatar is still never erased by a non-concrete value.
    val incomingExplicitAgentPixel =
        incoming.kind == MemberKind.Agent &&
            (incomingAvatar is AvatarReference.Pixel || incomingAvatar is AvatarReference.Random)
    if (!incomingAvatar.isConcrete && !incomingExplicitAgentPixel && this.avatar?.isConcrete == true) {
        return statusMerged.copy(avatar = this.avatar)
    }
    return statusMerged.copy(avatar = incomingAvatar)
}

/**
 * Keeps this authoritative record intact except for its avatar slot. The existing cached profile
 * is evaluated as the lower-priority candidate, while [mergeAuthoritativeProfile] decides the
 * avatar winner: concrete incoming authority wins; sparse/fallback authority cannot erase a
 * concrete cached value.
 */
private fun MemberProfile.withCachedAvatarCandidate(candidate: MemberProfile): MemberProfile {
    val avatarResolution = candidate.mergeAuthoritativeProfile(this)
    return copy(avatar = avatarResolution.avatar)
}

private fun List<MemberProfile>.toServerMembersMemberSuggestions(
    localServerId: String? = null
): List<SharedMembersMemberSuggestion> =
    toServerMembersMemberSuggestions(localServerId = localServerId, inMentionChannel = true)

private fun List<MemberProfile>.toServerMembersMemberSuggestions(
    localServerId: String? = null,
    inMentionChannel: Boolean
): List<SharedMembersMemberSuggestion> =
    toServerMembersMemberSuggestions(
        localServerId = localServerId,
        inMentionChannelIds = null,
        fallbackInMentionChannel = inMentionChannel
    )

private fun List<MemberProfile>.toServerMembersMemberSuggestions(
    localServerId: String? = null,
    inMentionChannelIds: Set<String>?,
    fallbackInMentionChannel: Boolean = false
): List<SharedMembersMemberSuggestion> {
    val deduped = LinkedHashMap<String, SharedMembersMemberSuggestion>()
    for (member in this) {
        val memberId = member.id.value.trim().takeIf { it.isNotBlank() } ?: continue
        val handle = member.serverMembersSuggestionHandle() ?: continue
        val avatar = member.avatarSlotResolution()
        // Where they are from: one rule with the member list (memberOrigin); a computed joint row's
        // `serverId` is only the person's first source.
        val origin = memberOrigin(member, localServerId)
        val rosterServerId = member.serverId?.value?.trim()?.takeIf { it.isNotBlank() }
        val sourceServerId = if (origin.external) rosterServerId ?: localServerId else localServerId ?: rosterServerId
        val suggestion =
            SharedMembersMemberSuggestion(
                displayName = member.displayName.trim().ifBlank { handle },
                handle = handle,
                inMentionChannel = inMentionChannelIds?.contains(member.id.value) ?: fallbackInMentionChannel,
                sourceServerId = sourceServerId,
                isLocalServer = !origin.external,
                sourceServerLabel = memberRowServerLabel(member, localServerId),
                kind = member.kind,
                description = member.description?.trim()?.takeIf { it.isNotBlank() },
                avatarWireValue = avatar.effectiveAvatarWireValue,
                avatarLabel = member.avatarLabel.trim().takeIf { it.isNotBlank() }
                    ?: member.displayName.toRaftAvatarLabel().ifBlank { handle.toRaftAvatarLabel() },
                memberId = memberId,
                originServers = if (origin.external) origin.servers else emptyList(),
            )
        val key = suggestion.memberSuggestionIdentityKey()
        if (!deduped.containsKey(key)) {
            deduped[key] = suggestion
        }
    }
    return deduped.values.toList()
}

private fun MemberProfile.serverMembersSuggestionHandle(): String? {
    return handle.canonicalServerMembersMentionHandle(id.value)
}

@RaftCoreInternalApi fun String?.canonicalServerMembersMentionHandle(memberId: String?): String? {
    val canonicalHandle = this?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() } ?: return null
    return canonicalHandle.takeUnless { it.isOpaqueServerMembersIdentityHandle(memberId.orEmpty()) }
}

private fun String.isOpaqueServerMembersIdentityHandle(memberId: String): Boolean {
    val value = trim().removePrefix("@")
    if (value.equals(memberId.trim().removePrefix("@"), ignoreCase = true)) return true
    if (value.length != 36) return false
    val dashPositions = setOf(8, 13, 18, 23)
    return value.withIndex().all { (index, char) ->
        if (index in dashPositions) {
            char == '-'
        } else {
            char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'
        }
    }
}

private fun List<SharedMembersMemberSuggestion>.mergeServerMembersMentionChannelSuggestions(
    channelSuggestions: List<SharedMembersMemberSuggestion>
): List<SharedMembersMemberSuggestion> {
    if (channelSuggestions.isEmpty()) return this
    val deduped = LinkedHashMap<String, SharedMembersMemberSuggestion>()
    for (suggestion in this + channelSuggestions) {
        val key = suggestion.memberSuggestionIdentityKey()
        val existing = deduped[key]
        deduped[key] =
            when {
                existing == null -> suggestion
                suggestion.inMentionChannel -> existing.mergePatchedSuggestion(suggestion)
                else -> existing
            }
    }
    return deduped.values.toList()
}

private fun SharedMembersMemberSuggestion.memberSuggestionIdentityKey(): String =
    memberId
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.let { "${kind.name}:$it" }
        ?: "${kind.name}:${handle.trim().lowercase()}"

private fun List<SharedMembersMemberSuggestion>.patchMemberSuggestion(
    suggestion: SharedMembersMemberSuggestion,
    memberScopedMentions: Boolean,
    inMentionChannel: Boolean
): List<SharedMembersMemberSuggestion> {
    if (memberScopedMentions && !inMentionChannel) {
        return removeOrMarkMemberSuggestionOutsideMentionChannel(
            memberId = suggestion.memberId.orEmpty(),
            memberKind = suggestion.kind,
            remove = true
        )
    }
    val key = suggestion.memberSuggestionIdentityKey()
    if (key.isBlank()) return this
    var replaced = false
    val next =
        map { existing ->
            if (existing.memberSuggestionIdentityKey() == key) {
                replaced = true
                existing.mergePatchedSuggestion(suggestion)
            } else {
                existing
            }
        }
    return if (replaced) next else next + suggestion
}

private fun List<SharedMembersMemberSuggestion>.removeOrMarkMemberSuggestionOutsideMentionChannel(
    memberId: String,
    memberKind: MemberKind?,
    remove: Boolean
): List<SharedMembersMemberSuggestion> {
    val key = memberId.trim()
    if (key.isBlank()) return this
    return mapNotNull { suggestion ->
        val matches =
            suggestion.memberId?.trim() == key &&
                (memberKind == null || suggestion.kind == memberKind)
        when {
            !matches -> suggestion
            remove -> null
            else -> suggestion.copy(inMentionChannel = false)
        }
    }
}

private fun SharedMembersMemberSuggestion.mergePatchedSuggestion(
    patch: SharedMembersMemberSuggestion
): SharedMembersMemberSuggestion =
    copy(
        displayName = patch.displayName.ifBlank { displayName },
        handle = patch.handle.ifBlank { handle },
        inMentionChannel = patch.inMentionChannel,
        sourceServerId = sourceServerId ?: patch.sourceServerId,
        isLocalServer = if (sourceServerId == null) patch.isLocalServer else isLocalServer,
        sourceServerLabel = sourceServerLabel ?: patch.sourceServerLabel,
        kind = patch.kind,
        description = description ?: patch.description,
        avatarWireValue = avatarWireValue.preferServerMembersConcreteSuggestionAvatar(patch.avatarWireValue),
        avatarLabel = avatarLabel.ifBlank { patch.avatarLabel },
        memberId = memberId ?: patch.memberId,
        originServers = originServers.mergeOriginServerRefs(patch.originServers),
    )

private fun String?.preferServerMembersConcreteSuggestionAvatar(candidate: String?): String? =
    when {
        isNullOrBlank() -> candidate
        isServerMembersAgentFallbackSuggestionAvatar() && !candidate.isNullOrBlank() &&
            !candidate.isServerMembersAgentFallbackSuggestionAvatar() -> candidate
        else -> this
    }

private fun String?.isServerMembersAgentFallbackSuggestionAvatar(): Boolean =
    this?.equals("pixel:robot", ignoreCase = true) == true ||
        this?.startsWith("random:", ignoreCase = true) == true

/** A loaded, non-empty roster stays `Loaded` while a Background-priority flight revalidates it. */
@RaftCoreInternalApi fun SharedServerMembersEntry?.keepsLoadedStatusDuring(priority: DataRequestPriority): Boolean =
    this != null &&
        priority == DataRequestPriority.Background &&
        status == SharedServerMembersLoadStatus.Loaded &&
        members.isNotEmpty()

/** Tenny rule 3: in-memory rosters per members store (one per shell), least recently used evicted. */
@RaftCoreInternalApi const val SharedServerMembersMaxCachedServers = 16

/**
 * How many times one roster load follows a replacement flight after a same-owner invalidation
 * retired the flight it joined, before reporting members_owner_stale.
 */
@RaftCoreInternalApi const val SharedServerMembersSupersededFlightRetries = 2

/** Wait before the one retry of a failed reconnect roster refill (Hands 81ad5dae). */
@RaftCoreInternalApi val SharedServerMembersPresenceRefillRetryDelay: Duration = 3.seconds

/**
 * Realtime `channel:members-updated` for [channelId] across every members store of the process: each store
 * holding the list (loaded, or loading) reloads it (a viewer removed from the channel then gets the
 * lost-access drop); only when NO store holds it is the stored copy dropped (the viewer may no longer belong
 * to the channel; its next open loads afresh). Decided over all stores so the order they are visited in never
 * matters.
 *
 * [channelId] null (an event without a channel, as ThreadPage reads it: every channel): the same, for every
 * list of the server any store holds or has stored. [expectedOwner]: the account + server the event arrived
 * for (captured before it left the realtime delivery path); a store whose owner is no longer it does nothing.
 */
@RaftCoreInternalApi suspend fun applyChannelMembersUpdated(
    stores: List<SharedServerMembersStore>,
    serverId: ServerId,
    channelId: ChannelId?,
    expectedOwner: AuthenticatedRouteOwner? = null,
) {
    if (channelId != null) {
        applyChannelMembersUpdatedTo(stores, serverId, channelId, expectedOwner)
        return
    }
    val channels =
        buildSet {
            stores.forEach { addAll(it.heldChannelIds(serverId, expectedOwner)) }
            for (store in stores) {
                val stored = store.storedChannelIds(serverId, expectedOwner) ?: continue
                addAll(stored)
                break
            }
        }
    coroutineScope {
        channels.forEach { channel ->
            launch { applyChannelMembersUpdatedTo(stores, serverId, ChannelId(channel), expectedOwner) }
        }
    }
}

private suspend fun applyChannelMembersUpdatedTo(
    stores: List<SharedServerMembersStore>,
    serverId: ServerId,
    channelId: ChannelId,
    expectedOwner: AuthenticatedRouteOwner?,
) {
    stores.forEach { it.noteChannelMembersRealtimeSync(serverId.value, channelId.value) }
    val held = stores.filter { it.holdsLoadedChannel(serverId, channelId, expectedOwner) }
    if (held.isEmpty()) {
        // Through the first store that has an owner for the server (and the offline mirror).
        for (store in stores) {
            if (store.forgetStoredChannel(serverId, channelId, expectedOwner)) break
        }
    } else {
        held.forEach { it.reloadLoadedChannel(serverId, channelId, expectedOwner) }
    }
}

/** Loaded (not a stand-in), or loading (stand-in or not): a `channel:members-updated` reloads it. */
private fun SharedServerChannelMembersSlice.isHeldForMembersUpdated(): Boolean =
    status == SharedServerMembersLoadStatus.InFlight ||
        (status == SharedServerMembersLoadStatus.Loaded && !storedStandIn)

private fun SharedServerChannelMembersSlice.isEligibleForSyncRefresh(): Boolean =
    isHeldForMembersUpdated() || (status == SharedServerMembersLoadStatus.Error && !accessLost)

/**
 * IM-bridge participants of the mention channel as @ suggestions (web `MessageInput.tsx`
 * `channelExternalMembers` candidates): only those not sent `mentionable: false`, the token web
 * builds, the member's own provider label plus workspace as the description (web
 * `externalMemberMentionDescription`), the provider for the kind tag, the projection id as
 * [SharedMembersMemberSuggestion.memberId] (the structured mention id). Same
 * `GET /channels/:id/members` answer the channel rows came from; no extra request.
 */
@RaftCoreInternalApi fun List<ChannelExternalMemberProfile>.toExternalMemberMentionSuggestions(
    localServerId: String?,
): List<SharedMembersMemberSuggestion> =
    mapNotNull { external ->
        if (external.mentionable == false) return@mapNotNull null
        val id = external.id.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val handle = external.composerMentionHandle() ?: return@mapNotNull null
        SharedMembersMemberSuggestion(
            displayName = external.displayName.trim().ifBlank { handle },
            handle = handle,
            inMentionChannel = true,
            sourceServerId = localServerId,
            isLocalServer = true,
            kind = MemberKind.External,
            description =
                listOfNotNull(
                    external.providerLabel(),
                    external.workspaceName?.trim()?.takeIf { it.isNotBlank() },
                ).joinToString(" · ").takeIf { it.isNotBlank() },
            avatarWireValue = external.avatarUrl?.trim()?.takeIf { it.isNotBlank() },
            avatarLabel = external.avatarLabel,
            memberId = id,
            externalProvider = external.mentionProvider(),
        )
    }.distinctBy { it.memberId }

/** The member's provider; absent reads as Slack, as the web's @ list does (`externalProvider ?? "slack"`). */
private fun ChannelExternalMemberProfile.mentionProvider(): String =
    provider?.trim()?.takeIf { it.isNotEmpty() } ?: RaftBridgeProviderSlack

private fun ChannelExternalMemberProfile.providerLabel(): String =
    externalProviderLabel(mentionProvider()) ?: mentionProvider()

/**
 * This person's row with the public profile of a `user:profile-updated`, mapped as a member-list row
 * maps it (`WireServerMember.toMemberProfile`): the label is the display name, else the name; the
 * handle is the name; the avatar is the uploaded one, else none (the placeholder then shows).
 */
@RaftCoreInternalApi fun MemberProfile.withUserProfileUpdate(event: UserProfileUpdated): MemberProfile {
    val label = event.displayName?.takeIf { it.isNotBlank() } ?: event.name
    return copy(
        displayName = label,
        handle = event.name,
        gravatarHash = event.gravatarHash.takeIf { it.isNotBlank() },
        avatar = AvatarReference.fromWireValue(event.avatarUrl),
        avatarLabel = label.toRaftAvatarLabel(),
    )
}
