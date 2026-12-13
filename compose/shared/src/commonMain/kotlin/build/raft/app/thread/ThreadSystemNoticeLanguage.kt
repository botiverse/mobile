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
import build.raft.app.data.taskTitleInAssignmentLineText
import build.raft.app.resources.*

/*
 * System lines whose stored text is not in the reader's language, drawn in it from what the line
 * carries (#proj-mobile:#644): a migration starter notice (stored in English and Chinese) shows
 * only the reader's language, and a task claim or unassign line (stored in English) is written
 * from its `task-assignment` structure.
 */

/** A migration starter notice in [this] line, or null when it is anything else or not the expected shape. */
internal fun RaftThreadMessageItem.agentMigrationStarterNotice(): AgentMigrationStarterNotice? =
    if (isSystemMessage()) readAgentMigrationStarterNotice(systemSubtype, body) else null

/** The starter notice for a reader of [displayLocale] (the language the strings resolve in): their sentence, then the support ref under its label. */
@Composable
internal fun agentMigrationStarterNoticeText(
    notice: AgentMigrationStarterNotice,
    displayLocale: String = rememberRaftUiLocaleTag(),
): String =
    notice.sentenceFor(displayLocale) + "\n" +
        stringResource(Res.string.agent_migration_notice_support_ref, notice.supportRef)

/** The claim or unassign line [this] system line is; null for a hand-off (a card) or any other line. */
internal fun RaftThreadMessageItem.taskClaimOrUnassignLine(): TaskAssignmentLine? =
    if (isSystemMessage()) taskAssignmentNoticeOf(metadata)?.claimOrUnassignLine() else null

/** A party's name as the hand-off card names people: the local roster first, then the line's display name, then its handle. */
@Composable
private fun taskAssignmentPartyName(party: TaskAssignmentNoticeParty): String {
    val kind = if (party.type == TaskAssignmentPartyType.Agent) ThreadActionCardEntityKind.Agent else ThreadActionCardEntityKind.Human
    return LocalThreadActionCardNames.current.name(kind, party.id)?.takeIf { it.isNotBlank() }
        ?: party.displayName?.takeIf { it.isNotBlank() }
        ?: party.name?.takeIf { it.isNotBlank() }
        ?: stringResource(Res.string.task_amend_notice_someone)
}

/** A claim or unassign line in the reader's language: "📌 Otter took #51 "Ship it"", "🔓 Otter removed Bob from #51". */
@Composable
internal fun taskAssignmentLineText(line: TaskAssignmentLine, storedText: String = ""): String {
    val actor = taskAssignmentPartyName(line.actor)
    // The conversation's title for the task, else the one quoted in the stored English line.
    val title =
        (LocalThreadTaskTitlesByNumber.current[line.taskNumber] ?: taskTitleInAssignmentLineText(storedText, line.taskNumber))
            ?.let(::summarizeTaskAmendTitle)
            ?.takeIf { it.isNotBlank() }
    val task =
        if (title != null) {
            stringResource(Res.string.task_assignment_notice_task_titled, line.taskNumber, title)
        } else {
            stringResource(Res.string.task_handoff_task_number, line.taskNumber)
        }
    val other = line.other?.let { taskAssignmentPartyName(it) }
    return when (line.kind) {
        TaskAssignmentLineKind.Took -> stringResource(Res.string.task_assignment_notice_took, actor, task)
        TaskAssignmentLineKind.TookFrom -> stringResource(Res.string.task_assignment_notice_took_from, actor, task, other.orEmpty())
        TaskAssignmentLineKind.Unassigned -> stringResource(Res.string.task_assignment_notice_unassigned, actor, task)
        TaskAssignmentLineKind.UnassignedFrom -> stringResource(Res.string.task_assignment_notice_unassigned_from, actor, task, other.orEmpty())
    }
}
