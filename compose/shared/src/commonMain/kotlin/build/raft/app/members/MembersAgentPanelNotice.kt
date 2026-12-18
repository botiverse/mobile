package build.raft.app.members

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.MobileUiErrorSurface
import build.raft.app.data.MobileUiErrorTrace
import build.raft.app.data.ScreenError
import build.raft.app.data.agentLifecycleRefusalSentenceOrNull
import build.raft.app.data.classifyMobileUiErrorCode
import build.raft.app.data.isAgentLiveRunningActivity
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.network.raftValidTraceIdOrNull
import build.raft.app.raftShortTraceId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftPanelNotice
import build.raft.designsystem.components.rememberRaftCopyAction

/**
 * Transient panel-header notice category for Agent Detail (web `useAgentPanelNotice`,
 * botiverse/slock #19512 / #triage:#922):
 * - [Start]: clears automatically as soon as live activity reports the agent running
 *   (`Online`, `Working`, `Thinking`) and stays cleared even if the agent later goes offline.
 * - [Other]: Stop or diagnostic-copy failures; stays visible until explicitly dismissed,
 *   superseded by a new action, or switching to another agent.
 */
internal enum class MembersAgentPanelNoticeKind {
    Start,
    Other,
}

internal data class MembersAgentPanelNotice(
    val agentId: MemberId,
    val kind: MembersAgentPanelNoticeKind,
    val message: String,
    val traceId: String? = null,
    val error: ScreenError? = null,
)

/**
 * Render-time reconciliation matching web `useAgentPanelNotice`:
 * - drops any notice belonging to a different agent;
 * - drops a [MembersAgentPanelNoticeKind.Start] notice once [liveActivity] reports the agent
 *   running (`Online`, `Working`, `Thinking`), while keeping [MembersAgentPanelNoticeKind.Other]
 *   notices (Stop / Copy diagnostics) visible while online.
 */
internal fun MembersAgentPanelNotice?.reconciledFor(
    agentId: MemberId,
    liveActivity: AgentStatus?,
): MembersAgentPanelNotice? {
    val current = this ?: return null
    if (current.agentId != agentId) return null
    if (current.kind == MembersAgentPanelNoticeKind.Start && isAgentLiveRunningActivity(liveActivity)) {
        return null
    }
    return current
}

/** Web `startRefusalText`: showable 4xx refusal sentence, else localized generic Start failure. */
internal fun membersAgentStartRefusalText(error: ScreenError, fallback: String): String =
    error.agentLifecycleRefusalSentenceOrNull() ?: fallback

/** Web `stopRefusalText`: showable 4xx refusal sentence, else localized generic Stop failure. */
internal fun membersAgentStopRefusalText(error: ScreenError, fallback: String): String =
    error.agentLifecycleRefusalSentenceOrNull() ?: fallback

internal object MembersAgentStartErrorNoticeTestTags {
    const val Notice = "agent-start-error"
    const val Dismiss = "agent-start-error-dismiss"
    const val CopyTraceId = "agent-start-error-copy-trace-id"
}

/**
 * Panel-header Start / Stop / Copy-diagnostics failure notice (web `AgentStartErrorNotice`,
 * botiverse/slock #19512), rendered directly under the profile header using `RaftPanelNotice`.
 */
@Composable
internal fun MembersAgentStartErrorNotice(
    notice: MembersAgentPanelNotice,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val traceId = raftValidTraceIdOrNull(notice.traceId)
    val errorCode = notice.error?.let(::classifyMobileUiErrorCode)
    LaunchedEffect(traceId, errorCode) {
        if (traceId != null && errorCode != null) {
            MobileUiErrorTrace.record(
                surface = MobileUiErrorSurface.ScreenError,
                route = "member_detail",
                errorCode = errorCode,
                requestTraceId = traceId,
            )
        }
    }
    val copy = rememberRaftCopyAction()
    val traceDetail = traceId?.let { stringResource(Res.string.error_trace_id_value, raftShortTraceId(it)) }
    RaftPanelNotice(
        message = notice.message,
        modifier = modifier.testTag(MembersAgentStartErrorNoticeTestTags.Notice),
        status = RaftBannerStatus.Warning,
        iconOnlyActions = true,
        details = listOfNotNull(traceDetail),
        actions = {
            if (traceId != null) {
                RaftIconButton(
                    onClick = { copy(traceId) },
                    tooltip = stringResource(Res.string.error_trace_id_copy),
                    contentDescription = stringResource(Res.string.error_trace_id_copy),
                    modifier = Modifier.testTag(MembersAgentStartErrorNoticeTestTags.CopyTraceId),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Sm,
                ) {
                    RaftGlyphIcon(RaftGlyph.Copy, size = 16.dp)
                }
            }
            RaftIconButton(
                onClick = onDismiss,
                tooltip = stringResource(Res.string.common_close),
                contentDescription = stringResource(Res.string.common_close),
                modifier = Modifier.testTag(MembersAgentStartErrorNoticeTestTags.Dismiss),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Sm,
            ) {
                RaftGlyphIcon(RaftGlyph.X, size = 16.dp)
            }
        },
    )
}
