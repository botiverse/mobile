package build.raft.app.members.reminders

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AgentReminderRun
import build.raft.app.data.AgentReminderRunTask
import build.raft.app.data.AgentReminderRunsPage
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.DataResult
import build.raft.app.data.ReminderManagedBy
import build.raft.app.data.ScreenError
import build.raft.app.members.MembersAgentProfileInset
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftTaskStatus
import build.raft.designsystem.components.RaftTaskStatusPixel
import build.raft.designsystem.components.outlineColor
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.softColor
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private fun DataResult.NoPermission.isReminderForbidden(): Boolean =
    blocker.code == "server_forbidden"

private fun wireStatusToRaftTaskStatus(status: String): RaftTaskStatus =
    when (status.trim().lowercase()) {
        "backlog" -> RaftTaskStatus.Backlog
        "todo" -> RaftTaskStatus.Todo
        "in_progress" -> RaftTaskStatus.InProgress
        "in_review" -> RaftTaskStatus.InReview
        "done" -> RaftTaskStatus.Done
        "closed" -> RaftTaskStatus.Closed
        else -> RaftTaskStatus.Todo
    }

internal fun formatReminderRunTaskLabel(
    task: AgentReminderRunTask,
    dmPeerName: String?,
): String {
    task.ref?.takeIf { it.isNotBlank() }?.let { return it }
    if (task.channelType == "dm") {
        val cleanPeer = dmPeerName?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
        if (cleanPeer != null) return "dm:@$cleanPeer:#${task.taskNumber}"
    }
    return "#${task.taskNumber}"
}

