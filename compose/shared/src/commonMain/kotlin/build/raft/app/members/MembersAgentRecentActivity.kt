package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import build.raft.app.currentRaftEffectiveDateTimeContext
import build.raft.app.data.AgentActivityOverviewStatus
import build.raft.app.data.AgentActivityRecentStep
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentWorkerOpenTimeline
import build.raft.app.data.SentMessagePreview
import build.raft.app.data.offsetMinutesAt
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.MillisPerDay
import build.raft.app.model.MillisPerMinute
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.civilDateFromEpochDay
import build.raft.app.model.floorDiv
import build.raft.app.model.formatRaftLocalClock
import build.raft.app.model.formatRaftTimestampClockWithSeconds
import build.raft.app.raftLocalizedShortDateTime
import build.raft.app.raftLocalizedShortMonth
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftOtterIndicator
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftStepStatus
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.text.forCjkLineBox
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.roundToInt

/*
 * The agent profile's "Recent activity" (web packages/web/src/features/agent/AgentRecentActivity.tsx
 * and components/agent/AgentNowCard.tsx at botiverse/slock staging, xxchan 2026-11-05): the
 * agent's status as its first line beside Ottie, who the running (else the last) turn answers and
 * what it did, then its last few turns one line each; the heading opens the Activity tab. The
 * turns are the Activity overview's ([build.raft.app.data.SharedAgentActivityOverviewStore]).
 */

/** Finished turns the profile lists under what the agent is doing now (web `RECENT_TURNS`). */
internal const val MembersAgentRecentActivityTurns = 3

/**
 * What the profile needs to show Recent activity; null where it shows none: not
 * [membersAgentShowsRecentActivity], or no overview to read the turns from (the Activity tab is
 * then the raw log alone).
 */
internal class MembersAgentRecentActivityInputs(
    val overview: MembersAgentActivityOverviewBinding,
    val serverId: String?,
    /** The viewer's clock, for the turns' times. */
    val timeContext: RaftTimeContext,
    /** Opens the Activity tab (its Overview). */
    val onOpenActivity: () -> Unit,
    /** Active Workers binding for Profile v1 (`slock#19515`); null when `worker_v1` off or not permitted. */
    val workers: MembersAgentWorkersBinding? = null,
    /** Opens Activity › Workers (null) or a specific Worker's timeline (`slock#19515`). */
    val onOpenWorkers: ((AgentWorkerOpenTimeline?) -> Unit)? = null,
    /** Presence-reported live Worker count for skeleton height reservation while loading. */
    val expectedRunningWorkers: Int? = null,
)

/** Web AgentDetailPanel `showRecentActivity`: the viewer sees the Activity tab and the agent is not archived. */
internal fun membersAgentShowsRecentActivity(
    visibleTabs: List<MembersAgentDetailTab>,
    deleted: Boolean,
): Boolean = MembersAgentDetailTab.Activity in visibleTabs && !deleted

/**
 * Web AgentNowCard's Ottie: typing while the agent works, puzzled on an error, resting otherwise.
 */
internal fun membersAgentRecentActivityOtter(status: AgentStatus?): RaftStepStatus =
    when (status) {
        AgentStatus.Working, AgentStatus.Thinking -> RaftStepStatus.Process
        AgentStatus.Error -> RaftStepStatus.Error
        else -> RaftStepStatus.Wait
    }

@Composable
private fun MembersAgentRecentActivityAfterMotionEffects(
    overview: MembersAgentActivityOverviewBinding,
    agentId: MemberId,
    liveActivity: String?,
    serverId: String?,
) {
    if (rememberMemberDetailMotionSettled()) {
        MembersAgentActivityOverviewEffects(overview, agentId, liveActivity, serverId)
    }
}

/**
 * The profile's Recent activity for [agentId]: follows the agent's turns as the Activity overview
 * does (the same store and effects) and shows them in [MembersAgentRecentActivityCard]. [status]
 * is the profile's status ([MembersAgentProfileStatus]); it shows before any turn has loaded, and a
 * failed load leaves the card with the status alone (web).
 */
