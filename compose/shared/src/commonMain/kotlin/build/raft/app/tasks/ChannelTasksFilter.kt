package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.ChannelTasksScope
import build.raft.app.data.ChannelTasksScopeCounts
import build.raft.app.data.TasksUnassignedAssigneeFilterId
import build.raft.app.data.TasksViewMode
import build.raft.app.model.MemberProfile
import build.raft.app.resources.*
import build.raft.designsystem.components.LocalRaftBarButtons
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftDrawerDefaults
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftFilterChip
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSearchField
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftSegment
import build.raft.designsystem.components.RaftSegmentedControl
import build.raft.designsystem.components.RaftWindowDialog
import build.raft.designsystem.components.RaftWindowDialogProperties
import build.raft.designsystem.components.raftComboboxFilter
import build.raft.designsystem.components.raftComboboxPickerInPlace
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftScrollEdgeFade
import build.raft.designsystem.components.raftSlot
import build.raft.designsystem.components.raftTapSink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.joinList
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/**
 * Coordinates the channel Tasks card header (`ConversationSideCardsCover` on phones and
 * `conversationSideCardsColumn`'s `RaftPaneGridCard` on wide layouts) with [SharedTasksPanel]
 * in channel mode so the `Tasks` title line carries the Board/List icon switch (phone) and `+`
 * New task button without duplicating the `Tasks` heading.
 */
@Stable
internal class ChannelTasksHeadController {
    var selectedMode: TasksViewMode by mutableStateOf(TasksViewMode.List)
    var onSelectMode: ((TasksViewMode) -> Unit)? by mutableStateOf(null)
    var showViewModeSwitch: Boolean by mutableStateOf(true)
    var showCreateButton: Boolean by mutableStateOf(false)
    var onCreateClick: (() -> Unit)? by mutableStateOf(null)
    var registered: Boolean by mutableStateOf(false)
}

internal val LocalChannelTasksHeadController = staticCompositionLocalOf<ChannelTasksHeadController?> { null }

/** Filter fields behind the single `Filter` button in a channel's Tasks panel (`botiverse/slock#20100`). */
internal enum class ChannelTasksFilterField {
    Assignee,
    Creator,
}

/** Test tags for a channel's Tasks one-Filter toolbar, chips, sheet, and popover. */
internal object ChannelTasksFilterTags {
    const val TitleLine = "channel-tasks-title-line"
    const val Toolbar = "channel-tasks-toolbar"
    const val Scope = "channel-tasks-scope"
    const val ScopeAll = "channel-tasks-filter-all"
    const val ScopeForMe = "channel-tasks-filter-mine"
    const val ScopeWorking = "channel-tasks-filter-working"
    const val FilterButton = "channel-tasks-filter"
    const val ChipsRow = "channel-tasks-filter-chips"
    const val ChipAssignee = "channel-tasks-filter-chip-assignee"
    const val ChipCreator = "channel-tasks-filter-chip-creator"
    const val SheetSurface = "channel-tasks-filter-sheet"
    const val SheetBack = "channel-tasks-filter-sheet-back"
    const val SheetSearch = "channel-tasks-filter-sheet-search"
    const val SheetDone = "channel-tasks-filter-sheet-done"
    const val SheetClearField = "channel-tasks-filter-sheet-clear-field"
    const val FieldAssignee = "channel-tasks-filter-field-assignee"
    const val FieldCreator = "channel-tasks-filter-field-creator"
    const val PopoverSearch = "channel-tasks-filter-popover-search"

    fun option(field: ChannelTasksFilterField, value: String): String =
        "channel-tasks-filter-option-${field.name.lowercase()}-$value"
}

/**
 * Icon-only Board / List switch placed on the channel Tasks title line on phones
 * (`[Board | List]`, matching the phone Tasks layout in `dm:@Noel:#2`).
 */
