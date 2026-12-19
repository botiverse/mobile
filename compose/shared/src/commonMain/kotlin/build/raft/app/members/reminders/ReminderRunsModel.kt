package build.raft.app.members.reminders

import build.raft.app.data.AgentReminderRecurrence
import build.raft.app.data.AgentReminderRun
import build.raft.app.data.AgentReminderRunTask
import build.raft.app.data.AgentReminderRunsPage
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.ReminderManagedBy
import build.raft.app.members.profilev2.AgentProfileV2Access
import build.raft.app.members.profilev2.AgentProfileV2Page
import build.raft.app.members.profilev2.visibleAgentProfileV2Pages
import build.raft.app.model.MemberProfile
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull

/**
 * Pure domain model for Agent Profile reminder runs (`reminder_runs_v0`, `#wg-mobile-sync:#566`,
 * mirrored rule-for-rule from `botiverse/slock` `fd01b335`
 * `packages/web/src/features/agent/reminders/reminderRunsModel.ts`).
 */

private const val MINUTE_MS: Long = 60_000L
private const val HOUR_MS: Long = 60L * MINUTE_MS
private const val MINUTES_PER_DAY: Long = 24L * 60L
private const val DAY_MS: Long = MINUTES_PER_DAY * MINUTE_MS

/** A reminder missed this long ago or more reads "hasn't gone off since <date>" instead of "computer may be offline". */
internal const val REMINDER_MISSED_LONG_MS: Long = DAY_MS

/** How long a one-time reminder stays listed after it fired (matches server SQL 7-day cut). */
internal const val REMINDER_FIRED_ONCE_KEEP_MS: Long = 7L * DAY_MS

/** Runs read per page (`GET /api/reminders/:id/runs?limit=20`). */
internal const val REMINDER_RUNS_PAGE_SIZE: Int = 20

/** Whole-unit duration breakdown for reminder intervals and late spans (`botiverse/slock#19493`). */
internal enum class ReminderDurationUnit {
    Second,
    Minute,
    Hour,
    Day,
}

internal data class ReminderDurationPart(
    val value: Int,
    val unit: ReminderDurationUnit,
)

/**
 * Splits a millisecond span into whole localized units matching web `formatReminderDuration`:
 * - under 1 minute: rounded seconds (minimum 1, never "0 minutes");
 * - under 60 rounded minutes: minutes;
 * - under 24 hours: hours and remaining minutes (omitting 0 minutes);
 * - 24 hours or more: days and remaining rounded hours (omitting 0 hours).
 */
