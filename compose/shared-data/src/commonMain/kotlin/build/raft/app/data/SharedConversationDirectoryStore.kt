package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.normalizedNonDmChannelTypeOrNull
import build.raft.app.MemberDetailIdentity
import build.raft.app.MemberDetailIdentitySource
import build.raft.app.memberDetailIdentityFromWire
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.toRaftSurfaceKind
import build.raft.app.toWireChannelKindOrNull
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ConversationSummary
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberServerRef
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.model.ServerId
import build.raft.app.model.conversationDisplayTitleCandidate
import build.raft.app.model.conversationIdentityLikeTitle
import build.raft.app.model.conversationSafeDisplayTitleOrNull
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@RaftCoreInternalApi enum class SharedConversationAliasKind(val resolvesUniqueConversation: Boolean) {
    Channel(true),
    Thread(true),
    Stream(true),
    ParentChannel(false),
    ParentMessage(false),
    PresenceMember(true),
    Member(true)
}

@RaftCoreInternalApi data class SharedConversationDirectoryProjection(
    val serverId: String,
    val canonicalChannelId: String,
    val aliases: Set<String>,
    val conversationKind: ConversationKind,
    val surfaceKind: String,
    val channelKind: String,
    val title: String,
    val subtitle: String? = null,
    val avatarWireValue: String? = null,
    val avatarLabel: String = title.take(2).uppercase(),
    val senderMessageIds: Set<String> = emptySet(),
    val senderMemberId: String? = null,
    val senderAvatarWireValue: String? = null,
    val senderAvatarLabel: String? = null,
    val peerIdentity: MemberDetailIdentity? = null,
    val parentChannelId: String? = null,
    val parentMessageId: String? = null,
    val joined: Boolean = true,
    val archived: Boolean = false,
    val activityNotificationPreference: ChannelActivityNotificationPreference =
        ChannelActivityNotificationPreference.Unsupported,
    val permissions: ConversationPermissions = ConversationPermissions(),
    /**
     * Server-resolved channel capabilities carried alongside the projection so
     * member-roster surfaces (web parity: `currentChannel.channelCapabilities`)
     * can gate add/remove affordances. Inbox projections never carry it.
     */
    val channelCapabilities: ChannelCapabilities? = null,
    val jointBillingLocked: Boolean? = null,
    val jointOverLimitGraceEndsAt: String? = null,
    val externalFreezeAt: String? = null,
    // task #396 / slock #17858: external bridge provider ("slack", "feishu") carried from `channel.bridge.provider`.
    val bridgeProvider: String? = null,
    /** A bridged channel's stopped sync, from the Home channel row (the header's warning Badge). */
    val bridgeSyncProblem: RaftBridgeSyncProblem? = null,
    /** Provider-specific tooltip reason for [bridgeSyncProblem] (botiverse/slock #17858). */
    val bridgeSyncReason: RaftBridgeSyncReason? = null,
    /** Channel `guestVisible` from the Home channel row; threads/DMs/inbox projections never carry it. */
    val guestVisible: Boolean = false,
    /** Channel `hasExternalRelation` from the Home channel row; threads/DMs/inbox projections never carry it. */
    val hasExternalRelation: Boolean = false,
    /** Whether this channel or DM has a pinned announcement (slock #17116). */
    val hasAnnouncement: Boolean = false,
    /** Shared joint-channel UUID (`jointChannelId`) across all participating servers; only channels carry one. */
    val jointChannelId: String? = null,
    /** A joint channel's `jointRole` (`host`, ...) from the Home channel row; only channels carry one. */
    val jointRole: String? = null,
    /** Connected servers of a joint channel (`jointServers[]`, slock #15809) with each server's logo. */
    val jointServers: List<MemberServerRef> = emptyList(),
    /** Agent Lounge v0: the agent this channel is the Lounge of (from its canonical row). */
    val loungeAgentId: String? = null,
    /** The row names a last message (web `channelActivity[channelId]`): the channel has messages. */
    val hasMessages: Boolean = false
) {
    val activityMuted: Boolean
        get() = activityNotificationPreference.activityMuted
    val muteFromSeq: Long?
        get() = activityNotificationPreference.muteFromSeq
    val activityMuteSupported: Boolean
        get() = activityNotificationPreference.activityMuteSupported
}

@RaftCoreInternalApi data class SharedConversationDirectoryState(
    val projectionsByCanonicalId: Map<String, SharedConversationDirectoryProjection> = emptyMap(),
    val aliasesById: Map<String, Set<String>> = emptyMap(),
    val duplicateAliases: Map<String, Set<String>> = emptyMap()
) {
    fun resolve(id: String?): SharedConversationDirectoryProjection? {
        val normalized = id?.takeIf { it.isNotBlank() } ?: return null
        // A canonical id is the projection's self-attested identity. Aliases
        // may help find that identity, but they must never override it.
        projectionsByCanonicalId[normalized]?.let { return it }
        val canonicalIds = aliasesById[normalized].orEmpty()
        return when {
            // Observation point (t432 family ③): a single alias claim wins by default —
            // e.g. a thread stream id can resolve to a related DM row while the thread's
            // own projection is absent. Reply-like consumers defer/drop upstream, so this
            // stays acceptable; revisit if a non-deferred consumer surfaces.
            canonicalIds.size == 1 -> projectionsByCanonicalId[canonicalIds.single()]
            else -> null
        }
    }
}

@RaftCoreInternalApi interface SharedConversationIdentityProvider {
    fun observeServer(serverId: ServerId): Flow<SharedConversationDirectoryState>

    fun projectionFlow(
        serverId: ServerId,
        ids: Collection<String>
    ): Flow<Map<String, SharedConversationDirectoryProjection>>

    fun resolveProjection(
        serverId: ServerId,
        id: String
    ): SharedConversationDirectoryProjection?
}

/**
 * Immutable owner witness attached to a conversation-directory publication. Directory rows are
 * keyed by environment + account + server + conversation id (data-layer plan, Tenny rule 1): only
 * an environment or account change fences them. A token rotation (a higher [authGeneration] for
 * the same account) and a server switch (a higher [selectionGeneration]) keep every row; the
 * selection generation only orders two canonical publications for the same conversation, so a
 * late A-route response cannot overwrite a newer one for that conversation.
 */
@RaftCoreInternalApi data class SharedConversationIdentityAuthority(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    val authGeneration: Long,
    val selectionGeneration: Long = 0L,
)

@RaftCoreInternalApi data class SharedConversationIdentityCandidatePublication(
    val serverId: ServerId,
    val accountId: String,
    val revision: Long,
    val state: SharedConversationDirectoryState,
)

/**
 * Provider-owned directory for one shell scope. Home and the opened-DM fast path publish only
 * candidates; a destination-owned canonical detail publication is merged last and therefore wins
 * over those candidates. The hub exists before Home is created, which is the important cold
 * process-restore property.
 *
 * Lifetime (data-layer plan step 4): rows survive token rotation and server switches; an
 * environment/account change clears them; [dropServer] evicts a server the account lost access to;
 * at most [maxServers] servers (least recently published first) and [maxCanonicalPerServer]
 * canonical rows per server are kept. A Home candidate published before the auth binding exists is
 * staged ([stagePendingCandidate]) and applied once the binding arrives ([applyPendingCandidates]).
 */