@Composable
internal fun ChannelTasksViewModeSwitch(
    selectedMode: TasksViewMode,
    onSelectMode: (TasksViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val boardLabel = stringResource(Res.string.tasks_view_board)
    val listLabel = stringResource(Res.string.tasks_view_list)
    val viewLabel = stringResource(Res.string.tasks_view_label)
    RaftSegmentedControl(
        iconsOnly = true,
        modifier =
            modifier
                .testTag(SharedTasksToolbarTags.View)
                .semantics { contentDescription = viewLabel },
    ) {
        RaftSegment(
            text = boardLabel,
            selected = selectedMode == TasksViewMode.Board,
            onClick = { onSelectMode(TasksViewMode.Board) },
            icon = { RaftSlotIcon(RaftLucideIconName.Columns3) },
            modifier = Modifier.testTag("${SharedTasksToolbarTags.View}-board"),
        )
        RaftSegment(
            text = listLabel,
            selected = selectedMode == TasksViewMode.List,
            onClick = { onSelectMode(TasksViewMode.List) },
            icon = { RaftSlotIcon(RaftLucideIconName.LayoutList) },
            modifier = Modifier.testTag("${SharedTasksToolbarTags.View}-list"),
        )
    }
}

/** Trailing actions on the phone `Tasks` title line: optional `[Board | List]` switch, then `+`. */
@Composable
internal fun RowScope.ChannelTasksPhoneHeaderActions(
    selectedMode: TasksViewMode,
    onSelectMode: (TasksViewMode) -> Unit,
    showCreateButton: Boolean,
    onCreateClick: () -> Unit,
    showViewModeSwitch: Boolean = true,
) {
    if (showViewModeSwitch) {
        ChannelTasksViewModeSwitch(
            selectedMode = selectedMode,
            onSelectMode = onSelectMode,
            // Without a trailing 44dp ghost icon button, align the segmented control's end to the 16dp edge.
            modifier = Modifier.padding(end = if (showCreateButton) 0.dp else 11.dp),
        )
    }
    if (showCreateButton) {
        RaftIconButton(
            onClick = onCreateClick,
            tooltip = stringResource(Res.string.tasks_action_new_task),
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Lg,
            modifier = Modifier.testTag(SharedTasksToolbarTags.NewTask),
        ) {
            RaftSlotIcon(RaftLucideIconName.Plus)
        }
    }
}

/**
 * Standalone channel Tasks title line used when [SharedTasksPanel] is composed in channel mode
 * without an enclosing card header (`LocalChannelTasksHeadController.current == null`):
 * `Tasks`, then the optional icon-only Board / List switch, then `+` for New task.
 */
@Composable
internal fun ChannelTasksTitleLine(
    selectedMode: TasksViewMode,
    onSelectMode: (TasksViewMode) -> Unit,
    showCreateButton: Boolean,
    onCreateClick: () -> Unit,
    modifier: Modifier = Modifier,
    showViewModeSwitch: Boolean = true,
) {
    val colors = RaftTheme.colors
    val headHeight = RaftTheme.controls.headHeight
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(headHeight)
                .background(colors.layerCanvas)
                .testTag(ChannelTasksFilterTags.TitleLine),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height((headHeight - RaftStroke.Hairline).coerceAtLeast(0.dp))
                    .raftSafeAreaHorizontalPadding()
                    .padding(start = 16.dp, end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CompositionLocalProvider(LocalRaftBarButtons provides true) {
                RaftText(
                    text = stringResource(Res.string.tasks_title),
                    style = RaftTheme.typography.headline,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                ChannelTasksPhoneHeaderActions(
                    selectedMode = selectedMode,
                    onSelectMode = onSelectMode,
                    showCreateButton = showCreateButton,
                    onCreateClick = onCreateClick,
                    showViewModeSwitch = showViewModeSwitch,
                )
            }
        }
        Box(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(RaftStroke.Hairline)
                    .background(colors.lineSeam),
        )
    }
}

/**
 * Channel Tasks toolbar + active filter chip line (`botiverse/slock#20100`, `raft-design#1743`):
 * - Line 1: `All [N]` / `For me [M]` (`SegmentedControl` with active `Todo` + `In progress` counts)
 *   at the start, and one `Filter` trigger button at the end.
 * - Line 2 (only while at least one filter applies): horizontally scrolling `RaftFilterChip` row
 *   (`Assignee: ... ×`, `Creator: ... ×`) with `Clear all` pinned at its end.
 *
 * Tapping `Filter` opens a drill-down bottom sheet on phones (`!raftComboboxPickerInPlace()`) or
 * an anchored filter popover on wide layouts (`raftComboboxPickerInPlace()`).
 */
@Composable
internal fun ChannelTasksToolbarAndChips(
    scope: ChannelTasksScope,
    scopeCounts: ChannelTasksScopeCounts,
    onSelectScope: (ChannelTasksScope) -> Unit,
    assigneeOptions: List<RaftComboboxOption<String>>,
    creatorOptions: List<RaftComboboxOption<String>>,
    selectedAssigneeIds: Set<String>,
    selectedCreatorIds: Set<String>,
    onToggleAssignee: (String) -> Unit,
    onClearAssignees: () -> Unit,
    onToggleCreator: (String) -> Unit,
    onClearCreators: () -> Unit,
    onClearAll: () -> Unit,
    filterOpen: Boolean,
    onFilterOpenChange: (Boolean) -> Unit,
    membersByIdentityId: Map<String, MemberProfile>,
    viewerIdentityId: String?,
    serverId: String?,
    horizontalPadding: Dp,
    workingEnabled: Boolean = false,
    workingCount: Int = 0,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val appliedFieldCount =
        (if (selectedAssigneeIds.isNotEmpty()) 1 else 0) +
            (if (selectedCreatorIds.isNotEmpty()) 1 else 0)
    val filterButtonLabel = stringResource(Res.string.tasks_filter_menu_button)
    val filterButtonA11y =
        if (appliedFieldCount > 0) {
            stringResource(Res.string.tasks_filter_menu_button_applied, appliedFieldCount)
        } else {
            filterButtonLabel
        }
    val scopeAriaLabel =
        stringResource(
            if (workingEnabled) {
                Res.string.tasks_side_panel_scope_label_with_working
            } else {
                Res.string.tasks_side_panel_scope_label
            },
        )
    val inPlacePopover = raftComboboxPickerInPlace()
    val isWorkingScope = workingEnabled && scope == ChannelTasksScope.Working

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.layerCanvas)
                .raftSlot("tasks-panel-toolbar"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .raftSafeAreaHorizontalPadding()
                    .padding(horizontal = horizontalPadding, vertical = 8.dp)
                    .testTag(ChannelTasksFilterTags.Toolbar),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                RaftSegmentedControl(
                    modifier =
                        Modifier
                            .testTag(ChannelTasksFilterTags.Scope)
                            .semantics { contentDescription = scopeAriaLabel },
                ) {
                    RaftSegment(
                        text = stringResource(Res.string.tasks_scope_all),
                        count = scopeCounts.allActive.takeIf { it > 0 }?.toString(),
                        selected = scope == ChannelTasksScope.All,
                        onClick = { onSelectScope(ChannelTasksScope.All) },
                        modifier = Modifier.testTag(ChannelTasksFilterTags.ScopeAll),
                    )
                    RaftSegment(
                        text = stringResource(Res.string.tasks_side_panel_for_me),
                        count = scopeCounts.forMeActive.takeIf { it > 0 }?.toString(),
                        selected = scope == ChannelTasksScope.ForMe,
                        onClick = { onSelectScope(ChannelTasksScope.ForMe) },
                        modifier = Modifier.testTag(ChannelTasksFilterTags.ScopeForMe),
                    )
                    if (workingEnabled) {
                        RaftSegment(
                            text = stringResource(Res.string.tasks_side_panel_working),
                            count = workingCount.takeIf { it > 0 }?.toString(),
                            selected = scope == ChannelTasksScope.Working,
                            onClick = { onSelectScope(ChannelTasksScope.Working) },
                            modifier = Modifier.testTag(ChannelTasksFilterTags.ScopeWorking),
                        )
                    }
                }
            }
            if (!isWorkingScope) {
                Box {
                    RaftPickerTriggerButton(
                        text = filterButtonLabel,
                        onClick = { onFilterOpenChange(!filterOpen) },
                        hasValue = false,
                        leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.ListFilter, size = 14.dp) },
                        modifier =
                            Modifier
                                .testTag(ChannelTasksFilterTags.FilterButton)
                                .semantics { contentDescription = filterButtonA11y },
                    )
                    if (inPlacePopover) {
                        ChannelTasksFilterPopover(
                            expanded = filterOpen,
                            onDismiss = { onFilterOpenChange(false) },
                            assigneeOptions = assigneeOptions,
                            creatorOptions = creatorOptions,
                            selectedAssigneeIds = selectedAssigneeIds,
                            selectedCreatorIds = selectedCreatorIds,
                            onToggleAssignee = onToggleAssignee,
                            onClearAssignees = onClearAssignees,
                            onToggleCreator = onToggleCreator,
                            onClearCreators = onClearCreators,
                            membersByIdentityId = membersByIdentityId,
                            viewerIdentityId = viewerIdentityId,
                            serverId = serverId,
                        )
                    }
                }
            }
        }

        // Assignee and Creator are a task's: Working lists agents (threads as well as tasks), so neither narrows it.
        if (!isWorkingScope && appliedFieldCount > 0) {
            ChannelTasksFilterChipsRow(
                assigneeOptions = assigneeOptions,
                creatorOptions = creatorOptions,
                selectedAssigneeIds = selectedAssigneeIds,
                selectedCreatorIds = selectedCreatorIds,
                onClearAssignees = onClearAssignees,
                onClearCreators = onClearCreators,
                onClearAll = onClearAll,
                horizontalPadding = horizontalPadding,
            )
        }
    }

    if (!inPlacePopover && filterOpen && !isWorkingScope) {
        ChannelTasksFilterSheet(
            onDismiss = { onFilterOpenChange(false) },
            assigneeOptions = assigneeOptions,
            creatorOptions = creatorOptions,
            selectedAssigneeIds = selectedAssigneeIds,
            selectedCreatorIds = selectedCreatorIds,
            onToggleAssignee = onToggleAssignee,
            onClearAssignees = onClearAssignees,
            onToggleCreator = onToggleCreator,
            onClearCreators = onClearCreators,
            membersByIdentityId = membersByIdentityId,
            viewerIdentityId = viewerIdentityId,
            serverId = serverId,
        )
    }
}

