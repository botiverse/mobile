@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.ProcessAttachmentAuthScopes
import build.raft.app.shell.RaftBesideMemoryRepository
import build.raft.app.RaftJointConnectionsCache
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncCoreThreadRepliesStore

/**
 * The lifetime of an account's local data: what signing out ([onSignOut]) and losing access to a server
 * ([onServerAccessLost]) do to it.
 *
 * Owner decision (artin, 2026-10-27, WeChat/QQ style): signing out does NOT delete the account's stored
 * data. Every durable copy below is keyed by the account (principal), and its reads filter by that key,
 * so the next account cannot read it, and signing back in as the same account shows it again, offline
 * too:
 * - offline resources, e.g. the Saved list (environment + account + server rows); in-flight writes of
 *   the signed-out session are still fenced;
 * - stored messages (`sync-core.messages.v2` partitions: environment + server + principal) and the
 *   reply-preview windows (server + principal page keys);
 * - Home row hints, Activity first pages, workspace notification preferences (user + server keys);
 * - durable member rosters, machines, joint connections (environment + account + server rows);
 * - incremental sync cursors (environment + account + server) and recent searches (server + principal).
 *
 * Losing access to a server deletes that server's data: the stores here drop it in [onServerAccessLost],
 * the rest (members, identities, machines, joint connections, agent details, sync cursors, searches) in
 * the provider's `onServerAccessLost`.
 *
 * In-memory state always resets on sign-out. Durable data that is NOT keyed by account is still cleared:
 * member avatar references are stored per server only, and before the new owner is known they would
 * answer with the previous account's page.
 *
 * What was open beside each conversation ([besideMemory], RaftBesideMemory.kt) is keyed by account as well: sign-out
 * keeps it for that account (unlike the web's, which forgets it), losing a server drops that server's entries.
 */