@RaftCoreInternalApi class SharedConversationIdentityHub(
    private val diagnosticsLogger: (String) -> Unit = {},
    private val maxServers: Int = DefaultMaxServers,
    private val maxCanonicalPerServer: Int = DefaultMaxCanonicalPerServer,
    private val channelEntityStore: SharedChannelEntityStore? = null,
) : SharedConversationIdentityProvider {
    private data class Binding(
        val environmentId: String,
        val accountId: String,
        val authGeneration: Long,
    )

    private data class CandidateEntry(
        val revision: Long,
        val state: SharedConversationDirectoryState,
    )

    private data class PendingCandidate(
        val environmentId: String,
        val accountId: String,
        val revision: Long,
        val state: SharedConversationDirectoryState,
    )

    private data class CanonicalEntry(
        val authority: SharedConversationIdentityAuthority,
        val projection: SharedConversationDirectoryProjection,
    )

    private val lock = SynchronizedObject()
    private val candidateByServer = linkedMapOf<String, CandidateEntry>()
    private val canonicalByServer = linkedMapOf<String, LinkedHashMap<String, CanonicalEntry>>()
    private val pendingCandidateByServer = linkedMapOf<String, PendingCandidate>()
    /** Servers in publication order, least recent first (per-server LRU, Tenny rule 3). */
    private val serverRecency = linkedSetOf<String>()
    private var binding: Binding? = null
    private val state = MutableStateFlow<Map<String, SharedConversationDirectoryState>>(emptyMap())

    /** Publish a Home/Activity/open-DM candidate. Lower or duplicate revisions are ignored. */
    fun publishCandidate(
        authority: SharedConversationIdentityAuthority,
        revision: Long,
        next: SharedConversationDirectoryState,
    ): Boolean = synchronized(lock) { publishCandidateLocked(authority, revision, next) }

    /**
     * Keep a candidate that was produced before the auth binding exists (cold-start restore of the
     * durable Home rows). Home's publisher is change-gated and will not send the same rows again,
     * so dropping it would leave the hub empty until the next Home change. Only the latest
     * revision per server is kept; [applyPendingCandidates] applies it under the binding.
     */
    fun stagePendingCandidate(
        environmentId: String,
        accountId: String,
        serverId: String,
        revision: Long,
        next: SharedConversationDirectoryState,
    ): Boolean = synchronized(lock) {
        val environment = environmentId.trim().trimEnd('/').takeIf { it.isNotBlank() } ?: return@synchronized false
        val account = accountId.trim().takeIf { it.isNotBlank() } ?: return@synchronized false
        val server = serverId.trim().takeIf { it.isNotBlank() } ?: return@synchronized false
        val previous = pendingCandidateByServer[server]
        if (
            previous != null &&
            previous.environmentId == environment &&
            previous.accountId == account &&
            revision <= previous.revision
        ) {
            return@synchronized false
        }
        pendingCandidateByServer.remove(server)
        pendingCandidateByServer[server] = PendingCandidate(environment, account, revision, next)
        while (pendingCandidateByServer.size > maxServers) {
            pendingCandidateByServer.remove(pendingCandidateByServer.keys.first())
        }
        true
    }

    /**
     * Apply every staged candidate that belongs to this environment + account under its auth
     * generation. Candidates staged for another environment/account are discarded (fence).
     * Returns the number of servers whose candidate was applied.
     */
    fun applyPendingCandidates(
        environmentId: String,
        accountId: String,
        authGeneration: Long,
    ): Int = synchronized(lock) {
        if (pendingCandidateByServer.isEmpty()) return@synchronized 0
        val environment = environmentId.trim().trimEnd('/')
        val account = accountId.trim()
        if (environment.isBlank() || account.isBlank()) return@synchronized 0
        val staged = pendingCandidateByServer.entries.map { it.key to it.value }
        pendingCandidateByServer.clear()
        var applied = 0
        staged.forEach { (serverId, pending) ->
            if (pending.environmentId != environment || pending.accountId != account) {
                diagnosticsLogger("conversation_directory_pending_drop reason=owner_changed serverId=$serverId")
                return@forEach
            }
            val accepted =
                publishCandidateLocked(
                    authority =
                        SharedConversationIdentityAuthority(
                            environmentId = environment,
                            accountId = account,
                            serverId = serverId,
                            authGeneration = authGeneration,
                        ),
                    revision = pending.revision,
                    next = pending.state,
                )
            if (accepted) applied += 1
        }
        if (applied > 0) diagnosticsLogger("conversation_directory_pending_apply servers=$applied")
        applied
    }

    /**
     * Publish destination-owned canonical detail; it always merges after candidates. [onlyIfAbsent]: a stored
     * (offline) copy, published only while the hub knows nothing of that channel (no network detail and no
     * live candidate such as a Home row): a stale stored copy never outranks live data.
     */
    fun publishCanonical(
        authority: SharedConversationIdentityAuthority,
        projection: SharedConversationDirectoryProjection,
        onlyIfAbsent: Boolean = false,
    ): Boolean = synchronized(lock) {
        val serverId = authority.serverId.trim().takeIf { it.isNotBlank() } ?: return@synchronized false
        if (projection.serverId != serverId) return@synchronized false
        if (
            onlyIfAbsent &&
            (
                canonicalByServer[serverId]?.containsKey(projection.canonicalChannelId) == true ||
                    state.value[serverId]?.resolve(projection.canonicalChannelId) != null
            )
        ) {
            return@synchronized false
        }
        if (!admitBinding(authority)) return@synchronized false
        val rows = canonicalByServer.getOrPut(serverId) { linkedMapOf() }
        val existing = rows[projection.canonicalChannelId]
        if (existing != null && existing.authority.isNewerThan(authority)) {
            diagnosticsLogger(
                "conversation_directory_canonical_drop reason=stale_selection " +
                    "serverId=$serverId incoming=${authority.selectionGeneration} " +
                    "current=${existing.authority.selectionGeneration}"
            )
            return@synchronized false
        }
        // Re-insert so the map's order is least-recently-published first.
        rows.remove(projection.canonicalChannelId)
        rows[projection.canonicalChannelId] = CanonicalEntry(authority = authority, projection = projection)
        while (rows.size > maxCanonicalPerServer) {
            rows.remove(rows.keys.first())
        }
        touchServer(serverId)
        recompute(serverId)
        true
    }

    /**
     * Patches a channel's display metadata (`name`, optional `description`, `channelType`,
     * `guestVisible`) in canonical, candidate, and pending candidate projections for
     * ([serverId], [channelId]), then recomputes the published directory state so open headers
     * reflect renames and visibility changes immediately instead of being shadowed by a stale
     * canonical entry.
     */
    fun patchChannelProfile(
        serverId: ServerId,
        channelId: ChannelId,
        name: String? = null,
        description: String? = null,
        updateDescription: Boolean = false,
        channelType: String? = null,
        guestVisible: Boolean? = null,
    ): Boolean = synchronized(lock) {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return@synchronized false
        val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return@synchronized false
        val cleanName = name?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
        val cleanDescription = description?.trim()?.takeIf { it.isNotEmpty() }
        val cleanType = channelType.normalizedNonDmChannelTypeOrNull()
        if (cleanName == null && !updateDescription && cleanType == null && guestVisible == null) {
            return@synchronized false
        }
        var changed = false

        fun SharedConversationDirectoryProjection.patched(): SharedConversationDirectoryProjection {
            if (conversationKind == ConversationKind.DirectMessage || surfaceKind != RaftThreadSurfaceKind.Channel) return this
            val nextTitle = cleanName ?: title
            val nextSubtitle = if (updateDescription) cleanDescription else subtitle
            val nextAvatarLabel = if (cleanName != null) cleanName.take(2).uppercase() else avatarLabel
            val nextChannelKind = cleanType ?: channelKind
            val nextConversationKind =
                when (cleanType) {
                    "joint" -> ConversationKind.Joint
                    "channel",
                    "private" -> ConversationKind.Channel
                    else -> conversationKind
                }
            val nextGuestVisible =
                when {
                    guestVisible != null -> guestVisible
                    cleanType == "private" && !nextTitle.removePrefix("#").equals("all", ignoreCase = true) -> false
                    else -> this.guestVisible
                }
            if (
                title == nextTitle &&
                subtitle == nextSubtitle &&
                avatarLabel == nextAvatarLabel &&
                channelKind == nextChannelKind &&
                conversationKind == nextConversationKind &&
                this.guestVisible == nextGuestVisible
            ) {
                return this
            }
            changed = true
            return copy(
                title = nextTitle,
                subtitle = nextSubtitle,
                avatarLabel = nextAvatarLabel,
                channelKind = nextChannelKind,
                conversationKind = nextConversationKind,
                guestVisible = nextGuestVisible,
            )
        }

        canonicalByServer[cleanServerId]?.let { rows ->
            val existing = rows[cleanChannelId]
            if (existing != null) {
                val updated = existing.projection.patched()
                if (updated !== existing.projection) {
                    rows[cleanChannelId] = existing.copy(projection = updated)
                }
            }
        }
        candidateByServer[cleanServerId]?.let { entry ->
            val existing = entry.state.projectionsByCanonicalId[cleanChannelId]
            if (existing != null) {
                val updated = existing.patched()
                if (updated !== existing) {
                    val nextProjections =
                        entry.state.projectionsByCanonicalId.values.map { row ->
                            if (row.canonicalChannelId == cleanChannelId) updated else row
                        }
                    candidateByServer[cleanServerId] =
                        entry.copy(state = nextProjections.toSharedConversationDirectoryState(logger = diagnosticsLogger))
                }
            }
        }
        pendingCandidateByServer[cleanServerId]?.let { pending ->
            val existing = pending.state.projectionsByCanonicalId[cleanChannelId]
            if (existing != null) {
                val updated = existing.patched()
                if (updated !== existing) {
                    val nextProjections =
                        pending.state.projectionsByCanonicalId.values.map { row ->
                            if (row.canonicalChannelId == cleanChannelId) updated else row
                        }
                    pendingCandidateByServer[cleanServerId] =
                        pending.copy(state = nextProjections.toSharedConversationDirectoryState(logger = diagnosticsLogger))
                }
            }
        }
        if (changed) recompute(cleanServerId)
        changed
    }

    /**
     * Tenny rule 2: the account was removed from (or lost) [serverId]; drop every row the hub
     * holds for it. The binding is kept: other servers' rows stay valid.
     */
    fun dropServer(serverId: String) = synchronized(lock) {
        val server = serverId.trim().takeIf { it.isNotBlank() } ?: return@synchronized
        removeServerLocked(server)
    }

    fun clear() = synchronized(lock) {
        candidateByServer.clear()
        canonicalByServer.clear()
        pendingCandidateByServer.clear()
        serverRecency.clear()
        binding = null
        state.value = emptyMap()
    }

    override fun observeServer(serverId: ServerId): Flow<SharedConversationDirectoryState> {
        val baseFlow =
            state
                .map { byServer -> byServer[serverId.value] ?: SharedConversationDirectoryState() }
        val entityStore = channelEntityStore
        return if (entityStore == null) {
            baseFlow.distinctUntilChanged()
        } else {
            combine(baseFlow, entityStore.state) { directory, entityState ->
                directory.withCanonicalChannelEntities(entityState)
            }.distinctUntilChanged()
        }
    }

    override fun projectionFlow(
        serverId: ServerId,
        ids: Collection<String>
    ): Flow<Map<String, SharedConversationDirectoryProjection>> =
        observeServer(serverId)
            .map { current ->
                ids
                    .filter { it.isNotBlank() }
                    .associateWith { id -> current.resolve(id) }
                    .filterValues { it != null }
                    .mapValues { (_, value) -> value!! }
            }
            .distinctUntilChanged()

    override fun resolveProjection(serverId: ServerId, id: String): SharedConversationDirectoryProjection? {
        val resolved = state.value[serverId.value]?.resolve(id) ?: return null
        val entityStore = channelEntityStore ?: return resolved
        return resolved.withCanonicalChannelEntity(entityStore.state.value)
    }

    /** [resolveProjection], but only while the hub is bound to [accountId]. */
    fun resolveProjectionFor(
        accountId: String,
        serverId: ServerId,
        id: String
    ): SharedConversationDirectoryProjection? {
        val account = accountId.trim().takeIf { it.isNotBlank() } ?: return null
        val bound = synchronized(lock) { binding?.accountId }
        if (bound != account) return null
        return resolveProjection(serverId, id)
    }

    private fun publishCandidateLocked(
        authority: SharedConversationIdentityAuthority,
        revision: Long,
        next: SharedConversationDirectoryState,
    ): Boolean {
        val serverId = authority.serverId.trim().takeIf { it.isNotBlank() } ?: return false
        if (!admitBinding(authority)) return false
        val previous = candidateByServer[serverId]
        if (previous != null && revision <= previous.revision) return false
        candidateByServer[serverId] = CandidateEntry(revision = revision, state = next)
        // A live publication supersedes anything staged for this server.
        pendingCandidateByServer[serverId]?.takeIf { it.revision <= revision }?.let {
            pendingCandidateByServer.remove(serverId)
        }
        touchServer(serverId)
        recompute(serverId)
        return true
    }

    /**
     * Tenny rule 1: fence only on an environment/account change. A different owner needs a newer
     * auth generation than the current binding (a late publication from a predecessor session is
     * dropped) and clears every row. The same owner is admitted at any auth generation: a token
     * rotation, or a response that was in flight across one, is still this account's data.
     */
    private fun admitBinding(authority: SharedConversationIdentityAuthority): Boolean {
        val environment = authority.environmentId.trim().trimEnd('/')
        val account = authority.accountId.trim()
        if (environment.isBlank() || account.isBlank() || authority.authGeneration < 0L) return false
        val current = binding
        if (current == null) {
            binding = Binding(environment, account, authority.authGeneration)
            return true
        }
        if (current.environmentId != environment || current.accountId != account) {
            if (authority.authGeneration <= current.authGeneration) return false
            clearRowsKeepingBinding()
            binding = Binding(environment, account, authority.authGeneration)
            return true
        }
        if (authority.authGeneration > current.authGeneration) {
            binding = current.copy(authGeneration = authority.authGeneration)
        }
        return true
    }

    private fun clearRowsKeepingBinding() {
        candidateByServer.clear()
        canonicalByServer.clear()
        serverRecency.clear()
        state.value = emptyMap()
    }

    private fun touchServer(serverId: String) {
        serverRecency.remove(serverId)
        serverRecency.add(serverId)
        while (serverRecency.size > maxServers) {
            val eldest = serverRecency.first()
            diagnosticsLogger("conversation_directory_server_evict reason=lru serverId=$eldest")
            removeServerLocked(eldest)
        }
    }

    private fun removeServerLocked(serverId: String) {
        serverRecency.remove(serverId)
        candidateByServer.remove(serverId)
        canonicalByServer.remove(serverId)
        pendingCandidateByServer.remove(serverId)
        if (serverId in state.value) state.value = state.value - serverId
    }

    private fun recompute(serverId: String) {
        val candidate = candidateByServer[serverId]?.state
        val canonical = canonicalByServer[serverId].orEmpty().values.map { it.projection }
        val projections = buildList {
            candidate?.projectionsByCanonicalId?.values?.let(::addAll)
            addAll(canonical)
        }
        val next = state.value.toMutableMap()
        if (projections.isEmpty()) {
            next.remove(serverId)
        } else {
            next[serverId] = projections.toSharedConversationDirectoryState(logger = diagnosticsLogger)
        }
        state.value = next
    }

    private fun SharedConversationIdentityAuthority.isNewerThan(other: SharedConversationIdentityAuthority): Boolean =
        selectionGeneration > other.selectionGeneration ||
            (selectionGeneration == other.selectionGeneration && authGeneration > other.authGeneration)

    companion object {
        const val DefaultMaxServers = 16
        const val DefaultMaxCanonicalPerServer = 256
    }
}

