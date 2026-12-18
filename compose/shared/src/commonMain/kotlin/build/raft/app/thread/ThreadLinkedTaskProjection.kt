package build.raft.app.thread

import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SharedTasksDataStoreStatus
import build.raft.app.data.SharedTasksProjectionSlice
import build.raft.app.data.SharedTasksRouteIntent
import build.raft.app.data.TasksUiState
import build.raft.app.data.needsConversationReplyCount
import build.raft.app.get
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.parseConversationKindOrNull
import build.raft.app.taskCardReplyCount
import build.raft.app.markdown.raftMarkdownTaskRefStatusKey
import build.raft.app.memberKindWireValue
import build.raft.app.messages

internal data class ThreadLinkedTasksProjection(
    val authoritative: Boolean,
    val lookup: Map<String, TaskSummary>,
    /**
     * Task v2: the tasks listed under each message (by message id), in task-number order
     * ([threadSourceTaskLists]). A message here shows the list instead of its single task chip.
     */
    val sourceTaskLists: Map<String, List<TaskSummary>> = emptyMap(),
    /** The reader's user id: an assignee who is the reader reads "You" in those lists. */
    val viewerUserId: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ThreadLinkedTasksProjection) return false
        if (authoritative != other.authoritative) return false
        if (viewerUserId != other.viewerUserId) return false
        if (sourceTaskLists !== other.sourceTaskLists && sourceTaskLists != other.sourceTaskLists) return false
        return lookup === other.lookup || lookup == other.lookup
    }

    override fun hashCode(): Int {
        var result = authoritative.hashCode()
        result = 31 * result + lookup.hashCode()
        result = 31 * result + sourceTaskLists.hashCode()
        result = 31 * result + (viewerUserId?.hashCode() ?: 0)
        return result
    }
}

/**
 * Task v2 (slock web ChatPanel `tasksByMessageId` / `taskListsByMessageId`, ThreadPanel
 * `parentSourceTasks`): the tasks that hang under each message. A task hangs under its source
 * message (`sourceMessageId`), or under its pre-v2 host message when the DTO reports no source; a
 * channel-only task hangs under none.
 */
internal fun List<TaskSummary>.threadSourceTaskLists(): Map<String, List<TaskSummary>> {
    if (isEmpty()) return emptyMap()
    val byMessage = LinkedHashMap<String, MutableList<TaskSummary>>()
    forEach { task ->
        // Every task, a legacy one included, as web: a message with a legacy and a v2 task under it
        // lists both (its single chip gives way to the list, so the legacy one must be in it).
        val anchor = task.threadSourceTaskAnchor() ?: return@forEach
        byMessage.getOrPut(anchor) { mutableListOf() }.add(task)
    }
    if (byMessage.isEmpty()) return emptyMap()
    return byMessage
        .mapValues { (_, list) ->
            if (list.size <= 1) list else list.distinctBy { it.id }.sortedBy { it.taskNumber ?: Int.MAX_VALUE }
        }
}

/**
 * Web `(taskV2 || isTaskV2Task(t)) && t.sourceMessageId !== undefined ? t.sourceMessageId : t.messageId`
 * with the flag on: the source message when the DTO reports one (an explicit null = no message), else
 * the pre-v2 host. A pre-v2 task's `messageId` falls back to its own id on the wire, which names no message.
 */
private fun TaskSummary.threadSourceTaskAnchor(): String? {
    val anchor =
        if (sourceMessageReported) {
            sourceMessageId?.value
        } else {
            messageId?.value
        }
    return anchor?.trim()?.takeIf { it.isNotBlank() && it != id.value }
}

/** The tasks listed under [messageId] (task v2), empty when it shows none. */
internal fun ThreadLinkedTasksProjection.sourceTasksForMessageId(messageId: String): List<ThreadMessageSourceTaskItem> {
    val key = messageId.trim().takeIf { it.isNotBlank() } ?: return emptyList()
    return sourceTaskLists[key].orEmpty().map { it.toThreadMessageSourceTaskItem(viewerUserId) }
}

