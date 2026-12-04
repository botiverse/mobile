package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentActivityDetailKindRuntimeUnavailable
import build.raft.app.data.AgentActivityDetailKindWakeCrashLoopBlocked
import build.raft.app.data.AgentBlockedState
import build.raft.app.data.normalizedAgentRuntimeStatus
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentSpawnFailure
import build.raft.app.model.AgentStatus
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftTouchTargetSize
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftTouchTarget
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/** RFC 071 §9: the terminal-failure breaker paused automatic wakes; a manual start lifts it. */
internal const val AgentActivityDetailKindTerminalFailurePaused = "terminal_failure_paused"

/**
 * Web `MANUAL_START_DETAIL_KINDS` (utils/activity.ts, botiverse/slock #13345): detail kinds of an
 * agent that stays down until someone starts it by hand, though its light is not the error one.
 */
private val ManualStartDetailKinds =
    setOf(
        // task #1123: a failed start the daemon gave up on (the server pauses automatic restarts).
        AgentActivityDetailKindRuntimeUnavailable,
        // task #1119: the wake crash-loop breaker paused automatic wakes.
        AgentActivityDetailKindWakeCrashLoopBlocked,
        AgentActivityDetailKindTerminalFailurePaused,
    )

/**
 * Web `RESTART_CANNOT_FIX_SPAWN_FAILURES`: failed starts a restart resumes into the same failure;
 * only Reset session gets out of them (their status copy says so).
 */
private val RestartCannotFixSpawnFailures = setOf("session_needs_reset", "session_runtime_mismatch")

/** A rate limit or quota error: a restart cannot lift it and only sends more requests into it. */
private const val RateLimitErrorClass = "RateLimitError"

/**
 * Web `agentNeedsManualRestart` (botiverse/slock #13345): whether the agent cannot run until
 * someone restarts it, so its profile status offers Retry (the Actions section's Restart) to
 * whoever may restart it:
 *
 * - an invalid credential ([credentialReason], [agentCredentialInvalidReason], botiverse/slock
 *   #13276): held until a restart, whether its own error or another agent's on the same sign-in;
 * - a `quota_exhausted` provider-limit [deliveryHold] (botiverse/slock #17367): allows an
 *   authorized person to release the pool hold early (short automatic `transient_rate_limit`
 *   backoffs keep retrying on their own and do not offer Retry);
 * - the error light, unless the kept error is a rate limit ([runtimeErrorClass] `RateLimitError`);
 * - an agent whose automatic starts stopped ([ManualStartDetailKinds]): for a failed start, only
 *   once the server paused automatic restarts ([AgentSpawnFailure.autoRestartPaused]; before
 *   that it is still retrying and a tap would race its start), and never for one only Reset
 *   session fixes.
 *
 * Never for an external agent, a held one ([blocked]: a restart cannot reach it), or one only
 * guessed online.
 */
internal fun agentNeedsManualRestart(
    status: AgentStatus?,
    detailKind: String?,
    spawnFailure: AgentSpawnFailure?,
    runtimeErrorClass: String?,
    external: Boolean,
    blocked: AgentBlockedState?,
    likelyOnline: Boolean,
    credentialReason: AgentCredentialHoldReason? = null,
    deliveryHold: AgentDeliveryHold? = null,
): Boolean {
    if (external || blocked != null || likelyOnline) return false
    if (credentialReason != null) return true
    if (
        deliveryHold?.reason == AgentDeliveryHoldReason.ProviderLimit &&
        deliveryHold.providerLimitDetail == AgentProviderLimitHoldKind.QuotaExhausted
    ) {
        return true
    }
    // Web agentNeedsManualRestart (botiverse/slock #17124): a failed start a person must fix shows
    // the error light while keeping its detail kind; its start-failure rules below still decide.
    if (detailKind?.trim() !in ManualStartDetailKinds) {
        return status == AgentStatus.Error && runtimeErrorClass?.trim() != RateLimitErrorClass
    }
    val failure = spawnFailure ?: return true
    // The other reasons (runtime missing, bad config, ...): a restart is still the last step once
    // the cause is fixed, so Retry stays for them.
    return failure.autoRestartPaused && failure.reason !in RestartCannotFixSpawnFailures
}

