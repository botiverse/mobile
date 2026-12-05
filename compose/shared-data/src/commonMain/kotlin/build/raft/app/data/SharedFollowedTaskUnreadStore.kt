package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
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
import build.raft.app.model.showsConversationUnread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
            FollowedTaskUnreadEntry(conversationId = conversationId, taskId = taskId)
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
                headers = mapOf(RaftFetchReasonHeader to fetchReason.wireValue) + RaftStaleMaxAgeRequestHeaders,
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
) {
    private class ServerSlot {
        var generation: Long = 0L
        var loadJob: Job? = null
        var realtimeThrottleJob: Job? = null
        var rereadPendingReason: InboxFetchReason? = null
        var loaded: Boolean = false
        val unreadEntries = linkedMapOf<String, String?>()
        val knownConversationToTaskId = mutableMapOf<String, String>()
        val locallyClearedDuringFlight = mutableSetOf<String>()
        val locallyClearedTaskIdsDuringFlight = mutableSetOf<String>()
    }

    private val mutableState = MutableStateFlow(SharedFollowedTaskUnreadState())
    val state: StateFlow<SharedFollowedTaskUnreadState> = mutableState.asStateFlow()

    private val slots = mutableMapOf<String, ServerSlot>()

    fun load(serverId: String?) {
        val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return
        val slot = slots.getOrPut(cleanServerId) { ServerSlot() }
        slot.realtimeThrottleJob?.cancel()
        slot.realtimeThrottleJob = null
        if (slot.loadJob?.isActive == true) {
            slot.rereadPendingReason = InboxFetchReason.Initial
            return
        }
        startRead(cleanServerId, slot, InboxFetchReason.Initial)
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
        val slot = slots.getOrPut(cleanServerId) { ServerSlot() }
        if (slot.knownConversationToTaskId[cleanConversationId] == cleanTaskId) return
        slot.knownConversationToTaskId[cleanConversationId] = cleanTaskId
        publishServerSlot(cleanServerId, slot)
    }

    /** Resolves the canonical task ID for a task conversation channel on [serverId], if known. */
    fun taskIdForConversation(serverId: String?, conversationId: ChannelId): TaskId? {
        val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return null
        return slots[cleanServerId]?.knownConversationToTaskId?.get(cleanConversationId)?.let(::TaskId)
            ?: mutableState.value.taskIdForConversation(cleanServerId, conversationId)
    }

    /** Marks a task conversation read locally or from a zero-unread read-state push: clears its dot at once. */
    fun markConversationRead(serverId: String, conversationId: ChannelId, taskId: TaskId? = null) {
        removeConversation(serverId, conversationId, taskId)
    }

    /** Marks a task conversation unfollowed locally: clears its dot at once. */
    fun markConversationUnfollowed(serverId: String, conversationId: ChannelId, taskId: TaskId? = null) {
        removeConversation(serverId, conversationId, taskId)
    }

    /** Immediate refresh for foreground return, reconnect, or page visibility. */
    fun refresh(
        serverId: String?,
        reason: InboxFetchReason = InboxFetchReason.Visibility,
    ) {
        val target = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return
        if (!appForeground.value) return
        val slot = slots.getOrPut(target) { ServerSlot() }
        slot.realtimeThrottleJob?.cancel()
        slot.realtimeThrottleJob = null
        if (slot.loadJob?.isActive == true) {
            slot.rereadPendingReason = reason
            return
        }
        startRead(target, slot, reason)
    }

    /** Coalesced refresh for live realtime frames (matching web `FOLLOWED_THREADS_REFRESH_DELAY_MS`). */
    fun requestRealtimeRefresh(serverId: String) {
        val target = serverId.trim().takeIf(String::isNotEmpty) ?: return
        if (!appForeground.value) return
        val slot = slots.getOrPut(target) { ServerSlot() }
        if (slot.loadJob?.isActive == true) {
            slot.rereadPendingReason = slot.rereadPendingReason ?: InboxFetchReason.RealtimeFallback
            return
        }
        if (slot.realtimeThrottleJob?.isActive == true) return
        val expectedGeneration = slot.generation
        slot.realtimeThrottleJob =
            scope.launch {
                if (realtimeThrottleMillis > 0L) delay(realtimeThrottleMillis)
                if (slots[target] !== slot || slot.generation != expectedGeneration || !appForeground.value) {
                    return@launch
                }
                slot.realtimeThrottleJob = null
                if (slot.loadJob?.isActive == true) {
                    slot.rereadPendingReason = slot.rereadPendingReason ?: InboxFetchReason.RealtimeFallback
                } else {
                    startRead(target, slot, InboxFetchReason.RealtimeFallback)
                }
            }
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
                        markConversationRead(target, scope.scopeId)
                    } else if ((count != null && count > 0) || scope.markedUnread) {
                        needsRefresh = true
                    } else if (count == null && scope.scopeId.value.trim() in mutableState.value.unreadConversationIdsFor(target)) {
                        needsRefresh = true
                    }
                }
                if (needsRefresh) requestRealtimeRefresh(target)
            }
            is MessageNew -> {
                if (isIncomingTaskConversationReply(event, currentUserId)) {
                    requestRealtimeRefresh(target)
                }
            }
            is TaskDeleted -> {
                val conversationChannelId = event.conversationChannelId
                val taskId = event.taskId
                if (conversationChannelId != null) {
                    removeConversation(target, conversationChannelId, taskId)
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
        slots.values.forEach { slot ->
            slot.generation += 1L
            slot.loadJob?.cancel()
            slot.loadJob = null
            slot.realtimeThrottleJob?.cancel()
            slot.realtimeThrottleJob = null
            slot.rereadPendingReason = null
            slot.loaded = false
            slot.unreadEntries.clear()
            slot.knownConversationToTaskId.clear()
            slot.locallyClearedDuringFlight.clear()
            slot.locallyClearedTaskIdsDuringFlight.clear()
        }
        slots.clear()
        mutableState.value = SharedFollowedTaskUnreadState()
    }

    private fun removeConversation(serverId: String, conversationId: ChannelId, taskId: TaskId? = null) {
        val cleanServerId = serverId.trim().takeIf(String::isNotEmpty) ?: return
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return
        val cleanTaskId = taskId?.value?.trim()?.takeIf(String::isNotEmpty)
        val slot = slots[cleanServerId]
        if (slot?.loadJob?.isActive == true) {
            slot.locallyClearedDuringFlight += cleanConversationId
            if (cleanTaskId != null) {
                slot.locallyClearedTaskIdsDuringFlight += cleanTaskId
            }
        }
        if (slot == null) return
        if (cleanTaskId != null) {
            slot.knownConversationToTaskId[cleanConversationId] = cleanTaskId
        }
        var changed = slot.unreadEntries.containsKey(cleanConversationId)
        if (changed) {
            slot.unreadEntries.remove(cleanConversationId)
        }
        if (cleanTaskId != null) {
            val matching = slot.unreadEntries.entries.filter { it.value == cleanTaskId }.map { it.key }
            matching.forEach { key ->
                if (slot.unreadEntries.containsKey(key)) {
                    slot.unreadEntries.remove(key)
                    changed = true
                }
            }
        }
        if (changed) {
            publishServerSlot(cleanServerId, slot)
        }
    }

    private fun removeTask(serverId: String, taskId: TaskId): Boolean {
        val cleanServerId = serverId.trim().takeIf(String::isNotEmpty) ?: return false
        val cleanTaskId = taskId.value.trim().takeIf(String::isNotEmpty) ?: return false
        val slot = slots[cleanServerId]
        if (slot?.loadJob?.isActive == true) {
            slot.locallyClearedTaskIdsDuringFlight += cleanTaskId
        }
        if (slot == null) return false
        val matching = slot.unreadEntries.entries.filter { it.value == cleanTaskId }.map { it.key }
        if (matching.isEmpty()) return false
        matching.forEach { slot.unreadEntries.remove(it) }
        publishServerSlot(cleanServerId, slot)
        return true
    }

    private fun publishServerSlot(serverId: String, slot: ServerSlot) {
        val current = mutableState.value
        val conversationIds = slot.unreadEntries.keys.toSet()
        val taskIds = slot.unreadEntries.values.mapNotNullTo(linkedSetOf()) { it }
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

    private fun startRead(serverId: String, slot: ServerSlot, reason: InboxFetchReason) {
        val requestGeneration = slot.generation
        slot.rereadPendingReason = null
        slot.locallyClearedDuringFlight.clear()
        slot.locallyClearedTaskIdsDuringFlight.clear()
        slot.loadJob =
            scope.launch {
                val fetched =
                    try {
                        dataSource.readUnreadTaskFetchResult(ServerId(serverId), reason)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        null
                    }
                if (slots[serverId] !== slot || slot.generation != requestGeneration) {
                    return@launch
                }
                if (fetched != null) {
                    val isStale = fetched.staleReason != null
                    // `#wg-rbac:#146`: never overwrite already-loaded live task unread dots with an
                    // `X-Raft-Stale` remembered response (avoids resurrecting read task dots while
                    // RisingWave is degraded). On a cold start (`!slot.loaded`), accept best-effort
                    // entries without marking `slot.loaded = true` so recovery refreshes fresh.
                    if (!isStale || !slot.loaded) {
                        if (!isStale) {
                            slot.loaded = true
                        }
                        slot.unreadEntries.clear()
                        fetched.entries.forEach { entry ->
                            val cleanConversationId = entry.conversationId.trim()
                            if (cleanConversationId.isEmpty()) return@forEach
                            val cleanTaskId = entry.taskId?.trim()?.takeIf(String::isNotEmpty)
                            if (cleanTaskId != null) {
                                slot.knownConversationToTaskId[cleanConversationId] = cleanTaskId
                            }
                            val clearedByConversation = cleanConversationId in slot.locallyClearedDuringFlight
                            val clearedByTask = cleanTaskId != null && cleanTaskId in slot.locallyClearedTaskIdsDuringFlight
                            if (!clearedByConversation && !clearedByTask) {
                                slot.unreadEntries[cleanConversationId] = cleanTaskId
                            }
                        }
                        publishServerSlot(serverId, slot)
                    }
                }
                slot.locallyClearedDuringFlight.clear()
                slot.locallyClearedTaskIdsDuringFlight.clear()
                slot.loadJob = null
                val nextReason = slot.rereadPendingReason
                slot.rereadPendingReason = null
                if (nextReason != null && slots[serverId] === slot && appForeground.value) {
                    startRead(serverId, slot, nextReason)
                }
            }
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
    return true
}