@Composable
private fun ReminderRunTaskChip(
    task: AgentReminderRunTask,
    dmPeerName: String?,
    onOpenTask: ((AgentReminderRunTask) -> Unit)?,
) {
    val colors = RaftTheme.colors
    val controls = RaftTheme.controls
    val status = remember(task.status) { wireStatusToRaftTaskStatus(task.status) }
    val label = remember(task.ref, task.channelType, task.taskNumber, dmPeerName) {
        formatReminderRunTaskLabel(task, dmPeerName)
    }
    val shape = RoundedCornerShape(controls.compactRadius)
    Row(
        modifier = Modifier.testTag("reminder-run-task"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The chip keeps its whole ref; only the title beside it truncates (`botiverse/slock#19493`).
        Row(
            modifier =
                Modifier
                    .heightIn(min = controls.compactHeight)
                    .clip(shape)
                    .background(status.softColor(colors), shape)
                    .then(status.outlineColor(colors)?.let { Modifier.border(1.dp, it, shape) } ?: Modifier)
                    .then(
                        if (onOpenTask != null) {
                            Modifier.raftClickable(
                                onClick = { onOpenTask(task) },
                                shape = shape,
                                tier = RaftHoverTier.Medium,
                            )
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp)
                    .testTag("reminder-run-task-chip-${task.id}"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftTaskStatusPixel(status)
            RaftText(
                text = label,
                style = RaftTheme.typography.caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        RaftText(
            text = task.title,
            style = RaftTheme.typography.caption,
            color = colors.foregroundMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/** Tasks created during the turn after a reminder fired (web `ReminderRunTasks.tsx`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReminderRunTasks(
    line: RunTasksLine,
    resolveDmPeerName: ((channelId: String) -> String?)?,
    onOpenTask: ((AgentReminderRunTask) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    when (line) {
        RunTasksLine.None -> Unit
        is RunTasksLine.HiddenOnly -> {
            val text =
                stringResource(
                    if (line.count == 1) {
                        Res.string.agent_reminder_runs_tasks_hidden_only_one
                    } else {
                        Res.string.agent_reminder_runs_tasks_hidden_only_other
                    },
                    line.count,
                )
            RaftText(
                text = text,
                style = RaftTheme.typography.caption,
                color = RaftTheme.colors.foregroundMuted,
                modifier = modifier.testTag("reminder-run-tasks"),
            )
        }
        is RunTasksLine.Tasks -> {
            FlowRow(
                modifier = modifier.fillMaxWidth().testTag("reminder-run-tasks"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RaftText(
                    text = stringResource(Res.string.agent_reminder_runs_tasks_created),
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                )
                line.tasks.forEach { task ->
                    val peerName = if (task.channelType == "dm") resolveDmPeerName?.invoke(task.channelId) else null
                    ReminderRunTaskChip(task = task, dmPeerName = peerName, onOpenTask = onOpenTask)
                }
                if (line.hidden > 0) {
                    RaftText(
                        text = stringResource(Res.string.agent_reminder_runs_tasks_hidden_more, line.hidden),
                        style = RaftTheme.typography.caption,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderPlainGroupRow(
    divider: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        if (divider) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp)
                        .height(1.dp)
                        .background(colors.lineHairline)
            )
        }
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            content()
        }
    }
}

/** One settled fire row (web `ReminderRunRow.tsx`): mono bold time (+ due time/date if late), state, tasks. */
@Composable
internal fun ReminderRunRow(
    run: AgentReminderRun,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    divider: Boolean,
    resolveDmPeerName: ((channelId: String) -> String?)?,
    onOpenTask: ((AgentReminderRunTask) -> Unit)?,
) {
    val state = remember(run) { reminderRunState(run) }
    val tone = remember(state) { reminderRunTone(state) }
    val tasksLine = remember(run) { runTasksLine(run) }
    val firedClock = remember(run.firedAt, timeContext) { formatReminderClockAt(run.firedAt, timeContext) }
    val scheduledText =
        if (state is ReminderRunState.Late) {
            formatRunScheduledFor(run, timeContext, nowEpochMillis)
        } else {
            null
        }
    val stateText = formatRunState(state)
    ReminderPlainGroupRow(
        divider = divider,
        modifier = Modifier.testTag("reminder-run-${run.runId}"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    text = firedClock,
                    style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Bold),
                    color = RaftTheme.colors.foreground,
                    modifier = Modifier.testTag("reminder-run-time"),
                )
                if (scheduledText != null) {
                    RaftText(
                        text = scheduledText,
                        style = RaftTheme.typography.monoMeta,
                        color = RaftTheme.colors.foregroundMuted,
                        modifier = Modifier.testTag("reminder-run-scheduled"),
                    )
                }
            }
            ReminderStateWords(
                text = stateText,
                tone = tone,
                testTag = "reminder-run-state-${run.runId}",
            )
            ReminderRunTasks(
                line = tasksLine,
                resolveDmPeerName = resolveDmPeerName,
                onOpenTask = onOpenTask,
            )
        }
    }
}

@Composable
private fun ReminderRowSkeletonList(count: Int) {
    RaftListRowGroup(Modifier.fillMaxWidth()) {
        repeat(count) { index ->
            ReminderPlainGroupRow(divider = index > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RaftSkeleton(Modifier.fillMaxWidth(0.45f).height(14.dp))
                    RaftSkeleton(Modifier.fillMaxWidth(0.75f).height(12.dp))
                }
            }
        }
    }
}

/**
 * Single reminder detail page pushed over Reminders in Profile v2 (`reminder_runs_v0`,
 * web `ReminderDetailPage.tsx` + `ReminderRunHistory.tsx`). View-only.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReminderDetailPage(
    reminderId: String,
    reminder: AgentReminderSummary?,
    loading: Boolean,
    error: ScreenError?,
    onRetryList: (() -> Unit)?,
    managedBy: ReminderManagedBy?,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    onOpenMessageRef: (String) -> Unit,
    loadRuns: (suspend (reminderId: String, before: String?, limit: Int) -> DataResult<AgentReminderRunsPage>)?,
    resolveDmPeerName: ((channelId: String) -> String?)? = null,
    onOpenTask: ((AgentReminderRunTask) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography

    if (reminder == null) {
        LazyColumn(
            modifier = modifier.fillMaxSize().raftSafeAreaHorizontalPadding().testTag("reminder-detail-missing"),
            contentPadding = PaddingValues(top = RaftAppSpacing.Sm, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
        ) {
            item(key = "missing-state") {
                Box(modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset)) {
                    when {
                        loading -> ReminderRowSkeletonList(count = 3)
                        error != null -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                RaftBanner(
                                    description =
                                        error.serverMessage?.takeIf { it.isNotBlank() }
                                            ?: stringResource(Res.string.agent_reminders_load_failed),
                                    status = RaftBannerStatus.Warning,
                                    size = RaftBannerSize.Sm,
                                    action =
                                        onRetryList?.let { retry ->
                                            {
                                                RaftButton(
                                                    text = stringResource(Res.string.common_retry),
                                                    onClick = retry,
                                                    variant = RaftButtonVariant.Default,
                                                    size = RaftButtonSize.Md,
                                                )
                                            }
                                        },
                                    modifier = Modifier.fillMaxWidth().testTag("reminder-detail-error"),
                                )
                                RaftTraceIdNote(traceId = error.traceId)
                            }
                        }
                        else -> {
                            RaftText(
                                text = stringResource(Res.string.agent_reminder_runs_detail_not_found),
                                style = typography.callout,
                                color = colors.foregroundMuted,
                                modifier = Modifier.testTag("reminder-detail-not-found"),
                            )
                        }
                    }
                }
            }
        }
        return
    }

    var runsState by remember(reminderId) { mutableStateOf<ReminderRunsState>(ReminderRunsState.Loading) }
    var reloadNonce by remember(reminderId) { mutableIntStateOf(0) }
    val latestLoadRuns by rememberUpdatedState(loadRuns)
    val latestReminderId by rememberUpdatedState(reminderId)
    val latestReloadNonce by rememberUpdatedState(reloadNonce)
    val hasLoader = loadRuns != null
    val scope = rememberCoroutineScope()

    LaunchedEffect(reminderId, reloadNonce, hasLoader) {
        val loader = latestLoadRuns
        if (loader == null) {
            runsState = reduceReminderRuns(runsState, ReminderRunsAction.FirstFailed(forbidden = false))
            return@LaunchedEffect
        }
        runsState = reduceReminderRuns(runsState, ReminderRunsAction.Reload)
        val result =
            try {
                loader(reminderId, null, REMINDER_RUNS_PAGE_SIZE)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                DataResult.Error(ScreenError(code = "reminder_runs_load_failed", retryable = true))
            }
        when (result) {
            is DataResult.Content -> {
                runsState = reduceReminderRuns(runsState, ReminderRunsAction.FirstPage(result.data))
            }
            is DataResult.NoPermission -> {
                if (result.isReminderForbidden()) {
                    ReminderAccessRegistry.markForbidden(reminderId)
                    runsState = reduceReminderRuns(runsState, ReminderRunsAction.FirstFailed(forbidden = true))
                } else {
                    runsState =
                        reduceReminderRuns(
                            runsState,
                            ReminderRunsAction.FirstFailed(forbidden = false, traceId = result.blocker.traceId),
                        )
                }
            }
            is DataResult.Error -> {
                runsState =
                    reduceReminderRuns(
                        runsState,
                        ReminderRunsAction.FirstFailed(forbidden = false, traceId = result.error.traceId),
                    )
            }
            is DataResult.Empty -> {
                runsState =
                    reduceReminderRuns(
                        runsState,
                        ReminderRunsAction.FirstPage(AgentReminderRunsPage(runs = emptyList(), nextCursor = null)),
                    )
            }
        }
    }

    fun loadMoreRuns() {
        val cursor = nextRunsCursor(runsState) ?: return
        val loader = latestLoadRuns ?: return
        val targetId = reminderId
        val startedNonce = reloadNonce
        runsState = reduceReminderRuns(runsState, ReminderRunsAction.MoreStarted)
        scope.launch {
            val result =
                try {
                    loader(targetId, cursor, REMINDER_RUNS_PAGE_SIZE)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError(code = "reminder_runs_load_more_failed", retryable = true))
                }
            if (targetId != latestReminderId || startedNonce != latestReloadNonce) return@launch
            when (result) {
                is DataResult.Content -> {
                    runsState = reduceReminderRuns(runsState, ReminderRunsAction.MorePage(result.data))
                }
                is DataResult.NoPermission -> {
                    if (result.isReminderForbidden()) {
                        ReminderAccessRegistry.markForbidden(targetId)
                        runsState = reduceReminderRuns(runsState, ReminderRunsAction.MoreFailed(forbidden = true))
                    } else {
                        runsState =
                            reduceReminderRuns(
                                runsState,
                                ReminderRunsAction.MoreFailed(forbidden = false, traceId = result.blocker.traceId),
                            )
                    }
                }
                is DataResult.Error -> {
                    runsState =
                        reduceReminderRuns(
                            runsState,
                            ReminderRunsAction.MoreFailed(forbidden = false, traceId = result.error.traceId),
                        )
                }
                is DataResult.Empty -> {
                    runsState =
                        reduceReminderRuns(
                            runsState,
                            ReminderRunsAction.MorePage(AgentReminderRunsPage(runs = emptyList(), nextCursor = null)),
                        )
                }
            }
        }
    }

    val oneTime = remember(reminder) { reminderSchedule(reminder) is ReminderSchedule.Once }
    val rowState = remember(reminder, managedBy, nowEpochMillis) {
        reminderRowState(reminder = reminder, managedBy = managedBy, nowMs = nowEpochMillis)
    }
    val showHeaderState =
        rowState is ReminderRowState.MissedRecent ||
            rowState is ReminderRowState.MissedSince ||
            (oneTime && reminder.status == "fired")
    val headerStateText = if (showHeaderState) formatReminderRowState(rowState, timeContext, nowEpochMillis) else null
    val scheduleText =
        if (oneTime) {
            val targetIso = if (reminder.status == "fired") reminder.firedAt ?: reminder.fireAt else reminder.fireAt
            stringResource(
                Res.string.agent_reminder_runs_once,
                formatReminderWhen(targetIso.orEmpty(), timeContext, nowEpochMillis),
            )
        } else {
            reminderScheduleLine(reminder, timeContext, nowEpochMillis)
        }

    val readyState = runsState as? ReminderRunsState.Ready
    val dayGroups =
        remember(readyState?.runs, timeContext) {
            readyState?.runs?.let { runs ->
                groupRunsByDay(runs) { run -> reminderCalendarDayKey(run.firedAt, timeContext) }
            }.orEmpty()
        }

    LazyColumn(
        modifier = modifier.fillMaxSize().raftSafeAreaHorizontalPadding().testTag("reminder-detail"),
        contentPadding = PaddingValues(bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
    ) {
        item(key = "detail-header-$reminderId") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset, vertical = RaftAppSpacing.Sm),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RaftText(
                    text = reminder.title,
                    style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                    modifier = Modifier.testTag("reminder-detail-title"),
                )
                RaftText(
                    text = scheduleText,
                    style = typography.body,
                    color = colors.foreground,
                    modifier = Modifier.testTag("reminder-detail-schedule"),
                )
                if (headerStateText != null) {
                    ReminderStateWords(
                        text = headerStateText,
                        tone = reminderRowTone(rowState),
                        testTag = "reminder-detail-state",
                    )
                }
                ReminderSetInLink(
                    reminder = reminder,
                    timeContext = timeContext,
                    nowEpochMillis = nowEpochMillis,
                    onOpenMessageRef = onOpenMessageRef,
                )
            }
        }

        item(key = "runs-eyebrow-$reminderId") {
            RaftSectionEyebrow(
                text = stringResource(Res.string.agent_reminder_runs_heading),
                modifier = Modifier.padding(horizontal = MembersAgentProfileInset + 4.dp, vertical = 4.dp).testTag("reminder-runs"),
            )
        }

        when (val current = runsState) {
            ReminderRunsState.Loading -> {
                item(key = "runs-loading") {
                    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset).testTag("reminder-runs-loading")) {
                        ReminderRowSkeletonList(count = 6)
                    }
                }
            }
            ReminderRunsState.Forbidden -> {
                item(key = "runs-forbidden") {
                    RaftText(
                        text = stringResource(Res.string.agent_reminder_runs_forbidden),
                        style = typography.callout,
                        color = colors.foregroundMuted,
                        modifier = Modifier.padding(horizontal = MembersAgentProfileInset).testTag("reminder-runs-forbidden"),
                    )
                }
            }
            is ReminderRunsState.Error -> {
                item(key = "runs-error") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RaftBanner(
                            description = stringResource(Res.string.agent_reminder_runs_load_failed),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            action = {
                                RaftButton(
                                    text = stringResource(Res.string.common_retry),
                                    onClick = { reloadNonce += 1 },
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                )
                            },
                            modifier = Modifier.fillMaxWidth().testTag("reminder-runs-error"),
                        )
                        RaftTraceIdNote(traceId = current.traceId)
                    }
                }
            }
            is ReminderRunsState.Ready -> {
                if (current.runs.isEmpty()) {
                    item(key = "runs-empty") {
                        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset)) {
                            RaftListRowGroup(Modifier.fillMaxWidth()) {
                                val emptyText =
                                    if (emptyRunsState(reminder.hasRunFields, reminder.lastRun) == EmptyRunsState.NeverRan) {
                                        stringResource(Res.string.agent_reminder_runs_state_never_ran)
                                    } else {
                                        stringResource(Res.string.agent_reminder_runs_none_recent)
                                    }
                                ReminderPlainGroupRow(divider = false) {
                                    ReminderStateWords(
                                        text = emptyText,
                                        tone = ReminderTone.Muted,
                                        testTag = "reminder-runs-none",
                                    )
                                }
                            }
                        }
                    }
                } else {
                    dayGroups.forEach { group ->
                        stickyHeader(key = "run-day-head-${group.day}") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(colors.layerCanvas)
                                        .padding(horizontal = MembersAgentProfileInset + 4.dp, vertical = 6.dp)
                                        .testTag("reminder-run-day-heading-${group.day}")
                            ) {
                                RaftSectionEyebrow(
                                    text = formatRunDayHeading(group.day, timeContext, nowEpochMillis),
                                )
                            }
                        }
                        item(key = "run-day-rows-${group.day}") {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = MembersAgentProfileInset)
                                        .testTag("reminder-run-day-${group.day}")
                            ) {
                                RaftListRowGroup(Modifier.fillMaxWidth()) {
                                    group.runs.forEachIndexed { index, run ->
                                        ReminderRunRow(
                                            run = run,
                                            timeContext = timeContext,
                                            nowEpochMillis = nowEpochMillis,
                                            divider = index > 0,
                                            resolveDmPeerName = resolveDmPeerName,
                                            onOpenTask = onOpenTask,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "runs-footer") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = MembersAgentProfileInset, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val moreFailed = current.moreFailed
                        if (moreFailed is ReminderRunsMoreFailure.Error) {
                            RaftBanner(
                                description = stringResource(Res.string.agent_reminder_runs_more_failed),
                                status = RaftBannerStatus.Warning,
                                size = RaftBannerSize.Sm,
                                modifier = Modifier.fillMaxWidth().testTag("reminder-runs-more-error"),
                            )
                            RaftTraceIdNote(traceId = moreFailed.traceId)
                        }
                        when {
                            moreFailed is ReminderRunsMoreFailure.Forbidden -> {
                                RaftText(
                                    text = stringResource(Res.string.agent_reminder_runs_forbidden),
                                    style = typography.caption,
                                    color = colors.foregroundMuted,
                                    modifier = Modifier.testTag("reminder-runs-forbidden"),
                                )
                            }
                            current.nextCursor != null -> {
                                RaftButton(
                                    text = stringResource(Res.string.agent_reminder_runs_load_more),
                                    onClick = { loadMoreRuns() },
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                    loading = current.loadingMore,
                                    modifier = Modifier.testTag("reminder-runs-load-more"),
                                )
                            }
                            else -> {
                                RaftText(
                                    text = stringResource(Res.string.agent_reminder_runs_end),
                                    style = typography.caption,
                                    color = colors.foregroundMuted,
                                    modifier = Modifier.testTag("reminder-runs-end"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