/**
 * Overlays canonical non-DM channel metadata from [entityState] onto a directory projection so
 * stale canonical entries in [SharedConversationIdentityHub] never shadow fresher
 * [SharedChannelEntityStore] state.
 */
@RaftCoreInternalApi fun SharedConversationDirectoryProjection.withCanonicalChannelEntity(
    entityState: ChannelEntityStoreState,
): SharedConversationDirectoryProjection {
    if (
        (conversationKind != ConversationKind.Channel && conversationKind != ConversationKind.Joint) ||
        surfaceKind != RaftThreadSurfaceKind.Channel ||
        channelKind.equals("dm", ignoreCase = true) ||
        channelKind.equals("thread", ignoreCase = true) ||
        channelKind.equals(build.raft.app.RaftTaskConversationChannelKind, ignoreCase = true) ||
        !loungeAgentId.isNullOrBlank() ||
        isAgentLoungeSlug(title)
    ) {
        return this
    }
    val entity = entityState.entityOf(serverId, canonicalChannelId)
    if (entity != null) {
        if (!entity.loungeAgentId.isNullOrBlank() || isAgentLoungeSlug(entity.name)) return this
        val nextTitle =
            if (title.trim().removePrefix("#").trim() == entity.name) title else entity.name
        val nextSubtitle =
            if (subtitle?.trim()?.takeIf { it.isNotEmpty() } == entity.description) subtitle else entity.description
        val nextAvatarLabel = if (nextTitle != title) nextTitle.take(2).uppercase() else avatarLabel
        val nextChannelKind = entity.channelType
        val nextConversationKind = entity.conversationKind
        val nextGuestVisible = entity.visitorVisible
        val nextArchived = entity.archived
        val nextHasExternalRelation = entity.hasExternalRelation
        val nextBridgeProvider =
            if (bridgeProvider?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } == entity.bridgeProvider) {
                bridgeProvider
            } else {
                entity.bridgeProvider
            }
        val nextBridgeSyncProblem = entity.bridgeSyncProblem
        val nextBridgeSyncReason = entity.bridgeSyncReason
        val nextHasAnnouncement = if (loungeAgentId.isNullOrBlank()) entity.hasAnnouncement else hasAnnouncement
        val nextJointChannelId = entity.jointChannelId
        val nextJointRole = entity.jointRole
        val nextJointServers = entity.jointServers
        val nextJointBillingLocked = entity.jointBillingLocked
        val nextJointOverLimitGraceEndsAt = entity.jointOverLimitGraceEndsAt
        val nextExternalFreezeAt = entity.externalFreezeAt
        val nextLoungeAgentId = entity.loungeAgentId ?: loungeAgentId
        if (
            nextTitle == title &&
            nextSubtitle == subtitle &&
            nextAvatarLabel == avatarLabel &&
            nextChannelKind == channelKind &&
            nextConversationKind == conversationKind &&
            nextGuestVisible == guestVisible &&
            nextArchived == archived &&
            nextHasExternalRelation == hasExternalRelation &&
            nextBridgeProvider == bridgeProvider &&
            nextBridgeSyncProblem == bridgeSyncProblem &&
            nextBridgeSyncReason == bridgeSyncReason &&
            nextHasAnnouncement == hasAnnouncement &&
            nextJointChannelId == jointChannelId &&
            nextJointRole == jointRole &&
            nextJointServers == jointServers &&
            nextJointBillingLocked == jointBillingLocked &&
            nextJointOverLimitGraceEndsAt == jointOverLimitGraceEndsAt &&
            nextExternalFreezeAt == externalFreezeAt &&
            nextLoungeAgentId == loungeAgentId
        ) {
            return this
        }
        return copy(
            title = nextTitle,
            subtitle = nextSubtitle,
            avatarLabel = nextAvatarLabel,
            channelKind = nextChannelKind,
            conversationKind = nextConversationKind,
            guestVisible = nextGuestVisible,
            archived = nextArchived,
            hasExternalRelation = nextHasExternalRelation,
            bridgeProvider = nextBridgeProvider,
            bridgeSyncProblem = nextBridgeSyncProblem,
            bridgeSyncReason = nextBridgeSyncReason,
            hasAnnouncement = nextHasAnnouncement,
            jointChannelId = nextJointChannelId,
            jointRole = nextJointRole,
            jointServers = nextJointServers,
            jointBillingLocked = nextJointBillingLocked,
            jointOverLimitGraceEndsAt = nextJointOverLimitGraceEndsAt,
            externalFreezeAt = nextExternalFreezeAt,
            loungeAgentId = nextLoungeAgentId,
        )
    }
    val pending = entityState.pendingPatchOf(serverId, canonicalChannelId) ?: return this
    if (isAgentLoungeSlug(pending.name)) return this
    val pendingName = pending.name
    val nextTitle =
        when {
            pendingName == null -> title
            title.trim().removePrefix("#").trim() == pendingName -> title
            else -> pendingName
        }
    val nextSubtitle =
        if (pending.updateDescription) {
            if (subtitle?.trim()?.takeIf { it.isNotEmpty() } == pending.description) subtitle else pending.description
        } else {
            subtitle
        }
    val nextAvatarLabel = if (nextTitle != title) nextTitle.take(2).uppercase() else avatarLabel
    val nextChannelKind = pending.channelType ?: channelKind
    val nextConversationKind =
        when (pending.channelType) {
            "joint" -> ConversationKind.Joint
            "channel",
            "private" -> ConversationKind.Channel
            else -> conversationKind
        }
    val nextGuestVisible = pending.expectedVisitorVisibleFor(nextTitle) ?: guestVisible
    val nextArchived = pending.archived ?: archived
    val nextHasAnnouncement =
        if (loungeAgentId.isNullOrBlank()) (pending.hasAnnouncement ?: hasAnnouncement) else hasAnnouncement
    if (
        nextTitle == title &&
        nextSubtitle == subtitle &&
        nextAvatarLabel == avatarLabel &&
        nextChannelKind == channelKind &&
        nextConversationKind == conversationKind &&
        nextGuestVisible == guestVisible &&
        nextArchived == archived &&
        nextHasAnnouncement == hasAnnouncement
    ) {
        return this
    }
    return copy(
        title = nextTitle,
        subtitle = nextSubtitle,
        avatarLabel = nextAvatarLabel,
        channelKind = nextChannelKind,
        conversationKind = nextConversationKind,
        guestVisible = nextGuestVisible,
        archived = nextArchived,
        hasAnnouncement = nextHasAnnouncement,
    )
}

