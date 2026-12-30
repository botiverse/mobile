package build.raft.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.InboxItem
import build.raft.app.data.offsetMinutesAt
import build.raft.app.localized
import build.raft.app.members.localized
import build.raft.app.model.MillisPerDay
import build.raft.app.model.MillisPerHour
import build.raft.app.model.MillisPerMinute
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.civilDateFromEpochDay
import build.raft.app.model.floorDiv
import build.raft.app.model.floorMod
import build.raft.app.model.formatRaftClock
import build.raft.app.model.formatRaftLocalIsoDate
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.*
import build.raft.app.thread.key
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import org.jetbrains.compose.resources.StringResource

/*
 * Activity's rows by day (web botiverse/slock #13030: activityDayGroups.ts, ThreadsInbox.tsx,
 * ActivityRowTime.tsx; raft-design patterns/lists.md "Rows grouped by day", "Times in list rows").
 */

/** What a day's heading says (web `formatDayLabel`). */
internal sealed interface ActivityDayLabel {
    data object Today : ActivityDayLabel

    data object Yesterday : ActivityDayLabel

    /** The weekday and date ("Tuesday, October 20"), with the year when it isn't today's year. */
    data class Date(val epochDay: Long, val withYear: Boolean) : ActivityDayLabel
}

internal fun activityDayLabel(epochDay: Long, todayEpochDay: Long): ActivityDayLabel =
    when (epochDay) {
        todayEpochDay -> ActivityDayLabel.Today
        todayEpochDay - 1L -> ActivityDayLabel.Yesterday
        else ->
            ActivityDayLabel.Date(
                epochDay = epochDay,
                withYear = civilDateFromEpochDay(epochDay).year != civilDateFromEpochDay(todayEpochDay).year,
            )
    }

/** One day's rows under its heading; [epochDay] and [label] are null for rows before any readable time. */
internal data class ActivityTypedDayGroup<T>(
    val epochDay: Long?,
    val label: ActivityDayLabel?,
    val rows: List<T>,
) {
    /** By the day, not its heading: stable when Today turns into Yesterday, so its rows stay put. */
    val key: String = activityDayGroupKey(epochDay)
}

/** One day's rows under its heading; [epochDay] and [label] are null for rows before any readable time. */
internal data class ActivityDayGroup(
    val epochDay: Long?,
    val label: ActivityDayLabel?,
    val rows: List<InboxItem>,
) {
    /** By the day, not its heading: stable when Today turns into Yesterday, so its rows stay put. */
    val key: String = activityDayGroupKey(epochDay)
}

internal const val ACTIVITY_DAY_GROUP_KEY_PREFIX = "activity_day:"

internal fun activityDayGroupKey(epochDay: Long?): String = "$ACTIVITY_DAY_GROUP_KEY_PREFIX${epochDay ?: "none"}"

internal fun RaftTimeContext.activityTodayEpochDay(): Long? =
    todayEpochDay ?: nowEpochMillis?.let { activityLocalEpochDay(it, localOffsetMinutes) }

private fun activityLocalEpochDay(epochMillis: Long, localOffsetMinutes: Int): Long =
    floorDiv(epochMillis + localOffsetMinutes * MillisPerMinute, MillisPerDay)

/**
 * Whether [a] and [b] fall on the same local calendar day in [timeContext]
 * (web `isSameCalendarDay` in `timeFormatting.ts`, raft-design `#1747`): returns true when either
 * timestamp or [timeContext] is missing/unparseable so older clock times only promote to short
 * dates when a cross-day difference is confirmed.
 */
internal fun isSameActivityCalendarDay(
    a: String?,
    b: String?,
    timeContext: RaftTimeContext?,
): Boolean {
    val context = timeContext ?: return true
    val now = context.nowEpochMillis ?: return true
    val nowOffset = context.offsetMinutesAt(now)
    val aMs = parseRaftTimestampEpochMillisOrNull(a, nowOffset) ?: return true
    val bMs = parseRaftTimestampEpochMillisOrNull(b, nowOffset) ?: return true
    return activityLocalEpochDay(aMs, context.offsetMinutesAt(aMs)) ==
        activityLocalEpochDay(bMs, context.offsetMinutesAt(bMs))
}

/**
 * Generic day grouping preserving the presented order (also used by Activity's "To answer" list,
 * web `groupRowsByDay` in `activityDayGroups.ts`): one heading per day that has rows, in order,
 * without ever repeating a heading; rows with no readable time stay where they are.
 */
