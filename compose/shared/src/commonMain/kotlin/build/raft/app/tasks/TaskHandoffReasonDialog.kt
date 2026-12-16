package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import build.raft.app.components.rememberRaftDesignSystemEditor
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.TASK_ASSIGN_ANSWERS_MAX
import build.raft.app.data.TASK_ASSIGN_ANSWER_MAX_LENGTH
import build.raft.app.data.TaskAssignReasonMaxLength
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.app.thread.rememberServerFeatureFlagRevision
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

internal const val TaskHandoffReasonDialogTestTag = "task-handoff-reason"
internal const val TaskHandoffReasonInputTestTag = "task-handoff-reason-input"
internal const val TaskHandoffReasonConfirmTestTag = "task-handoff-reason-confirm"
internal const val TaskHandoffReasonCancelTestTag = "task-handoff-reason-cancel"
internal const val TaskHandoffAnswersContainerTestTag = "task-handoff-answers"
internal const val TaskHandoffAnswerInputTestTag = "task-handoff-answer-input"
internal const val TaskHandoffAnswerRemoveTestTag = "task-handoff-answer-remove"
internal const val TaskHandoffAddAnswerTestTag = "task-handoff-add-answer"

/**
 * Whether `task_handback_answers_v0` is enabled on the current server (web `slock#19242`),
 * defaulted to `false` (fail-closed) when not provided.
 */
internal val LocalTaskHandbackAnswersEnabled = staticCompositionLocalOf { false }

@Composable
internal fun rememberTaskHandbackAnswersEnabled(
    flags: SharedServerFeatureFlags?,
    serverId: ServerId?,
): Boolean {
    val revision = flags?.let { rememberServerFeatureFlagRevision(it) }
    return remember(flags, serverId?.value, revision) {
        flags?.isTaskHandbackAnswersEnabled(serverId) == true
    }
}

/**
 * Normalizes suggested hand-back answers entered in [TaskHandoffReasonDialog]: trims whitespace,
 * drops blank entries, deduplicates case-insensitively, caps length at
 * [TASK_ASSIGN_ANSWER_MAX_LENGTH], and keeps at most [TASK_ASSIGN_ANSWERS_MAX] entries (matching
 * web `TaskHandoffReasonPanel`).
 */
private val TaskHandoffWhitespaceRegex = Regex("[\\s\\u0085]+")

internal fun normalizeTaskHandoffDialogAnswers(raw: List<String>): List<String> {
    val seen = LinkedHashSet<String>()
    val result = ArrayList<String>(raw.size.coerceAtMost(TASK_ASSIGN_ANSWERS_MAX))
    for (entry in raw) {
        val trimmed = entry.replace(TaskHandoffWhitespaceRegex, " ").trim().take(TASK_ASSIGN_ANSWER_MAX_LENGTH)
        if (trimmed.isEmpty()) continue
        if (!seen.add(trimmed.lowercase())) continue
        result.add(trimmed)
        if (result.size >= TASK_ASSIGN_ANSWERS_MAX) break
    }
    return result
}

/**
 * Whether assigning a task to [next] should ask for an optional handoff reason (web
 * `TaskProperties` / `TaskHandoffReasonPanel`). Self-assignment and unassignment skip the dialog
 * because the server rejects a handoff reason on both (`task_assign_reason_invalid`).
 */
internal fun taskAssigneePickAsksHandoffReason(next: MemberProfile?, viewerUserId: String?): Boolean {
    if (next == null) return false
    if (next.kind == MemberKind.Human) {
        if (viewerUserId.isNullOrBlank() || next.id.value == viewerUserId) return false
    }
    return true
}

/**
 * Asked when a task is assigned or reassigned to another human or agent (web
 * `TaskHandoffReasonPanel`): what you are waiting on them for. The reason is optional and single-
 * line (capped at [TaskAssignReasonMaxLength]). Cancel, Back, or close leave the current assignee
 * untouched; only "Hand to {name}" writes through [onConfirm] / [onConfirmWithAnswers] (`null` when
 * blank). When [answersEnabled] and [onConfirmWithAnswers] are both active, the giver may also
 * attach up to [TASK_ASSIGN_ANSWERS_MAX] suggested one-tap answers; suggested answers require a
 * non-blank reason so they have a question.
 */
