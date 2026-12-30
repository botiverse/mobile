package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.isJointActivityRow
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageType
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.TaskDeleted
import build.raft.app.model.TaskId
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadFollowersUpdated
import build.raft.app.model.mentionsUser
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.showsConversationUnread
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One unread followed Task v2 conversation row from `GET /api/channels/threads/followed?unreadOnly=1`
 * (matching web `TaskChipList.tsx` `unreadTaskThreadsOf`: keyed by both its local [conversationId]
 * and its canonical [taskId] so `detail=summary` board rows without `conversationChannelId` and
 * joint-channel tasks whose local conversation ID differs from the canonical one still match).
 */
@RaftCoreInternalApi data class FollowedTaskUnreadEntry(
    val conversationId: String,
    val taskId: String? = null,
    val latestActivitySeq: String? = null,
    val latestActivityMessageId: String? = null,
    val latestActivityAt: String? = null,
    val replyCount: Int? = null,
    val markedUnread: Boolean = false,
    val isJoint: Boolean = false,
)

/**
 * Extracts the unread followed Task v2 conversation entries (`conversationId` + canonical `taskId`)
 * from a parsed followed-threads response (`#triage:#757`, web `slock#18014` & `TaskChipList.tsx`).
 *
 * Strictly requires [InboxItem.isTaskConversation] (`wire.kind == "task"`) and `unreadCount > 0`:
 * ordinary threads (including pre-v2 task host threads carrying `taskNumber`) are never counted.
 */
@RaftCoreInternalApi fun extractUnreadFollowedTaskEntries(items: List<InboxItem>): Set<FollowedTaskUnreadEntry> =
    items
        .asSequence()
        .filter { item -> item.isTaskConversation && item.unreadCount > 0 }
        .mapNotNull { item ->
            val conversationId = item.threadChannelId?.value?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val taskId = item.taskConversation?.taskId?.value?.trim()?.takeIf(String::isNotEmpty)
            val isJoint = item.isJointActivityRow()
            val latestActivitySeq =
                if (isJoint) {
                    null
                } else {
                    item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)
                        ?: item.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq)
                        ?: item.latestReplies.maxOfOrNull { it.seq }?.takeIf { it > 0L }?.toString()
                }
            val latestActivityMessageId =
                item.latestActivityMessageId?.value?.trim()?.takeIf(String::isNotEmpty)
                    ?: item.latestReplies.lastOrNull()?.messageId?.trim()?.takeIf(String::isNotEmpty)
            val latestActivityAt =
                item.latestActivityAt?.trim()?.takeIf(String::isNotEmpty)
                    ?: item.latestReplies.lastOrNull()?.let { it.updatedAt ?: it.createdAt }?.trim()?.takeIf(String::isNotEmpty)
            FollowedTaskUnreadEntry(
                conversationId = conversationId,
                taskId = taskId,
                latestActivitySeq = latestActivitySeq,
                latestActivityMessageId = latestActivityMessageId,
                latestActivityAt = latestActivityAt,
                replyCount = item.replyCount.takeIf { it > 0 },
                markedUnread = item.markedUnread,
                isJoint = isJoint,
            )
        }
        .toSet()

/**
 * Parses a `GET /api/channels/threads/followed?unreadOnly=1` response body into the set of unread
 * followed Task v2 conversation entries. Returns null on malformed responses.
 */
@RaftCoreInternalApi fun parseUnreadFollowedTaskEntries(bodyText: String?): Set<FollowedTaskUnreadEntry>? {
    val body = bodyText?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val parsed = parseFollowedThreadListResponse(body) ?: return null
    return extractUnreadFollowedTaskEntries(parsed.items)
}

/**
 * Extracts the conversation channel IDs of followed task v2 conversations that currently have
 * unread replies (`#triage:#757`, web `hasUnreadFollowedTaskConversation` in `slock#18014`).
 *
 * Strictly requires [InboxItem.isTaskConversation] (`wire.kind == "task"`) and `unreadCount > 0`:
 * ordinary threads (including pre-v2 task host threads carrying `taskNumber`) are never counted.
 */
@RaftCoreInternalApi fun extractUnreadFollowedTaskConversationIds(items: List<InboxItem>): Set<String> =
    extractUnreadFollowedTaskEntries(items).mapTo(linkedSetOf()) { it.conversationId }

/**
 * Parses a `GET /api/channels/threads/followed?unreadOnly=1` response body into the set of unread
 * followed task conversation channel IDs. Returns null on malformed responses.
 */
@RaftCoreInternalApi fun parseUnreadFollowedTaskConversationIds(bodyText: String?): Set<String>? =
    parseUnreadFollowedTaskEntries(bodyText)?.mapTo(linkedSetOf()) { it.conversationId }

@RaftCoreInternalApi data class FollowedTaskUnreadFetchResult(
    val entries: Set<FollowedTaskUnreadEntry>,
    /** `#wg-rbac:#146`: non-null when the server answered from its remembered copy (`X-Raft-Stale`). */
    val staleReason: RaftStaleReason? = null,
)

@RaftCoreInternalApi interface FollowedTaskUnreadDataSource {
    suspend fun readUnreadTaskConversationIds(
        serverId: ServerId,
        fetchReason: InboxFetchReason,
    ): Set<String>?

    suspend fun readUnreadTaskEntries(
        serverId: ServerId,
        fetchReason: InboxFetchReason,
    ): Set<FollowedTaskUnreadEntry>? =
        readUnreadTaskConversationIds(serverId, fetchReason)?.mapTo(linkedSetOf()) { FollowedTaskUnreadEntry(conversationId = it) }

    suspend fun readUnreadTaskFetchResult(
        serverId: ServerId,
        fetchReason: InboxFetchReason,
    ): FollowedTaskUnreadFetchResult? =
        readUnreadTaskEntries(serverId, fetchReason)?.let { FollowedTaskUnreadFetchResult(entries = it) }
}

/**
 * Reads `GET /api/channels/threads/followed?unreadOnly=1` with no `limit` parameter (matching web
 * `loadFollowedThreads` / `slock#18014`) so every followed task conversation with unread replies on
 * [serverId] is included, regardless of task board pagination.
 */
