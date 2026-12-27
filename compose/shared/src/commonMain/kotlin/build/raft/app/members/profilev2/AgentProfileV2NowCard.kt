package build.raft.app.members.profilev2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.AgentActivityOverviewStatus
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.SentMessagePreview
import build.raft.app.members.MembersAgentActivityOverviewBinding
import build.raft.app.members.MembersAgentActivityOverviewEffects
import build.raft.app.members.MembersAgentComputerOfflineCard
import build.raft.app.members.MembersAgentComputerOfflineCardState
import build.raft.app.members.MembersAgentNowRows
import build.raft.app.members.MembersAgentRecentActivityTurns
import build.raft.app.members.membersActivityOverviewActionsText
import build.raft.app.members.membersActivityOverviewCompactTriggerText
import build.raft.app.members.membersAgentNowRows
import build.raft.app.members.rememberMemberDetailMotionSettled
import build.raft.app.members.rememberObservedSentMessagePreviews
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftOtterIndicator
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftStepStatus
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius

/**
 * Grouped profile Now card (web `AgentProfileNowCard.tsx`, slock #19341/#19389):
 * - While the agent's Computer is offline (non-external, non-bounded), renders the offline card
 *   in place of the Now card (never two cards).
 * - Otherwise shows Ottie, the agent's status chip + focus line, up to 3 latest activity lines
 *   with `"Show all"` when the viewer may open Activity (whole card opens Activity), and a
 *   primary `"Start"` button for a stopped agent that this viewer may start.
 */
@Composable
internal fun AgentProfileV2NowCard(
    agentId: MemberId,
    liveActivity: String?,
    serverId: String?,
    otter: RaftStepStatus,
    timeContext: RaftTimeContext,
    activityOverview: MembersAgentActivityOverviewBinding?,
    onOpenActivity: (() -> Unit)?,
    showStartButton: Boolean,
    startInProgress: Boolean,
    onStartAgent: () -> Unit,
    computerOfflineCard: MembersAgentComputerOfflineCardState?,
    onOpenComputer: (() -> Unit)?,
    onCopyComputerCommand: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    sentPreviewsOverride: Map<MessageId, SentMessagePreview>? = null,
    startDisabled: Boolean = false,
    status: @Composable () -> Unit,
) {
    if (computerOfflineCard != null) {
        MembersAgentComputerOfflineCard(
            state = computerOfflineCard,
            timeContext = timeContext,
            onOpenComputer = onOpenComputer,
            onCopyCommand = onCopyComputerCommand,
            modifier = modifier.testTag("agent-profile-offline-card"),
        )
        return
    }

    if (activityOverview != null && onOpenActivity != null && rememberMemberDetailMotionSettled()) {
        MembersAgentActivityOverviewEffects(activityOverview, agentId, liveActivity, serverId)
    }

    val overviewState = activityOverview?.state?.collectAsState()?.value
    val shown = overviewState?.takeIf { it.agentId == agentId && it.status == AgentActivityOverviewStatus.Loaded }
    val finished: List<AgentActivityTurn> = if (onOpenActivity != null) shown?.finishedTurns.orEmpty() else emptyList()
    val running: AgentActivityTurn? = if (onOpenActivity != null) shown?.running else null
    val observedSentPreviews =
        rememberObservedSentMessagePreviews(
            binding = if (sentPreviewsOverride == null && onOpenActivity != null) activityOverview?.sentPreviews else null,
            finishedTurns = finished,
            running = running,
            reloadSeq = shown?.turnsReloadSeq ?: 0L,
        )
    val sentPreviews = sentPreviewsOverride ?: observedSentPreviews
    val resolveAgentName = activityOverview?.sentPreviews?.resolveAgentName

    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val focus = running ?: finished.firstOrNull()
    val rows =
        if (onOpenActivity != null) {
            membersAgentNowRows(finished = finished, running = running, limit = MembersAgentRecentActivityTurns)
        } else {
            emptyList()
        }

    val cardModifier =
        modifier
            .fillMaxWidth()
            .then(
                if (onOpenActivity != null) {
                    Modifier.raftClickable(
                        onClick = onOpenActivity,
                        shape = RoundedCornerShape(RaftRadius.Container),
                    )
                } else {
                    Modifier
                }
            )
            .testTag("agent-profile-now")

    RaftCard(modifier = cardModifier) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftOtterIndicator(otter)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    status()
                    focus?.let { turn ->
                        val trigger =
                            membersActivityOverviewCompactTriggerText(turn.trigger, serverId, resolveAgentName)
                                ?: stringResource(Res.string.member_recent_activity_trigger_unknown)
                        val actions = membersActivityOverviewActionsText(turn.actions, turn.messagesSent)
                        RaftText(
                            text =
                                stringResource(
                                    if (running != null) {
                                        Res.string.member_recent_activity_this_turn
                                    } else {
                                        Res.string.member_recent_activity_last_turn
                                    },
                                    trigger,
                                    actions,
                                ),
                            style = typography.callout,
                            color = colors.foregroundMuted,
                        )
                    }
                }
            }

            if (rows.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RaftSeparator()
                    MembersAgentNowRows(
                        rows = rows,
                        timeContext = timeContext,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        sentPreviews = sentPreviews,
                        serverId = serverId,
                        resolveAgentName = resolveAgentName,
                    )
                }
            }

            if (onOpenActivity != null) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("agent-profile-now-show-all"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = stringResource(Res.string.agent_profile_v2_now_show_all),
                        style = typography.caption,
                        color = colors.foregroundHint,
                    )
                    RaftGlyphIcon(
                        glyph = RaftGlyph.ChevronRight,
                        size = 14.dp,
                        color = colors.foregroundHint,
                    )
                }
            }

            if (showStartButton) {
                RaftButton(
                    text =
                        stringResource(
                            if (startDisabled) {
                                Res.string.agent_detail_computer_waking
                            } else {
                                Res.string.agent_profile_v2_start
                            }
                        ),
                    onClick = onStartAgent,
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Md,
                    enabled = !startDisabled,
                    loading = startInProgress && !startDisabled,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Play) },
                    modifier = Modifier.fillMaxWidth().testTag("agent-profile-start"),
                )
            }
        }
    }
}
