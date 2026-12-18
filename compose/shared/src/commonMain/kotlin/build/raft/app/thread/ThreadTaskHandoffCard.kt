package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import build.raft.app.EmptyRaftAgentStatusResolver
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.rememberRaftErrorToast
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.EmptyRaftMemberModelLabelResolver
import build.raft.app.members.LocalRaftJointActorSurface
import build.raft.app.members.LocalRaftMemberPreviewCardSource
import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftColor
import build.raft.app.rememberRaftAgentStatusIndicatorState
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.RaftMemberModelLabelResolver
import build.raft.app.members.RaftMemberPreviewCardContent
import build.raft.app.RaftUserContentLocaleList
import build.raft.app.data.ResolvedActor
import build.raft.app.data.ScreenError
import build.raft.app.data.TaskAssignReasonMaxLength
import build.raft.app.data.TaskAssignmentNotice
import build.raft.app.data.TaskAssignmentNoticeParty
import build.raft.app.data.TaskAssignmentPartyType
import build.raft.app.data.TaskAssignmentTimelineLine
import build.raft.app.data.TaskHandoffReturned
import build.raft.app.data.TaskHandoffTimeline
import build.raft.app.data.asTaskHandoff
import build.raft.app.data.drawnTaskHandoffAnswers
import build.raft.app.data.sameParty
import build.raft.app.data.taskAssignmentNoticeOf
import build.raft.app.data.taskHandoffAnswerIndexOrNull
import build.raft.app.data.taskHandoffTimeline
import build.raft.app.members.explicitAvatarWireValue
import build.raft.app.currentRaftDateTimeContext
import build.raft.app.markdown.RaftCleanCopyClipboardScope
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.markdown.RaftRichTextChromeKind
import build.raft.app.markdown.ThreadMarkdownTag
import build.raft.app.markdown.ThreadMarkdownTagKind
import build.raft.app.markdown.raftInlineDecorations
import build.raft.app.markdown.raftInlineGapInlineContent
import build.raft.app.markdown.raftMarkdownInlineBoxStyle
import build.raft.app.markdown.raftMarkdownInlineContentIds
import build.raft.app.markdown.raftMarkdownReadableSemantics
import build.raft.app.markdown.raftMarkdownRichTextTagFontSizeStyle
import build.raft.app.markdown.raftMarkdownTagSpanStyle
import build.raft.app.markdown.raftTextWithoutInlineGaps
import build.raft.app.markdown.withRaftInlineBox
import build.raft.app.markdown.withRaftInlineChipGaps
import build.raft.app.memberDetailIdentity
import build.raft.app.messages
import build.raft.app.model.MemberKind
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.appAvatarWireValueOrNull
import build.raft.app.raftAvatarKind
import build.raft.app.raftMemberAvatarCacheSubject
import build.raft.app.raftPlatformMessageTextPointerSelectable
import build.raft.app.members.raftMemberAvatarWireValue
import build.raft.app.members.rememberRaftJointActor
import build.raft.app.members.rememberRaftMemberAuthorFacts
import build.raft.app.members.rememberRaftMemberAvatarPending
import build.raft.app.members.rememberRaftMemberAvatarResolver
import build.raft.app.members.rememberRaftMemberAvatarWireValue
import build.raft.app.members.renderedAvatarWireValue
import build.raft.app.resources.*
import build.raft.app.thread.memberDetailIdentity
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftMessageActionCardActions
import build.raft.designsystem.components.RaftMessageActionCardDefaults
import build.raft.designsystem.components.RaftMessageActionCardHeaderDescription
import build.raft.designsystem.components.RaftMessageActionCardWaitingOn
import build.raft.designsystem.components.RaftPreviewCardState
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldSize
import build.raft.designsystem.components.RaftToastIntent
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.rememberRaftCopyAction
import build.raft.designsystem.haptics.rememberRaftHaptics
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import kotlinx.coroutines.launch

/*
 * A task handed to someone (by someone else than its new assignee, with or without a reason), in
 * the task's conversation (web `MessageItem.tsx` `TaskHandoffMessageRow` + `TaskHandoffCard.tsx` +
 * `useTaskPartyIdentity.ts`, botiverse/slock #15631):
 *
 * The hand-off is the message of whoever made it (their avatar in the gutter, their display name
 * and time in the header, never grouped under adjacent messages), and its body is the card:
 *
 *   Assigned to xxchan                      (Reassigned from Bob to xxchan when someone else moved
 *   #51 Ship it                              the task; Assigned back to xxchan when it goes back to
 *   <the reason, when there is one>          whoever handed it to the actor)
 *
 * People are named by display name, not @handle; the viewer, when the task went to them, wears the
 * yellow "you" sticker a self @mention wears. Claims and unassigns stay one-line system notices.
 */

/**
 * Title of each task in the conversation's task context, by task number (web MessageItem
 * `taskByChannelNumber`, botiverse/slock #15631). Empty when unknown; the card shows `#N` alone.
 */
