package build.raft.app.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftArtifactViewerHeader
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.ArtifactAttachmentSaveAttempt
import build.raft.app.data.ArtifactAttachmentSaveFailureReason
import build.raft.app.data.ArtifactAttachmentSaveRef
import build.raft.app.data.ArtifactAttachmentSavesSlice
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.ArtifactSaveAttachmentOutcome
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY
import build.raft.app.data.artifactWebUrl
import build.raft.app.data.canSaveAttachmentAsArtifact
import build.raft.app.data.isOptimisticAttachmentId
import build.raft.app.data.rememberServerFeatureLatched
import build.raft.app.model.ServerId
import build.raft.app.raftArgbHex
import build.raft.app.rememberRaftArtifactOpener
import build.raft.app.resources.*
import build.raft.app.shell.rememberRaftWebPageOpener
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMessageAttachmentAction
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.RaftToastIntent
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

internal object ThreadAttachmentArtifactSaveTags {
    fun menuTrigger(attachmentId: String): String = "artifact-attachment-menu-trigger-$attachmentId"
    fun saveMenuItem(attachmentId: String): String = "artifact-attachment-save-$attachmentId"
    fun downloadMenuItem(attachmentId: String): String = "artifact-attachment-download-$attachmentId"
    fun savedRow(attachmentId: String): String = "artifact-attachment-saved-$attachmentId"
    fun savingRow(attachmentId: String): String = "artifact-attachment-saving-$attachmentId"
    fun failedRow(attachmentId: String): String = "artifact-attachment-failed-$attachmentId"
    fun retryLink(attachmentId: String): String = "artifact-attachment-retry-$attachmentId"
}

@Immutable
internal data class ThreadAttachmentArtifactSaveBinding(
    val slice: ArtifactAttachmentSavesSlice,
    val onSave: (RaftThreadAttachmentItem) -> Unit,
    val onOpenSaved: (ArtifactSummary) -> Unit,
    val onOpenUnavailable: (String) -> Unit,
)

/**
 * Resolves Workspace Artifacts save state & actions for a message's attachments (web
 * `ArtifactAttachment.tsx`, Parity #8). Returns `null` when `workspace_artifacts_v0` is off,
 * the message is still pending, no Artifact save store is provided, or share-image capture is active.
 */
@Composable
internal fun rememberThreadAttachmentArtifactSaveBinding(
    attachments: List<RaftThreadAttachmentItem>,
    pending: Boolean,
): ThreadAttachmentArtifactSaveBinding? {
    val host = LocalThreadAppLinkPreviewHost.current ?: return null
    val artifacts = host.artifacts ?: return null
    val saveStore = artifacts.attachmentSaves ?: return null
    val shareCaptureActive = LocalThreadShareCaptureActive.current
    if (pending || shareCaptureActive || attachments.isEmpty()) return null
    val enabled = rememberServerFeatureLatched(artifacts.featureFlags, ServerId(host.serverId), WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY)
    if (!enabled) return null

    val queryIds =
        remember(attachments) {
            attachments.mapNotNull { att -> att.id.trim().takeIf { !isOptimisticAttachmentId(it) } }.distinct()
        }
    if (queryIds.isEmpty()) return null

    LaunchedEffect(saveStore, host.serverId, queryIds) {
        saveStore.request(host.serverId, queryIds)
    }
    val sliceFlow = remember(saveStore, host.serverId, queryIds) { saveStore.stateFlowFor(host.serverId, queryIds) }
    val slice by sliceFlow.collectAsState(initial = saveStore.sliceFor(host.serverId, queryIds))

    val openArtifactWebPage = rememberRaftWebPageOpener()
    val webBaseUrl = artifacts.webBaseUrl
    val opener = rememberRaftArtifactOpener { openArtifactWebPage(artifactWebUrl(webBaseUrl, it)) }
    val scope = rememberCoroutineScope()

    val savedToastTemplate = stringResource(Res.string.artifacts_attachment_saved_toast, "__TITLE__")
    val existingToastTemplate = stringResource(Res.string.artifacts_attachment_existing_toast, "__TITLE__")
    val alreadySavedHiddenToast = stringResource(Res.string.artifacts_attachment_already_saved_hidden)

    return remember(slice, saveStore, host, opener, savedToastTemplate, existingToastTemplate, alreadySavedHiddenToast) {
        ThreadAttachmentArtifactSaveBinding(
            slice = slice,
            onSave = { attachment ->
                scope.launch {
                    when (val outcome = saveStore.saveAttachment(host.serverId, attachment.id)) {
                        is ArtifactSaveAttachmentOutcome.Saved -> {
                            val template = if (outcome.created) savedToastTemplate else existingToastTemplate
                            host.toastWithIntent(template.replace("__TITLE__", outcome.summary.title), RaftToastIntent.Success)
                        }
                        ArtifactSaveAttachmentOutcome.AlreadySavedHidden -> {
                            host.toastWithIntent(alreadySavedHiddenToast, RaftToastIntent.Info)
                        }
                        is ArtifactSaveAttachmentOutcome.Failed, null -> Unit
                    }
                }
            },
            onOpenSaved = { summary ->
                val target = ArtifactLinkTarget(summary.id, version = null)
                opener.open(target, RaftArtifactViewerHeader.of(summary, target), "attachment_saved_line")
            },
            onOpenUnavailable = { artifactId ->
                val target = ArtifactLinkTarget(artifactId, version = null)
                opener.open(target, header = null, source = "attachment_saved_line")
            },
        )
    }
}

