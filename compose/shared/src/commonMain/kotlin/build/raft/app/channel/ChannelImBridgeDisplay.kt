package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.IM_BRIDGE_PROVIDER_FEISHU
import build.raft.app.data.IM_BRIDGE_PROVIDER_SLACK
import build.raft.app.data.ImBridgeChannelProvider
import build.raft.app.data.ImBridgeChannelState
import build.raft.app.data.ImBridgeChannelUnusableReason
import build.raft.app.data.ImBridgeLink
import build.raft.app.data.ImBridgeLinkStatus
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadgeVariant
import org.jetbrains.compose.resources.StringResource

// Pure display & gating rules for Channel Settings' unified IM bridge row and dialog
// (`botiverse/slock` `origin/staging` `caa599f52`: `channelImBridgeRowShown.ts`,
// `imBridgeLinkDisplay.ts`, `imBridgeCopy.ts`, `imBridgeProviderDefinitions.ts`).

/** Read state of `GET /api/channels/:id/im-bridge` (`useChannelImBridge.ts`). */
internal sealed interface ChannelImBridgeLoadState {
    data object Loading : ChannelImBridgeLoadState

    data class Ready(val channel: ImBridgeChannelState) : ChannelImBridgeLoadState

    data object Failed : ChannelImBridgeLoadState
}

/** What an Enable or Try again answered for a link still waiting (`ImBridgeWaitingAnswer`). */
internal data class ImBridgeWaitingAnswer(
    val bindingId: String,
    val bindingEpoch: Long,
    val reason: String,
)

/** What the row says after a row-level action that did not complete cleanly (`ImBridgeLinkChangeNotice`). */
internal sealed interface ImBridgeLinkChangeNotice {
    data object Changed : ImBridgeLinkChangeNotice

    data class Unread(val changed: Boolean) : ImBridgeLinkChangeNotice

    data class Connection(val provider: String) : ImBridgeLinkChangeNotice

    data object Failed : ImBridgeLinkChangeNotice
}

/** What a channel's providers offer it (`channelImBridgeOffer`). */
internal data class ChannelImBridgeOffer(
    val offerable: Boolean,
    val connectable: List<ImBridgeChannelProvider>,
    val noneConnected: Boolean,
)

/**
 * Whether Channel Settings should read `GET /api/channels/:id/im-bridge`
 * (`EditChannelDialog.tsx` `imBridgeReadable`):
 * at least one IM provider flag enabled for this server, viewer is not a guest (and role is known),
 * channel is not archived, and channel is a regular public or private channel (never joint or DM).
 */
internal fun channelImBridgeReadable(
    channel: HomeChannelRow,
    enabledProviders: List<String>,
    serverRole: String?,
): Boolean {
    if (enabledProviders.isEmpty()) return false
    val role = serverRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    if (role == "guest") return false
    if (channel.archived || channelSettingsIsJoint(channel)) return false
    val type = channel.channelType?.trim()?.lowercase() ?: "channel"
    return type == "channel" || type == "private"
}

/** What a channel's providers offer it (`channelImBridgeOffer`). */
internal fun channelImBridgeOffer(providers: List<ImBridgeChannelProvider>): ChannelImBridgeOffer {
    val offerable =
        providers.any { provider ->
            provider.usable ||
                provider.unusableReason == ImBridgeChannelUnusableReason.NeedsAttention ||
                provider.unusableReason == ImBridgeChannelUnusableReason.Unavailable
        }
    val connectable =
        providers.filter { provider ->
            provider.unusableReason == ImBridgeChannelUnusableReason.NotConnected ||
                provider.unusableReason == ImBridgeChannelUnusableReason.SettingUp
        }
    return ChannelImBridgeOffer(
        offerable = offerable,
        connectable = connectable,
        noneConnected = !offerable && connectable.isNotEmpty(),
    )
}

/** Providers offered inside the link dialog (`ImBridgeLinkDialog.tsx` `offeredProviders`). */
internal fun offeredImBridgeProviders(providers: List<ImBridgeChannelProvider>): List<ImBridgeChannelProvider> =
    providers.filter { provider ->
        provider.usable ||
            provider.unusableReason == ImBridgeChannelUnusableReason.NeedsAttention ||
            provider.unusableReason == ImBridgeChannelUnusableReason.Unavailable
    }

/**
 * Whether Channel Settings draws the IM bridge row (`channelImBridgeRowShown.ts`):
 * - Loading: false (never draw a blank row or empty section while loading).
 * - Failed: only when [canManageHint] is true (members do not see failed reads).
 * - Ready: linked channel -> true for everyone; unlinked -> managers only when a provider is
 *   offerable or connectable in Settings.
 */