internal val LocalThreadTaskTitlesByNumber = compositionLocalOf<Map<Int, String>> { emptyMap() }

/**
 * Live task context and write seam for one-tap hand-back answers on a task hand-off card
 * (web `TaskHandoffCardActions`, `slock#19242`, gated by `task_handback_answers_v0`).
 */
@Stable
internal data class ThreadTaskHandbackHost(
    val enabled: Boolean = false,
    val task: TaskSummary? = null,
    val resolveTask: ((taskNumber: Int) -> TaskSummary?)? = null,
    val canWriteChannel: Boolean = true,
    val onAssignBack: (
        suspend (
            task: TaskSummary,
            giver: TaskAssignmentNoticeParty,
            giverDisplayName: String,
            expectedRevision: Long,
            reason: String?,
            answerIndex: Int?,
        ) -> ScreenError?
    )? = null,
    val onAssignBackFailed: ((title: String, error: ScreenError) -> Unit)? = null,
    val onAssignLinkedTaskWithAnswers: (
        (
            taskId: String,
            assignee: build.raft.app.model.MemberProfile,
            reason: String?,
            answers: List<String>,
        ) -> Unit
    )? = null,
)

internal val LocalThreadTaskHandbackHost = compositionLocalOf { ThreadTaskHandbackHost() }

/** The hand-off a system line's projected metadata carries (web `readTaskHandoffNotice`); null for any other line. */
internal fun RaftThreadMessageItem.taskHandoffNotice(): TaskAssignmentNotice? =
    if (isSystemMessage()) taskAssignmentNoticeOf(metadata).asTaskHandoff() else null

/** Web `taskHandoffTimeline` over a conversation's lines, oldest first. */
internal fun threadTaskHandoffTimeline(
    messages: List<RaftThreadMessageItem>,
    hasNewer: Boolean = false,
): Map<String, TaskHandoffTimeline> =
    taskHandoffTimeline(
        messages.mapNotNull { message ->
            if (!message.isSystemMessage()) return@mapNotNull null
            val notice = taskAssignmentNoticeOf(message.metadata) ?: return@mapNotNull null
            TaskAssignmentTimelineLine(message.id, notice)
        },
        hasNewer = hasNewer,
    )

/**
 * How a hand-off's reason draws its refs, @mentions and links: the same handlers as a message body
 * in the conversation list (web `TaskHandoffCard` `reasonMarkdown`, botiverse/slock #15339).
 * Without it (a share image, a thread's origin) the reason stays plain text, as on the web.
 */
internal data class ThreadTaskHandoffReasonMarkdown(
    val highlightedMentions: Set<String>,
    val isTagValid: (ThreadMarkdownTag) -> Boolean,
    val resolveTagLabel: ((ThreadMarkdownTag) -> String)?,
    val onOpenTag: (ThreadMarkdownTag, String) -> Unit,
    val onOpenUrl: (String) -> Unit,
)

/** Who a party of an assignment line is, as the timeline shows people (web `useTaskPartyIdentity`). */
private data class TaskHandoffPartyIdentity(
    val name: String,
    val memberKind: MemberKind,
    val avatarResolver: RaftMemberAvatarResolver,
    val jointActor: ResolvedActor?,
)

@Composable
private fun rememberTaskHandoffPartyIdentity(
    party: TaskAssignmentNoticeParty,
    memberAvatarResolver: RaftMemberAvatarResolver,
): TaskHandoffPartyIdentity {
    val serverId = LocalThreadViewerServerId.current
    val resolvedAvatarResolver =
        if (memberAvatarResolver === EmptyRaftMemberAvatarResolver) {
            rememberRaftMemberAvatarResolver(serverId)
        } else {
            memberAvatarResolver
        }
    val memberKind = if (party.type == TaskAssignmentPartyType.Agent) MemberKind.Agent else MemberKind.Human
    val jointSurface = resolvedAvatarResolver.jointSurface || LocalRaftJointActorSurface.current
    val jointActor =
        rememberRaftJointActor(
            memberAvatarResolver = resolvedAvatarResolver,
            kind = memberKind,
            memberId = party.id,
            enabled = jointSurface,
        )
    val names = LocalThreadActionCardNames.current
    val entityKind =
        if (party.type == TaskAssignmentPartyType.Agent) {
            ThreadActionCardEntityKind.Agent
        } else {
            ThreadActionCardEntityKind.Human
        }
    // Display name first (local roster, then joint actor on a joint surface, then the line's own
    // names; never prefixed with @).
    val name =
        names.name(entityKind, party.id)?.takeIf { it.isNotBlank() }
            ?: jointActor?.displayName?.takeIf { it.isNotBlank() }
            ?: jointActor?.name?.takeIf { it.isNotBlank() }
            ?: party.displayName?.takeIf { it.isNotBlank() }
            ?: party.name?.takeIf { it.isNotBlank() }
            ?: ""
    return TaskHandoffPartyIdentity(
        name = name,
        memberKind = memberKind,
        avatarResolver = resolvedAvatarResolver,
        jointActor = jointActor,
    )
}

