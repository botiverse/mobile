package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import build.raft.app.messages
import build.raft.app.nav.LocalRaftStackPageInMotion
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.SyncCorePrefetchKind
import build.raft.app.data.SyncCorePrefetchTarget
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.TaskOpenTarget
import build.raft.app.taskOpenTarget

/**
 * #proj-mobile:#604 (Sync Core prefetch P1): the thread list reports the message ids it shows
 * through `onThreadEvent(ThreadSyncCorePrefetchViewportAction, itemId = "id1,id2,...")`; the route
 * turns them into prefetch targets ([threadSyncCorePrefetchTargets]) and hands them to the store.
 * Reporting never fetches anything by itself: the queue settles, checks the flag, the device and
 * the token bucket first.
 */
internal const val ThreadSyncCorePrefetchViewportAction = "syncCorePrefetchViewport"

internal fun encodeThreadSyncCorePrefetchViewport(messageIds: List<String>): String =
    messageIds.joinToString(",")

internal fun decodeThreadSyncCorePrefetchViewport(itemId: String?): List<String> =
    itemId.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)

/**
 * The visible message ids of the list, from the visible lazy item indexes. Items before
 * [firstMessageListItemIndex] (headers) and after the messages (typing line, footers) are dropped.
 */
internal fun threadVisibleMessageIds(
    visibleListItemIndexes: List<Int>,
    firstMessageListItemIndex: Int,
    messages: List<RaftThreadMessageItem>,
): List<String> =
    visibleListItemIndexes.mapNotNull { index ->
        messages.getOrNull(index - firstMessageListItemIndex)?.id
    }

/**
 * What a visible row contributes to its targets: a change of any of these re-reports the viewport even
 * when the visible ids stay put (a first reply, a reply thread's stream resolved, unread replies, a task
 * linked or its status). Only the visible rows are keyed, so this is cheap per frame.
 */
internal fun threadSyncCorePrefetchRowKey(message: RaftThreadMessageItem): String =
    buildString {
        append(message.id)
        append('|').append(message.threadChannelId.orEmpty())
        append('|').append(if (message.replyCount > 0) '1' else '0')
        append('|').append(if (message.unreadReplyCount > 0) '1' else '0')
        append('|').append(message.taskId.orEmpty())
        append('|').append(message.taskNumber ?: -1)
        append('|').append(message.taskStatus.orEmpty())
    }

/**
 * The visible row keys ([threadSyncCorePrefetchRowKey]) of the list, from the visible lazy item indexes,
 * the same rows as [threadVisibleMessageIds].
 */
internal fun threadVisibleSyncCorePrefetchRowKeys(
    visibleListItemIndexes: List<Int>,
    firstMessageListItemIndex: Int,
    messages: List<RaftThreadMessageItem>,
): List<String> =
    visibleListItemIndexes.mapNotNull { index ->
        messages.getOrNull(index - firstMessageListItemIndex)?.let(::threadSyncCorePrefetchRowKey)
    }

/**
 * The page's last viewport report (route side, outlives the per-composition event handler): the visible ids
 * it was built from, so a flag or linked-task change can build it again without a scroll. It does not
 * remember what it dispatched: the queue drops the same viewport again by itself, and only the queue knows
 * when it was cleared (owner change, flag off), after which the same targets must be submitted again.
 */
internal class ThreadSyncCorePrefetchViewportMemory {
    var visibleMessageIds: List<String> = emptyList()
}

/**
 * The intent a viewport report becomes, or null when the flag is off for [serverId] (checked first: with
 * the flag off nothing is built and the store is not woken).
 */
internal fun threadSyncCorePrefetchViewportIntent(
    serverId: String?,
    enabled: (String?) -> Boolean,
    thread: RaftThreadScreenPayload,
    visibleMessageIds: List<String>,
    messages: List<RaftThreadMessageItem>,
    linkedTasks: ThreadLinkedTasksProjection,
    memory: ThreadSyncCorePrefetchViewportMemory? = null,
): SharedThreadIntent.SubmitSyncCorePrefetchViewport? {
    memory?.visibleMessageIds = visibleMessageIds
    if (!enabled(serverId)) return null
    val targets = threadSyncCorePrefetchTargets(serverId, thread, visibleMessageIds, messages, linkedTasks)
    return SharedThreadIntent.SubmitSyncCorePrefetchViewport(targets)
}

