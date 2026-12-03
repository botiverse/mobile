package build.raft.app.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.data.PreservedOutboxReLoginCoordinator
import build.raft.app.data.PreservedOutboxReLoginPrompt
import build.raft.app.resources.Res
import build.raft.app.resources.common_close
import build.raft.app.resources.format
import build.raft.app.resources.localized
import build.raft.app.resources.preserved_outbox_relogin_discard
import build.raft.app.resources.preserved_outbox_relogin_message
import build.raft.app.resources.preserved_outbox_relogin_send
import build.raft.app.resources.preserved_outbox_relogin_title
import build.raft.app.resources.stringResource
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

internal const val PreservedOutboxReLoginDialogTag = "preserved-outbox-relogin-dialog"
internal const val PreservedOutboxReLoginDiscardTag = "preserved-outbox-relogin-discard"
internal const val PreservedOutboxReLoginSendTag = "preserved-outbox-relogin-send"

/**
 * Unified Message Sync Engine Phase 1b (RFC v9 §6.3 Guardrail 4):
 * Prompt shown after same-account re-login when unsent messages were preserved in MMKV
 * `slockPendingOutbox`. Never auto-sends; the user explicitly chooses Send or Discard.
 */
@Composable
internal fun PreservedOutboxReLoginDialog(
    prompt: PreservedOutboxReLoginPrompt,
    onConfirmSend: () -> Unit,
    onDiscard: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = {},
        title = stringResource(Res.string.preserved_outbox_relogin_title),
        modifier = Modifier.testTag(PreservedOutboxReLoginDialogTag),
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.preserved_outbox_relogin_discard),
                onClick = onDiscard,
                modifier = Modifier.testTag(PreservedOutboxReLoginDiscardTag),
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
            )
            RaftButton(
                text = stringResource(Res.string.preserved_outbox_relogin_send),
                onClick = onConfirmSend,
                modifier = Modifier.testTag(PreservedOutboxReLoginSendTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
            )
        },
    ) {
        RaftText(
            text = Res.string.preserved_outbox_relogin_message.format(listOf(prompt.count.toString())).localized(),
            style = RaftTheme.typography.body,
            color = RaftTheme.colors.foregroundMuted,
        )
    }
}

/**
 * Self-contained shell host for [PreservedOutboxReLoginDialog]; returns true while the prompt is
 * active so outer modal arbitration can yield to it without bloating `RaftAppShellReadyContent`.
 */
@Composable
internal fun PreservedOutboxReLoginHost(
    coordinator: PreservedOutboxReLoginCoordinator,
): Boolean {
    val prompt by coordinator.prompt.collectAsState()
    prompt?.let { activePrompt ->
        PreservedOutboxReLoginDialog(
            prompt = activePrompt,
            onConfirmSend = { coordinator.confirmSendAll() },
            onDiscard = { coordinator.discardAll() },
        )
    }
    return prompt != null
}