/**
 * Overflow `⋯` action on a file attachment card offering `Download` and `Save as Artifact`
 * (web `AttachmentMenu`, shown only while the attachment is savable and not yet saved).
 */
@Composable
internal fun ThreadAttachmentArtifactSaveMenu(
    attachment: RaftThreadAttachmentItem,
    saving: Boolean,
    onDownload: () -> Unit,
    onSaveAsArtifact: () -> Unit,
) {
    var expanded by remember(attachment.id) { mutableStateOf(false) }
    val moreLabel = stringResource(Res.string.artifacts_attachment_more, attachment.name)
    Box {
        RaftTooltip(text = moreLabel, openOnLongPress = false) {
            RaftMessageAttachmentAction(
                onClick = { expanded = true },
                contentDescription = moreLabel,
                modifier = Modifier.testTag(ThreadAttachmentArtifactSaveTags.menuTrigger(attachment.id)),
            ) {
                RaftSlotIcon(RaftLucideIconName.EllipsisVertical, size = 16.dp)
            }
        }
        RaftDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            minWidth = 200.dp,
            alignEnd = true,
        ) {
            RaftMenuItem(
                text = stringResource(Res.string.artifacts_attachment_download),
                onClick = {
                    expanded = false
                    onDownload()
                },
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Download, size = 16.dp) },
                modifier = Modifier.testTag(ThreadAttachmentArtifactSaveTags.downloadMenuItem(attachment.id)),
            )
            RaftMenuItem(
                text = stringResource(Res.string.artifacts_attachment_save),
                onClick = {
                    expanded = false
                    onSaveAsArtifact()
                },
                enabled = !saving,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Artifact, size = 16.dp) },
                modifier = Modifier.testTag(ThreadAttachmentArtifactSaveTags.saveMenuItem(attachment.id)),
            )
        }
    }
}

/** Whether [attachment] should render the `⋯` (Download + Save as Artifact) menu instead of the single affordance. */
internal fun shouldShowAttachmentArtifactSaveMenu(
    attachment: RaftThreadAttachmentItem,
    pending: Boolean,
    binding: ThreadAttachmentArtifactSaveBinding?,
): Boolean {
    if (binding == null) return false
    if (binding.slice.savedByAttachmentId[attachment.id] != null) return false
    return canSaveAttachmentAsArtifact(
        attachmentId = attachment.id,
        fileName = attachment.name,
        sizeBytes = attachment.sizeBytes,
        pending = pending,
    )
}

/**
 * Renders the "Saved as Artifact" / "Saving as Artifact…" / failed + Retry status rows underneath
 * a message's attachments (web `ArtifactSavedAttachments`).
 */
@Composable
internal fun ThreadSavedAttachmentArtifactLines(
    attachments: List<RaftThreadAttachmentItem>,
    binding: ThreadAttachmentArtifactSaveBinding?,
    alignEnd: Boolean,
) {
    if (binding == null || attachments.isEmpty()) return
    val visibleEntries =
        attachments.mapNotNull { attachment ->
            val saved = binding.slice.savedByAttachmentId[attachment.id]
            val attempt = binding.slice.attemptsByAttachmentId[attachment.id]
            if (saved != null || attempt != null) {
                Triple(attachment, saved, attempt)
            } else {
                null
            }
        }
    if (visibleEntries.isEmpty()) return

    val many = attachments.size > 1
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        visibleEntries.forEach { (attachment, saved, attempt) ->
            val disambiguatingFileName = if (many) attachment.name else null
            if (saved != null) {
                SavedAttachmentArtifactRow(
                    attachmentId = attachment.id,
                    reference = saved,
                    fileName = disambiguatingFileName,
                    onOpenSaved = binding.onOpenSaved,
                    onOpenUnavailable = binding.onOpenUnavailable,
                )
            } else if (attempt != null) {
                SaveAttemptAttachmentArtifactRow(
                    attachment = attachment,
                    attempt = attempt,
                    fileName = disambiguatingFileName,
                    onRetry = { binding.onSave(attachment) },
                )
            }
        }
    }
}

