package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.TaskId
import build.raft.app.model.TaskSummary
import build.raft.app.strictProjectionDiagnosticsLogger
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/*
 * Task dependencies write contract (`POST /api/tasks/:taskId/after`, botiverse/slock `#19969`,
 * `packages/server/src/routes/tasks.ts`, `packages/web/src/store/taskAfterWrite.ts`):
 *
 * Body: `{ add?: number[], remove?: number[], expectedRevision?: number }` (task numbers on the
 * same board; all-or-nothing). Adding is behind `task_dependencies_write` (404
 * `unsupported_capability` while off); removing is unconditional.
 *
 * Answers `{ task }` (full task with `after` and `before`). A 409 carries either a refusal code
 * (`task_after_cycle`, `task_after_closed`, `task_after_too_many`, `task_before_too_many`,
 * `task_after_not_found`, `task_after_not_done`) or stale OCC `currentRevision`.
 */

@Serializable
@RaftCoreInternalApi data class TaskAfterRequestBody(
    val add: List<Int>? = null,
    val remove: List<Int>? = null,
    val expectedRevision: Long? = null,
)

private val taskAfterRequestJson = Json {
    encodeDefaults = false
    explicitNulls = false
}

private val taskAfterResponseJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** Builds the `POST /tasks/:taskId/after` request JSON (omitting empty lists and null revision). */
@RaftCoreInternalApi fun buildSharedTaskAfterBody(
    add: List<Int> = emptyList(),
    remove: List<Int> = emptyList(),
    expectedRevision: Long? = null,
): String =
    taskAfterRequestJson.encodeToString(
        TaskAfterRequestBody(
            add = add.takeIf { it.isNotEmpty() },
            remove = remove.takeIf { it.isNotEmpty() },
            expectedRevision = expectedRevision,
        )
    )

/** Outcome of `POST /api/tasks/:taskId/after`. */
@RaftCoreInternalApi sealed interface TaskAfterUpdateResult {
    /** Accepted: the task as the server holds it now (with `after` and `before`). */
    data class Saved(val task: TaskSummary) : TaskAfterUpdateResult

    /**
     * 409 conflict (stale revision, cycle, closed prerequisite, max dependencies reached, etc.):
     * the caller should re-read the task so local state matches the server before surfacing [error].
     */
    data class Conflict(
        val error: ScreenError,
        val currentRevision: Long? = null,
    ) : TaskAfterUpdateResult

    /** Any other refusal or transport/contract failure. */
    data class Failed(val error: ScreenError) : TaskAfterUpdateResult
}

@Serializable
private data class TaskAfterErrorEnvelope(
    val error: String? = null,
    val code: String? = null,
    val currentRevision: Long? = null,
)

/** Maps a `POST /tasks/:taskId/after` HTTP response into a typed [TaskAfterUpdateResult]. */
@RaftCoreInternalApi fun HomeNetworkResponse.toTaskAfterUpdateResult(
    expectedTaskId: TaskId? = null,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): TaskAfterUpdateResult {
    if (!isSuccessful) {
        val payload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText?.takeIf { it.isNotBlank() }
        val envelope =
            payload?.let {
                runCatching { taskAfterResponseJson.decodeFromString(TaskAfterErrorEnvelope.serializer(), it) }.getOrNull()
            }
        val screenError =
            ScreenError(
                code = "tasks_after_$code",
                retryable = code >= 500,
                serverMessage = envelope?.error?.trim()?.takeIf { it.isNotEmpty() },
                serverCode = envelope?.code?.trim()?.takeIf { it.isNotEmpty() },
                traceId = traceId ?: build.raft.app.network.RaftFailedRequestTraceIds.recent(),
            )
        return if (code == 409) {
            TaskAfterUpdateResult.Conflict(
                error = screenError,
                currentRevision = envelope?.currentRevision,
            )
        } else {
            TaskAfterUpdateResult.Failed(screenError)
        }
    }
    val task =
        bodyText
            ?.let { runCatching { taskAfterResponseJson.decodeFromString(TaskEnvelope.serializer(), it) }.getOrNull() }
            ?.task
            ?.toTaskSummary(diagnostics)
            ?.takeIf { expectedTaskId == null || it.id == expectedTaskId }
            ?: return TaskAfterUpdateResult.Failed(
                ScreenError(
                    code = "tasks_after_contract_mismatch",
                    retryable = false,
                    traceId = traceId,
                )
            )
    return TaskAfterUpdateResult.Saved(task)
}
