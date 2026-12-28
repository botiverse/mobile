package build.raft.app.data

import androidx.compose.runtime.Immutable
import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberServerRef
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.model.ServerId
import build.raft.app.normalizedNonDmChannelTypeOrNull
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Replica-lag protection window for confirmed channel metadata writes (`PATCH /api/channels/:id`,
 * `POST /api/channels/:id/archive|unarchive`, realtime `channel:updated`, `sync/changes` channel
 * upserts), matching `HOME_REPLICA_LAG_GUARD`. Guards settle earlier as soon as a subsequent read
 * agrees with the confirmed field values.
 */
@RaftCoreInternalApi val DEFAULT_CHANNEL_METADATA_LAG_GUARD: Duration = 60.seconds

/** Process-wide key for one canonical non-DM channel, scoped to its server. */
@Immutable
@RaftCoreInternalApi data class ChannelEntityKey(
    val serverId: String,
    val channelId: String,
)

@RaftCoreInternalApi fun channelEntityKeyOrNull(serverId: String?, channelId: String?): ChannelEntityKey? {
    val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val cleanChannel = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return ChannelEntityKey(serverId = cleanServer, channelId = cleanChannel)
}

internal fun normalizedChannelEntityNameOrNull(raw: String?): String? =
    raw?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }

internal fun normalizedChannelEntityDescriptionOrNull(raw: String?): String? =
    raw?.trim()?.takeIf { it.isNotEmpty() }

internal fun normalizedChannelEntityBridgeProviderOrNull(raw: String?): String? =
    raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

internal fun canonicalChannelConversationKind(channelType: String): ConversationKind =
    if (channelType == "joint") ConversationKind.Joint else ConversationKind.Channel

internal fun canonicalChannelVisitorVisible(
    channelName: String,
    channelType: String,
    visitorVisible: Boolean,
): Boolean =
    if (channelType == "private" && !channelName.removePrefix("#").equals("all", ignoreCase = true)) {
        false
    } else {
        visitorVisible
    }

/**
 * Canonical, cross-surface channel metadata owned by [SharedChannelEntityStore] (`#proj-mobile:#778`,
 * mobile counterpart to web's `useStoredChannel(channelId)`).
 *
 * Strictly holds channel-intrinsic metadata (name, description, type/visibility, public-page
 * visibility, archive state, external/bridge/joint flags, announcement hint, membership/access
 * summaries). Deliberately excludes per-screen/transient fields such as last-message previews,
 * unread/mention counts, read-state watermarks, drafts, sidebar order/pins, viewer capabilities
 * (owned by [SharedChannelAuthorityStore]), announcement payloads, and conversion progress.
 */
@Immutable
@RaftCoreInternalApi data class CanonicalChannelEntity(
    val serverId: ServerId,
    val channelId: ChannelId,
    val name: String,
    val description: String? = null,
    /** Canonical wire type for non-DM channels: `"channel"`, `"private"`, or `"joint"`. */
    val channelType: String = "channel",
    val conversationKind: ConversationKind = canonicalChannelConversationKind(channelType),
    /** Canonical public-page readability flag (`visitorVisible` / `guestVisible`). */
    val visitorVisible: Boolean = false,
    val archived: Boolean = false,
    val hasExternalRelation: Boolean = false,
    val bridgeProvider: String? = null,
    val bridgeSyncProblem: RaftBridgeSyncProblem? = null,
    val bridgeSyncReason: RaftBridgeSyncReason? = null,
    val hasAnnouncement: Boolean = false,
    val jointChannelId: String? = null,
    val jointRole: String? = null,
    val jointPeerServerId: ServerId? = null,
    val jointPeerServerName: String? = null,
    val jointPeerServerSlug: String? = null,
    val jointPeerStatus: String? = null,
    val jointServers: List<MemberServerRef> = emptyList(),
    val activeJointServerIds: Set<String> = emptySet(),
    val jointBillingLocked: Boolean? = null,
    val jointOverLimitGraceEndsAt: String? = null,
    val externalFreezeAt: String? = null,
    val loungeAgentId: String? = null,
    val memberCount: Int? = null,
    val joined: Boolean? = null,
    val canAccess: Boolean? = null,
) {
    /** Compatibility alias matching `HomeChannelRow.guestVisible` / `ConversationSummary.guestVisible`. */
    val guestVisible: Boolean
        get() = visitorVisible

    val isPrivate: Boolean
        get() = channelType == "private"

    val isJoint: Boolean
        get() = channelType == "joint" || conversationKind == ConversationKind.Joint
}

/**
 * Partial confirmed metadata overlay held ONLY for channels that received a live mutation,
 * realtime `channel:updated`, or `sync/changes` upsert before any full channel entity was fetched
 * or seeded. Cleared automatically once a full [CanonicalChannelEntity] is ingested for the key.
 */
@Immutable
@RaftCoreInternalApi data class ChannelPendingPatchOverlay(
    val name: String? = null,
    val description: String? = null,
    val updateDescription: Boolean = false,
    val channelType: String? = null,
    val visitorVisible: Boolean? = null,
    val archived: Boolean? = null,
    val hasAnnouncement: Boolean? = null,
    val joined: Boolean? = null,
) {
    fun expectedVisitorVisibleFor(channelName: String): Boolean? =
        when {
            visitorVisible != null -> visitorVisible
            channelType == "private" && !channelName.removePrefix("#").equals("all", ignoreCase = true) -> false
            else -> null
        }
}

/**
 * Partial update applied to [SharedChannelEntityStore.applyPatch] from confirmed local mutations,
 * realtime `channel:updated`, or `GET /api/sync/changes` `channel` upserts.
 */
