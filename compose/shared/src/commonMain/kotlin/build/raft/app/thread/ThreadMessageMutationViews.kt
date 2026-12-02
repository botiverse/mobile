package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.SharedThreadComposerDraftIntent
import build.raft.app.SharedThreadComposerDraftViewModel
import build.raft.app.data.MESSAGE_EDIT_MAX_EDITS
import build.raft.app.data.RaftMessageMutationNetworkApi
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import build.raft.app.raftRelativeTimestampLabel
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftTouchTarget
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius

/*
 * Message edit & delete, the Compose side (`#proj-mobile:#523`, design "编辑与删除消息" v18):
 * the page's host, the editing bar above the composer, the delete confirm, the "(edited)" marker.
 * Every piece draws nothing without a host, and there is no host while the flag is off.
 */

/** The page's edit & delete host; null while `message_edit_delete_v0` is off for this server. */
internal val LocalThreadMessageMutationHost = compositionLocalOf<ThreadMessageMutationHost?> { null }

/** Whether `message_edit_delete_v0` is on for [serverId] (follows the flag snapshot). */
@Composable
internal fun rememberMessageEditDeleteEnabled(flags: SharedServerFeatureFlags, serverId: ServerId?): Boolean {
    val revision by key(flags) { flags.snapshotRevision.collectAsState() }
    return remember(flags, serverId, revision) { flags.isMessageEditDeleteEnabled(serverId) }
}

/**
 * The page's [ThreadMessageMutationHost], or null while the flag is off (every surface then stays
 * exactly as before). Follows the page's messages so an edit whose message was deleted elsewhere ends.
 */
@Composable
internal fun rememberThreadMessageMutationHost(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    bridge: BridgeModule,
    composerDraftViewModel: SharedThreadComposerDraftViewModel,
    threadViewModel: SharedThreadViewModel,
): ThreadMessageMutationHost? {
    val server = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val enabled = rememberMessageEditDeleteEnabled(sharedStores.serverFeatureFlags, server?.let(::ServerId))
    val scope = rememberCoroutineScope()
    val host =
        remember(enabled, server, sharedStores, storeScope, bridge, composerDraftViewModel, threadViewModel, scope) {
            if (!enabled || server == null) {
                null
            } else {
                ThreadMessageMutationHost(
                    serverId = server,
                    api = RaftMessageMutationNetworkApi(sharedStores.networkClient(storeScope)),
                    composer =
                        object : ThreadMessageEditComposerPort {
                            override fun currentText(): String = composerDraftViewModel.state.value.seedText

                            override fun replaceText(text: String, focus: Boolean) {
                                composerDraftViewModel.dispatch(SharedThreadComposerDraftIntent.ReplaceDraftText(text, focus))
                            }
                        },
                    applyLocal = { mutation -> threadViewModel.dispatch(SharedThreadIntent.ApplyLocalMessageMutation(mutation)) },
                    toast = { toast -> showThreadMessageMutationToast(bridge, toast) },
                    scope = scope,
                )
            }
        }
    if (host != null) {
        LaunchedEffect(host, threadViewModel) {
            threadViewModel.payloadFlow().collect { payload ->
                host.onMessagesChanged { id ->
                    payload.messages.firstOrNull { it.id == id } ?: payload.originMessage?.takeIf { it.id == id }
                }
            }
        }
    }
    return host
}

/** Words [toast] (design d: the receipt names only the agents that had read it) and shows it. */
internal fun showThreadMessageMutationToast(bridge: BridgeModule, toast: ThreadMessageMutationToast) {
    when (toast) {
        is ThreadMessageMutationToast.EditReceipt -> bridge.toast(Res.string.message_edit_receipt.format(toast.agents).resolve())
        is ThreadMessageMutationToast.DeleteReceipt -> bridge.toast(Res.string.message_delete_receipt.format(toast.agents).resolve())
        is ThreadMessageMutationToast.DeleteExpired -> bridge.toast(Res.string.message_delete_expired_toast.format(toast.minutes).resolve())
        ThreadMessageMutationToast.Hidden -> bridge.toast(Res.string.message_hidden_toast.desc().resolve())
        is ThreadMessageMutationToast.DeleteFailed ->
            bridge.errorToast(Res.string.message_delete_failed.desc().resolve(), reason = toast.error?.serverMessage, traceId = toast.error?.traceId)
        is ThreadMessageMutationToast.ReadOnly ->
            bridge.toastWithAction(
                content = Res.string.message_edit_read_only_toast.desc().resolve(),
                actionLabel = Res.string.message_edit_copy_text.desc().resolve(),
                onAction = { bridge.copyToPasteboard(toast.editedText) },
            )
        is ThreadMessageMutationToast.Edit ->
            when (val edit = toast.toast) {
                is ThreadMessageEditToast.Expired -> bridge.toast(Res.string.message_edit_expired_toast.format(edit.minutes).resolve())
                ThreadMessageEditToast.LimitReached -> bridge.toast(Res.string.message_edit_limit_toast.format(MESSAGE_EDIT_MAX_EDITS).resolve())
                ThreadMessageEditToast.Unavailable -> bridge.toast(Res.string.message_edit_unavailable.desc().resolve())
                ThreadMessageEditToast.ReadOnly -> bridge.toast(Res.string.message_edit_read_only.desc().resolve())
                ThreadMessageEditToast.StartFailed ->
                    bridge.errorToast(Res.string.message_edit_start_failed.desc().resolve(), reason = toast.error?.serverMessage, traceId = toast.error?.traceId)
                ThreadMessageEditToast.SaveFailed ->
                    bridge.errorToast(Res.string.message_edit_failed.desc().resolve(), reason = toast.error?.serverMessage, traceId = toast.error?.traceId)
            }
    }
}