@RaftCoreInternalApi fun SharedConversationDirectoryState.withCanonicalChannelEntities(
    entityState: ChannelEntityStoreState,
): SharedConversationDirectoryState {
    if (
        projectionsByCanonicalId.isEmpty() ||
        (entityState.byChannel.isEmpty() && entityState.pendingPatches.isEmpty())
    ) {
        return this
    }
    var changed = false
    val nextMap = LinkedHashMap<String, SharedConversationDirectoryProjection>(projectionsByCanonicalId.size)
    projectionsByCanonicalId.forEach { (id, projection) ->
        val updated = projection.withCanonicalChannelEntity(entityState)
        if (updated !== projection) changed = true
        nextMap[id] = updated
    }
    return if (!changed) this else copy(projectionsByCanonicalId = nextMap)
}

@RaftCoreInternalApi fun ConversationSummary.toCanonicalConversationDirectoryProjection(
    serverId: ServerId
): SharedConversationDirectoryProjection? =
    when (kind) {
        ConversationKind.DirectMessage -> toHomeDirectMessageRow().toSharedConversationDirectoryProjection(serverId)
        ConversationKind.Channel,
        ConversationKind.Joint -> toHomeChannelRow().toSharedConversationDirectoryProjection(serverId)
        ConversationKind.Thread,
        ConversationKind.Inbox,
        ConversationKind.System,
        ConversationKind.Task -> null
    }

@RaftCoreInternalApi fun HomeSnapshot.toSharedConversationDirectoryState(
    logger: (String) -> Unit = {}
): SharedConversationDirectoryState =
    sharedConversationDirectoryState(
        serverId = server.id,
        conversations = channels + directMessages,
        logger = logger
    )

/**
 * `toSharedConversationDirectoryState().let { d -> ids.firstNotNullOfOrNull(d::resolve) }` without
 * building the whole directory: only the rows that claim an id are projected. Same answer (canonical
 * id first, then a single alias claim, ids in order), for a page that reads one row of a large Home
 * in its first composition (#proj-mobile:#603).
 */
@RaftCoreInternalApi fun HomeSnapshot.resolveSharedConversationDirectoryProjection(
    ids: List<String>,
): SharedConversationDirectoryProjection? {
    if (ids.isEmpty()) return null
    val rows = channels + directMessages
    for (rawId in ids) {
        val id = rawId.takeIf { it.isNotBlank() } ?: continue
        val canonicalRows = rows.filter { it.directoryCanonicalChannelId().value == id }
        if (canonicalRows.isNotEmpty()) {
            sharedConversationDirectoryState(server.id, canonicalRows, logger = {}).resolve(id)?.let { return it }
        }
        val claimingCanonicalIds = LinkedHashSet<String>()
        for (row in rows) {
            if (!row.mayClaimDirectoryAlias(id)) continue
            val canonical = row.directoryCanonicalChannelId().value.takeIf { it.isNotBlank() } ?: continue
            if (row.directoryAliasIds(canonical).contains(id)) claimingCanonicalIds += canonical
        }
        val canonical = claimingCanonicalIds.singleOrNull() ?: continue
        val claimed = rows.filter { it.directoryCanonicalChannelId().value == canonical }
        sharedConversationDirectoryState(server.id, claimed, logger = {}).resolve(canonical)?.let { return it }
    }
    return null
}

