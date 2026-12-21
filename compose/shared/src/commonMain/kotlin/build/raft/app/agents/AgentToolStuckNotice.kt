package build.raft.app

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentActivityDetailKindWakeCrashLoopBlocked
import build.raft.app.data.defaultNowMillis
import build.raft.app.model.AgentStatus
import build.raft.app.model.AgentToolStuck
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

// Web AgentToolStuckNotice (botiverse/slock #10446): the agent is stuck on one tool call, so
// new messages queue behind it. The profile and the DM header say so instead of a plain busy.

private const val ToolStuckMinuteMillis = 60_000L

/**
 * Whole minutes the agent has been quiet on the tool call, or, for a runtime that does not report
 * output (`outputUnreported`), that the call has been running; at least 1, never below the reported
 * threshold (web `toolStuckMinutes`). From a live frame it is the quiet time when the server sent
 * it plus the time since this device received it, both differences on one clock each, so a skewed
 * device clock doesn't shift it (Lagoon's review). A REST snapshot has no frame time: it falls back
 * to this device's clock against the start (the agent's Computer clock).
 */
internal fun agentToolStuckMinutes(toolStuck: AgentToolStuck, nowEpochMillis: Long): Long {
    // How long the call had already run when the quiet stretch began (both on the Computer's clock).
    val ranBeforeQuiet =
        if (toolStuck.outputUnreported) (toolStuck.quietSinceMs - toolStuck.startedAtMs).coerceAtLeast(0L) else 0L
    val quiet =
        toolStuck.quietMillisAtFrame?.let { atFrame ->
            atFrame + (nowEpochMillis - toolStuck.receivedAtMs).coerceAtLeast(0L)
        } ?: (nowEpochMillis - toolStuck.quietSinceMs)
    return maxOf(1L, maxOf(quiet + ranBeforeQuiet, toolStuck.thresholdMs) / ToolStuckMinuteMillis)
}

/**
 * The stuck report to show, if any (web `visibleToolStuck`). An offline agent, or one whose
 * automatic wakes are blocked, says that instead, even if a stuck report is still stored.
 */
internal fun visibleAgentToolStuck(
    toolStuck: AgentToolStuck?,
    status: AgentStatus?,
    detailKind: String? = null,
    wakeBlocked: Boolean = false,
): AgentToolStuck? {
    if (toolStuck == null) return null
    if (status == AgentStatus.Offline || status == AgentStatus.Disconnected) return null
    if (wakeBlocked || detailKind == AgentActivityDetailKindWakeCrashLoopBlocked) return null
    return toolStuck
}

/** [visibleAgentToolStuck] of a live status. */
internal fun RaftAgentStatusIndicatorState?.visibleToolStuck(): AgentToolStuck? =
    this?.let { state ->
        visibleAgentToolStuck(
            toolStuck = state.toolStuck,
            status = state.status,
            detailKind = state.detailKind,
            wakeBlocked = state.wakeCrashLoop != null,
        )
    }

/**
 * The profile's stuck report: the live status's; the loaded profile's (`GET /agents/:id`
 * `toolStuck`) only while nothing live has been observed. A live frame without it means
 * "not stuck", so a stored report never outlives it.
 */
internal fun membersAgentToolStuck(
    indicator: RaftAgentStatusIndicatorState?,
    summaryToolStuck: AgentToolStuck?,
): AgentToolStuck? {
    if (indicator?.status != null) return indicator.visibleToolStuck()
    return visibleAgentToolStuck(toolStuck = summaryToolStuck, status = null)
}

/** "Stuck on bash · no output for 12 min · 3 messages waiting"; the queue part only when > 0. */
internal fun agentToolStuckText(
    stuckLine: String,
    queuedMessages: Int,
    waitingOne: String,
    waitingOther: String,
): String =
    when {
        queuedMessages <= 0 -> stuckLine
        queuedMessages == 1 -> "$stuckLine · $waitingOne"
        else -> "$stuckLine · $waitingOther"
    }

/**
 * The stuck line in this locale, or "Running bash for 12 min" when nobody knows whether the call
 * prints (`outputUnreported`); re-read whenever the live clock ticks (once a minute).
 */
@Composable
internal fun localizedAgentToolStuckText(toolStuck: AgentToolStuck): String {
    val now = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: defaultNowMillis()
    val minutes = agentToolStuckMinutes(toolStuck, now)
    return agentToolStuckText(
        stuckLine =
            stringResource(
                if (toolStuck.outputUnreported) Res.string.agent_status_tool_running else Res.string.agent_status_tool_stuck,
                toolStuck.toolName,
                minutes.toInt(),
            ),
        queuedMessages = toolStuck.queuedMessages,
        waitingOne = stringResource(Res.string.agent_status_tool_stuck_waiting_one),
        waitingOther = stringResource(Res.string.agent_status_tool_stuck_waiting_other, toolStuck.queuedMessages),
    )
}

/**
 * The profile's notice under the status chip (web AgentToolStuckNotice, botiverse/slock #17570,
 * #19639): up to two lines so the elapsed time and waiting count still show on narrow widths, in
 * the warning colour and, for whoever can control the agent, Stop Current Turn right after it —
 * the agent itself stays. The text gives up the width first (it clamps at two lines and ends in
 * "…"); its tooltip (tap or long press) holds the full line and then what it means. Stop is the
 * status line's action, a [RaftButtonSize.Compact] button (web `size="compact"`, slock #18343),
 * and never shrinks or wraps. A call that is merely long (`outputUnreported`, slock #19639) reads
 * as plain text, not a warning, with the same Stop.
 */
@Composable
internal fun AgentToolStuckNotice(
    toolStuck: AgentToolStuck,
    onStopTurn: (() -> Unit)?,
    stopTurnEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val text = localizedAgentToolStuckText(toolStuck)
    val hint =
        stringResource(
            if (toolStuck.outputUnreported) Res.string.agent_status_tool_running_hint else Res.string.agent_status_tool_stuck_hint
        )
    // Web `flex min-w-0 items-center gap-2`: the text takes up to 2 lines (`line-clamp-2`), Stop keeps its width.
    Row(
        modifier = modifier.fillMaxWidth().testTag(AgentToolStuckNoticeTestTags.Notice),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftTooltip(text = "$text\n$hint", modifier = Modifier.weight(1f, fill = false), openOnTap = true) {
            RaftText(
                text = text,
                style = typography.footnote,
                color = if (toolStuck.outputUnreported) colors.foregroundMuted else colors.warningStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .testTag(AgentToolStuckNoticeTestTags.Text)
                        .semantics { contentDescription = "$text. $hint" },
            )
        }
        if (onStopTurn != null) {
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.agent_stop_turn),
                onClick = onStopTurn,
                enabled = stopTurnEnabled,
                modifier = Modifier.testTag(AgentToolStuckNoticeTestTags.Stop),
            )
        }
    }
}

internal object AgentToolStuckNoticeTestTags {
    const val Notice = "agent-tool-stuck"
    const val Text = "agent-tool-stuck-text"
    const val Stop = "agent-tool-stuck-stop"
}
