package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import build.raft.app.components.rememberRaftTextareaEditorModifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import build.raft.app.data.ScreenError
import build.raft.app.data.TaskAmendPatch
import build.raft.app.data.TaskAmendResult
import build.raft.app.data.TaskDescriptionMaxLength
import build.raft.app.data.TaskTitleMaxLength
import build.raft.app.model.TaskSummary
import build.raft.app.resources.*
import build.raft.app.thread.icon
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftFieldError
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextarea
import kotlinx.coroutines.launch

/** Why an edit is not saved yet, shown under the fields (web `EditProblem`). */
internal sealed interface TaskHeadEditProblem {
    /** An empty title is refused here, before anything is sent. */
    data object TitleRequired : TaskHeadEditProblem

    /** Someone else changed the title or description since editing opened (or the server said 409): nothing was sent. */
    data object Stale : TaskHeadEditProblem

    /** Refused or failed: the server's sentence (or ours) and the request's trace ID. */
    data class Failed(val error: ScreenError) : TaskHeadEditProblem
}

/**
 * Editing a task's title and description in its head (artin 2026-12-11: one pencil, one editor;
 * web `TaskHeadFieldEditor`, slock #14114, edits them one at a time): the title's field above the
 * description's, one Cancel and one Save. Save sends only what changed, both in one PATCH when
 * both did ([TaskAmendPatch.TitleAndDescription]). The drafts never go away on a failed save: a
 * refused, stale or failed write leaves what was typed with the reason under it.
 *
 * A field is ours to write only when its draft differs from the text it had when the editor
 * opened (and from what the task says now): a field the reader never touched is never sent, even
 * after someone else changed it. Someone else's edit is caught by the fields themselves, not the
 * revision (status and assignee changes move it too): each field's text when editing opened is
 * also its base, and a save that finds a changed field's text on the task no longer its base says
 * so and sends nothing; saving again replaces their text. The revision still goes along, so a race not yet seen comes back as a 409
 * and the same warning, and the retry goes against the revision the server reported.
 */
@Stable
internal class TaskHeadEditState {
    /** The task the open edit is of; null while the editor is closed. */
    var taskId by mutableStateOf<build.raft.app.model.TaskId?>(null)
        private set

    /** The editor is open. */
    val isOpen: Boolean
        get() = taskId != null

    var titleDraft by mutableStateOf("")
        private set
    var descriptionDraft by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<TaskHeadEditProblem?>(null)
        private set

    /** Each field's text when the editor opened: a draft still equal to it is not the reader's edit. */
    private var openedTitle: String = ""
    private var openedDescription: String = ""

    /** Each field's text this edit is against; null after a 409 (the next save takes the task's text then). */
    private var titleBase: String? = null
    private var descriptionBase: String? = null
    private var retryRevision: Long? = null

    /** Opens the editor on [task]'s current title and description (an empty field when it has none). */
    fun open(task: TaskSummary) {
        if (busy) return
        taskId = task.id
        titleDraft = task.title
        descriptionDraft = task.description.orEmpty()
        openedTitle = task.titleValue()
        openedDescription = task.descriptionValue()
        titleBase = openedTitle
        descriptionBase = openedDescription
        retryRevision = null
        problem = null
    }

    fun onTitleChange(value: String) {
        titleDraft = value
        if (problem == TaskHeadEditProblem.TitleRequired) problem = null
    }

    fun onDescriptionChange(value: String) {
        descriptionDraft = value
    }

    /** Back / Cancel: the text goes back as it was. Not while a write is on its way. */
    fun cancel() {
        if (busy) return
        close()
    }