/** The tasks listed under [message] (task v2), empty when it shows none. */
internal fun ThreadLinkedTasksProjection.sourceTasksFor(message: RaftThreadMessageItem): List<ThreadMessageSourceTaskItem> =
    sourceTasksForMessageId(message.id)

/** A task listed under a message, looked up by id (the row's tap names the task). */
internal fun ThreadLinkedTasksProjection.sourceTaskById(taskId: String): TaskSummary? {
    val key = taskId.trim().takeIf { it.isNotBlank() } ?: return null
    return sourceTaskLists.values.firstNotNullOfOrNull { list -> list.firstOrNull { it.id.value == key } }
}

/**
 * What one row of the list under a message shows (slock web `TaskChipList`): the number, the
 * title, the size of the task's own conversation (none for a pre-v2 task, whose discussion is its
 * host message's thread), the assignee and the status.
 */
internal data class ThreadMessageSourceTaskItem(
    val taskId: String,
    val taskNumber: Int?,
    val title: String,
    val status: TaskStatus,
    val replyCount: Int,
    val assigneeId: String?,
    val assigneeKind: MemberKind?,
    val assigneeName: String?,
    /** The reader is the assignee (shown as "You"). */
    val assigneeIsViewer: Boolean,
    /** Task lives in a joint channel (`task.channelType == "joint"`): remote assignees fall back to actors/resolve. */
    val isJointChannel: Boolean = false,
    /** Carried deletion timestamp when the task's assignee is already known to be a deleted agent. */
    val assigneeDeletedAt: String? = null,
    /** Pre-v2 host message id (used only when [conversationChannelId] is null for To-answer waiting lookup). */
    val messageId: String? = null,
    /** Task v2 conversation channel id (authoritative key for To-answer waiting lookup). */
    val conversationChannelId: String? = null,
    /** Owning channel id (used to batch-fetch omitted reply counts on visible rows, slock#19439). */
    val channelId: String? = null,
    /** True when `conversationReplyCount` was omitted and this row should ask `/reply-counts` once visible. */
    val replyCountUnknown: Boolean = false,
)

internal fun TaskSummary.toThreadMessageSourceTaskItem(viewerUserId: String?): ThreadMessageSourceTaskItem {
    val person = assignee
    val assigneeId = person?.id?.value?.trim()?.takeIf { it.isNotBlank() }
    return ThreadMessageSourceTaskItem(
        taskId = id.value,
        taskNumber = taskNumber,
        title = title,
        status = status,
        replyCount = taskCardReplyCount() ?: 0,
        assigneeId = assigneeId,
        assigneeKind = person?.kind,
        assigneeName =
            person?.let { threadLinkedTaskAssigneeDisplayName() ?: it.displayName.trim().removePrefix("@").ifBlank { null } },
        assigneeIsViewer =
            person?.kind == MemberKind.Human && assigneeId != null && assigneeId == viewerUserId?.trim(),
        isJointChannel = parseConversationKindOrNull(channelType) == ConversationKind.Joint,
        assigneeDeletedAt = person?.agentDeletedAt?.takeIf { it.isNotBlank() },
        messageId = (hostMessageId ?: messageId)?.value,
        conversationChannelId = conversationChannelId?.value,
        channelId = channelId?.value,
        replyCountUnknown = needsConversationReplyCount(),
    )
}

internal fun emptyThreadLinkedTasksProjection(): ThreadLinkedTasksProjection =
    ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap())

internal fun ThreadLinkedTasksProjection.statusUpdateIntent(
    taskId: String,
    status: TaskStatus,
    /** A move into Backlog: what would bring it back (blank: none). */
    reason: String? = null,
): SharedTasksRouteIntent.UpdateStatus? =
    taskById(taskId)?.let { task -> SharedTasksRouteIntent.UpdateStatus(task, status, reason?.trim()?.takeIf { it.isNotEmpty() }) }

