package build.raft.app.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.AgentMigrationStepProgress
import build.raft.app.AgentReadinessTestTags
import build.raft.app.AgentStatusRetryTestTags
import build.raft.app.RaftColor
import build.raft.app.RaftStatusIndicator
import build.raft.app.data.AgentMigrationNotice
import build.raft.app.data.AgentMigrationReadHub
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.isMovingMigrationState
import build.raft.app.format.RaftFormatLocale
import build.raft.app.formatAgentMigrationPercent
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.app.stepProgress
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object AgentMovingTestTags {
    /** Web `sidebar-agent-moving` (`SidebarAgentMeta.tsx`). */
    const val SidebarMoving = "sidebar-agent-moving"

    /** Web `agent-dm-status-moving` (`AgentMovingStatusLink.tsx`). */
    const val DmHeaderMoving = "agent-dm-status-moving"

    /** Web `agent-status-moving` (`AgentMovingBadge.tsx`). */
    const val ProfileStatusMoving = "agent-status-moving"
}

/**
 * In-memory signal asking an agent's profile to scroll to / expand its migration section after
 * tapping "Moving" / "Moving 43%" in the DM header or profile status chip (web `revealMove.ts`,
 * botiverse/slock #19917).
 */
internal data class AgentRevealMoveRequest(
    val id: Long,
    val agentId: String,
)

internal object AgentRevealMoveSignals {
    private val lock = SynchronizedObject()
    private var nextId = 0L
    private val mutableRequest = MutableStateFlow<AgentRevealMoveRequest?>(null)
    val request: StateFlow<AgentRevealMoveRequest?> = mutableRequest.asStateFlow()

    fun requestRevealMove(agentId: String) {
        val clean = agentId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            nextId += 1L
            mutableRequest.value = AgentRevealMoveRequest(id = nextId, agentId = clean)
        }
    }

    fun consumeRevealMove(agentId: String, requestId: Long) {
        synchronized(lock) {
            val current = mutableRequest.value
            if (current != null && current.id == requestId && current.agentId == agentId.trim()) {
                mutableRequest.value = null
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            mutableRequest.value = null
        }
    }
}

/**
 * Web `useRevealMove` (`components/agentMigration/revealMove.ts`): invokes [onReveal] once for
 * each reveal request targeting [agentId] as soon as [ready] is true.
 */
@Composable
internal fun AgentRevealMoveEffect(
    agentId: String,
    ready: Boolean,
    onReveal: () -> Unit,
) {
    val cleanId = agentId.trim()
    val pending by AgentRevealMoveSignals.request.collectAsState()
    val latestOnReveal by rememberUpdatedState(onReveal)
    LaunchedEffect(pending?.id, pending?.agentId, cleanId, ready) {
        val req = pending ?: return@LaunchedEffect
        if (!ready || req.agentId != cleanId) return@LaunchedEffect
        AgentRevealMoveSignals.consumeRevealMove(cleanId, req.id)
        latestOnReveal()
    }
}

/** Shell-provided shared migration read hub (DM header, profile status badge, migration section). */
internal val LocalAgentMigrationReadHub = staticCompositionLocalOf<AgentMigrationReadHub?> { null }

/** Test / visual-fixture override supplying a migration notice without network polling. */
internal val LocalAgentMigrationNoticeOverride = compositionLocalOf<((agentId: String) -> AgentMigrationNotice?)?> { null }

/**
 * Formats `"Moving 43%"` (or `"Moving"` when no download percentage is known yet) from [notice]
 * (web `useAgentMovingText`, botiverse/slock #19917).
 */
@Composable
internal fun formatAgentMovingText(notice: AgentMigrationNotice?): String {
    val progress = notice?.takeIf { isMovingMigrationState(it.state) }?.stepProgress()
    return if (progress is AgentMigrationStepProgress.Percent) {
        val locale = RaftFormatLocale.forLanguageTag(rememberRaftUiLocaleTag())
        stringResource(
            Res.string.activity_status_moving_percent,
            formatAgentMigrationPercent(progress.percent, locale),
        )
    } else {
        stringResource(Res.string.activity_status_moving)
    }
}

/**
 * Web `useAgentMovingText`: reads the shared migration loop only while [moving] is true and
 * formats `"Moving 43%"` (or `"Moving"` when no download share is known yet).
 */
@Composable
internal fun rememberAgentMovingText(
    serverId: String?,
    agentId: String?,
    moving: Boolean,
    noticeOverride: AgentMigrationNotice? = null,
): String {
    if (!moving) return stringResource(Res.string.activity_status_moving)
    if (noticeOverride != null) return formatAgentMovingText(noticeOverride)
    val cleanAgentId = agentId?.trim()?.takeIf { it.isNotEmpty() }
    val testOverride = LocalAgentMigrationNoticeOverride.current
    if (testOverride != null && cleanAgentId != null) {
        return formatAgentMovingText(testOverride(cleanAgentId))
    }
    val hub = LocalAgentMigrationReadHub.current
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    var lease by remember(hub, cleanServerId, cleanAgentId) { mutableStateOf<AgentMigrationReadHub.Lease?>(null) }
    DisposableEffect(hub, cleanServerId, cleanAgentId) {
        if (hub == null || cleanServerId == null || cleanAgentId == null) {
            lease = null
            return@DisposableEffect onDispose {}
        }
        val acquired = hub.acquire(ServerId(cleanServerId), MemberId(cleanAgentId), checkPlan = false)
        lease = acquired
        onDispose {
            acquired.release()
            if (lease === acquired) lease = null
        }
    }
    val storeState by remember(lease) {
        lease?.store?.state ?: MutableStateFlow(AgentMigrationState())
    }.collectAsState()
    return formatAgentMovingText(storeState.notice)
}

/**
 * Web `AgentMovingBadge` (`features/agent/AgentMovingBadge.tsx`, botiverse/slock #19917):
 * profile status chip while the agent moves ("Moving" / "Moving 43%") on the busy light, with no
 * Start/Retry action beside it. Clickable to reveal the migration section when [onRevealMove] is
 * provided (viewer has a migration section on this profile).
 */
@Composable
internal fun AgentMovingProfileBadge(
    text: String,
    onRevealMove: (() -> Unit)?,
    itemTop: Dp = 6.dp,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .padding(top = itemTop)
                .fillMaxWidth()
                .testTag(AgentStatusRetryTestTags.Row),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftBadge(
            text = text,
            appearance = RaftBadgeAppearance.Soft,
            variant = RaftBadgeVariant.Busy,
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .testTag(
                        if (onRevealMove != null) {
                            AgentMovingTestTags.ProfileStatusMoving
                        } else {
                            AgentReadinessTestTags.ProfileChip
                        }
                    ),
            onClick = onRevealMove,
            onClickLabel = onRevealMove?.let { text },
            icon = { RaftStatusIndicator(color = RaftColor.BrandYellow) },
        )
    }
}