internal const val ThreadMessageEditBarTag = "message-edit-bar"
internal const val ThreadMessageEditCancelTag = "message-edit-cancel"
internal const val ThreadMessageEditLoadingTag = "message-edit-loading"
internal const val ThreadMessageEditConflictViewTag = "message-edit-conflict-view"
internal const val ThreadMessageEditConflictOverwriteTag = "message-edit-conflict-overwrite"
internal const val ThreadMessageComposerNoticeTag = "message-edit-composer-notice"
internal const val ThreadMessageDeleteDialogTag = "message-delete-dialog"
internal const val ThreadMessageDeleteConfirmTag = "message-delete-confirm"
internal const val ThreadMessageEditedMarkerTag = "message-edited-marker"

/**
 * Above the composer (design b, phone): while editing, 「正在编辑」 with the original's first line
 * and ×; the two-device conflict line with 「看看现在的版本」 / 「用我的覆盖」; the 429 line. After
 * an edit ended without saving, the hint line saying why the text is in the composer.
 */
@Composable
internal fun ThreadMessageEditAccessory(host: ThreadMessageMutationHost, modifier: Modifier = Modifier) {
    val session by host.editSession.collectAsState()
    val notice by host.composerNotice.collectAsState()
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val current = session
    if (current != null) {
        Column(
            modifier.fillMaxWidth().testTag(ThreadMessageEditBarTag),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(colors.infoSoft, RoundedCornerShape(RaftRadius.Chip))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (current.loading) {
                    // Fetching the current text and version (`GET /api/messages/:id/edit`).
                    RaftSpinner(Modifier.testTag(ThreadMessageEditLoadingTag), size = RaftSpinnerSize.Xs)
                } else {
                    RaftGlyphIcon(RaftGlyph.Pencil, size = 12.dp, color = colors.foreground)
                }
                RaftText(
                    stringResource(Res.string.message_editing_label),
                    style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                    maxLines = 1,
                )
                RaftText(
                    current.originalBody.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(),
                    Modifier.weight(1f),
                    style = typography.caption,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val cancel = stringResource(Res.string.message_editing_cancel)
                val source = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .size(16.dp)
                        .semantics { contentDescription = cancel }
                        .raftTouchTarget(enabled = !current.saving, interactionSource = source, onClick = host::cancelEdit)
                        .raftClickable(
                            onClick = host::cancelEdit,
                            enabled = !current.saving,
                            shape = CircleShape,
                            tier = RaftHoverTier.Subtle,
                            interactionSource = source,
                        )
                        .testTag(ThreadMessageEditCancelTag),
                    contentAlignment = Alignment.Center,
                ) {
                    RaftGlyphIcon(RaftGlyph.X, size = 12.dp, color = colors.foregroundMuted)
                }
            }
            current.conflict?.let {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftText(stringResource(Res.string.message_edit_conflict), style = typography.footnote, color = colors.foreground)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RaftButton(
                            text = stringResource(Res.string.message_edit_conflict_view_current),
                            onClick = host::viewCurrentVersion,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag(ThreadMessageEditConflictViewTag),
                        )
                        RaftButton(
                            text = stringResource(Res.string.message_edit_conflict_overwrite),
                            onClick = { host.overwriteWithMine() },
                            size = RaftButtonSize.Md,
                            loading = current.saving,
                            modifier = Modifier.testTag(ThreadMessageEditConflictOverwriteTag),
                        )
                    }
                }
            }
            current.rateLimitedSeconds?.let { seconds ->
                RaftText(
                    stringResource(Res.string.message_edit_rate_limited, seconds),
                    style = typography.footnote,
                    color = colors.foregroundMuted,
                )
            }
        }
        return
    }
    val shown = notice ?: return
    Row(
        modifier.fillMaxWidth().testTag(ThreadMessageComposerNoticeTag),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RaftText(
            threadMessageComposerNoticeText(shown),
            Modifier.weight(1f),
            style = typography.footnote,
            color = colors.foregroundMuted,
        )
        val close = stringResource(Res.string.common_close)
        val source = remember { MutableInteractionSource() }
        Box(
            Modifier
                .size(16.dp)
                .semantics { contentDescription = close }
                .raftTouchTarget(enabled = true, interactionSource = source, onClick = host::dismissComposerNotice)
                .raftClickable(onClick = host::dismissComposerNotice, shape = CircleShape, tier = RaftHoverTier.Subtle, interactionSource = source),
            contentAlignment = Alignment.Center,
        ) {
            RaftGlyphIcon(RaftGlyph.X, size = 12.dp, color = colors.foregroundMuted)
        }
    }
}