/**
 * P1 targets for the visible rows of an open channel or DM: the child reply threads that have
 * replies, and the task v2 conversations linked to those rows (open tasks only). A reply thread or
 * a task conversation surface itself yields nothing (threads do not nest), which also tells the
 * queue that this surface no longer has anything to prefetch.
 */
internal fun threadSyncCorePrefetchTargets(
    serverId: String?,
    thread: RaftThreadScreenPayload,
    visibleMessageIds: List<String>,
    messages: List<RaftThreadMessageItem>,
    linkedTasks: ThreadLinkedTasksProjection,
): List<SyncCorePrefetchTarget> {
    val server = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    if (!RaftThreadSurfaceKind.allowsReplyInThread(thread.surfaceKind, thread.channelKind)) return emptyList()
    if (visibleMessageIds.isEmpty()) return emptyList()
    val openChannelId = (thread.streamChannelId ?: thread.sourceThreadId)?.takeIf { it.isNotBlank() }
    // Only the visible rows are indexed (the timeline can hold thousands).
    val wanted = visibleMessageIds.toHashSet()
    val byId = HashMap<String, RaftThreadMessageItem>(wanted.size * 2)
    for (message in messages) {
        if (message.id in wanted) byId[message.id] = message
        if (byId.size == wanted.size) break
    }
    val visible = visibleMessageIds.mapNotNull(byId::get)
    if (visible.isEmpty()) return emptyList()
    val center = (visible.size - 1) / 2.0
    val targets = LinkedHashMap<String, SyncCorePrefetchTarget>()
    visible.forEachIndexed { index, message ->
        val distance = kotlin.math.abs(index - center).toInt()
        val replyChannel = message.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
        if (replyChannel != null && replyChannel != openChannelId && message.replyCount > 0) {
            // getOrPut, not putIfAbsent: the first row naming a target wins (putIfAbsent is JVM-only).
            targets.getOrPut(replyChannel) {
                SyncCorePrefetchTarget(
                    serverId = server,
                    kind = SyncCorePrefetchKind.ReplyThread,
                    channelId = replyChannel,
                    parentChannelId = openChannelId,
                    parentMessageId = message.id,
                    replyCount = message.replyCount,
                    unread = message.unreadReplyCount > 0,
                    distanceFromCenter = distance,
                )
            }
        }
        message.linkedTasks(linkedTasks).forEach { task ->
            if (task.status == TaskStatus.Done || task.status == TaskStatus.Closed) return@forEach
            val conversation = (task.taskOpenTarget() as? TaskOpenTarget.Conversation)
                ?.conversationChannelId?.value?.takeIf { it.isNotBlank() }
                ?: return@forEach
            if (conversation == openChannelId) return@forEach
            targets.getOrPut(conversation) {
                SyncCorePrefetchTarget(
                    serverId = server,
                    kind = SyncCorePrefetchKind.TaskConversation,
                    channelId = conversation,
                    distanceFromCenter = distance,
                )
            }
        }
    }
    return targets.values.toList()
}

private fun RaftThreadMessageItem.linkedTasks(projection: ThreadLinkedTasksProjection): List<TaskSummary> {
    val listed = projection.sourceTaskLists[id].orEmpty()
    val single = projection.lookup.threadLinkedTaskForMessage(this)
    return if (single == null || listed.any { it.id == single.id }) listed else listed + single
}

@Composable
internal fun rememberThreadSyncCorePrefetchViewportMemory(): ThreadSyncCorePrefetchViewportMemory =
    remember { ThreadSyncCorePrefetchViewportMemory() }

/**
 * Leaf-scoped flag gate for Sync Core P1 viewport prefetch (#proj-mobile:#637): carried down
 * through [LocalThreadSyncCorePrefetchGate] without subscribing the thread page or list content
 * to [flagRevision].
 */
@Stable
internal class ThreadSyncCorePrefetchGate(
    val flagRevision: StateFlow<Long>,
    private val isEnabled: () -> Boolean,
) {
    fun currentEnabled(): Boolean = isEnabled()
}

internal val LocalThreadSyncCorePrefetchGate =
    compositionLocalOf<ThreadSyncCorePrefetchGate?> { null }