// Task #258: thread inline task chip opens the combined task detail panel; the
// assignee row mutates through the same typed SharedTasksRouteIntent seam the
// board's assignee pill uses (AssignTask with null assignee = unassigned).
internal fun ThreadLinkedTasksProjection.assignUpdateIntent(
    taskId: String,
    assignee: MemberProfile?,
    reason: String? = null,
    answers: List<String> = emptyList(),
): SharedTasksRouteIntent.AssignTask? =
    taskById(taskId)?.let { task ->
        SharedTasksRouteIntent.AssignTask(
            task = task,
            assignee = assignee,
            reason = reason?.trim()?.takeIf { it.isNotEmpty() },
            answers = answers,
        )
    }

internal data class ThreadLinkedTaskReferences(
    val messageIds: Set<String>,
    val taskIds: Set<String>,
    val taskNumbers: Set<Int>
) {
    val isEmpty: Boolean
        get() = messageIds.isEmpty() && taskIds.isEmpty() && taskNumbers.isEmpty()
}

internal fun RaftThreadMessageItem.withLinkedTask(linkedTask: TaskSummary?): RaftThreadMessageItem {
    linkedTask ?: return this
    return copy(
        taskId = linkedTask.id.value,
        taskNumber = linkedTask.taskNumber ?: taskNumber,
        taskStatus = linkedTask.status.toWireValue(),
        taskAssigneeKind = linkedTask.assignee?.kind?.memberKindWireValue(),
        taskAssigneeId = linkedTask.assignee?.id?.value,
        taskAssigneeName = linkedTask.threadLinkedTaskAssigneeDisplayName()
    )
}

internal fun RaftThreadMessageItem.withLinkedTaskProjection(
    projection: ThreadLinkedTasksProjection
): RaftThreadMessageItem {
    val linkedTask = projection.lookup.threadLinkedTaskForMessage(this)
    return when {
        linkedTask != null -> withLinkedTask(linkedTask)
        projection.authoritative -> withoutLinkedTask()
        else -> this
    }
}

internal fun RaftThreadMessageItem.withoutLinkedTask(): RaftThreadMessageItem =
    if (
        taskId == null &&
        taskNumber == null &&
        taskStatus == null &&
        taskAssigneeKind == null &&
        taskAssigneeId == null &&
        taskAssigneeName == null
    ) {
        this
    } else {
        copy(
            taskId = null,
            taskNumber = null,
            taskStatus = null,
            taskAssigneeKind = null,
            taskAssigneeId = null,
            taskAssigneeName = null
        )
    }

internal fun RaftThreadScreenPayload.threadLinkedTaskReferences(): ThreadLinkedTaskReferences {
    val messages = buildList {
        originMessage?.let(::add)
        addAll(this@threadLinkedTaskReferences.messages)
    }
    return ThreadLinkedTaskReferences(
        messageIds = messages.mapTo(mutableSetOf()) { it.id },
        taskIds =
            messages.mapNotNullTo(mutableSetOf()) { message ->
                message.taskId?.trim()?.takeIf { it.isNotBlank() }
            },
        taskNumbers = messages.mapNotNullTo(mutableSetOf()) { it.taskNumber }
    )
}

internal fun TasksUiState.threadLinkedTasksProjection(
    references: ThreadLinkedTaskReferences
): ThreadLinkedTasksProjection =
    when (val state = loadState) {
        is ScreenLoadState.Content ->
            ThreadLinkedTasksProjection(
                authoritative = true,
                lookup = state.data.tasks.threadLinkedTasksByMessageLookup(references)
            )
        is ScreenLoadState.Empty ->
            ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap())
        else ->
            ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap())
    }

internal fun SharedTasksProjectionSlice.threadLinkedTasksProjection(
    references: ThreadLinkedTaskReferences
): ThreadLinkedTasksProjection =
    when (status) {
        SharedTasksDataStoreStatus.Loaded ->
            ThreadLinkedTasksProjection(
                authoritative = true,
                lookup = threadLinkedTasksByMessageLookupIndexed(references)
            )
        SharedTasksDataStoreStatus.Partial ->
            ThreadLinkedTasksProjection(
                authoritative = false,
                lookup = threadLinkedTasksByMessageLookupIndexed(references)
            )
        SharedTasksDataStoreStatus.Idle ->
            ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap())
    }