/**
 * Resolves the display label for a filter field's selected ids in selection order, using the
 * option's `triggerLabel` or `label` and falling back to the raw id if absent.
 */
internal fun channelTasksSelectedOptionLabels(
    selectedIds: Set<String>,
    options: List<RaftComboboxOption<String>>,
): List<String> {
    if (selectedIds.isEmpty()) return emptyList()
    val byValue = options.associateBy { it.value }
    return selectedIds.map { id ->
        val option = byValue[id]
        option?.triggerLabel ?: option?.label ?: id
    }
}

@Composable
private fun ChannelTasksFilterChipsRow(
    assigneeOptions: List<RaftComboboxOption<String>>,
    creatorOptions: List<RaftComboboxOption<String>>,
    selectedAssigneeIds: Set<String>,
    selectedCreatorIds: Set<String>,
    onClearAssignees: () -> Unit,
    onClearCreators: () -> Unit,
    onClearAll: () -> Unit,
    horizontalPadding: Dp,
) {
    val strings = RaftTheme.strings
    val assigneeFieldLabel = stringResource(Res.string.tasks_chip_assignee)
    val creatorFieldLabel = stringResource(Res.string.tasks_chip_creator)
    val chipsAriaLabel = stringResource(Res.string.tasks_filter_menu_chips_label)
    val scrollState = rememberScrollState()

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .padding(start = horizontalPadding, end = horizontalPadding, bottom = 8.dp)
                .testTag(ChannelTasksFilterTags.ChipsRow)
                .semantics { contentDescription = chipsAriaLabel },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .raftScrollEdgeFade(scrollState)
                    .horizontalScroll(scrollState),
            verticalAlignment = Alignment.CenterVertically,
            // 16dp gap clears RaftFilterChip's trailing × 10dp touch overhang.
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (selectedAssigneeIds.isNotEmpty()) {
                val labels = remember(selectedAssigneeIds, assigneeOptions) {
                    channelTasksSelectedOptionLabels(selectedAssigneeIds, assigneeOptions)
                }
                val joined = strings.joinList(labels)
                RaftFilterChip(
                    text = stringResource(Res.string.common_filter_values, assigneeFieldLabel, joined),
                    onRemove = onClearAssignees,
                    removeLabel = stringResource(Res.string.common_clear_filter, assigneeFieldLabel),
                    leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.User, size = 14.dp) },
                    modifier =
                        Modifier
                            .widthIn(max = 260.dp)
                            .testTag(ChannelTasksFilterTags.ChipAssignee),
                )
            }
            if (selectedCreatorIds.isNotEmpty()) {
                val labels = remember(selectedCreatorIds, creatorOptions) {
                    channelTasksSelectedOptionLabels(selectedCreatorIds, creatorOptions)
                }
                val joined = strings.joinList(labels)
                RaftFilterChip(
                    text = stringResource(Res.string.common_filter_values, creatorFieldLabel, joined),
                    onRemove = onClearCreators,
                    removeLabel = stringResource(Res.string.common_clear_filter, creatorFieldLabel),
                    leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.CircleUserRound, size = 14.dp) },
                    modifier =
                        Modifier
                            .widthIn(max = 260.dp)
                            .testTag(ChannelTasksFilterTags.ChipCreator),
                )
            }
        }
        RaftButton(
            text = stringResource(Res.string.tasks_action_clear_all),
            onClick = onClearAll,
            variant = RaftButtonVariant.Ghost,
            size = RaftButtonSize.Md,
            widenTouchTarget = true,
            modifier = Modifier.testTag(SharedTasksToolbarTags.Clear),
        )
    }
}