@RaftCoreInternalApi data class ChannelEntityPatch(
    val name: String? = null,
    val description: String? = null,
    val updateDescription: Boolean = false,
    val channelType: String? = null,
    val visitorVisible: Boolean? = null,
    val archived: Boolean? = null,
    val hasAnnouncement: Boolean? = null,
    val hasExternalRelation: Boolean? = null,
    val bridgeProvider: String? = null,
    val updateBridgeProvider: Boolean = false,
    val joined: Boolean? = null,
    val memberCount: Int? = null,
    val canAccess: Boolean? = null,
) {
    fun normalizedOrNull(): ChannelEntityPatch? {
        val cleanName = normalizedChannelEntityNameOrNull(name)
        val cleanDesc = if (updateDescription) normalizedChannelEntityDescriptionOrNull(description) else null
        val cleanType = channelType.normalizedNonDmChannelTypeOrNull()
        val cleanBridge = if (updateBridgeProvider) normalizedChannelEntityBridgeProviderOrNull(bridgeProvider) else null
        if (
            cleanName == null &&
            !updateDescription &&
            cleanType == null &&
            visitorVisible == null &&
            archived == null &&
            hasAnnouncement == null &&
            hasExternalRelation == null &&
            !updateBridgeProvider &&
            joined == null &&
            memberCount == null &&
            canAccess == null
        ) {
            return null
        }
        return ChannelEntityPatch(
            name = cleanName,
            description = cleanDesc,
            updateDescription = updateDescription,
            channelType = cleanType,
            visitorVisible = visitorVisible,
            archived = archived,
            hasAnnouncement = hasAnnouncement,
            hasExternalRelation = hasExternalRelation,
            bridgeProvider = cleanBridge,
            updateBridgeProvider = updateBridgeProvider,
            joined = joined,
            memberCount = memberCount,
            canAccess = canAccess,
        )
    }

    internal fun hasLagGuardedFields(): Boolean =
        name != null ||
            updateDescription ||
            channelType != null ||
            visitorVisible != null ||
            archived != null ||
            hasAnnouncement != null ||
            joined != null
}

/**
 * Monotonic request-start token captured BEFORE sending a channel HTTP read
 * (`GET /api/channels`, `GET /api/channels/:id`).
 *
 * - [observedSeq] orders overlapping requests so an older response settling later never overwrites
 *   a newer read or confirmed mutation.
 * - [globalEpoch] and [serverEpoch] fence against logout / account / environment switches and
 *   lost server access so in-flight responses settling afterward are dropped cleanly.
 */
@RaftCoreInternalApi data class ChannelEntityRequestToken(
    val serverId: String,
    val observedSeq: Long,
    val globalEpoch: Long,
    val serverEpoch: Long,
)

@Immutable
@RaftCoreInternalApi data class ChannelEntityStoreState(
    val byChannel: Map<ChannelEntityKey, CanonicalChannelEntity> = emptyMap(),
    val pendingPatches: Map<ChannelEntityKey, ChannelPendingPatchOverlay> = emptyMap(),
) {
    fun isEmpty(): Boolean = byChannel.isEmpty() && pendingPatches.isEmpty()

    fun touchedServerIds(): Set<String> {
        if (byChannel.isEmpty() && pendingPatches.isEmpty()) return emptySet()
        return buildSet {
            byChannel.keys.forEach { add(it.serverId) }
            pendingPatches.keys.forEach { add(it.serverId) }
        }
    }

    fun entityOf(serverId: String?, channelId: String?): CanonicalChannelEntity? {
        val key = channelEntityKeyOrNull(serverId, channelId) ?: return null
        return byChannel[key]
    }

    fun pendingPatchOf(serverId: String?, channelId: String?): ChannelPendingPatchOverlay? {
        val key = channelEntityKeyOrNull(serverId, channelId) ?: return null
        return pendingPatches[key]
    }

    fun forServer(serverId: String?): Map<String, CanonicalChannelEntity> {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyMap()
        if (byChannel.isEmpty()) return emptyMap()
        return buildMap {
            byChannel.forEach { (key, entity) ->
                if (key.serverId == cleanServerId) {
                    put(key.channelId, entity)
                }
            }
        }
    }

    fun pendingPatchesForServer(serverId: String?): Map<String, ChannelPendingPatchOverlay> {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyMap()
        if (pendingPatches.isEmpty()) return emptyMap()
        return buildMap {
            pendingPatches.forEach { (key, overlay) ->
                if (key.serverId == cleanServerId) {
                    put(key.channelId, overlay)
                }
            }
        }
    }

    companion object {
        val Empty: ChannelEntityStoreState = ChannelEntityStoreState()
    }
}

/**
 * Process-wide canonical channel entity store (`#proj-mobile:#778`), sibling to
 * [SharedChannelAuthorityStore].
 *
 * Invariants:
 * 1. **Keyed by `(serverId, channelId)`**: multi-server drawers and secondary Desktop/iPad windows
 *    never collide across servers.
 * 2. **Two-layer freshness**:
 *    - Layer 1 ([ChannelEntityRequestToken]): pre-HTTP monotonic `observedSeq` + `globalEpoch` /
 *      `serverEpoch` fencing rejects out-of-order HTTP responses and post-sign-out/post-removal
 *      stragglers; `removeChannel` tombstones pre-delete fetches so deleted channels cannot be
 *      resurrected.
 *    - Layer 2 (per-field monotonic lag guard): confirmed writes (`PATCH`, `archive`/`unarchive`,
 *      `channel:updated`, `sync/changes` upserts) hold their confirmed fields for up to
 *      [lagGuardDuration] (default 60s) against lagging read-replica fetches, settling early as
 *      soon as a subsequent read agrees.
 * 3. **Structural equality preservation**: re-ingesting identical data preserves object references
 *    and emits no new [state] value, keeping Compose recomposition narrow.
 */