@RaftCoreInternalApi class NetworkFollowedTaskUnreadDataSource(
    private val networkClient: RaftNetworkClient,
) : FollowedTaskUnreadDataSource {
    override suspend fun readUnreadTaskConversationIds(
        serverId: ServerId,
        fetchReason: InboxFetchReason,
    ): Set<String>? =
        readUnreadTaskEntries(serverId, fetchReason)?.mapTo(linkedSetOf()) { it.conversationId }

    override suspend fun readUnreadTaskEntries(
        serverId: ServerId,
        fetchReason: InboxFetchReason,
    ): Set<FollowedTaskUnreadEntry>? =
        readUnreadTaskFetchResult(serverId, fetchReason)?.entries

    override suspend fun readUnreadTaskFetchResult(
        serverId: ServerId,
        fetchReason: InboxFetchReason,
    ): FollowedTaskUnreadFetchResult? {
        suspend fun fetchOnce(): HomeNetworkResponse =
            networkClient.requestWithHeaders(
                priority = DataRequestPriority.Background,
                path = "channels/threads/followed",
                headers =
                    currentInboxFetchReasonHeaders().ifEmpty { mapOf(RaftFetchReasonHeader to fetchReason.wireValue) } +
                        RaftStaleMaxAgeRequestHeaders,
                query = listOf("unreadOnly" to "1"),
                serverIdOverride = serverId,
            )

        val first = fetchOnce()
        val response =
            first.rwOverloadRetryDelayMillis()?.let { retryDelay ->
                delay(retryDelay)
                fetchOnce()
            } ?: first
        if (response.code !in 200..299) return null
        val parsed = parseUnreadFollowedTaskEntries(response.bodyText) ?: return null
        return FollowedTaskUnreadFetchResult(
            entries = parsed,
            staleReason = response.raftStaleReason(),
        )
    }
}

@RaftCoreInternalApi data class SharedFollowedTaskUnreadState(
    /** Followed task v2 conversation channel IDs currently known to have `unreadCount > 0`, keyed by server ID. */
    val unreadConversationIdsByServer: Map<String, Set<String>> = emptyMap(),
    /** Canonical task IDs of followed task v2 conversations currently known to have `unreadCount > 0`, keyed by server ID. */
    val unreadTaskIdsByServer: Map<String, Set<String>> = emptyMap(),
    /** Known local `conversationChannelId -> canonical taskId` mappings per server (including joint channels). */
    val conversationToTaskIdByServer: Map<String, Map<String, String>> = emptyMap(),
    /** Servers for which at least one authoritative followed-task-unread response has landed. */
    val loadedServerIds: Set<String> = emptySet(),
) {
    fun unreadConversationIdsFor(serverId: String?): Set<String> {
        val clean = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return emptySet()
        return unreadConversationIdsByServer[clean].orEmpty()
    }

    fun unreadTaskIdsFor(serverId: String?): Set<String> {
        val clean = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return emptySet()
        return unreadTaskIdsByServer[clean].orEmpty()
    }

    fun hasUnreadFor(serverId: String?): Boolean = unreadConversationIdsFor(serverId).isNotEmpty()

    fun isLoadedFor(serverId: String?): Boolean {
        val clean = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return false
        return clean in loadedServerIds
    }

    fun taskIdForConversation(serverId: String?, conversationId: ChannelId): TaskId? {
        val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return null
        return conversationToTaskIdByServer[cleanServerId]?.get(cleanConversationId)?.let(::TaskId)
    }

    /**
     * Web `TaskChipList.ReplyCount` unread-pixel rule (`slock#18014` / `#17919`):
     * - Explicitly unfollowed tasks (`conversationFollowed == false`) never show the pixel.
     * - Once the live followed-task-unread list has loaded for [serverId], it is authoritative
     *   over stale board-page snapshots: a task shows the pixel iff either its canonical
     *   `conversationChannelId` OR its canonical `task.id` is in the live unread set (covering
     *   both `detail=summary` rows without `conversationChannelId` and joint-channel tasks whose
     *   local conversation channel ID differs from the canonical one).
     * - Before the live list loads (cold start, previews, standalone unit tests), falls back to
     *   [TaskSummary.showsConversationUnread].
     */
    fun showsConversationUnread(serverId: String?, task: TaskSummary): Boolean {
        if (task.conversationFollowed == false) return false
        val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty)
        if (cleanServerId != null && cleanServerId in loadedServerIds) {
            val byChannel = unreadConversationIdsByServer[cleanServerId].orEmpty()
            val byTask = unreadTaskIdsByServer[cleanServerId].orEmpty()
            val conversationId = task.conversationChannelId?.value?.trim()?.takeIf(String::isNotEmpty)
            return (conversationId != null && conversationId in byChannel) || task.id.value in byTask
        }
        return task.showsConversationUnread
    }
}

/**
 * Per-server store backing both the Tasks navigation tab / rail unread dot and the Tasks list row
 * unread pixel (`#triage:#757`, `#proj-mobile:#576`, web `slock#18014` & `TaskChipList.tsx`).
 *
 * - Reads `GET /api/channels/threads/followed?unreadOnly=1` (no `limit`), counting only
 *   `kind == "task"` rows with `unreadCount > 0`.
 * - Keyed per server so multi-window desktop shells on different servers stay independent, and
 *   switching servers never leaks another server's dot.
 * - Local read-receipt predictions ([markConversationRead]) and unfollows
 *   ([markConversationUnfollowed]) clear both the conversation and its canonical task immediately
 *   without waiting for a round trip, and suppress stale resurrection from any request that was
 *   already in flight.
 * - Live realtime updates ([applyRealtimeEvent]) clear immediately on `readState` zero-unread
 *   frames and task deletions, and schedule a coalesced background reload for live task
 *   conversation replies and remote mark-unread events (never firing while the app is backgrounded).
 */
