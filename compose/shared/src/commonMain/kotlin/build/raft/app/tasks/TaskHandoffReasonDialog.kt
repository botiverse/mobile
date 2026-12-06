package build.raft.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import build.raft.app.components.rememberRaftDesignSystemEditor
import build.raft.app.data.TaskAssignReasonMaxLength
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftTextField

internal const val TaskHandoffReasonDialogTestTag = "task-handoff-reason"
internal const val TaskHandoffReasonInputTestTag = "task-handoff-reason-input"
internal const val TaskHandoffReasonConfirmTestTag = "task-handoff-reason-confirm"
internal const val TaskHandoffReasonCancelTestTag = "task-handoff-reason-cancel"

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
 * untouched; only "Hand to {name}" writes through [onConfirm] (`null` when blank).
 */
@Composable
internal fun TaskHandoffReasonDialog(
    assigneeName: String,
    onDismiss: () -> Unit,
    onConfirm: (reason: String?) -> Unit,
    targetKey: Any = assigneeName,
    busy: Boolean = false,
    failed: Boolean = false,
) {
    var reason by remember(targetKey) { mutableStateOf("") }
    val confirmLabel = stringResource(Res.string.task_handoff_reason_confirm, assigneeName)
    val submit = {
        if (!busy) {
            onConfirm(reason.trim().takeIf { it.isNotEmpty() })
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
                focusRequester = remember { FocusRequester() },
                autoFocus = true,
                onFocus = {},
                onBlur = {},
            )
        RaftField(
            label = stringResource(Res.string.task_handoff_reason_input_label, assigneeName),
            error = if (failed) stringResource(Res.string.task_handoff_reason_failed) else null,
            enabled = !busy,
        ) {
            RaftTextField(
                value = reason,
                onValueChange = { next -> reason = next.replace('\n', ' ').take(TaskAssignReasonMaxLength) },
                modifier = Modifier.fillMaxWidth().then(editor.modifier).testTag(TaskHandoffReasonInputTestTag),
                enabled = !busy,
                keyboardOptions = editor.keyboardOptions,
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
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
