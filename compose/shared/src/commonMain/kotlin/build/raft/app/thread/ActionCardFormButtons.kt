package build.raft.app.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.RaftCardTreeContext
import build.raft.app.RaftTraceIdNote
import build.raft.app.actionCardMsgPlain
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecForm
import build.raft.app.data.ActionCardSpecFormButton
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecSelectField
import build.raft.app.rememberActionCardDisplayLocale
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * A form answered directly on its action card (`action-card.v1` schemaVersion 16, `forms[].buttons`
 * & `buttonsNote`; web `ActionCardFormButtons.tsx`, Kirby `#proj-apps:55852948`):
 * - Drawn in place of the button that would open the form sheet, in spec order (`quiet` = ghost
 *   without border for Decline; default ink-bordered button for the action — never pink or red on
 *   the card itself).
 * - `buttonsNote` sits above the buttons via `RaftMessageActionCardActions(note = ...)` and is
 *   visible only while the buttons are shown.
 * - Pressing a button without `confirm` waits [QUESTION_SUBMIT_UNDO_MS] (1.5 s) showing
 *   "Submitted · Undo" in a row matching the 32dp button height so messages below do not jump,
 *   then submits `{ id: formId, values: { [selectField.name]: value } }`.
 * - Pressing a button with `confirm` opens [ThreadActionCardSpecFormButtonConfirmDialog]:
 *   - non-destructive (`confirm.destructive != true`): consequences as plain body text (bulleted
 *     list when multiple, no banner) and orange (`Warning`) confirm button;
 *   - destructive (`confirm.destructive == true`): consequences in a red (`Destructive`) banner
 *     and red (`Danger`) confirm button.
 */

internal const val ACTION_CARD_FORM_BUTTONS_NOTE_TAG: String = "action-card-form-buttons-note"
internal const val ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG: String = "action-card-form-buttons-undo-row"
internal const val ACTION_CARD_FORM_BUTTONS_UNDO_TAG: String = "action-card-form-buttons-undo"
internal const val ACTION_CARD_FORM_BUTTON_CONFIRM_DIALOG_TAG: String = "action-card-form-button-confirm-dialog"
internal const val ACTION_CARD_FORM_BUTTON_CONFIRM_BANNER_TAG: String = "action-card-form-button-confirm-banner"
internal const val ACTION_CARD_FORM_BUTTON_CONFIRM_SUBMIT_TAG: String = "action-card-form-button-confirm-submit"

/** Matches [RaftButtonSize.Md] (32dp) so swapping buttons for "Submitted · Undo" never shifts layout. */
internal val ActionCardFormButtonUndoRowMinHeight = 32.dp

internal fun actionCardFormButtonTag(value: String): String = "action-card-form-button-$value"

/** Encodes which inline form button on [elementId] is currently submitting so only that one spins. */
internal fun actionCardFormButtonBusyKey(elementId: String, value: String): String = "$elementId:$value"

/** Extracts the submitting button value for [elementId] from [busyKey], or null if not submitting one. */
internal fun actionCardFormButtonBusyValue(busyKey: String?, elementId: String): String? {
    val prefix = "$elementId:"
    return busyKey?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { it.isNotEmpty() }
}

/** Resolved inline-buttons form attached to an `open_form` button (`schemaVersion 16`). */
internal data class ActionCardInlineFormButtonsTarget(
    val formId: String,
    val form: ActionCardSpecForm,
    val fieldName: String,
    val buttons: List<ActionCardSpecFormButton>,
)

/**
 * Returns the inline-buttons form that replaces [button] on the card, or null when the button
 * keeps its normal behavior (not an `open_form`, card requires reconfirmation, button has a
 * `disabledReason`, or the form has no valid inline `buttons`).
 */