internal fun reminderDurationParts(ms: Long): List<ReminderDurationPart> {
    val safeMs = ms.coerceAtLeast(0L)
    if (safeMs < MINUTE_MS) {
        val seconds = ((safeMs + 500L) / 1_000L).coerceAtLeast(1L).toInt()
        return listOf(ReminderDurationPart(seconds, ReminderDurationUnit.Second))
    }
    val minutes = safeMs / MINUTE_MS + if (safeMs % MINUTE_MS >= MINUTE_MS / 2L) 1L else 0L
    if (minutes < 60L) {
        return listOf(ReminderDurationPart(minutes.toInt(), ReminderDurationUnit.Minute))
    }
    if (minutes < MINUTES_PER_DAY) {
        val hours = (minutes / 60L).toInt()
        val remMinutes = (minutes % 60L).toInt()
        return if (remMinutes > 0) {
            listOf(
                ReminderDurationPart(hours, ReminderDurationUnit.Hour),
                ReminderDurationPart(remMinutes, ReminderDurationUnit.Minute),
            )
        } else {
            listOf(ReminderDurationPart(hours, ReminderDurationUnit.Hour))
        }
    }
    val totalHours = minutes / 60L + if (minutes % 60L >= 30L) 1L else 0L
    val days = (totalHours / 24L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val remHours = (totalHours % 24L).toInt()
    return if (remHours > 0) {
        listOf(
            ReminderDurationPart(days, ReminderDurationUnit.Day),
            ReminderDurationPart(remHours, ReminderDurationUnit.Hour),
        )
    } else {
        listOf(ReminderDurationPart(days, ReminderDurationUnit.Day))
    }
}

/** Dot and ink tone: success (on time, handled), neutral (on time, unhandled), warning (late or missed), muted (never ran). */
internal enum class ReminderTone {
    Success,
    Neutral,
    Warning,
    Muted,
}

/** How one fire went. */
internal sealed interface ReminderRunState {
    data class OnTime(val handled: Boolean) : ReminderRunState

    data class Late(
        val lateByMs: Long,
        val skippedSlots: Int,
        val handled: Boolean,
    ) : ReminderRunState
}

/**
 * A reminder row's third line. [None]: nothing to say (server sent no run fields, or Reminder App
 * runs reminders).
 */
internal sealed interface ReminderRowState {
    data object None : ReminderRowState

    data object MissedRecent : ReminderRowState

    data class MissedSince(val dueAt: String) : ReminderRowState

    data object NeverRan : ReminderRowState

    data class Ran(val run: ReminderRunState) : ReminderRowState
}

internal fun reminderRunState(run: AgentReminderRun): ReminderRunState {
    val handled = !run.handledAt.isNullOrBlank()
    if (run.timing == "late") {
        return ReminderRunState.Late(
            lateByMs = run.lateByMs.coerceAtLeast(0L),
            skippedSlots = (run.skippedSlots ?: 0).coerceAtLeast(0),
            handled = handled,
        )
    }
    return ReminderRunState.OnTime(handled = handled)
}

/**
 * Row state: a missed fire first (needs attention), then the last run.
 * [AgentReminderSummary.hasRunFields] == false means the server omitted `lastRun` (flag OFF or
 * older server): say nothing rather than "Hasn't gone off yet".
 */
internal fun reminderRowState(
    reminder: AgentReminderSummary,
    managedBy: ReminderManagedBy?,
    nowMs: Long,
): ReminderRowState {
    if (managedBy == ReminderManagedBy.ReminderApp) return ReminderRowState.None
    val missed = reminder.missed
    if (missed != null) {
        val dueMs = parseRaftTimestampEpochMillisOrNull(missed.dueAt)
        if (dueMs != null && nowMs - dueMs >= REMINDER_MISSED_LONG_MS) {
            return ReminderRowState.MissedSince(dueAt = missed.dueAt)
        }
        return ReminderRowState.MissedRecent
    }
    if (!reminder.hasRunFields) return ReminderRowState.None
    val lastRun = reminder.lastRun ?: return ReminderRowState.NeverRan
    return ReminderRowState.Ran(reminderRunState(lastRun))
}

internal fun reminderRunTone(state: ReminderRunState): ReminderTone =
    when (state) {
        is ReminderRunState.Late -> ReminderTone.Warning
        is ReminderRunState.OnTime -> if (state.handled) ReminderTone.Success else ReminderTone.Neutral
    }

internal fun reminderRowTone(state: ReminderRowState): ReminderTone =
    when (state) {
        ReminderRowState.MissedRecent,
        is ReminderRowState.MissedSince -> ReminderTone.Warning
        is ReminderRowState.Ran -> reminderRunTone(state.run)
        ReminderRowState.NeverRan,
        ReminderRowState.None -> ReminderTone.Muted
    }

internal fun AgentReminderSummary.isOneTimeReminder(): Boolean =
    recurrence == null && recurrenceDescription.isNullOrBlank()

private fun fireEpochMsOrMax(reminder: AgentReminderSummary): Long =
    parseRaftTimestampEpochMillisOrNull(reminder.fireAt) ?: Long.MAX_VALUE

private fun firedEpochMsOrMin(iso: String?): Long =
    parseRaftTimestampEpochMillisOrNull(iso) ?: Long.MIN_VALUE

internal data class SplitRemindersResult(
    val active: List<AgentReminderSummary>,
    val firedOnce: List<AgentReminderSummary>,
)

/**
 * Splits reminders into:
 * - [SplitRemindersResult.active]: `status == "scheduled"`, missed first then `fireAt` ascending.
 * - [SplitRemindersResult.firedOnce]: `status == "fired"`, one-time, within the last 7 days
 *   (or unparseable timestamp), newest first.
 * Canceled, migrated, and >7d one-time fired reminders are excluded.
 */
internal fun splitReminders(
    items: List<AgentReminderSummary>,
    nowMs: Long,
): SplitRemindersResult {
    val active = ArrayList<AgentReminderSummary>()
    val firedOnce = ArrayList<AgentReminderSummary>()
    for (item in items) {
        when {
            item.status == "scheduled" -> active.add(item)
            item.status == "fired" && item.isOneTimeReminder() -> {
                val firedIso = item.firedAt ?: item.fireAt
                val firedMs = parseRaftTimestampEpochMillisOrNull(firedIso)
                if (firedMs == null || nowMs - firedMs < REMINDER_FIRED_ONCE_KEEP_MS) {
                    firedOnce.add(item)
                }
            }
        }
    }
    active.sortWith(
        compareBy<AgentReminderSummary> { if (it.missed != null) 0 else 1 }
            .thenBy { fireEpochMsOrMax(it) }
    )
    firedOnce.sortWith(compareByDescending { firedEpochMsOrMin(it.firedAt ?: it.fireAt) })
    return SplitRemindersResult(active = active, firedOnce = firedOnce)
}

internal data class ReminderRunDayGroup(
    val day: String,
    val runs: List<AgentReminderRun>,
)

/**
 * Groups runs by calendar day (`YYYY-MM-DD`), newest day first and newest run first within each
 * day, guaranteeing no duplicate day heading even across overlapping pages.
 */
internal fun groupRunsByDay(
    runs: List<AgentReminderRun>,
    dayKeyOf: (AgentReminderRun) -> String,
): List<ReminderRunDayGroup> {
    class MutableGroup(val day: String, val runs: MutableList<AgentReminderRun>, var newestMs: Long)
    val byDay = LinkedHashMap<String, MutableGroup>()
    for (run in runs) {
        val day = dayKeyOf(run)
        val ms = firedEpochMsOrMin(run.firedAt)
        val existing = byDay[day]
        if (existing != null) {
            existing.runs.add(run)
            if (ms > existing.newestMs) existing.newestMs = ms
        } else {
            byDay[day] = MutableGroup(day = day, runs = mutableListOf(run), newestMs = ms)
        }
    }
    return byDay.values
        .sortedByDescending { it.newestMs }
        .map { group ->
            ReminderRunDayGroup(
                day = group.day,
                runs = group.runs.sortedByDescending { firedEpochMsOrMin(it.firedAt) },
            )
        }
}

/** What an empty runs history says: [NeverRan] only when the server explicitly sent `lastRun: null`. */
internal enum class EmptyRunsState {
    NeverRan,
    NoneRecent,
}

internal fun emptyRunsState(hasRunFields: Boolean, lastRun: AgentReminderRun?): EmptyRunsState =
    if (hasRunFields && lastRun == null) EmptyRunsState.NeverRan else EmptyRunsState.NoneRecent

/** What a run says about the tasks its turn created. */
internal sealed interface RunTasksLine {
    data object None : RunTasksLine

    data class Tasks(
        val tasks: List<AgentReminderRunTask>,
        val hidden: Int,
    ) : RunTasksLine

    data class HiddenOnly(val count: Int) : RunTasksLine
}

internal fun runTasksLine(run: AgentReminderRun): RunTasksLine {
    val tasks = run.tasks
    val hidden = run.hiddenTaskCount.coerceAtLeast(0)
    return when {
        tasks.isNotEmpty() -> RunTasksLine.Tasks(tasks = tasks, hidden = hidden)
        hidden > 0 -> RunTasksLine.HiddenOnly(count = hidden)
        else -> RunTasksLine.None
    }
}

/**
 * Structured schedule for a reminder. A daily or weekly rule's time and weekdays are in its own
 * [timeZone] (null when unnamed); weekdays are 0 (Sunday) through 6 (Saturday).
 */
internal sealed interface ReminderSchedule {
    data class Once(val at: String) : ReminderSchedule

    data class Interval(val ms: Long) : ReminderSchedule

    data class Daily(val hour: Int, val minute: Int, val timeZone: String?) : ReminderSchedule

    data class Weekly(
        val weekdays: List<Int>,
        val hour: Int,
        val minute: Int,
        val timeZone: String?,
    ) : ReminderSchedule

    data class Text(val text: String) : ReminderSchedule
}

private val WeekdayWireNames = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
private val IntervalRegex = Regex("""^every (\d+)([smhd])$""")
private val DailyRegex = Regex("""^daily at (\d{2}):(\d{2}) (\S+)$""")
private val WeeklyRegex = Regex("""^weekly ([a-z,]+) at (\d{2}):(\d{2}) (\S+)$""")

private fun structuredSchedule(recurrence: AgentReminderRecurrence): ReminderSchedule? {
    if (recurrence.kind == "interval") {
        val ms = recurrence.everyMs
        return if (ms != null && ms > 0L) ReminderSchedule.Interval(ms = ms) else null
    }
    if (recurrence.kind != "daily" && recurrence.kind != "weekly") return null
    val hour = recurrence.hour?.takeIf { it in 0..23 } ?: return null
    val minute = recurrence.minute?.takeIf { it in 0..59 } ?: return null
    val timeZone = recurrence.timeZone?.takeIf { it.isNotBlank() }
    if (recurrence.kind == "daily") {
        return ReminderSchedule.Daily(hour = hour, minute = minute, timeZone = timeZone)
    }
    val rawWeekdays = recurrence.weekdays
    if (rawWeekdays.isNullOrEmpty() || rawWeekdays.any { it !in 0..6 }) return null
    return ReminderSchedule.Weekly(
        weekdays = rawWeekdays.distinct().sorted(),
        hour = hour,
        minute = minute,
        timeZone = timeZone,
    )
}

/**
 * Reads structured fields from [AgentReminderSummary.recurrence] first; falls back to parsing
 * legacy English descriptions (`every 30m`, `daily at 09:00 Asia/Shanghai`,
 * `weekly mon,fri at 10:00 Asia/Shanghai`), else returns [ReminderSchedule.Text] verbatim.
 */
internal fun reminderSchedule(reminder: AgentReminderSummary): ReminderSchedule {
    val recurrence = reminder.recurrence
    val fallbackText = recurrence?.description ?: reminder.recurrenceDescription
    if (recurrence == null && fallbackText.isNullOrBlank()) {
        return ReminderSchedule.Once(at = reminder.fireAt.orEmpty())
    }
    if (recurrence != null) {
        structuredSchedule(recurrence)?.let { return it }
    }
    val text = fallbackText.orEmpty()
    IntervalRegex.matchEntire(text)?.let { match ->
        val amount = match.groupValues[1].toLongOrNull()
        val unitMs =
            when (match.groupValues[2]) {
                "s" -> 1_000L
                "m" -> MINUTE_MS
                "h" -> HOUR_MS
                "d" -> DAY_MS
                else -> null
            }
        if (amount != null && amount > 0L && unitMs != null) {
            return ReminderSchedule.Interval(ms = amount * unitMs)
        }
    }
    DailyRegex.matchEntire(text)?.let { match ->
        val hour = match.groupValues[1].toIntOrNull()
        val minute = match.groupValues[2].toIntOrNull()
        val tz = match.groupValues[3].takeIf { it.isNotBlank() }
        if (hour != null && hour in 0..23 && minute != null && minute in 0..59) {
            return ReminderSchedule.Daily(hour = hour, minute = minute, timeZone = tz)
        }
    }
    WeeklyRegex.matchEntire(text)?.let { match ->
        val days = match.groupValues[1].split(",").map { WeekdayWireNames.indexOf(it) }
        val hour = match.groupValues[2].toIntOrNull()
        val minute = match.groupValues[3].toIntOrNull()
        val tz = match.groupValues[4].takeIf { it.isNotBlank() }
        if (days.isNotEmpty() && days.all { it >= 0 } && hour != null && hour in 0..23 && minute != null && minute in 0..59) {
            return ReminderSchedule.Weekly(
                weekdays = days.distinct().sorted(),
                hour = hour,
                minute = minute,
                timeZone = tz,
            )
        }
    }
    return ReminderSchedule.Text(text = text)
}

/** Failure state for the "Load earlier" footer of [ReminderRunsState.Ready]. */
internal sealed interface ReminderRunsMoreFailure {
    data object None : ReminderRunsMoreFailure

    data class Error(val traceId: String? = null) : ReminderRunsMoreFailure

    data object Forbidden : ReminderRunsMoreFailure
}

/** Paged run history state machine for one reminder. */
internal sealed interface ReminderRunsState {
    data object Loading : ReminderRunsState

    data class Error(val traceId: String? = null) : ReminderRunsState

    data object Forbidden : ReminderRunsState

    data class Ready(
        val runs: List<AgentReminderRun>,
        val nextCursor: String?,
        val loadingMore: Boolean = false,
        val moreFailed: ReminderRunsMoreFailure = ReminderRunsMoreFailure.None,
    ) : ReminderRunsState
}

internal sealed interface ReminderRunsAction {
    data object Reload : ReminderRunsAction

    data class FirstPage(val page: AgentReminderRunsPage) : ReminderRunsAction

    data class FirstFailed(val forbidden: Boolean, val traceId: String? = null) : ReminderRunsAction

    data object MoreStarted : ReminderRunsAction

    data class MorePage(val page: AgentReminderRunsPage) : ReminderRunsAction

    data class MoreFailed(val forbidden: Boolean, val traceId: String? = null) : ReminderRunsAction
}

internal fun nextRunsCursor(state: ReminderRunsState): String? =
    if (state is ReminderRunsState.Ready && !state.loadingMore) state.nextCursor else null

internal fun reduceReminderRuns(
    state: ReminderRunsState,
    action: ReminderRunsAction,
): ReminderRunsState =
    when (action) {
        ReminderRunsAction.Reload -> ReminderRunsState.Loading
        is ReminderRunsAction.FirstPage ->
            ReminderRunsState.Ready(
                runs = action.page.runs,
                nextCursor = action.page.nextCursor?.takeIf { it.isNotEmpty() },
                loadingMore = false,
                moreFailed = ReminderRunsMoreFailure.None,
            )
        is ReminderRunsAction.FirstFailed ->
            if (action.forbidden) ReminderRunsState.Forbidden else ReminderRunsState.Error(traceId = action.traceId)
        ReminderRunsAction.MoreStarted ->
            if (state is ReminderRunsState.Ready) {
                state.copy(loadingMore = true, moreFailed = ReminderRunsMoreFailure.None)
            } else {
                state
            }
        is ReminderRunsAction.MorePage ->
            if (state is ReminderRunsState.Ready) {
                val seen = state.runs.mapTo(HashSet()) { it.runId }
                val merged = state.runs + action.page.runs.filter { it.runId !in seen }
                ReminderRunsState.Ready(
                    runs = merged,
                    nextCursor = action.page.nextCursor?.takeIf { it.isNotEmpty() },
                    loadingMore = false,
                    moreFailed = ReminderRunsMoreFailure.None,
                )
            } else {
                state
            }
        is ReminderRunsAction.MoreFailed ->
            if (state is ReminderRunsState.Ready) {
                if (action.forbidden) {
                    state.copy(
                        loadingMore = false,
                        moreFailed = ReminderRunsMoreFailure.Forbidden,
                        nextCursor = null,
                    )
                } else {
                    state.copy(
                        loadingMore = false,
                        moreFailed = ReminderRunsMoreFailure.Error(traceId = action.traceId),
                    )
                }
            } else {
                state
            }
    }

/** Where a reminder was set: the channel part of `#eng:abc123` -> `#eng`, else the anchor as-is. */
internal fun reminderSetIn(msgRef: String?): String? {
    val clean = msgRef?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return if (clean.startsWith("#")) clean.substringBefore(":").ifEmpty { clean } else clean
}

internal data class ReminderRowSummary(
    val count: Int,
    val needsLook: Boolean,
)

/**
 * Profile v2 root row summary: with `reminder_runs_v0` ON, counts active (`scheduled`) reminders
 * and flags `needsLook` when any active reminder is missed; OFF counts every listed reminder.
 */
internal fun reminderRowSummary(
    items: List<AgentReminderSummary>,
    runsOn: Boolean,
    nowMs: Long,
): ReminderRowSummary {
    if (!runsOn) return ReminderRowSummary(count = items.size, needsLook = false)
    val active = splitReminders(items, nowMs).active
    return ReminderRowSummary(
        count = active.size,
        needsLook = active.any { it.missed != null },
    )
}

/**
 * Viewer access to an agent's profile from roster [MemberProfile] alone (web `agentProfileAccessOf`,
 * `agentProfilePages.ts` `fd01b335`), used by conversation reminder notices so a click never opens
 * a page that refuses.
 */
internal fun agentProfileAccessOf(
    agent: MemberProfile,
    currentUserId: String?,
    currentServerId: String?,
    editAgents: Boolean,
): AgentProfileV2Access {
    val cleanViewerServer = currentServerId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanAgentServer = agent.serverId?.value?.trim()?.takeIf { it.isNotEmpty() }
    val remote = cleanViewerServer != null && cleanAgentServer != null && cleanAgentServer != cleanViewerServer
    val bounded = remote || agent.profileProjection == "channel_summary"
    val cleanUserId = currentUserId?.trim()?.takeIf { it.isNotEmpty() }
    val isCreator =
        cleanUserId != null &&
            agent.agentCreatorUserId?.trim() == cleanUserId &&
            (agent.agentCreatorType.isNullOrBlank() ||
                agent.agentCreatorType.equals("human", ignoreCase = true) ||
                agent.agentCreatorType.equals("user", ignoreCase = true))
    val canManageAgent = !bounded && (editAgents || isCreator)
    val canViewPrivate = canManageAgent || isCreator
    return AgentProfileV2Access(
        canViewPrivate = canViewPrivate,
        bounded = bounded,
        appManaged = !agent.managedByAppInstallId.isNullOrBlank(),
        archived = !agent.agentDeletedAt.isNullOrBlank(),
    )
}

/**
 * Whether a viewer may open an agent's reminders from a conversation reminder notice
 * (web `canOpenAgentReminders`, `agentProfilePages.ts`).
 */
internal fun canOpenAgentReminders(access: AgentProfileV2Access): Boolean =
    !access.bounded && AgentProfileV2Page.Reminders in visibleAgentProfileV2Pages(access)

/**
 * Whether a viewer may read an agent's Activity summaries (`canReadAgentActivity`, `slock#19525`
 * `agentProfilePages.ts`): creator or server owner/admin on a non-bounded, non-archived,
 * non-app-managed agent of the current server.
 */
internal fun canReadAgentActivity(access: AgentProfileV2Access): Boolean =
    !access.bounded && AgentProfileV2Page.Activity in visibleAgentProfileV2Pages(access)
