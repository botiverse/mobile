package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import build.raft.app.RaftCoreInternalApi
import build.raft.app.channelAnnouncementNoticeLine
import build.raft.app.data.ActionCardSpecEntityRef
import build.raft.app.data.AgentMigrationStarterNotice
import build.raft.app.data.AgentWorkerEndReason
import build.raft.app.data.ChannelAnnouncementNotice
import build.raft.app.data.ChannelMembershipNotice
import build.raft.app.data.ChannelMembershipNoticeAction
import build.raft.app.data.ChannelRenameNotice
import build.raft.app.data.DeliveryHoldNotice
import build.raft.app.data.SystemNotice
import build.raft.app.data.SystemNoticeDurationParts
import build.raft.app.data.SystemNoticeSegment
import build.raft.app.data.SystemNoticeSubject
import build.raft.app.data.TaskAfterNotice
import build.raft.app.data.TaskAfterNoticeEvent
import build.raft.app.data.TaskAmendNotice
import build.raft.app.data.TaskAssignmentLine
import build.raft.app.data.TaskCreatedFromMessageNotice
import build.raft.app.data.TaskStatusNotice
import build.raft.app.data.TaskStatusNoticeStatus
import build.raft.app.data.WorkerEndedNotice
import build.raft.app.data.WorkerEndedNoticeEndReason
import build.raft.app.data.WorkerEndedNoticeLimits
import build.raft.app.data.WorkerEndedNoticeParent
import build.raft.app.data.actionCardDisplayLocale
import build.raft.app.data.channelAnnouncementNoticeOf
import build.raft.app.data.channelMembershipNoticeOf
import build.raft.app.data.channelRenameNoticeOf
import build.raft.app.data.claimOrUnassignLine
import build.raft.app.data.deliveryHoldNoticeOf
import build.raft.app.data.formatTaskCreatedFromMessageRef
import build.raft.app.data.readAgentMigrationStarterNotice
import build.raft.app.data.renderSystemNoticeLine
import build.raft.app.data.stopHungAgentPage
import build.raft.app.data.systemNoticeDurationParts
import build.raft.app.data.systemNoticeOf
import build.raft.app.data.taskAmendNoticeOf
import build.raft.app.data.taskAssignmentNoticeOf
import build.raft.app.data.taskCreatedFromMessageNoticeOf
import build.raft.app.data.taskAfterNoticeOf
import build.raft.app.data.taskStatusNoticeGlyph
import build.raft.app.data.taskStatusNoticeOf
import build.raft.app.data.workerEndedNoticeOf
import build.raft.app.deliveryHoldNoticeLine
import build.raft.app.members.membersWorkerEndReasonText
import build.raft.app.members.membersWorkerSpanText
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftLocalizedShortDateTime
import build.raft.app.resources.*
import org.jetbrains.compose.resources.StringResource

/*
 * A generic system notice (`actionMetadata.kind: "system-notice"`, botiverse/slock #19029, web
 * `SystemNoticeText.tsx`) in the reader's language: each line's template in the App's UI language
 * (else English) with its params filled in. Entities are named as the reader knows them, else by
 * their fallback; a duration and a time are formatted here. The row's stored English text is
 * shown instead for anything the App can't read (SystemNotice.kt).
 */

/** The generic system notice [this] system line carries; null for any other line. */
internal fun RaftThreadMessageItem.systemNotice(): SystemNotice? = if (isSystemMessage()) systemNoticeOf(metadata) else null

/** The notice's lines in the reader's language, one per line (web `SystemNoticeText`). */
@Composable
internal fun systemNoticeText(
    notice: SystemNotice,
    displayLocale: String = actionCardDisplayLocale(rememberRaftUiLocaleTag()),
    timeContext: RaftTimeContext? = null,
): String {
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val text = StringBuilder()
    for ((index, line) in notice.lines.withIndex()) {
        if (index > 0) text.append('\n')
        for (segment in renderSystemNoticeLine(line, displayLocale)) {
            when (segment) {
                is SystemNoticeSegment.Text -> text.append(segment.text)
                is SystemNoticeSegment.Ref ->
                    text.append(names.actionCardSpecEntityName(segment.ref, segment.ref.serverId, viewerServerId)?.takeIf { it.isNotBlank() } ?: segment.ref.fallback)
                is SystemNoticeSegment.Duration -> text.append(systemNoticeDurationText(segment.ms))
                is SystemNoticeSegment.Time -> text.append(raftLocalizedShortDateTime(segment.epochMs, timeContext))
            }
        }
    }
    return text.toString()
}