internal fun ActionCardSpecCard.inlineFormButtonsTargetFor(
    button: ActionCardSpecButton,
    needsReconfirmation: Boolean,
): ActionCardInlineFormButtonsTarget? {
    if (needsReconfirmation || button.disabledReason != null) return null
    val formId = (button.action as? ActionCardSpecAction.OpenForm)?.form ?: return null
    val form = forms?.get(formId) ?: return null
    val buttons = form.buttons?.takeIf { it.isNotEmpty() } ?: return null
    val select = form.fields.singleOrNull() as? ActionCardSpecSelectField ?: return null
    if (select.required != true) return null
    return ActionCardInlineFormButtonsTarget(
        formId = formId,
        form = form,
        fieldName = select.name,
        buttons = buttons,
    )
}

@Composable
private fun rememberFormButtonUndoableSubmit(
    key: Any,
    canSubmit: Boolean,
    canStillSubmit: () -> Boolean,
    onSend: (String) -> Unit,
): QuestionUndoableSubmit<String> {
    val scope = rememberCoroutineScope()
    val currentCanSubmit by rememberUpdatedState(canSubmit)
    val currentCanStillSubmit by rememberUpdatedState(canStillSubmit)
    val currentSend by rememberUpdatedState(onSend)
    val undoable =
        remember(key) {
            QuestionUndoableSubmit<String>(scope) { value ->
                if (currentCanSubmit && currentCanStillSubmit()) currentSend(value)
            }
        }
    LaunchedEffect(undoable, canSubmit) {
        if (!canSubmit) undoable.undo()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(undoable, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) undoable.flush() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            undoable.flush()
        }
    }
    return undoable
}

/**
 * Draws a form's inline `buttons` (or the height-matched 1.5 s "Submitted · Undo" row while a
 * non-confirm press waits) inside `RaftMessageActionCardActions`.
 */
@Composable
internal fun ActionCardFormButtonsRow(
    messageId: String,
    target: ActionCardInlineFormButtonsTarget,
    canSubmit: Boolean,
    canStillSubmit: () -> Boolean,
    busyButtonValue: String?,
    context: RaftCardTreeContext,
    onSubmit: (value: String) -> Unit,
    onConfirm: (button: ActionCardSpecFormButton, confirmLabel: ActionCardSpecMsg) -> Unit,
    onWaitingChange: ((Boolean) -> Unit)? = null,
) {
    val undoable =
        rememberFormButtonUndoableSubmit(
            key = messageId to target.formId,
            canSubmit = canSubmit,
            canStillSubmit = canStillSubmit,
            onSend = onSubmit,
        )
    val waiting = undoable.waiting
    val currentOnWaitingChange by rememberUpdatedState(onWaitingChange)
    LaunchedEffect(waiting) { currentOnWaitingChange?.invoke(waiting) }
    DisposableEffect(Unit) { onDispose { currentOnWaitingChange?.invoke(false) } }

    if (waiting) {
        val undoMinHeight = RaftTheme.controls.rowHeight ?: ActionCardFormButtonUndoRowMinHeight
        Row(
            modifier =
                Modifier
                    .heightIn(min = undoMinHeight)
                    .testTag(ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RaftText(
                text = stringResource(Res.string.action_card_question_submitted),
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foregroundMuted,
            )
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.action_card_question_undo),
                onClick = { undoable.undo() },
                modifier = Modifier.testTag(ACTION_CARD_FORM_BUTTONS_UNDO_TAG),
            )
        }
        return
    }

    target.buttons.forEach { button ->
        val labelMsg = target.form.buttonLabelFor(button.value)
        val labelText = actionCardMsgPlain(labelMsg, context)
        val isBusy = busyButtonValue == button.value
        RaftTooltip(text = labelText) {
            RaftButton(
                text = labelText,
                onClick = {
                    if (button.confirm != null) {
                        onConfirm(button, labelMsg)
                    } else {
                        undoable.start(button.value)
                    }
                },
                modifier = Modifier.testTag(actionCardFormButtonTag(button.value)),
                variant = if (button.quiet == true) RaftButtonVariant.Ghost else RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                enabled = canSubmit && busyButtonValue == null,
                loading = isBusy,
            )
        }
    }
}