private fun SharedTasksProjectionSlice.threadLinkedTasksByMessageLookupIndexed(
    references: ThreadLinkedTaskReferences
): Map<String, TaskSummary> {
    if (references.isEmpty || tasks.isEmpty()) return emptyMap()
    val index = threadLookup
    var matchedIndices: MutableSet<Int>? = null
    fun addAll(indices: List<Int>?) {
        if (indices.isNullOrEmpty()) return
        val set = matchedIndices ?: HashSet<Int>(indices.size).also { matchedIndices = it }
        set.addAll(indices)
    }
    if (references.messageIds.isNotEmpty()) {
        for (mid in references.messageIds) {
            addAll(index.indicesByMessageId[mid])
            addAll(index.indicesByTaskId[mid])
        }
    }
    if (references.taskIds.isNotEmpty()) {
        for (tid in references.taskIds) {
            addAll(index.indicesByTaskId[tid])
        }
    }
    if (references.taskNumbers.isNotEmpty()) {
        for (num in references.taskNumbers) {
            addAll(index.indicesByTaskNumber[num])
        }
    }
    val indices = matchedIndices ?: return emptyMap()
    val sorted = if (indices.size <= 1) indices else indices.sorted()
    val matched = LinkedHashMap<String, TaskSummary>(sorted.size * 3)
    for (i in sorted) {
        matched.putLinkedTaskEntries(tasks[i])
    }
    return matched
}

internal fun threadLinkedTasksProjection(
    channelProjectionSlice: SharedTasksProjectionSlice,
    serverProjectionSlice: SharedTasksProjectionSlice,
    references: ThreadLinkedTaskReferences
): ThreadLinkedTasksProjection {
    val channelProjection = channelProjectionSlice.threadLinkedTasksProjection(references)
    if (channelProjectionSlice.isExactScopeLoaded || references.isEmpty) return channelProjection
    val unscopedServerLookup =
        serverProjectionSlice.projectionIndex.unscopedTasks
            .threadLinkedTasksByMessageLookup(references)
    if (unscopedServerLookup.isEmpty()) return channelProjection
    return channelProjection.copy(
        lookup = unscopedServerLookup + channelProjection.lookup
    )
}

internal fun threadLinkedTasksLookup(
    scopedProjection: ThreadLinkedTasksProjection,
    sharedStoreProjection: ThreadLinkedTasksProjection
): ThreadLinkedTasksProjection =
    when {
        scopedProjection.authoritative && scopedProjection.lookup.isNotEmpty() ->
            scopedProjection
        sharedStoreProjection.authoritative && sharedStoreProjection.lookup.isNotEmpty() ->
            sharedStoreProjection
        scopedProjection.authoritative ->
            scopedProjection
        sharedStoreProjection.authoritative ->
            sharedStoreProjection
        else ->
            ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap())
    }

internal fun TasksUiState.threadLinkedTasksByMessageId(): Map<String, TaskSummary> {
    val content = (loadState as? ScreenLoadState.Content)?.data ?: return emptyMap()
    return content.tasks.threadLinkedTasksByMessageId()
}

internal fun List<TaskSummary>.threadLinkedTasksByMessageId(): Map<String, TaskSummary> =
    mapNotNull { task ->
        val messageId = task.messageId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        messageId to task
    }.toMap()

private const val ThreadTaskIdLookupPrefix = "task-id:"
private const val ThreadTaskNumberLookupPrefix = "task-number:"

internal fun ThreadLinkedTasksProjection.taskById(taskId: String): TaskSummary? {
    val key = taskId.trim().takeIf { it.isNotBlank() } ?: return null
    return lookup[ThreadTaskIdLookupPrefix + key]
        ?: lookup[key]?.takeIf { task -> task.id.value == key }
}

internal enum class ThreadTaskOpenRecoveryReason(
    val diagnosticValue: String,
) {
    ParentOutsideLoadedWindow("parent_outside_loaded_window"),
    StaleProvenance("stale_provenance"),
    TaskIdentityUnavailable("task_identity_unavailable"),
}

internal sealed interface ThreadTaskOpenArbitration {
    data object UseLoadedParent : ThreadTaskOpenArbitration

