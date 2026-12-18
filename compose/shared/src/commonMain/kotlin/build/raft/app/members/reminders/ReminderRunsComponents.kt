package build.raft.app.members.reminders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.ReminderManagedBy
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowChevron
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/**
 * Status dot + words for a reminder row or run row (web `ReminderStateWords.tsx`).
 * Warning tone renders bold in `warningStrong`; other tones use description ink.
 */
@Composable
internal fun ReminderStateWords(
    text: String,
    tone: ReminderTone,
    modifier: Modifier = Modifier,
    testTag: String? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val dotVariant =
        when (tone) {
            ReminderTone.Success -> RaftStatusVariant.Success
            ReminderTone.Neutral -> RaftStatusVariant.Default
            ReminderTone.Warning -> RaftStatusVariant.Warning
            ReminderTone.Muted -> RaftStatusVariant.Muted
        }
    val textColor =
        if (tone == ReminderTone.Warning) colors.warningStrong else colors.foregroundMuted
    val textStyle =
        if (tone == ReminderTone.Warning) {
            typography.caption.copy(fontWeight = FontWeight.SemiBold)
        } else {
            typography.caption
        }
    Row(
        modifier = modifier.then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftStatusDot(
            variant = dotVariant,
            size = RaftStatusSize.Sm,
            contentDescription = null,
        )
        RaftText(
            text = text,
            style = textStyle,
            color = textColor,
        )
    }
}

/**
 * "Set in #channel · Dec 12" / "在 #channel 设置 · 12月12日": linked to the anchor message when
 * `messagePermalink` is present, plain muted text otherwise, hidden when `messageRef` is null/blank
 * (web `ReminderSetInLink.tsx`).
 */
@Composable
internal fun ReminderSetInLink(
    reminder: AgentReminderSummary,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    onOpenMessageRef: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val where = reminderSetIn(reminder.messageRef) ?: return
    val dateSource = reminder.createdAt ?: reminder.fireAt.orEmpty()
    val dateLabel =
        if (dateSource.isNotBlank()) {
            formatReminderDate(dateSource, timeContext, nowEpochMillis)
        } else {
            ""
        }
    val text =
        if (dateLabel.isNotEmpty()) {
            stringResource(Res.string.agent_reminder_runs_detail_set_in, where, dateLabel)
        } else {
            where
        }
    val permalink = reminder.messagePermalink?.takeIf { it.isNotBlank() }
    if (permalink != null && onOpenMessageRef != null) {
        RaftTextLink(
            text = text,
            onClick = { onOpenMessageRef(permalink) },
            variant = RaftTextLinkVariant.Muted,
            style = RaftTheme.typography.callout,
            modifier = modifier.testTag("reminder-set-in"),
        )
    } else {
        RaftText(
            text = text,
            style = RaftTheme.typography.callout,
            color = RaftTheme.colors.foregroundMuted,
            modifier = modifier.testTag("reminder-set-in"),
        )
    }
}

/**
 * One reminder row on the Reminders page when `reminder_runs_v0` is ON (web `ReminderRunsRow.tsx`):
 * title, schedule + next fire, optional run state line, and optional footer (`ReminderSetInLink`
 * on Profile v1 or when managed by Reminder App).
 */
@Composable
internal fun ReminderRunsRow(
    reminder: AgentReminderSummary,
    managedBy: ReminderManagedBy?,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    divider: Boolean,
    onOpen: ((String) -> Unit)?,
    footer: (@Composable () -> Unit)? = null,
) {
    val state = remember(reminder, managedBy, nowEpochMillis) {
        reminderRowState(reminder = reminder, managedBy = managedBy, nowMs = nowEpochMillis)
    }
    val stateText = formatReminderRowState(state, timeContext, nowEpochMillis)
    val scheduleText = reminderScheduleLine(reminder, timeContext, nowEpochMillis)
    RaftListRow(
        title = reminder.title,
        variant = RaftListRowVariant.Plain,
        titleMaxLines = 3,
        divider = divider,
        onClick = onOpen?.let { handler -> { handler(reminder.id) } },
        subtitleContent = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftText(
                    text = scheduleText,
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                )
                if (stateText != null) {
                    ReminderStateWords(
                        text = stateText,
                        tone = reminderRowTone(state),
                        testTag = "reminder-state-${reminder.id}",
                    )
                }
                footer?.invoke()
            }
        },
        trailing =
            if (onOpen != null) {
                { RaftListRowChevron() }
            } else {
                null
            },
        modifier = Modifier.testTag("reminder-row-${reminder.id}"),
    )
}