/**
 * Confirmation dialog for a schemaVersion 16 inline form button carrying `confirm` (web
 * `ActionCardFormButtons` `FormButtonConfirm`, Kirby `#proj-apps:55852948`):
 * - Non-destructive (`confirm.destructive != true`): consequences as plain body text (bulleted list
 *   when multiple, no banner) and orange (`Warning`) confirm button.
 * - Destructive (`confirm.destructive == true`): consequences in a red (`Destructive`) banner and
 *   red (`Danger`) confirm button.
 */
@Composable
internal fun ThreadActionCardSpecFormButtonConfirmDialog(
    state: ThreadActionCardSpecFormButtonConfirmState,
    onIntent: (ThreadActionCardSpecIntent) -> Unit,
) {
    val confirm = state.button.confirm ?: return
    val viewerServerId = LocalThreadViewerServerId.current
    val names = LocalThreadActionCardNames.current
    val displayLocale = rememberActionCardDisplayLocale()
    val context =
        RaftCardTreeContext(
            displayLocale = displayLocale,
            entityName = { ref -> names.actionCardSpecEntityName(ref, ref.serverIdOr(state.card.sourceServerId), viewerServerId) },
            columnGap = 8.dp,
        )
    // Two steps can lead to the same consequence: say each once (web FormButtonConfirm).
    val lines = confirm.lines.map { actionCardMsgPlain(it, context) }.distinct()
    val destructive = confirm.destructive == true
    val error = threadActionCardSpecErrorText(state.error)
    val dismiss = { if (!state.submitting) onIntent(ThreadActionCardSpecIntent.DismissFormButtonConfirm) }
    val commitEnabled = !state.card.isExecuted && !state.card.isFrozen && !state.card.hasEnded

    RaftDesignSystemTheme {
        RaftDialog(
            onDismissRequest = dismiss,
            title = actionCardMsgPlain(confirm.title, context),
            modifier = Modifier.testTag(ACTION_CARD_FORM_BUTTON_CONFIRM_DIALOG_TAG),
            size = RaftDialogSize.Sm,
            dismissOnClickOutside = false,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = dismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !state.submitting,
                )
                RaftButton(
                    text = actionCardMsgPlain(state.confirmLabel, context),
                    onClick = { onIntent(ThreadActionCardSpecIntent.ConfirmFormButton) },
                    modifier = Modifier.testTag(ACTION_CARD_FORM_BUTTON_CONFIRM_SUBMIT_TAG),
                    variant = if (destructive) RaftButtonVariant.Danger else RaftButtonVariant.Warning,
                    size = RaftButtonSize.Lg,
                    enabled = commitEnabled,
                    loading = state.submitting,
                )
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (destructive) {
                    val bannerText =
                        if (lines.size == 1) {
                            lines.single()
                        } else {
                            lines.joinToString("\n") { "• $it" }
                        }
                    RaftBanner(
                        description = bannerText,
                        status = RaftBannerStatus.Destructive,
                        size = RaftBannerSize.Sm,
                        modifier = Modifier.testTag(ACTION_CARD_FORM_BUTTON_CONFIRM_BANNER_TAG),
                    )
                } else if (lines.size == 1) {
                    RaftText(
                        text = lines.single(),
                        style = RaftTheme.typography.subhead,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        lines.forEach { line ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                RaftText(
                                    text = "•",
                                    style = RaftTheme.typography.subhead,
                                    color = RaftTheme.colors.foregroundMuted,
                                )
                                RaftText(
                                    text = line,
                                    style = RaftTheme.typography.subhead,
                                    color = RaftTheme.colors.foregroundMuted,
                                )
                            }
                        }
                    }
                }
                if (error != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RaftBanner(description = error, status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
                        RaftTraceIdNote(state.error.traceIdOrNull())
                    }
                }
            }
        }
    }
}