    data class OpenCanonical(
        val task: TaskSummary,
        val reason: ThreadTaskOpenRecoveryReason,
    ) : ThreadTaskOpenArbitration

    data class FailClosed(
        val reason: ThreadTaskOpenRecoveryReason,
    ) : ThreadTaskOpenArbitration
}

internal fun arbitrateThreadTaskOpen(
    loadedParentAvailable: Boolean,
    loadedParentProvenanceAccepted: Boolean,
    canonicalTask: TaskSummary?,
): ThreadTaskOpenArbitration {
    val recoveryReason =
        when {
            !loadedParentAvailable -> ThreadTaskOpenRecoveryReason.ParentOutsideLoadedWindow
            !loadedParentProvenanceAccepted -> ThreadTaskOpenRecoveryReason.StaleProvenance
            else -> return ThreadTaskOpenArbitration.UseLoadedParent
        }
    return canonicalTask
        ?.let { task -> ThreadTaskOpenArbitration.OpenCanonical(task, recoveryReason) }
        ?: ThreadTaskOpenArbitration.FailClosed(
            if (recoveryReason == ThreadTaskOpenRecoveryReason.ParentOutsideLoadedWindow) {
                ThreadTaskOpenRecoveryReason.TaskIdentityUnavailable
            } else {
                recoveryReason
            }
        )
}

internal inline fun ThreadTaskOpenArbitration.dispatch(
    onUseLoadedParent: () -> Unit,
    onOpenCanonical: (TaskSummary, ThreadTaskOpenRecoveryReason) -> Unit,
    onFailClosed: (ThreadTaskOpenRecoveryReason) -> Unit,
) {
    when (this) {
        ThreadTaskOpenArbitration.UseLoadedParent -> onUseLoadedParent()
        is ThreadTaskOpenArbitration.OpenCanonical -> onOpenCanonical(task, reason)
        is ThreadTaskOpenArbitration.FailClosed -> onFailClosed(reason)
    }
}

private fun <K, V> MutableMap<K, V>.putLinkedTaskIfAbsent(key: K, value: V) {
    if (!containsKey(key)) {
        put(key, value)
    }
}

private fun MutableMap<String, TaskSummary>.putLinkedTaskEntries(task: TaskSummary) {
    task.messageId?.value?.trim()?.takeIf { it.isNotBlank() }?.let { messageId ->
        put(messageId, task)
    }
    task.id.value.trim().takeIf { it.isNotBlank() }?.let { taskId ->
        putLinkedTaskIfAbsent(taskId, task)
        putLinkedTaskIfAbsent(ThreadTaskIdLookupPrefix + taskId, task)
    }
    task.taskNumber?.let { taskNumber ->
        putLinkedTaskIfAbsent(ThreadTaskNumberLookupPrefix + taskNumber, task)
    }
}

internal fun List<TaskSummary>.threadLinkedTasksByMessageLookup(): Map<String, TaskSummary> {
    if (isEmpty()) return emptyMap()
    return buildMap {
        this@threadLinkedTasksByMessageLookup.forEach { task ->
            putLinkedTaskEntries(task)
        }
    }
}

internal fun List<TaskSummary>.threadLinkedTasksByMessageLookup(
    references: ThreadLinkedTaskReferences
): Map<String, TaskSummary> {
    if (references.isEmpty || isEmpty()) return emptyMap()
    var matched: LinkedHashMap<String, TaskSummary>? = null
    forEach { task ->
        if (!task.matchesThreadLinkedTaskReferences(references)) return@forEach
        val map = matched ?: LinkedHashMap<String, TaskSummary>().also { matched = it }
        map.putLinkedTaskEntries(task)
    }
    return matched ?: emptyMap()
}

