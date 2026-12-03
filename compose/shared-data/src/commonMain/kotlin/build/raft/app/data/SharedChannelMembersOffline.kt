package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ChannelExternalMemberProfile
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * A channel's (or a reply thread's, which is its own channel) member list as stored offline (artin:
 * everything fetched is stored locally): the rows only. Never stored: the slice's permission flags
 * (`canAddMembers` / `canRemoveMembers`), a member's `canChangeChannelRole` / `canRemoveFromChannel`, presence and agent liveness
 * (live facts), created-agent lists. A stand-in built from it grants no management action.
 */
@Serializable
@RaftCoreInternalApi data class StoredChannelMembers(
    val members: List<MemberProfile> = emptyList(),
    val externalMembers: List<ChannelExternalMemberProfile> = emptyList(),
)

@RaftCoreInternalApi const val ChannelMembersOfflineMaxMembers = 500

@RaftCoreInternalApi val ChannelMembersResourceSpec: RaftOfflineResourceSpec<String, StoredChannelMembers> =
    RaftOfflineResourceSpec(
        name = "channel_members",
        version = 1,
        serializer = StoredChannelMembers.serializer(),
        paramsId = { channelId -> channelId },
        // The channels / threads opened recently, per account (every server).
        maxEntriesPerAccount = 64,
        maxBytesPerEntry = 1024 * 1024,
        fit = { record ->
            record.copy(
                members = record.members.take(ChannelMembersOfflineMaxMembers),
                externalMembers = record.externalMembers.take(ChannelMembersOfflineMaxMembers),
            )
        },
    )

/** The stored rows of [slice] (see [StoredChannelMembers] for what never leaves memory). */
@RaftCoreInternalApi fun SharedServerChannelMembersSlice.toStoredChannelMembers(): StoredChannelMembers =
    StoredChannelMembers(
        members =
            members.map { member ->
                member.copy(
                    presence = Presence.Offline,
                    agentStatus = null,
                    agentReadiness = null,
                    lastRuntimeErrorSpawnFailureReason = null,
                    lastRuntimeErrorMessage = null,
                    agentDeliveryHold = null,
                    agentRunningWorkers = null,
                    agentServiceTier = null,
                    agentAppliedReasoningEffort = null,
                    canChangeChannelRole = null,
                    canRemoveFromChannel = null,
                    createdAgents = emptyList(),
                )
            },
        externalMembers = externalMembers,
    )

/**
 * The stored channel member lists: a mirror of the members store's loaded channel slices (after a load, a
 * confirmed add / remove, a realtime removal), and the read-only stand-in a channel with nothing in memory
 * shows while its members load. Lost access to a channel drops its copy ([forget]); lost access to a server
 * wipes every offline resource of it (AccountLocalData).
 */