/**
 * A system line that is a hand-off to someone else, drawn as its actor's message row with the
 * hand-off card as its body (web `MessageItem` `TaskHandoffMessageRow`, #15631); returns false
 * for any other line (claims, unassigns, status lines) so the caller draws the one-line notice.
 */
@Composable
internal fun ThreadTaskHandoffRow(
    message: RaftThreadMessageItem,
    timeline: List<RaftThreadMessageItem>,
    reasonMarkdown: ThreadTaskHandoffReasonMarkdown? = null,
    handoffTimeline: TaskHandoffTimeline? = null,
    messageBodyTextStyle: TextStyle = RaftTheme.typography.body,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    memberModelLabelResolver: RaftMemberModelLabelResolver = EmptyRaftMemberModelLabelResolver,
    onOpenMember: ((MemberDetailIdentity) -> Unit)? = null,
    onMentionAuthor: ((ThreadMentionTarget) -> Unit)? = null,
    diagnosticsLogger: (String) -> Unit = {},
): Boolean {
    val notice = remember(message.metadata, message.messageType) { message.taskHandoffNotice() } ?: return false
    val resolvedTimeline =
        handoffTimeline
            ?: remember(timeline, message.id) { threadTaskHandoffTimeline(timeline)[message.id] }
    val taskTitle = LocalThreadTaskTitlesByNumber.current[notice.taskNumber]?.trim()?.takeIf { it.isNotEmpty() } ?: notice.title
    val serverId = LocalThreadViewerServerId.current
    val shareCaptureActive = LocalThreadShareCaptureActive.current
    val actor = rememberTaskHandoffPartyIdentity(notice.actor, memberAvatarResolver)
    val resolvedAvatar = rememberRaftMemberAvatarWireValue(actor.avatarResolver, notice.actor.id)
    val jointSurface = actor.avatarResolver.jointSurface || LocalRaftJointActorSurface.current
    val explicitAvatar =
        resolvedAvatar?.appAvatarWireValueOrNull()
            ?: actor.jointActor?.renderedAvatarWireValue()
    val avatarPending =
        explicitAvatar == null &&
            rememberRaftMemberAvatarPending(
                memberAvatarResolver = actor.avatarResolver,
                kind = actor.memberKind,
                memberId = notice.actor.id,
                jointSurface = jointSurface,
            )
    val avatarWireValue =
        if (avatarPending) {
            null
        } else {
            raftMemberAvatarWireValue(
                identity = RaftMemberAvatarIdentity(actor.memberKind, notice.actor.id, serverId),
                resolvedAvatarWireValue = resolvedAvatar,
                jointActorAvatarWireValue = actor.jointActor?.explicitAvatarWireValue(),
            )
        }
    val actorFacts = rememberRaftMemberAuthorFacts(memberModelLabelResolver, notice.actor.id)
    val actorOriginServers = actorFacts?.originServers.orEmpty()
    val actorAgentStatus =
        if (actor.memberKind == MemberKind.Agent) {
            rememberRaftAgentStatusIndicatorState(agentStatusResolver, notice.actor.id)
        } else {
            null
        }
    val actorProfileIdentity =
        remember(notice.actor.id, actor.memberKind, actor.jointActor?.homeServerId) {
            memberDetailIdentity(
                memberId = notice.actor.id,
                kind = actor.memberKind,
                sourceServerId = actor.jointActor?.homeServerId,
            )
        }
    val actorMentionTarget =
        remember(message.id, notice.actor, actor.name) {
            notice.actor.taskHandoffMentionTarget(displayName = actor.name, sourceMessageId = message.id)
        }
    val mentionHandleResolver = LocalThreadMentionHandleResolver.current
    val actorMentionHandle = actorMentionTarget?.let(mentionHandleResolver)
    val memberPreviewCardSource = LocalRaftMemberPreviewCardSource.current
    val actorPreviewCard: (@Composable ColumnScope.(RaftPreviewCardState) -> Unit)? =
        if (memberPreviewCardSource != null && actorProfileIdentity != null && !shareCaptureActive) {
            { previewState ->
                RaftMemberPreviewCardContent(
                    source = memberPreviewCardSource,
                    identity = actorProfileIdentity,
                    fallbackHandle = notice.actor.name,
                    onDismiss = previewState::dismiss,
                )
            }
        } else {
            null
        }
    val openActorProfile: (() -> Unit)? =
        if (onOpenMember != null && !shareCaptureActive && actorProfileIdentity != null) {
            { onOpenMember.invoke(actorProfileIdentity) }
        } else {
            null
        }
    val mentionActor: (() -> Unit)? =
        if (onMentionAuthor != null && !shareCaptureActive && actorMentionTarget != null) {
            { onMentionAuthor.invoke(actorMentionTarget) }
        } else {
            null
        }
    val avatarInteraction =
        if (shareCaptureActive) {
            ThreadAvatarInteraction.None
        } else {
            ThreadAvatarInteraction.Author(
                onOpenProfile = openActorProfile,
                onMention = mentionActor,
            )
        }
    val senderNameInteraction =
        if (shareCaptureActive) {
            ThreadSenderNameInteraction.None
        } else {
            ThreadSenderNameInteraction.Author(
                mentionHandle = actorMentionHandle,
                onMention = mentionActor,
                onOpenProfile = openActorProfile,
            )
        }
    // Message row chrome mirrors ThreadMessageCard: a turn's first row (never grouped under
    // adjacent messages), 35dp avatar gutter, actor display name and timestamp in the header.
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(RaftColor.Canvas)
                .padding(top = if (shareCaptureActive) 0.dp else ThreadMessageTimelineTurn)
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = RaftAppSpacing.Sm, vertical = ThreadMessageTimelineRowInset)
                .testTag(TaskHandoffMessageTag),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.testTag(TaskHandoffActorAvatarTag)) {
                ThreadMessageAvatarSlot(
                    interactionIdentity = "task-handoff:${message.id}:${notice.actor.id}",
                    showAvatar = true,
                    showTimestamp = false,
                    compactTimestampGutter = false,
                    timestampLabel = "",
                    timestampAlignment = Alignment.TopStart,
                    timestampTextAlign = TextAlign.Start,
                    avatarLabel = actor.name,
                    avatarKind = raftAvatarKind(actor.memberKind),
                    avatarWireValue = avatarWireValue,
                    avatarPending = avatarPending,
                    cacheSubject = raftMemberAvatarCacheSubject(actor.memberKind, notice.actor.id),
                    status = actorAgentStatus,
                    originServers = actorOriginServers,
                    interaction = avatarInteraction,
                    previewCard = actorPreviewCard,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ThreadMessageHeaderBodyGap),
            ) {
                ThreadMessageHeaderRow(
                    alignEnd = false,
                    modifier = Modifier.fillMaxWidth(),
                    time = { timeModifier ->
                        ThreadMessageTimestampLabel(
                            timestampLabel = message.timestampLabel,
                            modifier = timeModifier,
                        )
                    },
                ) { inCluster, nameText ->
                    ThreadMessageSenderName(
                        messageId = message.id,
                        displayName = actor.name,
                        inCluster = inCluster,
                        nameText = nameText,
                        interaction = senderNameInteraction,
                        diagnosticsLogger = diagnosticsLogger,
                        testTag = TaskHandoffActorNameTag,
                    )
                }
                ThreadTaskHandoffCard(
                    notice = notice,
                    hasTimeline = resolvedTimeline != null,
                    previous = resolvedTimeline?.previous,
                    back = resolvedTimeline?.back ?: false,
                    latest = resolvedTimeline?.latest == true,
                    returned = resolvedTimeline?.returned,
                    taskTitle = taskTitle,
                    timestampLabel = message.timestampLabel,
                    messageBodyTextStyle = messageBodyTextStyle,
                    reasonMarkdown = reasonMarkdown,
                    inlineContentScope = "task-handoff-${message.id}",
                    memberAvatarResolver = actor.avatarResolver,
                    onOpenMember = onOpenMember,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }
    return true
}

