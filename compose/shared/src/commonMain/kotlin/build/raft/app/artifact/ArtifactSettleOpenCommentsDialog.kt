package build.raft.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.data.ArtifactsHomeSettleConfirmState
import build.raft.app.data.ArtifactsHomeSettlePromptError
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckboxRow
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize

/**
 * Confirmation shown when settling a Working Artifact from Home that still has unresolved comment
 * threads (web `ArtifactSettleOpenCommentsDialog.tsx`, botiverse/slock #18793, #proj-workspace:#516):
 * a [RaftDialogSize.Sm] dialog with `Show comments` (Ghost) and `Settle` (Primary), plus an
 * unchecked-by-default "Resolve them too" checkbox shown only when the caller may resolve every
 * open thread.
 */
@Composable
internal fun ArtifactSettleOpenCommentsDialog(
    prompt: ArtifactsHomeSettleConfirmState,
    busy: Boolean,
    onDismiss: () -> Unit,
    onShowComments: () -> Unit,
    onConfirm: (resolveAll: Boolean) -> Unit,
) {
    var resolveAll by remember(prompt.artifactId) { mutableStateOf(false) }
    LaunchedEffect(prompt.canResolveAll) {
        if (!prompt.canResolveAll && resolveAll) {
            resolveAll = false
        }
    }
    val title =
        stringResource(
            if (prompt.canResolveAll) {
                Res.string.artifacts_settled_open_comments_title_choice
            } else {
                Res.string.artifacts_settled_open_comments_title_question
            },
        )
    val description =
        if (prompt.openThreadCount == 1) {
            stringResource(Res.string.artifacts_settled_open_comments_body_one)
        } else {
            stringResource(Res.string.artifacts_settled_open_comments_body_other, prompt.openThreadCount)
        }
    val errorText =
        when (val err = prompt.error) {
            null -> null
            is ArtifactsHomeSettlePromptError.ResolveForbidden ->
                if (err.unresolvableCount == 1) {
                    stringResource(Res.string.artifacts_settled_open_comments_resolve_forbidden_one)
                } else {
                    stringResource(Res.string.artifacts_settled_open_comments_resolve_forbidden_other, err.unresolvableCount)
                }
            is ArtifactsHomeSettlePromptError.Failure ->
                stringResource(if (err.forbidden) Res.string.artifacts_settled_forbidden else Res.string.artifacts_settled_failed)
        }
    val hasBodyContent = errorText != null || prompt.canResolveAll

    RaftDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = title,
        modifier = Modifier.testTag(ArtifactsHomeTags.SettleOpenCommentsDialog),
        size = RaftDialogSize.Sm,
        description = description,
        dismissOnClickOutside = !busy,
        showClose = true,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.artifacts_settled_open_comments_show_comments),
                onClick = onShowComments,
                modifier = Modifier.testTag(ArtifactsHomeTags.SettleOpenCommentsShowComments),
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !busy,
            )
            RaftButton(
                text = stringResource(Res.string.artifacts_settled_settle),
                onClick = { onConfirm(prompt.canResolveAll && resolveAll) },
                modifier = Modifier.testTag(ArtifactsHomeTags.SettleOpenCommentsConfirm),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = !busy,
                loading = busy,
            )
        },
        content =
            if (hasBodyContent) {
                {
                    if (errorText != null) {
                        RaftBanner(
                            status = RaftBannerStatus.Warning,
                            description = errorText,
                            modifier = Modifier.fillMaxWidth().testTag(ArtifactsHomeTags.SettleOpenCommentsError),
                            size = RaftBannerSize.Sm,
                        )
                    }
                    if (prompt.canResolveAll) {
                        RaftCheckboxRow(
                            label = stringResource(Res.string.artifacts_settled_open_comments_resolve_all),
                            checked = resolveAll,
                            onCheckedChange = { resolveAll = it },
                            modifier = Modifier.fillMaxWidth().testTag(ArtifactsHomeTags.SettleOpenCommentsResolveAll),
                            enabled = !busy,
                        )
                    }
                }
            } else {
                null
            },
    )
}
