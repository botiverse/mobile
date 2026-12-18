package build.raft.app.members.reminders

import androidx.compose.runtime.Composable
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.ProcessRaftDatetimeFoundationOwner
import build.raft.app.data.offsetMinutesAt
import build.raft.app.model.RaftCivilDate
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat12Hour
import build.raft.app.model.civilDateFromEpochDay
import build.raft.app.model.floorDiv
import build.raft.app.model.formatRaftClock
import build.raft.app.model.formatRaftLocalClock
import build.raft.app.model.normalizeRaftTimeFormatPreference
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.raftLocalizedShortMonth
import build.raft.app.resources.*
import build.raft.app.thread.systemNoticeDurationText

/**
 * Localized copy & time formatters for reminder runs (`reminder_runs_v0`, mirrored from
 * `botiverse/slock` `fd01b335` `packages/web/src/features/agent/reminders/reminderRunsCopy.ts`).
 */

private const val MILLIS_PER_MINUTE: Long = 60_000L
private const val MILLIS_PER_DAY: Long = 86_400_000L

private fun isZhOrJaLocale(localeTag: String): Boolean {
    val lower = localeTag.lowercase()
    return lower.startsWith("zh") || lower.startsWith("ja")
}

internal fun reminderCivilDateAt(
    epochMillis: Long,
    timeContext: RaftTimeContext,
): RaftCivilDate {
    val offsetMinutes = timeContext.offsetMinutesAt(epochMillis)
    val localMillis = epochMillis + offsetMinutes.toLong() * MILLIS_PER_MINUTE
    return civilDateFromEpochDay(floorDiv(localMillis, MILLIS_PER_DAY))
}

internal fun formatCalendarDayKey(date: RaftCivilDate): String =
    "${date.year.toString().padStart(4, '0')}-${date.month.toString().padStart(2, '0')}-${date.day.toString().padStart(2, '0')}"

internal fun reminderCalendarDayKey(
    iso: String,
    timeContext: RaftTimeContext,
): String {
    val epochMillis = parseRaftTimestampEpochMillisOrNull(iso) ?: return iso
    return formatCalendarDayKey(reminderCivilDateAt(epochMillis, timeContext))
}