/**
 * Phone drill-down bottom sheet for channel Tasks filtering (`Filter` root -> `Assignee` / `Creator`
 * people picker with search, avatars, checkmarks, and full-width pink `Done` button).
 */
@Composable
internal fun ChannelTasksFilterSheet(
    onDismiss: () -> Unit,
    assigneeOptions: List<RaftComboboxOption<String>>,
    creatorOptions: List<RaftComboboxOption<String>>,
    selectedAssigneeIds: Set<String>,
    selectedCreatorIds: Set<String>,
    onToggleAssignee: (String) -> Unit,
    onClearAssignees: () -> Unit,
    onToggleCreator: (String) -> Unit,
    onClearCreators: () -> Unit,
    membersByIdentityId: Map<String, MemberProfile>,
    viewerIdentityId: String?,
    serverId: String?,
    initialField: ChannelTasksFilterField? = null,
) {
    var activeField by remember(initialField) { mutableStateOf(initialField) }
    var searchQuery by remember { mutableStateOf("") }

    RaftWindowDialog(
        onDismissRequest = {
            if (activeField != null) {
                activeField = null
                searchQuery = ""
            } else {
                onDismiss()
            }
        },
        properties = RaftWindowDialogProperties(drawScrim = true, platformTransition = false),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    // raw-click: scrim tap outside the bottom sheet dismisses the filter sheet.
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } }
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            ChannelTasksFilterSheetSurface(
                activeField = activeField,
                onSelectField = { field ->
                    activeField = field
                    searchQuery = ""
                },
                onBackToRoot = {
                    activeField = null
                    searchQuery = ""
                },
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                assigneeOptions = assigneeOptions,
                creatorOptions = creatorOptions,
                selectedAssigneeIds = selectedAssigneeIds,
                selectedCreatorIds = selectedCreatorIds,
                onToggleAssignee = onToggleAssignee,
                onClearAssignees = onClearAssignees,
                onToggleCreator = onToggleCreator,
                onClearCreators = onClearCreators,
                membersByIdentityId = membersByIdentityId,
                viewerIdentityId = viewerIdentityId,
                serverId = serverId,
                onDone = onDismiss,
                clearNavigationBar = true,
            )
        }
    }
}