/**
 * A `" · "` separator keeps to the words before it: a line that wraps breaks
 * after the dot, never before, so no line starts with `"·"` (web
 * `bindSeparators` in `systemNoticeCopy.ts`, botiverse/slock #19502).
 */
internal fun bindSystemNoticeSeparators(text: String): String =
    text.replace(" · ", "\u00a0· ")

/** Web `formatSystemNoticeDuration`: seconds under a minute, minutes under 90, else hours to one decimal. */
@Composable
internal fun systemNoticeDurationText(ms: Long): String =
    when (val parts = systemNoticeDurationParts(ms)) {
        is SystemNoticeDurationParts.Seconds ->
            stringResource(
                if (parts.count == 1L) Res.string.system_notice_duration_seconds_one else Res.string.system_notice_duration_seconds_other,
                parts.count.toInt(),
            )
        is SystemNoticeDurationParts.Minutes ->
            stringResource(
                if (parts.count == 1L) Res.string.system_notice_duration_minutes_one else Res.string.system_notice_duration_minutes_other,
                parts.count.toInt(),
            )
        is SystemNoticeDurationParts.Hours -> {
            val whole = (parts.tenths / 10).toInt()
            val tenth = (parts.tenths % 10).toInt()
            when {
                tenth != 0 -> stringResource(Res.string.system_notice_duration_hours_fraction, whole, tenth)
                whole == 1 -> stringResource(Res.string.system_notice_duration_hours_one, whole)
                else -> stringResource(Res.string.system_notice_duration_hours_other, whole)
            }
        }
    }

/** The task status notice [this] system line carries; null for any other line. */
internal fun RaftThreadMessageItem.taskStatusNotice(): TaskStatusNotice? =
    if (isSystemMessage()) taskStatusNoticeOf(metadata) else null

private fun TaskStatusNoticeStatus.statusLabelResource(): StringResource =
    when (this) {
        TaskStatusNoticeStatus.Backlog -> Res.string.tasks_status_backlog
        TaskStatusNoticeStatus.Todo -> Res.string.tasks_status_todo
        TaskStatusNoticeStatus.InProgress -> Res.string.tasks_status_in_progress
        TaskStatusNoticeStatus.InReview -> Res.string.tasks_status_in_review
        TaskStatusNoticeStatus.Done -> Res.string.tasks_status_done
        TaskStatusNoticeStatus.Closed -> Res.string.tasks_status_closed
    }

/**
 * A task status line ("✅ Cody moved #7 "…" to Done", "Cody moved #7 to Backlog: <reason>") in the
 * reader's language from its `task-status` structure (botiverse/slock #19041, web
 * `taskStatusNoticeLine`). The actor is named from the local server roster first, else by
 * fallback; the status glyph is the record's in every language (none for Backlog).
 */
@Composable
internal fun taskStatusNoticeLine(notice: TaskStatusNotice): String {
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val actorRef = notice.actor.toEntityRef()
    val actorName = names.actionCardSpecEntityName(actorRef, actorRef.serverId, viewerServerId)?.takeIf { it.isNotBlank() } ?: notice.actor.fallback
    val taskNumber = notice.taskNumber.toString()
    val statusLabel = stringResource(notice.status.statusLabelResource())
    if (notice.status == TaskStatusNoticeStatus.Backlog) {
        val reason = notice.backlogReason
        return if (reason != null) {
            stringResource(Res.string.task_status_notice_backlog_reason, actorName, taskNumber, statusLabel, reason)
        } else {
            stringResource(Res.string.task_status_notice_backlog, actorName, taskNumber, statusLabel)
        }
    }
    val line = stringResource(Res.string.task_status_notice_moved, actorName, taskNumber, notice.title, statusLabel)
    val glyph = taskStatusNoticeGlyph(notice.status)
    return if (glyph != null) "$glyph $line" else line
}

/** The task dependency notice [this] system line carries; null for any other line. */
internal fun RaftThreadMessageItem.taskAfterNotice(): TaskAfterNotice? =
    if (isSystemMessage()) taskAfterNoticeOf(metadata) else null

