package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentWorkerOpenTimeline
import build.raft.app.data.AgentWorkerRow
import build.raft.app.data.AgentWorkerState
import build.raft.app.data.AgentWorkersIntent
import build.raft.app.data.AgentWorkersLoadStatus
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.fullObjectRefs
import build.raft.app.data.sortedByStart
import build.raft.app.data.toOpenTimelineOrNull
import build.raft.app.data.workerLabelOrNull
import build.raft.app.model.MemberId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowChevron
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowMeta
import build.raft.designsystem.components.RaftListRowValue
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonVariant

/** Maximum active Worker rows shown on the profile before `"Show all {count}"` (web `WORKERS_SHOWN = 3`). */
internal const val MEMBERS_AGENT_ACTIVE_WORKERS_SHOWN = 3

internal const val MembersAgentActiveWorkersTag = "agent-active-workers"
internal const val MembersAgentActiveWorkersShowAllTag = "agent-active-workers-all"
internal const val MembersAgentActiveWorkersSkeletonTag = "agent-active-workers-skeleton"
internal const val MembersAgentActiveWorkersShowAllSkeletonTag = "agent-active-workers-all-skeleton"

internal fun membersAgentActiveWorkerRowTag(worker: String): String = "agent-active-worker-$worker"

internal fun membersAgentActiveWorkerSkeletonRowTag(index: Int): String = "agent-active-worker-skeleton-$index"

/**
 * One-shot navigation request from Profile › Active Workers into Activity › Workers (`slock#19515`
 * `workersViewRequest.ts`). [timeline] null opens the Workers list; non-null opens that launch's
 * timeline directly.
 */
internal data class MembersAgentWorkersOpenRequest(
    val id: Long,
    val timeline: AgentWorkerOpenTimeline?,
)

/**
 * Profile active Workers group shown directly beneath the Now card (`AgentActiveWorkers.tsx`,
 * `slock#19515` + `slock#19525`):
 * - Lists the agent's live Workers (oldest started first, ties broken numerically `w2` before `w10`),
 *   capped at [MEMBERS_AGENT_ACTIVE_WORKERS_SHOWN] (3) with a trailing `"Show all {count}"` row when more exist.
 * - Renders nothing while [workers] is null, the Computer is offline, the snapshot is stale/unknown,
 *   or there are no live rows visible to this viewer (`omitted` alone never shows the section or adds to count).
 * - Tapping a row with a `launchId` opens that Worker's timeline in Activity; rows from older Computers
 *   without `launchId` are non-interactive with no chevron. Stop stays in Activity only.
 */
