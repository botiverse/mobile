package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.model.RaftBridgeSyncAudience
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.model.serverRoleCanManageIntegrations
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.tokens.RaftUiPalette
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource

/**
 * The rendered form of [RaftBridgeSyncBadge] (web `ChannelBridgeSyncBadge` `compact`):
 * [Full] shows the warning pill (`Sync paused` / `Sync waiting` / `Sync blocked`), while
 * [Compact] shrinks to the 6dp warning pixel when a sidebar row's channel name and full badge
 * don't both fit (Kirby #74, the InboxItem rule).
 */
internal enum class RaftBridgeSyncBadgeForm { Full, Compact }

internal val RaftBridgeSyncBadgeFormKey = SemanticsPropertyKey<RaftBridgeSyncBadgeForm>("RaftBridgeSyncBadgeForm")
internal var SemanticsPropertyReceiver.raftBridgeSyncBadgeForm by RaftBridgeSyncBadgeFormKey

/** The web's `data-testid`s of the badge (features/channel/ChannelBridgeSyncBadge.tsx). */
internal object RaftBridgeSyncBadgeTestTags {
    const val SlackPaused = "channel-slack-sync-paused"
    const val SlackWaiting = "channel-slack-sync-waiting"
    const val SlackStalled = "channel-slack-sync-stalled"
    const val FeishuPaused = "channel-feishu-sync-paused"
    const val FeishuWaiting = "channel-feishu-sync-waiting"
    const val FeishuStalled = "channel-feishu-sync-stalled"
}

/** `channel-${provider}-sync-${kind}` (web `ChannelBridgeSyncBadge.tsx` `data-testid`). */
internal fun RaftBridgeSyncProblem.badgeTestTag(bridgeProvider: String? = RaftBridgeProviderSlack): String {
    val provider = bridgeProvider?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: RaftBridgeProviderSlack
    val kind =
        when (this) {
            RaftBridgeSyncProblem.Paused -> "paused"
            RaftBridgeSyncProblem.Waiting -> "waiting"
            RaftBridgeSyncProblem.Stalled -> "stalled"
        }
    return "channel-$provider-sync-$kind"
}

/** The shared badge label (web `message.chatPanel.slackSyncPaused` / `slackSyncWaiting` / `slackSyncStalled`). */
internal fun RaftBridgeSyncProblem.badgeLabel(): StringResource =
    when (this) {
        RaftBridgeSyncProblem.Paused -> Res.string.channel_slack_sync_paused
        RaftBridgeSyncProblem.Waiting -> Res.string.channel_slack_sync_waiting
        RaftBridgeSyncProblem.Stalled -> Res.string.channel_slack_sync_stalled
    }

/**
 * Tooltip copy for a provider-specific stopped-sync reason (botiverse/slock #17858
 * `bridgeSyncHeaderState.ts`): managers see Settings › IM Bridges guidance; ordinary members are
 * told to ask a server owner or admin instead of pointing at Settings they cannot open.
 */