/**
 * Full selectable text shown in the Select Text sheet for a task hand-off card (title without
 * inline chip-gap placeholders, `#N` task line, and optional reason separated by a blank line).
 */
internal fun taskHandoffSelectableText(
    title: String,
    taskLine: String,
    reason: String?,
): String =
    buildList {
        title.trim().takeIf { it.isNotEmpty() }?.let(::add)
        taskLine.trim().takeIf { it.isNotEmpty() }?.let(::add)
        reason?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (isNotEmpty()) add("")
            add(it)
        }
    }.joinToString("\n")

@Composable
internal fun ThreadTaskHandoffCard(
    notice: TaskAssignmentNotice,
    hasTimeline: Boolean,
    previous: TaskAssignmentNoticeParty?,
    back: Boolean,
    latest: Boolean = false,
    returned: TaskHandoffReturned? = null,
    taskTitle: String? = null,
    timestampLabel: String = "",
    modifier: Modifier = Modifier,
    messageBodyTextStyle: TextStyle = RaftTheme.typography.body,
    reasonMarkdown: ThreadTaskHandoffReasonMarkdown? = null,
    inlineContentScope: String? = null,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    onOpenMember: ((MemberDetailIdentity) -> Unit)? = null,
) {
    val assignee = notice.assignee ?: return
    val shareCaptureActive = LocalThreadShareCaptureActive.current
    val pointerSelectable = raftPlatformMessageTextPointerSelectable()
    val viewerUserId = LocalThreadActionCardSpecHost.current.viewerUserId?.trim()?.takeIf { it.isNotEmpty() }
    val heldBy = if (hasTimeline) previous else notice.previousAssignee
    // Someone else's task was moved: whoever held it was not the one moving it.
    val reassignedBySomeoneElse = heldBy != null && !heldBy.sameParty(notice.actor)
    val actor = rememberTaskHandoffPartyIdentity(notice.actor, memberAvatarResolver)
    val from = if (reassignedBySomeoneElse) rememberTaskHandoffPartyIdentity(heldBy, memberAvatarResolver) else null
    val to = rememberTaskHandoffPartyIdentity(assignee, memberAvatarResolver)
    val label =
        when {
            reassignedBySomeoneElse ->
                stringResource(Res.string.task_handoff_reassigned_label, actor.name, notice.taskNumber, from?.name.orEmpty(), to.name)
            back -> stringResource(Res.string.task_handoff_back_label, actor.name, notice.taskNumber, to.name)
            else -> stringResource(Res.string.task_handoff_label, actor.name, notice.taskNumber, to.name)
        }
    val assigneeIsViewer =
        assignee.type == TaskAssignmentPartyType.User && viewerUserId != null && assignee.id == viewerUserId
    val assigneeToken = if (assigneeIsViewer && to.name.isNotEmpty()) TaskHandoffAssigneeToken else to.name
    val cleanFromName = from?.name.orEmpty().replace(TaskHandoffAssigneeToken, "")
    val titleTemplate =
        when {
            reassignedBySomeoneElse ->
                stringResource(Res.string.task_handoff_reassigned_from_to, cleanFromName, assigneeToken)
            back -> stringResource(Res.string.task_handoff_assigned_back_to, assigneeToken)
            else -> stringResource(Res.string.task_handoff_assigned_to, assigneeToken)
        }
    val titleAnnotated =
        remember(titleTemplate, to.name, assigneeIsViewer) {
            taskHandoffTitleAnnotatedString(
                template = titleTemplate,
                assigneeName = to.name,
                highlightAssigneeAsYou = assigneeIsViewer,
            )
        }
    val cleanTaskTitle = taskTitle?.trim()?.takeIf { it.isNotEmpty() }
    val taskLine =
        if (cleanTaskTitle != null) {
            stringResource(Res.string.task_handoff_task, notice.taskNumber, cleanTaskTitle)
        } else {
            stringResource(Res.string.task_handoff_task_number, notice.taskNumber)
        }
    val reason = notice.reason?.takeIf { it.isNotBlank() }
    val handbackHost = LocalThreadTaskHandbackHost.current
    val handbackOn = handbackHost.enabled && !shareCaptureActive
    val drawnAnswers = remember(notice.answers) { drawnTaskHandoffAnswers(notice.answers) }
    val handbackTask =
        handbackHost.task?.takeIf { it.taskNumber == notice.taskNumber }
            ?: handbackHost.resolveTask?.invoke(notice.taskNumber)?.takeIf { it.taskNumber == notice.taskNumber }
    val handbackAssignee = handbackTask?.assignee
    val stillHolds =
        handbackOn &&
            returned == null &&
            latest &&
            handbackTask != null &&
            handbackAssignee != null &&
            handbackAssignee.kind == to.memberKind &&
            handbackAssignee.id.value == assignee.id &&
            handbackTask.status != TaskStatus.Done &&
            handbackTask.status != TaskStatus.Closed
    val handbackRevision = handbackTask?.revision
    val canHolderAct =
        stillHolds &&
            assigneeIsViewer &&
            handbackHost.canWriteChannel &&
            handbackTask?.readOnlyReason == null &&
            handbackRevision != null &&
            handbackHost.onAssignBack != null
    val showWaiting =
        stillHolds &&
            !assigneeIsViewer &&
            drawnAnswers.isNotEmpty()
    val showReturned = handbackOn && returned != null
    val hasBodyBelowHeader = reason != null || showReturned || showWaiting
    val titlePlain = remember(titleAnnotated) { titleAnnotated.raftTextWithoutInlineGaps() }
    val selectableText =
        remember(titlePlain, taskLine, reason) {
            taskHandoffSelectableText(title = titlePlain, taskLine = taskLine, reason = reason)
        }
    val touchSelectTextEnabled = !shareCaptureActive && !pointerSelectable && selectableText.isNotEmpty()
    val haptics = rememberRaftHaptics()
    val selectTextSheetOpenState = remember(inlineContentScope, notice.taskNumber, notice.reason) { mutableStateOf(false) }
    var selectTextSheetOpen by selectTextSheetOpenState
    val openSelectText =
        remember(haptics, selectTextSheetOpenState) {
            {
                haptics.longPress()
                selectTextSheetOpenState.value = true
            }
        }
    val selectTextActionLabel = stringResource(Res.string.thread_action_select_text)
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val shape = RoundedCornerShape(RaftRadius.Container)
    val cardContent: @Composable () -> Unit = {
        // Without body content the card is its header alone, spaced as a folded card's is (pb-3 = 12dp).
        val headerBottomPadding = if (hasBodyBelowHeader) 8.dp else 12.dp
        if (showWaiting) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = headerBottomPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TaskHandoffTitle(
                        text = titleAnnotated,
                        style = typography.subhead.copy(fontWeight = FontWeight.Bold, localeList = RaftUserContentLocaleList),
                    )
                    RaftText(
                        text = taskLine,
                        modifier = Modifier.fillMaxWidth().testTag(TaskHandoffCardTaskTag),
                        style =
                            typography.monoMeta.copy(
                                fontWeight = FontWeight.Normal,
                                fontFeatureSettings = "tnum",
                                localeList = RaftUserContentLocaleList,
                            ),
                        color = colors.foregroundHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.padding(top = 2.dp).testTag(TaskHandbackWaitingStatusTag),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftStatusDot(size = RaftStatusSize.Md, color = RaftUiPalette.inactive)
                    RaftText(
                        text = stringResource(Res.string.thread_action_card_status_waiting),
                        style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foregroundMuted,
                        maxLines = 1,
                    )
                }
            }
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 12.dp,
                            top = 12.dp,
                            end = 12.dp,
                            bottom = headerBottomPadding,
                        ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TaskHandoffTitle(
                    text = titleAnnotated,
                    style = typography.subhead.copy(fontWeight = FontWeight.Bold, localeList = RaftUserContentLocaleList),
                )
                RaftText(
                    text = taskLine,
                    modifier = Modifier.fillMaxWidth().testTag(TaskHandoffCardTaskTag),
                    style =
                        typography.monoMeta.copy(
                            fontWeight = FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                            localeList = RaftUserContentLocaleList,
                        ),
                    color = colors.foregroundHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (hasBodyBelowHeader) {
            val reasonStyle = messageBodyTextStyle.copy(localeList = RaftUserContentLocaleList, color = colors.foreground)
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (reason != null) {
                    if (reasonMarkdown == null) {
                        RaftText(
                            text = reason,
                            modifier = Modifier.testTag(TaskHandoffCardReasonTag),
                            style = reasonStyle,
                            color = colors.foreground,
                        )
                    } else {
                        // Refs (#channel, task and thread refs), @mentions and links tap through like a message body's.
                        RaftMarkdownBody(
                            body = reason,
                            modifier = Modifier.fillMaxWidth().testTag(TaskHandoffCardReasonTag),
                            textStyle = reasonStyle,
                            highlightedMentions = reasonMarkdown.highlightedMentions,
                            isTagValid = reasonMarkdown.isTagValid,
                            resolveTagLabel = reasonMarkdown.resolveTagLabel,
                            onOpenTagAction = reasonMarkdown.onOpenTag,
                            onOpenUrl = reasonMarkdown.onOpenUrl,
                            inlineContentScope = inlineContentScope,
                        )
                    }
                }
                if (showReturned && returned != null) {
                    val matchedAnswer = returned.reason?.takeIf { it in drawnAnswers }
                    val completionText =
                        when {
                            matchedAnswer != null && assigneeIsViewer ->
                                stringResource(Res.string.task_handback_answered_you, matchedAnswer)
                            matchedAnswer != null ->
                                stringResource(Res.string.task_handback_answered, to.name, matchedAnswer)
                            assigneeIsViewer ->
                                stringResource(Res.string.task_handback_returned_you)
                            else ->
                                stringResource(Res.string.task_handback_returned, to.name)
                        }
                    RaftMessageActionCardHeaderDescription(
                        text = completionText,
                        check = true,
                        modifier = Modifier.fillMaxWidth().testTag(TaskHandbackCompletionTag),
                    )
                }
                if (showWaiting) {
                    val holderProfileIdentity =
                        remember(assignee.id, to.memberKind, to.jointActor?.homeServerId) {
                            memberDetailIdentity(
                                memberId = assignee.id,
                                kind = to.memberKind,
                                sourceServerId = to.jointActor?.homeServerId,
                            )
                        }
                    val openHolderProfile: (() -> Unit)? =
                        if (onOpenMember != null && !shareCaptureActive && holderProfileIdentity != null) {
                            { onOpenMember.invoke(holderProfileIdentity) }
                        } else {
                            null
                        }
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag(TaskHandbackWaitingTag),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RaftText(
                            text = stringResource(Res.string.task_handback_answers_list, drawnAnswers.joinToString(" · ")),
                            modifier = Modifier.fillMaxWidth().testTag(TaskHandbackAnswersListTag),
                            style = reasonStyle,
                            color = colors.foreground,
                        )
                        RaftMessageActionCardWaitingOn(
                            text = actionCardWaitingOnLine(to.name, openHolderProfile),
                        )
                    }
                }
            }
        }
    }
    Column(
        modifier = modifier.fillMaxWidth().widthIn(max = RaftMessageActionCardDefaults.MaxWidth),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.layerCard, shape)
                    .border(RaftStroke.Hairline, colors.lineHairline, shape)
                    .threadLongPressToSelectText(
                        enabled = touchSelectTextEnabled,
                        onLongPress = openSelectText,
                    )
                    .semantics {
                        contentDescription = label
                        if (touchSelectTextEnabled) {
                            customActions =
                                listOf(
                                    CustomAccessibilityAction(selectTextActionLabel) {
                                        selectTextSheetOpen = true
                                        true
                                    },
                                )
                        }
                    }
                    .testTag(TaskHandoffCardTag),
        ) {
            if (pointerSelectable && !shareCaptureActive) {
                RaftCleanCopyClipboardScope {
                    SelectionContainer {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            cardContent()
                        }
                    }
                }
            } else {
                cardContent()
            }
        }
        if (canHolderAct && handbackTask != null && handbackRevision != null && handbackHost.onAssignBack != null) {
            TaskHandbackHolderActions(
                task = handbackTask,
                expectedRevision = handbackRevision,
                notice = notice,
                answers = drawnAnswers,
                giverName = actor.name,
                stateKey = inlineContentScope ?: "${handbackTask.id.value}:$handbackRevision",
                onAssignBack = handbackHost.onAssignBack,
                onAssignBackFailed = handbackHost.onAssignBackFailed,
            )
        }
    }
    if (selectTextSheetOpen && selectableText.isNotEmpty()) {
        val copyAction = rememberRaftCopyAction()
        val quoteIntoComposer = LocalThreadInPlaceTextSelectionHost.current?.quoteIntoComposer
        val formattedTime =
            if (timestampLabel.isNotBlank()) {
                currentRaftDateTimeContext(null)?.let { ctx ->
                    formatThreadCompactTimestampLabel(timestampLabel, ctx)
                }.orEmpty()
            } else {
                ""
            }
        ThreadMessageSelectTextSheet(
            markdown = selectableText,
            senderName = actor.name,
            timeLabel = formattedTime,
            textStyle = messageBodyTextStyle,
            onDismiss = { selectTextSheetOpen = false },
            onCopy = copyAction,
            onQuote =
                quoteIntoComposer?.let { quote ->
                    { quoteMarkdown ->
                        selectTextSheetOpen = false
                        quote(quoteMarkdown)
                    }
                },
            quoteMessageId = null,
        )
    }
}