    /** Saves the drafts against [task] as it is now (web `save`), writing through [send]. */
    suspend fun save(task: TaskSummary, send: suspend (TaskAmendPatch, Long?) -> TaskAmendResult) {
        if (!isOpen || busy || task.id != taskId) return
        val title = titleDraft.trim()
        val description = descriptionDraft.trim()
        if (title.isEmpty()) {
            problem = TaskHeadEditProblem.TitleRequired
            return
        }
        val currentTitle = task.titleValue()
        val currentDescription = task.descriptionValue()
        val titleFrom = titleBase ?: currentTitle
        val descriptionFrom = descriptionBase ?: currentDescription
        // Nothing of ours to write in a field left as it opened, or already what the task says. Not
        // against the base: after a stale warning or a 409 the base is the task's newer text, and an
        // untouched draft would then look changed and write the old text back over theirs.
        val titleChanged = title != openedTitle && title != currentTitle
        val descriptionChanged = description != openedDescription && description != currentDescription
        if (!titleChanged && !descriptionChanged) {
            close()
            return
        }
        if ((titleChanged && currentTitle != titleFrom) || (descriptionChanged && currentDescription != descriptionFrom)) {
            // Someone else changed what we are about to write since the edit opened: say so; the next save is against theirs.
            titleBase = currentTitle
            descriptionBase = currentDescription
            problem = TaskHeadEditProblem.Stale
            return
        }
        titleBase = currentTitle
        descriptionBase = currentDescription
        val patch =
            when {
                titleChanged && descriptionChanged -> TaskAmendPatch.TitleAndDescription(title, description)
                titleChanged -> TaskAmendPatch.Title(title)
                else -> TaskAmendPatch.Description(description)
            }
        val retry = retryRevision
        val taskRevision = task.revision
        val expectedRevision = if (retry != null && (taskRevision == null || retry > taskRevision)) retry else taskRevision
        busy = true
        problem = null
        val result =
            try {
                send(patch, expectedRevision)
            } finally {
                busy = false
            }
        when (result) {
            is TaskAmendResult.Saved -> close()
            is TaskAmendResult.Stale -> {
                retryRevision = result.currentRevision
                titleBase = null
                descriptionBase = null
                problem = TaskHeadEditProblem.Stale
            }
            is TaskAmendResult.Failed -> problem = TaskHeadEditProblem.Failed(result.error)
        }
    }

    private fun close() {
        taskId = null
        problem = null
        titleBase = null
        descriptionBase = null
        retryRevision = null
    }
}

/**
 * What a task head needs to edit its task's text: the edit (kept by the page, [TaskHeadScrollState.edit],
 * so it outlives the head's row leaving the list), the task as it is now and the write.
 */
@Stable
internal class TaskHeadEditing(
    val state: TaskHeadEditState,
    val task: TaskSummary,
    val send: suspend (TaskAmendPatch, Long?) -> TaskAmendResult,
    /** False on a summary row whose description was not sent: no pencil until it is loaded. */
    val descriptionEditable: Boolean = task.descriptionLoaded,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is TaskHeadEditing &&
                state === other.state &&
                task == other.task &&
                descriptionEditable == other.descriptionEditable &&
                send == other.send)

    override fun hashCode(): Int {
        var result = state.hashCode()
        result = 31 * result + task.hashCode()
        result = 31 * result + descriptionEditable.hashCode()
        result = 31 * result + send.hashCode()
        return result
    }
}

/** The title as the task has it now, trimmed (web `fieldValueOf`). */
private fun TaskSummary.titleValue(): String = title.trim()

/** The description as the task has it now, trimmed (none: empty). */
private fun TaskSummary.descriptionValue(): String = description.orEmpty().trim()

/**
 * Who may edit the title and description (web TaskModalHead `canEdit`): the shared amend rule, for
 * a reader who may write the task's channel ([canWriteChannel], [build.raft.app.data.canWriteTasksInChannel]);
 * the server answers a refusal with its sentence. Never a legacy card, never a read-only
 * (historical joint) task.
 */
internal fun TaskSummary.canAmendText(canWriteChannel: Boolean = true): Boolean = canWriteChannel && !isLegacy && readOnlyReason == null

/**
 * Whether the head offers its pencil (artin 2026-12-11: one pencil beside the title, opening the
 * title and description together): to a reader who may edit ([canEdit]), once the description is
 * loaded ([descriptionLoaded]: a summary row has no text to start from, and a save from nothing
 * could wipe what is stored), and not while the editor is open ([editorOpen]).
 */
internal fun taskHeadEditOffered(canEdit: Boolean, descriptionLoaded: Boolean, editorOpen: Boolean): Boolean =
    canEdit && descriptionLoaded && !editorOpen