/**
 * A task dependency line (`actionMetadata.kind == "task-after"`, botiverse/slock `#19962`/`#19969`,
 * web `taskAfterNoticeLine`) in the reader's language. The glyphs match the record in every locale;
 * the actor for `added`/`removed` resolves from the local server roster first, else fallback.
 */
@Composable
internal fun taskAfterNoticeLine(notice: TaskAfterNotice): String {
    val number = notice.taskNumber.toString()
    val afterNumber = notice.afterTaskNumber.toString()
    return when (notice.event) {
        TaskAfterNoticeEvent.Unblocked ->
            "\uD83D\uDD13 ${stringResource(Res.string.task_after_notice_unblocked, afterNumber, notice.afterTitle, number, notice.title)}"
        TaskAfterNoticeEvent.Closed ->
            "\u26D4 ${stringResource(Res.string.task_after_notice_closed, afterNumber, notice.afterTitle, number, notice.title)}"
        TaskAfterNoticeEvent.Deleted -> {
            val res =
                if (notice.canStart) {
                    Res.string.task_after_notice_deleted_can_start
                } else {
                    Res.string.task_after_notice_deleted
                }
            "\uD83D\uDDD1\uFE0F ${stringResource(res, afterNumber, notice.afterTitle, number, notice.title)}"
        }
        TaskAfterNoticeEvent.Added,
        TaskAfterNoticeEvent.Removed -> {
            val actor = notice.actor
            val names = LocalThreadActionCardNames.current
            val viewerServerId = LocalThreadViewerServerId.current
            val actorName =
                actor?.let { resolveTypedSystemNoticeEntityName(it.toEntityRef(), names, viewerServerId) }
                    ?: ""
            val res =
                if (notice.event == TaskAfterNoticeEvent.Added) {
                    Res.string.task_after_notice_added
                } else {
                    Res.string.task_after_notice_removed
                }
            stringResource(res, actorName, number, afterNumber, notice.afterTitle)
        }
    }
}

/**
 * Resolves a typed system notice entity's display name strictly within the viewer's own server
 * (matching web `useSystemNoticeEntityName`: never reads the local roster when `viewerServerId`
 * is absent/blank or when the ref names a different server, and falls back on blank lookup results).
 */
private fun resolveTypedSystemNoticeEntityName(
    ref: ActionCardSpecEntityRef,
    names: ThreadActionCardNameLookup,
    viewerServerId: String?,
): String {
    val cleanViewerServerId = viewerServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return ref.fallback
    val cleanRefServerId = ref.serverId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanRefServerId != null && cleanRefServerId != cleanViewerServerId) return ref.fallback
    return names.actionCardSpecEntityName(ref, cleanRefServerId, cleanViewerServerId)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: ref.fallback
}

/**
 * A channel membership line ("@carol was added to this channel.", "@ada joined this channel.") in
 * the reader's language from its `channel-membership` structure (botiverse/slock #19388, web
 * `channelMembershipNoticeLine`). The subject is named from the local server roster first
 * (enforcing cross-server `serverId` isolation), else by fallback.
 */
@Composable
internal fun channelMembershipNoticeLine(notice: ChannelMembershipNotice): String {
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val subjectName = resolveTypedSystemNoticeEntityName(notice.subject.toEntityRef(), names, viewerServerId)
    val resource =
        when (notice.action) {
            ChannelMembershipNoticeAction.Added -> Res.string.channel_membership_notice_added
            ChannelMembershipNoticeAction.Removed -> Res.string.channel_membership_notice_removed
            ChannelMembershipNoticeAction.Joined -> Res.string.channel_membership_notice_joined
            ChannelMembershipNoticeAction.JoinedAsGuest -> Res.string.channel_membership_notice_joined_as_guest
        }
    return stringResource(resource, subjectName)
}

/**
 * A channel rename line ("@alice renamed this channel from #old to #new.") in the reader's
 * language from its `channel-rename` structure (botiverse/slock #19388, web
 * `channelRenameNoticeLine`). The actor is named from the local server roster first, else by
 * fallback.
 */
@Composable
internal fun channelRenameNoticeLine(notice: ChannelRenameNotice): String {
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val actorName = resolveTypedSystemNoticeEntityName(notice.actor.toEntityRef(), names, viewerServerId)
    return stringResource(Res.string.channel_rename_notice_renamed, actorName, notice.oldName, notice.newName)
}