@Composable
private fun threadMessageComposerNoticeText(notice: ThreadMessageComposerNotice): String =
    when (notice) {
        is ThreadMessageComposerNotice.EditExpired -> stringResource(Res.string.message_edit_expired_notice, notice.minutes)
        ThreadMessageComposerNotice.EditLimitReached -> stringResource(Res.string.message_edit_limit_notice, MESSAGE_EDIT_MAX_EDITS)
        ThreadMessageComposerNotice.DeletedElsewhere -> stringResource(Res.string.message_edit_deleted_elsewhere_notice)
        ThreadMessageComposerNotice.NotSaved -> stringResource(Res.string.message_edit_not_saved_notice)
    }

/**
 * The delete confirm (design c): both choices as radios, "for everyone" chosen, when the author's
 * window is open; otherwise just the one choice, said in the title. Cancel first, Delete in red.
 */
@Composable
internal fun ThreadMessageDeleteDialog(host: ThreadMessageMutationHost) {
    val request by host.deleteRequest.collectAsState()
    val current = request ?: return
    val forEveryone = ThreadMessageDeleteChoice.ForEveryone in current.choices
    val forMe = ThreadMessageDeleteChoice.ForMe in current.choices
    val title =
        if (!forEveryone && forMe) stringResource(Res.string.message_delete_for_me_title) else stringResource(Res.string.message_delete_title)
    RaftDialog(
        onDismissRequest = host::dismissDelete,
        title = title,
        modifier = Modifier.testTag(ThreadMessageDeleteDialogTag),
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = !current.working,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = host::dismissDelete,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !current.working,
            )
            RaftButton(
                text = stringResource(Res.string.common_delete),
                onClick = host::confirmDelete,
                variant = RaftButtonVariant.Danger,
                size = RaftButtonSize.Lg,
                loading = current.working,
                modifier = Modifier.testTag(ThreadMessageDeleteConfirmTag),
            )
        },
    ) {
        val everyoneBody = stringResource(Res.string.message_delete_for_everyone_body, current.authorName)
        when {
            forEveryone && forMe ->
                RaftRadioGroup {
                    RaftRadioRow(
                        label = stringResource(Res.string.message_delete_for_everyone),
                        description = everyoneBody,
                        selected = current.selected == ThreadMessageDeleteChoice.ForEveryone,
                        onClick = { host.selectDeleteChoice(ThreadMessageDeleteChoice.ForEveryone) },
                        enabled = !current.working,
                    )
                    RaftRadioRow(
                        label = stringResource(Res.string.message_delete_for_me),
                        description = stringResource(Res.string.message_delete_for_me_body),
                        selected = current.selected == ThreadMessageDeleteChoice.ForMe,
                        onClick = { host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe) },
                        enabled = !current.working,
                    )
                }
            forEveryone ->
                RaftText(everyoneBody, style = RaftTheme.typography.subhead, color = RaftTheme.colors.foregroundMuted)
            else ->
                RaftText(
                    stringResource(Res.string.message_delete_for_me_only_body),
                    style = RaftTheme.typography.subhead,
                    color = RaftTheme.colors.foregroundMuted,
                )
        }
    }
}

/**
 * 「（已编辑）」 after an edited message's text (design a); a tap shows 「（编辑于 …）」 instead.
 * Nothing without a host (flag off) or when the message isn't edited.
 */
@Composable
internal fun ThreadMessageEditedMarker(message: RaftThreadMessageItem, textStyle: TextStyle, modifier: Modifier = Modifier) {
    val enabled = LocalThreadMessageMutationHost.current != null
    if (!threadMessageShowsEditedMarker(message, enabled)) return
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val text =
        if (expanded) {
            stringResource(Res.string.message_edited_at, raftRelativeTimestampLabel(message.editedAt, clampFuture = true))
        } else {
            stringResource(Res.string.message_edited_marker)
        }
    RaftText(
        text,
        modifier
            .testTag(ThreadMessageEditedMarkerTag)
            .raftClickable(onClick = { expanded = !expanded }, tier = RaftHoverTier.Subtle),
        style = textStyle,
        color = RaftTheme.colors.foregroundHint,
    )
}

/** Whether [messageId] is the message under the page's open edit (its row is tinted). */
@Composable
internal fun threadMessageBeingEdited(messageId: String): Boolean {
    val host = LocalThreadMessageMutationHost.current ?: return false
    val session by host.editSession.collectAsState()
    return session?.messageId == messageId
}