internal fun channelImBridgeRowShown(
    state: ChannelImBridgeLoadState,
    canManageHint: Boolean,
): Boolean =
    when (state) {
        ChannelImBridgeLoadState.Loading -> false
        ChannelImBridgeLoadState.Failed -> canManageHint
        is ChannelImBridgeLoadState.Ready -> {
            val channel = state.channel
            if (channel.link != null) {
                true
            } else if (!channel.canManage) {
                false
            } else {
                val offer = channelImBridgeOffer(channel.providers)
                offer.offerable || offer.noneConnected
            }
        }
    }

/** The one next step a row or saved banner offers (`ImBridgeLinkAction`). */
internal enum class ImBridgeLinkAction {
    Enable,
    Retry,
    OpenConnection,
    Change,
    Disconnect,
    Resume,
}

/** Status badge shown for a non-syncing link. */
internal data class ImBridgeLinkBadge(
    val labelRes: StringResource,
    val variant: RaftBadgeVariant,
)

/** Semantic reason shown under a non-syncing link or saved-waiting banner. */
internal enum class ImBridgeReasonKind {
    TryAgain,
    ConnectionNeedsAttention,
    SlackAppNotInChannel,
    FeishuBotNotInGroup,
    External,
    ChannelUnavailable,
    ManagerPaused,
    FeishuBotRemoved,
    SlackAppRemoved,
    FeishuGroupDisbanded,
    SlackChannelDeleted,
    SlackChannelArchived,
    Stuck,
}

internal data class ImBridgeWaitingDisplay(
    /** Group 1..5 matching `imBridgeLinkDisplay.ts`. */
    val group: Int,
    val reason: ImBridgeReasonKind?,
    val action: ImBridgeLinkAction,
)

internal data class ImBridgeLinkDisplay(
    val badge: ImBridgeLinkBadge?,
    val reason: ImBridgeReasonKind?,
    val action: ImBridgeLinkAction?,
    val needsManager: Boolean,
)

private val CONNECTION_WAITING_CODES: Set<String> =
    setOf(
        "provider_needs_attention",
        "im_bridge_provider_needs_attention",
        "preflight_oauth",
        "preflight_endpoint",
        "preflight_scope",
        "callback_unverified",
        "feishu_group_msg_statement_required",
    )

private val ENABLE_ONLY_WAITING_CODES: Set<String> =
    setOf(
        "preflight_pending",
        "provisioning_preflight_pending",
        "provisioning_preflight_passed",
    )

private val CONNECTION_PAUSE_REASONS: Set<String> =
    setOf(
        "provider_tokens_revoked",
        "provider_credentials_invalid",
        "provider_uninstalled",
        "provider_reauthorized_review_required",
    )

/** Maps a waiting link's code to its group, reason, and single next action (`imBridgeWaitingDisplay`). */
internal fun imBridgeWaitingDisplay(code: String?): ImBridgeWaitingDisplay {
    if (code == null || code in ENABLE_ONLY_WAITING_CODES) {
        return ImBridgeWaitingDisplay(group = 5, reason = null, action = ImBridgeLinkAction.Enable)
    }
    if (code in CONNECTION_WAITING_CODES) {
        return ImBridgeWaitingDisplay(
            group = 2,
            reason = ImBridgeReasonKind.ConnectionNeedsAttention,
            action = ImBridgeLinkAction.OpenConnection,
        )
    }
    if (code == "preflight_audience") {
        return ImBridgeWaitingDisplay(
            group = 3,
            reason = ImBridgeReasonKind.SlackAppNotInChannel,
            action = ImBridgeLinkAction.Retry,
        )
    }
    if (code == "bot_not_in_chat" || code == "feishu_bot_not_in_chat") {
        return ImBridgeWaitingDisplay(
            group = 3,
            reason = ImBridgeReasonKind.FeishuBotNotInGroup,
            action = ImBridgeLinkAction.Enable,
        )
    }
    if (code == "external" || code == "feishu_chat_external") {
        return ImBridgeWaitingDisplay(
            group = 4,
            reason = ImBridgeReasonKind.External,
            action = ImBridgeLinkAction.Change,
        )
    }
    if (code == "channel_unavailable" || code == "channel_archived") {
        return ImBridgeWaitingDisplay(
            group = 4,
            reason = ImBridgeReasonKind.ChannelUnavailable,
            action = ImBridgeLinkAction.Disconnect,
        )
    }
    return ImBridgeWaitingDisplay(
        group = 1,
        reason = ImBridgeReasonKind.TryAgain,
        action = ImBridgeLinkAction.Retry,
    )
}