@RaftCoreInternalApi class SharedFollowedTaskUnreadStore(
    private val dataSource: FollowedTaskUnreadDataSource,
    private val scope: CoroutineScope,
    private val appForeground: StateFlow<Boolean> = RaftStaleReadRecoverySignals.foreground,
    private val realtimeThrottleMillis: Long = HOME_FOLLOWED_THREAD_REFRESH_DELAY_MS,
    /** Whether a task conversation is currently open and seen on screen (`slock#19098` `liveReplyUnread`). */
    private val isConversationSeenOpen: (serverId: String, conversationId: String) -> Boolean = { _, _ -> false },
    /**
     * Shared random `afterDrop` reconnect jitter scheduler (`#wg-mobile-sync:#543` / `#proj-o11y:#79`):
     * when non-null, `onRealtimeReconnected(..., afterDrop = true)` joins the shared delay batch
     * with Activity/Home and Activity unread summary.
     */
    private val afterDropCatchUpScheduler: RaftAfterDropCatchUpScheduler? = null,
) {
    private data class ConfirmedReadWatermark(
        val taskId: String?,
        val seq: String?,
        val messageId: String?,
        val activityAt: String?,
        val activityAtMillis: Long?,
        val replyCount: Int?,
        val wasMarkedUnread: Boolean,
        val mutationGeneration: Long,
        val isJoint: Boolean = false,
    ) {
        val hasActivityMarkers: Boolean
            get() = seq != null || activityAtMillis != null || replyCount != null || messageId != null

        fun adoptIfMissingMarkers(entry: FollowedTaskUnreadEntry, effectiveTaskId: String?): ConfirmedReadWatermark {
            val resolvedTaskId = effectiveTaskId ?: taskId
            val mergedJoint = isJoint || entry.isJoint
            val effectiveSeq = if (mergedJoint) null else seq
            val hasEffectiveMarkers =
                effectiveSeq != null || activityAtMillis != null || replyCount != null || messageId != null
            if (hasEffectiveMarkers) {
                return if (resolvedTaskId != taskId || mergedJoint != isJoint || effectiveSeq != seq) {
                    copy(taskId = resolvedTaskId, isJoint = mergedJoint, seq = effectiveSeq)
                } else {
                    this
                }
            }
            val entrySeq = if (mergedJoint) null else entry.latestActivitySeq?.trim()?.takeIf(::isCanonicalActivitySeq)
            val entryMsgId = entry.latestActivityMessageId?.trim()?.takeIf(String::isNotEmpty)
            val entryAt = entry.latestActivityAt?.trim()?.takeIf(String::isNotEmpty)
            val entryAtMillis = entryAt?.let { parseRaftTimestampEpochMillisOrNull(it, localOffsetMinutes = 0) }
            return copy(
                taskId = resolvedTaskId,
                seq = entrySeq,
                messageId = entryMsgId,
                activityAt = entryAt,
                activityAtMillis = entryAtMillis,
                replyCount = entry.replyCount,
                wasMarkedUnread = wasMarkedUnread || entry.markedUnread,
                isJoint = mergedJoint,
            )
        }
    }

    private class ServerSlot {
        var generation: Long = 0L
        var mutationGeneration: Long = 0L
        var loadJob: Job? = null
        var realtimeThrottleJob: Job? = null
        var realtimeCoalescedAsks: Int = 0
        var rereadPendingReason: InboxFetchReason? = null
        var loaded: Boolean = false
        val unreadEntries = linkedMapOf<String, FollowedTaskUnreadEntry>()
        val knownConversationToTaskId = mutableMapOf<String, String>()
        val readWatermarksByConversation = linkedMapOf<String, ConfirmedReadWatermark>()
        val readWatermarksByTaskId = linkedMapOf<String, ConfirmedReadWatermark>()
        val clearedWithoutWatermarkConversationsDuringFlight = mutableSetOf<String>()
        val clearedWithoutWatermarkTaskIdsDuringFlight = mutableSetOf<String>()

        fun storeWatermark(conversationId: String?, taskId: String?, watermark: ConfirmedReadWatermark) {
            if (!conversationId.isNullOrEmpty()) {
                readWatermarksByConversation.remove(conversationId)
                readWatermarksByConversation[conversationId] = watermark
                trimMapCap(readWatermarksByConversation)
            }
            val effectiveTaskId = taskId ?: watermark.taskId
            if (!effectiveTaskId.isNullOrEmpty()) {
                readWatermarksByTaskId.remove(effectiveTaskId)
                readWatermarksByTaskId[effectiveTaskId] = watermark
                trimMapCap(readWatermarksByTaskId)
            }
        }

        private fun <V> trimMapCap(map: LinkedHashMap<String, V>, cap: Int = 256) {
            val iter = map.entries.iterator()
            while (map.size > cap && iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }

        fun clearWatermark(conversationId: String?, taskId: String?) {
            val existing = conversationId?.let(readWatermarksByConversation::remove)
            val effectiveTaskId = taskId ?: existing?.taskId ?: conversationId?.let(knownConversationToTaskId::get)
            if (!effectiveTaskId.isNullOrEmpty()) {
                readWatermarksByTaskId.remove(effectiveTaskId)
                val linkedConversations =
                    readWatermarksByConversation.entries
                        .filter { (_, wm) -> wm.taskId == effectiveTaskId }
                        .map { it.key }
                linkedConversations.forEach(readWatermarksByConversation::remove)
            }
        }
    }

    private val lock = SynchronizedObject()
    private val mutableState = MutableStateFlow(SharedFollowedTaskUnreadState())
    val state: StateFlow<SharedFollowedTaskUnreadState> = mutableState.asStateFlow()

    companion object {
        private const val FOLLOWED_TASK_UNREAD_AFTER_DROP_SOURCE = "followed_task_unread"
    }

    private val slots = mutableMapOf<String, ServerSlot>()

    private fun Job?.isPendingOrActive(): Boolean = this != null && !isCompleted && !isCancelled

    fun load(serverId: String?) {
        val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return
        afterDropCatchUpScheduler?.cancel(FOLLOWED_TASK_UNREAD_AFTER_DROP_SOURCE, cleanServerId)
        val (jobToCancel, jobToStart) =
            synchronized(lock) {
                val slot = slots.getOrPut(cleanServerId) { ServerSlot() }
                val throttle = slot.realtimeThrottleJob
                slot.realtimeThrottleJob = null
                slot.realtimeCoalescedAsks = 0
                if (slot.loadJob.isPendingOrActive()) {
                    slot.rereadPendingReason = InboxFetchReason.Initial
                    throttle to null
                } else {
                    throttle to startReadLocked(cleanServerId, slot, InboxFetchReason.Initial)
                }
            }
        jobToCancel?.cancel()
        jobToStart?.start()
    }

    /**
     * Records a known local `conversationChannelId -> taskId` link (e.g., when opening a task or
     * resolving a joint channel's local task conversation) so read receipts and remote read-state
     * pushes always know which task was read.
     */
    fun rememberTaskConversationMapping(serverId: String?, conversationId: ChannelId, taskId: TaskId) {
        val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return
        val cleanTaskId = taskId.value.trim().takeIf(String::isNotEmpty) ?: return
        synchronized(lock) {
            val slot = slots.getOrPut(cleanServerId) { ServerSlot() }
            if (slot.knownConversationToTaskId[cleanConversationId] == cleanTaskId) return
            slot.knownConversationToTaskId[cleanConversationId] = cleanTaskId
            publishServerSlotLocked(cleanServerId, slot)
        }
    }

    /** Resolves the canonical task ID for a task conversation channel on [serverId], if known. */
    fun taskIdForConversation(serverId: String?, conversationId: ChannelId): TaskId? {
        val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return null
        return synchronized(lock) {
            slots[cleanServerId]?.knownConversationToTaskId?.get(cleanConversationId)?.let(::TaskId)
                ?: mutableState.value.taskIdForConversation(cleanServerId, conversationId)
        }
    }

    /** Marks a task conversation read locally: clears its dot at once. */
    fun markConversationRead(serverId: String, conversationId: ChannelId, taskId: TaskId? = null) {
        removeConversation(
            serverId = serverId,
            conversationId = conversationId,
            taskId = taskId,
            maxReadSeq = null,
            recordReadWatermark = true,
            explicitTaskRead = true,
        )
    }

    /** Marks a task conversation read up to an explicit canonical [maxReadSeq] watermark when known. */
    fun markConversationRead(
        serverId: String,
        conversationId: ChannelId,
        taskId: TaskId? = null,
        maxReadSeq: String?,
    ) {
        removeConversation(
            serverId = serverId,
            conversationId = conversationId,
            taskId = taskId,
            maxReadSeq = maxReadSeq,
            recordReadWatermark = true,
            explicitTaskRead = true,
        )
    }

    /** Marks a task conversation unfollowed locally: clears its dot without leaving a read watermark. */
    fun markConversationUnfollowed(serverId: String, conversationId: ChannelId, taskId: TaskId? = null) {
        removeConversation(
            serverId = serverId,
            conversationId = conversationId,
            taskId = taskId,
            maxReadSeq = null,
            recordReadWatermark = false,
            explicitTaskRead = false,
        )
    }

    /**
     * Reconnect catch-up (`#wg-mobile-sync:#543`): after an unsolicited socket drop (`afterDrop = true`),
     * joins the shared random delay batch with Activity/Home and Activity unread summary; otherwise
     * refreshes immediately.
     */
    fun onRealtimeReconnected(serverId: String?, afterDrop: Boolean = false) {
        val target = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return
        val scheduler = afterDropCatchUpScheduler
        if (afterDrop && scheduler != null) {
            scheduler.schedule(FOLLOWED_TASK_UNREAD_AFTER_DROP_SOURCE, target) {
                refresh(target, reason = InboxFetchReason.Reconnect)
            }
        } else {
            scheduler?.cancel(FOLLOWED_TASK_UNREAD_AFTER_DROP_SOURCE, target)
            refresh(target, reason = InboxFetchReason.Reconnect)
        }
    }

    /** Immediate refresh for foreground return, reconnect, or page visibility. */
    fun refresh(
        serverId: String?,
        reason: InboxFetchReason = InboxFetchReason.Visibility,
    ) {
        val target = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return
        afterDropCatchUpScheduler?.cancel(FOLLOWED_TASK_UNREAD_AFTER_DROP_SOURCE, target)
        if (!appForeground.value) return
        val (jobToCancel, jobToStart) =
            synchronized(lock) {
                val slot = slots.getOrPut(target) { ServerSlot() }
                val throttle = slot.realtimeThrottleJob
                slot.realtimeThrottleJob = null
                slot.realtimeCoalescedAsks = 0
                if (slot.loadJob.isPendingOrActive()) {
                    slot.rereadPendingReason = reason
                    throttle to null
                } else {
                    throttle to startReadLocked(target, slot, reason)
                }
            }
        jobToCancel?.cancel()
        jobToStart?.start()
    }

    /** Coalesced refresh for live realtime frames (matching web `FOLLOWED_THREADS_REFRESH_DELAY_MS`). */
    fun requestRealtimeRefresh(serverId: String) {
        val target = serverId.trim().takeIf(String::isNotEmpty) ?: return
        if (!appForeground.value) return
        val jobToStart =
            synchronized(lock) {
                val slot = slots.getOrPut(target) { ServerSlot() }
                slot.realtimeCoalescedAsks = (slot.realtimeCoalescedAsks + 1).coerceAtMost(RaftFetchCoalescedCap)
                if (slot.loadJob.isPendingOrActive()) {
                    slot.rereadPendingReason = slot.rereadPendingReason ?: InboxFetchReason.RealtimeFallback
                    return@synchronized null
                }
                if (slot.realtimeThrottleJob.isPendingOrActive()) return@synchronized null
                val expectedGeneration = slot.generation
                lateinit var throttleJob: Job
                throttleJob =
                    scope.launch(start = CoroutineStart.LAZY) {
                        if (realtimeThrottleMillis > 0L) delay(realtimeThrottleMillis)
                        val readJob =
                            synchronized(lock) {
                                if (
                                    slots[target] !== slot ||
                                        slot.generation != expectedGeneration ||
                                        slot.realtimeThrottleJob !== throttleJob
                                ) {
                                    return@synchronized null
                                }
                                slot.realtimeThrottleJob = null
                                if (!appForeground.value) {
                                    slot.realtimeCoalescedAsks = 0
                                    return@synchronized null
                                }
                                if (slot.loadJob.isPendingOrActive()) {
                                    slot.rereadPendingReason = slot.rereadPendingReason ?: InboxFetchReason.RealtimeFallback
                                    null
                                } else {
                                    val coalesced = slot.realtimeCoalescedAsks.coerceAtLeast(1)
                                    slot.realtimeCoalescedAsks = 0
                                    startReadLocked(target, slot, InboxFetchReason.RealtimeFallback, coalesced = coalesced)
                                }
                            }
                        readJob?.start()
                    }
                slot.realtimeThrottleJob = throttleJob
                throttleJob
            }
        jobToStart?.start()
    }

    /** Applies one guarded server-scoped realtime event to the Tasks unread dot state. */
    fun applyRealtimeEvent(
        eventServerId: String,
        event: RealtimeEvent,
        currentUserId: String?,
    ) {
        val target = eventServerId.trim().takeIf(String::isNotEmpty) ?: return
        when (event) {
            is PerReceiverReadStateChanged -> {
                var needsRefresh = false
                event.scopes.forEach { scope ->
                    val count = scope.unreadCount
                    if (count == 0 && !scope.markedUnread) {
                        removeConversation(
                            serverId = target,
                            conversationId = scope.scopeId,
                            taskId = null,
                            maxReadSeq = scope.maxReadSeq?.takeIf { it > 0L }?.toString(),
                            recordReadWatermark = true,
                            explicitTaskRead = false,
                        )
                    } else if ((count != null && count > 0) || scope.markedUnread) {
                        clearConversationWatermark(target, scope.scopeId)
                        needsRefresh = true
                    } else if (count == null && scope.scopeId.value.trim() in mutableState.value.unreadConversationIdsFor(target)) {
                        needsRefresh = true
                    }
                }
                if (needsRefresh) requestRealtimeRefresh(target)
            }
            is MessageNew -> {
                if (isIncomingTaskConversationReply(event, currentUserId) && !isTaskConversationSeenOpen(target, event)) {
                    noteIncomingTaskReply(target, event)
                    requestRealtimeRefresh(target)
                }
            }
            is TaskDeleted -> {
                val conversationChannelId = event.conversationChannelId
                val taskId = event.taskId
                if (conversationChannelId != null) {
                    removeConversation(
                        serverId = target,
                        conversationId = conversationChannelId,
                        taskId = taskId,
                        maxReadSeq = null,
                        recordReadWatermark = false,
                        explicitTaskRead = false,
                    )
                } else {
                    val removedLocally = removeTask(target, taskId)
                    if (!removedLocally && mutableState.value.hasUnreadFor(target)) {
                        requestRealtimeRefresh(target)
                    }
                }
            }
            is ThreadFollowersUpdated -> {
                val cleanThreadId = event.threadChannelId.value.trim()
                if (cleanThreadId.isNotEmpty() && cleanThreadId in mutableState.value.unreadConversationIdsFor(target)) {
                    requestRealtimeRefresh(target)
                }
            }
            is SyncResumeResponse -> {
                refresh(target, reason = InboxFetchReason.Reconnect)
            }
            is RealtimeRefreshRequired -> {
                if (event.scope == RealtimeRefreshScope.Home) {
                    refresh(target, reason = InboxFetchReason.Reconnect)
                }
            }
            else -> Unit
        }
    }

    fun clear() {
        afterDropCatchUpScheduler?.cancel(FOLLOWED_TASK_UNREAD_AFTER_DROP_SOURCE)
        val jobsToCancel =
            synchronized(lock) {
                val jobs = ArrayList<Job>(slots.size * 2)
                slots.values.forEach { slot ->
                    slot.generation += 1L
                    slot.loadJob?.let(jobs::add)
                    slot.loadJob = null
                    slot.realtimeThrottleJob?.let(jobs::add)
                    slot.realtimeThrottleJob = null
                    slot.realtimeCoalescedAsks = 0
                    slot.rereadPendingReason = null
                    slot.loaded = false
                    slot.unreadEntries.clear()
                    slot.knownConversationToTaskId.clear()
                    slot.readWatermarksByConversation.clear()
                    slot.readWatermarksByTaskId.clear()
                    slot.clearedWithoutWatermarkConversationsDuringFlight.clear()
                    slot.clearedWithoutWatermarkTaskIdsDuringFlight.clear()
                }
                slots.clear()
                mutableState.value = SharedFollowedTaskUnreadState()
                jobs
            }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun clearConversationWatermark(serverId: String, conversationId: ChannelId) {
        val cleanServerId = serverId.trim().takeIf(String::isNotEmpty) ?: return
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return
        synchronized(lock) {
            val slot = slots[cleanServerId] ?: return
            slot.mutationGeneration += 1L
            slot.clearWatermark(cleanConversationId, slot.knownConversationToTaskId[cleanConversationId])
        }
    }

    private fun noteIncomingTaskReply(serverId: String, event: MessageNew) {
        val message = event.message
        val incomingSeq = message.seq?.takeIf { it > 0L }?.toString()
        val incomingMessageId = message.id.value.trim().takeIf(String::isNotEmpty)
        val candidateIds =
            listOfNotNull(
                message.threadChannelId?.value,
                message.channelId?.value,
                message.threadId.value,
            ).map(String::trim).filter(String::isNotEmpty).distinct()
        synchronized(lock) {
            val slot = slots[serverId] ?: return
            candidateIds.forEach { convId ->
                val watermark =
                    slot.readWatermarksByConversation[convId]
                        ?: slot.knownConversationToTaskId[convId]?.let(slot.readWatermarksByTaskId::get)
                        ?: return@forEach
                val advancesWatermark =
                    when {
                        watermark.isJoint -> {
                            val incomingAtMillis = parseRaftTimestampEpochMillisOrNull(message.timestampLabel, localOffsetMinutes = 0)
                            when {
                                incomingMessageId != null && watermark.messageId != null && incomingMessageId == watermark.messageId -> false
                                incomingAtMillis != null && watermark.activityAtMillis != null -> incomingAtMillis > watermark.activityAtMillis
                                incomingMessageId != null && watermark.messageId != null -> true
                                else -> !watermark.hasActivityMarkers
                            }
                        }
                        incomingSeq != null && watermark.seq != null && isCanonicalActivitySeq(watermark.seq) ->
                            compareActivitySeq(incomingSeq, watermark.seq) > 0
                        incomingMessageId != null && watermark.messageId != null ->
                            incomingMessageId != watermark.messageId && (incomingSeq == null || watermark.seq == null)
                        else -> !watermark.hasActivityMarkers
                    }
                if (advancesWatermark) {
                    slot.mutationGeneration += 1L
                    slot.clearWatermark(convId, watermark.taskId)
                }
            }
        }
    }

    private fun removeConversation(
        serverId: String,
        conversationId: ChannelId,
        taskId: TaskId? = null,
        maxReadSeq: String? = null,
        recordReadWatermark: Boolean = true,
        explicitTaskRead: Boolean = false,
    ) {
        val cleanServerId = serverId.trim().takeIf(String::isNotEmpty) ?: return
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return
        val cleanTaskId = taskId?.value?.trim()?.takeIf(String::isNotEmpty)
        synchronized(lock) {
            val slot = slots[cleanServerId] ?: return
            slot.mutationGeneration += 1L
            if (cleanTaskId != null) {
                slot.knownConversationToTaskId[cleanConversationId] = cleanTaskId
            }
            val resolvedTaskId =
                cleanTaskId
                    ?: slot.knownConversationToTaskId[cleanConversationId]
                    ?: slot.unreadEntries[cleanConversationId]?.taskId
            val existingEntry =
                slot.unreadEntries[cleanConversationId]
                    ?: resolvedTaskId?.let { tid -> slot.unreadEntries.values.firstOrNull { it.taskId == tid } }
            val previousWatermark =
                slot.readWatermarksByConversation[cleanConversationId]
                    ?: resolvedTaskId?.let(slot.readWatermarksByTaskId::get)
            val loadInFlight = slot.loadJob.isPendingOrActive()
            if (!recordReadWatermark) {
                slot.clearWatermark(cleanConversationId, resolvedTaskId)
                if (loadInFlight) {
                    slot.clearedWithoutWatermarkConversationsDuringFlight += cleanConversationId
                    if (resolvedTaskId != null) {
                        slot.clearedWithoutWatermarkTaskIdsDuringFlight += resolvedTaskId
                    }
                }
            } else {
                val isRelevantToFollowedTasks =
                    explicitTaskRead ||
                        cleanTaskId != null ||
                        existingEntry != null ||
                        previousWatermark != null ||
                        cleanConversationId in slot.knownConversationToTaskId ||
                        loadInFlight
                if (isRelevantToFollowedTasks) {
                    val isJoint = existingEntry?.isJoint == true || previousWatermark?.isJoint == true
                    val explicitSeq = maxReadSeq?.trim()?.takeIf(::isCanonicalActivitySeq)
                    val entrySeq = existingEntry?.latestActivitySeq?.trim()?.takeIf(::isCanonicalActivitySeq)
                    val mergedSeq =
                        if (isJoint) {
                            null
                        } else {
                            maxCanonicalActivitySeq(maxCanonicalActivitySeq(previousWatermark?.seq, entrySeq), explicitSeq)
                        }
                    val entryAt = existingEntry?.latestActivityAt?.trim()?.takeIf(String::isNotEmpty)
                    val entryAtMillis = entryAt?.let { parseRaftTimestampEpochMillisOrNull(it, localOffsetMinutes = 0) }
                    val (mergedAt, mergedAtMillis) =
                        if (entryAtMillis != null && (previousWatermark?.activityAtMillis == null || entryAtMillis >= previousWatermark.activityAtMillis)) {
                            entryAt to entryAtMillis
                        } else {
                            (previousWatermark?.activityAt ?: entryAt) to (previousWatermark?.activityAtMillis ?: entryAtMillis)
                        }
                    val mergedReplyCount =
                        when {
                            existingEntry?.replyCount != null && previousWatermark?.replyCount != null ->
                                maxOf(existingEntry.replyCount, previousWatermark.replyCount)
                            else -> existingEntry?.replyCount ?: previousWatermark?.replyCount
                        }
                    val watermark =
                        ConfirmedReadWatermark(
                            taskId = resolvedTaskId ?: previousWatermark?.taskId,
                            seq = mergedSeq,
                            messageId = existingEntry?.latestActivityMessageId ?: previousWatermark?.messageId,
                            activityAt = mergedAt,
                            activityAtMillis = mergedAtMillis,
                            replyCount = mergedReplyCount,
                            wasMarkedUnread = if (existingEntry != null) existingEntry.markedUnread else (previousWatermark?.wasMarkedUnread == true),
                            mutationGeneration = slot.mutationGeneration,
                            isJoint = isJoint,
                        )
                    if (watermark.hasActivityMarkers || loadInFlight) {
                        slot.storeWatermark(cleanConversationId, watermark.taskId, watermark)
                        if (existingEntry != null && existingEntry.conversationId != cleanConversationId) {
                            slot.storeWatermark(existingEntry.conversationId, watermark.taskId, watermark)
                        }
                    }
                }
            }
            var changed = slot.unreadEntries.remove(cleanConversationId) != null
            if (resolvedTaskId != null) {
                val matching = slot.unreadEntries.entries.filter { it.value.taskId == resolvedTaskId }.map { it.key }
                matching.forEach { key ->
                    if (slot.unreadEntries.remove(key) != null) {
                        changed = true
                    }
                }
            }
            if (changed) {
                publishServerSlotLocked(cleanServerId, slot)
            }
        }
    }

    private fun removeTask(serverId: String, taskId: TaskId): Boolean {
        val cleanServerId = serverId.trim().takeIf(String::isNotEmpty) ?: return false
        val cleanTaskId = taskId.value.trim().takeIf(String::isNotEmpty) ?: return false
        return synchronized(lock) {
            val slot = slots[cleanServerId] ?: return@synchronized false
            slot.mutationGeneration += 1L
            slot.clearWatermark(null, cleanTaskId)
            if (slot.loadJob.isPendingOrActive()) {
                slot.clearedWithoutWatermarkTaskIdsDuringFlight += cleanTaskId
            }
            val matchingEntries = slot.unreadEntries.values.filter { it.taskId == cleanTaskId }
            if (matchingEntries.isEmpty()) return@synchronized false
            matchingEntries.forEach { slot.unreadEntries.remove(it.conversationId) }
            publishServerSlotLocked(cleanServerId, slot)
            true
        }
    }

    private fun publishServerSlotLocked(serverId: String, slot: ServerSlot) {
        val current = mutableState.value
        val conversationIds = slot.unreadEntries.keys.toSet()
        val taskIds = slot.unreadEntries.values.mapNotNullTo(linkedSetOf()) { it.taskId }
        val nextConversationMap =
            if (conversationIds.isEmpty()) {
                current.unreadConversationIdsByServer - serverId
            } else {
                current.unreadConversationIdsByServer + (serverId to conversationIds)
            }
        val nextTaskMap =
            if (taskIds.isEmpty()) {
                current.unreadTaskIdsByServer - serverId
            } else {
                current.unreadTaskIdsByServer + (serverId to taskIds)
            }
        val nextConversationToTaskMap =
            if (slot.knownConversationToTaskId.isEmpty()) {
                current.conversationToTaskIdByServer - serverId
            } else {
                current.conversationToTaskIdByServer + (serverId to slot.knownConversationToTaskId.toMap())
            }
        val nextLoadedServerIds =
            if (slot.loaded) current.loadedServerIds + serverId else current.loadedServerIds - serverId
        mutableState.value =
            SharedFollowedTaskUnreadState(
                unreadConversationIdsByServer = nextConversationMap,
                unreadTaskIdsByServer = nextTaskMap,
                conversationToTaskIdByServer = nextConversationToTaskMap,
                loadedServerIds = nextLoadedServerIds,
            )
    }

    private fun isTaskConversationSeenOpen(serverId: String, event: MessageNew): Boolean {
        val message = event.message
        val candidateIds =
            listOfNotNull(
                message.threadChannelId?.value,
                message.channelId?.value,
                message.threadId.value,
            ).map(String::trim).filter(String::isNotEmpty).distinct()
        return candidateIds.any { convId -> isConversationSeenOpen(serverId, convId) }
    }

    private fun applyFetchedResultLocked(
        serverId: String,
        slot: ServerSlot,
        fetched: FollowedTaskUnreadFetchResult,
        fetchMutationGeneration: Long,
    ) {
        val isStale = fetched.staleReason != null
        // `#wg-rbac:#146`: never overwrite already-loaded live task unread dots with an
        // `X-Raft-Stale` remembered response (avoids resurrecting read task dots while
        // RisingWave is degraded). On a cold start (`!slot.loaded`), accept best-effort
        // entries without marking `slot.loaded = true` so recovery refreshes fresh.
        if (isStale && slot.loaded) return
        if (!isStale) {
            slot.loaded = true
        }
        val fetchedConversationIds = mutableSetOf<String>()
        val fetchedTaskIds = mutableSetOf<String>()
        slot.unreadEntries.clear()
        fetched.entries.forEach { entry ->
            val cleanConversationId = entry.conversationId.trim()
            if (cleanConversationId.isEmpty()) return@forEach
            val cleanTaskId = entry.taskId?.trim()?.takeIf(String::isNotEmpty)
            if (cleanTaskId != null) {
                slot.knownConversationToTaskId[cleanConversationId] = cleanTaskId
            }
            val effectiveTaskId = cleanTaskId ?: slot.knownConversationToTaskId[cleanConversationId]
            val clearedWithoutWatermarkInFlight =
                cleanConversationId in slot.clearedWithoutWatermarkConversationsDuringFlight ||
                    (effectiveTaskId != null && effectiveTaskId in slot.clearedWithoutWatermarkTaskIdsDuringFlight)
            if (clearedWithoutWatermarkInFlight) {
                return@forEach
            }
            fetchedConversationIds += cleanConversationId
            if (effectiveTaskId != null) {
                fetchedTaskIds += effectiveTaskId
            }
            val normalizedEntry =
                if (effectiveTaskId != entry.taskId) {
                    entry.copy(conversationId = cleanConversationId, taskId = effectiveTaskId)
                } else if (cleanConversationId != entry.conversationId) {
                    entry.copy(conversationId = cleanConversationId)
                } else {
                    entry
                }
            val watermark =
                slot.readWatermarksByConversation[cleanConversationId]
                    ?: effectiveTaskId?.let(slot.readWatermarksByTaskId::get)
            when {
                watermark == null ->
                    slot.unreadEntries[cleanConversationId] = normalizedEntry
                fetchMutationGeneration < watermark.mutationGeneration -> {
                    val adopted = watermark.adoptIfMissingMarkers(normalizedEntry, effectiveTaskId)
                    slot.storeWatermark(cleanConversationId, effectiveTaskId, adopted)
                }
                !watermark.hasActivityMarkers || normalizedEntry.hasAdvancedPast(watermark) -> {
                    slot.clearWatermark(cleanConversationId, effectiveTaskId)
                    slot.unreadEntries[cleanConversationId] = normalizedEntry
                }
                else -> {
                    if (effectiveTaskId != null && watermark.taskId == null) {
                        slot.storeWatermark(
                            cleanConversationId,
                            effectiveTaskId,
                            watermark.copy(taskId = effectiveTaskId),
                        )
                    }
                }
            }
        }
        if (!isStale) {
            val omittedConversations =
                slot.readWatermarksByConversation.entries
                    .filter { (convId, wm) ->
                        fetchMutationGeneration >= wm.mutationGeneration &&
                            convId !in fetchedConversationIds &&
                            (wm.taskId == null || wm.taskId !in fetchedTaskIds)
                    }
                    .map { it.key }
            omittedConversations.forEach(slot.readWatermarksByConversation::remove)
            val omittedTaskIds =
                slot.readWatermarksByTaskId.entries
                    .filter { (tId, wm) ->
                        fetchMutationGeneration >= wm.mutationGeneration &&
                            tId !in fetchedTaskIds
                    }
                    .map { it.key }
            omittedTaskIds.forEach(slot.readWatermarksByTaskId::remove)
        }
        publishServerSlotLocked(serverId, slot)
    }

    private fun startReadLocked(
        serverId: String,
        slot: ServerSlot,
        reason: InboxFetchReason,
        coalesced: Int = 1,
    ): Job {
        val requestGeneration = slot.generation
        val fetchMutationGeneration = slot.mutationGeneration
        slot.rereadPendingReason = null
        slot.clearedWithoutWatermarkConversationsDuringFlight.clear()
        slot.clearedWithoutWatermarkTaskIdsDuringFlight.clear()
        lateinit var readJob: Job
        readJob =
            scope.launch(start = CoroutineStart.LAZY) {
                val trigger =
                    if (reason == InboxFetchReason.RealtimeFallback) {
                        InboxRefreshTriggerCount(
                            trigger = InboxRefreshTrigger.FollowedNotListed,
                            coalesced = coalesced.coerceIn(1, RaftFetchCoalescedCap),
                        )
                    } else {
                        null
                    }
                var fetched: FollowedTaskUnreadFetchResult? = null
                var cancelled = false
                try {
                    fetched =
                        try {
                            withInboxFetchReason(reason, trigger) {
                                dataSource.readUnreadTaskFetchResult(ServerId(serverId), reason)
                            }
                        } catch (cancellation: CancellationException) {
                            cancelled = true
                            throw cancellation
                        } catch (_: Throwable) {
                            null
                        }
                } finally {
                    val nextJobToStart: Job? =
                        synchronized(lock) {
                            if (slots[serverId] !== slot || slot.generation != requestGeneration || slot.loadJob !== readJob) {
                                return@synchronized null
                            }
                            if (!cancelled && fetched != null) {
                                applyFetchedResultLocked(
                                    serverId = serverId,
                                    slot = slot,
                                    fetched = fetched,
                                    fetchMutationGeneration = fetchMutationGeneration,
                                )
                            }
                            slot.clearedWithoutWatermarkConversationsDuringFlight.clear()
                            slot.clearedWithoutWatermarkTaskIdsDuringFlight.clear()
                            slot.loadJob = null
                            if (cancelled) {
                                return@synchronized null
                            }
                            val nextReason = slot.rereadPendingReason
                            slot.rereadPendingReason = null
                            if (nextReason != null && appForeground.value) {
                                val nextCoalesced =
                                    if (nextReason == InboxFetchReason.RealtimeFallback) {
                                        val count = slot.realtimeCoalescedAsks.coerceAtLeast(1)
                                        slot.realtimeCoalescedAsks = 0
                                        count
                                    } else {
                                        slot.realtimeCoalescedAsks = 0
                                        1
                                    }
                                startReadLocked(serverId, slot, nextReason, coalesced = nextCoalesced)
                            } else {
                                slot.realtimeCoalescedAsks = 0
                                null
                            }
                        }
                    nextJobToStart?.start()
                }
            }
        slot.loadJob = readJob
        return readJob
    }

    private fun FollowedTaskUnreadEntry.hasAdvancedPast(watermark: ConfirmedReadWatermark): Boolean {
        if (!watermark.hasActivityMarkers) return true
        if (!watermark.wasMarkedUnread && markedUnread) return true
        if (!isJoint && !watermark.isJoint) {
            val entrySeq = latestActivitySeq?.trim()?.takeIf(::isCanonicalActivitySeq)
            val watermarkSeq = watermark.seq?.takeIf(::isCanonicalActivitySeq)
            if (entrySeq != null && watermarkSeq != null) {
                return compareActivitySeq(entrySeq, watermarkSeq) > 0
            }
        }
        val entryAtMillis =
            latestActivityAt?.trim()?.takeIf(String::isNotEmpty)
                ?.let { parseRaftTimestampEpochMillisOrNull(it, localOffsetMinutes = 0) }
        if (entryAtMillis != null && watermark.activityAtMillis != null) {
            if (entryAtMillis != watermark.activityAtMillis) {
                return entryAtMillis > watermark.activityAtMillis
            }
            if (replyCount != null && watermark.replyCount != null && replyCount != watermark.replyCount) {
                return replyCount > watermark.replyCount
            }
            val cleanEntryMessageId = latestActivityMessageId?.trim()?.takeIf(String::isNotEmpty)
            if (cleanEntryMessageId != null && watermark.messageId != null) {
                return cleanEntryMessageId != watermark.messageId
            }
            return false
        }
        if (replyCount != null && watermark.replyCount != null) {
            if (replyCount != watermark.replyCount) {
                return replyCount > watermark.replyCount
            }
            val cleanEntryMessageId = latestActivityMessageId?.trim()?.takeIf(String::isNotEmpty)
            if (cleanEntryMessageId != null && watermark.messageId != null) {
                return cleanEntryMessageId != watermark.messageId
            }
            return false
        }
        val cleanEntryMessageId = latestActivityMessageId?.trim()?.takeIf(String::isNotEmpty)
        if (cleanEntryMessageId != null && watermark.messageId != null) {
            return cleanEntryMessageId != watermark.messageId
        }
        // Entry and watermark carry disjoint marker kinds (e.g. seq-only watermark vs time-only entry):
        // do not suppress post-read activity when no marker kind is comparable.
        return true
    }
}

private fun maxCanonicalActivitySeq(a: String?, b: String?): String? {
    val cleanA = a?.trim()?.takeIf(::isCanonicalActivitySeq)
    val cleanB = b?.trim()?.takeIf(::isCanonicalActivitySeq)
    return when {
        cleanA == null -> cleanB
        cleanB == null -> cleanA
        compareActivitySeq(cleanA, cleanB) >= 0 -> cleanA
        else -> cleanB
    }
}

/**
 * Whether [event] is a live reply from someone else inside a Task v2 conversation
 * (matching web `taskConversationReply.ts`: system lifecycle lines never count as unread).
 */
@RaftCoreInternalApi fun isIncomingTaskConversationReply(
    event: MessageNew,
    currentUserId: String?,
): Boolean {
    val message = event.message
    if (message.conversationContext?.channelKind != ConversationKind.Task) return false
    if (message.messageType == MessageType.System) return false
    val cleanUserId = currentUserId?.trim()?.takeIf(String::isNotEmpty)
    if (cleanUserId != null && message.author.kind == MemberKind.Human && message.author.id.value == cleanUserId) {
        return false
    }
    if (!message.countsUnread && (cleanUserId == null || !message.mentions.mentionsUser(cleanUserId))) {
        return false
    }
    return true
}