private fun TaskSummary.matchesThreadLinkedTaskReferences(references: ThreadLinkedTaskReferences): Boolean {
    if (references.messageIds.isNotEmpty()) {
        val mid = messageId?.value?.trim()?.takeIf { it.isNotBlank() }
        if (mid != null && mid in references.messageIds) return true
    }
    if (references.messageIds.isNotEmpty() || references.taskIds.isNotEmpty()) {
        val tid = id.value.trim().takeIf { it.isNotBlank() }
        if (tid != null && (tid in references.messageIds || tid in references.taskIds)) return true
    }
    if (references.taskNumbers.isNotEmpty()) {
        val num = taskNumber
        if (num != null && num in references.taskNumbers) return true
    }
    return false
}

internal fun Map<String, TaskSummary>.threadLinkedTaskForMessage(message: RaftThreadMessageItem): TaskSummary? =
    get(message.id) ?: message.taskId?.trim()?.takeIf { it.isNotBlank() }?.let { taskId ->
        get(ThreadTaskIdLookupPrefix + taskId)
    } ?: message.taskNumber?.let { taskNumber ->
        get(ThreadTaskNumberLookupPrefix + taskNumber)
    }

/**
 * Status of each task of the conversation being read, by task number, for inline `#N` chips in this
 * thread's Markdown (web MessageItem `taskByChannelNumber` looked up with `taskContextChannelId`):
 * the server tasks of [currentChannelId], then the channel's tasks (channel wins). A number is
 * unique only inside its channel, so another channel's task never counts. These are also the only
 * numbers a bare `#N` chips for; any other `#N` is plain text. The message's own linked task is
 * layered on per message body by `RaftMarkdownOwnTaskStatusScope`, as on web.
 *
 * Returns `null` until the channel or the server task slice has loaded.
 */
internal fun threadMarkdownTaskStatusesByNumber(
    channelProjectionSlice: SharedTasksProjectionSlice,
    serverProjectionSlice: SharedTasksProjectionSlice,
    loaded: Boolean,
    currentChannelId: String? = null,
): Map<Int, TaskStatus>? {
    if (!loaded) return null
    val channelStatuses = channelProjectionSlice.threadLookup.statusesByNumber
    val serverTasks = serverProjectionSlice.projectionIndex.tasksForChannelId(currentChannelId)
    if (
        serverTasks.isEmpty() ||
        currentChannelId == null ||
        channelProjectionSlice.sharesOriginServerIndex(serverProjectionSlice)
    ) {
        return channelStatuses
    }
    val statuses = LinkedHashMap<Int, TaskStatus>(serverTasks.size + channelStatuses.size)
    serverTasks.forEach { task ->
        if (task.channelId?.value != currentChannelId) return@forEach
        task.taskNumber?.takeIf { it > 0 }?.let { statuses[it] = task.status }
    }
    statuses.putAll(channelStatuses)
    return statuses
}

internal fun threadMarkdownTaskStatusesByNumber(
    channelTasks: List<TaskSummary>,
    serverProjectionSlice: SharedTasksProjectionSlice,
    loaded: Boolean,
    currentChannelId: String? = null,
): Map<Int, TaskStatus>? {
    if (!loaded) return null
    return threadMarkdownTaskStatusesByNumber(
        channelTasks = channelTasks,
        serverTasks = serverProjectionSlice.projectionIndex.tasksForChannelId(currentChannelId),
        loaded = true,
        currentChannelId = currentChannelId,
    )
}

internal fun threadMarkdownTaskStatusesByNumber(
    channelTasks: List<TaskSummary>,
    serverTasks: List<TaskSummary>,
    loaded: Boolean,
    currentChannelId: String? = null,
): Map<Int, TaskStatus>? {
    if (!loaded) return null
    val statuses = LinkedHashMap<Int, TaskStatus>()
    serverTasks.forEach { task ->
        if (currentChannelId == null || task.channelId?.value != currentChannelId) return@forEach
        task.taskNumber?.takeIf { it > 0 }?.let { statuses[it] = task.status }
    }
    channelTasks.forEach { task -> task.taskNumber?.takeIf { it > 0 }?.let { statuses[it] = task.status } }
    return statuses
}

/**
 * Title of each task of the conversation being read, by task number (web MessageItem
 * `taskByChannelNumber` for `taskContextChannelId`, botiverse/slock #15631): server tasks of
 * [currentChannelId], then channel tasks, then [currentTask] (the task conversation's own task,
 * when loaded), so a hand-off card shows `#N <title>` (or `#N` alone before the task arrives).
 */