/** Maps a channel link to its badge, reason, and next step (`imBridgeLinkDisplay`). */
internal fun imBridgeLinkDisplay(
    link: ImBridgeLink,
    pausable: Boolean,
): ImBridgeLinkDisplay =
    when (link.status) {
        ImBridgeLinkStatus.Syncing ->
            ImBridgeLinkDisplay(badge = null, reason = null, action = null, needsManager = false)
        ImBridgeLinkStatus.Pending -> {
            val waiting = imBridgeWaitingDisplay(link.reason)
            ImBridgeLinkDisplay(
                badge = ImBridgeLinkBadge(Res.string.im_bridges_link_pending, RaftBadgeVariant.Warning),
                reason = waiting.reason,
                action = waiting.action,
                needsManager = true,
            )
        }
        ImBridgeLinkStatus.Paused -> pausedLinkDisplay(link.reason, link.provider, pausable)
        ImBridgeLinkStatus.Stuck ->
            ImBridgeLinkDisplay(
                badge = ImBridgeLinkBadge(Res.string.im_bridges_link_stuck, RaftBadgeVariant.Warning),
                reason = ImBridgeReasonKind.Stuck,
                action = ImBridgeLinkAction.OpenConnection,
                needsManager = true,
            )
    }

private fun pausedLinkDisplay(
    reason: String?,
    provider: String,
    pausable: Boolean,
): ImBridgeLinkDisplay {
    val warning = ImBridgeLinkBadge(Res.string.im_bridges_link_paused, RaftBadgeVariant.Warning)
    return when {
        reason == "manager_paused" ->
            ImBridgeLinkDisplay(
                badge = ImBridgeLinkBadge(Res.string.im_bridges_link_paused, RaftBadgeVariant.Muted),
                reason = ImBridgeReasonKind.ManagerPaused,
                action = null,
                needsManager = false,
            )
        reason == "provider_bot_removed" ->
            if (provider == IM_BRIDGE_PROVIDER_SLACK) {
                ImBridgeLinkDisplay(
                    badge = warning,
                    reason = ImBridgeReasonKind.SlackAppRemoved,
                    action = ImBridgeLinkAction.OpenConnection,
                    needsManager = true,
                )
            } else {
                ImBridgeLinkDisplay(
                    badge = warning,
                    reason = ImBridgeReasonKind.FeishuBotRemoved,
                    action = if (pausable) ImBridgeLinkAction.Resume else ImBridgeLinkAction.OpenConnection,
                    needsManager = true,
                )
            }
        reason == "provider_channel_deleted" ->
            ImBridgeLinkDisplay(
                badge = warning,
                reason =
                    if (provider == IM_BRIDGE_PROVIDER_SLACK) {
                        ImBridgeReasonKind.SlackChannelDeleted
                    } else {
                        ImBridgeReasonKind.FeishuGroupDisbanded
                    },
                action = ImBridgeLinkAction.Change,
                needsManager = true,
            )
        reason == "provider_channel_archived" ->
            ImBridgeLinkDisplay(
                badge = warning,
                reason = ImBridgeReasonKind.SlackChannelArchived,
                action = ImBridgeLinkAction.Change,
                needsManager = true,
            )
        reason == "provider_conversation_external" ->
            ImBridgeLinkDisplay(
                badge = warning,
                reason = ImBridgeReasonKind.External,
                action = ImBridgeLinkAction.Change,
                needsManager = true,
            )
        reason != null && reason in CONNECTION_PAUSE_REASONS ->
            ImBridgeLinkDisplay(
                badge = warning,
                reason = ImBridgeReasonKind.ConnectionNeedsAttention,
                action = ImBridgeLinkAction.OpenConnection,
                needsManager = true,
            )
        else ->
            ImBridgeLinkDisplay(
                badge = warning,
                reason = null,
                action = if (pausable) ImBridgeLinkAction.Resume else ImBridgeLinkAction.OpenConnection,
                needsManager = true,
            )
    }
}

/**
 * Overlays the more specific `waitingReason` from the last `PUT` answer while that exact binding
 * and epoch is still pending (`imBridgePendingReason`, `withImBridgeWaitingAnswer`).
 */
internal fun imBridgePendingReason(link: ImBridgeLink, answer: ImBridgeWaitingAnswer?): String? =
    if (
        link.status == ImBridgeLinkStatus.Pending &&
        answer != null &&
        answer.bindingId == link.bindingId &&
        answer.bindingEpoch == link.bindingEpoch
    ) {
        answer.reason
    } else {
        link.reason
    }