@Composable
internal fun TaskHandoffReasonDialog(
    assigneeName: String,
    onDismiss: () -> Unit,
    onConfirm: (reason: String?) -> Unit,
    targetKey: Any = assigneeName,
    busy: Boolean = false,
    failed: Boolean = false,
    answersEnabled: Boolean = LocalTaskHandbackAnswersEnabled.current,
    onConfirmWithAnswers: ((reason: String?, answers: List<String>) -> Unit)? = null,
) {
    var reason by remember(targetKey) { mutableStateOf("") }
    var answers by remember(targetKey) { mutableStateOf<List<String>>(emptyList()) }
    var answersNeedReason by remember(targetKey) { mutableStateOf(false) }
    val showAnswers = answersEnabled && onConfirmWithAnswers != null
    val confirmLabel = stringResource(Res.string.task_handoff_reason_confirm, assigneeName)
    val reasonFocusRequester = remember(targetKey) { FocusRequester() }
    val submit: () -> Unit = submit@{
        if (busy) return@submit
        val trimmedReason = reason.trim().takeIf { it.isNotEmpty() }
        val pickedAnswers = if (showAnswers) normalizeTaskHandoffDialogAnswers(answers) else emptyList()
        if (pickedAnswers.isNotEmpty() && trimmedReason == null) {
            answersNeedReason = true
            runCatching { reasonFocusRequester.requestFocus() }
            return@submit
        }
        answersNeedReason = false
        if (showAnswers && onConfirmWithAnswers != null) {
            onConfirmWithAnswers(trimmedReason, pickedAnswers)
        } else {
            onConfirm(trimmedReason)
        }
    }
    RaftUnifiedDialog(
        title = confirmLabel,
        onDismiss = { if (!busy) onDismiss() },
        dismissEnabled = !busy,
        dismissOnOutsideTap = false,
        keyboardAvoidanceEnabled = true,
        minWidth = 280.dp,
        maxWidth = 360.dp,
        contentPadding = RaftAppSpacing.Md,
        contentSpacing = RaftAppSpacing.Sm,
        modifier = Modifier.testTag(TaskHandoffReasonDialogTestTag),
    ) {
        // Composed inside RaftUnifiedDialog so it binds to the dialog's keyboard avoidance and
        // Modal focus-dismiss host.
        val editor =
            rememberRaftDesignSystemEditor(
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                keyboardHeightChange = {},
                focusRequester = reasonFocusRequester,
                autoFocus = true,
                onFocus = {},
                onBlur = {},
            )
        RaftField(
            label = stringResource(Res.string.task_handoff_reason_input_label, assigneeName),
            error =
                when {
                    answersNeedReason -> stringResource(Res.string.task_handoff_reason_answers_need_reason)
                    failed -> stringResource(Res.string.task_handoff_reason_failed)
                    else -> null
                },
            enabled = !busy,
        ) {
            RaftTextField(
                value = reason,
                onValueChange = { next ->
                    reason = next.replace('\n', ' ').take(TaskAssignReasonMaxLength)
                    answersNeedReason = false
                },
                modifier = Modifier.fillMaxWidth().then(editor.modifier).testTag(TaskHandoffReasonInputTestTag),
                enabled = !busy,
                keyboardOptions = editor.keyboardOptions,
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
        }
        if (showAnswers) {
            Column(
                modifier = Modifier.fillMaxWidth().testTag(TaskHandoffAnswersContainerTestTag),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (answers.isNotEmpty()) {
                    RaftText(
                        text = stringResource(Res.string.task_handoff_reason_answers_label),
                        style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                        color = RaftTheme.colors.foregroundMuted,
                    )
                }
                answers.forEachIndexed { index, answer ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftTextField(
                            value = answer,
                            onValueChange = { next ->
                                val sanitized = next.replace('\n', ' ').take(TASK_ASSIGN_ANSWER_MAX_LENGTH)
                                val updated =
                                    answers.toMutableList().also { list ->
                                        if (index in list.indices) list[index] = sanitized
                                    }
                                answers = updated
                                if (answersNeedReason && normalizeTaskHandoffDialogAnswers(updated).isEmpty()) {
                                    answersNeedReason = false
                                }
                            },
                            placeholder = stringResource(Res.string.task_handoff_reason_answer_label, index + 1),
                            modifier = Modifier.weight(1f).testTag("$TaskHandoffAnswerInputTestTag-$index"),
                            enabled = !busy,
                            size = RaftTextFieldSize.Md,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submit() }),
                        )
                        RaftIconButton(
                            onClick = {
                                if (!busy) {
                                    val updated = answers.filterIndexed { i, _ -> i != index }
                                    answers = updated
                                    if (answersNeedReason && normalizeTaskHandoffDialogAnswers(updated).isEmpty()) {
                                        answersNeedReason = false
                                    }
                                }
                            },
                            tooltip = null,
                            contentDescription = stringResource(Res.string.task_handoff_reason_remove_answer, index + 1),
                            variant = RaftButtonVariant.Ghost,
                            size = RaftIconButtonSize.Md,
                            enabled = !busy,
                            modifier = Modifier.testTag("$TaskHandoffAnswerRemoveTestTag-$index"),
                        ) {
                            RaftContentLucideIcon(RaftLucideIconName.X, size = 18.dp)
                        }
                    }
                }
                if (answers.size < TASK_ASSIGN_ANSWERS_MAX) {
                    RaftButton(
                        text = stringResource(Res.string.task_handoff_reason_add_answer),
                        onClick = {
                            if (!busy && answers.size < TASK_ASSIGN_ANSWERS_MAX) {
                                answers = answers + ""
                            }
                        },
                        enabled = !busy,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                        leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.Plus, size = 16.dp) },
                        modifier = Modifier.testTag(TaskHandoffAddAnswerTestTag),
                    )
                }
            }
        }
        RaftDialogFooter {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = { if (!busy) onDismiss() },
                enabled = !busy,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Md,
                modifier = Modifier.testTag(TaskHandoffReasonCancelTestTag),
            )
            RaftButton(
                text = confirmLabel,
                onClick = submit,
                enabled = !busy,
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                modifier = Modifier.testTag(TaskHandoffReasonConfirmTestTag),
            )
        }
    }
}