internal fun RaftBridgeSyncReason.tooltipResource(audience: RaftBridgeSyncAudience): StringResource =
    when (this) {
        RaftBridgeSyncReason.FeishuManagerPaused ->
            if (audience == RaftBridgeSyncAudience.Manager) {
                Res.string.channel_feishu_sync_paused_manager_paused
            } else {
                Res.string.channel_feishu_sync_paused_member_manager_paused
            }
        RaftBridgeSyncReason.FeishuBotRemoved ->
            if (audience == RaftBridgeSyncAudience.Manager) {
                Res.string.channel_feishu_sync_paused_bot_removed
            } else {
                Res.string.channel_feishu_sync_paused_member_bot_removed
            }
        RaftBridgeSyncReason.FeishuDisbanded ->
            if (audience == RaftBridgeSyncAudience.Manager) {
                Res.string.channel_feishu_sync_paused_disbanded
            } else {
                Res.string.channel_feishu_sync_paused_member_disbanded
            }
        RaftBridgeSyncReason.FeishuExternal ->
            if (audience == RaftBridgeSyncAudience.Manager) {
                Res.string.channel_feishu_sync_paused_external
            } else {
                Res.string.channel_feishu_sync_paused_member_external
            }
        RaftBridgeSyncReason.FeishuReauthorize ->
            if (audience == RaftBridgeSyncAudience.Manager) {
                Res.string.channel_feishu_sync_paused_reauthorize
            } else {
                Res.string.channel_feishu_sync_paused_member_reauthorize
            }
        RaftBridgeSyncReason.FeishuOther ->
            if (audience == RaftBridgeSyncAudience.Manager) {
                Res.string.channel_feishu_sync_paused_other
            } else {
                Res.string.channel_feishu_sync_paused_member_other
            }
        RaftBridgeSyncReason.FeishuWaiting -> Res.string.channel_feishu_sync_waiting_tooltip
        // Slack's held messages: the shared sentence, with the reason after it (slackWaitingReasonResource).
        RaftBridgeSyncReason.SlackWaiting,
        RaftBridgeSyncReason.SlackWaitingConnection,
        RaftBridgeSyncReason.SlackWaitingCredentials,
        RaftBridgeSyncReason.SlackWaitingConfiguration,
        RaftBridgeSyncReason.SlackWaitingInviteApp,
        RaftBridgeSyncReason.SlackWaitingReauthorize,
        RaftBridgeSyncReason.SlackWaitingUnarchive,
        RaftBridgeSyncReason.SlackWaitingCheckChannel,
        RaftBridgeSyncReason.SlackWaitingConfirming -> Res.string.channel_slack_sync_waiting_tooltip
        RaftBridgeSyncReason.FeishuStalled ->
            if (audience == RaftBridgeSyncAudience.Manager) {
                Res.string.channel_feishu_sync_stalled_tooltip
            } else {
                Res.string.channel_feishu_sync_stalled_member_tooltip
            }
    }

/**
 * Why Slack's messages wait, the `{reason}` of [Res.string.channel_slack_sync_waiting_tooltip] (web
 * `settings.slackBridge.pairWaiting.*`, botiverse/slock #12616 `slackPairWaitingReasonId`). Null
 * for a reason the app does not know (the sentence alone) and for every other provider's reason.
 */
internal fun RaftBridgeSyncReason.slackWaitingReasonResource(): StringResource? =
    when (this) {
        RaftBridgeSyncReason.SlackWaitingConnection -> Res.string.channel_slack_sync_waiting_reason_connection
        RaftBridgeSyncReason.SlackWaitingCredentials -> Res.string.channel_slack_sync_waiting_reason_credentials
        RaftBridgeSyncReason.SlackWaitingConfiguration -> Res.string.channel_slack_sync_waiting_reason_configuration
        RaftBridgeSyncReason.SlackWaitingInviteApp -> Res.string.channel_slack_sync_waiting_reason_invite_app
        RaftBridgeSyncReason.SlackWaitingReauthorize -> Res.string.channel_slack_sync_waiting_reason_reauthorize
        RaftBridgeSyncReason.SlackWaitingUnarchive -> Res.string.channel_slack_sync_waiting_reason_unarchive
        RaftBridgeSyncReason.SlackWaitingCheckChannel -> Res.string.channel_slack_sync_waiting_reason_check_channel
        RaftBridgeSyncReason.SlackWaitingConfirming -> Res.string.channel_slack_sync_waiting_reason_confirming
        else -> null
    }

/** The tooltip's words for [reason] (web `ChannelBridgeSyncBadge` `tooltip`). */
@Composable
internal fun raftBridgeSyncTooltipText(reason: RaftBridgeSyncReason, audience: RaftBridgeSyncAudience): String {
    val tooltip = reason.tooltipResource(audience)
    if (tooltip != Res.string.channel_slack_sync_waiting_tooltip) return stringResource(tooltip)
    val why = reason.slackWaitingReasonResource()?.let { stringResource(it) }.orEmpty()
    return stringResource(tooltip, why).trim()
}

/**
 * Current server viewer's bridge-sync tooltip audience ([RaftBridgeSyncAudience.Manager] for
 * server owners/admins who can open Settings › IM Bridges, [RaftBridgeSyncAudience.Member]
 * otherwise). Constant non-snapshot default keeps off-main-thread static initialization safe.
 */
internal val LocalRaftBridgeSyncAudience =
    staticCompositionLocalOf<State<RaftBridgeSyncAudience>> { MemberRaftBridgeSyncAudienceState }

private object MemberRaftBridgeSyncAudienceState : State<RaftBridgeSyncAudience> {
    override val value: RaftBridgeSyncAudience = RaftBridgeSyncAudience.Member
}