private const val TaskHandoffAssigneeToken = "\uE001"

/**
 * Builds the card's title ("Assigned to xxchan", "Assigned back to xxchan", "Reassigned from Bob
 * to xxchan"): when [highlightAssigneeAsYou] is true, the assignee's name (at
 * [TaskHandoffAssigneeToken]) gets the yellow "you" sticker (`RaftRichTextChromeKind.SelfMention`,
 * web `MessageReferenceText variant="primary"`).
 */
internal fun taskHandoffTitleAnnotatedString(
    template: String,
    assigneeName: String,
    highlightAssigneeAsYou: Boolean,
): AnnotatedString {
    val tokenIndex = if (highlightAssigneeAsYou && assigneeName.isNotEmpty()) template.indexOf(TaskHandoffAssigneeToken) else -1
    if (tokenIndex < 0) return AnnotatedString(template)
    val boxStyle = raftMarkdownInlineBoxStyle(RaftRichTextChromeKind.SelfMention)
    val tagStyle = raftMarkdownTagSpanStyle(ThreadMarkdownTagKind.UserMention, highlighted = true)
    val fontSizeStyle = raftMarkdownRichTextTagFontSizeStyle(RaftRichTextChromeKind.SelfMention)
    return buildAnnotatedString {
        append(template.substring(0, tokenIndex))
        withRaftInlineChipGaps(boxStyle) {
            withRaftInlineBox(boxStyle) {
                withStyle(tagStyle) {
                    if (fontSizeStyle != null) {
                        withStyle(fontSizeStyle) { append(assigneeName) }
                    } else {
                        append(assigneeName)
                    }
                }
            }
        }
        append(template.substring(tokenIndex + TaskHandoffAssigneeToken.length))
    }
}