@RaftCoreInternalApi class SharedChannelMembersOffline(
    private val resource: RaftOfflineResource<String, StoredChannelMembers>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    /** At most one mirror pass per this period (a burst of patches is one write per channel). */
    private val mirrorPeriodMillis: Long = 1_000L,
    private val logger: (String) -> Unit = {},
) {
    private val lock = SynchronizedObject()

    // Per following store: hash of each channel's rows as that store last stored them (not the rows: memory
    // stays small). Per store, so one store's unchanged copy never overwrites another store's newer one.
    private val followers = mutableListOf<MutableMap<SharedServerChannelMembersScope, Int>>()

    // Channels the server refused (lost access): no store mirrors them until a fresh answer re-opens them.
    private val blocked = mutableSetOf<SharedServerChannelMembersScope>()

    /** Now, on the offline cache's clock: taken when a members request starts ([SharedServerChannelMembersSlice.offlineAnswerStamp]). */
    fun now(): Long = resource.fetchStarted()

    /**
     * A member left / was removed from [serverId] (realtime): every stored list of [accountId] there loses
     * them, whether or not the list is in memory (in the background).
     */
    fun removeMemberEverywhere(accountId: String, serverId: String, memberId: String, memberKind: build.raft.app.model.MemberKind?) {
        val member = memberId.trim().takeIf { it.isNotEmpty() } ?: return
        scope.launch {
            try {
                resource.updateEach(accountId, serverId) { stored ->
                    stored.copy(members = stored.members.filterNot { it.id.value.trim() == member && (memberKind == null || it.kind == memberKind) })
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                logger("channel_members_offline_remove_member result=failure type=${error::class.simpleName}")
            }
        }
    }

    /** The channels of [serverId] with a stored list of [accountId] under [environmentId]. */
    suspend fun storedChannelIds(environmentId: String, accountId: String, serverId: String): List<String> =
        resource.storedParamsIds(environmentId, accountId, serverId)

    suspend fun read(scope: SharedServerChannelMembersScope): StoredChannelMembers? {
        val key = key(scope, mintedAt = null) ?: return null
        return resource.read(key)
    }

    /**
     * The channel is gone for this account (lost permission / not found): its copy goes, and no store
     * (another shell may still hold the old rows) mirrors it again until [reopen].
     */
    suspend fun forget(scope: SharedServerChannelMembersScope) {
        synchronized(lock) {
            blocked += scope
            followers.forEach { it -= scope }
        }
        val key = key(scope, mintedAt = null) ?: return
        resource.remove(key)
    }

    /** A fresh answer for the channel arrived: it may be mirrored again. */
    fun reopen(scope: SharedServerChannelMembersScope) {
        synchronized(lock) { blocked -= scope }
    }

    /** Lost access to [serverId]: its rows go with the offline wipe; what every store stored is forgotten. */
    fun forgetServer(serverId: String) {
        synchronized(lock) { followers.forEach { hashes -> hashes.keys.removeAll { it.serverId == serverId } } }
    }

    /**
     * Mirrors one store's slices (read through [current] when [changes] signals): every Loaded slice whose
     * rows changed in that store is stored; an empty one drops its copy. Slices that are loading / failed /
     * stand-ins are not touched.
     */
    fun follow(
        changes: Flow<*>,
        current: () -> Map<SharedServerChannelMembersScope, SharedServerChannelMembersSlice>,
    ): Job {
        val hashes = mutableMapOf<SharedServerChannelMembersScope, Int>()
        synchronized(lock) { followers += hashes }
        val job = scope.launch {
            changes.conflate().collect {
                try {
                    mirrorOnce(hashes, current())
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    logger("channel_members_offline_mirror result=failure type=${error::class.simpleName}")
                }
                if (mirrorPeriodMillis > 0) delay(mirrorPeriodMillis)
            }
        }
        // A disposed store stops mirroring and its bookkeeping goes.
        job.invokeOnCompletion { synchronized(lock) { followers.remove(hashes) } }
        return job
    }

    private suspend fun mirrorOnce(
        hashes: MutableMap<SharedServerChannelMembersScope, Int>,
        slices: Map<SharedServerChannelMembersScope, SharedServerChannelMembersSlice>,
    ) {
        // Slices that left this store (eviction, owner change) are forgotten: a later identical load stores again.
        synchronized(lock) { hashes.keys.retainAll(slices.keys) }
        for ((sliceScope, slice) in slices) {
            if (slice.status != SharedServerMembersLoadStatus.Loaded || slice.storedStandIn) continue
            // Written under the instant its answer's request started: an older answer (another store's copy,
            // a late one) never replaces a newer one, and a wipe after that instant fences it.
            val answeredAt = slice.offlineAnswerStamp.takeIf { it > 0L } ?: continue
            val record = slice.toStoredChannelMembers()
            val hash = record.hashCode()
            if (synchronized(lock) { sliceScope in blocked || hashes[sliceScope] == hash }) continue
            val key = key(sliceScope, mintedAt = answeredAt) ?: continue
            val stored =
                if (record.members.isEmpty() && record.externalMembers.isEmpty()) {
                    // No members is no stand-in: the copy goes.
                    resource.remove(key)
                    true
                } else {
                    resource.write(key, record, startedAt = answeredAt)
                }
            // Only what reached disk is remembered (a fenced / failed write is tried again on the next change).
            if (stored) synchronized(lock) { if (sliceScope !in blocked) hashes[sliceScope] = hash }
        }
    }

    // Under the offline cache's current environment only: another environment's list is never mixed in.
    private fun key(scope: SharedServerChannelMembersScope, mintedAt: Long?): RaftOfflineResourceKey<String>? =
        resource.key(scope.accountId, scope.serverId, scope.channelId, mintedAt)
            ?.takeIf { it.environmentId == scope.environmentId.trim().trimEnd('/') }
}