/**
 * The detail kind the profile status reads (web `displayState.activityDetailKind`): the live one,
 * else the loaded profile's while the live status is unknown or the same as the profile's.
 */
internal fun membersAgentStatusDetailKind(
    indicator: RaftAgentStatusIndicatorState?,
    summaryStatus: String?,
    summaryActivity: String?,
    summaryDetailKind: String?,
): String? {
    indicator?.detailKind?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val liveStatus = indicator?.status
    if (liveStatus != null && liveStatus != normalizedAgentRuntimeStatus(activity = summaryActivity, lifecycleStatus = summaryStatus)) {
        return null
    }
    return summaryDetailKind?.trim()?.takeIf { it.isNotEmpty() }
}

internal object AgentStatusRetryTestTags {
    const val Row = "agent-status-row"
    const val Retry = "agent-status-retry"
    const val Blocked = "agent-status-blocked"
}

/**
 * Web AgentStatusBadge's chip-height outline action button (botiverse/slock #17546):
 * sits on the same line right after the status chip (`22.dp` tall, `RaftRadius.Chip` radius,
 * `RaftTouchTargetSize` hit overhang) and overlays a spinner without resizing while [loading].
 */
@Composable
internal fun AgentStatusRowActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    loadingLabel: String = "",
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Chip)
    val interactionSource = remember { MutableInteractionSource() }
    val interactive = enabled && !loading
    val visualEnabled = enabled || loading
    val borderColor = if (visualEnabled) colors.lineStrong else colors.lineHairline
    val inkColor = if (visualEnabled) colors.foreground else colors.foregroundDisabled
    Box(
        modifier =
            modifier
                .height(22.dp)
                .background(colors.layerCard, shape)
                .semantics { if (!interactive) disabled() }
                .raftTouchTarget(
                    enabled = interactive,
                    interactionSource = interactionSource,
                    onClick = onClick,
                    minSize = RaftTouchTargetSize,
                )
                .raftClickable(
                    onClick = onClick,
                    enabled = interactive,
                    role = Role.Button,
                    shape = shape,
                    tier = RaftHoverTier.Medium,
                    surface = RaftPressSurface.Paper,
                    interactionSource = interactionSource,
                    touchTargetOptOut = "explicit raftTouchTarget above",
                )
                .border(RaftStroke.Control, borderColor, shape)
                .padding(horizontal = 8.dp + RaftStroke.Control),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalRaftContentColor provides inkColor) {
            RaftText(
                text = text,
                style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.Bold),
                color = inkColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.alpha(if (loading) 0f else 1f),
            )
            if (loading) {
                RaftSpinner(contentDescription = loadingLabel)
            }
        }
    }
}

/**
 * Web AgentStatusBadge's Retry button (botiverse/slock #17546): chip-height outline button beside
 * the status chip; while the restart runs, keeps its width and shows a spinner.
 */
@Composable
internal fun AgentStatusRetryLink(
    inProgress: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AgentStatusRowActionButton(
        text = stringResource(Res.string.agent_status_retry),
        onClick = onRetry,
        loading = inProgress,
        loadingLabel = stringResource(Res.string.agent_status_retrying),
        modifier = modifier.testTag(AgentStatusRetryTestTags.Retry),
    )
}

/**
 * A held agent's status sentence (web AgentStatusBadge wraps the chip for it; the app's chip is
 * one line, so the whole sentence sits on its own lines under it, as a failed start's copy does).
 */
@Composable
internal fun AgentBlockedStatusNotice(blocked: AgentBlockedState, modifier: Modifier = Modifier) {
    val text = blocked.localizedStatusLabel()
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RaftText(
            text = text,
            style = RaftTheme.typography.footnote,
            color = RaftTheme.colors.foregroundMuted,
            modifier = Modifier
                .weight(1f, fill = false)
                .testTag(AgentStatusRetryTestTags.Blocked)
                .semantics { contentDescription = text },
        )
    }
}