@Composable
private fun TaskHandoffTitle(
    text: AnnotatedString,
    style: TextStyle,
) {
    val decorations = remember(text, style.fontSize) { text.raftInlineDecorations(style.fontSize) }
    val inlineContent = remember(text) { raftInlineGapInlineContent(text.raftMarkdownInlineContentIds()) }
    var textLayout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    RaftText(
        text = text,
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics { heading() }
                .raftMarkdownReadableSemantics(text)
                .testTag(TaskHandoffCardTitleTag)
                .raftInlineDecorations(decorations) { textLayout },
        style = style,
        color = RaftTheme.colors.foreground,
        inlineContent = inlineContent,
        onTextLayout = { result ->
            if (!decorations.isEmpty) textLayout = result
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskHandbackHolderActions(
    task: TaskSummary,
    expectedRevision: Long,
    notice: TaskAssignmentNotice,
    answers: List<String>,
    giverName: String,
    stateKey: String,
    onAssignBack: suspend (TaskSummary, TaskAssignmentNoticeParty, String, Long, String?, Int?) -> ScreenError?,
    onAssignBackFailed: ((title: String, error: ScreenError) -> Unit)?,
) {
    var note by remember(stateKey) { mutableStateOf<String?>(null) }
    var busyKey by remember(stateKey) { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val failedTitle = stringResource(Res.string.task_handback_back_failed, giverName)
    val fallbackErrorToast = rememberRaftErrorToast()

    fun submitAssignBack(reason: String?, key: String, answerIndex: Int? = null) {
        if (busyKey != null) return
        busyKey = key
        coroutineScope.launch {
            try {
                val error =
                    onAssignBack(
                        task,
                        notice.actor,
                        giverName,
                        expectedRevision,
                        reason?.trim()?.takeIf { it.isNotEmpty() },
                        answerIndex,
                    )
                if (error != null) {
                    if (onAssignBackFailed != null) {
                        onAssignBackFailed(failedTitle, error)
                    } else {
                        val fallbackMessage =
                            error.serverMessage?.trim()?.takeIf { it.isNotEmpty() }?.let { "$failedTitle: $it" } ?: failedTitle
                        fallbackErrorToast(fallbackMessage, error.traceId, RaftToastIntent.Error)
                    }
                } else {
                    note = null
                }
            } finally {
                busyKey = null
            }
        }
    }

    if (note != null) {
        val noteLabel = stringResource(Res.string.task_handback_note_label, giverName)
        Column(
            modifier = Modifier.fillMaxWidth().testTag(TaskHandbackNoteTag),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RaftTextField(
                value = note.orEmpty(),
                onValueChange = { next -> note = next.replace('\n', ' ').take(TaskAssignReasonMaxLength) },
                placeholder = noteLabel,
                enabled = busyKey == null,
                size = RaftTextFieldSize.Md,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submitAssignBack(note, "note") }),
                modifier = Modifier.fillMaxWidth().testTag(TaskHandbackNoteInputTag),
            )
            RaftMessageActionCardActions {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = { if (busyKey == null) note = null },
                    enabled = busyKey == null,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag(TaskHandbackNoteCancelTag),
                )
                RaftButton(
                    text = stringResource(Res.string.task_handback_assign_back, giverName),
                    onClick = { submitAssignBack(note, "note") },
                    enabled = busyKey == null,
                    loading = busyKey == "note",
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag(TaskHandbackNoteConfirmTag),
                )
            }
        }
        return
    }

    val assignBackButton: @Composable () -> Unit = {
        RaftButton(
            text = stringResource(Res.string.task_handback_assign_back, giverName),
            onClick = { if (busyKey == null) note = "" },
            enabled = busyKey == null,
            variant = RaftButtonVariant.Ghost,
            size = RaftButtonSize.Md,
            leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.Pencil, size = 16.dp) },
            modifier = Modifier.testTag(TaskHandbackAssignBackTag),
        )
    }

    if (answers.isNotEmpty()) {
        val answersGroupLabel = stringResource(Res.string.task_handback_answers_label, giverName)
        Column(
            modifier = Modifier.fillMaxWidth().testTag(TaskHandbackAnswersTag),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = answersGroupLabel },
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                answers.forEachIndexed { index, answer ->
                    val key = "answer:$index"
                    RaftButton(
                        text = answer,
                        onClick = {
                            submitAssignBack(
                                reason = answer,
                                key = key,
                                answerIndex = taskHandoffAnswerIndexOrNull(notice.answers, answer),
                            )
                        },
                        enabled = busyKey == null || busyKey == key,
                        loading = busyKey == key,
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        wrapLabel = true,
                        trailingIcon = { RaftContentLucideIcon(RaftLucideIconName.Undo2, size = 16.dp) },
                        modifier = Modifier.testTag("$TaskHandbackAnswerButtonTag-$index"),
                    )
                }
            }
            assignBackButton()
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().testTag(TaskHandbackActionsTag),
            horizontalAlignment = Alignment.End,
        ) {
            assignBackButton()
        }
    }
}

