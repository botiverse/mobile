package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.IM_BRIDGE_PROVIDER_FEISHU
import build.raft.app.data.IM_BRIDGE_PROVIDER_SLACK
import build.raft.app.data.ImBridgeChannelProvider
import build.raft.app.data.ImBridgeChannelUnusableReason
import build.raft.app.data.ImBridgeLink
import build.raft.app.data.ImBridgeLinkStatus
import build.raft.app.model.ChannelId
import build.raft.app.resources.*
import build.raft.app.settings.ImBridgeConnectionSection
import build.raft.designsystem.components.LocalRaftListRowInks
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftChoiceList
import build.raft.designsystem.components.RaftChoiceListItem
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSelect
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CoroutineScope

// Unified IM bridge row and dialog for Channel Settings (`botiverse/slock` `origin/staging` `caa599f52`:
// `ChannelImBridgeRow.tsx`, `ImBridgeLinkDialog.tsx`, `ImBridgeConversationPicker.tsx`).

internal const val CHANNEL_IM_BRIDGE_ROW_TAG = "channel-settings-im-bridge"
internal const val CHANNEL_IM_BRIDGE_OPEN_TAG = "channel-settings-im-bridge-open"
internal const val CHANNEL_IM_BRIDGE_BADGE_TAG = "channel-settings-im-bridge-badge"
internal const val CHANNEL_IM_BRIDGE_REASON_TAG = "channel-settings-im-bridge-reason"
internal const val IM_BRIDGE_DIALOG_TAG = "im-bridge-link-dialog"
internal const val IM_BRIDGE_DIALOG_PROVIDER_TAG = "im-bridge-dialog-provider"
internal const val IM_BRIDGE_DIALOG_CONVERSATIONS_TAG = "im-bridge-dialog-conversations"
internal const val IM_BRIDGE_DIALOG_SUBMIT_TAG = "im-bridge-dialog-submit"
internal const val IM_BRIDGE_DIALOG_CLOSE_TAG = "im-bridge-dialog-close"
internal const val IM_BRIDGE_DIALOG_PAUSE_RESUME_TAG = "im-bridge-dialog-pause-resume"
internal const val IM_BRIDGE_DIALOG_DISCONNECT_TAG = "im-bridge-dialog-disconnect"
internal const val IM_BRIDGE_DIALOG_CONFIRM_ACCESS_TAG = "im-bridge-dialog-confirm-access"
internal const val IM_BRIDGE_DIALOG_SAVED_TAG = "im-bridge-dialog-saved"
internal const val IM_BRIDGE_DIALOG_FEISHU_NOTES_TAG = "im-bridge-dialog-feishu-notes"

@Composable
internal fun ImBridgeProviderIcon(
    provider: String,
    size: Dp = 14.dp,
) {
    val icon =
        when (provider) {
            IM_BRIDGE_PROVIDER_SLACK -> RaftLucideIconName.SlackChannel
            IM_BRIDGE_PROVIDER_FEISHU -> RaftLucideIconName.FeishuChannel
            else -> RaftLucideIconName.ArrowLeftRight
        }
    RaftLucideIcon(
        name = icon,
        modifier = Modifier.size(size),
        color = raftArgbHex(LocalRaftContentColor.current),
    )
}