@Composable
internal fun MembersAgentRecentActivity(
    agentId: MemberId,
    liveActivity: String?,
    inputs: MembersAgentRecentActivityInputs,
    otter: RaftStepStatus,
    modifier: Modifier = Modifier,
    status: @Composable () -> Unit,
) {
    MembersAgentRecentActivityAfterMotionEffects(inputs.overview, agentId, liveActivity, inputs.serverId)
    val state by inputs.overview.state.collectAsState()
    // Another agent's turns never show while this one's load (the store is the detail page's).
    val shown = state.takeIf { it.agentId == agentId && it.status == AgentActivityOverviewStatus.Loaded }
    val finished = shown?.finishedTurns.orEmpty()
    val running = shown?.running
    val sentPreviews =
        rememberObservedSentMessagePreviews(
            binding = inputs.overview.sentPreviews,
            finishedTurns = finished,
            running = running,
            reloadSeq = shown?.turnsReloadSeq ?: 0L,
        )
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        MembersAgentRecentActivityCard(
            finished = finished,
            running = running,
            otter = otter,
            timeContext = inputs.timeContext,
            onOpenActivity = inputs.onOpenActivity,
            sentPreviews = sentPreviews,
            serverId = inputs.serverId,
            resolveAgentName = inputs.overview.sentPreviews?.resolveAgentName,
            status = status,
        )
        if (inputs.workers != null && inputs.onOpenWorkers != null) {
            MembersAgentActiveWorkersSection(
                agentId = agentId,
                workers = inputs.workers,
                onOpenWorkers = inputs.onOpenWorkers,
                expectedRunningWorkers = inputs.expectedRunningWorkers,
            )
        }
    }
}

@Composable
internal fun rememberObservedSentMessagePreviews(
    binding: MembersAgentNowSentPreviewsBinding?,
    finishedTurns: List<AgentActivityTurn>,
    running: AgentActivityTurn? = null,
    reloadSeq: Long = 0L,
): Map<MessageId, SentMessagePreview> {
    if (binding == null) return emptyMap()
    val shownTurns =
        remember(finishedTurns, running) {
            membersAgentNowRows(
                finished = finishedTurns,
                running = running,
                limit = MembersAgentRecentActivityTurns,
            ).mapNotNull { (it as? MembersAgentNowRow.Turn)?.turn }
        }
    LaunchedEffect(binding, shownTurns, reloadSeq) {
        binding.followTurns(shownTurns)
    }
    val rawPreviews by binding.previews.collectAsState()
    val localDeletes by binding.localDeletes.collectAsState()
    return remember(rawPreviews, localDeletes) {
        if (localDeletes.hiddenForMe.isEmpty() && localDeletes.forEveryone.isEmpty()) {
            rawPreviews
        } else {
            rawPreviews.filterKeys { id -> !localDeletes.isLocallyDeleted(id.value) }
        }
    }
}

/**
 * Web AgentNowCard with the profile's `status` and `recentRows`: the "Recent activity ›" heading
 * (opens the Activity tab), Ottie beside the [status] and the focus line, then up to
 * [MembersAgentRecentActivityTurns] finished turns. [finished]: newest first; [running]: the turn
 * still running, if any.
 */
@Composable
internal fun MembersAgentRecentActivityCard(
    finished: List<AgentActivityTurn>,
    running: AgentActivityTurn?,
    otter: RaftStepStatus,
    timeContext: RaftTimeContext,
    onOpenActivity: () -> Unit,
    modifier: Modifier = Modifier,
    sentPreviews: Map<MessageId, SentMessagePreview> = emptyMap(),
    serverId: String? = null,
    resolveAgentName: ((String) -> String?)? = null,
    status: @Composable () -> Unit,
) {
    MembersAgentNowCard(
        finished = finished,
        running = running,
        otter = otter,
        timeContext = timeContext,
        modifier = modifier,
        onOpenActivity = onOpenActivity,
        recentRows = MembersAgentRecentActivityTurns,
        sentPreviews = sentPreviews,
        serverId = serverId,
        resolveAgentName = resolveAgentName,
    ) {
        // The status's parts 6dp apart, as under the hero (web AgentStatusBadge).
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) { status() }
    }
}

/**
 * Web AgentNowCard (components/agent/AgentNowCard.tsx), the one card of the profile and the
 * Activity overview (botiverse/slock #13108): Ottie ([otter]) beside what the agent is doing now
 * ([status]: the profile's status, or the overview's own headline, the web's `status` prop and
 * its absence), then who the running (else the last) turn answers and what it has done. The
 * profile adds the "Recent activity ›" heading that opens the Activity tab ([onOpenActivity]) and
 * its last [recentRows] finished turns; the overview shows neither. [finished]: newest first;
 * [running]: the turn still running, if any.
 */