@Composable
internal fun currentRaftBridgeSyncAudience(): RaftBridgeSyncAudience = LocalRaftBridgeSyncAudience.current.value

internal fun raftBridgeSyncAudienceForRole(serverRole: String?): RaftBridgeSyncAudience =
    if (serverRoleCanManageIntegrations(serverRole)) RaftBridgeSyncAudience.Manager else RaftBridgeSyncAudience.Member

@Composable
internal fun rememberRaftBridgeSyncAudienceState(homeState: StateFlow<SharedHomeState>): State<RaftBridgeSyncAudience> {
    val audience = remember(homeState) { homeState.map(::raftBridgeSyncAudienceOf).distinctUntilChanged() }
    return audience.collectAsState(remember(homeState) { raftBridgeSyncAudienceOf(homeState.value) })
}

@Composable
internal fun rememberRaftBridgeSyncAudienceState(homeState: SharedHomeState): State<RaftBridgeSyncAudience> {
    val audience = remember(homeState.content) { raftBridgeSyncAudienceOf(homeState) }
    return rememberUpdatedState(audience)
}

private fun raftBridgeSyncAudienceOf(state: SharedHomeState): RaftBridgeSyncAudience {
    val snapshot = (state.content as? SharedHomeContentState.Content)?.snapshot
    return raftBridgeSyncAudienceForRole(snapshot?.server?.role)
}

// Web `ChannelBridgeSyncBadge.tsx` `DOT_CLASS`: `size-1.5 rounded-[2px] bg-warning`.
private val BridgeSyncCompactPixelSize = 6.dp
private val BridgeSyncCompactPixelRadius = 2.dp

/**
 * A bridged channel whose sync stopped, whichever chat app it is connected to (botiverse/slock
 * #16042, #17858 packages/web/src/features/channel/ChannelBridgeSyncBadge.tsx): the soft warning
 * Badge (`Sync paused`, `Sync waiting` or `Sync blocked`), after the channel's name in its header
 * and at the end of its sidebar row, so a stopped sync is seen without opening the channel
 * (raft-design channel.md). When [compact] is true, draws only the 6dp warning pixel while keeping
 * the tooltip and accessible name unchanged (Kirby #74, the InboxItem rule). Nothing while it
 * syncs ([problem] null).
 */
@Composable
internal fun RaftBridgeSyncBadge(
    problem: RaftBridgeSyncProblem?,
    bridgeProvider: String? = RaftBridgeProviderSlack,
    reason: RaftBridgeSyncReason? = null,
    compact: Boolean = false,
    audience: RaftBridgeSyncAudience = currentRaftBridgeSyncAudience(),
    openOnLongPress: Boolean = true,
    forMeasurement: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (problem == null) return
    val label = stringResource(problem.badgeLabel())
    if (forMeasurement) {
        RaftBadge(
            text = label,
            appearance = RaftBadgeAppearance.Soft,
            variant = RaftBadgeVariant.Warning,
            modifier = modifier,
        )
        return
    }
    val tag = problem.badgeTestTag(bridgeProvider)
    val tooltip = reason?.let { raftBridgeSyncTooltipText(it, audience) }
    val content: @Composable (Modifier) -> Unit = { badgeModifier ->
        if (compact) {
            Box(
                modifier =
                    badgeModifier
                        .size(BridgeSyncCompactPixelSize)
                        .background(RaftUiPalette.warning, RoundedCornerShape(BridgeSyncCompactPixelRadius))
                        .testTag(tag)
                        .semantics {
                            contentDescription = label
                            role = Role.Image
                            raftBridgeSyncBadgeForm = RaftBridgeSyncBadgeForm.Compact
                        },
            )
        } else {
            RaftBadge(
                text = label,
                appearance = RaftBadgeAppearance.Soft,
                variant = RaftBadgeVariant.Warning,
                modifier =
                    badgeModifier
                        .testTag(tag)
                        .semantics {
                            raftBridgeSyncBadgeForm = RaftBridgeSyncBadgeForm.Full
                        },
            )
        }
    }
    if (tooltip != null) {
        RaftTooltip(text = tooltip, modifier = modifier, openOnLongPress = openOnLongPress) {
            content(Modifier)
        }
    } else {
        content(modifier)
    }
}