internal fun ImBridgeLink.withWaitingAnswer(answer: ImBridgeWaitingAnswer?): ImBridgeLink {
    val resolvedReason = imBridgePendingReason(this, answer)
    return if (resolvedReason == reason) this else copy(reason = resolvedReason)
}

/**
 * Formats a conversation name as shown in pickers and sentences (`imBridgeConversationLabel`):
 * Slack names always get a leading `#`; Feishu group names stay as-is; null falls back to [fallback].
 */
internal fun imBridgeConversationLabel(provider: String, name: String?, fallback: String): String {
    if (name == null) return fallback
    return if (provider == IM_BRIDGE_PROVIDER_SLACK) {
        "#${name.removePrefix("#")}"
    } else {
        name
    }
}

/** Strips a trailing `.` or `。` before appending `" · <suffix>"` (`imBridgeReasonLine`). */
internal fun imBridgeJoinReasonAndSuffix(reason: String?, suffix: String?, join: (String, String) -> String): String? {
    if (reason == null || suffix == null) return reason ?: suffix
    val trimmed = reason.trimEnd('.', '。')
    return join(trimmed, suffix)
}

/** Why a conversation in the picker cannot be selected (`imBridgeUnavailableConversationId`). */
internal fun imBridgeUnavailableConversationRes(provider: String, reason: String?): StringResource =
    when (reason) {
        "not_member",
        "bot_not_in_chat",
        "feishu_bot_not_in_chat" ->
            if (provider == IM_BRIDGE_PROVIDER_SLACK) {
                Res.string.im_bridges_dialog_unavailable_slack_app_not_in
            } else {
                Res.string.im_bridges_dialog_unavailable_feishu_bot_not_in
            }
        "linked_elsewhere" -> Res.string.im_bridges_dialog_unavailable_linked_elsewhere
        "external",
        "feishu_chat_external" -> Res.string.im_bridges_dialog_unavailable_external
        else -> Res.string.im_bridges_dialog_unavailable_other
    }

@Composable
internal fun imBridgeProviderName(providerId: String, fallbackDisplayName: String? = null): String =
    when (providerId) {
        IM_BRIDGE_PROVIDER_SLACK -> stringResource(Res.string.im_bridges_provider_slack)
        IM_BRIDGE_PROVIDER_FEISHU -> stringResource(Res.string.im_bridges_provider_feishu)
        else -> fallbackDisplayName?.takeIf { it.isNotBlank() } ?: providerId
    }

internal fun resolveImBridgeProviderName(providerId: String, fallbackDisplayName: String? = null): String =
    when (providerId) {
        IM_BRIDGE_PROVIDER_SLACK -> Res.string.im_bridges_provider_slack.desc().resolve()
        IM_BRIDGE_PROVIDER_FEISHU -> Res.string.im_bridges_provider_feishu.desc().resolve()
        else -> fallbackDisplayName?.takeIf { it.isNotBlank() } ?: providerId
    }

@Composable
internal fun imBridgeRemoteLabel(
    providerId: String,
    remoteName: String?,
    fallbackDisplayName: String? = null,
): String {
    val providerName = imBridgeProviderName(providerId, fallbackDisplayName)
    if (remoteName == null) return providerName
    val formattedRemote = imBridgeConversationLabel(providerId, remoteName, remoteName)
    return stringResource(Res.string.im_bridges_link_remote, providerName, formattedRemote)
}

@Composable
internal fun imBridgeConnectFirstText(connectable: List<ImBridgeChannelProvider>): String {
    val distinct = connectable.map { it.id }.distinct()
    return when {
        distinct.size == 1 && distinct.single() == IM_BRIDGE_PROVIDER_SLACK ->
            stringResource(Res.string.im_bridges_channel_connect_first_slack)
        distinct.size == 1 && distinct.single() == IM_BRIDGE_PROVIDER_FEISHU ->
            stringResource(Res.string.im_bridges_channel_connect_first_feishu)
        else -> stringResource(Res.string.im_bridges_channel_connect_first_any)
    }
}

@Composable
internal fun imBridgeActionLabel(action: ImBridgeLinkAction, providerName: String): String =
    when (action) {
        ImBridgeLinkAction.Enable -> stringResource(Res.string.im_bridges_action_enable)
        ImBridgeLinkAction.Retry -> stringResource(Res.string.im_bridges_action_retry)
        ImBridgeLinkAction.OpenConnection -> stringResource(Res.string.im_bridges_action_open_connection, providerName)
        ImBridgeLinkAction.Change -> stringResource(Res.string.im_bridges_action_change)
        ImBridgeLinkAction.Disconnect -> stringResource(Res.string.im_bridges_action_disconnect)
        ImBridgeLinkAction.Resume -> stringResource(Res.string.im_bridges_action_resume)
    }

