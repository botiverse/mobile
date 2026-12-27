package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.ScreenError
import build.raft.app.data.TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY
import build.raft.app.data.liveTaskAfterTask
import build.raft.app.data.taskAfterCandidates
import build.raft.app.model.ServerId
import build.raft.app.model.TaskAfterRef
import build.raft.app.model.TaskSummary
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.resources.*
import build.raft.app.thread.localizedLabel
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftComboboxPicker
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftTaskStatusPixel
import build.raft.designsystem.components.outlineColor
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.softColor
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/** Test tags for task dependency UI surfaces (matching web `TaskAfterRows` / `TaskCard`). */
internal object TaskAfterTags {
    const val StartsAfterRow = "task-properties-starts-after"
    const val ComesBeforeRow = "task-properties-comes-before"
    const val ItemChip = "task-after-item"
    const val RemoveButton = "task-after-remove"
    const val AddButton = "task-properties-after-add"
    const val ErrorBanner = "task-after-error-banner"
    const val ErrorDismiss = "task-after-error-dismiss"
    const val RowBadge = "task-card-after"
}

/**
 * Observes `task_dependencies_write` (default OFF, per server, with central Diagnostics override)
 * for [serverId]. Returns `false` when unresolved or when no store is installed.
 */
@Composable
internal fun rememberTaskDependenciesWriteEnabled(serverId: String?): Boolean {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val sharedStores = remember { RaftSharedStoreRegistry.currentOrNull() } ?: return false
    val serverFlagRevision by sharedStores.serverFeatureFlags.snapshotRevision.collectAsState()
    val overrideRevision by
        ProcessDiagnosticFeatureFlagOverrides.registry
            .revisionFor(TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY)
            .collectAsState()
    return remember(sharedStores, cleanServerId, serverFlagRevision, overrideRevision) {
        sharedStores.serverFeatureFlags.isTaskDependenciesWriteEnabled(ServerId(cleanServerId))
    }
}

/**
 * The board/list row badge label (`"After #65"` or `"After 2 tasks"`); null when [openAfter] is
 * empty so rows with no open dependencies render identically to before.
 */
@Composable
internal fun taskAfterBadgeLabel(openAfter: List<Int>): String? =
    when (openAfter.size) {
        0 -> null
        1 -> stringResource(Res.string.task_after_badge_single, openAfter[0])
        else -> stringResource(Res.string.task_after_badge_count_many, openAfter.size)
    }

/**
 * Why moving to In Progress is held (`"Starts after #65, not done yet"`), joining multiple numbers
 * with the catalog's localized list joiner.
 */
@Composable
internal fun taskAfterStartHint(openAfter: List<Int>): String {
    val numbers = openAfter.map { stringResource(Res.string.task_after_number, it) }
    var joined = numbers.firstOrNull().orEmpty()
    for (item in numbers.drop(1)) {
        joined = stringResource(Res.string.thread_system_group_list_join, joined, item)
    }
    return stringResource(Res.string.task_after_start_hint, joined)
}

/**
 * Muted soft badge shown on task board cards and compact list rows while at least one prerequisite
 * is not Done. Emits nothing when [openAfter] is empty.
 */
@Composable
internal fun TaskAfterBadge(
    openAfter: List<Int>,
    modifier: Modifier = Modifier,
) {
    val label = taskAfterBadgeLabel(openAfter) ?: return
    RaftBadge(
        text = label,
        appearance = RaftBadgeAppearance.Soft,
        variant = RaftBadgeVariant.Muted,
        modifier = modifier.testTag(TaskAfterTags.RowBadge),
    )
}