/**
 * A task-created-from-message line ("📌 Alice created #general:#7 \"Fix login\" from this message",
 * or multiple tasks, or DM "#7") in the reader's language from its `task-created-from-message`
 * structure (botiverse/slock #19394, web `taskCreatedFromMessageNoticeLine`). The actor is named
 * strictly within the viewer's own server roster first, else by fallback.
 */
@Composable
internal fun taskCreatedFromMessageNoticeLine(notice: TaskCreatedFromMessageNotice): String {
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val actorName = resolveTypedSystemNoticeEntityName(notice.actor.toEntityRef(), names, viewerServerId)
    val items =
        notice.tasks.map { task ->
            val ref = formatTaskCreatedFromMessageRef(notice.channelName, task.taskNumber)
            stringResource(Res.string.task_created_from_message_notice_item, ref, task.title)
        }
    var joinedTasks = items.firstOrNull().orEmpty()
    for (item in items.drop(1)) {
        joinedTasks = stringResource(Res.string.thread_system_group_list_join, joinedTasks, item)
    }
    val resource =
        if (notice.tasks.size > 1) {
            Res.string.task_created_from_message_notice_created_many
        } else {
            Res.string.task_created_from_message_notice_created
        }
    return stringResource(resource, actorName, joinedTasks)
}

private val WorkerEndedWhoPlaceholder = Regex("""\{(worker|agent)\}""")

/**
 * Resolves a `worker-ended` parent agent's live bare handle (`agent.name`, without `@`) strictly
 * within the viewer's own server (matching web `useWorkerEndedParentHandle`: returns fallback when
 * `viewerServerId` is absent/blank, when `parent.serverId` names a different server, or when the
 * local roster has no non-blank handle — never substitutes a spaced display name into `@{parent}`).
 */
private fun resolveWorkerEndedParentHandle(
    parent: WorkerEndedNoticeParent,
    names: ThreadActionCardNameLookup,
    viewerServerId: String?,
): String {
    val cleanViewerServerId = viewerServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return parent.fallback
    val cleanRefServerId = parent.serverId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanRefServerId != null && cleanRefServerId != cleanViewerServerId) return parent.fallback
    return names.handle(ThreadActionCardEntityKind.Agent, parent.id)
        ?.trim()
        ?.removePrefix("@")
        ?.takeIf { it.isNotEmpty() }
        ?: parent.fallback
}

@OptIn(RaftCoreInternalApi::class)
private fun WorkerEndedNoticeEndReason.toAgentWorkerEndReason(): AgentWorkerEndReason =
    when (this) {
        WorkerEndedNoticeEndReason.Exited -> AgentWorkerEndReason.Exited
        WorkerEndedNoticeEndReason.Stopped -> AgentWorkerEndReason.Stopped
        WorkerEndedNoticeEndReason.ParentRestarted -> AgentWorkerEndReason.ParentRestarted
        WorkerEndedNoticeEndReason.DaemonShutdown -> AgentWorkerEndReason.DaemonShutdown
        WorkerEndedNoticeEndReason.StartFailed -> AgentWorkerEndReason.StartFailed
        WorkerEndedNoticeEndReason.Done -> AgentWorkerEndReason.Done
        WorkerEndedNoticeEndReason.CouldNotFinish -> AgentWorkerEndReason.CouldNotFinish
        WorkerEndedNoticeEndReason.WaitingOn -> AgentWorkerEndReason.WaitingOn
        WorkerEndedNoticeEndReason.StoppedBy -> AgentWorkerEndReason.StoppedBy
        WorkerEndedNoticeEndReason.StoppedByPerson -> AgentWorkerEndReason.StoppedByPerson
        WorkerEndedNoticeEndReason.Expired -> AgentWorkerEndReason.Expired
        WorkerEndedNoticeEndReason.TurnFailed -> AgentWorkerEndReason.TurnFailed
    }

/**
 * A Worker ended / undelegated record line in the reader's language from its `worker-ended` v1
 * structure (botiverse/slock #19399, web `workerEndedNoticeLine`). Reuses existing
 * `conversation_worker_who`, `membersWorkerSpanText`, `membersWorkerEndReasonText`, and
 * `member_activity_workers_event_ended_no_note` so all 8 locales match Web verbatim.
 */
