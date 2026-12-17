package build.raft.app.thread

import androidx.compose.runtime.Composable
import build.raft.app.data.AgentMigrationStarterNotice
import build.raft.app.data.TaskAssignmentLine
import build.raft.app.data.TaskAssignmentLineKind
import build.raft.app.data.TaskAssignmentNoticeParty
import build.raft.app.data.TaskAssignmentPartyType
import build.raft.app.data.claimOrUnassignLine
import build.raft.app.data.readAgentMigrationStarterNotice
import build.raft.app.data.summarizeTaskAmendTitle
import build.raft.app.data.taskAssignmentNoticeOf
import build.raft.app.resources.*

/*
 * System lines whose stored text is not in the reader's language, drawn in it from what the line
 * carries (#proj-mobile:#644, botiverse/slock #19078):
 * - a legacy migration starter notice (stored in English and Chinese, with no metadata) shows
 *   only the reader's language and the support ref under its localized label;
 * - a task claim, release, or unassign line (stored in English) is written from its
 *   `task-assignment` structure when `previousAssignee` was recorded, the task title is known in
 *   this conversation, and the required party names resolve; otherwise the entire row keeps its
 *   stored English text.
 */

/** A legacy migration starter notice in [this] line, or null when it carries metadata or is not the exact three-line shape. */
internal fun RaftThreadMessageItem.agentMigrationStarterNotice(): AgentMigrationStarterNotice? =
    if (isSystemMessage()) readAgentMigrationStarterNotice(systemSubtype, body, metadata) else null

/** The starter notice for a reader of [displayLocale] (the language the strings resolve in): their sentence, then the support ref under its label. */
@Composable
internal fun agentMigrationStarterNoticeText(
    notice: AgentMigrationStarterNotice,
    displayLocale: String = rememberRaftUiLocaleTag(),
): String =
    notice.sentenceFor(displayLocale) + "\n" +
        stringResource(Res.string.agent_migration_notice_support_ref, notice.supportRef)

/** The claim, release, or unassign line [this] system line is; null for a hand-off (a card), older lines without `previousAssignee`, or any other line. */
internal fun RaftThreadMessageItem.taskClaimOrUnassignLine(): TaskAssignmentLine? =
    if (isSystemMessage()) taskAssignmentNoticeOf(metadata)?.claimOrUnassignLine() else null

/** A party's name as the hand-off card names people: the local roster first, then display name, then handle; null when none are known. */
@Composable
private fun taskAssignmentPartyName(party: TaskAssignmentNoticeParty): String? {
    val kind = if (party.type == TaskAssignmentPartyType.Agent) ThreadActionCardEntityKind.Agent else ThreadActionCardEntityKind.Human
    return LocalThreadActionCardNames.current.name(kind, party.id)?.takeIf { it.isNotBlank() }
        ?: party.displayName?.takeIf { it.isNotBlank() }
        ?: party.name?.takeIf { it.isNotBlank() }
}

/**
 * A claim, release, or unassign line in the reader's language (`"📌 Otter took #51 \"Ship it\""`,
 * `"🔓 Otter released #51 \"Ship it\""`, `"🔓 Otter unassigned #51 \"Ship it\""`). Returns null so
 * the entire row falls back to stored English text when the task title is not loaded/blank or a
 * required party name (actor, or previous holder for `TookFrom`) is unavailable.
 */
@Composable
internal fun taskAssignmentLineText(line: TaskAssignmentLine): String? {
    val actor = taskAssignmentPartyName(line.actor) ?: return null
    val title =
        LocalThreadTaskTitlesByNumber.current[line.taskNumber]
            ?.let(::summarizeTaskAmendTitle)
            ?.takeIf { it.isNotBlank() }
            ?: line.title?.let(::summarizeTaskAmendTitle)?.takeIf { it.isNotBlank() }
            ?: return null
    val task = stringResource(Res.string.task_assignment_notice_task_titled, line.taskNumber, title)
    return when (line.kind) {
        TaskAssignmentLineKind.Took -> stringResource(Res.string.task_assignment_notice_took, actor, task)
        TaskAssignmentLineKind.TookFrom -> {
            val from = line.other?.let { taskAssignmentPartyName(it) } ?: return null
            stringResource(Res.string.task_assignment_notice_took_from, actor, task, from)
        }
        TaskAssignmentLineKind.Released -> stringResource(Res.string.task_assignment_notice_released, actor, task)
        TaskAssignmentLineKind.Unassigned -> stringResource(Res.string.task_assignment_notice_unassigned, actor, task)
    }
}
