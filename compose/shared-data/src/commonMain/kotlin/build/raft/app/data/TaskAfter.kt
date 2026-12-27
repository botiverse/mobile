package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.TaskAfterRef
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary

/*
 * Task dependencies (`#wg-mobile-sync:#615`, botiverse/slock `#19962` / `#19969` / `#20017`,
 * `packages/shared/src/taskAfter.ts`, `packages/web/src/components/task/taskAfter.ts`,
 * `packages/web/src/store/taskDependencyFields.ts`):
 *
 * A task may "start after" other tasks of its own board (channel or DM). While any task it starts
 * after is not Done it cannot be claimed or moved to In Progress; everything else stays unchanged.
 * Words: "Starts after" / "Comes before", never "waits on" (which already names hand-off waiting).
 */

/** At most this many tasks a task may start after (slock `TASK_AFTER_MAX`). */
const val TASK_AFTER_MAX: Int = 10

/** At most this many tasks may start after one task (slock `TASK_BEFORE_MAX`, #20017). */
const val TASK_BEFORE_MAX: Int = 50

/** Largest valid PostgreSQL int4 task number (slock `TASK_NUMBER_MAX`). */
const val TASK_NUMBER_MAX: Int = 2_147_483_647

/** Structured refusal codes from `POST /api/tasks/:taskId/after` and `PATCH /api/tasks/:taskId/status`. */
object TaskAfterRefusalCodes {
    const val NOT_DONE: String = "task_after_not_done"
    const val OTHER_CHANNEL: String = "task_after_other_channel"
    const val CYCLE: String = "task_after_cycle"
    const val CLOSED: String = "task_after_closed"
    const val TOO_MANY: String = "task_after_too_many"
    const val TOO_MANY_BEFORE: String = "task_before_too_many"
    const val NOT_FOUND: String = "task_after_not_found"
    const val UNKNOWN_TASK: String = "task_after_task_not_found"
    const val SELF: String = "task_after_self"
    const val CREATE_STARTED: String = "task_after_create_started"
    const val NUMBERS_INVALID: String = "task_after_numbers_invalid"
    const val UNSUPPORTED_CAPABILITY: String = "unsupported_capability"
}

/**
 * Who may edit what [this] task starts after (web `useCanEditTaskAfter` -> `authorizeTaskAction("amend")`):
 * not a legacy task, not read-only (e.g. historical joint task), and the reader may write the channel.
 */
@RaftCoreInternalApi fun TaskSummary.canEditTaskAfter(canWriteChannel: Boolean = true): Boolean =
    !isLegacy && readOnlyReason == null && canWriteChannel

/**
 * The live status of a dependency ref on the same board: if [boardTasks] holds a copy of that task
 * on the same channel, its live status wins over the snapshot status carried on [ref] so badges and
 * status gates clear as soon as the prerequisite completes.
 */
@RaftCoreInternalApi fun liveTaskAfterStatus(
    ref: TaskAfterRef,
    boardTasks: List<TaskSummary>,
): TaskStatus =
    boardTasks.firstOrNull { it.taskNumber == ref.taskNumber }?.status ?: ref.status

/**
 * Live task copy for [ref] from [boardTasks] (same board), or null when not loaded locally.
 */
@RaftCoreInternalApi fun liveTaskAfterTask(
    ref: TaskAfterRef,
    boardTasks: List<TaskSummary>,
): TaskSummary? =
    boardTasks.firstOrNull { it.taskNumber == ref.taskNumber }

/**
 * Task numbers that [task] starts after which are not Done yet, resolved live against [boardTasks]
 * (matching web `openTaskAfterNumbers`).
 */
@RaftCoreInternalApi fun openTaskAfterNumbers(
    task: TaskSummary,
    boardTasks: List<TaskSummary> = emptyList(),
): List<Int> {
    if (task.after.isEmpty()) return emptyList()
    val sameBoard =
        if (boardTasks.isEmpty()) {
            emptyList()
        } else {
            val channelId = task.channelId
            if (channelId != null) boardTasks.filter { it.channelId == channelId } else boardTasks
        }
    return task.after
        .filter { ref -> liveTaskAfterStatus(ref, sameBoard) != TaskStatus.Done }
        .map { it.taskNumber }
}

/**
 * Open prerequisite task numbers that prevent [task] from moving to In Progress now (matching web
 * `taskAfterHoldingStart`): empty when [task] is already In Progress.
 */
@RaftCoreInternalApi fun taskAfterHoldingStart(
    task: TaskSummary,
    boardTasks: List<TaskSummary> = emptyList(),
): List<Int> =
    if (task.status == TaskStatus.InProgress) emptyList() else openTaskAfterNumbers(task, boardTasks)