/** Every id the row's projection registers in a directory's alias table (see the directory builder). */
private fun HomeConversationRow.directoryAliasIds(canonicalChannelId: String): Set<String> =
    buildSet {
        add(canonicalChannelId)
        aliases(canonicalChannelId).forEach { if (it.id.isNotBlank()) add(it.id) }
        if (kind == ConversationKind.Thread) {
            thread?.parentChannelId?.value?.takeIf { it.isNotBlank() }?.let(::add)
            thread?.parentMessageId?.value?.takeIf { it.isNotBlank() }?.let(::add)
        }
    }

/** Cheap superset test of [directoryAliasIds] (no route identity is resolved). */
private fun HomeConversationRow.mayClaimDirectoryAlias(id: String): Boolean =
    channelId?.value == id ||
        threadId.value == id ||
        presenceMemberId?.value == id ||
        thread?.streamChannelId?.value == id ||
        thread?.parentChannelId?.value == id ||
        thread?.parentMessageId?.value == id

@RaftCoreInternalApi fun InboxSnapshot.toSharedConversationDirectoryState(
    dmPeerNames: Map<String, String> = emptyMap(),
    logger: (String) -> Unit = {}
): SharedConversationDirectoryState =
    items.toSharedConversationDirectoryState(server.id, dmPeerNames, logger)

/**
 * Account- and server-fenced candidate lookup for [RaftKnownEntityResolver]: resolves a channel,
 * direct message, or reply-thread parent conversation from in-memory Activity rows when the Home
 * sidebar does not carry it (e.g. an unjoined channel or thread opened from Activity, or a cold
 * Activity-first entry). Activity rows carry message previews rather than channel descriptions, so
 * [SharedConversationDirectoryProjection.subtitle] is always null here.
 */
@RaftCoreInternalApi internal fun SharedActivityState.resolveKnownActivityConversationCandidate(
    accountId: String,
    serverId: ServerId,
    id: String,
): SharedConversationDirectoryProjection? {
    val cleanAccount = accountId.trim().takeIf { it.isNotBlank() } ?: return null
    val cleanServer = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
    val cleanId = id.trim().takeIf { it.isNotBlank() } ?: return null
    if (ownerUserId?.trim() != cleanAccount || ownerServerId?.trim() != cleanServer) return null
    val candidateSnapshots =
        buildList {
            snapshot?.takeIf { it.server.id.value.trim() == cleanServer }?.let(::add)
            filterSnapshots.values.forEach { filterSnapshot ->
                if (filterSnapshot.server.id.value.trim() == cleanServer && filterSnapshot !== snapshot) {
                    add(filterSnapshot)
                }
            }
        }
    if (candidateSnapshots.isEmpty()) return null
    val rows = candidateSnapshots.asSequence().flatMap { it.items.asSequence() }

    for (item in rows) {
        if (
            item.kind == InboxItemKind.Thread ||
            item.kind == InboxItemKind.Object ||
            item.kind == InboxItemKind.System ||
            item.isTaskConversation
        ) {
            continue
        }
        if (item.channelId.value.trim() != cleanId) continue
        val rawChannelType = item.channelType?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        val conversationKind =
            if (rawChannelType == "joint") {
                ConversationKind.Joint
            } else {
                item.directoryConversationKind()
            }
        val rawTitle =
            if (conversationKind == ConversationKind.DirectMessage) {
                dmPeerNames[cleanId]?.takeIf { it.isNotBlank() } ?: item.channelName
            } else {
                item.channelName
            }
        val safeTitle = rawTitle.safeInboxDisplayNameOrNull(additionalIdentityIds = setOf(cleanId)) ?: continue
        return SharedConversationDirectoryProjection(
            serverId = cleanServer,
            canonicalChannelId = cleanId,
            aliases = setOf(cleanId),
            conversationKind = conversationKind,
            surfaceKind = conversationKind.toRaftSurfaceKind(),
            channelKind = rawChannelType ?: conversationKind.toDirectoryChannelType(),
            title = safeTitle,
            subtitle = null,
            avatarWireValue = null,
            avatarLabel = safeTitle.take(2).uppercase(),
        )
    }

    for (item in rows) {
        if (item.kind != InboxItemKind.Thread) continue
        if (item.parentChannelId?.value?.trim() != cleanId) continue
        val parentKind = item.parentChannelKind ?: continue
        val rawParentChannelType = item.parentChannelType?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        val effectiveParentKind =
            if (rawParentChannelType == "joint" && parentKind == ConversationKind.Channel) {
                ConversationKind.Joint
            } else {
                parentKind
            }
        val identityIds =
            setOfNotNull(
                cleanId,
                item.channelId.value.trim().takeIf { it.isNotBlank() },
                item.threadChannelId?.value?.trim()?.takeIf { it.isNotBlank() },
            )
        val safeTitle =
            item.parentChannelTitle(dmPeerNames)
                .safeInboxDisplayNameOrNull(additionalIdentityIds = identityIds)
                ?: continue
        return SharedConversationDirectoryProjection(
            serverId = cleanServer,
            canonicalChannelId = cleanId,
            aliases = setOf(cleanId),
            conversationKind = effectiveParentKind,
            surfaceKind = effectiveParentKind.toRaftSurfaceKind(),
            channelKind = rawParentChannelType ?: effectiveParentKind.toDirectoryChannelType(),
            title = safeTitle,
            subtitle = null,
            avatarWireValue = null,
            avatarLabel = safeTitle.take(2).uppercase(),
        )
    }

    return null
}

@RaftCoreInternalApi fun Iterable<InboxItem>.toSharedConversationDirectoryState(
    serverId: ServerId,
    dmPeerNames: Map<String, String> = emptyMap(),
    logger: (String) -> Unit = {}
): SharedConversationDirectoryState =
    sharedConversationDirectoryStateFromProjections(
        projections = flatMap { item -> item.toSharedConversationDirectoryProjections(serverId, dmPeerNames, logger) },
        logger = logger
    )

@RaftCoreInternalApi fun Collection<SharedConversationDirectoryProjection>.toSharedConversationDirectoryState(
    logger: (String) -> Unit = {}
): SharedConversationDirectoryState =
    sharedConversationDirectoryStateFromProjections(
        projections = this,
        logger = logger
    )

@RaftCoreInternalApi fun Iterable<SharedConversationDirectoryState>.mergedSharedConversationDirectoryState(
    logger: (String) -> Unit = {}
): SharedConversationDirectoryState =
    sharedConversationDirectoryStateFromProjections(
        projections = flatMap { state -> state.projectionsByCanonicalId.values },
        logger = logger
    )

private fun sharedConversationDirectoryState(
    serverId: ServerId,
    conversations: List<HomeConversationRow>,
    logger: (String) -> Unit
): SharedConversationDirectoryState =
    // One registration rule for every directory source (t432 PR-C): this Home-row builder
    // previously skipped the parent-id alias registration the projection builder performs,
    // so the same projection set produced different alias tables depending on entry point.
    // Home-source directories now also resolve by parent ids — a safe gain under
    // canonical-first resolution (#281) and the parent-never-claims-child rule.
    sharedConversationDirectoryStateFromProjections(
        projections = conversations.mapNotNull { it.toSharedConversationDirectoryProjection(serverId) },
        logger = logger
    )