internal const val TaskHeadEditTestTag = "task-head-edit"
internal const val TaskHeadEditorTestTag = "task-head-editor"
internal const val TaskHeadTitleInputTestTag = "task-head-title-input"
internal const val TaskHeadDescriptionInputTestTag = "task-head-description-input"
internal const val TaskHeadEditSaveTestTag = "task-head-edit-save"
internal const val TaskHeadEditCancelTestTag = "task-head-edit-cancel"

/**
 * The pencil beside the title (web `TaskHeadEditButton`; always shown by touch): named [label],
 * its tooltip and its screen readers' label.
 */
@Composable
internal fun TaskHeadEditButton(
    label: String,
    testTag: String,
    onClick: () -> Unit,
) {
    RaftIconButton(
        onClick = onClick,
        tooltip = label,
        variant = RaftButtonVariant.Ghost,
        size = RaftIconButtonSize.Sm,
        modifier = Modifier.testTag(testTag),
        icon = { RaftGlyphIcon(RaftGlyph.Pencil) },
    )
}

/**
 * Shared `chevrons-up` icon button used in both the reply-thread pull-down (sender line) and the
 * task pull-down (title row) to close the pull-down and jump/scroll back to the top
 * (raft-design #1496). Matches [TaskHeadEditButton]'s Ghost `Sm` styling and widened 44dp touch
 * target.
 */
@Composable
internal fun PullDownBackToTopButton(
    label: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RaftIconButton(
        onClick = onClick,
        tooltip = label,
        variant = RaftButtonVariant.Ghost,
        size = RaftIconButtonSize.Sm,
        modifier = modifier.testTag(testTag),
        icon = { RaftContentLucideIcon(RaftLucideIconName.ChevronsUp, size = 16.dp) },
    )
}

/**
 * The open editor in place of the title and the description (artin 2026-12-11; web
 * `TaskHeadFieldEditor`): the title's field, the description's textarea under it (its placeholder
 * when the task has none), one Cancel and one Save. The title takes focus with the caret at the
 * end. The title's keyboard Done moves to the description; there is no Shift+Enter or Esc by
 * touch, so Cancel and Save sit under the fields and Back cancels. A refusal shows under them with
 * its trace ID; the drafts stay.
 */
@Composable
internal fun TaskHeadFieldEditor(editing: TaskHeadEditing) {
    val state = editing.state
    val taskId = state.taskId ?: return
    val scope = rememberCoroutineScope()
    val save: () -> Unit = { scope.launch { state.save(editing.task, editing.send) } }
    RaftBackHandler(enabled = true, label = "task_head_edit") { state.cancel() }
    val titleFocus = remember(taskId) { FocusRequester() }
    val descriptionFocus = remember(taskId) { FocusRequester() }
    var title by remember(taskId) {
        mutableStateOf(TextFieldValue(state.titleDraft, selection = TextRange(state.titleDraft.length)))
    }
    var description by remember(taskId) {
        mutableStateOf(TextFieldValue(state.descriptionDraft, selection = TextRange(state.descriptionDraft.length)))
    }
    LaunchedEffect(taskId) { runCatching { titleFocus.requestFocus() } }
    val problem = state.problem
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp).testTag(TaskHeadEditorTestTag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val titleLabel = stringResource(Res.string.task_amend_title_label)
        RaftTextField(
            value = title,
            onValueChange = { next ->
                if (next.text.length <= TaskTitleMaxLength) {
                    title = next
                    state.onTitleChange(next.text)
                }
            },
            modifier = Modifier.fillMaxWidth().focusRequester(titleFocus).testTag(TaskHeadTitleInputTestTag).semantics { contentDescription = titleLabel },
            readOnly = state.busy,
            invalid = problem == TaskHeadEditProblem.TitleRequired,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { runCatching { descriptionFocus.requestFocus() } }),
        )
        if (problem == TaskHeadEditProblem.TitleRequired) RaftFieldError(stringResource(Res.string.task_amend_title_required))
        val descriptionLabel = stringResource(Res.string.task_amend_description_label)
        RaftTextarea(
            value = description,
            onValueChange = { next ->
                if (next.text.length <= TaskDescriptionMaxLength) {
                    description = next
                    state.onDescriptionChange(next.text)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            inputModifier =
                rememberRaftTextareaEditorModifier(focusRequester = descriptionFocus)
                    .testTag(TaskHeadDescriptionInputTestTag)
                    .semantics { contentDescription = descriptionLabel },
            placeholder = stringResource(Res.string.task_amend_description_placeholder),
            readOnly = state.busy,
            maxHeight = 240.dp,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        when (problem) {
            TaskHeadEditProblem.TitleRequired, null -> Unit
            TaskHeadEditProblem.Stale ->
                RaftBanner(description = stringResource(Res.string.task_amend_stale), status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
            is TaskHeadEditProblem.Failed ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftBanner(
                        description = problem.error.serverMessage ?: stringResource(Res.string.task_amend_failed),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                    )
                    RaftTraceIdNote(problem.error.traceId)
                }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = { state.cancel() },
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Md,
                enabled = !state.busy,
                modifier = Modifier.testTag(TaskHeadEditCancelTestTag),
            )
            RaftButton(
                text = stringResource(Res.string.common_save),
                onClick = save,
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Md,
                loading = state.busy,
                modifier = Modifier.testTag(TaskHeadEditSaveTestTag),
            )
        }
    }
}