@RaftCoreInternalApi class SharedChannelEntityStore(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val lagGuardDuration: Duration = DEFAULT_CHANNEL_METADATA_LAG_GUARD,
    private val logger: (String) -> Unit = {},
) {
    private data class StoredEntity(
        val entity: CanonicalChannelEntity,
        val observedSeq: Long,
    )

    private data class MetadataLagGuard(
        val name: String? = null,
        val description: String? = null,
        val updateDescription: Boolean = false,
        val channelType: String? = null,
        val visitorVisible: Boolean? = null,
        val archived: Boolean? = null,
        val hasAnnouncement: Boolean? = null,
        val joined: Boolean? = null,
        val armedAtSeq: Long,
        val recordedAt: TimeMark,
    ) {
        fun isExpired(duration: Duration): Boolean = recordedAt.elapsedNow() >= duration

        fun expectedVisitorVisibleFor(channelName: String): Boolean? =
            when {
                visitorVisible != null -> visitorVisible
                channelType == "private" && !channelName.removePrefix("#").equals("all", ignoreCase = true) -> false
                else -> null
            }

        fun settledBy(incoming: CanonicalChannelEntity, duration: Duration): Boolean {
            if (isExpired(duration)) return true
            val effectiveName = name ?: incoming.name
            val expectedVisitor = expectedVisitorVisibleFor(effectiveName)
            return (name == null || incoming.name == name) &&
                (!updateDescription || incoming.description == description) &&
                (channelType == null || incoming.channelType == channelType) &&
                (expectedVisitor == null || incoming.visitorVisible == expectedVisitor) &&
                (archived == null || incoming.archived == archived) &&
                (hasAnnouncement == null || incoming.hasAnnouncement == hasAnnouncement) &&
                (joined == null || incoming.joined == joined)
        }

        fun applyTo(entity: CanonicalChannelEntity): CanonicalChannelEntity {
            val nextName = name ?: entity.name
            val nextDescription = if (updateDescription) description else entity.description
            val nextType = channelType ?: entity.channelType
            val nextKind = canonicalChannelConversationKind(nextType)
            val nextVisitorVisible = expectedVisitorVisibleFor(nextName) ?: entity.visitorVisible
            val nextArchived = archived ?: entity.archived
            val nextHasAnnouncement = hasAnnouncement ?: entity.hasAnnouncement
            val nextJoined = joined ?: entity.joined
            if (
                nextName == entity.name &&
                nextDescription == entity.description &&
                nextType == entity.channelType &&
                nextKind == entity.conversationKind &&
                nextVisitorVisible == entity.visitorVisible &&
                nextArchived == entity.archived &&
                nextHasAnnouncement == entity.hasAnnouncement &&
                nextJoined == entity.joined
            ) {
                return entity
            }
            return entity.copy(
                name = nextName,
                description = nextDescription,
                channelType = nextType,
                conversationKind = nextKind,
                visitorVisible = nextVisitorVisible,
                archived = nextArchived,
                hasAnnouncement = nextHasAnnouncement,
                joined = nextJoined,
            )
        }

        fun mergedWith(
            patch: ChannelEntityPatch,
            existingEntityName: String?,
            armedAtSeq: Long,
            now: TimeMark,
        ): MetadataLagGuard {
            val nextName = patch.name ?: this.name
            val effectiveName = nextName ?: existingEntityName
            val nextType = patch.channelType ?: this.channelType
            val nextVisitorVisible =
                when {
                    patch.visitorVisible != null -> patch.visitorVisible
                    patch.channelType == "private" -> {
                        when {
                            effectiveName == null -> null
                            effectiveName.removePrefix("#").equals("all", ignoreCase = true) -> this.visitorVisible
                            else -> false
                        }
                    }
                    else -> this.visitorVisible
                }
            return MetadataLagGuard(
                name = nextName,
                description = if (patch.updateDescription) patch.description else this.description,
                updateDescription = this.updateDescription || patch.updateDescription,
                channelType = nextType,
                visitorVisible = nextVisitorVisible,
                archived = patch.archived ?: this.archived,
                hasAnnouncement = patch.hasAnnouncement ?: this.hasAnnouncement,
                joined = patch.joined ?: this.joined,
                armedAtSeq = armedAtSeq,
                recordedAt = now,
            )
        }

        fun toPendingOverlay(): ChannelPendingPatchOverlay =
            ChannelPendingPatchOverlay(
                name = name,
                description = description,
                updateDescription = updateDescription,
                channelType = channelType,
                visitorVisible = visitorVisible,
                archived = archived,
                hasAnnouncement = hasAnnouncement,
                joined = joined,
            )
    }

    private val lock = SynchronizedObject()
    private val storedByChannel = linkedMapOf<ChannelEntityKey, StoredEntity>()
    private val guardsByChannel = linkedMapOf<ChannelEntityKey, MetadataLagGuard>()
    private val tombstoneSeqByChannel = mutableMapOf<ChannelEntityKey, Long>()
    private val serverEpochs = mutableMapOf<String, Long>()
    private var globalEpoch: Long = 0L
    private var seqCounter: Long = 0L

    private val mutableState = MutableStateFlow(ChannelEntityStoreState.Empty)
    val state: StateFlow<ChannelEntityStoreState> = mutableState.asStateFlow()

    /** Captures monotonic request-start ordering and current reset epochs before an HTTP read. */
    fun beginRequest(serverId: String): ChannelEntityRequestToken =
        synchronized(lock) {
            val cleanServerId = serverId.trim()
            ChannelEntityRequestToken(
                serverId = cleanServerId,
                observedSeq = ++seqCounter,
                globalEpoch = globalEpoch,
                serverEpoch = serverEpochs[cleanServerId] ?: 0L,
            )
        }

    /**
     * Upserts a list of canonical channels from `GET /api/channels` (or `archived=include`)
     * guarded by [token]. Absent channels are preserved (archived channels, Agent Lounges, or
     * open channels outside the active list stay valid until explicitly removed or server-reset).
     */
    fun ingestServerChannels(
        token: ChannelEntityRequestToken,
        entities: Collection<CanonicalChannelEntity>,
    ): Boolean {
        val cleanServerId = token.serverId.trim().takeIf { it.isNotEmpty() } ?: return false
        if (entities.isEmpty()) return false
        return synchronized(lock) {
            if (!isTokenCurrentLocked(token, cleanServerId)) return@synchronized false
            ingestEntitiesLocked(cleanServerId, entities, token.observedSeq)
        }
    }

    /** Upserts a single channel entity from `GET /api/channels/:id` guarded by [token]. */
    fun ingestChannelDetail(
        token: ChannelEntityRequestToken,
        entity: CanonicalChannelEntity,
    ): Boolean = ingestServerChannels(token, listOf(entity))

    /**
     * Commits a brand-new full channel row returned by `POST /api/channels`: upserts the canonical
     * entity at a new monotonic seq AND arms the lag guard for its core created fields (deliberately
     * omitting unattested fields such as `hasAnnouncement = false`). Sparse mutation responses
     * (`PATCH /api/channels/:id`, `POST /api/channels/:id/unarchive`) must use [applyPatch] instead
     * so enriched metadata (`bridgeProvider`, `hasExternalRelation`, `jointServers`,
     * `hasAnnouncement`, `joined`) is never wiped.
     */
    fun ingestConfirmedChannel(
        serverId: ServerId,
        entity: CanonicalChannelEntity,
    ): Boolean {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return false
        val normalized = entity.normalizedForServer(cleanServerId) ?: return false
        val key = ChannelEntityKey(cleanServerId, normalized.channelId.value)
        return synchronized(lock) {
            tombstoneSeqByChannel.remove(key)
            val seq = ++seqCounter
            val now = timeSource.markNow()
            val stored = storedByChannel[key]
            val merged = mergeSupplementaryFields(incoming = normalized, existing = stored?.entity)
            val preserved = if (stored != null && stored.entity == merged) stored.entity else merged
            storedByChannel[key] = StoredEntity(entity = preserved, observedSeq = seq)
            guardsByChannel[key] =
                MetadataLagGuard(
                    name = preserved.name,
                    description = preserved.description,
                    updateDescription = true,
                    channelType = preserved.channelType,
                    visitorVisible = preserved.visitorVisible,
                    archived = preserved.archived,
                    hasAnnouncement = preserved.hasAnnouncement.takeIf { it },
                    joined = preserved.joined,
                    armedAtSeq = seq,
                    recordedAt = now,
                )
            publishSingleKeyChangeLocked(key = key, entity = preserved, pendingOverlay = null)
            true
        }
    }

    /**
     * Applies a confirmed partial metadata update (own settings mutation, realtime
     * `channel:updated`, or `sync/changes` channel upsert). Updates the stored entity immediately
     * when present (or records a [ChannelPendingPatchOverlay] when not yet fetched) and arms/merges
     * the per-field [lagGuardDuration] replica-lag guard.
     */
    fun applyPatch(
        serverId: ServerId,
        channelId: ChannelId,
        patch: ChannelEntityPatch,
    ): Boolean {
        val key = channelEntityKeyOrNull(serverId.value, channelId.value) ?: return false
        val normalized = patch.normalizedOrNull() ?: return false
        return synchronized(lock) {
            if (key in tombstoneSeqByChannel) return@synchronized false
            val seq = ++seqCounter
            val now = timeSource.markNow()
            val stored = storedByChannel[key]
            val existingGuard = guardsByChannel[key]?.takeUnless { it.isExpired(lagGuardDuration) }
            val nextGuard =
                if (normalized.hasLagGuardedFields()) {
                    (
                        existingGuard?.mergedWith(normalized, stored?.entity?.name, seq, now)
                            ?: MetadataLagGuard(armedAtSeq = seq, recordedAt = now)
                                .mergedWith(normalized, stored?.entity?.name, seq, now)
                        ).also { guardsByChannel[key] = it }
                } else {
                    existingGuard
                }
            if (stored != null) {
                val updated = applyPatchToEntity(stored.entity, normalized)
                val preserved = if (updated == stored.entity) stored.entity else updated
                storedByChannel[key] = StoredEntity(entity = preserved, observedSeq = seq)
                publishSingleKeyChangeLocked(key = key, entity = preserved, pendingOverlay = null)
            } else if (nextGuard != null) {
                publishSingleKeyChangeLocked(
                    key = key,
                    entity = null,
                    pendingOverlay = nextGuard.toPendingOverlay(),
                )
            } else {
                return@synchronized false
            }
            true
        }
    }

    /**
     * Removes an explicitly deleted channel (`DELETE /api/channels/:id`) and records a tombstone
     * seq so any in-flight HTTP fetch started prior to the removal cannot resurrect it.
     */
    fun removeChannel(serverId: ServerId, channelId: ChannelId): Boolean {
        val key = channelEntityKeyOrNull(serverId.value, channelId.value) ?: return false
        return synchronized(lock) {
            val seq = ++seqCounter
            tombstoneSeqByChannel[key] = seq
            removeChannelStateLocked(key)
        }
    }

    /**
     * Soft-evicts a channel reported as `op: "delete"` by `GET /api/sync/changes` WITHOUT arming a
     * hard tombstone, and preserves already-archived channels (`archived == true`).
     *
     * On `botiverse/slock`, `sync/changes` builds its channel table from `listHumanChannelItems`
     * (active channels only), so archiving a channel also emits `{ entity: "channel", op: "delete" }`.
     * Skipping already-archived channels keeps archived headers/pickers intact, and omitting a
     * permanent tombstone ensures a subsequent realtime `channel:updated` unarchive is never dropped.
     */
    fun evictIfUnarchived(serverId: ServerId, channelId: ChannelId): Boolean {
        val key = channelEntityKeyOrNull(serverId.value, channelId.value) ?: return false
        return synchronized(lock) {
            val stored = storedByChannel[key]
            val activeGuard = guardsByChannel[key]?.takeUnless { it.isExpired(lagGuardDuration) }
            if (stored?.entity?.archived == true || activeGuard?.archived == true) {
                return@synchronized false
            }
            removeChannelStateLocked(key)
        }
    }

    private fun removeChannelStateLocked(key: ChannelEntityKey): Boolean {
        val removedStored = storedByChannel.remove(key) != null
        val removedGuard = guardsByChannel.remove(key) != null
        val current = mutableState.value
        val inPublicEntities = key in current.byChannel
        val inPublicPending = key in current.pendingPatches
        if (inPublicEntities || inPublicPending) {
            val nextEntities =
                if (inPublicEntities) {
                    LinkedHashMap(current.byChannel).apply { remove(key) }
                } else {
                    current.byChannel
                }
            val nextPending =
                if (inPublicPending) {
                    LinkedHashMap(current.pendingPatches).apply { remove(key) }
                } else {
                    current.pendingPatches
                }
            mutableState.value = ChannelEntityStoreState(byChannel = nextEntities, pendingPatches = nextPending)
        }
        return removedStored || removedGuard || inPublicEntities || inPublicPending
    }

    /**
     * Hydrates cold-start offline rows at `observedSeq = 0L` so the first network read or live
     * patch always supersedes them. When [onlyIfAbsent] is true (default), existing in-memory
     * entities are never overwritten; active lag guards still overlay seeded rows and tombstoned
     * channels are skipped.
     */
    fun seedOffline(
        serverId: ServerId,
        entities: Collection<CanonicalChannelEntity>,
        onlyIfAbsent: Boolean = true,
    ): Boolean {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return false
        if (entities.isEmpty()) return false
        return synchronized(lock) {
            var nextPublicByChannel: MutableMap<ChannelEntityKey, CanonicalChannelEntity>? = null
            var nextPublicPending: MutableMap<ChannelEntityKey, ChannelPendingPatchOverlay>? = null
            var anyAccepted = false
            for (raw in entities) {
                val normalized = raw.normalizedForServer(cleanServerId) ?: continue
                val key = ChannelEntityKey(cleanServerId, normalized.channelId.value)
                if (key in tombstoneSeqByChannel) continue
                val existing = storedByChannel[key]
                if (existing != null && (onlyIfAbsent || existing.observedSeq > 0L)) continue
                val guard = guardsByChannel[key]?.takeUnless { it.isExpired(lagGuardDuration) }
                if (guardsByChannel[key] != null && guard == null) {
                    guardsByChannel.remove(key)
                }
                val overlaid = guard?.applyTo(normalized) ?: normalized
                val preserved = if (existing != null && existing.entity == overlaid) existing.entity else overlaid
                storedByChannel[key] = StoredEntity(entity = preserved, observedSeq = 0L)
                anyAccepted = true
                val currentEntity = mutableState.value.byChannel[key]
                if (currentEntity !== preserved) {
                    if (nextPublicByChannel == null) {
                        nextPublicByChannel = LinkedHashMap(mutableState.value.byChannel)
                    }
                    nextPublicByChannel[key] = preserved
                }
                if (key in mutableState.value.pendingPatches) {
                    if (nextPublicPending == null) {
                        nextPublicPending = LinkedHashMap(mutableState.value.pendingPatches)
                    }
                    nextPublicPending.remove(key)
                }
            }
            if (nextPublicByChannel != null || nextPublicPending != null) {
                mutableState.value =
                    ChannelEntityStoreState(
                        byChannel = nextPublicByChannel ?: mutableState.value.byChannel,
                        pendingPatches = nextPublicPending ?: mutableState.value.pendingPatches,
                    )
            }
            anyAccepted
        }
    }

    fun entityOf(serverId: String?, channelId: String?): CanonicalChannelEntity? =
        mutableState.value.entityOf(serverId, channelId)

    fun pendingPatchOf(serverId: String?, channelId: String?): ChannelPendingPatchOverlay? =
        mutableState.value.pendingPatchOf(serverId, channelId)

    fun observeChannel(serverId: String?, channelId: String?): Flow<CanonicalChannelEntity?> {
        val key = channelEntityKeyOrNull(serverId, channelId)
        return state
            .map { current -> if (key == null) null else current.byChannel[key] }
            .distinctUntilChanged()
    }

    fun observeServer(serverId: String?): Flow<Map<String, CanonicalChannelEntity>> {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        return state
            .map { current -> if (cleanServerId == null) emptyMap() else current.forServer(cleanServerId) }
            .distinctUntilChanged()
    }

    /**
     * Overlays any active lag-guarded metadata held by this store onto [row] for callers still
     * projecting [HomeChannelRow] snapshots during migration.
     */
    fun applyFreshnessOverlay(serverId: ServerId, row: HomeChannelRow): HomeChannelRow {
        val key = channelEntityKeyOrNull(serverId.value, row.channelId.value) ?: return row
        val guard =
            synchronized(lock) {
                val active = guardsByChannel[key] ?: return@synchronized null
                if (active.isExpired(lagGuardDuration)) {
                    guardsByChannel.remove(key)
                    null
                } else {
                    active
                }
            } ?: return row
        val nextName = guard.name ?: row.name
        val nextSubtitle = if (guard.updateDescription) guard.description else row.subtitle
        val nextType = guard.channelType ?: row.channelType
        val nextKind =
            when (guard.channelType) {
                "joint" -> ConversationKind.Joint
                "channel",
                "private" -> ConversationKind.Channel
                else -> row.kind
            }
        val nextGuestVisible = guard.expectedVisitorVisibleFor(nextName) ?: row.guestVisible
        val nextArchived = guard.archived ?: row.archived
        val nextHasAnnouncement = guard.hasAnnouncement ?: row.hasAnnouncement
        val nextJoined = guard.joined ?: row.joined
        if (
            nextName == row.name &&
            nextSubtitle == row.subtitle &&
            nextType == row.channelType &&
            nextKind == row.kind &&
            nextGuestVisible == row.guestVisible &&
            nextArchived == row.archived &&
            nextHasAnnouncement == row.hasAnnouncement &&
            nextJoined == row.joined
        ) {
            return row
        }
        return row.copy(
            name = nextName,
            subtitle = nextSubtitle,
            channelType = nextType,
            kind = nextKind,
            guestVisible = nextGuestVisible,
            archived = nextArchived,
            hasAnnouncement = nextHasAnnouncement,
            joined = nextJoined,
        )
    }

    /**
     * Overlays any active lag-guarded metadata held by this store onto a non-DM
     * [ConversationSummary]. DMs and reply threads are returned untouched.
     */
    fun applyFreshnessOverlay(serverId: ServerId, summary: ConversationSummary): ConversationSummary {
        if (
            summary.kind == ConversationKind.DirectMessage ||
            summary.kind == ConversationKind.Thread ||
            summary.channelType.equals("dm", ignoreCase = true) ||
            summary.thread != null
        ) {
            return summary
        }
        val key = channelEntityKeyOrNull(serverId.value, summary.channelId?.value) ?: return summary
        val guard =
            synchronized(lock) {
                val active = guardsByChannel[key] ?: return@synchronized null
                if (active.isExpired(lagGuardDuration)) {
                    guardsByChannel.remove(key)
                    null
                } else {
                    active
                }
            } ?: return summary
        val nextName = guard.name ?: summary.name
        val nextSubtitle = if (guard.updateDescription) guard.description else summary.subtitle
        val nextType = guard.channelType ?: summary.channelType
        val nextKind =
            when (guard.channelType) {
                "joint" -> ConversationKind.Joint
                "channel",
                "private" -> ConversationKind.Channel
                else -> summary.kind
            }
        val nextGuestVisible = guard.expectedVisitorVisibleFor(nextName) ?: summary.guestVisible
        val nextArchived = guard.archived ?: summary.archived
        val nextHasAnnouncement = guard.hasAnnouncement ?: summary.hasAnnouncement
        val nextJoined = guard.joined ?: summary.joined
        if (
            nextName == summary.name &&
            nextSubtitle == summary.subtitle &&
            nextType == summary.channelType &&
            nextKind == summary.kind &&
            nextGuestVisible == summary.guestVisible &&
            nextArchived == summary.archived &&
            nextHasAnnouncement == summary.hasAnnouncement &&
            nextJoined == summary.joined
        ) {
            return summary
        }
        return summary.copy(
            name = nextName,
            subtitle = nextSubtitle,
            channelType = nextType,
            kind = nextKind,
            guestVisible = nextGuestVisible,
            archived = nextArchived,
            hasAnnouncement = nextHasAnnouncement,
            joined = nextJoined,
        )
    }

    /**
     * Drops all stored entities, guards, pending patches, and tombstones for [serverId] and bumps
     * its server reset epoch so in-flight reads started before the reset cannot repopulate it.
     */
    fun resetServer(serverId: String) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            serverEpochs[cleanServerId] = (serverEpochs[cleanServerId] ?: 0L) + 1L
            storedByChannel.keys.removeAll { it.serverId == cleanServerId }
            guardsByChannel.keys.removeAll { it.serverId == cleanServerId }
            tombstoneSeqByChannel.keys.removeAll { it.serverId == cleanServerId }
            val current = mutableState.value
            val hasEntities = current.byChannel.keys.any { it.serverId == cleanServerId }
            val hasPending = current.pendingPatches.keys.any { it.serverId == cleanServerId }
            if (hasEntities || hasPending) {
                val nextEntities =
                    if (hasEntities) {
                        current.byChannel.filterKeys { it.serverId != cleanServerId }
                    } else {
                        current.byChannel
                    }
                val nextPending =
                    if (hasPending) {
                        current.pendingPatches.filterKeys { it.serverId != cleanServerId }
                    } else {
                        current.pendingPatches
                    }
                mutableState.value = ChannelEntityStoreState(byChannel = nextEntities, pendingPatches = nextPending)
            }
        }
        logger("channel_entity_reset_server serverId=$cleanServerId")
    }

    /**
     * Drops all stored channel entities across all servers (logout, account switch, environment
     * switch) and bumps [globalEpoch] so in-flight reads from the prior session are rejected.
     */
    fun clear() {
        synchronized(lock) {
            globalEpoch += 1L
            serverEpochs.clear()
            storedByChannel.clear()
            guardsByChannel.clear()
            tombstoneSeqByChannel.clear()
            if (mutableState.value != ChannelEntityStoreState.Empty) {
                mutableState.value = ChannelEntityStoreState.Empty
            }
        }
        logger("channel_entity_clear_all")
    }

    private fun isTokenCurrentLocked(token: ChannelEntityRequestToken, cleanServerId: String): Boolean =
        token.globalEpoch == globalEpoch && token.serverEpoch == (serverEpochs[cleanServerId] ?: 0L)

    private fun ingestEntitiesLocked(
        cleanServerId: String,
        entities: Collection<CanonicalChannelEntity>,
        observedSeq: Long,
    ): Boolean {
        var nextPublicByChannel: MutableMap<ChannelEntityKey, CanonicalChannelEntity>? = null
        var nextPublicPending: MutableMap<ChannelEntityKey, ChannelPendingPatchOverlay>? = null
        var anyAccepted = false
        for (raw in entities) {
            val normalized = raw.normalizedForServer(cleanServerId) ?: continue
            val key = ChannelEntityKey(cleanServerId, normalized.channelId.value)
            val tombstoneSeq = tombstoneSeqByChannel[key]
            if (tombstoneSeq != null) {
                if (observedSeq <= tombstoneSeq) continue
                tombstoneSeqByChannel.remove(key)
            }
            val stored = storedByChannel[key]
            if (stored != null && stored.observedSeq > observedSeq) continue
            val mergedIncoming = mergeSupplementaryFields(incoming = normalized, existing = stored?.entity)
            val guard = guardsByChannel[key]
            val finalEntity: CanonicalChannelEntity
            val effectiveObservedSeq: Long
            if (guard != null) {
                if (guard.isExpired(lagGuardDuration)) {
                    guardsByChannel.remove(key)
                    finalEntity = mergedIncoming
                    effectiveObservedSeq = observedSeq
                } else if (observedSeq > guard.armedAtSeq && guard.settledBy(mergedIncoming, lagGuardDuration)) {
                    guardsByChannel.remove(key)
                    finalEntity = mergedIncoming
                    effectiveObservedSeq = observedSeq
                } else {
                    finalEntity = guard.applyTo(mergedIncoming)
                    effectiveObservedSeq = maxOf(observedSeq, guard.armedAtSeq)
                }
            } else {
                finalEntity = mergedIncoming
                effectiveObservedSeq = observedSeq
            }
            if (stored != null && stored.observedSeq == effectiveObservedSeq && stored.entity == finalEntity) continue
            val preserved = if (stored != null && stored.entity == finalEntity) stored.entity else finalEntity
            storedByChannel[key] = StoredEntity(entity = preserved, observedSeq = effectiveObservedSeq)
            anyAccepted = true
            val currentPublic = mutableState.value.byChannel[key]
            if (currentPublic !== preserved) {
                if (nextPublicByChannel == null) {
                    nextPublicByChannel = LinkedHashMap(mutableState.value.byChannel)
                }
                nextPublicByChannel[key] = preserved
            }
            if (key in mutableState.value.pendingPatches) {
                if (nextPublicPending == null) {
                    nextPublicPending = LinkedHashMap(mutableState.value.pendingPatches)
                }
                nextPublicPending.remove(key)
            }
        }
        if (nextPublicByChannel != null || nextPublicPending != null) {
            mutableState.value =
                ChannelEntityStoreState(
                    byChannel = nextPublicByChannel ?: mutableState.value.byChannel,
                    pendingPatches = nextPublicPending ?: mutableState.value.pendingPatches,
                )
        }
        return anyAccepted
    }

    private fun publishSingleKeyChangeLocked(
        key: ChannelEntityKey,
        entity: CanonicalChannelEntity?,
        pendingOverlay: ChannelPendingPatchOverlay?,
    ) {
        val current = mutableState.value
        val currentEntity = current.byChannel[key]
        val currentPending = current.pendingPatches[key]
        val entityChanged = entity !== currentEntity
        val pendingChanged = pendingOverlay != currentPending
        if (!entityChanged && !pendingChanged) return
        val nextEntities =
            if (entityChanged) {
                LinkedHashMap(current.byChannel).apply {
                    if (entity != null) put(key, entity) else remove(key)
                }
            } else {
                current.byChannel
            }
        val nextPending =
            if (pendingChanged) {
                LinkedHashMap(current.pendingPatches).apply {
                    if (pendingOverlay != null) put(key, pendingOverlay) else remove(key)
                }
            } else {
                current.pendingPatches
            }
        mutableState.value = ChannelEntityStoreState(byChannel = nextEntities, pendingPatches = nextPending)
    }

    private fun mergeSupplementaryFields(
        incoming: CanonicalChannelEntity,
        existing: CanonicalChannelEntity?,
    ): CanonicalChannelEntity {
        if (existing == null) return incoming
        val nextMemberCount = incoming.memberCount ?: existing.memberCount
        val nextJoined = incoming.joined ?: existing.joined
        val nextCanAccess = incoming.canAccess ?: existing.canAccess
        if (
            nextMemberCount == incoming.memberCount &&
            nextJoined == incoming.joined &&
            nextCanAccess == incoming.canAccess
        ) {
            return incoming
        }
        return incoming.copy(
            memberCount = nextMemberCount,
            joined = nextJoined,
            canAccess = nextCanAccess,
        )
    }

    private fun applyPatchToEntity(
        entity: CanonicalChannelEntity,
        patch: ChannelEntityPatch,
    ): CanonicalChannelEntity {
        val nextName = patch.name ?: entity.name
        val nextDescription = if (patch.updateDescription) patch.description else entity.description
        val nextType = patch.channelType ?: entity.channelType
        val nextKind = canonicalChannelConversationKind(nextType)
        val nextVisitorVisible =
            when {
                patch.visitorVisible != null -> patch.visitorVisible
                patch.channelType == "private" && !nextName.removePrefix("#").equals("all", ignoreCase = true) -> false
                else -> entity.visitorVisible
            }
        val nextArchived = patch.archived ?: entity.archived
        val nextHasAnnouncement = patch.hasAnnouncement ?: entity.hasAnnouncement
        val nextHasExternalRelation = patch.hasExternalRelation ?: entity.hasExternalRelation
        val nextBridgeProvider = if (patch.updateBridgeProvider) patch.bridgeProvider else entity.bridgeProvider
        val nextJoined = patch.joined ?: entity.joined
        val nextMemberCount = patch.memberCount ?: entity.memberCount
        val nextCanAccess = patch.canAccess ?: entity.canAccess
        if (
            nextName == entity.name &&
            nextDescription == entity.description &&
            nextType == entity.channelType &&
            nextKind == entity.conversationKind &&
            nextVisitorVisible == entity.visitorVisible &&
            nextArchived == entity.archived &&
            nextHasAnnouncement == entity.hasAnnouncement &&
            nextHasExternalRelation == entity.hasExternalRelation &&
            nextBridgeProvider == entity.bridgeProvider &&
            nextJoined == entity.joined &&
            nextMemberCount == entity.memberCount &&
            nextCanAccess == entity.canAccess
        ) {
            return entity
        }
        return entity.copy(
            name = nextName,
            description = nextDescription,
            channelType = nextType,
            conversationKind = nextKind,
            visitorVisible = nextVisitorVisible,
            archived = nextArchived,
            hasAnnouncement = nextHasAnnouncement,
            hasExternalRelation = nextHasExternalRelation,
            bridgeProvider = nextBridgeProvider,
            joined = nextJoined,
            memberCount = nextMemberCount,
            canAccess = nextCanAccess,
        )
    }
}