@Composable
internal fun MembersAgentNowCard(
    finished: List<AgentActivityTurn>,
    running: AgentActivityTurn?,
    otter: RaftStepStatus,
    timeContext: RaftTimeContext,
    modifier: Modifier = Modifier,
    onOpenActivity: (() -> Unit)? = null,
    recentRows: Int = 0,
    sentPreviews: Map<MessageId, SentMessagePreview> = emptyMap(),
    serverId: String? = null,
    resolveAgentName: ((String) -> String?)? = null,
    status: @Composable ColumnScope.() -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val focus = running ?: finished.firstOrNull()
    val rows = membersAgentNowRows(finished = finished, running = running, limit = recentRows)
    RaftCard(modifier = modifier.fillMaxWidth().testTag("agent-now-card")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onOpenActivity != null) {
                // Web SectionEyebrow as a button, with its chevron.
                Row(
                    modifier = Modifier
                        .raftClickable(onClick = onOpenActivity, shape = RoundedCornerShape(2.dp))
                        .testTag("agent-now-open-activity"),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftSectionEyebrow(text = stringResource(Res.string.member_recent_activity_title))
                    RaftGlyphIcon(RaftGlyph.ChevronRight, size = 14.dp, color = colors.foregroundHint)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftOtterIndicator(otter)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    status()
                    focus?.let { turn ->
                        val trigger = membersActivityOverviewCompactTriggerText(turn.trigger, serverId, resolveAgentName)
                            ?: stringResource(Res.string.member_recent_activity_trigger_unknown)
                        val actions = membersActivityOverviewActionsText(turn.actions, turn.messagesSent)
                        RaftText(
                            text = stringResource(
                                if (running != null) Res.string.member_recent_activity_this_turn
                                else Res.string.member_recent_activity_last_turn,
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
                    // Web `border-t border-line-hairline pt-3`.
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
        }
    }
}

/** One line under the Now card's focus line: a running turn's recent step, or a finished turn. */
internal sealed interface MembersAgentNowRow {
    data class Step(val step: AgentActivityRecentStep) : MembersAgentNowRow

    data class Turn(val turn: AgentActivityTurn) : MembersAgentNowRow
}

/**
 * Resolves the Now card's lines (at most [limit], rd#1711 / botiverse/slock#19440):
 * - While a turn runs (`running != null`): `running.recentSteps` first (newest first, up to [limit]),
 *   then the newest [finished] turns to fill the remaining slots.
 * - Idle (`running == null`): [finished] after the focus turn (`finished[0]`), up to [limit].
 */
internal fun membersAgentNowRows(
    finished: List<AgentActivityTurn>,
    running: AgentActivityTurn?,
    limit: Int = MembersAgentRecentActivityTurns,
): List<MembersAgentNowRow> {
    if (limit <= 0) return emptyList()
    if (running == null) {
        return finished.drop(1).take(limit).map(MembersAgentNowRow::Turn)
    }
    val steps = running.recentSteps.take(limit).map(MembersAgentNowRow::Step)
    val remaining = (limit - steps.size).coerceAtLeast(0)
    val turns = finished.take(remaining).map(MembersAgentNowRow::Turn)
    return steps + turns
}

/** The rows' time labels, texts, step parts, and badge rows, for tests. */
internal const val MembersAgentRecentTurnTimeTag = "agent-now-row-time"
internal const val MembersAgentRecentTurnTextTag = "agent-now-row"
internal const val MembersAgentRecentTurnBadgesTag = "agent-now-row-badges"
internal const val MembersAgentRecentStepTitleTag = "agent-now-step-title"
internal const val MembersAgentRecentStepDetailTag = "agent-now-step-detail"
internal const val MembersAgentRecentStepPathTag = "agent-now-step-path"

/**
 * Web `AgentNowCard` `StepDetail`: a detail with `/` and no whitespace is a file path and truncates
 * from the start to keep its filename tail (`"…er/src/routes/agents.ts"`); anything else
 * (a command, search query, etc.) truncates at the end.
 */
internal fun isMembersAgentStepPath(detail: String): Boolean =
    detail.contains('/') && detail.none { it.isWhitespace() }

/**
 * Truncates [path] from the start to the longest suffix that fits after `"…"` (or returns [path]
 * untouched when it fits). [fits] must hold for shorter strings whenever it holds for longer ones.
 * Never splits a UTF-16 surrogate pair.
 */
internal fun membersAgentStartEllipsized(
    path: String,
    fits: (String) -> Boolean,
): String {
    if (fits(path)) return path
    fun cut(keep: Int): String {
        var start = path.length - keep
        if (start in 1 until path.length && path[start].isLowSurrogate()) start++
        return "…" + path.substring(start)
    }
    var low = 0
    var high = path.length - 1
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (fits(cut(mid))) low = mid else high = mid - 1
    }
    return cut(low)
}

private val StepSingleLineWhitespaceRegex = Regex("\\s+")

internal fun normalizeMembersAgentStepSingleLine(text: String): String =
    text.trim().replace(StepSingleLineWhitespaceRegex, " ")

/**
 * Web `AgentNowCard` `useTurnTime` (`packages/web/src/components/agent/AgentNowCard.tsx`):
 * clock only today (`"15:53"` / `"03:53 PM"`), else localized short month/day and clock (web
 * `formatShortDateTime`, e.g. `"Nov 21, 11:23"` / `"11月21日 11:23"`). "Today" and the turn's
 * offset are evaluated in the viewer's [RaftTimeContext] (respecting account `preferredTimezone`
 * and per-instant DST when `timeZoneId` is populated).
 */
@Composable
internal fun membersAgentNowTurnTime(epochMillis: Long, timeContext: RaftTimeContext): String {
    val context = currentRaftEffectiveDateTimeContext(timeContext)
    val today = context.resolvedTodayEpochDay()
    val offsetMinutes = context.offsetMinutesAt(epochMillis)
    val turnDay = floorDiv(epochMillis + offsetMinutes.toLong() * MillisPerMinute, MillisPerDay)
    return if (today == null || turnDay == today) {
        formatRaftLocalClock(epochMillis, offsetMinutes, context.timeFormat)
    } else {
        raftLocalizedShortDateTime(epochMillis, context)
    }
}

/**
 * Step time formatted to the second (web `AgentNowCard` `RunningStepRow`, botiverse/slock#19440):
 * clock with seconds today (`"20:29:48"` / `"08:29:48 PM"`), else localized short month/day and
 * clock with seconds, respecting [RaftTimeContext] timezone, per-instant DST, and 12h/24h format.
 */
@Composable
internal fun membersAgentNowStepTime(epochMillis: Long, timeContext: RaftTimeContext): String {
    val context = currentRaftEffectiveDateTimeContext(timeContext)
    val today = context.resolvedTodayEpochDay()
    val offsetMinutes = context.offsetMinutesAt(epochMillis)
    val stepDay = floorDiv(epochMillis + offsetMinutes.toLong() * MillisPerMinute, MillisPerDay)
    val clock = formatRaftTimestampClockWithSeconds(epochMillis, offsetMinutes, context.timeFormat)
    return if (today == null || stepDay == today) {
        clock
    } else {
        val date = civilDateFromEpochDay(stepDay)
        val monthDay = stringResource(Res.string.settings_compact_month_day, raftLocalizedShortMonth(date.month), date.day)
        stringResource(Res.string.raft_short_date_time, monthDay, clock)
    }
}

/**
 * Web AgentNowCard `RecentTurnRow` rows alone (convenience delegate over [MembersAgentNowRows]).
 */
@Composable
internal fun MembersAgentRecentTurnRows(
    rows: List<AgentActivityTurn>,
    timeContext: RaftTimeContext,
    modifier: Modifier = Modifier,
    sentPreviews: Map<MessageId, SentMessagePreview> = emptyMap(),
    serverId: String? = null,
    resolveAgentName: ((String) -> String?)? = null,
) {
    MembersAgentNowRows(
        rows = rows.map(MembersAgentNowRow::Turn),
        timeContext = timeContext,
        modifier = modifier,
        sentPreviews = sentPreviews,
        serverId = serverId,
        resolveAgentName = resolveAgentName,
    )
}

/**
 * Web AgentNowCard lines (botiverse/slock#19440 / #19515 / #19525 / rd#1711): running turn steps
 * (`RunningStepRow`, single line with time to the second, no spinner, no divider) followed by
 * finished turns (`RecentTurnRow`, single line showing where the agent last sent a message and how
 * it starts, or the action count when nothing readable was sent; compact error/problem badges sit
 * inline at the end with `"No message sent"` omitted).
 *
 * Every row — step and turn alike — shares one time column sized to the widest measured time label,
 * so a step's `"20:29:48"` and a turn's `"20:25"` (or `"Jun 18, 23:57"`) start their words at the
 * same x.
 */
@Composable
internal fun MembersAgentNowRows(
    rows: List<MembersAgentNowRow>,
    timeContext: RaftTimeContext,
    modifier: Modifier = Modifier,
    sentPreviews: Map<MessageId, SentMessagePreview> = emptyMap(),
    serverId: String? = null,
    resolveAgentName: ((String) -> String?)? = null,
) {
    Layout(
        // Two children a row, in this order: the time, then the text.
        content = {
            rows.forEach { row ->
                when (row) {
                    is MembersAgentNowRow.Step -> {
                        MembersAgentNowRowTime(
                            text = membersAgentNowStepTime(row.step.startedAtEpochMillis, timeContext),
                        )
                        MembersAgentRecentStepText(row.step)
                    }
                    is MembersAgentNowRow.Turn -> {
                        MembersAgentNowRowTime(
                            text = membersAgentNowTurnTime(row.turn.startedAtEpochMillis, timeContext),
                        )
                        val preview = row.turn.lastSentMessageId?.let(sentPreviews::get)
                        MembersAgentRecentTurnText(
                            turn = row.turn,
                            preview = preview,
                            serverId = serverId,
                            resolveAgentName = resolveAgentName,
                        )
                    }
                }
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val gap = MembersAgentRecentTurnTimeGap.roundToPx()
        val rowGap = MembersAgentRecentTurnRowGap.roundToPx()
        val count = measurables.size / 2
        // A label is one line at its own width; the column is the widest of them.
        val times = List(count) { measurables[it * 2].measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val timeColumn = times.maxOfOrNull { it.width } ?: 0
        val textConstraints =
            if (constraints.hasBoundedWidth) {
                Constraints.fixedWidth((constraints.maxWidth - timeColumn - gap).coerceAtLeast(0))
            } else {
                Constraints()
            }
        val texts = List(count) { measurables[it * 2 + 1].measure(textConstraints) }
        val heights = List(count) { maxOf(times[it].height, texts[it].height) }
        val width =
            if (constraints.hasBoundedWidth) constraints.maxWidth else timeColumn + gap + (texts.maxOfOrNull { it.width } ?: 0)
        val height = heights.sum() + rowGap * (count - 1).coerceAtLeast(0)
        layout(constraints.constrainWidth(width), constraints.constrainHeight(height)) {
            var y = 0
            repeat(count) { index ->
                val timeY = y + ((heights[index] - times[index].height) / 2).coerceAtLeast(0)
                val textY = y + ((heights[index] - texts[index].height) / 2).coerceAtLeast(0)
                times[index].placeRelative(0, timeY)
                texts[index].placeRelative(timeColumn + gap, textY)
                y += heights[index] + rowGap
            }
        }
    }
}

/** Web `gap-2` between the time and the text, `gap-y-1.5` between rows, and `gap-1` between step title and detail. */
private val MembersAgentRecentTurnTimeGap = 8.dp
private val MembersAgentRecentTurnRowGap = 6.dp
private val MembersAgentRecentStepPartGap = 4.dp

@Composable
private fun MembersAgentNowRowTime(text: String) {
    RaftText(
        text = text,
        style = RaftTheme.typography.monoMeta,
        color = RaftTheme.colors.foregroundHint,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.testTag(MembersAgentRecentTurnTimeTag),
    )
}

@Composable
private fun MembersAgentRecentStepText(step: AgentActivityRecentStep) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Row(
        modifier = Modifier.testTag(MembersAgentRecentTurnTextTag),
        horizontalArrangement = Arrangement.spacedBy(MembersAgentRecentStepPartGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            text = normalizeMembersAgentStepSingleLine(step.title),
            style = typography.callout,
            color = colors.foreground,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(MembersAgentRecentStepTitleTag),
        )
        step.detail?.let { detail ->
            if (isMembersAgentStepPath(detail)) {
                MembersAgentStepPathText(
                    path = detail,
                    style = typography.callout,
                    color = colors.foregroundMuted,
                    modifier = Modifier.weight(1f, fill = false).testTag(MembersAgentRecentStepPathTag),
                )
            } else {
                RaftText(
                    text = normalizeMembersAgentStepSingleLine(detail),
                    style = typography.callout,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).testTag(MembersAgentRecentStepDetailTag),
                )
            }
        }
    }
}

/**
 * Single-line path truncated from the start so the filename tail stays visible across Android, iOS,
 * and Desktop (Skia ignores [TextOverflow.StartEllipsis] and draws an end ellipsis, so measuring
 * in layout and drawing the longest fitting suffix after `"…"` keeps every platform identical).
 */
@Composable
private fun MembersAgentStepPathText(
    path: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val drawStyle = style.merge(TextStyle(color = color, textDirection = TextDirection.Ltr)).forCjkLineBox(path)
    val measurer = rememberTextMeasurer()
    val shown = remember(path, drawStyle) { MembersAgentStepPathLine() }
    Box(
        modifier
            .semantics {
                text = AnnotatedString(shown.displayedText ?: path)
                contentDescription = path
            }
            .layout { measurable, constraints ->
                val room = constraints.maxWidth
                if (constraints.hasBoundedWidth && room <= 0) {
                    shown.result = null
                    shown.displayedText = ""
                    val placeable = measurable.measure(Constraints.fixed(0, 0))
                    return@layout layout(0, constraints.constrainHeight(0)) { placeable.place(0, 0) }
                }
                fun measure(line: String) = measurer.measure(line, drawStyle, maxLines = 1, softWrap = false)
                val line =
                    if (!constraints.hasBoundedWidth) {
                        path
                    } else {
                        membersAgentStartEllipsized(path) { measure(it).size.width <= room }
                    }
                val result = measure(line)
                shown.result = result
                shown.displayedText = line
                val placeable = measurable.measure(Constraints.fixed(0, 0))
                layout(
                    width = constraints.constrainWidth(result.size.width),
                    height = constraints.constrainHeight(result.size.height),
                    alignmentLines = mapOf(FirstBaseline to result.firstBaseline.roundToInt()),
                ) { placeable.place(0, 0) }
            }
            .clipToBounds()
            .drawBehind { shown.result?.let { drawText(it) } },
    )
}

private class MembersAgentStepPathLine {
    var result: TextLayoutResult? by mutableStateOf(null)
    var displayedText: String? by mutableStateOf(null)
}

internal const val MembersAgentNowSentTag = "agent-now-sent"

/** Web `min-h-5.5` (22dp) so rows with and without an inline outcome badge share uniform height. */
private val MembersAgentNowRowMinHeight = 22.dp
/** Web `max-w-32` (128dp) cap on the sent-message place label so message words always get room. */
private val MembersAgentNowSentPlaceMaxWidth = 128.dp

@Composable
private fun MembersAgentRecentTurnText(
    turn: AgentActivityTurn,
    preview: SentMessagePreview?,
    serverId: String?,
    resolveAgentName: ((String) -> String?)?,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Row(
        modifier = Modifier.heightIn(min = MembersAgentNowRowMinHeight).testTag(MembersAgentRecentTurnTextTag),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (preview != null) {
            val placeLabel = membersSentMessagePlaceLabel(preview.place, serverId, resolveAgentName)
            Row(
                modifier = Modifier.weight(1f, fill = false).testTag(MembersAgentNowSentTag),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (placeLabel != null) {
                    RaftText(
                        text = placeLabel,
                        style = typography.callout,
                        color = colors.foreground,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = MembersAgentNowSentPlaceMaxWidth),
                    )
                    RaftText(
                        text = " · ",
                        style = typography.callout,
                        color = colors.foreground,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                RaftText(
                    text = preview.plainText,
                    style = typography.callout,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        } else {
            RaftText(
                text = membersActivityOverviewActionsText(turn.actions, turn.messagesSent),
                style = typography.callout,
                color = colors.foregroundMuted,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (turn.hasFinishedTurnBadges(compact = true)) {
            Row(
                modifier = Modifier.testTag(MembersAgentRecentTurnBadgesTag),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MembersAgentActivityTurnBadges(turn, compact = true)
            }
        }
    }
}