internal const val TaskHandoffMessageTag = "task-handoff-message"
internal const val TaskHandoffActorAvatarTag = "task-handoff-actor-avatar"
internal const val TaskHandoffActorNameTag = "task-handoff-actor-name"
internal const val TaskHandoffCardTag = "task-handoff-card"
internal const val TaskHandoffCardTitleTag = "task-handoff-title"
internal const val TaskHandoffCardTaskTag = "task-handoff-task"
internal const val TaskHandoffCardReasonTag = "task-handoff-reason"
internal const val TaskHandbackAnswersTag = "task-handback-answers"
internal const val TaskHandbackAnswerButtonTag = "task-handback-answer"
internal const val TaskHandbackActionsTag = "task-handback-actions"
internal const val TaskHandbackAssignBackTag = "task-handback-assign-back"
internal const val TaskHandbackNoteTag = "task-handback-note"
internal const val TaskHandbackNoteInputTag = "task-handback-note-input"
internal const val TaskHandbackNoteCancelTag = "task-handback-note-cancel"
internal const val TaskHandbackNoteConfirmTag = "task-handback-note-confirm"
internal const val TaskHandbackWaitingStatusTag = "task-handback-waiting-status"
internal const val TaskHandbackWaitingTag = "task-handback-waiting"
internal const val TaskHandbackAnswersListTag = "task-handback-answers-list"
internal const val TaskHandbackCompletionTag = "task-handback-completion"