internal fun threadTaskTitlesByNumber(
    channelTasks: List<TaskSummary>,
    serverProjectionSlice: SharedTasksProjectionSlice,
    currentChannelId: String? = null,
    currentTask: TaskSummary? = null,
): Map<Int, String> =
    threadTaskTitlesByNumber(
        channelTasks = channelTasks,
        serverTasks = serverProjectionSlice.projectionIndex.tasksForChannelId(currentChannelId),
        currentChannelId = currentChannelId,
        currentTask = currentTask,
    )

internal fun threadTaskTitlesByNumber(
    channelTasks: List<TaskSummary>,
    serverTasks: List<TaskSummary>,
    currentChannelId: String? = null,
    currentTask: TaskSummary? = null,
): Map<Int, String> {
    val titles = LinkedHashMap<Int, String>()
    serverTasks.forEach { task ->
        if (currentChannelId == null || task.channelId?.value != currentChannelId) return@forEach
        val number = task.taskNumber?.takeIf { it > 0 } ?: return@forEach
        val title = task.title.trim().takeIf { it.isNotEmpty() } ?: return@forEach
        titles[number] = title
    }
    channelTasks.forEach { task ->
        val number = task.taskNumber?.takeIf { it > 0 } ?: return@forEach
        val title = task.title.trim().takeIf { it.isNotEmpty() } ?: return@forEach
        titles[number] = title
    }
    currentTask?.let { task ->
        val number = task.taskNumber?.takeIf { it > 0 } ?: return@let
        val title = task.title.trim().takeIf { it.isNotEmpty() } ?: return@let
        titles[number] = title
    }
    return titles
}

/**
 * Task status by conversation for `#proj:#7` / `dm:@peer:#7` chips ([raftMarkdownTaskRefStatusKey]),
 * Web `taskRefKey(channelId, number)`: a qualified ref only ever shows its own conversation's task.
 * Channels are keyed by the task's channel name. A DM task's channel name is not the peer, so DM
 * tasks are keyed only for the DM being read ([currentDirectMessagePeerName], its channel tasks).
 */
internal fun threadMarkdownTaskRefStatuses(
    channelProjectionSlice: SharedTasksProjectionSlice,
    serverProjectionSlice: SharedTasksProjectionSlice,
    currentDirectMessagePeerName: String? = null,
): Map<String, TaskStatus> {
    val serverRefStatuses = serverProjectionSlice.projectionIndex.nonDmRefStatuses
    val peer = currentDirectMessagePeerName?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
    if (peer == null && channelProjectionSlice.sharesOriginServerIndex(serverProjectionSlice)) {
        return serverRefStatuses
    }
    var overrides: LinkedHashMap<String, TaskStatus>? = null
    if (!channelProjectionSlice.sharesOriginServerIndex(serverProjectionSlice)) {
        val channelRefStatuses = channelProjectionSlice.projectionIndex.nonDmRefStatuses
        channelRefStatuses.forEach { (key, status) ->
            if (serverRefStatuses[key] != status) {
                val map = overrides ?: LinkedHashMap<String, TaskStatus>().also { overrides = it }
                map[key] = status
            }
        }
    }
    if (peer != null) {
        channelProjectionSlice.threadLookup.statusesByNumber.forEach { (number, status) ->
            val key = raftMarkdownTaskRefStatusKey(number, directMessagePeerName = peer) ?: return@forEach
            if (serverRefStatuses[key] != status) {
                val map = overrides ?: LinkedHashMap<String, TaskStatus>().also { overrides = it }
                map[key] = status
            }
        }
    }
    val delta = overrides ?: return serverRefStatuses
    if (serverRefStatuses.isEmpty()) return delta
    return OverlayTaskStatusMap(base = serverRefStatuses, overrides = delta)
}