/**
 * Surface of [ChannelTasksFilterSheet] (without its modal window), shared between production and
 * deterministic phone Roborazzi fixtures.
 */
@Composable
internal fun ChannelTasksFilterSheetSurface(
    activeField: ChannelTasksFilterField?,
    onSelectField: (ChannelTasksFilterField) -> Unit,
    onBackToRoot: () -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    assigneeOptions: List<RaftComboboxOption<String>>,
    creatorOptions: List<RaftComboboxOption<String>>,
    selectedAssigneeIds: Set<String>,
    selectedCreatorIds: Set<String>,
    onToggleAssignee: (String) -> Unit,
    onClearAssignees: () -> Unit,
    onToggleCreator: (String) -> Unit,
    onClearCreators: () -> Unit,
    membersByIdentityId: Map<String, MemberProfile>,
    viewerIdentityId: String?,
    serverId: String?,
    onDone: () -> Unit,
    clearNavigationBar: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val sheetShape = RoundedCornerShape(topStart = RaftRadius.Dialog, topEnd = RaftRadius.Dialog)
    val assigneeLabel = stringResource(Res.string.tasks_chip_assignee)
    val creatorLabel = stringResource(Res.string.tasks_chip_creator)

    CompositionLocalProvider(
        LocalRaftContentColor provides colors.foreground,
        LocalRaftSurfaceColor provides colors.layerPopover,
    ) {
        Column(
            modifier =
                modifier
                    .widthIn(max = RaftDrawerDefaults.MaxWidth)
                    .fillMaxWidth()
                    .clip(sheetShape)
                    .background(colors.layerPopover, sheetShape)
                    .border(RaftStroke.Hairline, colors.lineSeam, sheetShape)
                    .raftTapSink()
                    .then(
                        if (clearNavigationBar) {
                            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                        } else {
                            Modifier
                        },
                    )
                    .testTag(ChannelTasksFilterTags.SheetSurface),
        ) {
            // Grab handle matching RaftDrawer / RaftSheet (`36dp x 4dp` centered `lineSeam` pill).
            Box(
                modifier = Modifier.fillMaxWidth().height(RaftDrawerDefaults.GrabHandleHeight),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier =
                        Modifier
                            .padding(top = 6.dp)
                            .size(width = 36.dp, height = 4.dp)
                            .background(colors.lineSeam, CircleShape),
                )
            }

            if (activeField == null) {
                RaftText(
                    text = stringResource(Res.string.tasks_filter_menu_button),
                    style = typography.headline,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .semantics { heading() },
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    RaftMenuItem(
                        text = assigneeLabel,
                        onClick = { onSelectField(ChannelTasksFilterField.Assignee) },
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.User) },
                        shortcut = selectedAssigneeIds.size.takeIf { it > 0 }?.toString(),
                        trailingIcon = { RaftGlyphIcon(RaftGlyph.ChevronRight, size = 16.dp, color = colors.foregroundHint) },
                        minHeight = 44.dp,
                        modifier = Modifier.testTag(ChannelTasksFilterTags.FieldAssignee),
                    )
                    RaftMenuItem(
                        text = creatorLabel,
                        onClick = { onSelectField(ChannelTasksFilterField.Creator) },
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.CircleUserRound) },
                        shortcut = selectedCreatorIds.size.takeIf { it > 0 }?.toString(),
                        trailingIcon = { RaftGlyphIcon(RaftGlyph.ChevronRight, size = 16.dp, color = colors.foregroundHint) },
                        minHeight = 44.dp,
                        modifier = Modifier.testTag(ChannelTasksFilterTags.FieldCreator),
                    )
                }
            } else {
                val fieldTitle = if (activeField == ChannelTasksFilterField.Assignee) assigneeLabel else creatorLabel
                val fieldOptions = if (activeField == ChannelTasksFilterField.Assignee) assigneeOptions else creatorOptions
                val selectedForField = if (activeField == ChannelTasksFilterField.Assignee) selectedAssigneeIds else selectedCreatorIds
                val onToggleOption: (String) -> Unit =
                    if (activeField == ChannelTasksFilterField.Assignee) onToggleAssignee else onToggleCreator
                val onClearField: () -> Unit =
                    if (activeField == ChannelTasksFilterField.Assignee) onClearAssignees else onClearCreators
                val filteredOptions = remember(fieldOptions, searchQuery) { raftComboboxFilter(fieldOptions, searchQuery) }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RaftIconButton(
                        onClick = onBackToRoot,
                        tooltip = stringResource(Res.string.common_back),
                        variant = RaftButtonVariant.Ghost,
                        size = RaftIconButtonSize.Md,
                        modifier = Modifier.testTag(ChannelTasksFilterTags.SheetBack),
                    ) {
                        RaftGlyphIcon(RaftGlyph.ChevronLeft, size = 18.dp, color = colors.foreground)
                    }
                    RaftText(
                        text = fieldTitle,
                        style = typography.headline,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).semantics { heading() },
                    )
                    if (selectedForField.isNotEmpty()) {
                        RaftButton(
                            text = stringResource(Res.string.common_clear),
                            onClick = onClearField,
                            variant = RaftButtonVariant.Ghost,
                            size = RaftButtonSize.Md,
                            widenTouchTarget = true,
                            modifier = Modifier.testTag(ChannelTasksFilterTags.SheetClearField),
                        )
                    }
                }

                RaftMenuSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = stringResource(Res.string.search_filter_search),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp)
                            .testTag(ChannelTasksFilterTags.SheetSearch),
                )

                if (filteredOptions.isEmpty()) {
                    RaftText(
                        text = stringResource(Res.string.tasks_filter_menu_no_people),
                        style = typography.callout,
                        color = colors.foregroundHint,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 360.dp),
                        contentPadding = PaddingValues(6.dp),
                    ) {
                        items(filteredOptions.size, key = { idx -> "${activeField.name}:${filteredOptions[idx].value}" }) { idx ->
                            val option = filteredOptions[idx]
                            val isMemberRow =
                                option.value != viewerIdentityId &&
                                    option.value != TasksUnassignedAssigneeFilterId &&
                                    option.value in membersByIdentityId
                            RaftMenuItem(
                                text = option.label,
                                checked = option.value in selectedForField,
                                onClick = { onToggleOption(option.value) },
                                leadingIcon =
                                    if (isMemberRow) {
                                        {
                                            TasksIdentityOptionLeading(
                                                optionId = option.value,
                                                viewerIdentityId = viewerIdentityId,
                                                membersByIdentityId = membersByIdentityId,
                                                serverId = serverId,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                iconSize = 20.dp,
                                minHeight = 44.dp,
                                modifier = Modifier.testTag(ChannelTasksFilterTags.option(activeField, option.value)),
                            )
                        }
                    }
                }
            }

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
            ) {
                RaftButton(
                    text = stringResource(Res.string.common_done),
                    onClick = onDone,
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Lg,
                    modifier = Modifier.fillMaxWidth().testTag(ChannelTasksFilterTags.SheetDone),
                )
            }
        }
    }
}