private fun CanonicalChannelEntity.normalizedForServer(cleanServerId: String): CanonicalChannelEntity? {
    if (serverId.value.trim() != cleanServerId) return null
    val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return null
    val cleanName = normalizedChannelEntityNameOrNull(name) ?: return null
    val cleanType =
        when {
            conversationKind == ConversationKind.DirectMessage || conversationKind == ConversationKind.Thread -> return null
            channelType.equals("dm", ignoreCase = true) ||
                channelType.equals("thread", ignoreCase = true) ||
                channelType.equals("task", ignoreCase = true) -> return null
            conversationKind == ConversationKind.Joint -> "joint"
            else -> channelType.normalizedNonDmChannelTypeOrNull() ?: "channel"
        }
    val cleanKind = canonicalChannelConversationKind(cleanType)
    val cleanDescription = normalizedChannelEntityDescriptionOrNull(description)
    val cleanBridgeProvider = normalizedChannelEntityBridgeProviderOrNull(bridgeProvider)
    val cleanVisitorVisible = canonicalChannelVisitorVisible(cleanName, cleanType, visitorVisible)
    if (
        serverId.value == cleanServerId &&
        channelId.value == cleanChannelId &&
        name == cleanName &&
        description == cleanDescription &&
        channelType == cleanType &&
        conversationKind == cleanKind &&
        visitorVisible == cleanVisitorVisible &&
        bridgeProvider == cleanBridgeProvider
    ) {
        return this
    }
    return copy(
        serverId = ServerId(cleanServerId),
        channelId = ChannelId(cleanChannelId),
        name = cleanName,
        description = cleanDescription,
        channelType = cleanType,
        conversationKind = cleanKind,
        visitorVisible = cleanVisitorVisible,
        bridgeProvider = cleanBridgeProvider,
    )
}