/**
 * Wrapping row of dependency chips ("Starts after" with optional remove × and "+ Add", or read-only
 * "Comes before") rendered inside [RaftDescriptionList] in the task conversation head.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskAfterChipFlow(
    refs: List<TaskAfterRef>,
    boardTasks: List<TaskSummary>,
    rowTestTag: String,
    canRemove: Boolean = false,
    canAdd: Boolean = false,
    busy: Boolean = false,
    onOpenTask: ((TaskSummary) -> Unit)? = null,
    onRemove: ((Int) -> Unit)? = null,
    onOpenAddPicker: (() -> Unit)? = null,
    addPicker: @Composable () -> Unit = {},
) {
    FlowRow(
        modifier = Modifier.testTag(rowTestTag),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        refs.forEach { ref ->
            val liveTask = remember(ref.taskNumber, boardTasks) { liveTaskAfterTask(ref, boardTasks) }
            TaskAfterRefChip(
                ref = ref,
                liveTask = liveTask,
                onOpenTask = onOpenTask,
                onRemove = if (canRemove && onRemove != null) ({ onRemove(ref.taskNumber) }) else null,
                removeEnabled = !busy,
            )
        }
        if (canAdd && onOpenAddPicker != null) {
            Box {
                TaskAfterAddChipButton(
                    enabled = !busy,
                    onClick = onOpenAddPicker,
                )
                addPicker()
            }
        }
    }
}

/**
 * One dependency chip (web `TaskAfterItem`): status pixel + `#N` + truncated title styled in its
 * live status colours, tappable to open the task when locally known, plus an optional trailing `×`
 * remove control.
 */
@Composable
internal fun TaskAfterRefChip(
    ref: TaskAfterRef,
    liveTask: TaskSummary?,
    onOpenTask: ((TaskSummary) -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    removeEnabled: Boolean = true,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val status = liveTask?.status ?: ref.status
    val title = liveTask?.title?.takeIf { it.isNotBlank() } ?: ref.title
    val raftStatus = status.raftTaskStatus()
    val statusLabel = status.localizedLabel()
    val chipDescription = stringResource(Res.string.task_after_chip_title, ref.taskNumber, title, statusLabel)
    val numberLabel = stringResource(Res.string.task_after_number, ref.taskNumber)
    val shape = RoundedCornerShape(RaftTheme.controls.compactRadius)
    val openClick: (() -> Unit)? =
        if (liveTask != null && onOpenTask != null) {
            { onOpenTask(liveTask) }
        } else {
            null
        }
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = RaftTheme.controls.compactHeight)
                    .widthIn(max = 256.dp)
                    .background(raftStatus.softColor(colors), shape)
                    .then(raftStatus.outlineColor(colors)?.let { Modifier.border(RaftStroke.Hairline, it, shape) } ?: Modifier)
                    .then(
                        if (openClick != null) {
                            Modifier.raftClickable(
                                onClick = openClick,
                                role = Role.Button,
                                shape = shape,
                                tier = RaftHoverTier.Medium,
                            )
                        } else {
                            Modifier.clip(shape)
                        }
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .semantics(mergeDescendants = true) { contentDescription = chipDescription }
                    .testTag("${TaskAfterTags.ItemChip}-${ref.taskNumber}"),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftTaskStatusPixel(raftStatus)
            RaftText(
                text = numberLabel,
                style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
                maxLines = 1,
                softWrap = false,
            )
            RaftText(
                text = title,
                modifier = Modifier.weight(1f, fill = false),
                style = typography.caption,
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onRemove != null) {
            val removeLabel = stringResource(Res.string.task_after_remove, ref.taskNumber)
            val removeShape = RoundedCornerShape(RaftRadius.Control)
            Box(
                modifier =
                    Modifier
                        .size(22.dp)
                        .raftClickable(
                            onClick = onRemove,
                            enabled = removeEnabled,
                            role = Role.Button,
                            shape = removeShape,
                        )
                        .semantics(mergeDescendants = true) { contentDescription = removeLabel }
                        .testTag("${TaskAfterTags.RemoveButton}-${ref.taskNumber}"),
                contentAlignment = Alignment.Center,
            ) {
                RaftGlyphIcon(
                    RaftGlyph.X,
                    size = 13.dp,
                    color = if (removeEnabled) colors.foregroundMuted else colors.foregroundDisabled,
                )
            }
        }
    }
}