/**
 * Full Reminders list when `reminder_runs_v0` is ON (web `ReminderRunsList.tsx`):
 * - Active section (`"{n} reminders"`, missed first then next fire)
 * - One-time fired section (last 7 days, newest first)
 * - Reminder App note (suppresses empty state when reminders are managed/listed elsewhere)
 * - Read-only footer noting that the agent sets and changes its own reminders.
 */
@Composable
internal fun ReminderRunsList(
    reminders: List<AgentReminderSummary>,
    managedBy: ReminderManagedBy?,
    reminderAppInstalled: Boolean,
    agentName: String,
    timeContext: RaftTimeContext,
    nowEpochMillis: Long,
    empty: @Composable () -> Unit,
    onOpenReminder: ((String) -> Unit)?,
    onOpenMessageRef: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val split = remember(reminders, nowEpochMillis) { splitReminders(reminders, nowEpochMillis) }
    val byApp = managedBy == ReminderManagedBy.ReminderApp
    val openHandler = if (byApp) null else onOpenReminder
    val appNote: Pair<String, String>? =
        when {
            byApp ->
                "reminder-runs-managed-by-app" to stringResource(Res.string.agent_reminder_runs_managed_by_app)
            reminderAppInstalled ->
                "reminder-runs-app-installed" to stringResource(Res.string.agent_reminder_runs_app_installed)
            else -> null
        }

    if (split.active.isEmpty() && split.firedOnce.isEmpty()) {
        if (appNote != null) {
            Column(modifier = modifier.fillMaxWidth().testTag("reminder-runs-list")) {
                RaftText(
                    text = appNote.second,
                    style = RaftTheme.typography.caption,
                    color = RaftTheme.colors.foregroundMuted,
                    modifier = Modifier.testTag(appNote.first),
                )
            }
        } else {
            empty()
        }
        return
    }

    Column(
        modifier = modifier.fillMaxWidth().testTag("reminder-runs-list"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (split.active.isNotEmpty()) {
            val activeHeading =
                stringResource(
                    if (split.active.size == 1) {
                        Res.string.agent_reminder_runs_count_one
                    } else {
                        Res.string.agent_reminder_runs_count_other
                    },
                    split.active.size,
                )
            Column(
                modifier = Modifier.fillMaxWidth().testTag("reminder-runs-active"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RaftSectionEyebrow(text = activeHeading, modifier = Modifier.padding(horizontal = 4.dp))
                RaftListRowGroup(Modifier.fillMaxWidth()) {
                    split.active.forEachIndexed { index, reminder ->
                        ReminderRunsRow(
                            reminder = reminder,
                            managedBy = managedBy,
                            timeContext = timeContext,
                            nowEpochMillis = nowEpochMillis,
                            divider = index > 0,
                            onOpen = openHandler,
                            footer =
                                if (openHandler == null) {
                                    {
                                        ReminderSetInLink(
                                            reminder = reminder,
                                            timeContext = timeContext,
                                            nowEpochMillis = nowEpochMillis,
                                            onOpenMessageRef = onOpenMessageRef,
                                        )
                                    }
                                } else {
                                    null
                                },
                        )
                    }
                }
            }
        }

        if (split.firedOnce.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().testTag("reminder-runs-fired-once"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RaftSectionEyebrow(
                    text = stringResource(Res.string.agent_reminder_runs_fired_once_heading),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                RaftListRowGroup(Modifier.fillMaxWidth()) {
                    split.firedOnce.forEachIndexed { index, reminder ->
                        ReminderRunsRow(
                            reminder = reminder,
                            managedBy = managedBy,
                            timeContext = timeContext,
                            nowEpochMillis = nowEpochMillis,
                            divider = index > 0,
                            onOpen = openHandler,
                            footer =
                                if (openHandler == null) {
                                    {
                                        ReminderSetInLink(
                                            reminder = reminder,
                                            timeContext = timeContext,
                                            nowEpochMillis = nowEpochMillis,
                                            onOpenMessageRef = onOpenMessageRef,
                                        )
                                    }
                                } else {
                                    null
                                },
                        )
                    }
                }
            }
        }

        if (appNote != null) {
            RaftText(
                text = appNote.second,
                style = RaftTheme.typography.caption,
                color = RaftTheme.colors.foregroundMuted,
                modifier = Modifier.testTag(appNote.first),
            )
        }

        RaftText(
            text = stringResource(Res.string.agent_reminder_runs_footer, agentName),
            style = RaftTheme.typography.caption,
            color = RaftTheme.colors.foregroundMuted,
            modifier = Modifier.testTag("reminder-runs-footer"),
        )
    }
}