internal fun parseCalendarDayKeyOrNull(dayKey: String): RaftCivilDate? {
    val parts = dayKey.split('-')
    if (parts.size != 3) return null
    val year = parts[0].toIntOrNull() ?: return null
    val month = parts[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
    val day = parts[2].toIntOrNull()?.takeIf { it in 1..31 } ?: return null
    return RaftCivilDate(year = year, month = month, day = day)
}

internal fun stepReminderCivilDate(
    date: RaftCivilDate,
    deltaDays: Long,
): RaftCivilDate = civilDateFromEpochDay(raftEpochDayForDate(date.year, date.month, date.day) + deltaDays)

private fun trimTwelveHourLeadingZero(formatted: String, timeFormat: String): String =
    if (normalizeRaftTimeFormatPreference(timeFormat) == RaftTimeFormat12Hour) {
        formatted.removePrefix("0")
    } else {
        formatted
    }

internal fun formatReminderClockAt(
    iso: String,
    timeContext: RaftTimeContext,
): String {
    val epochMillis = parseRaftTimestampEpochMillisOrNull(iso) ?: return iso
    val offsetMinutes = timeContext.offsetMinutesAt(epochMillis)
    return trimTwelveHourLeadingZero(
        formatRaftLocalClock(epochMillis, offsetMinutes, timeContext.timeFormat),
        timeContext.timeFormat,
    )
}

internal fun formatReminderRuleTime(
    hour: Int,
    minute: Int,
    timeContext: RaftTimeContext,
): String =
    trimTwelveHourLeadingZero(
        formatRaftClock(hour, minute, null, timeContext.timeFormat),
        timeContext.timeFormat,
    )

internal fun reminderViewerTimeZoneId(timeContext: RaftTimeContext): String =
    timeContext.timeZoneId?.trim()?.takeIf { it.isNotEmpty() }
        ?: ProcessRaftDatetimeFoundationOwner.effectiveTimeZoneIdOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: "UTC"

@Composable
internal fun formatReminderDate(
    date: RaftCivilDate,
    sameYear: Boolean,
    localeTag: String = rememberRaftUiLocaleTag(),
): String {
    if (isZhOrJaLocale(localeTag)) {
        val monthDay = "${date.month}-${date.day}"
        return if (sameYear) monthDay else "${date.year}-$monthDay"
    }
    val shortMonth = raftLocalizedShortMonth(date.month)
    return if (sameYear) {
        stringResource(Res.string.settings_compact_month_day, shortMonth, date.day)
    } else {
        stringResource(Res.string.agent_reminder_runs_date_with_year, shortMonth, date.day, date.year)
    }
}

@Composable
internal fun formatReminderDate(
    iso: String,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    localeTag: String = rememberRaftUiLocaleTag(),
): String {
    val epochMillis = parseRaftTimestampEpochMillisOrNull(iso) ?: return iso
    val date = reminderCivilDateAt(epochMillis, timeContext)
    val nowDate = reminderCivilDateAt(nowEpochMillis, timeContext)
    return formatReminderDate(date = date, sameYear = date.year == nowDate.year, localeTag = localeTag)
}

/** Day heading for a run group: Today, Yesterday, else the date. */
@Composable
internal fun formatRunDayHeading(
    dayKey: String,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    localeTag: String = rememberRaftUiLocaleTag(),
): String {
    val todayDate = reminderCivilDateAt(nowEpochMillis, timeContext)
    val todayKey = formatCalendarDayKey(todayDate)
    if (dayKey == todayKey) return stringResource(Res.string.activity_list_day_today)
    val yesterdayDate = stepReminderCivilDate(todayDate, -1L)
    if (dayKey == formatCalendarDayKey(yesterdayDate)) {
        return stringResource(Res.string.activity_list_day_yesterday)
    }
    val parsed = parseCalendarDayKeyOrNull(dayKey) ?: return dayKey
    return formatReminderDate(date = parsed, sameYear = parsed.year == todayDate.year, localeTag = localeTag)
}

/** When a reminder fires next/last: "today at 10:30", "tomorrow at 9:00", else "{date} at {time}". */
@Composable
internal fun formatReminderWhen(
    iso: String,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    localeTag: String = rememberRaftUiLocaleTag(),
): String {
    val epochMillis = parseRaftTimestampEpochMillisOrNull(iso) ?: return iso
    val date = reminderCivilDateAt(epochMillis, timeContext)
    val today = reminderCivilDateAt(nowEpochMillis, timeContext)
    val tomorrow = stepReminderCivilDate(today, 1L)
    val offsetMinutes = timeContext.offsetMinutesAt(epochMillis)
    val clock =
        trimTwelveHourLeadingZero(
            formatRaftLocalClock(epochMillis, offsetMinutes, timeContext.timeFormat),
            timeContext.timeFormat,
        )
    if (date == today) {
        return stringResource(Res.string.agent_reminder_runs_when_today_at, clock)
    }
    if (date == tomorrow) {
        return stringResource(Res.string.agent_reminder_runs_when_tomorrow_at, clock)
    }
    val datePart = formatReminderDate(date = date, sameYear = date.year == today.year, localeTag = localeTag)
    return stringResource(Res.string.agent_reminder_runs_when_date_at, datePart, clock)
}

private val WeekdayShortResources =
    listOf(
        Res.string.agent_usage_weekday_short_sun,
        Res.string.agent_usage_weekday_short_mon,
        Res.string.agent_usage_weekday_short_tue,
        Res.string.agent_usage_weekday_short_wed,
        Res.string.agent_usage_weekday_short_thu,
        Res.string.agent_usage_weekday_short_fri,
        Res.string.agent_usage_weekday_short_sat,
    )

@Composable
internal fun formatReminderWeekdays(
    weekdays: List<Int>,
    localeTag: String = rememberRaftUiLocaleTag(),
): String {
    val names = weekdays.mapNotNull { day -> WeekdayShortResources.getOrNull(day)?.let { stringResource(it) } }
    if (names.isEmpty()) return ""
    if (isZhOrJaLocale(localeTag)) {
        return names.joinToString("、")
    }
    var joined = names.first()
    for (name in names.drop(1)) {
        joined = stringResource(Res.string.thread_system_group_list_join, joined, name)
    }
    return joined
}

@Composable
internal fun formatReminderSchedule(
    schedule: ReminderSchedule,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    localeTag: String = rememberRaftUiLocaleTag(),
): String {
    val viewerTz = reminderViewerTimeZoneId(timeContext)
    @Composable
    fun withZone(text: String, ruleTimeZone: String?): String =
        if (!ruleTimeZone.isNullOrBlank() && ruleTimeZone != viewerTz) {
            stringResource(Res.string.agent_reminder_runs_schedule_time_zone, text, ruleTimeZone)
        } else {
            text
        }
    return when (schedule) {
        is ReminderSchedule.Once -> formatReminderWhen(schedule.at, timeContext, nowEpochMillis, localeTag)
        is ReminderSchedule.Interval ->
            stringResource(Res.string.agent_reminder_runs_schedule_interval, systemNoticeDurationText(schedule.ms))
        is ReminderSchedule.Daily ->
            withZone(
                stringResource(
                    Res.string.agent_reminder_runs_schedule_daily,
                    formatReminderRuleTime(schedule.hour, schedule.minute, timeContext),
                ),
                schedule.timeZone,
            )
        is ReminderSchedule.Weekly ->
            withZone(
                stringResource(
                    Res.string.agent_reminder_runs_schedule_weekly,
                    formatReminderWeekdays(schedule.weekdays, localeTag),
                    formatReminderRuleTime(schedule.hour, schedule.minute, timeContext),
                ),
                schedule.timeZone,
            )
        is ReminderSchedule.Text -> schedule.text
    }
}

@Composable
internal fun formatRunState(state: ReminderRunState): String =
    when (state) {
        is ReminderRunState.OnTime ->
            stringResource(
                if (state.handled) {
                    Res.string.agent_reminder_runs_state_on_time_handled
                } else {
                    Res.string.agent_reminder_runs_state_on_time_unhandled
                }
            )
        is ReminderRunState.Late -> {
            val duration = systemNoticeDurationText(state.lateByMs)
            if (state.skippedSlots > 0) {
                val res =
                    when {
                        state.handled && state.skippedSlots == 1 -> Res.string.agent_reminder_runs_state_late_skipped_handled_one
                        state.handled -> Res.string.agent_reminder_runs_state_late_skipped_handled_other
                        state.skippedSlots == 1 -> Res.string.agent_reminder_runs_state_late_skipped_unhandled_one
                        else -> Res.string.agent_reminder_runs_state_late_skipped_unhandled_other
                    }
                stringResource(res, duration, state.skippedSlots)
            } else {
                stringResource(
                    if (state.handled) {
                        Res.string.agent_reminder_runs_state_late_handled
                    } else {
                        Res.string.agent_reminder_runs_state_late_unhandled
                    },
                    duration,
                )
            }
        }
    }

@Composable
internal fun formatReminderRowState(
    state: ReminderRowState,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    localeTag: String = rememberRaftUiLocaleTag(),
): String? =
    when (state) {
        ReminderRowState.None -> null
        ReminderRowState.MissedRecent -> stringResource(Res.string.agent_reminder_runs_state_missed_recent)
        is ReminderRowState.MissedSince ->
            stringResource(
                Res.string.agent_reminder_runs_state_missed_since,
                formatReminderDate(state.dueAt, timeContext, nowEpochMillis, localeTag),
            )
        ReminderRowState.NeverRan -> stringResource(Res.string.agent_reminder_runs_state_never_ran)
        is ReminderRowState.Ran -> formatRunState(state.run)
    }

@Composable
internal fun reminderScheduleLine(
    reminder: AgentReminderSummary,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    localeTag: String = rememberRaftUiLocaleTag(),
): String {
    val schedule = reminderSchedule(reminder)
    if (schedule is ReminderSchedule.Once) {
        val targetIso = if (reminder.status == "fired") reminder.firedAt ?: reminder.fireAt else reminder.fireAt
        return formatReminderWhen(targetIso.orEmpty(), timeContext, nowEpochMillis, localeTag)
    }
    return stringResource(
        Res.string.agent_reminder_runs_schedule_next,
        formatReminderSchedule(schedule, timeContext, nowEpochMillis, localeTag),
        formatReminderWhen(reminder.fireAt.orEmpty(), timeContext, nowEpochMillis, localeTag),
    )
}