internal fun threadMarkdownTaskRefStatuses(
    channelTasks: List<TaskSummary>,
    serverProjectionSlice: SharedTasksProjectionSlice,
    currentDirectMessagePeerName: String? = null,
): Map<String, TaskStatus> {
    val serverRefStatuses = serverProjectionSlice.projectionIndex.nonDmRefStatuses
    val peer = currentDirectMessagePeerName?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
    var overrides: LinkedHashMap<String, TaskStatus>? = null
    channelTasks.forEach { task ->
        val number = task.taskNumber?.takeIf { it > 0 } ?: return@forEach
        if (task.channelType == "dm") return@forEach
        val name = task.channelName?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() } ?: return@forEach
        val key = raftMarkdownTaskRefStatusKey(number, channelName = name) ?: return@forEach
        if (serverRefStatuses[key] != task.status) {
            val map = overrides ?: LinkedHashMap<String, TaskStatus>().also { overrides = it }
            map[key] = task.status
        }
    }
    if (peer != null) {
        channelTasks.forEach { task ->
            val number = task.taskNumber?.takeIf { it > 0 } ?: return@forEach
            val key = raftMarkdownTaskRefStatusKey(number, directMessagePeerName = peer) ?: return@forEach
            if (serverRefStatuses[key] != task.status) {
                val map = overrides ?: LinkedHashMap<String, TaskStatus>().also { overrides = it }
                map[key] = task.status
            }
        }
    }
    val delta = overrides ?: return serverRefStatuses
    if (serverRefStatuses.isEmpty()) return delta
    return OverlayTaskStatusMap(base = serverRefStatuses, overrides = delta)
}

/**
 * Zero-copy read-only overlay over a large server-wide [base] task-ref map so per-channel/DM
 * overrides do not clone thousands of entries on the main thread during thread/channel open.
 */
private class OverlayTaskStatusMap(
    private val base: Map<String, TaskStatus>,
    private val overrides: Map<String, TaskStatus>,
) : AbstractMap<String, TaskStatus>() {
    override fun get(key: String): TaskStatus? = overrides[key] ?: base[key]

    override fun containsKey(key: String): Boolean = overrides.containsKey(key) || base.containsKey(key)

    override val entries: Set<Map.Entry<String, TaskStatus>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val merged = LinkedHashMap<String, TaskStatus>(base.size + overrides.size)
        merged.putAll(base)
        merged.putAll(overrides)
        merged.entries
    }
}

internal fun threadMarkdownTaskRefStatuses(
    channelTasks: List<TaskSummary>,
    serverTasks: List<TaskSummary>,
    currentDirectMessagePeerName: String? = null,
): Map<String, TaskStatus> {
    val statuses = LinkedHashMap<String, TaskStatus>()
    (serverTasks + channelTasks).forEach { task ->
        val number = task.taskNumber?.takeIf { it > 0 } ?: return@forEach
        if (task.channelType == "dm") return@forEach
        val name = task.channelName?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() } ?: return@forEach
        raftMarkdownTaskRefStatusKey(number, channelName = name)?.let { statuses[it] = task.status }
    }
    val peer = currentDirectMessagePeerName?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
    if (peer != null) {
        channelTasks.forEach { task ->
            val number = task.taskNumber?.takeIf { it > 0 } ?: return@forEach
            raftMarkdownTaskRefStatusKey(number, directMessagePeerName = peer)?.let { statuses[it] = task.status }
        }
    }
    return statuses
}

/**
 * Either task slice feeding the thread's inline task chips has loaded at least once. A slice that
 * was demoted to [SharedTasksDataStoreStatus.Partial] (canonical conflict, refetch pending) but
 * still holds tasks counts as loaded, so chips do not flip back to the legacy style meanwhile.
 */
internal fun threadMarkdownTaskSourceLoaded(
    channelProjectionSlice: SharedTasksProjectionSlice,
    serverProjectionSlice: SharedTasksProjectionSlice,
): Boolean = channelProjectionSlice.hasUsableTasks() || serverProjectionSlice.hasUsableTasks()

private fun SharedTasksProjectionSlice.hasUsableTasks(): Boolean =
    status == SharedTasksDataStoreStatus.Loaded ||
        (status == SharedTasksDataStoreStatus.Partial && tasks.isNotEmpty())