@Composable
private fun SavedAttachmentArtifactRow(
    attachmentId: String,
    reference: ArtifactAttachmentSaveRef,
    fileName: String?,
    onOpenSaved: (ArtifactSummary) -> Unit,
    onOpenUnavailable: (String) -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val savedAsLabel = stringResource(Res.string.artifacts_attachment_saved_as)
    Row(
        modifier =
            Modifier
                .widthIn(max = 360.dp)
                .heightIn(min = 22.dp)
                .testTag(ThreadAttachmentArtifactSaveTags.savedRow(attachmentId)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (reference) {
            is ArtifactAttachmentSaveRef.Ok -> {
                RaftTooltip(text = savedAsLabel) {
                    Box(
                        modifier =
                            Modifier.semantics {
                                role = Role.Image
                                contentDescription = savedAsLabel
                            },
                    ) {
                        RaftLucideIcon(
                            name = RaftLucideIconName.Artifact,
                            color = raftArgbHex(colors.foregroundMuted),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                RaftTextLink(
                    text = reference.summary.title,
                    onClick = { onOpenSaved(reference.summary) },
                    variant = RaftTextLinkVariant.Strong,
                    style = typography.footnote,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                RaftBadge(
                    text = stringResource(Res.string.artifacts_card_version, reference.summary.version),
                    appearance = RaftBadgeAppearance.Outline,
                    variant = RaftBadgeVariant.Muted,
                )
            }
            is ArtifactAttachmentSaveRef.Unavailable -> {
                val label =
                    if (fileName != null) {
                        stringResource(Res.string.artifacts_attachment_saved_as_unavailable_named, fileName)
                    } else {
                        stringResource(Res.string.artifacts_attachment_saved_as_unavailable)
                    }
                RaftLucideIcon(
                    name = RaftLucideIconName.Artifact,
                    color = raftArgbHex(colors.foregroundMuted),
                    modifier = Modifier.size(14.dp),
                )
                RaftTextLink(
                    text = label,
                    onClick = { onOpenUnavailable(reference.artifactId) },
                    variant = RaftTextLinkVariant.Muted,
                    style = typography.footnote,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
}

@Composable
private fun SaveAttemptAttachmentArtifactRow(
    attachment: RaftThreadAttachmentItem,
    attempt: ArtifactAttachmentSaveAttempt,
    fileName: String?,
    onRetry: () -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    when (attempt) {
        ArtifactAttachmentSaveAttempt.Saving -> {
            val label =
                if (fileName != null) {
                    stringResource(Res.string.artifacts_attachment_saving_named, fileName)
                } else {
                    stringResource(Res.string.artifacts_attachment_saving)
                }
            Row(
                modifier =
                    Modifier
                        .widthIn(max = 360.dp)
                        .heightIn(min = 22.dp)
                        .testTag(ThreadAttachmentArtifactSaveTags.savingRow(attachment.id)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RaftSpinner(size = RaftSpinnerSize.Xs, color = colors.foregroundMuted)
                RaftText(
                    text = label,
                    style = typography.footnote,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        is ArtifactAttachmentSaveAttempt.Failed -> {
            val reasonText = attempt.reason.localizedReason()
            val fullText =
                if (fileName != null) {
                    stringResource(Res.string.artifacts_attachment_failed_named, fileName, reasonText)
                } else {
                    reasonText
                }
            Row(
                modifier =
                    Modifier
                        .widthIn(max = 360.dp)
                        .heightIn(min = 22.dp)
                        .testTag(ThreadAttachmentArtifactSaveTags.failedRow(attachment.id)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RaftLucideIcon(
                    name = RaftLucideIconName.TriangleAlert,
                    color = raftArgbHex(colors.warningStrong),
                    modifier = Modifier.size(14.dp),
                )
                RaftText(
                    text = fullText,
                    style = typography.footnote,
                    color = colors.foregroundMuted,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (attempt.reason.retryable) {
                    RaftTextLink(
                        text = stringResource(Res.string.artifacts_attachment_retry),
                        onClick = onRetry,
                        variant = RaftTextLinkVariant.Strong,
                        style = typography.footnote,
                        modifier = Modifier.testTag(ThreadAttachmentArtifactSaveTags.retryLink(attachment.id)),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtifactAttachmentSaveFailureReason.localizedReason(): String =
    when (this) {
        ArtifactAttachmentSaveFailureReason.Uploading -> stringResource(Res.string.artifacts_attachment_uploading)
        ArtifactAttachmentSaveFailureReason.TooLarge -> stringResource(Res.string.artifacts_attachment_too_large)
        ArtifactAttachmentSaveFailureReason.NotFound -> stringResource(Res.string.artifacts_attachment_not_found)
        ArtifactAttachmentSaveFailureReason.UploadQuotaExceeded -> stringResource(Res.string.upgrade_dialog_upload_quota_title)
        ArtifactAttachmentSaveFailureReason.SaveFailed -> stringResource(Res.string.artifacts_attachment_save_failed)
    }