/** Converts a non-DM [HomeChannelRow] into a [CanonicalChannelEntity], or `null` for non-channels. */
@RaftCoreInternalApi fun HomeChannelRow.toCanonicalChannelEntity(serverId: ServerId): CanonicalChannelEntity? {
    val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return null
    if (kind == ConversationKind.DirectMessage || kind == ConversationKind.Thread) return null
    val rawType = channelType?.trim()
    if (
        rawType.equals("dm", ignoreCase = true) ||
        rawType.equals("thread", ignoreCase = true) ||
        rawType.equals("task", ignoreCase = true)
    ) {
        return null
    }
    val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return null
    val cleanName = normalizedChannelEntityNameOrNull(name) ?: return null
    val resolvedType =
        if (kind == ConversationKind.Joint) {
            "joint"
        } else {
            rawType.normalizedNonDmChannelTypeOrNull() ?: "channel"
        }
    return CanonicalChannelEntity(
        serverId = ServerId(cleanServerId),
        channelId = ChannelId(cleanChannelId),
        name = cleanName,
        description = normalizedChannelEntityDescriptionOrNull(subtitle),
        channelType = resolvedType,
        conversationKind = canonicalChannelConversationKind(resolvedType),
        visitorVisible = canonicalChannelVisitorVisible(cleanName, resolvedType, guestVisible),
        archived = archived,
        hasExternalRelation = hasExternalRelation,
        bridgeProvider = normalizedChannelEntityBridgeProviderOrNull(bridgeProvider),
        bridgeSyncProblem = bridgeSyncProblem,
        bridgeSyncReason = bridgeSyncReason,
        hasAnnouncement = hasAnnouncement,
        jointChannelId = jointChannelId?.takeIf { it.isNotBlank() },
        jointRole = jointRole?.takeIf { it.isNotBlank() },
        jointPeerServerId = jointPeerServerId,
        jointPeerServerName = jointPeerServerName?.takeIf { it.isNotBlank() },
        jointPeerServerSlug = jointPeerServerSlug?.takeIf { it.isNotBlank() },
        jointPeerStatus = jointPeerStatus?.takeIf { it.isNotBlank() },
        jointServers = jointServers,
        activeJointServerIds = activeJointServerIds,
        jointBillingLocked = jointBillingLocked,
        jointOverLimitGraceEndsAt = jointOverLimitGraceEndsAt?.takeIf { it.isNotBlank() },
        externalFreezeAt = externalFreezeAt?.takeIf { it.isNotBlank() },
        loungeAgentId = loungeAgentId?.takeIf { it.isNotBlank() },
        memberCount = memberCount,
        joined = joined,
    )
}