private fun sharedConversationDirectoryStateFromProjections(
    projections: Iterable<SharedConversationDirectoryProjection>,
    logger: (String) -> Unit
): SharedConversationDirectoryState {
    val claimed = projections.filter { it.canonicalChannelId.isNotBlank() }
    val byCanonicalId = LinkedHashMap<String, SharedConversationDirectoryProjection>()
    for (projection in claimed) {
        val existing = byCanonicalId[projection.canonicalChannelId]
        byCanonicalId[projection.canonicalChannelId] =
            if (existing != null) {
                val mergeJointChannelIdentity =
                    (existing.conversationKind == ConversationKind.Joint &&
                        projection.conversationKind == ConversationKind.Channel) ||
                        (existing.conversationKind == ConversationKind.Channel &&
                            projection.conversationKind == ConversationKind.Joint)
                val preserveJointMetadata =
                    mergeJointChannelIdentity ||
                        (existing.conversationKind == ConversationKind.Joint && projection.jointChannelId.isNullOrBlank())
                val mergedConversationKind =
                    if (mergeJointChannelIdentity) {
                        ConversationKind.Joint
                    } else {
                        projection.conversationKind
                    }
                val mergedSurfaceKind =
                    if (mergeJointChannelIdentity) {
                        ConversationKind.Joint.toRaftSurfaceKind()
                    } else {
                        projection.surfaceKind
                    }
                val mergedChannelKind =
                    if (mergeJointChannelIdentity) {
                        "joint"
                    } else {
                        projection.channelKind
                    }
                val mergedJointServers =
                    if (projection.jointServers.isEmpty() && existing.jointServers.isNotEmpty()) {
                        existing.jointServers
                    } else {
                        projection.jointServers
                    }
                val mergedJointChannelId =
                    projection.jointChannelId?.takeIf(String::isNotBlank)
                        ?: existing.jointChannelId?.takeIf(String::isNotBlank)
                val mergedJointRole =
                    projection.jointRole?.takeIf(String::isNotBlank)
                        ?: existing.jointRole?.takeIf(String::isNotBlank)
                val mergedChannelCapabilities =
                    projection.channelCapabilities ?: existing.channelCapabilities
                val mergedJointBillingLocked =
                    projection.jointBillingLocked ?: existing.jointBillingLocked
                val mergedJointOverLimitGraceEndsAt =
                    projection.jointOverLimitGraceEndsAt?.takeIf(String::isNotBlank)
                        ?: existing.jointOverLimitGraceEndsAt?.takeIf(String::isNotBlank).takeIf { preserveJointMetadata }
                val mergedExternalFreezeAt =
                    projection.externalFreezeAt?.takeIf(String::isNotBlank)
                        ?: existing.externalFreezeAt?.takeIf(String::isNotBlank).takeIf { preserveJointMetadata }
                val mergedBridgeProvider =
                    projection.bridgeProvider?.takeIf(String::isNotBlank)
                        ?: existing.bridgeProvider?.takeIf(String::isNotBlank).takeIf { preserveJointMetadata }
                val mergedBridgeSyncProblem =
                    projection.bridgeSyncProblem ?: existing.bridgeSyncProblem.takeIf { preserveJointMetadata }
                val mergedBridgeSyncReason =
                    projection.bridgeSyncReason ?: existing.bridgeSyncReason.takeIf { preserveJointMetadata }
                val mergedHasExternalRelation =
                    projection.hasExternalRelation || (preserveJointMetadata && existing.hasExternalRelation)
                val mergedHasAnnouncement =
                    projection.hasAnnouncement || (preserveJointMetadata && existing.hasAnnouncement)
                if (
                    mergedConversationKind != projection.conversationKind ||
                    mergedSurfaceKind != projection.surfaceKind ||
                    mergedChannelKind != projection.channelKind ||
                    mergedJointServers !== projection.jointServers ||
                    mergedJointChannelId != projection.jointChannelId ||
                    mergedJointRole != projection.jointRole ||
                    mergedChannelCapabilities != projection.channelCapabilities ||
                    mergedJointBillingLocked != projection.jointBillingLocked ||
                    mergedJointOverLimitGraceEndsAt != projection.jointOverLimitGraceEndsAt ||
                    mergedExternalFreezeAt != projection.externalFreezeAt ||
                    mergedBridgeProvider != projection.bridgeProvider ||
                    mergedBridgeSyncProblem != projection.bridgeSyncProblem ||
                    mergedBridgeSyncReason != projection.bridgeSyncReason ||
                    mergedHasExternalRelation != projection.hasExternalRelation ||
                    mergedHasAnnouncement != projection.hasAnnouncement
                ) {
                    projection.copy(
                        conversationKind = mergedConversationKind,
                        surfaceKind = mergedSurfaceKind,
                        channelKind = mergedChannelKind,
                        jointChannelId = mergedJointChannelId,
                        jointRole = mergedJointRole,
                        jointServers = mergedJointServers,
                        channelCapabilities = mergedChannelCapabilities,
                        jointBillingLocked = mergedJointBillingLocked,
                        jointOverLimitGraceEndsAt = mergedJointOverLimitGraceEndsAt,
                        externalFreezeAt = mergedExternalFreezeAt,
                        bridgeProvider = mergedBridgeProvider,
                        bridgeSyncProblem = mergedBridgeSyncProblem,
                        bridgeSyncReason = mergedBridgeSyncReason,
                        hasExternalRelation = mergedHasExternalRelation,
                        hasAnnouncement = mergedHasAnnouncement,
                    )
                } else {
                    projection
                }
            } else {
                projection
            }
    }
    // Two projections self-attesting the SAME canonical id remain last-wins. Keep the
    // evidence bounded: Home/Activity merge rebuilds this directory frequently, and logging
    // every duplicate claim on every rebuild produced thousands of identical JSONL rows.
    val canonicalOverlaps =
        if (claimed.size != byCanonicalId.size) {
            claimed.groupBy { it.canonicalChannelId }.filterValues { it.size > 1 }
        } else {
            emptyMap()
        }
    val canonicalKindConflicts =
        canonicalOverlaps.filterValues { claims -> claims.map { it.conversationKind }.distinct().size > 1 }
    val aliasesById =
        buildMap<String, MutableSet<String>> {
            byCanonicalId.values.forEach { projection ->
                putAlias(projection.canonicalChannelId, projection.canonicalChannelId)
                projection.aliases.forEach { alias -> putAlias(alias, projection.canonicalChannelId) }
                projection.parentChannelId?.let { alias -> putAlias(alias, projection.canonicalChannelId) }
                projection.parentMessageId?.let { alias -> putAlias(alias, projection.canonicalChannelId) }
            }
        }.mapValues { (_, values) -> values.toSet() }
    val duplicateAliases = aliasesById.filterValues { it.size > 1 }
    if (canonicalOverlaps.isNotEmpty() || duplicateAliases.isNotEmpty()) {
        val canonicalOverlapSample =
            canonicalOverlaps.entries
                .take(ConversationConflictSampleLimit)
                .joinToString("|") { (canonicalId, claims) -> "$canonicalId:${claims.size}" }
                .ifBlank { "_" }
        val canonicalKindConflictSample =
            canonicalKindConflicts.entries
                .take(ConversationConflictSampleLimit)
                .joinToString("|") { (canonicalId, claims) ->
                    "$canonicalId:${claims.map { it.conversationKind.name }.distinct().joinToString(",").take(96)}"
                }
                .ifBlank { "_" }
        val aliasSample =
            duplicateAliases.entries
                .take(ConversationConflictSampleLimit)
                .joinToString("|") { (alias, canonicalIds) -> "$alias:${canonicalIds.size}" }
                .ifBlank { "_" }
        logger(
            "conversation_identity_merge_summary canonicalOverlapCount=${canonicalOverlaps.size} " +
                "canonicalKindConflictCount=${canonicalKindConflicts.size} aliasAmbiguityCount=${duplicateAliases.size} " +
                "canonicalOverlapSample=$canonicalOverlapSample " +
                "canonicalKindConflictSample=$canonicalKindConflictSample aliasSample=$aliasSample"
        )
    }
    return SharedConversationDirectoryState(
        projectionsByCanonicalId = byCanonicalId,
        aliasesById = aliasesById,
        duplicateAliases = duplicateAliases
    )
}

private const val ConversationConflictSampleLimit = 4

private fun MutableMap<String, MutableSet<String>>.putAlias(aliasId: String, canonicalChannelId: String) {
    if (aliasId.isBlank() || canonicalChannelId.isBlank()) return
    getOrPut(aliasId) { linkedSetOf() }.add(canonicalChannelId)
}