@Composable
internal fun imBridgeReasonText(
    kind: ImBridgeReasonKind,
    providerId: String,
    remoteName: String?,
    fallbackDisplayName: String? = null,
): String {
    val providerName = imBridgeProviderName(providerId, fallbackDisplayName)
    val unknownRemote = stringResource(Res.string.im_bridges_remote_unknown)
    val remote = imBridgeConversationLabel(providerId, remoteName, unknownRemote)
    return when (kind) {
        ImBridgeReasonKind.TryAgain -> stringResource(Res.string.im_bridges_reason_try_again)
        ImBridgeReasonKind.ConnectionNeedsAttention ->
            stringResource(Res.string.im_bridges_reason_connection_needs_attention, providerName)
        ImBridgeReasonKind.SlackAppNotInChannel ->
            stringResource(Res.string.im_bridges_reason_slack_app_not_in_channel, remote)
        ImBridgeReasonKind.FeishuBotNotInGroup ->
            if (remoteName != null) {
                stringResource(Res.string.im_bridges_reason_feishu_bot_not_in_group_named, remoteName)
            } else {
                stringResource(Res.string.im_bridges_reason_feishu_bot_not_in_group_unnamed)
            }
        ImBridgeReasonKind.External -> stringResource(Res.string.im_bridges_reason_external)
        ImBridgeReasonKind.ChannelUnavailable -> stringResource(Res.string.im_bridges_reason_channel_unavailable)
        ImBridgeReasonKind.ManagerPaused -> stringResource(Res.string.im_bridges_reason_manager_paused)
        ImBridgeReasonKind.FeishuBotRemoved ->
            if (remoteName != null) {
                stringResource(Res.string.im_bridges_reason_feishu_bot_removed_named, remoteName)
            } else {
                stringResource(Res.string.im_bridges_reason_feishu_bot_removed_unnamed)
            }
        ImBridgeReasonKind.SlackAppRemoved ->
            stringResource(Res.string.im_bridges_reason_slack_app_removed, remote)
        ImBridgeReasonKind.FeishuGroupDisbanded ->
            if (remoteName != null) {
                stringResource(Res.string.im_bridges_reason_feishu_group_disbanded_named, remoteName)
            } else {
                stringResource(Res.string.im_bridges_reason_feishu_group_disbanded_unnamed)
            }
        ImBridgeReasonKind.SlackChannelDeleted ->
            stringResource(Res.string.im_bridges_reason_slack_channel_deleted, remote)
        ImBridgeReasonKind.SlackChannelArchived ->
            stringResource(Res.string.im_bridges_reason_slack_channel_archived, remote)
        ImBridgeReasonKind.Stuck -> stringResource(Res.string.im_bridges_reason_stuck, providerName)
    }
}

@Composable
internal fun imBridgeRowNoticeText(notice: ImBridgeLinkChangeNotice): String =
    when (notice) {
        ImBridgeLinkChangeNotice.Changed -> stringResource(Res.string.im_bridges_notice_link_changed)
        is ImBridgeLinkChangeNotice.Unread ->
            stringResource(
                if (notice.changed) {
                    Res.string.im_bridges_notice_link_changed_unread
                } else {
                    Res.string.im_bridges_notice_unread
                }
            )
        is ImBridgeLinkChangeNotice.Connection ->
            stringResource(
                Res.string.im_bridges_reason_connection_needs_attention,
                imBridgeProviderName(notice.provider),
            )
        ImBridgeLinkChangeNotice.Failed -> stringResource(Res.string.im_bridges_notice_failed)
    }

/** Resolves the success toast after a channel link starts syncing (`imBridgeLinkedToast`). */
internal fun resolveImBridgeLinkedToast(
    channelLabel: String,
    providerId: String,
    remoteName: String?,
): String {
    if (remoteName == null) {
        return Res.string.im_bridges_toast_linked_unnamed
            .format(channelLabel, resolveImBridgeProviderName(providerId))
            .resolve()
    }
    return if (providerId == IM_BRIDGE_PROVIDER_SLACK) {
        Res.string.im_bridges_toast_linked_slack
            .format(channelLabel, imBridgeConversationLabel(providerId, remoteName, remoteName))
            .resolve()
    } else {
        Res.string.im_bridges_toast_linked_feishu
            .format(channelLabel, remoteName)
            .resolve()
    }
}