internal fun <T> groupItemsByActivityDay(
    items: List<T>,
    timeContext: RaftTimeContext?,
    timeOf: (T) -> String?,
): List<ActivityTypedDayGroup<T>> {
    if (items.isEmpty()) return emptyList()
    val today = timeContext?.activityTodayEpochDay() ?: return listOf(ActivityTypedDayGroup(null, null, items))
    val offset = timeContext.localOffsetMinutes
    val groups = mutableListOf<ActivityTypedDayGroup<T>>()
    var currentDay: Long? = null
    var currentRows = mutableListOf<T>()
    fun close() {
        if (currentRows.isNotEmpty()) {
            groups += ActivityTypedDayGroup(currentDay, currentDay?.let { activityDayLabel(it, today) }, currentRows)
        }
    }
    for (item in items) {
        val day =
            parseRaftTimestampEpochMillisOrNull(timeOf(item), offset)
                ?.let { activityLocalEpochDay(it, offset).coerceAtMost(today) }
        val startsDay = day != null && (currentRows.isEmpty() || currentDay == null || day < currentDay)
        if (startsDay) {
            close()
            currentDay = day
            currentRows = mutableListOf()
        }
        currentRows += item
    }
    close()
    return groups
}

/**
 * The listed rows by day, newest first, one heading per day that has rows: a filter, a Done or an
 * Unfollow that empties a day takes its heading with it. Days count in the person's zone, and a time a
 * little ahead of this device's clock counts as today.
 *
 * Unlike the web, which sorts the rows by their time first, this keeps the order the list presents:
 * the stable order updates a held row in place and reveals the new order later
 * ([activityItemsPreservingPresentedOrder]), and moving it into another day here would reorder the
 * rows under a finger. A row whose day is not older than the group it follows stays in that group,
 * so no heading shows twice; a row with no readable time stays where it is too.
 */
internal fun groupActivityRowsByDay(items: List<InboxItem>, timeContext: RaftTimeContext?): List<ActivityDayGroup> =
    groupItemsByActivityDay(items, timeContext) { it.activityRowTimeValue() }
        .map { group -> ActivityDayGroup(group.epochDay, group.label, group.rows) }

/** The string resources a heading renders from: tested directly, so a mis-wired key turns red. */
internal data class ActivityDayLabelSelection(
    val resource: StringResource,
    val weekday: StringResource? = null,
    val month: StringResource? = null,
    val day: Int? = null,
    val year: Int? = null,
)

internal fun ActivityDayLabel.selection(): ActivityDayLabelSelection =
    when (this) {
        ActivityDayLabel.Today -> ActivityDayLabelSelection(Res.string.activity_list_day_today)
        ActivityDayLabel.Yesterday -> ActivityDayLabelSelection(Res.string.activity_list_day_yesterday)
        is ActivityDayLabel.Date -> {
            val date = civilDateFromEpochDay(epochDay)
            ActivityDayLabelSelection(
                resource = if (withYear) Res.string.activity_list_day_date_year else Res.string.activity_list_day_date,
                weekday = activityWeekdayResource(epochDay),
                month = ActivityMonthResources[date.month - 1],
                day = date.day,
                year = date.year.takeIf { withYear },
            )
        }
    }

@Composable
internal fun ActivityDayLabel.localized(): String {
    val selection = selection()
    val weekday = selection.weekday ?: return stringResource(selection.resource)
    val month = selection.month ?: return stringResource(selection.resource)
    val day = selection.day ?: 0
    return if (selection.year != null) {
        stringResource(selection.resource, stringResource(weekday), stringResource(month), day, selection.year)
    } else {
        stringResource(selection.resource, stringResource(weekday), stringResource(month), day)
    }
}

private fun activityWeekdayResource(epochDay: Long): StringResource =
    ActivityWeekdayResources[floorMod(epochDay + 4L, 7L).toInt()]

private val ActivityWeekdayResources =
    listOf(
        Res.string.activity_list_day_weekday_sunday,
        Res.string.activity_list_day_weekday_monday,
        Res.string.activity_list_day_weekday_tuesday,
        Res.string.activity_list_day_weekday_wednesday,
        Res.string.activity_list_day_weekday_thursday,
        Res.string.activity_list_day_weekday_friday,
        Res.string.activity_list_day_weekday_saturday,
    )