@RaftCoreInternalApi fun HomeConversationRow.toSharedConversationDirectoryProjection(
    serverId: ServerId
): SharedConversationDirectoryProjection? {
    val canonicalChannelId = directoryCanonicalChannelId().value.takeIf { it.isNotBlank() } ?: return null
    val title =
        safeDisplayNameOrNull(additionalIdentityIds = setOf(canonicalChannelId))
            ?: canonicalChannelId
    val kind = toDirectoryConversationKind()
    return SharedConversationDirectoryProjection(
        serverId = serverId.value,
        canonicalChannelId = canonicalChannelId,
        aliases = aliases(canonicalChannelId).map { it.id }.filter { it.isNotBlank() }.toSet() + canonicalChannelId,
        conversationKind = kind,
        surfaceKind = kind.toRaftSurfaceKind(),
        channelKind = toDirectoryChannelType(),
        title = title,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        avatarWireValue = directMessagePeerAvatarWireValue?.takeIf { it.isNotBlank() },
        avatarLabel = title.take(2).uppercase(),
        peerIdentity =
            if (kind == ConversationKind.DirectMessage) {
                memberDetailIdentityFromWire(
                    memberId = presenceMemberId?.value,
                    kindWireValue = directMessagePeerType,
                    sourceServerId = serverId.value,
                    source = MemberDetailIdentitySource.DirectoryDmPeer
                )
            } else {
                null
            },
        parentChannelId = if (kind == ConversationKind.Thread) thread?.parentChannelId?.value else null,
        parentMessageId = if (kind == ConversationKind.Thread) thread?.parentMessageId?.value else null,
        joined = joined && permissions.canRead,
        archived = archived,
        activityNotificationPreference = activityNotificationPreference,
        permissions = permissions,
        channelCapabilities = channelCapabilities,
        jointBillingLocked = jointBillingLocked,
        jointOverLimitGraceEndsAt = jointOverLimitGraceEndsAt,
        externalFreezeAt =
            if (kind == ConversationKind.Thread || kind == ConversationKind.DirectMessage) null
            else externalFreezeAt?.takeIf { it.isNotBlank() },
        bridgeProvider = if (kind == ConversationKind.Thread) null else bridgeProvider,
        bridgeSyncProblem = if (kind == ConversationKind.Thread) null else bridgeSyncProblem,
        bridgeSyncReason = if (kind == ConversationKind.Thread) null else bridgeSyncReason,
        guestVisible = kind != ConversationKind.Thread && guestVisible,
        hasExternalRelation = kind != ConversationKind.Thread && kind != ConversationKind.DirectMessage && hasExternalRelation,
        hasAnnouncement = kind != ConversationKind.Thread && loungeAgentId.isNullOrBlank() && hasAnnouncement,
        jointChannelId = if (kind == ConversationKind.Thread || kind == ConversationKind.DirectMessage) null else jointChannelId?.takeIf(String::isNotBlank),
        jointRole = if (kind == ConversationKind.Thread || kind == ConversationKind.DirectMessage) null else jointRole?.takeIf(String::isNotBlank),
        jointServers = if (kind == ConversationKind.Thread || kind == ConversationKind.DirectMessage) emptyList() else jointServers,
        loungeAgentId = if (kind == ConversationKind.Channel) loungeAgentId?.takeIf { it.isNotBlank() } else null,
        hasMessages = !lastMessageAt.isNullOrBlank() || lastMessageId != null
    )
}

private fun InboxItem.toSharedConversationDirectoryProjections(
    serverId: ServerId,
    dmPeerNames: Map<String, String> = emptyMap(),
    logger: (String) -> Unit
): List<SharedConversationDirectoryProjection> {
    // Workspace Artifacts rows name no conversation.
    if (kind == InboxItemKind.Object) return emptyList()
    val parentProjection =
        if (kind == InboxItemKind.Thread) {
            parentChannelProjection(serverId, dmPeerNames, logger)
        } else {
            null
        }
    // Task v2: a task conversation row proves its parent channel only; it is not a reply-thread
    // projection (no parent message) and is opened by its own typed identity.
    if (isTaskConversation) return listOfNotNull(parentProjection)
    val itemProjection = toSharedConversationDirectoryProjection(serverId, dmPeerNames)
    return listOfNotNull(parentProjection, itemProjection)
}

private fun InboxItem.parentChannelProjection(
    serverId: ServerId,
    dmPeerNames: Map<String, String> = emptyMap(),
    logger: (String) -> Unit
): SharedConversationDirectoryProjection? {
    val parentId = parentChannelId?.value?.takeIf { it.isNotBlank() } ?: return null
    val title =
        parentChannelTitle(dmPeerNames)
            .safeInboxDisplayNameOrNull(additionalIdentityIds = setOf(parentId))
            ?: parentId
    val conversationKind =
        parentChannelKind
            ?: run {
                logger(
                    "conversation_directory_parent_projection_drop " +
                        "reason=missing_parent_channel_kind serverId=${serverId.value} " +
                        "threadChannelId=${threadChannelId?.value.orEmpty()} parentChannelId=$parentId"
                )
                return null
            }
    val channelType = conversationKind.toDirectoryChannelType()
    return SharedConversationDirectoryProjection(
        serverId = serverId.value,
        canonicalChannelId = parentId,
        // The parent projection proves only the parent conversation. A thread
        // stream id belongs to the child ReplyThread projection and must not
        // be claimed as a parent alias.
        aliases = setOf(parentId),
        conversationKind = conversationKind,
        surfaceKind = conversationKind.toRaftSurfaceKind(),
        channelKind = channelType,
        title = title,
        subtitle = null,
        parentChannelId = null,
        parentMessageId = null
    )
}

@RaftCoreInternalApi fun InboxItem.toSharedConversationDirectoryProjection(
    serverId: ServerId,
    dmPeerNames: Map<String, String> = emptyMap()
): SharedConversationDirectoryProjection? {
    val canonicalChannelId =
        when (kind) {
            InboxItemKind.Thread -> threadChannelId ?: channelId
            else -> channelId
        }.value.takeIf { it.isNotBlank() } ?: return null
    val parentId = parentChannelId?.value?.takeIf { it.isNotBlank() }
    val parentMessage = parentMessageId?.value?.takeIf { it.isNotBlank() }
    val identityIds =
        buildSet {
            add(canonicalChannelId)
            channelId.value.takeIf { it.isNotBlank() }?.let(::add)
            threadChannelId?.value?.takeIf { it.isNotBlank() }?.let(::add)
            parentId?.let(::add)
            parentMessage?.let(::add)
        }
    val titleSource =
        when (kind) {
            InboxItemKind.Thread -> parentChannelTitle(dmPeerNames)
            else -> channelName
        }
    val title =
        titleSource.safeInboxDisplayNameOrNull(additionalIdentityIds = identityIds)
            ?: canonicalChannelId
    val conversationKind = directoryConversationKind()
    val sender = toSharedConversationDirectorySender()
    return SharedConversationDirectoryProjection(
        serverId = serverId.value,
        canonicalChannelId = canonicalChannelId,
        aliases =
            buildSet {
                add(canonicalChannelId)
                channelId.value.takeIf { it.isNotBlank() }?.let(::add)
                threadChannelId?.value?.takeIf { it.isNotBlank() }?.let(::add)
                parentId?.let(::add)
                parentMessage?.let(::add)
                firstUnreadMessageId?.value?.takeIf { it.isNotBlank() }?.let(::add)
                lastMessageId?.value?.takeIf { it.isNotBlank() }?.let(::add)
                latestActivityMessageId?.value?.takeIf { it.isNotBlank() }?.let(::add)
            },
        conversationKind = conversationKind,
        surfaceKind = conversationKind.toRaftSurfaceKind(),
        channelKind =
            when (kind) {
                InboxItemKind.Thread -> "thread"
                else -> channelKind.toDirectoryChannelType()
            },
        title = title,
        subtitle =
            if (kind == InboxItemKind.Thread) {
                parentMessagePreview?.takeIf { it.isNotBlank() }
            } else {
                lastMessagePreview?.takeIf { it.isNotBlank() }
            },
        avatarWireValue = null,
        avatarLabel = title.take(2).uppercase(),
        senderMessageIds = sender.messageIds,
        senderMemberId = sender.memberId,
        senderAvatarWireValue = sender.avatarWireValue,
        senderAvatarLabel = sender.label,
        peerIdentity = null,
        parentChannelId = parentId,
        parentMessageId = parentMessage
    )
}

/**
 * task #399: the parent title for a DM-parent thread is the peer's display
 * name (hydrated from the Home DM list), not the raw channel name; the raw
 * name is only a fail-soft fallback when the DM list has not landed.
 */
private fun InboxItem.parentChannelTitle(dmPeerNames: Map<String, String>): String =
    if (parentChannelKind == ConversationKind.DirectMessage) {
        parentChannelId?.value?.let(dmPeerNames::get)?.takeIf { it.isNotBlank() }
            ?: parentChannelName
            ?: channelName
    } else {
        parentChannelName ?: channelName
    }