@Composable
internal fun MembersAgentActiveWorkersSection(
    agentId: MemberId,
    workers: MembersAgentWorkersBinding?,
    onOpenWorkers: (AgentWorkerOpenTimeline?) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Presence-reported `runningWorkers` count while the first `/workers` read is still loading:
     * reserves `min(N, 3)` skeleton rows (+ Show all placeholder when `N > 3`) so rows below do
     * not jump down when the snapshot arrives (`#triage:1426658e msg=51b1b729`).
     */
    expectedRunningWorkers: Int? = null,
) {
    if (workers == null) return
    val state by workers.state.collectAsState()
    val latestOnIntent by rememberUpdatedState(workers.onIntent)
    LaunchedEffect(workers.state, !workers.computerOffline) {
        latestOnIntent(AgentWorkersIntent.SetProfileActive(!workers.computerOffline))
    }
    DisposableEffect(workers.state) {
        onDispose {
            latestOnIntent(AgentWorkersIntent.SetProfileActive(false))
        }
    }
    if (workers.computerOffline) return
    val isLoadingFirstRead = state.agentId != agentId || state.status == AgentWorkersLoadStatus.Loading
    if (isLoadingFirstRead) {
        val expectedCount = expectedRunningWorkers?.takeIf { it > 0 } ?: return
        MembersAgentActiveWorkersSkeleton(expectedCount = expectedCount, modifier = modifier)
        return
    }
    if (state.status != AgentWorkersLoadStatus.Known || state.stale || state.workers.isEmpty()) return

    val rows = remember(state.workers) { state.workers.sortedByStart() }
    val shown = remember(rows) { rows.take(MEMBERS_AGENT_ACTIVE_WORKERS_SHOWN) }
    val nowMillis = if (state.nowMillis > 0L) state.nowMillis else defaultNowMillis()

    Column(
        modifier = modifier.fillMaxWidth().testTag(MembersAgentActiveWorkersTag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftSectionEyebrow(
            text = stringResource(Res.string.member_activity_workers_title),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        RaftListRowGroup(modifier = Modifier.fillMaxWidth()) {
            shown.forEachIndexed { index, row ->
                MembersAgentActiveWorkerRow(
                    row = row,
                    nowMillis = nowMillis,
                    divider = index > 0,
                    onOpen = onOpenWorkers,
                )
            }
            if (rows.size > MEMBERS_AGENT_ACTIVE_WORKERS_SHOWN) {
                RaftListRow(
                    title = stringResource(Res.string.agent_profile_workers_show_all, rows.size),
                    variant = RaftListRowVariant.Plain,
                    divider = true,
                    onClick = { onOpenWorkers(null) },
                    trailing = { RaftListRowChevron() },
                    modifier = Modifier.testTag(MembersAgentActiveWorkersShowAllTag),
                )
            }
        }
    }
}

@Composable
private fun MembersAgentActiveWorkerRow(
    row: AgentWorkerRow,
    nowMillis: Long,
    divider: Boolean,
    onOpen: (AgentWorkerOpenTimeline?) -> Unit,
) {
    val timeline = remember(row) { row.toOpenTimelineOrNull() }
    val objects = remember(row) { row.fullObjectRefs() }
    val title =
        when {
            objects.isEmpty() ->
                workerLabelOrNull(row.label) ?: stringResource(Res.string.member_activity_workers_no_conversation)
            objects.size == 1 && !row.taskTitle.isNullOrBlank() ->
                "${objects[0]} ${row.taskTitle}"
            else ->
                membersWorkerJoinObjectsLocalized(objects)
        }
    val sinceEpochMillis = row.sinceEpochMillis
    val value =
        when {
            row.state == AgentWorkerState.Starting ->
                stringResource(Res.string.member_activity_workers_starting)
            sinceEpochMillis != null && nowMillis > 0L ->
                membersWorkerSpanText(nowMillis - sinceEpochMillis)
            else -> null
        }
    RaftListRow(
        title = title,
        variant = RaftListRowVariant.Plain,
        divider = divider,
        onClick = timeline?.let { target -> { onOpen(target) } },
        leading = { RaftListRowMeta(row.worker) },
        trailing = {
            if (value != null) {
                RaftListRowValue(value)
            }
            if (timeline != null) {
                RaftListRowChevron()
            }
        },
        modifier = Modifier.testTag(membersAgentActiveWorkerRowTag(row.worker)),
    )
}

@Composable
private fun MembersAgentActiveWorkersSkeleton(
    expectedCount: Int,
    modifier: Modifier = Modifier,
) {
    val rowCount = minOf(expectedCount, MEMBERS_AGENT_ACTIVE_WORKERS_SHOWN)
    Column(
        modifier = modifier.fillMaxWidth().testTag(MembersAgentActiveWorkersTag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftSectionEyebrow(
            text = stringResource(Res.string.member_activity_workers_title),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        RaftListRowGroup(modifier = Modifier.fillMaxWidth().testTag(MembersAgentActiveWorkersSkeletonTag)) {
            repeat(rowCount) { index ->
                if (index > 0) {
                    RaftSeparator()
                }
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .testTag(membersAgentActiveWorkerSkeletonRowTag(index)),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftSkeleton(modifier = Modifier.width(24.dp), variant = RaftSkeletonVariant.Line)
                    RaftSkeleton(modifier = Modifier.weight(1f), variant = RaftSkeletonVariant.Line)
                    RaftSkeleton(modifier = Modifier.width(36.dp), variant = RaftSkeletonVariant.Line)
                }
            }
            if (expectedCount > MEMBERS_AGENT_ACTIVE_WORKERS_SHOWN) {
                RaftSeparator()
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .testTag(MembersAgentActiveWorkersShowAllSkeletonTag),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftSkeleton(modifier = Modifier.width(96.dp), variant = RaftSkeletonVariant.Line)
                }
            }
        }
    }
}