internal class AccountLocalData(
    private val homeSavedStateCache: SharedHomeSavedStateCache,
    private val offlineResourceCache: RaftOfflineResourceCache,
    private val homeRowHints: RaftLastCountsPersistStorage,
    private val activityFirstPages: RaftLastCountsPersistStorage,
    private val notificationPreferences: SettingsServerNotificationLastKnownStore,
    private val messageEngine: CanonicalMessageV2GenerationEngine,
    private val memberAvatarRefStore: RaftMemberAvatarRefStore,
    private val jointActorRefStore: RaftJointActorRefStore? = null,
    private val jointConnectionsCache: () -> RaftJointConnectionsCache,
    private val agentDetailCache: RaftAgentDetailCache,
    private val replyWindowCache: RaftThreadReplyWindowCache?,
    private val threadRepliesSyncStore: SyncCoreThreadRepliesStore? = null,
    private val threadPayloadStore: SharedThreadPayloadStore,
    /** Session-only viewer caches (app link previews, artifact summaries); only the ones that exist. */
    private val clearViewerMemoryCaches: () -> Unit,
    private val logger: (String) -> Unit = {},
    /** What was open beside each conversation on the wide layout: dropped with the server (sign-out keeps it). */
    private val besideMemory: RaftBesideMemoryRepository? = null,
    /** Persisted Artifacts home filters and settled-seen state per (account, server): dropped with the server. */
    private val artifactsHomeFilters: ArtifactsHomeFilterRepository? = null,
    private val artifactsHomeSettledSeen: ArtifactsHomeSettledSeenRepository? = null,
    /** Persisted phone tab count per (account, server): dropped with the server. */
    private val mobilePhoneTabCount: build.raft.app.shell.MobilePhoneTabCountStore? = null,
    /** Dedicated MMKV `slockPendingOutbox` store (preserved by Settings clear cache; wiped only on opt-in sign-out clear). */
    private val pendingOutboxStore: RaftPendingOutboxStore? = null,
    /** Tracks accounts needing post-re-login channel-list reconciliation before showing cached content (RFC v9 §6.3 Guardrail 3). */
    private val reLoginReconciliationGate: AccountReLoginReconciliationGate? = null,
) {
    /**
     * Sign-out. Runs inside the auth terminal-revision gate: synchronous, no suspension.
     * Keeps the signed-out account's SQLite partition & MMKV `slockPendingOutbox` on disk unless
     * [clearAccountLocalDataOnSignOut] was explicitly invoked via the opt-in sign-out checkbox.
     */
    fun onSignOut(
        environmentId: String? = null,
        accountId: String? = null,
        clearLocalData: Boolean = false,
    ) {
        ProcessAttachmentAuthScopes.retireAccount()
        homeSavedStateCache.clear()
        offlineResourceCache.fenceInFlightWrites()
        memberAvatarRefStore.clearAll()
        jointActorRefStore?.clearAll()
        jointConnectionsCache().clearMemory()
        agentDetailCache.clearMemory()
        replyWindowCache?.clearMemory()
        threadRepliesSyncStore?.clearMemory()
        threadPayloadStore.clearAll()
        threadPayloadStore.prewarmRateLimitPause.clear()
        build.raft.app.raftFilePreviewAttachmentUrlCache().clear()
        // slock #19331: drop the signed-out person's chunked-upload resume keys and temp compressed videos (other accounts stay).
        RaftProcessChunkedUploadResumeKeys.store.purgeForAccount(environmentId, accountId)
        RaftProcessVideoSendCompression.coordinator.purgeForAccount(environmentId, accountId)
        clearViewerMemoryCaches()
        mobilePhoneTabCount?.clearMemory()
        // Agent Lounge v0: Lounges are known per server only; another account must not see this one's.
        RaftAgentLounges.clear()
        if (!clearLocalData && !environmentId.isNullOrBlank() && !accountId.isNullOrBlank()) {
            reLoginReconciliationGate?.markSignedOut(environmentId, accountId)
        }
    }

    /**
     * RFC v9 §6.3 Guardrail 1: bumps partition generations on sign-out WITHOUT deleting SQLite
     * rows on disk, guaranteeing zero post-logout writes to the signed-out account's partition.
     */
    suspend fun fencePartitionsOnSignOut(
        environmentId: String? = null,
        accountId: String? = null,
    ) {
        messageEngine.fencePrincipalPartitionsOnSignOut(environmentId, accountId)
    }

    /**
     * RFC v9 §6.3 Guardrail 2a (Settings › Storage › "Clear local cache"):
     * Clears the active account's SQLite cache partitions (`messageEntity`, `messagePreviewEntity`,
     * `messageSegmentEntity`, `syncCursorEntity`, `messageViewerOverlayEntity`) and in-memory
     * message caches while **explicitly preserving** MMKV `slockPendingOutbox` and auth tokens.
     */
    suspend fun clearLocalCacheForAccount(
        environmentId: String,
        accountId: String,
        serverIds: Collection<String> = emptyList(),
    ): Boolean {
        val cleanEnv = environmentId.trim()
        val cleanAccount = accountId.trim()
        if (cleanEnv.isEmpty() || cleanAccount.isEmpty()) return false
        val clearedPartitions =
            messageEngine.clearPrincipalPartitions(
                environmentId = cleanEnv,
                principalId = cleanAccount,
                extraServerIds = serverIds,
            )
        homeSavedStateCache.clear()
        threadPayloadStore.clearAll()
        replyWindowCache?.clearMemory()
        threadRepliesSyncStore?.clearMemory()
        serverIds.forEach { serverId ->
            val cleanServer = serverId.trim()
            if (cleanServer.isNotEmpty()) {
                offlineResourceCache.wipeServer(cleanServer, cleanAccount)
                homeRowHints.dropServer(cleanServer, cleanAccount)
                activityFirstPages.dropServer(cleanServer, cleanAccount)
                replyWindowCache?.dropServer(cleanServer, cleanAccount)
                threadRepliesSyncStore?.dropServer(cleanServer, cleanAccount)
            }
        }
        clearViewerMemoryCaches()
        logger("account_local_cache_cleared account=$cleanAccount partitions=$clearedPartitions outboxPreserved=true")
        return true
    }

    /**
     * RFC v9 §6.3 Guardrail 2b (Sign-out confirmation dialog with checked "Also clear local data"):
     * Clears the signing-out account's SQLite cache partitions, per-server caches, AND its MMKV
     * `slockPendingOutbox` partition cleanly without touching other accounts.
     */
    suspend fun clearAccountLocalDataOnSignOut(
        environmentId: String,
        accountId: String,
        serverIds: Collection<String> = emptyList(),
    ): Boolean {
        val cleanEnv = environmentId.trim()
        val cleanAccount = accountId.trim()
        if (cleanEnv.isEmpty() || cleanAccount.isEmpty()) return false
        val cacheCleared = clearLocalCacheForAccount(cleanEnv, cleanAccount, serverIds)
        val outboxCleared = pendingOutboxStore?.clearPartition(cleanEnv, cleanAccount) ?: 0
        serverIds.forEach { serverId ->
            val cleanServer = serverId.trim()
            if (cleanServer.isNotEmpty()) {
                notificationPreferences.dropServer(cleanServer, cleanAccount)
                besideMemory?.dropServer(cleanServer, cleanAccount)
                artifactsHomeFilters?.dropServer(cleanServer, cleanAccount)
                artifactsHomeSettledSeen?.dropServer(cleanServer, cleanAccount)
                mobilePhoneTabCount?.dropServer(cleanServer, cleanAccount)
            }
        }
        reLoginReconciliationGate?.clearForAccount(cleanEnv, cleanAccount)
        RaftProcessChunkedUploadResumeKeys.store.purgeForAccount(cleanEnv, cleanAccount)
        RaftProcessVideoSendCompression.coordinator.purgeForAccount(cleanEnv, cleanAccount)
        logger("account_signout_local_data_cleared account=$cleanAccount cacheCleared=$cacheCleared outboxCleared=$outboxCleared")
        return cacheCleared
    }

    /**
     * Removed from (or deleted) server [serverId]: that server's copies of [accountId] (null = every
     * account) go, on disk too; the account's other servers keep theirs. [messagePartition] is the
     * server's `sync-core.messages.v2` partition under the lost grant.
     */
    suspend fun onServerAccessLost(serverId: String, accountId: String?, messagePartition: DurablePartitionKey) {
        build.raft.app.raftFilePreviewAttachmentUrlCache().clearServer(serverId, accountId)
        RaftProcessChunkedUploadResumeKeys.store.purgeForServer(serverId, accountId)
        RaftProcessVideoSendCompression.coordinator.purgeForServer(serverId, accountId)
        runCatchingPreservingCancellation { RaftImageCacheHooks.clearAttachmentImageCaches() }
        offlineResourceCache.wipeServer(serverId, accountId)
        jointActorRefStore?.forgetServer(serverId)
        RaftAgentLounges.forgetServer(serverId)
        homeRowHints.dropServer(serverId, accountId)
        activityFirstPages.dropServer(serverId, accountId)
        notificationPreferences.dropServer(serverId, accountId)
        replyWindowCache?.dropServer(serverId, accountId)
        threadRepliesSyncStore?.dropServer(serverId, accountId)
        besideMemory?.dropServer(serverId, accountId)
        artifactsHomeFilters?.dropServer(serverId, accountId)
        artifactsHomeSettledSeen?.dropServer(serverId, accountId)
        mobilePhoneTabCount?.dropServer(serverId, accountId)
        if (messagePartition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID) {
            messageEngine.clearPartition(messagePartition)
            logger("durable_access_evict scope=server server=${messagePartition.serverId}")
        }
    }
}