@OptIn(RaftCoreInternalApi::class)
@Composable
internal fun workerEndedNoticeLine(notice: WorkerEndedNotice): String {
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val parent = resolveWorkerEndedParentHandle(notice.parent, names, viewerServerId)
    val whoTemplate = stringResource(Res.string.conversation_worker_who)
    val who =
        WorkerEndedWhoPlaceholder.replace(whoTemplate) { match ->
            when (match.groupValues[1]) {
                "worker" -> notice.worker
                "agent" -> parent
                else -> match.value
            }
        }
    return when (notice) {
        is WorkerEndedNotice.Undelegated -> {
            val heldMs = notice.heldMs
            if (heldMs == null) {
                stringResource(Res.string.worker_ended_notice_undelegated, who, parent)
            } else {
                val span = membersWorkerSpanText(heldMs)
                stringResource(Res.string.worker_ended_notice_undelegated_after, who, span, parent)
            }
        }
        is WorkerEndedNotice.Ended -> {
            val span = membersWorkerSpanText(notice.durationMs)
            val rawNote = notice.note
            val note: String =
                when {
                    rawNote == null -> stringResource(Res.string.member_activity_workers_event_ended_no_note)
                    notice.noteTruncated ->
                        stringResource(
                            Res.string.worker_ended_notice_note_truncated,
                            rawNote,
                            WorkerEndedNoticeLimits.MAX_NOTE_LENGTH,
                            parent,
                        )
                    else -> rawNote
                }
            val head =
                when (notice.reason) {
                    WorkerEndedNoticeEndReason.Done ->
                        stringResource(Res.string.worker_ended_notice_finished, who, span, note)
                    WorkerEndedNoticeEndReason.CouldNotFinish ->
                        stringResource(Res.string.worker_ended_notice_could_not_finish, who, span, note)
                    WorkerEndedNoticeEndReason.WaitingOn -> {
                        val reasonText =
                            membersWorkerEndReasonText(
                                reason = notice.reason.toAgentWorkerEndReason(),
                                parentHandle = parent,
                                waitingOn = notice.waitingOn,
                            )
                        stringResource(Res.string.worker_ended_notice_waiting_on, who, reasonText, span, note)
                    }
                    else -> {
                        val reasonText =
                            membersWorkerEndReasonText(
                                reason = notice.reason.toAgentWorkerEndReason(),
                                parentHandle = parent,
                                stoppedBy = notice.stoppedBy,
                                failureClass = notice.failureClass,
                                refusalCategory = notice.refusalCategory,
                            )
                        stringResource(Res.string.worker_ended_notice_stopped, who, reasonText, span, note)
                    }
                }
            if (notice.handedBack > 0L) {
                stringResource(
                    if (notice.handedBack == 1L) {
                        Res.string.worker_ended_notice_handed_back_one
                    } else {
                        Res.string.worker_ended_notice_handed_back_other
                    },
                    head,
                    notice.handedBack,
                    parent,
                )
            } else {
                head
            }
        }
    }
}

internal data class ResolvedLocalizedSystemNotice(
    val text: String,
    val appendExpandedDetails: Boolean,
    val subject: SystemNoticeSubject? = null,
    /** The agent a `runtime_stop_hung` notice's `Agent page:` line opens (the Agent detail page). */
    val agentPage: ActionCardSpecEntityRef? = null,
)

private data class ParsedLocalizedSystemNotice(
    val announcement: ChannelAnnouncementNotice?,
    val membership: ChannelMembershipNotice?,
    val rename: ChannelRenameNotice?,
    val taskAmend: TaskAmendNotice?,
    val taskCreatedFromMessage: TaskCreatedFromMessageNotice?,
    val taskAssignmentLine: TaskAssignmentLine?,
    val taskStatus: TaskStatusNotice?,
    val taskAfter: TaskAfterNotice?,
    val workerEnded: WorkerEndedNotice?,
    val deliveryHold: DeliveryHoldNotice?,
    val systemNotice: SystemNotice?,
    val starterNotice: AgentMigrationStarterNotice?,
)

/**
 * Resolves a system message's localized display text from its structured metadata (or the legacy
 * three-line migration shape when metadata is empty), matching web `MessageItem.tsx` precedence:
 * `channel-announcement` -> `channel-membership` -> `channel-rename` -> `task-amend` ->
 * `task-created-from-message` -> `task-assignment` (claim/release/unassign) -> `task-status` ->
 * `worker-ended` -> `delivery-hold-notice` -> `system-notice` -> legacy 3-line migration split.
 * Returns null when the stored English text should be shown verbatim.
 */