private data class SharedConversationDirectorySender(
    val messageIds: Set<String>,
    val memberId: String?,
    val avatarWireValue: String?,
    val label: String?
)

private fun InboxItem.toSharedConversationDirectorySender(): SharedConversationDirectorySender {
    val latestMessageId = latestActivityMessageId?.value?.takeIf { it.isNotBlank() }
    val lastMessageId = lastMessageId?.value?.takeIf { it.isNotBlank() }
    val latest =
        sharedConversationDirectorySenderCandidate(
            messageIds = setOfNotNull(latestMessageId),
            kind = latestActivitySenderKind,
            id = latestActivitySenderId,
            avatarWireValue = latestActivitySenderAvatarWireValue,
            label = latestActivitySenderName
        )
    if (latest.memberId != null || latest.avatarWireValue != null || latest.label != null) return latest
    return sharedConversationDirectorySenderCandidate(
        messageIds = setOfNotNull(lastMessageId),
        kind = lastMessageSenderKind,
        id = lastMessageSenderId,
        avatarWireValue = lastMessageSenderAvatarWireValue,
        label = lastMessageSenderName
    )
}

private fun sharedConversationDirectorySenderCandidate(
    messageIds: Set<String>,
    kind: MemberKind?,
    id: String?,
    avatarWireValue: String?,
    label: String?
): SharedConversationDirectorySender {
    val cleanId = id?.takeIf { it.isNotBlank() }
    return SharedConversationDirectorySender(
        messageIds = messageIds,
        memberId = cleanId,
        avatarWireValue = avatarWireValue?.takeIf { it.isNotBlank() },
        label = label?.takeIf { it.isNotBlank() }
    )
}

private data class ConversationDirectoryAlias(
    val id: String,
    val kind: SharedConversationAliasKind
)

private fun HomeConversationRow.aliases(canonicalChannelId: String): Set<ConversationDirectoryAlias> =
    buildSet {
        val routeIdentity = resolveThreadRouteIdentity(
            surfaceKind = toDirectoryConversationKind().toRaftSurfaceKind(),
            channelKind = toDirectoryChannelType(),
            instanceId = null,
            sourceThreadId = threadId.value,
            streamChannelId = directoryCanonicalChannelId().value,
            parentChannelId = if (kind == ConversationKind.Thread) thread?.parentChannelId?.value else null,
            parentMessageId = if (kind == ConversationKind.Thread) thread?.parentMessageId?.value else null
        )
        val isReplyThread = kind == ConversationKind.Thread
        add(ConversationDirectoryAlias(canonicalChannelId, SharedConversationAliasKind.Stream))
        channelId
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?.takeIf { kind != ConversationKind.Thread || it == routeIdentity.timelineChannelId }
            ?.let { add(ConversationDirectoryAlias(it, SharedConversationAliasKind.Channel)) }
        threadId.value.takeIf { it.isNotBlank() }?.let { add(ConversationDirectoryAlias(it, SharedConversationAliasKind.Thread)) }
        if (isReplyThread) {
            thread?.streamChannelId?.value?.takeIf { it.isNotBlank() }?.let { add(ConversationDirectoryAlias(it, SharedConversationAliasKind.Stream)) }
            thread?.parentChannelId?.value?.takeIf { it.isNotBlank() }?.let { add(ConversationDirectoryAlias(it, SharedConversationAliasKind.ParentChannel)) }
            thread?.parentMessageId?.value?.takeIf { it.isNotBlank() }?.let { add(ConversationDirectoryAlias(it, SharedConversationAliasKind.ParentMessage)) }
        }
        presenceMemberId?.value?.takeIf { it.isNotBlank() }?.let { add(ConversationDirectoryAlias(it, SharedConversationAliasKind.PresenceMember)) }
    }

private fun HomeConversationRow.directoryCanonicalChannelId(): ChannelId =
    if (kind == ConversationKind.Thread) {
        thread?.streamChannelId ?: ChannelId(threadId.value)
    } else {
        channelId ?: ChannelId(threadId.value)
    }

private fun HomeConversationRow.toDirectoryChannelType(): String =
    when (kind) {
        ConversationKind.Thread -> "thread"
        ConversationKind.Joint -> "joint"
        ConversationKind.Channel -> channelType?.takeIf { it.isNotBlank() } ?: "channel"
        ConversationKind.DirectMessage -> "dm"
        ConversationKind.Task -> RaftTaskConversationChannelKind
        ConversationKind.Inbox,
        ConversationKind.System -> "channel"
    }

private fun InboxItem.directoryConversationKind(): ConversationKind =
    when (kind) {
        InboxItemKind.DirectMessage -> ConversationKind.DirectMessage
        InboxItemKind.Thread -> ConversationKind.Thread
        InboxItemKind.MentionAction -> channelKind ?: ConversationKind.Channel
        InboxItemKind.System, InboxItemKind.Object -> ConversationKind.System
        InboxItemKind.Channel ->
            when (channelKind) {
                ConversationKind.Joint -> ConversationKind.Joint
                else -> ConversationKind.Channel
            }
    }

private fun HomeConversationRow.toDirectoryConversationKind(): ConversationKind =
    when (kind) {
        ConversationKind.Thread -> ConversationKind.Thread
        ConversationKind.Joint -> ConversationKind.Joint
        ConversationKind.DirectMessage -> ConversationKind.DirectMessage
        ConversationKind.Task -> ConversationKind.Task
        ConversationKind.Channel,
        ConversationKind.Inbox,
        ConversationKind.System -> ConversationKind.Channel
    }

private fun HomeConversationRow.safeDisplayNameOrNull(
    additionalIdentityIds: Set<String> = emptySet()
): String? =
    conversationSafeDisplayTitleOrNull(name, headerIdentityIds() + additionalIdentityIds)
        ?.takeUnless { isGenericDisplayName(it, additionalIdentityIds) }

private fun HomeConversationRow.isGenericDisplayName(
    rawName: String = name,
    additionalIdentityIds: Set<String> = emptySet()
): Boolean {
    val candidate = conversationDisplayTitleCandidate(rawName) ?: return true
    if (conversationIdentityLikeTitle(candidate, headerIdentityIds() + additionalIdentityIds)) return true
    return candidate.equals(genericDisplayTitleFallback(), ignoreCase = true)
}

private fun HomeConversationRow.genericDisplayTitleFallback(): String =
    when (kind) {
        ConversationKind.DirectMessage -> "Direct Message"
        ConversationKind.Thread -> "Thread"
        ConversationKind.Channel,
        ConversationKind.Joint,
        ConversationKind.Inbox,
        ConversationKind.System,
        ConversationKind.Task -> "Channel"
    }

private fun HomeConversationRow.headerIdentityIds(): Set<String> =
    listOfNotNull(
        threadId.value,
        channelId?.value,
        thread?.streamChannelId?.value
    ).filter { it.isNotBlank() }.toSet()

private fun ConversationKind?.toDirectoryChannelType(): String =
    when (this) {
        ConversationKind.DirectMessage -> toWireChannelKindOrNull() ?: "dm"
        ConversationKind.Joint -> toWireChannelKindOrNull() ?: "joint"
        ConversationKind.Thread -> "thread"
        ConversationKind.Task -> RaftTaskConversationChannelKind
        ConversationKind.Channel,
        ConversationKind.Inbox,
        ConversationKind.System,
        null -> "channel"
    }

private fun String?.safeInboxDisplayNameOrNull(
    additionalIdentityIds: Set<String> = emptySet()
): String? =
    conversationSafeDisplayTitleOrNull(this, additionalIdentityIds)
        ?.takeUnless { candidate -> candidate.isGenericInboxDisplayName(additionalIdentityIds) }

private fun String.isGenericInboxDisplayName(additionalIdentityIds: Set<String>): Boolean {
    val candidate = conversationDisplayTitleCandidate(this) ?: return true
    if (conversationIdentityLikeTitle(candidate, additionalIdentityIds)) return true
    return candidate.equals("Channel", ignoreCase = true) ||
        candidate.equals("Thread", ignoreCase = true) ||
        candidate.equals("Direct Message", ignoreCase = true)
}