/** Converts a non-DM [ConversationSummary] into a [CanonicalChannelEntity], or `null` for DMs/threads. */
@RaftCoreInternalApi fun ConversationSummary.toCanonicalChannelEntity(serverId: ServerId): CanonicalChannelEntity? {
    val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return null
    if (
        kind == ConversationKind.DirectMessage ||
        kind == ConversationKind.Thread ||
        thread != null
    ) {
        return null
    }
    val rawType = channelType?.trim()
    if (
        rawType.equals("dm", ignoreCase = true) ||
        rawType.equals("thread", ignoreCase = true) ||
        rawType.equals("task", ignoreCase = true)
    ) {
        return null
    }
    val cleanChannelId = channelId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val cleanName = normalizedChannelEntityNameOrNull(name) ?: return null
    val resolvedType =
        if (kind == ConversationKind.Joint) {
            "joint"
        } else {
            rawType.normalizedNonDmChannelTypeOrNull() ?: "channel"
        }
    return CanonicalChannelEntity(
        serverId = ServerId(cleanServerId),
        channelId = ChannelId(cleanChannelId),
        name = cleanName,
        description = normalizedChannelEntityDescriptionOrNull(subtitle),
        channelType = resolvedType,
        conversationKind = canonicalChannelConversationKind(resolvedType),
        visitorVisible = canonicalChannelVisitorVisible(cleanName, resolvedType, guestVisible),
        archived = archived,
        hasExternalRelation = hasExternalRelation,
        bridgeProvider = normalizedChannelEntityBridgeProviderOrNull(bridgeProvider),
        bridgeSyncProblem = bridgeSyncProblem,
        bridgeSyncReason = bridgeSyncReason,
        hasAnnouncement = hasAnnouncement,
        jointChannelId = jointChannelId?.takeIf { it.isNotBlank() },
        jointRole = jointRole?.takeIf { it.isNotBlank() },
        jointPeerServerId = jointPeerServerId,
        jointPeerServerName = jointPeerServerName?.takeIf { it.isNotBlank() },
        jointPeerServerSlug = jointPeerServerSlug?.takeIf { it.isNotBlank() },
        jointPeerStatus = jointPeerStatus?.takeIf { it.isNotBlank() },
        jointServers = jointServers,
        activeJointServerIds = activeJointServerIds,
        jointBillingLocked = jointBillingLocked,
        jointOverLimitGraceEndsAt = jointOverLimitGraceEndsAt?.takeIf { it.isNotBlank() },
        externalFreezeAt = externalFreezeAt?.takeIf { it.isNotBlank() },
        loungeAgentId = loungeAgentId?.takeIf { it.isNotBlank() },
        memberCount = memberCount,
        joined = if (membershipKnown) joined else null,
    )
}

/** Converts a non-DM [HomeChannelWireDto] into a [CanonicalChannelEntity], or `null` for DMs/threads/tasks. */
@RaftCoreInternalApi fun HomeChannelWireDto.toCanonicalChannelEntity(serverId: ServerId): CanonicalChannelEntity? {
    val cleanType = type.trim()
    if (
        cleanType.equals("dm", ignoreCase = true) ||
        cleanType.equals("thread", ignoreCase = true) ||
        cleanType.equals("task", ignoreCase = true)
    ) {
        return null
    }
    return toChannelRow().toCanonicalChannelEntity(serverId)
}
