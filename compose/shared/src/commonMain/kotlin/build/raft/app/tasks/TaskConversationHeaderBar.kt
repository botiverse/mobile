package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.TaskHistoryEvent
import build.raft.app.data.TaskStatusOption
import build.raft.app.data.canEditAssignee
import build.raft.app.data.canEditStatus
import build.raft.app.data.taskAfterHoldingStart
import build.raft.app.data.taskStatusOptions
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftComboboxPicker
import build.raft.designsystem.components.RaftTaskStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The app's task status as the design system's (same order). An Unknown status is drawn neutral, as Backlog (no hue). */
internal fun TaskStatus.raftTaskStatus(): RaftTaskStatus =
    when (this) {
        TaskStatus.Backlog, TaskStatus.Unknown -> RaftTaskStatus.Backlog
        TaskStatus.Todo -> RaftTaskStatus.Todo
        TaskStatus.InProgress -> RaftTaskStatus.InProgress
        TaskStatus.InReview -> RaftTaskStatus.InReview
        TaskStatus.Done -> RaftTaskStatus.Done
        TaskStatus.Closed -> RaftTaskStatus.Closed
    }

/** What the task conversation's bar shows, derived purely from the task and the page state (web keys no edit on the role). */
@Immutable
internal data class TaskConversationHeaderBarModel(
    val status: TaskStatus,
    /** Empty: the status cannot be changed here (read-only task, or no store to write to). */
    val statusOptions: List<TaskStatusOption>,
    val statusUpdating: Boolean,
    /** The assignee's display name; null = unassigned. */
    val assigneeName: String?,
    val assigneeEditable: Boolean,
    /** Null: not known yet (the follow button waits). */
    val followed: Boolean?,
    val followPending: Boolean,
    /** Open prerequisite task numbers that hold moving to In Progress (empty when none or already In Progress). */
    val openAfterTaskNumbers: List<Int> = emptyList(),
) {
    val statusEditable: Boolean
        get() = statusOptions.size > 1
}

internal fun TaskSummary.taskConversationHeaderBarModel(
    state: TaskConversationHeaderState,
    statusUpdating: Boolean,
    /** The reader may write the task's channel ([build.raft.app.data.canWriteTasksInChannel]). */
    canWriteChannel: Boolean = true,
    /** Live tasks of this board so prerequisite statuses update immediately. */
    boardTasks: List<TaskSummary> = emptyList(),
): TaskConversationHeaderBarModel =
    TaskConversationHeaderBarModel(
        status = status,
        statusOptions =
            // This page is the task's own conversation, so In Review is retired here as on web
            // (`opensAsTaskConversation`): only a legacy orphan, which has no conversation, keeps it.
            if (canEditStatus(canWriteChannel)) taskStatusOptions(status, v2Task = opensAsTaskConversation()) else emptyList(),
        statusUpdating = statusUpdating,
        assigneeName = assignee?.displayName?.trim()?.takeIf { it.isNotBlank() },
        assigneeEditable = canEditAssignee(canWriteChannel),
        followed = state.followed(conversationFollowed),
        followPending = state.followPending,
        openAfterTaskNumbers = taskAfterHoldingStart(this, boardTasks),
    )

/**
 * Web `taskAssigneeCandidates.ts` (`slock#18376`): people who recently owned this task, most
 * recent first, as wire option keys (`user:<id>` / `agent:<id>`).
 *
 * [history] is in server order (oldest first). Each `assignee_changed` event, newest first,
 * contributes its new assignee and then the one it moved from; [current] leads when there is any
 * assignee history at all. Keys not in [candidateKeys] (no longer channel members) are dropped:
 * this only reorders the picker, never adds anyone to it. With no assignee history the result is
 * empty so the picker keeps its usual Humans-then-Agents order.
 */
internal fun recentTaskAssigneeHistoryKeys(
    history: List<TaskHistoryEvent>,
    current: MemberProfile?,
    candidateKeys: Set<String>,
): List<String> {
    val fromHistory = mutableListOf<String>()
    for (index in history.lastIndex downTo 0) {
        val event = history[index]
        if (event.eventType != "assignee_changed") continue
        val payload = event.payload
        taskAssigneeHistoryKey(
            payload.strictHistoryStringOrNull("assigneeType"),
            payload.strictHistoryStringOrNull("assigneeId"),
        )?.let(fromHistory::add)
        taskAssigneeHistoryKey(
            payload.strictHistoryStringOrNull("previousAssigneeType"),
            payload.strictHistoryStringOrNull("previousAssigneeId"),
        )?.let(fromHistory::add)
    }
    if (fromHistory.isEmpty()) return emptyList()
    val ordered = buildList(fromHistory.size + 1) {
        current?.taskAssigneeHistoryKey()?.let(::add)
        addAll(fromHistory)
    }
    val seen = HashSet<String>(ordered.size)
    return buildList {
        for (key in ordered) {
            if (key in candidateKeys && seen.add(key)) {
                add(key)
            }
        }
    }
}

/**
 * Web `orderRecentAssigneesFirst` (`slock#18376`): moves the members named in [recentKeys] to the
 * front in that order; everyone else keeps their relative order.
 */