@Composable
private fun TaskAfterAddChipButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val label = stringResource(Res.string.task_after_add)
    val shape = RoundedCornerShape(RaftRadius.Control)
    Row(
        modifier =
            Modifier
                .heightIn(min = RaftTheme.controls.compactHeight)
                .raftClickable(
                    onClick = onClick,
                    enabled = enabled,
                    role = Role.Button,
                    shape = shape,
                )
                .padding(horizontal = 6.dp, vertical = 2.dp)
                .testTag(TaskAfterTags.AddButton),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftGlyphIcon(
            RaftGlyph.Plus,
            size = 12.dp,
            color = if (enabled) colors.foregroundMuted else colors.foregroundDisabled,
        )
        RaftText(
            text = label,
            style = typography.caption.copy(fontWeight = FontWeight.Medium),
            color = if (enabled) colors.foregroundMuted else colors.foregroundDisabled,
            maxLines = 1,
        )
    }
}

/**
 * Searchable picker for adding a task this task starts after (web `useTaskAfterWrites` /
 * `TaskAfterRows` picker). Filters out self, existing dependencies, Closed tasks, and cycles.
 */
@Composable
internal fun TaskAfterAddPicker(
    task: TaskSummary,
    boardTasks: List<TaskSummary>,
    boardLoaded: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val candidates = remember(task, boardTasks) { taskAfterCandidates(task, boardTasks) }
    val optionLabels = candidates.map { row -> stringResource(Res.string.task_after_option, row.taskNumber ?: 0, row.title) }
    val options =
        remember(candidates, optionLabels) {
            candidates.mapIndexedNotNull { index, row ->
                val number = row.taskNumber ?: return@mapIndexedNotNull null
                RaftComboboxOption(
                    value = number,
                    label = optionLabels[index],
                    keywords = listOf("#$number", number.toString()),
                )
            }
        }
    val statusByNumber =
        remember(candidates) {
            candidates.mapNotNull { row -> row.taskNumber?.let { it to row.status } }.toMap()
        }
    val emptyLabel = if (boardLoaded) stringResource(Res.string.task_after_no_tasks) else ""
    RaftComboboxPicker(
        expanded = true,
        value = null,
        options = options,
        onValueChange = { picked ->
            onDismiss()
            onPick(picked)
        },
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.task_properties_starts_after),
        emptyText = { emptyLabel },
        query = query,
        onQueryChange = onQueryChange,
        searchPlaceholder = stringResource(Res.string.task_after_search_placeholder),
        width = TaskConversationAssigneePopupWidth,
        optionLeading = { option ->
            statusByNumber[option.value]?.let { status ->
                RaftTaskStatusPixel(status.raftTaskStatus())
            }
        },
    )
}

/**
 * Inline refusal / failure feedback shown in the task head when adding or removing a dependency is
 * refused by the server (e.g. cycle, closed prerequisite, max count, stale revision).
 */
@Composable
internal fun TaskAfterErrorBanner(
    taskNumber: Int?,
    error: ScreenError,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val shape = RoundedCornerShape(RaftRadius.Control)
    val headline =
        if (taskNumber != null) {
            stringResource(Res.string.task_after_failed, taskNumber)
        } else {
            error.serverMessage ?: error.code
        }
    val detail = error.serverMessage?.takeIf { it.isNotBlank() && it != headline }
    val dismissLabel = stringResource(Res.string.common_close)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(shape)
                .background(colors.dangerSoft, shape)
                .border(RaftStroke.Hairline, colors.dangerStrong.copy(alpha = 0.35f), shape)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag(TaskAfterTags.ErrorBanner),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            RaftText(
                text = headline,
                style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.dangerStrong,
            )
            if (detail != null) {
                RaftText(
                    text = detail,
                    style = typography.caption,
                    color = colors.foreground,
                )
            }
            RaftTraceIdNote(error.traceId)
        }
        Box(
            modifier =
                Modifier
                    .size(22.dp)
                    .raftClickable(
                        onClick = onDismiss,
                        role = Role.Button,
                        shape = RoundedCornerShape(RaftRadius.Control),
                    )
                    .semantics(mergeDescendants = true) { contentDescription = dismissLabel }
                    .testTag(TaskAfterTags.ErrorDismiss),
            contentAlignment = Alignment.Center,
        ) {
            RaftGlyphIcon(RaftGlyph.X, size = 14.dp, color = colors.foregroundMuted)
        }
    }
}