@Composable
internal fun resolveLocalizedSystemNotice(
    content: String,
    systemSubtype: String?,
    metadata: Map<String, String>,
    isSystem: Boolean = true,
    isDm: Boolean = false,
    timeContext: RaftTimeContext? = null,
): ResolvedLocalizedSystemNotice? {
    val parsed =
        remember(content, systemSubtype, metadata, isSystem) {
            val systemNotice = if (isSystem) systemNoticeOf(metadata) else null
            ParsedLocalizedSystemNotice(
                announcement = channelAnnouncementNoticeOf(metadata),
                membership = if (isSystem) channelMembershipNoticeOf(metadata) else null,
                rename = if (isSystem) channelRenameNoticeOf(metadata) else null,
                taskAmend = taskAmendNoticeOf(metadata),
                taskCreatedFromMessage = if (isSystem) taskCreatedFromMessageNoticeOf(metadata) else null,
                taskAssignmentLine = if (isSystem) taskAssignmentNoticeOf(metadata)?.claimOrUnassignLine() else null,
                taskStatus = if (isSystem) taskStatusNoticeOf(metadata) else null,
                taskAfter = if (isSystem) taskAfterNoticeOf(metadata) else null,
                workerEnded = if (isSystem) workerEndedNoticeOf(metadata) else null,
                deliveryHold = deliveryHoldNoticeOf(metadata),
                systemNotice = systemNotice,
                starterNotice =
                    if (!isSystem || systemNotice != null) {
                        null
                    } else {
                        readAgentMigrationStarterNotice(systemSubtype, content, metadata)
                    },
            )
        }
    parsed.announcement?.let {
        return ResolvedLocalizedSystemNotice(
            text = channelAnnouncementNoticeLine(it, isDm = isDm),
            appendExpandedDetails = false,
        )
    }
    parsed.membership?.let {
        return ResolvedLocalizedSystemNotice(
            text = channelMembershipNoticeLine(it),
            appendExpandedDetails = true,
        )
    }
    parsed.rename?.let {
        return ResolvedLocalizedSystemNotice(
            text = channelRenameNoticeLine(it),
            appendExpandedDetails = true,
        )
    }
    parsed.taskAmend?.let {
        return ResolvedLocalizedSystemNotice(
            text = taskAmendNoticeLine(it),
            appendExpandedDetails = false,
        )
    }
    parsed.taskCreatedFromMessage?.let {
        return ResolvedLocalizedSystemNotice(
            text = taskCreatedFromMessageNoticeLine(it),
            appendExpandedDetails = true,
        )
    }
    parsed.taskAssignmentLine?.let { line ->
        taskAssignmentLineText(line)?.let { text ->
            return ResolvedLocalizedSystemNotice(
                text = text,
                appendExpandedDetails = false,
            )
        }
    }
    parsed.taskStatus?.let {
        return ResolvedLocalizedSystemNotice(
            text = taskStatusNoticeLine(it),
            appendExpandedDetails = true,
        )
    }
    parsed.taskAfter?.let {
        return ResolvedLocalizedSystemNotice(
            text = taskAfterNoticeLine(it),
            appendExpandedDetails = true,
        )
    }
    parsed.workerEnded?.let {
        return ResolvedLocalizedSystemNotice(
            text = workerEndedNoticeLine(it),
            appendExpandedDetails = true,
        )
    }
    parsed.deliveryHold?.let {
        return ResolvedLocalizedSystemNotice(
            text = deliveryHoldNoticeLine(it, timeContext = timeContext),
            appendExpandedDetails = false,
        )
    }
    parsed.systemNotice?.let {
        return ResolvedLocalizedSystemNotice(
            text = bindSystemNoticeSeparators(systemNoticeText(it, timeContext = timeContext)),
            appendExpandedDetails = true,
            subject = it.subject,
            agentPage = it.stopHungAgentPage(),
        )
    }
    parsed.starterNotice?.let {
        return ResolvedLocalizedSystemNotice(
            text = agentMigrationStarterNoticeText(it),
            appendExpandedDetails = true,
        )
    }
    return null
}