internal val ActivityMonthResources =
    listOf(
        Res.string.activity_list_day_month_january,
        Res.string.activity_list_day_month_february,
        Res.string.activity_list_day_month_march,
        Res.string.activity_list_day_month_april,
        Res.string.activity_list_day_month_may,
        Res.string.activity_list_day_month_june,
        Res.string.activity_list_day_month_july,
        Res.string.activity_list_day_month_august,
        Res.string.activity_list_day_month_september,
        Res.string.activity_list_day_month_october,
        Res.string.activity_list_day_month_november,
        Res.string.activity_list_day_month_december,
    )

/**
 * raft-ui `InboxItemListHeading` (`text-footnote` bold `foreground-hint`, 4dp above and below its
 * words, on the rows' content line), sticky over its day on the list's own surface so no row shows
 * through it. Groups after the first sit 6dp under the rows above (`InboxItemListGroup mt-1.5`);
 * its `mb-0.5` leaves 2dp under the box before the group's 2dp row gap.
 */
@Composable
internal fun ActivityDayHeading(
    label: ActivityDayLabel,
    first: Boolean,
    background: Color,
    modifier: Modifier = Modifier,
    /** The column's margin, the rows' content edge ([ActivityRowLayout.contentEdge]). */
    horizontalPadding: Dp = 16.dp,
) {
    RaftText(
        text = label.localized(),
        modifier =
            modifier
                .fillMaxWidth()
                // `mb-0.5`: a margin, outside the sticky box's surface.
                .padding(bottom = 2.dp)
                .background(background)
                .raftSafeAreaHorizontalPadding()
                .padding(top = if (first) 0.dp else 6.dp)
                .padding(horizontal = horizontalPadding, vertical = 4.dp)
                .semantics { heading() },
        style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
        color = RaftTheme.colors.foregroundHint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** [ActivityDayHeading] as the list's sticky header: it stays in view while its day's rows scroll. */
@OptIn(ExperimentalFoundationApi::class)
internal fun LazyListScope.activityDayHeadingItem(
    heading: ActivityConversationListEntry.DayHeading,
    background: Color,
    horizontalPadding: Dp = 16.dp,
) {
    stickyHeader(key = heading.key, contentType = "activity_day_heading") {
        ActivityDayHeading(heading.label, first = heading.first, background = background, modifier = Modifier.testTag("inbox-day-heading"), horizontalPadding = horizontalPadding)
    }
}

/** Which day an older row's time names in words (web `formatRowTime`). */
internal sealed interface ActivityRowTimeDay {
    data object Yesterday : ActivityRowTimeDay

    /** Within the last week: the weekday alone. */
    data class Weekday(val epochDay: Long) : ActivityRowTimeDay

    /** Past a week: the weekday and date, as its heading says it. */
    data class Date(val label: ActivityDayLabel.Date) : ActivityRowTimeDay
}

/**
 * Short date shown at rest on an older Activity row when no day heading stands over it (a pinned
 * row, web `formatCompactDate` inside `formatRowTime(..., { dated: true })`): same year as today ->
 * localized month + day ("Dec 22", "12月22日"); earlier year -> ISO date ("2025-10-21").
 */
internal sealed interface ActivityRowShortDate {
    data class MonthDay(val month: Int, val day: Int) : ActivityRowShortDate

    data class IsoDate(val text: String) : ActivityRowShortDate
}

@Composable
internal fun ActivityRowShortDate.localized(): String =
    when (this) {
        is ActivityRowShortDate.MonthDay ->
            stringResource(Res.string.settings_compact_month_day, raftLocalizedShortMonth(month), day)
        is ActivityRowShortDate.IsoDate -> text
    }

/**
 * A row's time in a list grouped by day (web `formatRowTime`): "now" under a minute, whole minutes
 * under an hour on any day, whole hours while it is still today; an earlier day's row shows its
 * clock under a day heading ([shown]: to a hovering pointer, or always with a finger), or its short
 * date at rest when no day heading stands over it (`dated = true`, e.g. Activity's Pinned group).
 * Counts whole steps down (1h 59m is 1h). Null without a clock or a readable time.
 */
internal sealed interface ActivityRowTime {
    data object Now : ActivityRowTime

    data class Minutes(val count: Int) : ActivityRowTime

    data class Hours(val count: Int) : ActivityRowTime

    data class Older(
        val clock: String,
        val day: ActivityRowTimeDay,
        val shortDate: ActivityRowShortDate,
    ) : ActivityRowTime
}

internal fun activityRowTime(value: String?, timeContext: RaftTimeContext?): ActivityRowTime? {
    val context = timeContext ?: return null
    val now = context.nowEpochMillis ?: return null
    val nowOffset = context.offsetMinutesAt(now)
    val at = parseRaftTimestampEpochMillisOrNull(value, nowOffset) ?: return null
    val elapsed = (now - at).coerceAtLeast(0L)
    if (elapsed < MillisPerMinute) return ActivityRowTime.Now
    if (elapsed < MillisPerHour) return ActivityRowTime.Minutes((elapsed / MillisPerMinute).toInt())
    val atOffset = context.offsetMinutesAt(at)
    val today = activityLocalEpochDay(now, nowOffset)
    val day = activityLocalEpochDay(at, atOffset)
    if (day >= today) return ActivityRowTime.Hours((elapsed / MillisPerHour).toInt())
    val minuteOfDay = floorMod(at + atOffset * MillisPerMinute, MillisPerDay) / MillisPerMinute
    // web formatRowClock: the person's 12h / 24h choice, no leading zero ("9:05", "5:20 PM").
    val clock = formatRaftClock((minuteOfDay / 60).toInt(), (minuteOfDay % 60).toInt(), null, context.timeFormat).removePrefix("0")
    val rowDay =
        when {
            day == today - 1L -> ActivityRowTimeDay.Yesterday
            today - day < 7L -> ActivityRowTimeDay.Weekday(day)
            else -> ActivityRowTimeDay.Date(activityDayLabel(day, today) as ActivityDayLabel.Date)
        }
    val civilDate = civilDateFromEpochDay(day)
    val todayDate = civilDateFromEpochDay(today)
    val shortDate =
        if (civilDate.year == todayDate.year) {
            ActivityRowShortDate.MonthDay(civilDate.month, civilDate.day)
        } else {
            ActivityRowShortDate.IsoDate(formatRaftLocalIsoDate(at, atOffset))
        }
    return ActivityRowTime.Older(clock, rowDay, shortDate)
}

/**
 * Whether the row shows its time (Jasper, #proj-raft-ui:#274; Kirby, #triage:#1033): a recent row
 * or a `dated` row (pinned group, no day heading above it) always shows at rest. An earlier day's
 * row under a day heading shows its clock only while a mouse or trackpad hovers it when one is in
 * use ([RaftPointerInput.Fine]); with a finger, which never hovers, it always shows the clock.
 */
internal fun ActivityRowTime.shown(
    pointerInput: RaftPointerInput,
    pointerHovering: Boolean,
    dated: Boolean = false,
): Boolean =
    dated || this !is ActivityRowTime.Older || pointerInput != RaftPointerInput.Fine || pointerHovering

/**
 * What the row shows: the short time, an earlier day's clock alone ("23:15", "11:15 PM") under a
 * day heading, or its short date ("Dec 22", "2025-10-21") when [dated] is true.
 */
@Composable
internal fun ActivityRowTime.shownLabel(dated: Boolean = false): String =
    when (this) {
        ActivityRowTime.Now -> stringResource(Res.string.activity_list_time_now)
        is ActivityRowTime.Minutes -> stringResource(Res.string.activity_list_time_minutes, count)
        is ActivityRowTime.Hours -> stringResource(Res.string.activity_list_time_hours, count)
        is ActivityRowTime.Older -> if (dated) shortDate.localized() else clock
    }

/** The time in words, for the row's screen-reader name: "2 hours ago", "yesterday at 17:20". */
@Composable
internal fun ActivityRowTime.words(): String =
    when (this) {
        ActivityRowTime.Now -> stringResource(Res.string.activity_list_time_now)
        is ActivityRowTime.Minutes ->
            if (count == 1) {
                stringResource(Res.string.relative_time_minute_past_one)
            } else {
                stringResource(Res.string.relative_time_minute_past_many, count)
            }
        is ActivityRowTime.Hours ->
            if (count == 1) {
                stringResource(Res.string.relative_time_hour_past_one)
            } else {
                stringResource(Res.string.relative_time_hour_past_many, count)
            }
        is ActivityRowTime.Older ->
            when (day) {
                ActivityRowTimeDay.Yesterday -> stringResource(Res.string.activity_list_time_yesterday_at, clock)
                is ActivityRowTimeDay.Weekday ->
                    stringResource(Res.string.activity_list_time_day_at, stringResource(activityWeekdayResource(day.epochDay)), clock)
                is ActivityRowTimeDay.Date -> stringResource(Res.string.activity_list_time_day_at, day.label.localized(), clock)
            }
    }
