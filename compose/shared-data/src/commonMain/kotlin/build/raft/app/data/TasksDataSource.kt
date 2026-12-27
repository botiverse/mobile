package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.toRaftAvatarLabel
import build.raft.app.MemberKindWireContract
import build.raft.app.projectionRejectingDiagnosticsLogger
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.strictMemberKindOrNull
import build.raft.app.strictTaskStatusOrNull
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

private val tasksJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

class SharedTasksDataSource(
    private val api: RaftTasksApi,
    private val diagnosticsLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger
) : SharedTasksRemoteDataSource {
    private data class InFlightCountsKey(
        val serverId: String,
        val countsKey: String,
    )

    private val typedApi = RaftTasksApiClient(api, diagnosticsLogger)
    private val inFlightCountsLock = SynchronizedObject()
    private val inFlightCounts = mutableMapOf<InFlightCountsKey, CompletableDeferred<ServerTaskCountsResult?>>()

    private fun invalidateInFlightCounts() {
        synchronized(inFlightCountsLock) {
            inFlightCounts.clear()
        }
    }

    override suspend fun loadTasks(
        serverId: ServerId,
        filter: TaskFilter,
        priority: DataRequestPriority
    ): DataResult<TaskSnapshot> =
        try {
            typedApi.serverTasks(serverId, priority, filter)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_network", retryable = true))
        }

    /** Paginated summary page (task #345); see [TasksPageResult]. */
    override suspend fun loadServerTasksPage(
        serverId: ServerId,
        limit: Int,
        cursor: String?,
        priority: DataRequestPriority,
        status: String?
    ): TasksPageResult =
        try {
            typedApi.serverTasksPage(serverId, priority, limit, cursor, status)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            TasksPageResult.Error(code = "tasks_page_network")
        }

    override suspend fun loadServerTaskQueryPage(
        serverId: ServerId,
        filters: ServerTaskBoardFilters,
        sort: ServerTaskSort,
        limit: Int,
        cursor: String?,
        priority: DataRequestPriority
    ): TasksPageResult =
        try {
            typedApi.serverTasksQueryPage(serverId, priority, filters, sort, limit, cursor)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            TasksPageResult.Error(code = "tasks_page_network")
        }

    override suspend fun loadServerTaskCounts(
        serverId: ServerId,
        filters: ServerTaskBoardFilters,
        priority: DataRequestPriority
    ): ServerTaskCountsResult {
        val key = InFlightCountsKey(serverId = serverId.value, countsKey = tasksCountsKey(filters))
        while (true) {
            var isLeader = false
            val entry =
                synchronized(inFlightCountsLock) {
                    inFlightCounts[key] ?: CompletableDeferred<ServerTaskCountsResult?>().also {
                        inFlightCounts[key] = it
                        isLeader = true
                    }
                }
            if (!isLeader) {
                val shared = entry.await()
                if (shared != null) return shared
                currentCoroutineContext().ensureActive()
                continue
            }
            var completedResult: ServerTaskCountsResult? = null
            try {
                val result =
                    try {
                        typedApi.serverTaskCounts(serverId, priority, filters)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        ServerTaskCountsResult.Error(code = "tasks_counts_network")
                    }
                completedResult = result
                return result
            } finally {
                synchronized(inFlightCountsLock) {
                    if (inFlightCounts[key] === entry) inFlightCounts.remove(key)
                }
                entry.complete(completedResult)
            }
        }
    }

    override suspend fun loadChannelTasks(
        serverId: ServerId,
        channelId: ChannelId,
        filter: TaskFilter,
        priority: DataRequestPriority
    ): DataResult<TaskSnapshot> =
        try {
            typedApi.channelTasks(serverId, channelId, priority, filter)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_network", retryable = true))
        }

    /**
     * Batch-fetches `conversationReplyCount` for channel tasks whose count was omitted by
     * `GET /api/tasks/channel/:channelId` (slock#19439). Splits into batches of at most
     * [TASK_REPLY_COUNTS_MAX_IDS] (100), forwards cross-server [serverId], and stops early on
     * `404`/`405`/`501` ([ChannelTaskReplyCountsResult.Unsupported]) so older servers degrade silently.
     */
    override suspend fun loadChannelTaskReplyCounts(
        serverId: ServerId,
        channelId: ChannelId,
        taskIds: List<TaskId>,
        priority: DataRequestPriority
    ): ChannelTaskReplyCountsResult {
        val uniqueIds =
            taskIds.mapNotNull { id ->
                id.value.trim().takeIf(String::isNotEmpty)?.let(::TaskId)
            }.distinct()
        if (uniqueIds.isEmpty()) return ChannelTaskReplyCountsResult.Counts(emptyMap())
        val merged = LinkedHashMap<TaskId, Int>(uniqueIds.size)
        for (batch in uniqueIds.chunked(TASK_REPLY_COUNTS_MAX_IDS)) {
            val batchResult =
                try {
                    typedApi.channelTaskReplyCounts(serverId, channelId, batch, priority)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    ChannelTaskReplyCountsResult.Error(code = "tasks_reply_counts_network", retryable = true)
                }
            when (batchResult) {
                is ChannelTaskReplyCountsResult.Counts -> merged.putAll(batchResult.counts)
                ChannelTaskReplyCountsResult.Unsupported ->
                    return if (merged.isEmpty()) ChannelTaskReplyCountsResult.Unsupported else ChannelTaskReplyCountsResult.Counts(merged)
                ChannelTaskReplyCountsResult.ChannelNotFound ->
                    return if (merged.isEmpty()) ChannelTaskReplyCountsResult.ChannelNotFound else ChannelTaskReplyCountsResult.Counts(merged)
                is ChannelTaskReplyCountsResult.Error ->
                    return if (merged.isEmpty()) batchResult else ChannelTaskReplyCountsResult.Counts(merged)
            }
        }
        return ChannelTaskReplyCountsResult.Counts(merged)
    }

    override suspend fun loadChannelTaskByNumber(
        serverId: ServerId,
        channelId: ChannelId,
        taskNumber: Int,
        priority: DataRequestPriority
    ): DataResult<TaskActionResult> =
        try {
            typedApi.taskByNumber(serverId, channelId, taskNumber, priority)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_number_network", retryable = true))
        }

    override suspend fun updateTaskStatus(
        serverId: ServerId,
        taskId: TaskId,
        status: TaskStatus
    ): DataResult<TaskActionResult> = updateTaskStatus(serverId, taskId, status, reason = null)

    override suspend fun updateTaskStatus(
        serverId: ServerId,
        taskId: TaskId,
        status: TaskStatus,
        reason: String?
    ): DataResult<TaskActionResult> {
        invalidateInFlightCounts()
        return try {
            typedApi.updateTaskStatus(serverId, taskId, status, reason)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_status_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    override suspend fun assignTask(
        serverId: ServerId,
        taskId: TaskId,
        assignee: MemberProfile?,
        expectedRevision: Long?
    ): DataResult<TaskActionResult> = assignTask(serverId, taskId, assignee, expectedRevision, reason = null)

    override suspend fun assignTask(
        serverId: ServerId,
        taskId: TaskId,
        assignee: MemberProfile?,
        expectedRevision: Long?,
        reason: String?
    ): DataResult<TaskActionResult> = assignTask(serverId, taskId, assignee, expectedRevision, reason, answers = emptyList())

    override suspend fun assignTask(
        serverId: ServerId,
        taskId: TaskId,
        assignee: MemberProfile?,
        expectedRevision: Long?,
        reason: String?,
        answers: List<String>,
    ): DataResult<TaskActionResult> = assignTask(serverId, taskId, assignee, expectedRevision, reason, answers, answerIndex = null)

    override suspend fun assignTask(
        serverId: ServerId,
        taskId: TaskId,
        assignee: MemberProfile?,
        expectedRevision: Long?,
        reason: String?,
        answers: List<String>,
        answerIndex: Int?,
    ): DataResult<TaskActionResult> {
        invalidateInFlightCounts()
        return try {
            typedApi.assignTask(serverId, taskId, assignee, expectedRevision, reason, answers, answerIndex)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_assign_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    override suspend fun amendTask(
        serverId: ServerId,
        taskId: TaskId,
        patch: TaskAmendPatch,
        expectedRevision: Long?
    ): TaskAmendResult {
        invalidateInFlightCounts()
        return try {
            typedApi.amendTask(serverId, taskId, patch, expectedRevision)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            TaskAmendResult.Failed(ScreenError(code = "tasks_amend_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    override suspend fun updateTaskAfter(
        serverId: ServerId,
        taskId: TaskId,
        add: List<Int>,
        remove: List<Int>,
        expectedRevision: Long?,
    ): TaskAfterUpdateResult {
        invalidateInFlightCounts()
        return try {
            typedApi.updateTaskAfter(serverId, taskId, add, remove, expectedRevision)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            TaskAfterUpdateResult.Failed(ScreenError(code = "tasks_after_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    override suspend fun deleteTask(serverId: ServerId, taskId: TaskId): DataResult<Unit> {
        invalidateInFlightCounts()
        return try {
            typedApi.deleteTask(serverId, taskId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_delete_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    /**
     * Batch-create channel tasks. Titles are passed through as-is here — the typed
     * client trims them when serializing — so an empty/blank title list will surface
     * upstream as a server-side validation error rather than getting silently dropped.
     * Callers should pre-filter (see [SharedTasksViewModel] which discards blanks
     * before dispatching).
     */
    override suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        titles: List<String>
    ): DataResult<TaskSnapshot> = createTasks(serverId, channelId, titles, status = null)

    /** [status] (task v2, web `createTasks(..., status)`): every created task starts in it; null sends none. */
    override suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        titles: List<String>,
        status: TaskStatus?
    ): DataResult<TaskSnapshot> {
        invalidateInFlightCounts()
        return try {
            typedApi.createTasks(
                serverId = serverId,
                channelId = channelId,
                drafts = titles.map { TaskCreateDraft(title = it) },
                priority = DataRequestPriority.Foreground,
                status = status
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_create_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    /**
     * Task v2 "Create Task from Message" (slock web `CreateTaskDialog` → taskStore `createTasks`):
     * `POST /tasks/channel/:channelId` `{ tasks: [{ title, sourceMessageId }] }`, every task hanging
     * under [sourceMessageId]. Blank titles are dropped here; none left is an Empty result. [status]:
     * the status every task starts in (`{ tasks, status }`, slock #12963); null sends none.
     */
    suspend fun createTasksFromMessage(
        serverId: ServerId,
        channelId: ChannelId,
        titles: List<String>,
        sourceMessageId: MessageId,
        status: TaskStatus? = null,
    ): DataResult<TaskSnapshot> {
        val drafts = titles.map { it.trim() }.filter { it.isNotBlank() }.map { TaskCreateDraft(title = it, sourceMessageId = sourceMessageId) }
        if (drafts.isEmpty()) return DataResult.Empty(EmptyReason.NoTasks)
        invalidateInFlightCounts()
        return try {
            typedApi.createTasks(
                serverId = serverId,
                channelId = channelId,
                drafts = drafts,
                priority = DataRequestPriority.Foreground,
                status = status
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_create_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    /**
     * Task v2 "New task" from the Tasks page (slock web `CreateTaskMessageDialog` → taskStore `createTasks`):
     * `POST /tasks/channel/:channelId` `{ tasks: [{ title, description? }], status?, sourceRandomId? }`.
     * [sourceRandomId] lets a retry reuse the already-posted source message instead of duplicating it.
     */
    suspend fun createTaskFromMessageText(
        serverId: ServerId,
        channelId: ChannelId,
        draft: TaskCreateDraft,
        status: TaskStatus? = null,
        sourceRandomId: String? = null,
    ): DataResult<TaskSnapshot> {
        val cleanedTitle = draft.title.trim()
        if (cleanedTitle.isBlank()) return DataResult.Empty(EmptyReason.NoTasks)
        val cleanedDraft =
            TaskCreateDraft(
                title = cleanedTitle,
                description = draft.description?.trim()?.takeIf { it.isNotBlank() },
            )
        invalidateInFlightCounts()
        return try {
            typedApi.createTasks(
                serverId = serverId,
                channelId = channelId,
                drafts = listOf(cleanedDraft),
                priority = DataRequestPriority.Foreground,
                status = status,
                sourceRandomId = sourceRandomId,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_create_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }

    /**
     * Task v2 `POST /api/tasks/:taskId/conversation` (slock `routes/tasks.ts`): idempotently ensures the
     * task's conversation and answers this server's LOCAL conversation id (a joint surface's
     * projection, else the canonical one). 409 `task_v2_not_enabled` / `task_without_conversation`
     * means the task has no conversation to open.
     */
    override suspend fun openTaskConversation(serverId: ServerId, taskId: TaskId): DataResult<TaskConversationOpenResult> =
        try {
            api.openTaskConversation(serverId, taskId).toTaskConversationOpenResult(diagnosticsLogger)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_conversation_network", retryable = true))
        }

    /**
     * Task v2: follow a task's conversation (`POST /api/channels/threads/follow {threadChannelId}`,
     * web `tasksBatch.ts` `followTask`).
     */
    override suspend fun followTaskConversation(
        serverId: ServerId,
        conversationChannelId: ChannelId,
    ): DataResult<Unit> =
        try {
            api.followTaskConversation(serverId, conversationChannelId).toTaskFollowResult()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_follow_network", retryable = true))
        }

    suspend fun convertMessageToTask(serverId: ServerId, messageId: MessageId): DataResult<TaskConvertResult> {
        invalidateInFlightCounts()
        return try {
            typedApi.convertMessage(serverId, messageId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "tasks_convert_message_network", retryable = true))
        } finally {
            invalidateInFlightCounts()
        }
    }
}

/**
 * Converts the canonical message row into a task and commits the result through
 * [SharedTasksDataStore]. Since v1.4 the server creates a canonical `tasks` row with
 * its OWN id and links it to the converted message through `messageId` /
 * `hostMessageId` (slock `taskService.convertMessageToTask`), so the task is
 * identified by that link, not by `task.id == messageId` (that only holds for
 * pre-v1.4 message-tasks). A successful response without a task projection performs
 * one bounded server-scope refresh and accepts success only when a task linked to
 * this message is present; it never fabricates a task id or task number.
 */
@RaftCoreInternalApi suspend fun convertMessageToCanonicalTask(
    serverId: ServerId?,
    messageId: MessageId,
    tasksDataSource: SharedTasksDataSource,
    tasksDataStore: SharedTasksDataStore?,
    diagnosticsLogger: (String) -> Unit = {}
): DataResult<TaskSummary> {
    val resolvedServerId = serverId
        ?: return DataResult.Error(ScreenError(code = "selected_server_missing", retryable = false))
    val convertResult = tasksDataSource.convertMessageToTask(resolvedServerId, messageId)
    val accepted =
        when (convertResult) {
            is DataResult.Content -> convertResult.data
            is DataResult.Empty -> return convertResult
            is DataResult.Error -> return convertResult
            is DataResult.NoPermission -> return convertResult
        }
    val responseTask = accepted.task
    if (responseTask != null) {
        if (!responseTask.isConversionOf(messageId)) {
            return DataResult.Error(
                ScreenError(code = "tasks_convert_message_identity_mismatch", retryable = false)
            )
        }
        val sharedStore = tasksDataStore
            ?: return DataResult.Error(ScreenError(code = "tasks_store_missing", retryable = false))
        val outcome = sharedStore.upsertTaskForCurrentServer(resolvedServerId.value, responseTask)
            ?: return DataResult.Error(ScreenError(code = "tasks_owner_changed", retryable = true))
        if (outcome == SharedTaskFactFoldOutcome.Conflict) {
            return DataResult.Error(ScreenError(code = "tasks_canonical_conflict", retryable = true))
        }
        diagnosticsLogger(
            "tasks_convert_projection source=response taskId=${responseTask.id.value} serverId=${resolvedServerId.value}"
        )
        return DataResult.Content(responseTask)
    }

    val sharedStore = tasksDataStore
        ?: return DataResult.Error(ScreenError(code = "tasks_store_missing", retryable = false))
    diagnosticsLogger(
        "tasks_convert_projection source=canonical_refresh_start messageId=${messageId.value} " +
            "serverId=${resolvedServerId.value}"
    )
    val refreshed =
        sharedStore.loadSnapshot(
            serverId = resolvedServerId.value,
            scope = SharedTasksScope.Server,
            forceRefresh = true
        ) {
            tasksDataSource.loadTasks(
                serverId = resolvedServerId,
                filter = TaskFilter(),
                priority = DataRequestPriority.Foreground
            )
        }
    return when (refreshed) {
        is DataResult.Content -> {
            val task = refreshed.data.tasks.firstOrNull { candidate -> candidate.isConversionOf(messageId) }
                ?: run {
                    diagnosticsLogger(
                        "tasks_convert_projection source=canonical_refresh_missing messageId=${messageId.value} " +
                            "serverId=${resolvedServerId.value} tasks=${refreshed.data.tasks.size}"
                    )
                    return DataResult.Error(
                        ScreenError(code = "tasks_convert_message_projection_missing", retryable = true)
                    )
                }
            diagnosticsLogger(
                "tasks_convert_projection source=canonical_refresh taskId=${task.id.value} " +
                    "serverId=${resolvedServerId.value}"
            )
            DataResult.Content(task)
        }
        is DataResult.Empty -> {
            diagnosticsLogger(
                "tasks_convert_projection source=canonical_refresh_missing messageId=${messageId.value} " +
                    "serverId=${resolvedServerId.value} tasks=0"
            )
            DataResult.Error(ScreenError(code = "tasks_convert_message_projection_missing", retryable = true))
        }
        is DataResult.Error -> refreshed
        is DataResult.NoPermission -> refreshed
    }
}

/**
 * Whether [this] task is the result of converting [messageId]: linked through its host
 * message (`messageId` / `hostMessageId`, the canonical v1.4+ shape where `id` is the
 * task's own id), or a pre-v1.4 message-task whose id is the message id.
 */
@RaftCoreInternalApi fun TaskSummary.isConversionOf(messageId: MessageId): Boolean =
    id.value == messageId.value ||
        hostMessageId?.value == messageId.value ||
        this.messageId?.value == messageId.value

data class TaskCreateDraft(
    val title: String,
    val description: String? = null,
    /** Task v2 "Create Task from Message": the message the task hangs under. */
    val sourceMessageId: MessageId? = null
)

private suspend fun RaftNetworkClient.serverTasks(
    priority: DataRequestPriority,
    serverId: ServerId
): HomeNetworkResponse =
    request(priority, "tasks/server", serverIdOverride = serverId)

/**
 * Paginated server Tasks read (task #345). `detail=summary&limit=<n>` plus an
 * opaque `cursor` for subsequent pages. `cursor` is only sent alongside a
 * `limit` (the server 400s a cursor without a page size).
 */
private suspend fun RaftNetworkClient.serverTasksPage(
    priority: DataRequestPriority,
    serverId: ServerId,
    detail: String?,
    limit: Int?,
    cursor: String?,
    status: String? = null,
): HomeNetworkResponse {
    val query = buildList {
        detail?.let { add("detail" to it) }
        // An optional status filter composes with limit/cursor server-side.
        status?.takeIf { it.isNotBlank() }?.let { add("status" to it) }
        limit?.let { add("limit" to it.toString()) }
        // A cursor without a limit is invalid server-side; never send it alone.
        cursor?.takeIf { it.isNotBlank() && limit != null }?.let { add("cursor" to it) }
    }
    return request(priority, "tasks/server", serverIdOverride = serverId, query = query)
}

private suspend fun RaftNetworkClient.channelTasks(
    priority: DataRequestPriority,
    channelId: ChannelId,
    serverId: ServerId
): HomeNetworkResponse =
    request(priority, "tasks/channel/${channelId.value}", serverIdOverride = serverId)

private suspend fun RaftNetworkClient.claimTask(
    priority: DataRequestPriority,
    taskId: TaskId
): HomeNetworkResponse =
    request(priority, "tasks/${taskId.value}/claim", method = "PATCH")

private suspend fun RaftNetworkClient.updateTaskStatus(
    priority: DataRequestPriority,
    taskId: TaskId,
    bodyText: String
): HomeNetworkResponse =
    request(priority, "tasks/${taskId.value}/status", method = "PATCH", bodyText = bodyText)

@RaftCoreInternalApi class NetworkRaftTasksApi(
    private val networkClient: RaftNetworkClient
) : RaftTasksApi {
    override suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.request(priority, "tasks/server", serverIdOverride = serverId)

    override suspend fun serverTasksPage(
        serverId: ServerId,
        priority: DataRequestPriority,
        detail: String?,
        limit: Int?,
        cursor: String?,
        status: String?,
    ): HomeNetworkResponse =
        networkClient.serverTasksPage(priority, serverId, detail, limit, cursor, status)

    override suspend fun serverTasksQuery(
        serverId: ServerId,
        priority: DataRequestPriority,
        query: List<Pair<String, String>>,
    ): HomeNetworkResponse =
        networkClient.request(priority, "tasks/server", serverIdOverride = serverId, query = query)

    override suspend fun serverTaskCounts(
        serverId: ServerId,
        priority: DataRequestPriority,
        query: List<Pair<String, String>>,
    ): HomeNetworkResponse =
        networkClient.request(priority, "tasks/server/counts", serverIdOverride = serverId, query = query)

    override suspend fun channelTasks(channelId: ChannelId, priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.request(priority, "tasks/channel/${channelId.value}")

    override suspend fun channelTasks(
        serverId: ServerId,
        channelId: ChannelId,
        priority: DataRequestPriority
    ): HomeNetworkResponse =
        networkClient.request(priority, "tasks/channel/${channelId.value}", serverIdOverride = serverId)

    override suspend fun channelTaskReplyCounts(
        serverId: ServerId,
        channelId: ChannelId,
        taskIds: List<TaskId>,
        priority: DataRequestPriority
    ): HomeNetworkResponse =
        networkClient.request(
            priority = priority,
            path = "tasks/channel/${channelId.value}/reply-counts",
            serverIdOverride = serverId,
            query = listOf("taskIds" to taskIds.joinToString(",") { it.value }),
        )

    override suspend fun taskByNumber(
        channelId: ChannelId,
        taskNumber: Int,
        priority: DataRequestPriority
    ): HomeNetworkResponse =
        networkClient.request(priority, "tasks/channel/${channelId.value}/number/$taskNumber")

    override suspend fun taskByNumber(
        serverId: ServerId,
        channelId: ChannelId,
        taskNumber: Int,
        priority: DataRequestPriority
    ): HomeNetworkResponse =
        networkClient.request(
            priority,
            "tasks/channel/${channelId.value}/number/$taskNumber",
            serverIdOverride = serverId
        )

    override suspend fun createTasks(
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority
    ): HomeNetworkResponse =
        networkClient.request(
            priority = priority,
            path = "tasks/channel/${channelId.value}",
            method = "POST",
            bodyText = buildSharedTasksCreateBody(drafts)
        )

    override suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority
    ): HomeNetworkResponse = createTasks(serverId, channelId, drafts, priority, status = null)

    override suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority,
        status: TaskStatus?
    ): HomeNetworkResponse = createTasks(serverId, channelId, drafts, priority, status, sourceRandomId = null)

    override suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority,
        status: TaskStatus?,
        sourceRandomId: String?
    ): HomeNetworkResponse =
        networkClient.request(
            priority = priority,
            path = "tasks/channel/${channelId.value}",
            method = "POST",
            bodyText = buildSharedTasksCreateBody(drafts, status, sourceRandomId),
            serverIdOverride = serverId
        )

    override suspend fun claimTask(taskId: TaskId): HomeNetworkResponse =
        networkClient.request(DataRequestPriority.Foreground, "tasks/${taskId.value}/claim", method = "PATCH")

    override suspend fun claimTask(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        networkClient.request(
            DataRequestPriority.Foreground,
            "tasks/${taskId.value}/claim",
            method = "PATCH",
            serverIdOverride = serverId
        )

    override suspend fun convertMessage(messageId: MessageId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "tasks/convert-message",
            method = "POST",
            bodyText = buildSharedTaskConvertBody(messageId)
        )

    override suspend fun convertMessage(serverId: ServerId, messageId: MessageId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "tasks/convert-message",
            method = "POST",
            bodyText = buildSharedTaskConvertBody(messageId),
            serverIdOverride = serverId
        )

    override suspend fun unclaimTask(taskId: TaskId): HomeNetworkResponse =
        networkClient.request(DataRequestPriority.Foreground, "tasks/${taskId.value}/unclaim", method = "PATCH")

    override suspend fun openTaskConversation(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "tasks/${taskId.value}/conversation",
            method = "POST",
            serverIdOverride = serverId
        )

    override suspend fun followTaskConversation(
        serverId: ServerId,
        conversationChannelId: ChannelId,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "channels/threads/follow",
            method = "POST",
            bodyText = buildSharedTaskFollowBody(conversationChannelId),
            serverIdOverride = serverId
        )

    override suspend fun unclaimTask(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        networkClient.request(
            DataRequestPriority.Foreground,
            "tasks/${taskId.value}/unclaim",
            method = "PATCH",
            serverIdOverride = serverId
        )

    override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): HomeNetworkResponse =
        networkClient.updateTaskStatus(
            DataRequestPriority.Foreground,
            taskId,
            buildSharedTaskStatusBody(status)
        )

    override suspend fun assignTask(taskId: TaskId, bodyText: String): HomeNetworkResponse =
        networkClient.request(
            DataRequestPriority.Foreground,
            "tasks/${taskId.value}/assignee",
            method = "PATCH",
            bodyText = bodyText
        )

    override suspend fun assignTask(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse =
        networkClient.request(
            DataRequestPriority.Foreground,
            "tasks/${taskId.value}/assignee",
            method = "PATCH",
            bodyText = bodyText,
            serverIdOverride = serverId
        )

    override suspend fun amendTask(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse =
        networkClient.request(
            DataRequestPriority.Foreground,
            "tasks/${taskId.value}",
            method = "PATCH",
            bodyText = bodyText,
            serverIdOverride = serverId
        )

    override suspend fun updateTaskAfter(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse =
        networkClient.request(
            DataRequestPriority.Foreground,
            "tasks/${taskId.value}/after",
            method = "POST",
            bodyText = bodyText,
            serverIdOverride = serverId
        )

    override suspend fun updateTaskStatus(
        serverId: ServerId,
        taskId: TaskId,
        status: TaskStatus
    ): HomeNetworkResponse = updateTaskStatus(serverId, taskId, status, reason = null)

    override suspend fun updateTaskStatus(
        serverId: ServerId,
        taskId: TaskId,
        status: TaskStatus,
        reason: String?
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "tasks/${taskId.value}/status",
            method = "PATCH",
            bodyText = buildSharedTaskStatusBody(status, reason),
            serverIdOverride = serverId
        )

    override suspend fun deleteTask(taskId: TaskId): HomeNetworkResponse =
        networkClient.request(DataRequestPriority.Foreground, "tasks/${taskId.value}", method = "DELETE")

    override suspend fun deleteTask(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        networkClient.request(
            DataRequestPriority.Foreground,
            "tasks/${taskId.value}",
            method = "DELETE",
            serverIdOverride = serverId
        )
}

/**
 * Typed Tasks boundary.
 *
 * Server/channel task lists parse the upstream `tasks` wrapper, create uses a
 * `{ tasks: [...] }` body, message conversion uses `{ messageId }`, and status
 * mutation sends the canonical API status value. Unsupported platform routes
 * return 501 instead of exposing guessed wrappers to shared UI.
 */
interface RaftTasksApi {
    suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse
    /**
     * Paginated server Tasks read (task #345): `?detail=summary&limit=200`, then
     * follow `cursor`. A default implementation keeps existing fakes compiling;
     * real transports override it.
     */
    suspend fun serverTasksPage(
        serverId: ServerId,
        priority: DataRequestPriority,
        detail: String?,
        limit: Int?,
        cursor: String?,
        status: String? = null,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    /**
     * The Tasks page's filtered, sorted read of `GET /api/tasks/server` ([query] from
     * [serverTaskPageQuery]: board filters, `sort`, `limit`, `detail=summary`, `cursor`).
     * The default keeps fakes compiling; the network transport sends it.
     */
    suspend fun serverTasksQuery(
        serverId: ServerId,
        priority: DataRequestPriority,
        query: List<Pair<String, String>>,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    /** `GET /api/tasks/server/counts` with the board filters of [serverTaskFilterQuery]. */
    suspend fun serverTaskCounts(
        serverId: ServerId,
        priority: DataRequestPriority,
        query: List<Pair<String, String>>,
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun channelTasks(channelId: ChannelId, priority: DataRequestPriority): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun channelTasks(
        serverId: ServerId,
        channelId: ChannelId,
        priority: DataRequestPriority
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    /** `GET /api/tasks/channel/:channelId/reply-counts?taskIds=...` (slock#19439, max 100 ids). */
    suspend fun channelTaskReplyCounts(
        serverId: ServerId,
        channelId: ChannelId,
        taskIds: List<TaskId>,
        priority: DataRequestPriority
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun taskByNumber(channelId: ChannelId, taskNumber: Int, priority: DataRequestPriority): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun taskByNumber(
        serverId: ServerId,
        channelId: ChannelId,
        taskNumber: Int,
        priority: DataRequestPriority
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun createTasks(channelId: ChannelId, drafts: List<TaskCreateDraft>, priority: DataRequestPriority): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority
    ): HomeNetworkResponse = HomeNetworkResponse(code = 501, bodyText = null)
    /**
     * Task v2 (slock #12963): `{ tasks, status }`, every task starting in [status]. The default
     * (fakes) drops the status; the network transport sends it.
     */
    suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority,
        status: TaskStatus?
    ): HomeNetworkResponse = createTasks(serverId, channelId, drafts, priority)

    /**
     * Task v2 "New task" (web `CreateTaskMessageDialog`): `{ tasks, status?, sourceRandomId? }`.
     * The default (fakes) drops [sourceRandomId]; the network transport sends it.
     */
    suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority,
        status: TaskStatus?,
        sourceRandomId: String?
    ): HomeNetworkResponse = createTasks(serverId, channelId, drafts, priority, status)
    suspend fun claimTask(taskId: TaskId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun claimTask(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun convertMessage(messageId: MessageId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun convertMessage(serverId: ServerId, messageId: MessageId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun unclaimTask(taskId: TaskId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun unclaimTask(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun openTaskConversation(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun followTaskConversation(serverId: ServerId, conversationChannelId: ChannelId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): HomeNetworkResponse
    suspend fun updateTaskStatus(serverId: ServerId, taskId: TaskId, status: TaskStatus): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    /**
     * `PATCH /api/tasks/:taskId/status` `{ status, reason? }` (slock #12962): [reason] only on a move
     * into Backlog. The default (fakes) drops the reason; the network transport sends it.
     */
    suspend fun updateTaskStatus(serverId: ServerId, taskId: TaskId, status: TaskStatus, reason: String?): HomeNetworkResponse =
        updateTaskStatus(serverId, taskId, status)

    /**
     * `PATCH /api/tasks/:taskId/assignee` (server contract: body `{ assignee:
     * {type:'user'|'agent', id} | null, expectedRevision? }`; explicit `null`
     * unassigns; 409 + `currentRevision` on lost OCC race). Body is pre-built by
     * [buildSharedTaskAssignBody].
     */
    suspend fun assignTask(taskId: TaskId, bodyText: String): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun assignTask(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    /** `PATCH /api/tasks/:taskId` (title / description), body from [buildSharedTaskAmendBody] (TaskAmendApi.kt). */
    suspend fun amendTask(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    /** `POST /api/tasks/:taskId/after` (task dependencies), body from [buildSharedTaskAfterBody] (TaskAfterApi.kt). */
    suspend fun updateTaskAfter(serverId: ServerId, taskId: TaskId, bodyText: String): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun deleteTask(taskId: TaskId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
    suspend fun deleteTask(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
        HomeNetworkResponse(code = 501, bodyText = null)
}

/** Result of `POST /api/tasks/:taskId/conversation`: the local conversation to open. */
data class TaskConversationOpenResult(
    val conversationChannelId: ChannelId,
    val canonicalConversationChannelId: ChannelId,
    val created: Boolean,
)

/** `{ conversationChannelId, canonicalConversationChannelId, created }` (slock `routes/tasks.ts`). */
@Serializable
@RaftCoreInternalApi data class TaskConversationOpenWireDto(
    val conversationChannelId: String,
    val canonicalConversationChannelId: String,
    val created: Boolean = false,
)

@RaftCoreInternalApi fun HomeNetworkResponse.toTaskConversationOpenResult(
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): DataResult<TaskConversationOpenResult> {
    if (!isSuccessful) {
        return toTasksHttpFailure(codePrefix = "tasks_conversation", retryable = code >= 500)
    }
    val wire =
        bodyText?.takeIf { it.isNotBlank() }?.let { body ->
            runCatching { tasksJson.decodeFromString(TaskConversationOpenWireDto.serializer(), body) }.getOrNull()
        }
    val local = wire?.conversationChannelId?.trim()?.takeIf { it.isNotBlank() }
    val canonical = wire?.canonicalConversationChannelId?.trim()?.takeIf { it.isNotBlank() }
    if (wire == null || local == null || canonical == null) {
        diagnostics("tasks_conversation_contract_mismatch code=$code")
        return DataResult.Error(ScreenError(code = "tasks_conversation_contract_mismatch", retryable = false))
    }
    return DataResult.Content(
        TaskConversationOpenResult(
            conversationChannelId = ChannelId(local),
            canonicalConversationChannelId = ChannelId(canonical),
            created = wire.created,
        )
    )
}

@Serializable
data class TaskStatusUpdateRequestBody(
    val status: String,
    // slock `checkTaskStatusReason`: only a move into backlog takes one; omitted (explicitNulls = false) otherwise.
    val reason: String? = null
)

@Serializable
data class TaskCreateRequestBody(
    val title: String,
    val description: String? = null,
    // slock `routes/tasks.ts` POST /tasks/channel/:id item; omitted (explicitNulls = false) without one,
    // as web `createTasks` sends `{ title }` then.
    val sourceMessageId: String? = null
)

@Serializable
data class TasksCreateRequestBody(
    val tasks: List<TaskCreateRequestBody>,
    // Task v2 (slock `TASK_CREATE_STATUSES`): backlog, todo or in_progress; omitted for the server's default.
    val status: String? = null,
    // Task v2 "New task" idempotency key for the auto-posted source message (omitted when null).
    val sourceRandomId: String? = null
)

@Serializable
data class TaskConvertRequestBody(val messageId: String)

fun TaskStatus.toTaskStatusUpdateRequestBody(reason: String? = null): TaskStatusUpdateRequestBody =
    TaskStatusUpdateRequestBody(status = toWireValue(), reason = taskBacklogReasonOrNull(this, reason))

/** slock `TASK_BACKLOG_REASON_MAX_LENGTH`: the server refuses a longer reason. */
const val TaskBacklogReasonMaxLength = 500

/** slock `TASK_ASSIGN_REASON_MAX_LENGTH`: same 500-character limit for handoff reasons. */
const val TaskAssignReasonMaxLength = TaskBacklogReasonMaxLength

/**
 * The reason a status write sends (web taskStore `updateTaskStatus`: trimmed, blank is none). Only a
 * move into Backlog takes one: the server refuses a reason with any other status
 * (`task_status_reason_invalid`). Whitespace runs read as one space, as the server stores it.
 */
fun taskBacklogReasonOrNull(status: TaskStatus, reason: String?): String? {
    if (status != TaskStatus.Backlog) return null
    return reason?.replace(Regex("[\\s\u0085]+"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.take(TaskBacklogReasonMaxLength)
}

/**
 * The handoff reason an assignee write sends (web `normalizeTaskAssignReason`). Only assigning to
 * someone takes one (unassign rejects any reason with 400 `task_assign_reason_invalid`); whitespace
 * runs collapse to one space, trimmed, capped at [TaskAssignReasonMaxLength].
 */
fun taskAssignReasonOrNull(assignee: MemberProfile?, reason: String?): String? {
    if (assignee == null) return null
    return reason?.replace(Regex("[\\s\u0085]+"), " ")?.trim()?.takeIf { it.isNotEmpty() }?.take(TaskAssignReasonMaxLength)
}

/**
 * The suggested handoff answers an assignee write sends (`slock#19241` `checkTaskAssignAnswers`).
 * Sent only alongside a non-blank normalized [reason] on a handoff to [assignee]: collapses
 * whitespace runs to one space, trims, drops blanks and case-insensitive duplicates, and caps at
 * [TASK_ASSIGN_ANSWERS_MAX] items of at most [TASK_ASSIGN_ANSWER_MAX_LENGTH] characters.
 */
fun taskAssignAnswersOrNull(
    assignee: MemberProfile?,
    reason: String?,
    answers: List<String>?,
): List<String>? {
    if (assignee == null || answers.isNullOrEmpty()) return null
    if (taskAssignReasonOrNull(assignee, reason) == null) return null
    val seen = LinkedHashSet<String>()
    val normalized = ArrayList<String>(minOf(answers.size, TASK_ASSIGN_ANSWERS_MAX))
    for (raw in answers) {
        val clean =
            raw.replace(Regex("[\\s\u0085]+"), " ")
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.take(TASK_ASSIGN_ANSWER_MAX_LENGTH)
                ?: continue
        if (seen.add(clean.lowercase())) {
            normalized.add(clean)
            if (normalized.size >= TASK_ASSIGN_ANSWERS_MAX) break
        }
    }
    return normalized.takeIf { it.isNotEmpty() }
}

/**
 * The tapped hand-back answer's index in the hand-off's stored list (`slock#19317`,
 * `checkTaskAssignAnswerIndex`). Sent only on a handoff ([assignee] != null) alongside a
 * non-blank normalized [reason] when [answerIndex] is in `0 until TASK_ASSIGN_ANSWERS_MAX`.
 */
fun taskAssignAnswerIndexOrNull(
    assignee: MemberProfile?,
    reason: String?,
    answerIndex: Int?,
): Int? {
    if (assignee == null || answerIndex == null) return null
    if (answerIndex !in 0 until TASK_ASSIGN_ANSWERS_MAX) return null
    if (taskAssignReasonOrNull(assignee, reason) == null) return null
    return answerIndex
}

/**
 * The statuses a task can be created in (slock `TASK_CREATE_STATUSES`, web Create Task's Status
 * field), in that order: Backlog, Todo, In Progress. Todo is the field's default.
 */
val TaskCreateStatuses: List<TaskStatus> = listOf(TaskStatus.Backlog, TaskStatus.Todo, TaskStatus.InProgress)

val DefaultTaskCreateStatus: TaskStatus = TaskStatus.Todo

fun TaskCreateDraft.toTaskCreateRequestBody(): TaskCreateRequestBody =
    TaskCreateRequestBody(
        title = title.trim(),
        description = description?.trim()?.takeIf { it.isNotBlank() },
        sourceMessageId = sourceMessageId?.value?.takeIf { it.isNotBlank() }
    )

fun buildSharedTaskStatusBody(status: TaskStatus, reason: String? = null): String =
    tasksJson.encodeToString(status.toTaskStatusUpdateRequestBody(reason))

fun buildSharedTasksCreateBody(
    drafts: List<TaskCreateDraft>,
    status: TaskStatus? = null,
    sourceRandomId: String? = null,
): String {
    val requestDrafts = drafts.map { it.toTaskCreateRequestBody() }
    val normalizedSourceRandomId =
        sourceRandomId
            ?.trim()
            ?.takeIf { it.isNotBlank() && requestDrafts.none { draft -> draft.sourceMessageId != null } }
    return tasksJson.encodeToString(
        TasksCreateRequestBody(
            tasks = requestDrafts,
            status = status?.takeIf { it in TaskCreateStatuses }?.toWireValue(),
            sourceRandomId = normalizedSourceRandomId,
        )
    )
}

fun buildSharedTaskConvertBody(messageId: MessageId): String =
    tasksJson.encodeToString(TaskConvertRequestBody(messageId.value))

/** `POST /api/channels/threads/follow` body for following a task's conversation (web `tasksBatch.ts`). */
@RaftCoreInternalApi fun buildSharedTaskFollowBody(conversationChannelId: ChannelId): String =
    buildJsonObject { put("threadChannelId", conversationChannelId.value) }.toString()

@RaftCoreInternalApi fun HomeNetworkResponse.toTaskFollowResult(): DataResult<Unit> =
    if (isSuccessful) {
        DataResult.Content(Unit)
    } else {
        toTasksHttpFailure(codePrefix = "tasks_follow", retryable = code >= 500)
    }

/** Wire value for [MemberKind] in the assignee PATCH body; System members are not assignable. */
@RaftCoreInternalApi fun MemberProfile.taskAssigneeTypeValueOrNull(): String? =
    when (kind) {
        MemberKind.Human -> "user"
        MemberKind.Agent -> "agent"
        MemberKind.System -> null
        // External projections are never task assignees.
        MemberKind.External -> null
    }

/**
 * `PATCH /api/tasks/:taskId/assignee` request body.
 *
 * Built manually instead of through [tasksJson] because `explicitNulls = false`
 * would drop the `assignee` key entirely, while the server treats a missing key
 * as a 400 ("assignee is required (use null to unassign)"). An explicit JSON
 * `null` is the unassign sentinel and must survive serialization.
 */
fun buildSharedTaskAssignBody(
    assignee: MemberProfile?,
    expectedRevision: Long?,
    reason: String? = null,
    answers: List<String> = emptyList(),
    answerIndex: Int? = null,
): String {
    val root = buildJsonObject {
        if (assignee == null) {
            put("assignee", JsonNull)
        } else {
            val type = assignee.taskAssigneeTypeValueOrNull()
                ?: throw IllegalArgumentException(
                    "MemberKind ${assignee.kind} is not a valid task assignee"
                )
            put(
                "assignee",
                buildJsonObject {
                    put("type", type)
                    put("id", assignee.id.value)
                }
            )
        }
        if (expectedRevision != null) {
            put("expectedRevision", expectedRevision)
        }
        val normalizedReason = taskAssignReasonOrNull(assignee, reason)
        normalizedReason?.let { put("reason", it) }
        taskAssignAnswersOrNull(assignee, normalizedReason, answers)?.let { list ->
            put("answers", JsonArray(list.map(::JsonPrimitive)))
        }
        taskAssignAnswerIndexOrNull(assignee, normalizedReason, answerIndex)?.let { index ->
            put("answerIndex", index)
        }
    }
    return root.toString()
}

/** Sentinel error code for a lost OCC race on the assignee write (server 409). */
@RaftCoreInternalApi const val TASKS_ASSIGN_CONFLICT = "tasks_assign_conflict"

@RaftCoreInternalApi fun taskAssignConflictErrorCode(payload: String?): Boolean {
    val text = payload?.takeIf { it.isNotBlank() } ?: return false
    val envelope =
        runCatching {
            tasksJson.decodeFromString(TaskAssignErrorEnvelope.serializer(), text)
        }.getOrNull() ?: return false
    return envelope.error?.trim()?.equals("task state changed concurrently", ignoreCase = true) == true
}

@RaftCoreInternalApi class RaftTasksApiClient(
    private val transport: RaftTasksApi,
    private val diagnosticsLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger
) {
    suspend fun serverTasks(
        serverId: ServerId,
        priority: DataRequestPriority,
        filter: TaskFilter = TaskFilter()
    ): DataResult<TaskSnapshot> =
        transport.serverTasks(serverId, priority).toTasksResultOffUi(
            filter = filter,
            source = "tasks_server",
            diagnosticsLogger = diagnosticsLogger
        )

    /**
     * Paginated, summary-detail server Tasks page (task #345). Returns the
     * decoded page (items + opaque next cursor) or a typed error. A 400
     * `Invalid cursor` is surfaced as [TasksPageResult.InvalidCursor] so the
     * caller refreshes from the head instead of retrying.
     */
    suspend fun serverTasksPage(
        serverId: ServerId,
        priority: DataRequestPriority,
        limit: Int,
        cursor: String?,
        status: String? = null
    ): TasksPageResult =
        // The optional status filter rides the SAME transport + the SAME parser
        // (task #363): no second cursor/response codec for the per-status walk.
        transport.serverTasksPage(
            serverId = serverId,
            priority = priority,
            detail = "summary",
            limit = limit,
            cursor = cursor,
            status = status
        ).toTasksPageResult(source = "tasks_server_page", diagnosticsLogger = diagnosticsLogger)

    /** One page of the Tasks page's query ([serverTaskPageQuery]); same page parser as [serverTasksPage]. */
    suspend fun serverTasksQueryPage(
        serverId: ServerId,
        priority: DataRequestPriority,
        filters: ServerTaskBoardFilters,
        sort: ServerTaskSort,
        limit: Int,
        cursor: String?,
    ): TasksPageResult =
        transport.serverTasksQuery(
            serverId = serverId,
            priority = priority,
            query = serverTaskPageQuery(filters, sort, limit, cursor),
        ).toTasksPageResult(source = "tasks_server_query", diagnosticsLogger = diagnosticsLogger)

    /** The counts of one filter set ([serverTaskFilterQuery]). */
    suspend fun serverTaskCounts(
        serverId: ServerId,
        priority: DataRequestPriority,
        filters: ServerTaskBoardFilters,
    ): ServerTaskCountsResult =
        transport.serverTaskCounts(
            serverId = serverId,
            priority = priority,
            query = serverTaskFilterQuery(filters),
        ).toServerTaskCountsResult()

    suspend fun channelTasks(
        channelId: ChannelId,
        priority: DataRequestPriority,
        filter: TaskFilter = TaskFilter()
    ): DataResult<TaskSnapshot> =
        transport.channelTasks(channelId, priority).toTasksResultOffUi(
            filter = filter,
            source = "tasks_channel",
            diagnosticsLogger = diagnosticsLogger
        )

    suspend fun channelTasks(
        serverId: ServerId,
        channelId: ChannelId,
        priority: DataRequestPriority,
        filter: TaskFilter = TaskFilter()
    ): DataResult<TaskSnapshot> =
        transport.channelTasks(serverId, channelId, priority).toTasksResultOffUi(
            filter = filter,
            source = "tasks_channel",
            diagnosticsLogger = diagnosticsLogger
        )

    /** Single batch (`<= 100` ids) of `GET /api/tasks/channel/:channelId/reply-counts` (slock#19439). */
    suspend fun channelTaskReplyCounts(
        serverId: ServerId,
        channelId: ChannelId,
        taskIds: List<TaskId>,
        priority: DataRequestPriority = DataRequestPriority.Background
    ): ChannelTaskReplyCountsResult =
        transport.channelTaskReplyCounts(serverId, channelId, taskIds, priority).toChannelTaskReplyCountsResult()

    suspend fun taskByNumber(
        serverId: ServerId,
        channelId: ChannelId,
        taskNumber: Int,
        priority: DataRequestPriority
    ): DataResult<TaskActionResult> =
        transport.taskByNumber(serverId, channelId, taskNumber, priority).toTaskActionResult(
            source = "tasks_by_number",
            diagnostics = diagnosticsLogger,
        )

    suspend fun taskByNumber(
        channelId: ChannelId,
        taskNumber: Int,
        priority: DataRequestPriority
    ): DataResult<TaskActionResult> =
        transport.taskByNumber(channelId, taskNumber, priority).toTaskActionResult(
            source = "tasks_by_number",
            diagnostics = diagnosticsLogger,
        )

    suspend fun createTasks(
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority
    ): DataResult<TaskSnapshot> =
        transport.createTasks(channelId, drafts, priority).toTasksResultOffUi(
            source = "tasks_create",
            diagnosticsLogger = diagnosticsLogger
        )

    suspend fun createTasks(
        serverId: ServerId,
        channelId: ChannelId,
        drafts: List<TaskCreateDraft>,
        priority: DataRequestPriority,
        status: TaskStatus? = null,
        sourceRandomId: String? = null,
    ): DataResult<TaskSnapshot> =
        transport.createTasks(serverId, channelId, drafts, priority, status, sourceRandomId).toTasksResultOffUi(
            source = "tasks_create",
            diagnosticsLogger = diagnosticsLogger
        )

    suspend fun claimTask(taskId: TaskId): DataResult<TaskActionResult> =
        transport.claimTask(taskId).toTaskActionResult(source = "tasks_claim", diagnostics = diagnosticsLogger)

    suspend fun claimTask(serverId: ServerId, taskId: TaskId): DataResult<TaskActionResult> =
        transport.claimTask(serverId, taskId).toTaskActionResult(source = "tasks_claim", diagnostics = diagnosticsLogger)

    suspend fun convertMessage(messageId: MessageId): DataResult<TaskConvertResult> =
        transport.convertMessage(messageId).toTaskConvertResult(
            source = "tasks_convert_message",
            diagnostics = diagnosticsLogger,
        )

    suspend fun convertMessage(serverId: ServerId, messageId: MessageId): DataResult<TaskConvertResult> =
        transport.convertMessage(serverId, messageId).toTaskConvertResult(
            source = "tasks_convert_message",
            diagnostics = diagnosticsLogger,
        )

    suspend fun unclaimTask(taskId: TaskId): DataResult<TaskActionResult> =
        transport.unclaimTask(taskId).toTaskActionResult(source = "tasks_unclaim", diagnostics = diagnosticsLogger)

    suspend fun unclaimTask(serverId: ServerId, taskId: TaskId): DataResult<TaskActionResult> =
        transport.unclaimTask(serverId, taskId).toTaskActionResult(source = "tasks_unclaim", diagnostics = diagnosticsLogger)

    suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): DataResult<TaskActionResult> =
        transport.updateTaskStatus(taskId, status).toTaskActionResult(
            source = "tasks_status",
            diagnostics = diagnosticsLogger,
            requestedStatus = status,
        )

    suspend fun updateTaskStatus(
        serverId: ServerId,
        taskId: TaskId,
        status: TaskStatus,
        reason: String? = null
    ): DataResult<TaskActionResult> =
        transport.updateTaskStatus(serverId, taskId, status, reason).toTaskActionResult(
            source = "tasks_status",
            diagnostics = diagnosticsLogger,
            requestedStatus = status,
        )

    suspend fun assignTask(
        serverId: ServerId,
        taskId: TaskId,
        assignee: MemberProfile?,
        expectedRevision: Long?,
        reason: String? = null,
        answers: List<String> = emptyList(),
        answerIndex: Int? = null,
    ): DataResult<TaskActionResult> =
        transport
            .assignTask(
                serverId,
                taskId,
                buildSharedTaskAssignBody(
                    assignee = assignee,
                    expectedRevision = expectedRevision,
                    reason = reason,
                    answers = answers,
                    answerIndex = answerIndex,
                )
            )
            .toTaskAssignActionResult(diagnostics = diagnosticsLogger)

    suspend fun amendTask(
        serverId: ServerId,
        taskId: TaskId,
        patch: TaskAmendPatch,
        expectedRevision: Long?
    ): TaskAmendResult =
        transport
            .amendTask(serverId, taskId, buildSharedTaskAmendBody(patch, expectedRevision))
            .toTaskAmendResult(diagnostics = diagnosticsLogger)

    suspend fun updateTaskAfter(
        serverId: ServerId,
        taskId: TaskId,
        add: List<Int> = emptyList(),
        remove: List<Int> = emptyList(),
        expectedRevision: Long? = null,
    ): TaskAfterUpdateResult =
        transport
            .updateTaskAfter(serverId, taskId, buildSharedTaskAfterBody(add, remove, expectedRevision))
            .toTaskAfterUpdateResult(expectedTaskId = taskId, diagnostics = diagnosticsLogger)

    suspend fun deleteTask(taskId: TaskId): DataResult<Unit> =
        transport.deleteTask(taskId).toTaskDeleteResult()

    suspend fun deleteTask(serverId: ServerId, taskId: TaskId): DataResult<Unit> =
        transport.deleteTask(serverId, taskId).toTaskDeleteResult()
}

@RaftCoreInternalApi fun HomeNetworkResponse.toTasksResult(
    filter: TaskFilter = TaskFilter(),
    source: String = "tasks",
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): DataResult<TaskSnapshot> {
    if (!isSuccessful) {
        return toTasksHttpFailure(codePrefix = "tasks", retryable = true)
    }
    val body = bodyText
        ?: return DataResult.Error(ScreenError(code = "${source}_contract_mismatch", retryable = false))
    val envelope = runCatching { tasksJson.decodeFromString<TasksListEnvelope>(body) }.getOrNull()
        ?: return DataResult.Error(ScreenError(code = "${source}_contract_mismatch", retryable = false))
    val tasks = envelope.tasks.mapNotNull { it.toTaskSummary(diagnostics) }
    val snapshot = TaskSnapshot(tasks = tasks, summaryCounts = tasks.summaryCounts()).filteredBy(filter)
    return if (snapshot.tasks.isEmpty()) {
        DataResult.Empty(EmptyReason.NoTasks)
    } else {
        DataResult.Content(snapshot)
    }
}

@RaftCoreInternalApi suspend fun HomeNetworkResponse.toTasksResultOffUi(
    filter: TaskFilter = TaskFilter(),
    source: String = "tasks",
    diagnosticsLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger
): DataResult<TaskSnapshot> {
    val responseBytes = bodyText?.encodeToByteArray()?.size ?: 0
    diagnosticsLogger(
        "tasks_network_body_received source=$source code=$code responseBytes=$responseBytes " +
            "hasBody=${bodyText != null}"
    )
    val parseStartedAt = TimeSource.Monotonic.markNow()
    diagnosticsLogger(
        "tasks_parse_start source=$source responseBytes=$responseBytes " +
            "dispatcher=$RAFT_JSON_PARSE_DISPATCHER_LABEL"
    )
    val result =
        withContext(RaftJsonParseDispatcher) {
            toTasksResult(filter = filter, source = source, diagnostics = diagnosticsLogger)
        }
    val durationMs = parseStartedAt.elapsedNow().inWholeMilliseconds
    val taskCount = (result as? DataResult.Content)?.data?.tasks?.size ?: 0
    val resultLabel =
        when (result) {
            is DataResult.Content -> "content"
            is DataResult.Empty -> "empty:${result.reason.name}"
            is DataResult.Error -> "error:${result.error.code}"
            is DataResult.NoPermission -> "no_permission:${result.blocker.code}"
        }
    diagnosticsLogger(
        "tasks_parse_result source=$source result=$resultLabel tasks=$taskCount " +
            "durationMs=$durationMs dispatcher=$RAFT_JSON_PARSE_DISPATCHER_LABEL"
    )
    diagnosticsLogger(
        "tasks_map_result source=$source result=$resultLabel tasks=$taskCount " +
            "durationMs=$durationMs dispatcher=$RAFT_JSON_PARSE_DISPATCHER_LABEL"
    )
    return result
}

/** Result of a paginated server Tasks read (task #345). */
sealed interface TasksPageResult {
    /** A decoded page; [nextCursor] is null when the walk is exhausted. */
    data class Page(val tasks: List<TaskSummary>, val nextCursor: String?) : TasksPageResult

    /** The server rejected the cursor (400 `Invalid cursor`): refresh from head. */
    data object InvalidCursor : TasksPageResult

    /** Transient failure: keep what is loaded and allow a retry. [traceId]: the failed response's `X-Trace-Id`. */
    data class Error(val code: String, val traceId: String? = null) : TasksPageResult
}

/**
 * Maps a raw `GET /api/tasks/server` page response. A 400 with
 * `error == "Invalid cursor"` is distinguished from other failures so the
 * caller can drop the cursor and refresh the head (matches the Web consumer).
 */
@RaftCoreInternalApi fun HomeNetworkResponse.toTasksPageResult(
    source: String = "tasks_server_page",
    diagnosticsLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger,
): TasksPageResult {
    val responseBytes = bodyText?.encodeToByteArray()?.size ?: 0
    diagnosticsLogger(
        "tasks_page_body_received source=$source code=$code responseBytes=$responseBytes hasBody=${bodyText != null}"
    )
    if (!isSuccessful) {
        val errorText = tasksServerErrorTextOrNull()
        return if (code == 400 && errorText == "Invalid cursor") {
            TasksPageResult.InvalidCursor
        } else {
            TasksPageResult.Error(code = errorText?.let { "tasks_page_$it" } ?: "tasks_page_http_$code", traceId = traceId)
        }
    }
    val body = bodyText ?: return TasksPageResult.Error(code = "tasks_page_empty_body")
    val page = parseSharedServerTasksPagePayload(body, diagnosticsLogger)
        ?: return TasksPageResult.Error(code = "tasks_page_contract_mismatch")
    return TasksPageResult.Page(tasks = page.tasks, nextCursor = page.nextCursor)
}

@RaftCoreInternalApi fun HomeNetworkResponse.toTaskActionResult(
    source: String = "tasks_action",
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
    requestedStatus: TaskStatus? = null,
): DataResult<TaskActionResult> {
    if (!isSuccessful) {
        val envelope = parseHttpErrorEnvelope(trimMessage = false)
        if (code != 401 && code != 403) {
            taskStatusAlreadyAppliedErrorCode(requestedStatus)?.let { errorCode ->
                return DataResult.Error(
                    ScreenError(
                        code = errorCode,
                        retryable = false,
                        serverMessage = envelope?.serverMessage,
                        serverCode = envelope?.serverCode,
                        traceId = traceId,
                    )
                )
            }
        }
        return toTasksHttpFailure(codePrefix = "tasks", retryable = true, envelope = envelope)
    }
    val body = bodyText
        ?: return requestedStatus.taskStatusAppliedWithoutProjectionResult(source)
    val envelope = runCatching { tasksJson.decodeFromString<TaskEnvelope>(body) }.getOrNull()
        ?: return requestedStatus.taskStatusAppliedWithoutProjectionResult(source)
    val task = envelope.task
        ?: return requestedStatus.taskStatusAppliedWithoutProjectionResult(source)
    val summary = task.toTaskSummary(diagnostics)
        ?: return requestedStatus.taskStatusAppliedWithoutProjectionResult(source)
    return DataResult.Content(TaskActionResult(summary))
}

/**
 * Mapper for `PATCH /tasks/:taskId/assignee`. Mirrors [toTaskActionResult] with one
 * contract addition: a 409 whose body reports `task state changed concurrently` is
 * the server's OCC-lost signal (`currentRevision` included when re-readable) and
 * maps to [TASKS_ASSIGN_CONFLICT] so callers can re-read + retry instead of
 * surfacing a generic failure.
 */
@RaftCoreInternalApi fun HomeNetworkResponse.toTaskAssignActionResult(
    source: String = "tasks_assign",
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): DataResult<TaskActionResult> {
    if (!isSuccessful) {
        val envelope = parseHttpErrorEnvelope(trimMessage = false)
        val conflictPayload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText
        if (code == 409 && taskAssignConflictErrorCode(conflictPayload)) {
            return DataResult.Error(
                ScreenError(
                    code = TASKS_ASSIGN_CONFLICT,
                    retryable = true,
                    serverMessage = envelope?.serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = traceId,
                )
            )
        }
        return toTasksHttpFailure(codePrefix = "tasks", retryable = true, envelope = envelope)
    }
    val body = bodyText
        ?: return DataResult.Error(ScreenError(code = "${source}_contract_mismatch", retryable = false))
    val envelope = runCatching { tasksJson.decodeFromString<TaskEnvelope>(body) }.getOrNull()
        ?: return DataResult.Error(ScreenError(code = "${source}_contract_mismatch", retryable = false))
    val summary = envelope.task?.toTaskSummary(diagnostics)
        ?: return DataResult.Error(ScreenError(code = "${source}_contract_mismatch", retryable = false))
    return DataResult.Content(TaskActionResult(summary))
}

@RaftCoreInternalApi fun taskStatusAlreadyAppliedErrorCode(
    httpCode: Int,
    errorBodyText: String?,
    bodyText: String?,
    requestedStatus: TaskStatus?,
): String? {
    if (httpCode != 409 || requestedStatus == null) return null
    val payload = errorBodyText ?: bodyText ?: return null
    val envelope =
        runCatching {
            tasksJson.decodeFromString(TaskActionErrorEnvelope.serializer(), payload)
        }.getOrNull() ?: return null
    val serverCode = (envelope.code ?: envelope.error)?.trim()?.lowercase() ?: return null
    val expectedCode = "already_${requestedStatus.toWireValue()}"
    return if (serverCode == expectedCode) requestedStatus.taskStatusAlreadyAppliedErrorCode() else null
}

private fun HomeNetworkResponse.taskStatusAlreadyAppliedErrorCode(requestedStatus: TaskStatus?): String? =
    taskStatusAlreadyAppliedErrorCode(
        httpCode = code,
        errorBodyText = errorBodyText,
        bodyText = bodyText,
        requestedStatus = requestedStatus,
    )

@RaftCoreInternalApi fun TaskStatus.taskStatusAlreadyAppliedErrorCode(): String =
    "tasks_status_already_${toWireValue()}"

@RaftCoreInternalApi const val TASKS_STATUS_APPLIED_WITHOUT_PROJECTION = "tasks_status_applied_without_projection"

private fun TaskStatus?.taskStatusAppliedWithoutProjectionResult(source: String): DataResult<TaskActionResult> =
    DataResult.Error(
        ScreenError(
            code = if (this == null) "${source}_contract_mismatch" else TASKS_STATUS_APPLIED_WITHOUT_PROJECTION,
            retryable = false,
        )
    )

@RaftCoreInternalApi fun HomeNetworkResponse.toTaskConvertResult(
    source: String = "tasks_convert_message",
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): DataResult<TaskConvertResult> {
    if (!isSuccessful) {
        return toTasksHttpFailure(codePrefix = "tasks", retryable = true)
    }
    val body = bodyText?.trim().orEmpty()
    if (body.isEmpty()) {
        return DataResult.Content(TaskConvertResult(task = null))
    }
    val envelope = runCatching { tasksJson.decodeFromString<TaskEnvelope>(body) }.getOrNull()
        ?: return DataResult.Error(ScreenError(code = "${source}_contract_mismatch", retryable = false))
    val task = envelope.task ?: return DataResult.Content(TaskConvertResult(task = null))
    val summary = task.toTaskSummary(diagnostics)
        ?: return DataResult.Error(ScreenError(code = "${source}_contract_mismatch", retryable = false))
    return DataResult.Content(TaskConvertResult(summary))
}

@RaftCoreInternalApi fun HomeNetworkResponse.toTaskDeleteResult(): DataResult<Unit> {
    if (!isSuccessful) {
        return toTasksHttpFailure(codePrefix = "tasks", retryable = true)
    }
    val body = bodyText
        ?: return DataResult.Error(ScreenError(code = "tasks_delete_contract_mismatch", retryable = false))
    val envelope = runCatching { tasksJson.decodeFromString<OkEnvelope>(body) }.getOrNull()
    return if (envelope?.ok == true) {
        DataResult.Content(Unit)
    } else {
        DataResult.Error(ScreenError(code = "tasks_delete_contract_mismatch", retryable = false))
    }
}

private fun TaskSnapshot.filteredBy(filter: TaskFilter): TaskSnapshot {
    val filtered =
        tasks.filter { task ->
            filter.statuses.isEmpty() || task.status in filter.statuses
        }
    return copy(tasks = filtered, summaryCounts = filtered.summaryCounts())
}

/**
 * Wire-format envelopes for Tasks API responses.
 *
 * Server hands every tasks endpoint the canonical `TaskInfo` shape defined in
 * `packages/shared/src/index.ts` and enriched by `taskService.enrichWithNames` /
 * `enrichLegacyTasks`. Field names below mirror that shape exactly; do not add
 * fallback aliases here — if the server changes, fix the server (or the
 * Serializable name).
 *
 * Endpoints:
 *   GET  /api/.../tasks      -> { tasks: TaskInfo[] }     (TasksListEnvelope)
 *   POST /api/.../tasks      -> { tasks: TaskInfo[] }     (TasksListEnvelope)
 *   POST /api/tasks/:id/...  -> { task:  TaskInfo }       (TaskEnvelope)
 *   DELETE /api/tasks/:id    -> { ok: true }              (OkEnvelope)
 */
@Serializable
@RaftCoreInternalApi data class TasksListEnvelope(val tasks: List<TaskWireDto>)

/**
 * Envelope for the paginated `GET /api/tasks/server` read (task #345).
 *
 * `next_cursor` is the opaque server cursor; `null` (or absent) terminates the
 * walk. It is only present on the paginated shape — the legacy no-param shape
 * and the summary-without-limit shape carry no `next_cursor` key, which
 * [parseServerTasksPagePayload] treats as "no more pages".
 */
@Serializable
@RaftCoreInternalApi data class TasksPageEnvelope(
    val tasks: List<TaskWireDto>,
    val next_cursor: String? = null,
)

/** Decoded paginated page: items plus the opaque cursor for the next page. */
data class SharedServerTasksPage(
    val tasks: List<TaskSummary>,
    val nextCursor: String?,
)

@Serializable
@RaftCoreInternalApi data class TaskEnvelope(val task: TaskWireDto? = null)

@Serializable
@RaftCoreInternalApi data class OkEnvelope(val ok: Boolean = false)

@Serializable
private data class TaskActionErrorEnvelope(
    val error: String? = null,
    val code: String? = null,
)

/** Error payload of `PATCH /tasks/:id/assignee` (409 OCC carries `currentRevision`). */
@Serializable
@RaftCoreInternalApi data class TaskAssignErrorEnvelope(
    val error: String? = null,
    val currentRevision: Long? = null,
)

private fun <T> HomeNetworkResponse.toTasksHttpFailure(
    codePrefix: String,
    retryable: Boolean,
    envelope: HttpErrorEnvelope? = parseHttpErrorEnvelope(trimMessage = false),
): DataResult<T> {
    val serverMessage = envelope?.serverMessage
    val serverCode = envelope?.serverCode
    if (code == 403 && isNonPermissionPlanOrQuota403Code(serverCode)) {
        return DataResult.Error(
            ScreenError(
                code = requireNotNull(serverCode),
                retryable = false,
                serverMessage = serverMessage,
                serverCode = serverCode,
                traceId = traceId,
            )
        )
    }
    if (code == 401 || code == 403) {
        return DataResult.NoPermission(
            PermissionBlocker(
                code = "${codePrefix}_$code",
                serverMessage = serverMessage,
                serverCode = serverCode,
                traceId = traceId,
            )
        )
    }
    return DataResult.Error(
        ScreenError(
            code = "${codePrefix}_$code",
            retryable = retryable,
            serverMessage = serverMessage,
            serverCode = serverCode,
            traceId = traceId,
        )
    )
}

private fun HomeNetworkResponse.tasksServerErrorTextOrNull(): String? =
    parseHttpErrorEnvelope(trimMessage = false)?.serverMessage

/** Mirror of React `TaskInfo` (packages/shared/src/index.ts). */
@Serializable
@RaftCoreInternalApi data class TaskWireDto(
    val id: String,
    val revision: Long? = null,
    val messageId: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val channelType: String? = null,
    val threadId: String? = null,
    val taskNumber: Int? = null,
    val title: String? = null,
    val description: String? = null,
    val status: String? = null,
    val createdByType: String? = null,
    val createdById: String? = null,
    val createdByName: String? = null,
    // `detail=summary` projection fields (task #345). `description` is absent on
    // the summary shape; these two let the client decide whether to fetch the
    // full card. Ignored by the full shape.
    val hasDescription: Boolean? = null,
    val descriptionBytes: Int? = null,
    val source: String? = null,
    val claimedByType: String? = null,
    val claimedById: String? = null,
    val claimedByName: String? = null,
    val claimedAt: String? = null,
    val completedAt: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    // slock taskService.ts: the stored last activity (null on a row written before it existed) and
    // `activityAt` = lastActivityAt ?? updatedAt, what `GET /tasks/server?sort=activity` orders by.
    val lastActivityAt: String? = null,
    val activityAt: String? = null,
    // `detail=summary` only (slock taskService.ts `ServerTaskSummary`): who sent the source message.
    // The default marks a row without the field; an explicit null decodes as null.
    val sourceSenderType: String? = TaskSourceMessageIdAbsent,
    val sourceSenderId: String? = null,
    val readOnlyReason: String? = null,
    // Task v2 conversations (slock `taskService.ts` task projection). `hostMessageId` is the real
    // `tasks.message_id` (null for a v2 task, whose `messageId` is only the task id as a pre-v2
    // compatibility fallback); `conversationChannelId` is the CANONICAL conversation (a joint
    // surface resolves its local one via POST /tasks/:id/conversation); `conversationAnchored`
    // says the discussion is the task's own conversation (existing or created on first use).
    val hostMessageId: String? = null,
    // The message the task hangs under (`tasks.source_message_id`, falling back to the pre-v2 host
    // server-side). The default marks a DTO without the field; an explicit null decodes as null.
    val sourceMessageId: String? = TaskSourceMessageIdAbsent,
    val sourceRecorded: Boolean? = null,
    // Absent on `GET /tasks/server?detail=summary` rows (slock `toServerTaskSummary`), where an
    // explicit `null` on a full row means "no conversation created yet" (web `isSummaryOnlyTask`).
    val conversationChannelId: String? = TaskConversationChannelIdAbsent,
    val conversationAnchored: Boolean? = null,
    val conversationReplyCount: Int? = null,
    val isLegacy: Boolean? = null,
    // Per reader (slock `routes/tasks.ts` `withConversationFollowed`): sent on v2 tasks only.
    val conversationFollowed: Boolean? = null,
    // Per reader, board pages only (slock #17919 `routes/tasksBoardUnread.ts` `withBoardUnread`;
    // shared `TaskInfo.conversationUnreadCount`): `GET /api/tasks/server` with `limit` set adds it to
    // a row whose conversation the reader actively follows: Activity's unread there (others' chat
    // messages after the read cursor, never lifecycle lines), 0 = read. Absent: not followed, no
    // conversation yet, or an older server.
    val conversationUnreadCount: Int? = null,
    // Task dependencies (slock #19962 / #19969): `after` on list + detail + realtime, `before` on
    // single-task reads & `task:updated`, `beforeCount` on list & detail rows.
    val after: List<TaskAfterRefWireDto>? = null,
    val before: List<TaskAfterRefWireDto>? = null,
    val beforeCount: Int? = null,
)

@Serializable
@RaftCoreInternalApi data class TaskAfterRefWireDto(
    val taskNumber: Int,
    val title: String = "",
    val status: String? = null,
    val claimedByName: String? = null,
)

@RaftCoreInternalApi fun TaskAfterRefWireDto.toDomain(): build.raft.app.model.TaskAfterRef? {
    if (taskNumber <= 0) return null
    val resolvedStatus = TaskStatus.fromWireValueOrUnknown(status) ?: TaskStatus.Unknown
    return build.raft.app.model.TaskAfterRef(
        taskNumber = taskNumber,
        title = title.trim().ifBlank { "#$taskNumber" },
        status = resolvedStatus,
        claimedByName = claimedByName?.trim()?.takeIf { it.isNotEmpty() },
    )
}

/**
 * Task v2, per task (web `isTaskV2Task`): the discussion is the task's own conversation rather
 * than a host message's thread. A DTO without the v2 fields (older server) is pre-v2.
 */
@RaftCoreInternalApi fun TaskWireDto.isTaskV2Conversation(): Boolean =
    isTaskV2Conversation(
        isLegacy = isLegacy,
        conversationAnchored = conversationAnchored,
        conversationChannelId = conversationChannelId?.takeIf { it != TaskConversationChannelIdAbsent },
    )

/** Web `isTaskV2Task` over the raw DTO fields (task lists and `task:*` realtime frames share it). */
@RaftCoreInternalApi fun isTaskV2Conversation(isLegacy: Boolean?, conversationAnchored: Boolean?, conversationChannelId: String?): Boolean =
    isLegacy != true && (conversationAnchored == true || !conversationChannelId.isNullOrBlank())

/**
 * The message a task may be opened as: a v2 task's `messageId` is the task id (compatibility
 * fallback), never a message, so only its real host message (pre-v2 discussion) counts.
 */
@RaftCoreInternalApi fun taskOpenableMessageId(id: String, messageId: String?, hostMessageId: String?, taskV2: Boolean): MessageId? =
    if (taskV2) {
        hostMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId)
    } else {
        (messageId ?: id).let(::MessageId)
    }

/** The default of a task DTO's `sourceMessageId` when the field is missing (never a real id). */
@RaftCoreInternalApi const val TaskSourceMessageIdAbsent: String = "\u0000absent"

/** The default of a task DTO's `conversationChannelId` when omitted by `detail=summary`. */
@RaftCoreInternalApi const val TaskConversationChannelIdAbsent: String = "\u0000absent"

@RaftCoreInternalApi fun String?.reportedSourceMessageId(): MessageId? =
    this?.takeIf { it.isNotBlank() && it != TaskSourceMessageIdAbsent }?.let(::MessageId)

@RaftCoreInternalApi fun TaskWireDto.toTaskSummary(
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
    /**
     * The row comes from a board page (`GET /api/tasks/server` with `limit`), where a missing
     * `conversationUnreadCount` means "not followed" rather than "not sent".
     */
    boardPage: Boolean = false,
): TaskSummary? {
    val displayTitle = title?.trim().orEmpty().ifBlank { taskNumber?.let { "#$it" }.orEmpty() }
    val conversationChannelIdAbsent = conversationChannelId == TaskConversationChannelIdAbsent
    val resolvedConversationChannelId =
        conversationChannelId?.takeIf { it != TaskConversationChannelIdAbsent && it.isNotBlank() }
    val conversationDetailsLoaded =
        isLegacy == true ||
            !conversationChannelIdAbsent ||
            (hasDescription == null && sourceSenderType == TaskSourceMessageIdAbsent)
    val taskV2 = isTaskV2Conversation()
    // A v2 task's `messageId` is the task id (compatibility fallback), never a message: only the
    // real host message (pre-v2 discussion) may be opened as a message / thread parent.
    val resolvedMessageId = taskOpenableMessageId(id, messageId, hostMessageId, taskV2)
    val resolvedThreadId = threadId?.let(::ThreadId)
    val resolvedStatus = status.strictTaskStatusOrNull("task_wire", diagnostics) ?: return null
    return TaskSummary(
        id = TaskId(id),
        revision = revision,
        title = displayTitle,
        status = resolvedStatus,
        taskNumber = taskNumber,
        messageId = resolvedMessageId,
        parentMessageId = resolvedMessageId,
        channelId = channelId?.let(::ChannelId),
        threadId = resolvedThreadId,
        isThreadTask = channelType == RaftThreadSurfaceKind.ReplyThread,
        assignee = memberFrom(claimedByType, claimedById, claimedByName, "task_assignee", diagnostics),
        creator = memberFrom(createdByType, createdById, createdByName, "task_creator", diagnostics),
        channelName = channelName,
        updatedAtLabel = (updatedAt ?: createdAt ?: claimedAt ?: completedAt).orEmpty(),
        canClaim = readOnlyReason.isNullOrBlank(),
        description = description?.trim()?.takeIf { it.isNotBlank() },
        readOnlyReason = readOnlyReason?.takeIf { it.isNotBlank() },
        channelType = channelType?.trim()?.takeIf { it.isNotBlank() },
        hostMessageId = hostMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        sourceMessageId = sourceMessageId.reportedSourceMessageId(),
        sourceMessageReported = sourceMessageId != TaskSourceMessageIdAbsent,
        sourceRecorded = sourceRecorded,
        conversationChannelId = resolvedConversationChannelId?.let(::ChannelId),
        conversationAnchored = taskV2,
        conversationReplyCount = conversationReplyCount?.coerceAtLeast(0),
        isLegacy = isLegacy == true,
        conversationFollowed = conversationFollowed,
        createdAt = createdAt?.trim()?.takeIf { it.isNotBlank() },
        claimedAt = claimedAt?.trim()?.takeIf { it.isNotBlank() },
        descriptionLoaded = description != null || hasDescription != true,
        conversationDetailsLoaded = conversationDetailsLoaded,
        activityAt = (activityAt ?: lastActivityAt ?: updatedAt)?.trim()?.takeIf { it.isNotBlank() },
        sourceSenderType = sourceSenderType?.takeIf { it != TaskSourceMessageIdAbsent && it.isNotBlank() },
        sourceSenderId = sourceSenderId?.takeIf { sourceSenderType != TaskSourceMessageIdAbsent && it.isNotBlank() },
        sourceSenderReported = sourceSenderType != TaskSourceMessageIdAbsent,
        completedAt = completedAt?.trim()?.takeIf { it.isNotBlank() },
        conversationUnreadCount = conversationUnreadCount?.coerceAtLeast(0),
        conversationUnreadReported = boardPage,
        after = after?.mapNotNull { it.toDomain() }.orEmpty(),
        before = before?.mapNotNull { it.toDomain() },
        beforeCount = beforeCount?.coerceAtLeast(0),
        afterReported = after != null,
        beforeReported = before != null,
    )
}

private fun memberFrom(
    type: String?,
    id: String?,
    name: String?,
    source: String,
    diagnostics: (String) -> Unit,
): MemberProfile? {
    if (id.isNullOrBlank()) return null
    val label = name?.trim().orEmpty().ifBlank { id }
    val kind =
        type.strictMemberKindOrNull(
            source = source,
            diagnostics = diagnostics,
            contract = MemberKindWireContract.InternalActor,
        ) ?: return null
    return MemberProfile(
        id = MemberId(id),
        displayName = label,
        handle = label,
        kind = kind,
        avatarLabel = label.toRaftAvatarLabel(),
        presence = Presence.Offline
    )
}
