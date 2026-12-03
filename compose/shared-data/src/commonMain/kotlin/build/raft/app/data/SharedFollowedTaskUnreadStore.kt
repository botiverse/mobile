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
import build.raft.app.model.ThreadFollowersUpdated
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Extracts the conversation channel IDs of followed task v2 conversations that currently have
 * unread replies (`#triage:#757`, web `hasUnreadFollowedTaskConversation` in `slock#18014`).
 *
 * Strictly requires [InboxItem.isTaskConversation] (`wire.kind == "task"`) and `unreadCount > 0`:
 * ordinary threads (including pre-v2 task host threads carrying `taskNumber`) are never counted.
 */
@RaftCoreInternalApi fun extractUnreadFollowedTaskConversationIds(items: List<InboxItem>): Set<String> =
    items
        .asSequence()
        .filter { item -> item.isTaskConversation && item.unreadCount > 0 }
        .mapNotNull { item -> item.threadChannelId?.value?.trim()?.takeIf(String::isNotEmpty) }
        .toSet()

/**
 * Parses a `GET /api/channels/threads/followed?unreadOnly=1` response body into the set of unread
 * followed task conversation channel IDs. Returns null on malformed responses.
 */
@RaftCoreInternalApi fun parseUnreadFollowedTaskConversationIds(bodyText: String?): Set<String>? {
    val body = bodyText?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val parsed = parseFollowedThreadListResponse(body) ?: return null
    return extractUnreadFollowedTaskConversationIds(parsed.items)
}

@RaftCoreInternalApi interface FollowedTaskUnreadDataSource {
    suspend fun readUnreadTaskConversationIds(
        serverId: ServerId,
        fetchReason: InboxFetchReason,
    ): Set<String>?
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
    ): Set<String>? {
        suspend fun fetchOnce(): HomeNetworkResponse =
            networkClient.requestWithHeaders(
                priority = DataRequestPriority.Background,
                path = "channels/threads/followed",
                headers = mapOf(RaftFetchReasonHeader to fetchReason.wireValue),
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
        return parseUnreadFollowedTaskConversationIds(response.bodyText)
    }
}

@RaftCoreInternalApi data class SharedFollowedTaskUnreadState(
    /** Followed task v2 conversation channel IDs currently known to have `unreadCount > 0`, keyed by server ID. */
    val unreadConversationIdsByServer: Map<String, Set<String>> = emptyMap(),
) {
    fun unreadConversationIdsFor(serverId: String?): Set<String> {
        val clean = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return emptySet()
        return unreadConversationIdsByServer[clean].orEmpty()
    }

    fun hasUnreadFor(serverId: String?): Boolean = unreadConversationIdsFor(serverId).isNotEmpty()
}

/**
 * Per-server store backing the Tasks navigation tab / rail unread dot (`#triage:#757`, web
 * `slock#18014`).
 *
 * - Reads `GET /api/channels/threads/followed?unreadOnly=1` (no `limit`), counting only
 *   `kind == "task"` rows with `unreadCount > 0`.
 * - Keyed per server so multi-window desktop shells on different servers stay independent, and
 *   switching servers never leaks another server's dot.
 * - Local read-receipt predictions ([markConversationRead]) and unfollows
 *   ([markConversationUnfollowed]) clear the conversation immediately without waiting for a round
 *   trip, and suppress stale resurrection from any request that was already in flight.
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
        val locallyClearedDuringFlight = mutableSetOf<String>()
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

    /** Marks a task conversation read locally or from a zero-unread read-state push: clears its dot at once. */
    fun markConversationRead(serverId: String, conversationId: ChannelId) {
        removeConversation(serverId, conversationId)
    }

    /** Marks a task conversation unfollowed locally: clears its dot at once. */
    fun markConversationUnfollowed(serverId: String, conversationId: ChannelId) {
        removeConversation(serverId, conversationId)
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
                if (conversationChannelId != null) {
                    removeConversation(target, conversationChannelId)
                } else if (mutableState.value.hasUnreadFor(target)) {
                    requestRealtimeRefresh(target)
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
            slot.locallyClearedDuringFlight.clear()
        }
        slots.clear()
        mutableState.value = SharedFollowedTaskUnreadState()
    }

    private fun removeConversation(serverId: String, conversationId: ChannelId) {
        val cleanServerId = serverId.trim().takeIf(String::isNotEmpty) ?: return
        val cleanConversationId = conversationId.value.trim().takeIf(String::isNotEmpty) ?: return
        val slot = slots[cleanServerId]
        if (slot?.loadJob?.isActive == true) {
            slot.locallyClearedDuringFlight += cleanConversationId
        }
        val currentMap = mutableState.value.unreadConversationIdsByServer
        val existing = currentMap[cleanServerId] ?: return
        if (cleanConversationId !in existing) return
        val updated = existing - cleanConversationId
        val nextMap =
            if (updated.isEmpty()) {
                currentMap - cleanServerId
            } else {
                currentMap + (cleanServerId to updated)
            }
        mutableState.value = SharedFollowedTaskUnreadState(unreadConversationIdsByServer = nextMap)
    }

    private fun startRead(serverId: String, slot: ServerSlot, reason: InboxFetchReason) {
        val requestGeneration = slot.generation
        slot.rereadPendingReason = null
        slot.locallyClearedDuringFlight.clear()
        slot.loadJob =
            scope.launch {
                val unreadIds =
                    try {
                        dataSource.readUnreadTaskConversationIds(ServerId(serverId), reason)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        null
                    }
                if (slots[serverId] !== slot || slot.generation != requestGeneration) {
                    return@launch
                }
                if (unreadIds != null) {
                    val filtered =
                        if (slot.locallyClearedDuringFlight.isEmpty()) {
                            unreadIds
                        } else {
                            unreadIds - slot.locallyClearedDuringFlight
                        }
                    val currentMap = mutableState.value.unreadConversationIdsByServer
                    val nextMap =
                        if (filtered.isEmpty()) {
                            currentMap - serverId
                        } else {
                            currentMap + (serverId to filtered)
                        }
                    mutableState.value = SharedFollowedTaskUnreadState(unreadConversationIdsByServer = nextMap)
                }
                slot.locallyClearedDuringFlight.clear()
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