/**
 * Who may delete a task (web `useCanDeleteTask`, the server's DELETE /tasks/:id rule): the person
 * who created it, or someone holding `deleteAnyTask` (a server owner or admin, slock
 * `serverPermissions.ts`), in a channel they may write ([canWriteChannel]). Never a read-only
 * (historical joint) task. The server still decides: a
 * refusal comes back in its words.
 */
internal fun TaskSummary.canBeDeletedBy(viewerUserId: String?, serverRole: String?, canWriteChannel: Boolean = true): Boolean {
    // Web useCanDeleteTask: only where the reader may write the task's channel.
    if (readOnlyReason != null || !canWriteChannel) return false
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() }
    val taskCreator = creator
    val isCreator = viewer != null && taskCreator?.kind == build.raft.app.model.MemberKind.Human && taskCreator.id.value == viewer
    return isCreator || serverRole == "owner" || serverRole == "admin"
}

internal const val TaskDeleteConfirmTestTag = "task-delete-confirm"
internal const val TaskDeleteConfirmActionTestTag = "task-delete-confirm-action"
internal const val TaskDeleteConfirmErrorTestTag = "task-delete-confirm-error"

/**
 * Delete task's confirmation (web `TaskDeleteConfirmDialog`, slock #14115): "Delete task #N?", what
 * cannot be undone in a destructive banner, Cancel and a danger "Delete task" that shows loading. A
 * failure shows as a warning banner inside with its trace ID and the dialog stays open; nothing
 * closes it while the delete runs. [onConfirm] answers null once deleted (the caller closes it).
 */
@Composable
internal fun TaskDeleteConfirmDialog(
    taskNumber: Int?,
    onDismiss: () -> Unit,
    onConfirm: suspend () -> ScreenError?,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<ScreenError?>(null) }
    val actionLabel = stringResource(Res.string.task_delete_action)
    val dismiss = { if (!busy) onDismiss() }
    build.raft.designsystem.components.RaftDialog(
        onDismissRequest = dismiss,
        title = taskNumber?.let { stringResource(Res.string.task_delete_confirm_title, it) } ?: actionLabel,
        size = build.raft.designsystem.components.RaftDialogSize.Sm,
        dismissOnClickOutside = !busy,
        closeLabel = stringResource(Res.string.common_close),
        modifier = Modifier.testTag(TaskDeleteConfirmTestTag),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = dismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !busy,
            )
            RaftButton(
                text = actionLabel,
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                error = onConfirm()
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                variant = RaftButtonVariant.Danger,
                size = RaftButtonSize.Lg,
                loading = busy,
                modifier = Modifier.testTag(TaskDeleteConfirmActionTestTag),
            )
        },
    ) {
        RaftBanner(description = stringResource(Res.string.task_delete_confirm_body), status = RaftBannerStatus.Destructive, size = RaftBannerSize.Sm)
        error?.let { failure ->
            Column(Modifier.testTag(TaskDeleteConfirmErrorTestTag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftBanner(
                    description = failure.serverMessage ?: stringResource(Res.string.task_delete_failed),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                )
                RaftTraceIdNote(failure.traceId)
            }
        }
    }
}