/**
 * Channel settings' single "IM bridge" row (`ChannelImBridgeRow.tsx`):
 * - Failed read (managers only): Retry button.
 * - Unlinked (managers only): either "Not connected" + Connect, or "Connect {provider(s)} in
 *   Settings › IM bridges first." + Open settings when no provider is connected yet.
 * - Linked (members and managers): provider icon + "{Provider} · {Remote}", optional status badge,
 *   inline step button (managers only, excluding Change/Disconnect), reason line (with
 *   "· An owner or admin can fix it" for members when manager action is needed), stale/change
 *   notice, and Change button (managers only).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChannelImBridgeRow(
    state: ChannelImBridgeRowUiState,
    canManageHint: Boolean,
    disabled: Boolean,
    divider: Boolean,
    onRetry: () -> Unit,
    onOpenDialog: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenConnection: (provider: String, section: ImBridgeConnectionSection?) -> Unit,
    onRunStep: (ImBridgeLinkAction, ImBridgeLink) -> Unit,
) {
    if (!state.isRowShown(canManageHint)) return

    val title = stringResource(Res.string.im_bridges_channel_title)
    if (state.loadState is ChannelImBridgeLoadState.Failed) {
        RaftListRow(
            title = title,
            modifier = Modifier.testTag(CHANNEL_IM_BRIDGE_ROW_TAG),
            variant = RaftListRowVariant.Plain,
            divider = divider,
            description = stringResource(Res.string.im_bridges_dialog_load_failed),
            wrapDescription = true,
            trailing = {
                RaftButton(
                    text = stringResource(Res.string.im_bridges_retry),
                    onClick = onRetry,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                )
            },
        )
        return
    }

    val channel = state.channel ?: return
    val link = state.effectiveLink
    val providers = channel.providers
    val offer = channelImBridgeOffer(providers)

    if (link == null) {
        RaftListRow(
            title = title,
            modifier = Modifier.testTag(CHANNEL_IM_BRIDGE_ROW_TAG),
            variant = RaftListRowVariant.Plain,
            divider = divider,
            description =
                if (offer.noneConnected) {
                    imBridgeConnectFirstText(offer.connectable)
                } else {
                    stringResource(Res.string.im_bridges_channel_not_connected)
                },
            wrapDescription = true,
            trailing = {
                RaftButton(
                    text =
                        stringResource(
                            if (offer.noneConnected) {
                                Res.string.im_bridges_channel_open_settings
                            } else {
                                Res.string.im_bridges_channel_connect
                            }
                        ),
                    onClick = if (offer.noneConnected) onOpenSettings else onOpenDialog,
                    modifier = Modifier.testTag(CHANNEL_IM_BRIDGE_OPEN_TAG),
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    enabled = !disabled,
                )
            },
        )
        return
    }

    val canManage = channel.canManage
    val providerEntry = providers.firstOrNull { it.id == link.provider }
    val pausable = providerEntry?.capabilities?.pausable == true
    val display = imBridgeLinkDisplay(link, pausable = pausable)
    // "Change" and "Disconnect" live in the dialog behind the row's Change button, never a second button.
    val step =
        display.action?.takeIf {
            it != ImBridgeLinkAction.Change && it != ImBridgeLinkAction.Disconnect
        }
    val providerName = imBridgeProviderName(link.provider, providerEntry?.displayName)
    val remoteText = imBridgeRemoteLabel(link.provider, link.remoteConversation.name, providerEntry?.displayName)
    val reasonText = display.reason?.let { imBridgeReasonText(it, link.provider, link.remoteConversation.name, providerEntry?.displayName) }
    val managerSuffix =
        if (!canManage && display.needsManager) {
            stringResource(Res.string.im_bridges_reason_manager_can_fix)
        } else {
            null
        }
    val reasonLine =
        when {
            reasonText != null && managerSuffix != null ->
                stringResource(Res.string.im_bridges_reason_with_suffix, reasonText.trimEnd('.', '。'), managerSuffix)
            else -> reasonText ?: managerSuffix
        }
    val colors = RaftTheme.colors

    RaftListRow(
        title = title,
        modifier = Modifier.testTag(CHANNEL_IM_BRIDGE_ROW_TAG),
        variant = RaftListRowVariant.Plain,
        divider = divider,
        alignTop = true,
        subtitleContent = {
            val inks = LocalRaftListRowInks.current
            val secondaryColor = inks?.ink2 ?: colors.foregroundMuted
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ImBridgeProviderIcon(provider = link.provider, size = 14.dp)
                    RaftText(
                        text = remoteText,
                        style = RaftTheme.typography.callout,
                        color = secondaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (display.badge != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            RaftBadge(
                                text = stringResource(display.badge.labelRes),
                                appearance = RaftBadgeAppearance.Soft,
                                variant = display.badge.variant,
                                modifier = Modifier.testTag(CHANNEL_IM_BRIDGE_BADGE_TAG),
                            )
                            if (canManage && step != null) {
                                RaftButton(
                                    text = imBridgeActionLabel(step, providerName),
                                    onClick = {
                                        if (step == ImBridgeLinkAction.OpenConnection) {
                                            onOpenConnection(link.provider, null)
                                        } else {
                                            onRunStep(step, link)
                                        }
                                    },
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Compact,
                                    enabled = !disabled && !state.stale && !state.busy,
                                    modifier = Modifier.testTag("channel-settings-im-bridge-step-${step.name.lowercase()}"),
                                )
                            }
                        }
                        if (reasonLine != null) {
                            RaftText(
                                text = reasonLine,
                                style = RaftTheme.typography.callout,
                                color = secondaryColor,
                                modifier = Modifier.testTag(CHANNEL_IM_BRIDGE_REASON_TAG),
                            )
                        }
                    }
                }
                if (state.stale) {
                    val unreadNotice =
                        (state.notice as? ImBridgeLinkChangeNotice.Unread)
                            ?: ImBridgeLinkChangeNotice.Unread(changed = false)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        RaftText(
                            text = imBridgeRowNoticeText(unreadNotice),
                            style = RaftTheme.typography.callout,
                            color = colors.warningStrong,
                            modifier = Modifier.testTag("channel-settings-im-bridge-notice-unread"),
                        )
                        RaftButton(
                            text = stringResource(Res.string.im_bridges_retry),
                            onClick = onRetry,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Compact,
                        )
                    }
                } else {
                    val rowNotice = state.notice?.takeIf { it !is ImBridgeLinkChangeNotice.Unread }
                    if (rowNotice != null) {
                        RaftText(
                            text = imBridgeRowNoticeText(rowNotice),
                            style = RaftTheme.typography.callout,
                            color = colors.warningStrong,
                            modifier = Modifier.testTag("channel-settings-im-bridge-notice"),
                        )
                    }
                }
            }
        },
        trailing =
            if (canManage) {
                {
                    RaftButton(
                        text = stringResource(Res.string.im_bridges_action_change),
                        onClick = onOpenDialog,
                        modifier = Modifier.testTag(CHANNEL_IM_BRIDGE_OPEN_TAG),
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        enabled = !disabled,
                    )
                }
            } else {
                null
            },
    )
}

/**
 * Channel settings' unified IM bridge dialog (`ImBridgeLinkDialog.tsx`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChannelImBridgeLinkDialog(
    channelId: ChannelId,
    channelLabel: String,
    createController: (CoroutineScope) -> ImBridgeLinkDialogController,
    onClose: () -> Unit,
    onOpenConnection: (provider: String, section: ImBridgeConnectionSection?) -> Unit,
    onLinkedToast: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentCreateController by rememberUpdatedState(createController)
    val currentOnClose by rememberUpdatedState(onClose)
    val currentOnOpenConnection by rememberUpdatedState(onOpenConnection)
    val currentOnLinkedToast by rememberUpdatedState(onLinkedToast)
    // Keyed by channelId (matching web `<LinkDialogContent key={channelId}>`) so parent recompositions
    // never recreate the controller or drop in-progress selections / notices.
    val controller = remember(channelId, scope) { currentCreateController(scope) }
    DisposableEffect(controller) { onDispose { controller.clear() } }
    val state by controller.state.collectAsState()

    LaunchedEffect(state.effect) {
        when (val effect = state.effect) {
            ImBridgeDialogEffect.Close -> {
                controller.consumeEffect()
                currentOnClose()
            }
            is ImBridgeDialogEffect.LinkedAndClose -> {
                currentOnLinkedToast(resolveImBridgeLinkedToast(channelLabel, effect.provider, effect.remoteName))
                controller.consumeEffect()
                currentOnClose()
            }
            null -> Unit
        }
    }

    val link = state.link
    val sole = state.sole
    val title =
        when {
            link != null && sole != null ->
                when (sole.id) {
                    IM_BRIDGE_PROVIDER_SLACK ->
                        stringResource(Res.string.im_bridges_dialog_change_title_slack, channelLabel)
                    IM_BRIDGE_PROVIDER_FEISHU ->
                        stringResource(Res.string.im_bridges_dialog_change_title_feishu, channelLabel)
                    else -> stringResource(Res.string.im_bridges_dialog_change_title, channelLabel)
                }
            link != null -> stringResource(Res.string.im_bridges_dialog_change_title, channelLabel)
            sole != null ->
                stringResource(
                    Res.string.im_bridges_dialog_connect_title_to,
                    channelLabel,
                    imBridgeProviderName(sole.id, sole.displayName),
                )
            else -> stringResource(Res.string.im_bridges_dialog_connect_title, channelLabel)
        }
    val lead =
        if (sole != null) {
            when (sole.id) {
                IM_BRIDGE_PROVIDER_SLACK -> stringResource(Res.string.im_bridges_dialog_lead_slack)
                IM_BRIDGE_PROVIDER_FEISHU -> stringResource(Res.string.im_bridges_dialog_lead_feishu)
                else -> stringResource(Res.string.im_bridges_dialog_lead)
            }
        } else {
            stringResource(Res.string.im_bridges_dialog_lead)
        }

    val closeAllowed = state.busy != ImBridgeDialogBusy.Save
    val openConnectionAndClose: (String, ImBridgeConnectionSection?) -> Unit = { provider, section ->
        currentOnClose()
        currentOnOpenConnection(provider, section)
    }

    RaftDesignSystemTheme {
        RaftDialog(
            onDismissRequest = { if (closeAllowed) onClose() },
            title = title,
            description = lead,
            modifier = Modifier.testTag(IM_BRIDGE_DIALOG_TAG),
            size = RaftDialogSize.Md,
            dismissOnClickOutside = closeAllowed,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                if (state.saved != null || state.readOnly) {
                    RaftButton(
                        text = stringResource(Res.string.common_close),
                        onClick = onClose,
                        modifier = Modifier.testTag(IM_BRIDGE_DIALOG_CLOSE_TAG),
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Lg,
                    )
                } else {
                    RaftButton(
                        text = stringResource(Res.string.common_cancel),
                        onClick = onClose,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Lg,
                        enabled = closeAllowed,
                    )
                    RaftButton(
                        text =
                            stringResource(
                                if (link != null) Res.string.im_bridges_dialog_save else Res.string.im_bridges_dialog_connect
                            ),
                        onClick = controller::submit,
                        modifier = Modifier.testTag(IM_BRIDGE_DIALOG_SUBMIT_TAG),
                        variant = RaftButtonVariant.Primary,
                        size = RaftButtonSize.Lg,
                        enabled = state.canSubmit && (state.busy == null || state.busy == ImBridgeDialogBusy.Save),
                        loading = state.busy == ImBridgeDialogBusy.Save,
                        loadingLabel = stringResource(Res.string.im_bridges_dialog_connecting),
                    )
                }
            },
        ) {
            ImBridgeDialogNoticeBanner(
                state = state,
                onReadAgain = controller::readAgain,
                onConfirmAccess = { provider ->
                    openConnectionAndClose(provider, ImBridgeConnectionSection.GroupMsgStatement)
                },
            )

            val savedWaiting = state.saved
            when {
                state.loadState is ChannelImBridgeLoadState.Loading -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        RaftSpinner(size = RaftSpinnerSize.Md)
                    }
                }
                state.loadState is ChannelImBridgeLoadState.Failed -> {
                    RaftBanner(
                        description = stringResource(Res.string.im_bridges_dialog_load_failed),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Md,
                        action = {
                            RaftButton(
                                text = stringResource(Res.string.im_bridges_retry),
                                onClick = controller::readAgain,
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                            )
                        },
                    )
                }
                state.readOnly -> {
                    RaftText(
                        text = stringResource(Res.string.im_bridges_read_only),
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                }
                savedWaiting != null -> {
                    ImBridgeSavedWaitingBanner(
                        channelLabel = channelLabel,
                        saved = savedWaiting,
                        busy = state.busy != null,
                        disabled = state.held,
                        onStep = { action, target ->
                            if (action == ImBridgeLinkAction.OpenConnection) {
                                openConnectionAndClose(target.provider, null)
                            } else {
                                controller.runSavedStep(action, target)
                            }
                        },
                    )
                }
                else -> {
                    state.pending?.let { pending ->
                        ImBridgeSavedWaitingBanner(
                            channelLabel = channelLabel,
                            saved = pending,
                            busy = state.busy != null,
                            disabled = state.held,
                            onStep = { action, target ->
                                if (action == ImBridgeLinkAction.OpenConnection) {
                                    openConnectionAndClose(target.provider, null)
                                } else {
                                    controller.runSavedStep(action, target)
                                }
                            },
                        )
                    }
                    ImBridgeConversationPickerSection(
                        state = state,
                        disabled = state.busy != null || state.held,
                        onChooseProvider = controller::chooseProvider,
                        onChooseConversation = controller::chooseConversation,
                        onOpenConnection = { provider -> openConnectionAndClose(provider, null) },
                        onRetryList = controller::retryConversations,
                    )
                }
            }

            if (link != null && state.saved == null && !state.readOnly && state.loadState is ChannelImBridgeLoadState.Ready) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RaftSectionEyebrow(text = stringResource(Res.string.im_bridges_dialog_actions))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.pausable) {
                            RaftButton(
                                text =
                                    stringResource(
                                        if (link.status == ImBridgeLinkStatus.Paused) {
                                            Res.string.im_bridges_dialog_resume_sync
                                        } else {
                                            Res.string.im_bridges_dialog_pause_sync
                                        }
                                    ),
                                onClick = controller::togglePauseOrResume,
                                modifier = Modifier.testTag(IM_BRIDGE_DIALOG_PAUSE_RESUME_TAG),
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                enabled = state.busy == null && !state.held,
                                loading = state.busy == ImBridgeDialogBusy.Pause || state.busy == ImBridgeDialogBusy.Resume,
                            )
                        }
                        RaftButton(
                            text = stringResource(Res.string.im_bridges_action_disconnect),
                            onClick = { controller.askDisconnect(link) },
                            modifier = Modifier.testTag(IM_BRIDGE_DIALOG_DISCONNECT_TAG),
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            enabled = state.busy == null && !state.held,
                        )
                    }
                }
            }
        }

        val unknownRemote = stringResource(Res.string.im_bridges_remote_unknown)
        state.confirmingReplace?.let { replacing ->
            val oldLabel = imBridgeConversationLabel(replacing.seen.provider, replacing.seen.remoteConversation.name, unknownRemote)
            RaftDialog(
                onDismissRequest = controller::dismissReplaceConfirm,
                title = stringResource(Res.string.im_bridges_dialog_replace_title, oldLabel, replacing.label),
                description = stringResource(Res.string.im_bridges_dialog_replace_body, channelLabel, oldLabel),
                size = RaftDialogSize.Sm,
                dismissOnClickOutside = false,
                closeLabel = stringResource(Res.string.common_close),
                footer = {
                    RaftButton(
                        text = stringResource(Res.string.common_cancel),
                        onClick = controller::dismissReplaceConfirm,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Lg,
                    )
                    RaftButton(
                        text = stringResource(Res.string.im_bridges_dialog_replace_confirm),
                        onClick = controller::confirmReplace,
                        variant = RaftButtonVariant.Warning,
                        size = RaftButtonSize.Lg,
                    )
                },
            )
        }

        state.confirmingDisconnect?.let { target ->
            val remoteLabel = imBridgeConversationLabel(target.provider, target.remoteConversation.name, unknownRemote)
            val disconnecting = state.busy == ImBridgeDialogBusy.Disconnect
            RaftDialog(
                onDismissRequest = controller::dismissDisconnectConfirm,
                title = stringResource(Res.string.im_bridges_disconnect_link_title, channelLabel, remoteLabel),
                description = stringResource(Res.string.im_bridges_disconnect_link_body),
                size = RaftDialogSize.Sm,
                dismissOnClickOutside = false,
                closeLabel = stringResource(Res.string.common_close),
                footer = {
                    RaftButton(
                        text = stringResource(Res.string.common_cancel),
                        onClick = controller::dismissDisconnectConfirm,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Lg,
                        enabled = !disconnecting,
                    )
                    RaftButton(
                        text = stringResource(Res.string.im_bridges_action_disconnect),
                        onClick = controller::confirmDisconnect,
                        variant = RaftButtonVariant.Warning,
                        size = RaftButtonSize.Lg,
                        loading = disconnecting,
                        loadingLabel = stringResource(Res.string.im_bridges_disconnecting),
                    )
                },
            )
        }
    }
}

@Composable
private fun ImBridgeDialogNoticeBanner(
    state: ImBridgeLinkDialogUiState,
    onReadAgain: () -> Unit,
    onConfirmAccess: (String) -> Unit,
) {
    if (state.stale && state.loadState is ChannelImBridgeLoadState.Ready) {
        RaftBanner(
            description =
                stringResource(
                    if (state.notice is ImBridgeDialogNotice.Changed) {
                        Res.string.im_bridges_notice_link_changed_unread
                    } else {
                        Res.string.im_bridges_notice_unread
                    }
                ),
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Sm,
            action = {
                RaftButton(
                    text = stringResource(Res.string.im_bridges_retry),
                    onClick = onReadAgain,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                )
            },
        )
        return
    }
    when (val notice = state.notice) {
        null -> Unit
        is ImBridgeDialogNotice.ConnectionChanged -> {
            // Only while the updated provider is currently chosen (peng, Kirby).
            if (state.selectedProvider?.id == notice.provider) {
                RaftBanner(
                    description = stringResource(Res.string.im_bridges_notice_feishu_connection_changed),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    action = {
                        RaftButton(
                            text = stringResource(Res.string.im_bridges_notice_confirm_access),
                            onClick = { onConfirmAccess(notice.provider) },
                            modifier = Modifier.testTag(IM_BRIDGE_DIALOG_CONFIRM_ACCESS_TAG),
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    },
                )
            }
        }
        is ImBridgeDialogNotice.Taken -> {
            RaftBanner(
                description = stringResource(Res.string.im_bridges_notice_conversation_taken, notice.label),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
            )
        }
        ImBridgeDialogNotice.Unavailable -> {
            val isSlack = state.selectedProvider?.id == IM_BRIDGE_PROVIDER_SLACK
            RaftBanner(
                description =
                    stringResource(
                        if (isSlack) {
                            Res.string.im_bridges_notice_conversation_unavailable_channel
                        } else {
                            Res.string.im_bridges_notice_conversation_unavailable_group
                        }
                    ),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
            )
        }
        ImBridgeDialogNotice.Changed -> {
            RaftBanner(
                description = stringResource(Res.string.im_bridges_notice_link_changed),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
            )
        }
        ImBridgeDialogNotice.Failed -> {
            RaftBanner(
                description = stringResource(Res.string.im_bridges_notice_failed),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
            )
        }
    }
}

@Composable
private fun ImBridgeSavedWaitingBanner(
    channelLabel: String,
    saved: ImBridgeSavedWaiting,
    busy: Boolean,
    disabled: Boolean,
    onStep: (ImBridgeLinkAction, ImBridgeLink) -> Unit,
) {
    val link = saved.link
    val waitingReason = saved.waitingReason
    val display = imBridgeWaitingDisplay(waitingReason)
    val providerName = imBridgeProviderName(link.provider)
    val unknownRemote = stringResource(Res.string.im_bridges_remote_unknown)
    val remoteDisplay = imBridgeConversationLabel(link.provider, link.remoteConversation.name, unknownRemote)
    val waitingOnConnection = display.group == 2
    val lead =
        if (link.provider == IM_BRIDGE_PROVIDER_SLACK) {
            stringResource(
                if (waitingOnConnection) {
                    Res.string.im_bridges_dialog_saved_slack_needs_connection
                } else {
                    Res.string.im_bridges_dialog_saved_slack
                },
                channelLabel,
                remoteDisplay,
            )
        } else {
            stringResource(
                if (waitingOnConnection) {
                    Res.string.im_bridges_dialog_saved_feishu_needs_connection
                } else {
                    Res.string.im_bridges_dialog_saved_feishu
                },
                channelLabel,
                remoteDisplay,
            )
        }
    val reason =
        when {
            waitingOnConnection -> null
            waitingReason == "authorization_unverified" && link.provider == IM_BRIDGE_PROVIDER_SLACK ->
                stringResource(Res.string.im_bridges_dialog_authorization_unverified)
            display.reason != null -> imBridgeReasonText(display.reason, link.provider, link.remoteConversation.name)
            else -> null
        }
    val message =
        if (reason != null) {
            stringResource(Res.string.im_bridges_dialog_saved_with, lead, reason)
        } else {
            lead
        }
    RaftBanner(
        description = message,
        status = RaftBannerStatus.Warning,
        size = RaftBannerSize.Md,
        modifier = Modifier.testTag(IM_BRIDGE_DIALOG_SAVED_TAG),
        action = {
            RaftButton(
                text = imBridgeActionLabel(display.action, providerName),
                onClick = { onStep(display.action, link) },
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                enabled = !disabled && !busy,
                loading = busy,
            )
        },
    )
}

@Composable
private fun ImBridgeConversationPickerSection(
    state: ImBridgeLinkDialogUiState,
    disabled: Boolean,
    onChooseProvider: (String) -> Unit,
    onChooseConversation: (String, String) -> Unit,
    onOpenConnection: (String) -> Unit,
    onRetryList: () -> Unit,
) {
    val offered = state.offered
    val provider = state.selectedProvider

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Only show provider chooser when more than one provider is offered (hide on single-provider servers).
        if (offered.size > 1) {
            val providerLabels =
                offered.associate { entry ->
                    val name = imBridgeProviderName(entry.id, entry.displayName)
                    val accountName = entry.accountName?.takeIf { it.isNotBlank() }
                    val withAccount =
                        if (accountName != null) {
                            stringResource(Res.string.im_bridges_dialog_provider_account, name, accountName)
                        } else {
                            name
                        }
                    val full =
                        if (entry.unusableReason == ImBridgeChannelUnusableReason.NeedsAttention) {
                            stringResource(Res.string.im_bridges_dialog_provider_needs_attention, withAccount)
                        } else {
                            withAccount
                        }
                    entry.id to full
                }
            RaftField(
                label = stringResource(Res.string.im_bridges_dialog_im),
                enabled = !disabled,
            ) {
                RaftSelect(
                    value = provider?.id,
                    options = offered.map { it.id },
                    onValueChange = onChooseProvider,
                    optionLabel = { id -> providerLabels[id] ?: id },
                    modifier = Modifier.fillMaxWidth().testTag(IM_BRIDGE_DIALOG_PROVIDER_TAG),
                    enabled = !disabled,
                    optionLeadingIcon = { id -> { ImBridgeProviderIcon(provider = id, size = 16.dp) } },
                )
            }
        }

        if (provider != null) {
            ImBridgeProviderConversationsList(
                provider = provider,
                selectedConversationId = state.selectedConversationId,
                conversationsState = state.conversationsState,
                needsAttention = state.providerNeedsAttention,
                disabled = disabled,
                onChooseConversation = onChooseConversation,
                onOpenConnection = { onOpenConnection(provider.id) },
                onRetryList = onRetryList,
            )
        }
    }
}

@Composable
private fun ImBridgeProviderConversationsList(
    provider: ImBridgeChannelProvider,
    selectedConversationId: String?,
    conversationsState: ImBridgeConversationsLoadState,
    needsAttention: Boolean,
    disabled: Boolean,
    onChooseConversation: (String, String) -> Unit,
    onOpenConnection: () -> Unit,
    onRetryList: () -> Unit,
) {
    val providerName = imBridgeProviderName(provider.id, provider.displayName)
    if (
        needsAttention ||
        conversationsState is ImBridgeConversationsLoadState.NeedsAttention ||
        (!provider.usable && provider.unusableReason == ImBridgeChannelUnusableReason.NeedsAttention)
    ) {
        val fixCopy =
            when (provider.id) {
                IM_BRIDGE_PROVIDER_SLACK -> stringResource(Res.string.im_bridges_dialog_fix_connection_slack)
                IM_BRIDGE_PROVIDER_FEISHU -> stringResource(Res.string.im_bridges_dialog_fix_connection_feishu)
                else -> stringResource(Res.string.im_bridges_dialog_fix_connection_other, providerName)
            }
        RaftBanner(
            description = fixCopy,
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Md,
            action = {
                RaftButton(
                    text = stringResource(Res.string.im_bridges_action_open_connection, providerName),
                    onClick = onOpenConnection,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                )
            },
        )
        return
    }

    if (!provider.usable || conversationsState is ImBridgeConversationsLoadState.Failed) {
        val failedCopy =
            when (provider.id) {
                IM_BRIDGE_PROVIDER_SLACK -> stringResource(Res.string.im_bridges_dialog_list_failed_slack)
                IM_BRIDGE_PROVIDER_FEISHU -> stringResource(Res.string.im_bridges_dialog_list_failed_feishu)
                else -> stringResource(Res.string.im_bridges_dialog_list_failed_other, providerName)
            }
        RaftBanner(
            description = failedCopy,
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Md,
            action = {
                RaftButton(
                    text = stringResource(Res.string.im_bridges_retry),
                    onClick = onRetryList,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                )
            },
        )
        return
    }

    if (conversationsState !is ImBridgeConversationsLoadState.Ready) {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
            contentAlignment = Alignment.Center,
        ) {
            RaftSpinner(size = RaftSpinnerSize.Md)
        }
        return
    }

    val items =
        conversationsState.conversations.map { conversation ->
            val label = imBridgeConversationLabel(provider.id, conversation.name, conversation.id)
            val unavailableCopy =
                if (!conversation.available) {
                    stringResource(imBridgeUnavailableConversationRes(provider.id, conversation.unavailableReason))
                } else {
                    null
                }
            RaftChoiceListItem(
                value = conversation.id,
                label = label,
                descriptions = unavailableCopy?.let { listOf(AnnotatedString(it)) } ?: emptyList(),
                enabled = conversation.available,
                searchText = label,
            )
        }
    val labelsById = items.associate { it.value to it.label }
    val searchPlaceholder =
        if (provider.id == IM_BRIDGE_PROVIDER_SLACK) {
            stringResource(Res.string.im_bridges_dialog_search_slack)
        } else {
            stringResource(Res.string.im_bridges_dialog_search_feishu)
        }
    val emptyLabel =
        when (provider.id) {
            IM_BRIDGE_PROVIDER_SLACK -> stringResource(Res.string.im_bridges_dialog_no_conversations_slack)
            IM_BRIDGE_PROVIDER_FEISHU -> stringResource(Res.string.im_bridges_dialog_no_conversations_feishu)
            else -> stringResource(Res.string.im_bridges_dialog_no_conversations_other, providerName)
        }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftChoiceList(
            items = items,
            value = selectedConversationId,
            onValueChange = { pickedId -> onChooseConversation(pickedId, labelsById[pickedId] ?: pickedId) },
            searchPlaceholder = searchPlaceholder,
            clearSearchLabel = stringResource(Res.string.im_bridges_picker_clear_search),
            noMatchLabel = stringResource(Res.string.im_bridges_picker_no_match),
            emptyLabel = emptyLabel,
            modifier = Modifier.fillMaxWidth().testTag(IM_BRIDGE_DIALOG_CONVERSATIONS_TAG),
            enabled = !disabled,
        )
        if (provider.id == IM_BRIDGE_PROVIDER_FEISHU) {
            Column(
                modifier = Modifier.fillMaxWidth().testTag(IM_BRIDGE_DIALOG_FEISHU_NOTES_TAG),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RaftText(
                    text = stringResource(Res.string.im_bridges_dialog_feishu_bot_groups_only),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
                RaftText(
                    text = stringResource(Res.string.im_bridges_dialog_feishu_group_msg_consequence),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
            }
        }
    }
}