/**
 * Whether task [from] starts after [target], directly or transitively through [byNumber] on the board.
 */
@RaftCoreInternalApi fun startsAfterTransitively(
    byNumber: Map<Int, TaskSummary>,
    from: Int,
    target: Int,
): Boolean {
    val seen = HashSet<Int>()
    val stack = ArrayDeque<Int>()
    stack.addLast(from)
    while (stack.isNotEmpty()) {
        val number = stack.removeLast()
        if (!seen.add(number)) continue
        val refs = byNumber[number]?.after.orEmpty()
        for (ref in refs) {
            if (ref.taskNumber == target) return true
            stack.addLast(ref.taskNumber)
        }
    }
    return false
}

/**
 * Candidate tasks on [board] that [task] may be set to start after (matching web `taskAfterCandidates`):
 * - Empty when [task] already starts after [TASK_AFTER_MAX] tasks.
 * - Excludes [task] itself, tasks already in `task.after`, Closed tasks, tasks without a number,
 *   tasks from another channel, and any task that transitively starts after [task] (prevents loops).
 * - Sorted by task number descending (newest first).
 */
@RaftCoreInternalApi fun taskAfterCandidates(
    task: TaskSummary,
    board: List<TaskSummary>,
): List<TaskSummary> {
    val selfNumber = task.taskNumber ?: return emptyList()
    if (task.after.size >= TASK_AFTER_MAX) return emptyList()
    val already = task.after.mapTo(HashSet()) { it.taskNumber }
    val sameBoard =
        task.channelId?.let { channelId -> board.filter { it.channelId == channelId } } ?: board
    val byNumber = HashMap<Int, TaskSummary>(sameBoard.size * 2)
    for (row in sameBoard) {
        val num = row.taskNumber ?: continue
        byNumber[num] = row
    }
    return sameBoard
        .asSequence()
        .filter { row ->
            val num = row.taskNumber
            num != null &&
                num != selfNumber &&
                num !in already &&
                row.status != TaskStatus.Closed &&
                !startsAfterTransitively(byNumber, num, selfNumber)
        }
        .sortedByDescending { it.taskNumber ?: 0 }
        .toList()
}

/**
 * Tasks that start after [task] ("Comes before", matching web `tasksComingAfter`):
 * derived live from [board] when loaded (sorted by task number ascending), else from `task.before`.
 */
@RaftCoreInternalApi fun tasksComingAfter(
    task: TaskSummary,
    board: List<TaskSummary>?,
): List<TaskAfterRef> {
    val selfNumber = task.taskNumber ?: return task.before.orEmpty()
    if (board == null) return task.before.orEmpty()
    val sameBoard =
        task.channelId?.let { channelId -> board.filter { it.channelId == channelId } } ?: board
    return sameBoard
        .asSequence()
        .filter { row -> row.taskNumber != null && row.after.any { it.taskNumber == selfNumber } }
        .sortedBy { it.taskNumber ?: 0 }
        .map { row ->
            TaskAfterRef(
                taskNumber = row.taskNumber!!,
                title = row.title,
                status = row.status,
                claimedByName = row.assignee?.handle,
            )
        }
        .toList()
}

/**
 * Defensive store cleanup when [removed] is deleted (matching web `withoutRemovedTaskDependency`):
 * removes [removed] from [this]'s `after` and `before` lists on the same board and updates
 * `beforeCount` accordingly. Returns [this] unchanged when nothing changes.
 */
@RaftCoreInternalApi fun TaskSummary.withoutRemovedTaskDependency(removed: TaskSummary): TaskSummary {
    val removedNumber = removed.taskNumber ?: return this
    if (channelId == null || removed.channelId == null || channelId != removed.channelId) return this
    val nextAfter =
        if (after.any { it.taskNumber == removedNumber }) {
            after.filterNot { it.taskNumber == removedNumber }
        } else {
            after
        }
    val currentBefore = before
    val nextBefore =
        if (currentBefore != null && currentBefore.any { it.taskNumber == removedNumber }) {
            currentBefore.filterNot { it.taskNumber == removedNumber }
        } else {
            currentBefore
        }
    val selfNumber = taskNumber
    val wasBefore = selfNumber != null && removed.after.any { it.taskNumber == selfNumber }
    val nextBeforeCount =
        when {
            nextBefore !== currentBefore -> nextBefore?.size
            wasBefore && currentBefore == null && beforeCount != null && beforeCount > 0 -> beforeCount - 1
            else -> beforeCount
        }
    if (nextAfter === after && nextBefore === currentBefore && nextBeforeCount == beforeCount) return this
    return copy(
        after = nextAfter,
        before = nextBefore,
        beforeCount = nextBeforeCount,
    )
}