/**
 * Wide / desktop anchored `Filter` menu (`botiverse/slock#20100` `FilterMenu`):
 * - Root: `Filter…` search box (matching across both Assignee and Creator options as
 *   `"Assignee: <name>"` / `"Creator: <name>"`) plus `Assignee >` and `Creator >` rows.
 * - Field drill-in: `< Assignee` / `< Creator` header (with `Clear` when active), `Search…`, and
 *   multi-select people list with avatars and checkmarks.
 */
@Composable
private fun ChannelTasksFilterPopover(
    expanded: Boolean,
    onDismiss: () -> Unit,
    assigneeOptions: List<RaftComboboxOption<String>>,
    creatorOptions: List<RaftComboboxOption<String>>,
    selectedAssigneeIds: Set<String>,
    selectedCreatorIds: Set<String>,
    onToggleAssignee: (String) -> Unit,
    onClearAssignees: () -> Unit,
    onToggleCreator: (String) -> Unit,
    onClearCreators: () -> Unit,
    membersByIdentityId: Map<String, MemberProfile>,
    viewerIdentityId: String?,
    serverId: String?,
) {
    var activeField by remember { mutableStateOf<ChannelTasksFilterField?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    LaunchedEffect(expanded) {
        if (!expanded) {
            activeField = null
            searchQuery = ""
        }
    }

    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val assigneeLabel = stringResource(Res.string.tasks_chip_assignee)
    val creatorLabel = stringResource(Res.string.tasks_chip_creator)

    RaftDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        width = 240.dp,
        offset = 4.dp,
        alignEnd = true,
        typing = expanded,
        header = {
            Column(Modifier.fillMaxWidth()) {
                if (activeField != null) {
                    val field = activeField!!
                    val fieldTitle = if (field == ChannelTasksFilterField.Assignee) assigneeLabel else creatorLabel
                    val hasSelected =
                        if (field == ChannelTasksFilterField.Assignee) selectedAssigneeIds.isNotEmpty() else selectedCreatorIds.isNotEmpty()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        RaftIconButton(
                            onClick = {
                                activeField = null
                                searchQuery = ""
                            },
                            tooltip = stringResource(Res.string.common_back),
                            variant = RaftButtonVariant.Ghost,
                            size = RaftIconButtonSize.Sm,
                            modifier = Modifier.testTag(ChannelTasksFilterTags.SheetBack),
                        ) {
                            RaftGlyphIcon(RaftGlyph.ChevronLeft, size = 16.dp, color = colors.foreground)
                        }
                        RaftText(
                            text = fieldTitle,
                            style = typography.caption.copy(fontWeight = FontWeight.Bold),
                            color = colors.foregroundHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        if (hasSelected) {
                            RaftButton(
                                text = stringResource(Res.string.common_clear),
                                onClick = if (field == ChannelTasksFilterField.Assignee) onClearAssignees else onClearCreators,
                                variant = RaftButtonVariant.Ghost,
                                size = RaftButtonSize.Compact,
                                modifier = Modifier.testTag(ChannelTasksFilterTags.SheetClearField),
                            )
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(colors.lineHairline))
                }
                RaftMenuSearchField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder =
                        stringResource(
                            if (activeField == null) Res.string.tasks_filter_menu_search_placeholder
                            else Res.string.search_filter_search,
                        ),
                    modifier = Modifier.fillMaxWidth().testTag(ChannelTasksFilterTags.PopoverSearch),
                )
            }
        },
    ) {
        if (activeField == null) {
            val trimmed = searchQuery.trim()
            if (trimmed.isEmpty()) {
                RaftMenuItem(
                    text = assigneeLabel,
                    onClick = {
                        activeField = ChannelTasksFilterField.Assignee
                        searchQuery = ""
                    },
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.User) },
                    shortcut = selectedAssigneeIds.size.takeIf { it > 0 }?.toString(),
                    trailingIcon = { RaftGlyphIcon(RaftGlyph.ChevronRight, size = 14.dp, color = colors.foregroundHint) },
                    modifier = Modifier.testTag(ChannelTasksFilterTags.FieldAssignee),
                )
                RaftMenuItem(
                    text = creatorLabel,
                    onClick = {
                        activeField = ChannelTasksFilterField.Creator
                        searchQuery = ""
                    },
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.CircleUserRound) },
                    shortcut = selectedCreatorIds.size.takeIf { it > 0 }?.toString(),
                    trailingIcon = { RaftGlyphIcon(RaftGlyph.ChevronRight, size = 14.dp, color = colors.foregroundHint) },
                    modifier = Modifier.testTag(ChannelTasksFilterTags.FieldCreator),
                )
            } else {
                val assigneeMatches = remember(assigneeOptions, trimmed) { raftComboboxFilter(assigneeOptions, trimmed) }
                val creatorMatches = remember(creatorOptions, trimmed) { raftComboboxFilter(creatorOptions, trimmed) }
                if (assigneeMatches.isEmpty() && creatorMatches.isEmpty()) {
                    RaftText(
                        text = stringResource(Res.string.tasks_filter_menu_no_match, trimmed),
                        style = typography.callout,
                        color = colors.foregroundHint,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                } else {
                    assigneeMatches.forEach { option ->
                        val isMemberRow =
                            option.value != viewerIdentityId &&
                                option.value != TasksUnassignedAssigneeFilterId &&
                                option.value in membersByIdentityId
                        RaftMenuItem(
                            text = stringResource(Res.string.common_filter_values, assigneeLabel, option.label),
                            checked = option.value in selectedAssigneeIds,
                            onClick = { onToggleAssignee(option.value) },
                            leadingIcon =
                                if (isMemberRow) {
                                    {
                                        TasksIdentityOptionLeading(
                                            optionId = option.value,
                                            viewerIdentityId = viewerIdentityId,
                                            membersByIdentityId = membersByIdentityId,
                                            serverId = serverId,
                                        )
                                    }
                                } else {
                                    null
                                },
                            iconSize = 20.dp,
                            modifier = Modifier.testTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Assignee, option.value)),
                        )
                    }
                    creatorMatches.forEach { option ->
                        val isMemberRow =
                            option.value != viewerIdentityId &&
                                option.value != TasksUnassignedAssigneeFilterId &&
                                option.value in membersByIdentityId
                        RaftMenuItem(
                            text = stringResource(Res.string.common_filter_values, creatorLabel, option.label),
                            checked = option.value in selectedCreatorIds,
                            onClick = { onToggleCreator(option.value) },
                            leadingIcon =
                                if (isMemberRow) {
                                    {
                                        TasksIdentityOptionLeading(
                                            optionId = option.value,
                                            viewerIdentityId = viewerIdentityId,
                                            membersByIdentityId = membersByIdentityId,
                                            serverId = serverId,
                                        )
                                    }
                                } else {
                                    null
                                },
                            iconSize = 20.dp,
                            modifier = Modifier.testTag(ChannelTasksFilterTags.option(ChannelTasksFilterField.Creator, option.value)),
                        )
                    }
                }
            }
        } else {
            val field = activeField!!
            val fieldOptions = if (field == ChannelTasksFilterField.Assignee) assigneeOptions else creatorOptions
            val selectedForField = if (field == ChannelTasksFilterField.Assignee) selectedAssigneeIds else selectedCreatorIds
            val onToggleOption: (String) -> Unit =
                if (field == ChannelTasksFilterField.Assignee) onToggleAssignee else onToggleCreator
            val filteredOptions = remember(fieldOptions, searchQuery) { raftComboboxFilter(fieldOptions, searchQuery) }
            if (filteredOptions.isEmpty()) {
                RaftText(
                    text = stringResource(Res.string.tasks_filter_menu_no_people),
                    style = typography.callout,
                    color = colors.foregroundHint,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                )
            } else {
                filteredOptions.forEach { option ->
                    val isMemberRow =
                        option.value != viewerIdentityId &&
                            option.value != TasksUnassignedAssigneeFilterId &&
                            option.value in membersByIdentityId
                    RaftMenuItem(
                        text = option.label,
                        checked = option.value in selectedForField,
                        onClick = { onToggleOption(option.value) },
                        leadingIcon =
                            if (isMemberRow) {
                                {
                                    TasksIdentityOptionLeading(
                                        optionId = option.value,
                                        viewerIdentityId = viewerIdentityId,
                                        membersByIdentityId = membersByIdentityId,
                                        serverId = serverId,
                                    )
                                }
                            } else {
                                null
                            },
                        iconSize = 20.dp,
                        modifier = Modifier.testTag(ChannelTasksFilterTags.option(field, option.value)),
                    )
                }
            }
        }
    }
}