/**
 * Leaf composable that reports visible message IDs for Sync Core P1 prefetch only when the
 * feature flag is enabled AND the page push transition has settled (`!LocalRaftStackPageInMotion`)
 * (#proj-mobile:#637). Isolated here so reading [LocalRaftStackPageInMotion] or collecting
 * [ThreadSyncCorePrefetchGate.flagRevision] never invalidates [ThreadMessagesListContent].
 */
@Composable
internal fun ThreadSyncCorePrefetchViewportEffect(
    threadInstanceKey: String,
    renderPayload: ThreadTimelineSlice,
    listState: ThreadListViewport,
    onThreadEvent: ThreadEventHandler,
    gate: ThreadSyncCorePrefetchGate? = LocalThreadSyncCorePrefetchGate.current,
) {
    if (LocalRaftStackPageInMotion.current) return
    if (gate == null) return
    val revision by gate.flagRevision.collectAsState()
    val enabled = remember(gate, revision) { gate.currentEnabled() }
    if (!enabled) return
    val currentSyncCorePrefetchPayload = rememberUpdatedState(renderPayload)
    val currentOnThreadEvent = rememberUpdatedState(onThreadEvent)
    LaunchedEffect(threadInstanceKey) {
        snapshotFlow {
            val payload = currentSyncCorePrefetchPayload.value
            threadVisibleSyncCorePrefetchRowKeys(
                visibleListItemIndexes = listState.layoutInfo.visibleItemsInfo.map { item -> item.index },
                firstMessageListItemIndex = payload.firstMessageListItemIndex(),
                messages = payload.messages,
            )
        }
            .distinctUntilChanged()
            .collect { rowKeys ->
                // The page's handler is stable and reads the latest route state.
                val ids = rowKeys.map { key -> key.substringBefore('|') }
                currentOnThreadEvent.value(ThreadSyncCorePrefetchViewportAction, encodeThreadSyncCorePrefetchViewport(ids))
            }
    }
}

/**
 * Builds the page's last viewport report again when what its targets depend on changes outside the list:
 * the flag ([flagRevision] ticks: turned on, the viewport is queued without a scroll) or the linked tasks.
 *
 * #proj-mobile:#637: gated on `!LocalRaftStackPageInMotion` and [enabled] inside this leaf composable
 * so idle flag-off opens and in-flight push slides launch no effect.
 */
@Composable
internal fun ThreadSyncCorePrefetchRefreshEffect(
    flagRevision: StateFlow<Long>,
    linkedTasks: ThreadLinkedTasksProjection,
    handler: ThreadRouteEventHandler,
    memory: ThreadSyncCorePrefetchViewportMemory,
    serverId: String? = null,
    enabled: (String?) -> Boolean = { true },
) {
    val currentHandler = rememberUpdatedState(handler)
    ThreadSyncCorePrefetchRefreshEffect(
        flagRevision = flagRevision,
        linkedTasks = linkedTasks,
        memory = memory,
        serverId = serverId,
        enabled = enabled,
        onReportViewport = { visibleMessageIds ->
            currentHandler.value.handle(
                action = ThreadSyncCorePrefetchViewportAction,
                itemId = encodeThreadSyncCorePrefetchViewport(visibleMessageIds),
                attachmentId = null,
                tab = null,
                markdownActionId = null,
                eventThreadChannelId = null,
            )
        },
    )
}

@Composable
internal fun ThreadSyncCorePrefetchRefreshEffect(
    flagRevision: StateFlow<Long>,
    linkedTasks: ThreadLinkedTasksProjection,
    memory: ThreadSyncCorePrefetchViewportMemory,
    serverId: String? = null,
    enabled: (String?) -> Boolean = { true },
    onReportViewport: (List<String>) -> Unit,
) {
    if (LocalRaftStackPageInMotion.current) return
    val revision by flagRevision.collectAsState()
    val isEnabled = remember(flagRevision, revision, serverId, enabled) { enabled(serverId) }
    if (!isEnabled) return
    val currentLinkedTasks = rememberUpdatedState(linkedTasks)
    val currentOnReportViewport = rememberUpdatedState(onReportViewport)
    LaunchedEffect(flagRevision, memory) {
        combine(flagRevision, snapshotFlow { currentLinkedTasks.value }) { rev, tasks -> rev to tasks }
            .distinctUntilChanged()
            .drop(1)
            .collect {
                if (memory.visibleMessageIds.isEmpty()) return@collect
                currentOnReportViewport.value(memory.visibleMessageIds)
            }
    }
}
