package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.model.TaskId
import build.raft.app.model.TaskSummary
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Strict parser for the `/api/tasks` endpoints.
 *
 * Canonical wire contracts (see `packages/server/src/routes/tasks.ts` and
 * `services/taskService.ts`):
 *
 * - `GET  /api/tasks/server`                  → `{ tasks: TaskInfo[] }`
 * - `GET  /api/tasks/channel/:channelId`      → `{ tasks: TaskInfo[] }`
 * - `POST /api/tasks/channel/:channelId`      → `{ tasks: TaskInfo[] }`
 * - `PATCH /api/tasks/:taskId/claim`          → `{ task: TaskInfo }`
 * - `PATCH /api/tasks/:taskId/status`         → `{ task: TaskInfo }`
 * - `POST /api/tasks/convert-message`         → `{ task: TaskInfo }`
 *
 * `TaskInfo` (packages/shared/src/index.ts) is the *only* accepted shape;
 * no field aliases, no nested `data` wrappers. See [TaskWireDto] for the
 * decoded fields.
 */

private val taskParserJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

data class SharedTasksPayload(val tasks: List<TaskSummary>)

fun parseSharedServerTasksPayload(
    body: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedTasksPayload? {
    val envelope = runCatching { taskParserJson.decodeFromString<TasksListEnvelope>(body) }.getOrNull()
        ?: return null
    return SharedTasksPayload(tasks = envelope.tasks.mapNotNull { it.toTaskSummary(diagnostics) })
}

fun parseSharedTaskActionPayload(
    body: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): TaskSummary? {
    val envelope = runCatching { taskParserJson.decodeFromString<TaskEnvelope>(body) }.getOrNull()
        ?: return null
    return envelope.task?.toTaskSummary(diagnostics)
}

/**
 * Parses a paginated `GET /api/tasks/server` response (task #345). Absent JSON
 * `next_cursor` is treated as end-of-pages (`null`). Unknown keys are ignored
 * for forward compatibility, but the summary contract itself is locked by
 * tests.
 */
fun parseSharedServerTasksPagePayload(
    body: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): SharedServerTasksPage? {
    val envelope = runCatching { taskParserJson.decodeFromString<TasksPageEnvelope>(body) }.getOrNull()
        ?: return null
    return SharedServerTasksPage(
        // Every caller pages (`limit` set), so each row says whether the reader follows it.
        tasks = envelope.tasks.mapNotNull { it.toTaskSummary(diagnostics, boardPage = true) },
        nextCursor = envelope.next_cursor?.takeIf { it.isNotBlank() },
    )
}

/**
 * One task list row (a `GET /api/tasks/channel/:channelId` item), as the sync log's `task`
 * entity carries it (botiverse/slock #14975); null when the row does not decode or fails strict
 * task validation.
 */
@RaftCoreInternalApi fun parseSharedTaskRow(
    row: JsonObject,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): TaskSummary? {
    val wire =
        runCatching { taskParserJson.decodeFromJsonElement(TaskWireDto.serializer(), row) }
            .getOrNull()
            ?: return null
    if (wire.id.isBlank()) return null
    return wire.toTaskSummary(diagnostics)
}

@Serializable
private data class ChannelTaskReplyCountsEnvelope(
    val counts: Map<String, Int>? = null,
)

@Serializable
private data class ChannelTaskReplyCountsErrorEnvelope(
    val code: String? = null,
)

/**
 * Parses `GET /api/tasks/channel/:channelId/reply-counts?taskIds=...` (slock#19439):
 * `{ counts: { [taskId]: n } }`. Returns `null` when the envelope is malformed or omits `counts`;
 * skips blank keys and negative values.
 */
@RaftCoreInternalApi fun parseSharedChannelTaskReplyCountsPayload(body: String): Map<TaskId, Int>? {
    val envelope =
        runCatching { taskParserJson.decodeFromString<ChannelTaskReplyCountsEnvelope>(body) }.getOrNull()
            ?: return null
    val rawCounts = envelope.counts ?: return null
    val parsed = LinkedHashMap<TaskId, Int>(rawCounts.size)
    rawCounts.forEach { (rawId, count) ->
        val cleanId = rawId.trim()
        if (cleanId.isNotEmpty() && count >= 0) {
            parsed[TaskId(cleanId)] = count
        }
    }
    return parsed
}

/**
 * True when a 404 body is the server's structured `TASK_CHANNEL_NOT_FOUND_HUMAN_REFUSAL`
 * (`{"code":"task_channel_not_found",...}`), distinguishing a channel visibility refusal
 * (recoverable after joining the channel) from an older server lacking the `/reply-counts` route.
 */
@RaftCoreInternalApi fun isTaskChannelNotFoundErrorBody(body: String?): Boolean {
    val raw = body?.trim()?.takeIf(String::isNotEmpty) ?: return false
    val code =
        runCatching { taskParserJson.decodeFromString<ChannelTaskReplyCountsErrorEnvelope>(raw) }
            .getOrNull()
            ?.code
            ?.trim()
    return code == "task_channel_not_found"
}