internal fun orderRecentTaskAssigneesFirst(
    candidates: List<MemberProfile>,
    recentKeys: List<String>,
): List<MemberProfile> {
    if (recentKeys.isEmpty()) return candidates
    val rank = recentKeys.withIndex().associate { (index, key) -> key to index }
    val recent = mutableListOf<Pair<Int, MemberProfile>>()
    val rest = ArrayList<MemberProfile>(candidates.size)
    for (member in candidates) {
        val memberRank = member.taskAssigneeHistoryKey()?.let(rank::get)
        if (memberRank != null) {
            recent += memberRank to member
        } else {
            rest += member
        }
    }
    if (recent.isEmpty()) return candidates
    recent.sortBy { it.first }
    return buildList(candidates.size) {
        for ((_, member) in recent) add(member)
        addAll(rest)
    }
}

private fun taskAssigneeHistoryKey(type: String?, id: String?): String? {
    if ((type != "user" && type != "agent") || id.isNullOrEmpty()) return null
    return "$type:$id"
}

private fun MemberProfile.taskAssigneeHistoryKey(): String? {
    val type =
        when (kind) {
            MemberKind.Human -> "user"
            MemberKind.Agent -> "agent"
            else -> return null
        }
    return taskAssigneeHistoryKey(type, id.value)
}

private fun JsonObject.strictHistoryStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

/**
 * Web TaskProperties' assignee candidates (`useChannelMembers` + `dedupeTaskAssigneeMembers` +
 * `recentTaskAssigneeOptionIds` / `orderRecentAssigneesFirst`, `slock#18376`): people who recently
 * owned this task first (newest first, when [history] has assignee changes), then the task
 * channel's people, then its agents, each by display name; "Unassigned" comes first in the picker
 * as its own option.
 */
internal fun taskConversationAssigneeCandidates(
    members: List<MemberProfile>,
    history: List<TaskHistoryEvent> = emptyList(),
    current: MemberProfile? = null,
): List<MemberProfile> {
    val base =
        members
            .filter { it.kind == MemberKind.Human || it.kind == MemberKind.Agent }
            .distinctBy { it.kind to it.id }
            .sortedWith(compareBy<MemberProfile>({ if (it.kind == MemberKind.Human) 0 else 1 }, { it.displayName.lowercase() }))
    if (history.isEmpty()) return base
    val candidateKeys = base.mapNotNullTo(HashSet()) { it.taskAssigneeHistoryKey() }
    val recentKeys = recentTaskAssigneeHistoryKeys(history, current, candidateKeys)
    return orderRecentTaskAssigneesFirst(base, recentKeys)
}

/** The assignee picker's value for "no assignee" (its first option). */
internal const val TaskConversationUnassignedOptionId = "unassigned"

internal fun MemberProfile.taskConversationAssigneeOptionId(): String = "${kind.name}:${id.value}"

/**
 * Builds the combobox options for [TaskConversationAssigneePicker]: "Unassigned" always leads and
 * always survives search filtering (matching web `TaskProperties.tsx`: clearing an assignee never
 * requires emptying the search box first), followed by [candidates] in their caller-supplied order.
 */
internal fun taskConversationAssigneeOptions(
    candidates: List<MemberProfile>,
    unassignedLabel: String,
    query: String = "",
): List<RaftComboboxOption<String>> {
    val trimmedQuery = query.trim()
    return listOf(
        RaftComboboxOption(
            value = TaskConversationUnassignedOptionId,
            label = unassignedLabel,
            keywords = if (trimmedQuery.isNotEmpty()) listOf(trimmedQuery) else emptyList(),
        ),
    ) + candidates.map { member -> RaftComboboxOption(member.taskConversationAssigneeOptionId(), member.displayName) }
}

/**
 * The assignee picker (web TaskProperties' searchable InlineBadgeEditor), shown while composed:
 * "Unassigned", then the task channel's people and agents, filtered by what is typed. Where the
 * design system opens a searchable pick ([RaftComboboxPicker]): on a wide window the popup under
 * the assignee chip, [TaskConversationAssigneePopupWidth] wide as the web's (compose it in the
 * chip's box); on a phone a bottom sheet. Picking the current assignee closes it without a write.
 */
@Composable
internal fun TaskConversationAssigneePicker(
    current: MemberProfile?,
    candidates: List<MemberProfile>,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelect: (MemberProfile?) -> Unit,
    onDismiss: () -> Unit,
) {
    val unassigned = stringResource(Res.string.tasks_assignee_unassigned)
    val options =
        remember(candidates, unassigned, query) {
            taskConversationAssigneeOptions(candidates = candidates, unassignedLabel = unassigned, query = query)
        }
    val noMatches = stringResource(Res.string.common_no_matches)
    RaftComboboxPicker(
        expanded = true,
        value = current?.taskConversationAssigneeOptionId() ?: TaskConversationUnassignedOptionId,
        options = options,
        onValueChange = { id ->
            if (id == TaskConversationUnassignedOptionId) {
                onSelect(null)
            } else {
                candidates.firstOrNull { it.taskConversationAssigneeOptionId() == id }?.let(onSelect)
            }
        },
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.tasks_assignee_picker_title),
        emptyText = { noMatches },
        query = query,
        onQueryChange = onQueryChange,
        searchPlaceholder = stringResource(Res.string.tasks_search_assignees),
        width = TaskConversationAssigneePopupWidth,
    )
}

/** web InlineBadgeEditor (searchable) `w-[240px]`: the assignee popup on a wide window. */
internal val TaskConversationAssigneePopupWidth = 240.dp
