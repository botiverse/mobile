package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.ServerTaskBoardStatuses
import build.raft.app.data.ServerTaskSort
import build.raft.app.data.TasksPageScope
import build.raft.app.data.TasksQueryIntent
import build.raft.app.data.TasksQueryState
import build.raft.app.data.TasksViewMode
import build.raft.app.localizedLabel
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskStatus
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.resources.*
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.app.thread.localizedLabel
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftFitToolbar
import build.raft.designsystem.components.RaftFitToolbarAction
import build.raft.designsystem.components.RaftFitToolbarChoice
import build.raft.designsystem.components.RaftFitToolbarDefaults
import build.raft.designsystem.components.RaftFitToolbarOption
import build.raft.designsystem.components.RaftFitToolbarPrimary
import build.raft.designsystem.components.RaftFitToolbarScope
import build.raft.designsystem.components.RaftFitToolbarSearch
import build.raft.designsystem.components.RaftFitToolbarView
import build.raft.designsystem.components.RaftFitToolbarViewOption
import build.raft.designsystem.components.RaftTaskStatusPixel
import build.raft.designsystem.theme.LocalRaftContentColor

/** Test tags of the Tasks page's toolbar (web `tasks-page-*` data-testids). */
internal object SharedTasksQueryToolbarTags {
    const val Toolbar = "tasks-page-toolbar"
    /** The scope; its segments are `tasks-page-scope-mine` / `tasks-page-scope-all`. */
    const val Scope = "tasks-page-scope"
    const val Search = "tasks-page-search"
    const val Filters = "tasks-page-filters"
    const val Status = "tasks-page-filter-status"
    const val Sort = "tasks-page-sort"
    const val NewTask = "tasks-page-new-task"
}

/**
 * The Tasks page's toolbar (web `TasksPageToolbar`, `slock#17982`) on [RaftFitToolbar], wrapping:
 * `[Mine N | All N] [search] [Channels & DMs] [Status] [Creator] [Assignee] [Clear all] [Sort] [List | Board] [⋯]`.
 *
 * Each multi-select filter is a [build.raft.designsystem.components.RaftComboboxTagFilter]:
 * applied filters come first and show removable tags in chosen order with responsive `+N` folding
 * and a clear ×; Clear all ends them (not the search, which has its ×). Status lists the five
 * fixed board statuses with status icons and no search row; Channels & DMs, Creator, and Assignee
 * include search. Only one filter list is open at a time, and applied-first order + Clear all hold
 * until it closes.
 *
 * As the toolbar narrows the search may give way to its button; opened over the scope, system
 * Back first empties it, then closes it (as Esc, and as the Members toolbar), and only while it
 * covers the scope, so a search on its own line never swallows Back.
 */
@Composable
internal fun SharedTasksQueryToolbar(
    state: TasksQueryState,
    scopeCounts: Map<TasksPageScope, Int?>,
    onIntent: (TasksQueryIntent) -> Unit,
    selectedMode: TasksViewMode,
    onModeSelected: (TasksViewMode) -> Unit,
    openFilterId: String?,
    onFilterClick: (String) -> Unit,
    /** Horizontal inset matching the Tasks page container (`16dp` narrow, `20dp` wide; web `TASKS_PAGE_TOOLBAR_CLASS`). */
    horizontalPadding: Dp = RaftFitToolbarDefaults.HorizontalPadding,
    /** Global Tasks page "New task" primary button (web `TasksPageToolbar.onNewTask`); null hides it. */
    onNewTask: (() -> Unit)? = null,
    channelOptions: List<RaftComboboxOption<String>> = emptyList(),
    channelIcons: Map<String, RaftLucideIconName> = emptyMap(),
    channelLoungeAgentIds: Map<String, String?> = emptyMap(),
    creatorOptions: List<RaftComboboxOption<String>> = emptyList(),
    assigneeOptions: List<RaftComboboxOption<String>> = emptyList(),
    membersByIdentityId: Map<String, MemberProfile> = emptyMap(),
    viewerIdentityId: String? = null,
    serverId: String? = null,
    serverPublicPageLive: Boolean = false,
    onDismissFilter: ((String) -> Unit)? = null,
) {
    val query = state.query
    var searchOpen by remember { mutableStateOf(false) }
    var searchOverScope by remember { mutableStateOf(false) }
    var statusExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(openFilterId) {
        if (openFilterId != null && openFilterId != "status") statusExpanded = false
    }
    RaftBackHandler(enabled = searchOverScope, label = "tasks_toolbar_search") {
        if (state.searchDraft.isNotEmpty()) onIntent(TasksQueryIntent.SetSearch("")) else searchOpen = false
    }
    val dismissParentFilter: (String) -> Unit = { id ->
        if (openFilterId == id) {
            onDismissFilter?.invoke(id) ?: onFilterClick(id)
        }
    }
    val scopeLabels =
        mapOf(
            TasksPageScope.Mine to stringResource(Res.string.tasks_scope_mine),
            TasksPageScope.All to stringResource(Res.string.tasks_scope_all),
        )
    val searchLabel = stringResource(Res.string.tasks_search_label)
    // Trigger carries the filter's full name matching the picker title (web `ChannelFilterChip`, slock#17823).
    val channelLabel = stringResource(Res.string.tasks_filter_channel)
    val statusLabel = stringResource(Res.string.tasks_chip_status)
    val creatorLabel = stringResource(Res.string.tasks_chip_creator)
    val assigneeLabel = stringResource(Res.string.tasks_chip_assignee)
    val statusOptions =
        ServerTaskBoardStatuses.map { status ->
            RaftComboboxOption(
                value = status,
                label = status.localizedLabel(),
                testTag = "${SharedTasksQueryToolbarTags.Status}-${status.toWireValue()}",
            )
        }
    val channelLeading: (@Composable (RaftComboboxOption<String>) -> Unit)? =
        if (channelIcons.isNotEmpty() || channelLoungeAgentIds.isNotEmpty()) {
            { option ->
                if (option.value in channelLoungeAgentIds) {
                    val agentId = channelLoungeAgentIds[option.value]
                    val member = agentId?.let { membersByIdentityId["agent:$it"] }
                    RaftLoungeAvatar(
                        agentId = agentId,
                        avatarWireValue = member?.avatarWireValueForRenderedAvatar(),
                        label = member?.displayName ?: option.label,
                        cacheServerId = serverId,
                        avatarSize = 18.dp,
                    )
                } else {
                    val baseIcon = channelIcons[option.value]
                    if (baseIcon == RaftLucideIconName.Hash && !serverId.isNullOrBlank()) {
                        val source = LocalChannelEntityStore.current
                        val canonicalIcon =
                            remember(source, serverId, option.value, serverPublicPageLive) {
                                derivedStateOf {
                                    val entity = source.readEntity(serverId, option.value)
                                    if (entity != null && entity.loungeAgentId == null) {
                                        entity.raftChannelKindGlyph(serverPublicPageLive).iconName
                                    } else {
                                        val pending = source.readPendingPatch(serverId, option.value)
                                        pending?.channelType?.let { type ->
                                            raftChannelKindGlyph(
                                                channelType = type,
                                                onPublicPage =
                                                    build.raft.app.components.channelOnPublicPage(
                                                        serverPublicPageLive = serverPublicPageLive,
                                                        channelKind = type,
                                                        guestVisible = pending.expectedVisitorVisibleFor(pending.name.orEmpty()) ?: false,
                                                        archived = pending.archived ?: false,
                                                    ),
                                            ).iconName
                                        }
                                    }
                                }
                            }.value
                        RaftSlotIcon(canonicalIcon ?: baseIcon, size = 16.dp)
                    } else {
                        baseIcon?.let { RaftSlotIcon(it, size = 16.dp) }
                    }
                }
            }
        } else {
            null
        }
    val identityLeading: (@Composable (RaftComboboxOption<String>) -> Unit)? =
        if (membersByIdentityId.isNotEmpty()) {
            { option -> TasksIdentityOptionLeading(option.value, viewerIdentityId, membersByIdentityId, serverId) }
        } else {
            null
        }
    val channelFilter =
        tasksTagFilterChoice(
            name = channelLabel,
            icon = RaftLucideIconName.Hash,
            options = channelOptions,
            selected = query.channelIds,
            onToggle = { onIntent(TasksQueryIntent.ToggleChannel(it)) },
            onClear = { onIntent(TasksQueryIntent.ClearChannels) },
            testTag = SharedTasksToolbarTags.Channel,
            expanded = openFilterId == "channel",
            onExpandedChange = { open ->
                if (open) {
                    statusExpanded = false
                    if (openFilterId != "channel") onFilterClick("channel")
                } else {
                    dismissParentFilter("channel")
                }
            },
            searchable = true,
            searchPlaceholder = stringResource(Res.string.tasks_search_channels),
            optionLeading = channelLeading,
        )
    val isStatusOpen = openFilterId == "status" || statusExpanded
    val statusFilter =
        tasksTagFilterChoice(
            name = statusLabel,
            icon = RaftLucideIconName.CircleDot,
            options = statusOptions,
            selected = query.statuses,
            onToggle = { onIntent(TasksQueryIntent.ToggleStatus(it)) },
            onClear = { onIntent(TasksQueryIntent.ClearStatuses) },
            testTag = SharedTasksQueryToolbarTags.Status,
            expanded = isStatusOpen,
            onExpandedChange = { open ->
                if (open) {
                    if (openFilterId != null && openFilterId != "status") dismissParentFilter(openFilterId)
                    statusExpanded = true
                } else {
                    statusExpanded = false
                    dismissParentFilter("status")
                }
            },
            searchable = false,
            optionLeading = { option -> RaftTaskStatusPixel(option.value.raftTaskStatus()) },
        )
    val creatorFilter =
        tasksTagFilterChoice(
            name = creatorLabel,
            icon = RaftLucideIconName.CircleUserRound,
            options = creatorOptions,
            selected = query.creators,
            onToggle = { onIntent(TasksQueryIntent.ToggleCreator(it)) },
            onClear = { onIntent(TasksQueryIntent.ClearCreators) },
            testTag = SharedTasksToolbarTags.Creator,
            expanded = openFilterId == "creator",
            onExpandedChange = { open ->
                if (open) {
                    statusExpanded = false
                    if (openFilterId != "creator") onFilterClick("creator")
                } else {
                    dismissParentFilter("creator")
                }
            },
            searchable = true,
            searchPlaceholder = stringResource(Res.string.tasks_search_creators),
            optionLeading = identityLeading,
        )
    val assigneeFilter =
        tasksTagFilterChoice(
            name = assigneeLabel,
            icon = RaftLucideIconName.User,
            options = assigneeOptions,
            selected = query.assignees,
            onToggle = { onIntent(TasksQueryIntent.ToggleAssignee(it)) },
            onClear = { onIntent(TasksQueryIntent.ClearAssignees) },
            testTag = SharedTasksToolbarTags.Assignee,
            expanded = openFilterId == "assignee",
            onExpandedChange = { open ->
                if (open) {
                    statusExpanded = false
                    if (openFilterId != "assignee") onFilterClick("assignee")
                } else {
                    dismissParentFilter("assignee")
                }
            },
            searchable = true,
            searchPlaceholder = stringResource(Res.string.tasks_search_assignees),
            optionLeading = identityLeading,
        )
    // Web order: Channel, Status, Creator, Assignee; the applied first.
    val filters =
        listOf(channelFilter, statusFilter, creatorFilter, assigneeFilter)
            .sortedByDescending { (_, applied) -> applied }
            .map { it.first }
    val boardLabel = stringResource(Res.string.tasks_view_board)
    val listLabel = stringResource(Res.string.tasks_view_list)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(RaftColor.SurfaceWhite)
                .testTag(SharedTasksQueryToolbarTags.Toolbar)
    ) {
        RaftFitToolbar(
            scope =
                RaftFitToolbarScope(
                    options = TasksPageScope.entries.map { RaftFitToolbarOption(key = it.storageKey, label = scopeLabels.getValue(it), count = scopeCounts[it]) },
                    selectedKey = query.scope.storageKey,
                    onSelect = { key -> TasksPageScope.fromStorageKey(key)?.let { onIntent(TasksQueryIntent.SetScope(it)) } },
                    label = stringResource(Res.string.tasks_scope_label),
                    testTag = SharedTasksQueryToolbarTags.Scope,
                ),
            search =
                RaftFitToolbarSearch(
                    value = state.searchDraft,
                    onValueChange = { onIntent(TasksQueryIntent.SetSearch(it)) },
                    label = searchLabel,
                    clearLabel = stringResource(Res.string.list_toolbar_clear_search),
                    testTag = SharedTasksQueryToolbarTags.Search,
                    open = searchOpen,
                    onOpenChange = { searchOpen = it },
                    onShownOverScopeChange = { searchOverScope = it },
                ),
            filters = filters,
            filtersEnd =
                if (query.hasToolbarFilter) {
                    RaftFitToolbarAction(
                        text = stringResource(Res.string.tasks_action_clear_all),
                        icon = { SharedTasksQueryToolbarIcon(RaftLucideIconName.X) },
                        onClick = { onIntent(TasksQueryIntent.ClearFilters) },
                        testTag = SharedTasksToolbarTags.Clear,
                    )
                } else {
                    null
                },
            display = listOf(tasksSortChoice(query.sort, onIntent)),
            view =
                RaftFitToolbarView(
                    options =
                        listOf(TasksViewMode.List, TasksViewMode.Board).map { mode ->
                            RaftFitToolbarViewOption(
                                key = mode.name.lowercase(),
                                label = if (mode == TasksViewMode.Board) boardLabel else listLabel,
                                icon = {
                                    SharedTasksQueryToolbarIcon(if (mode == TasksViewMode.Board) RaftLucideIconName.Columns3 else RaftLucideIconName.LayoutList)
                                },
                            )
                        },
                    selectedKey = selectedMode.name.lowercase(),
                    onSelect = { key -> TasksViewMode.entries.firstOrNull { it.name.lowercase() == key }?.let(onModeSelected) },
                    label = stringResource(Res.string.tasks_view_label),
                    heading = stringResource(Res.string.list_toolbar_view),
                    testTag = SharedTasksToolbarTags.View,
                ),
            moreLabel = stringResource(Res.string.list_toolbar_more),
            primary =
                onNewTask?.let { create ->
                    RaftFitToolbarPrimary(
                        text = stringResource(Res.string.tasks_action_new_task),
                        onClick = create,
                        icon = { SharedTasksQueryToolbarIcon(RaftLucideIconName.Plus) },
                        testTag = SharedTasksQueryToolbarTags.NewTask,
                    )
                },
            wrap = true,
            horizontalPadding = horizontalPadding,
            filtersTestTag = SharedTasksQueryToolbarTags.Filters,
            // While any filter list is open, the filters and Clear all hold until it closes (web slock#17594).
            filterMenuOpen = openFilterId != null || statusExpanded,
        )
    }
}

/** Web `SortPicker`: the order's name on the trigger ("Sort: Recently updated" its accessible name). */
@Composable
private fun tasksSortChoice(
    sort: ServerTaskSort,
    onIntent: (TasksQueryIntent) -> Unit,
): RaftFitToolbarChoice {
    val labels =
        mapOf(
            ServerTaskSort.Activity to stringResource(Res.string.tasks_sort_activity),
            ServerTaskSort.ActivityAsc to stringResource(Res.string.tasks_sort_activity_asc),
            ServerTaskSort.Created to stringResource(Res.string.tasks_sort_created),
        )
    val label = labels.getValue(sort)
    return RaftFitToolbarChoice(
        text = label,
        icon = { SharedTasksQueryToolbarIcon(RaftLucideIconName.ArrowDownUp) },
        options = ServerTaskSort.entries.map { RaftFitToolbarOption(key = it.wire, label = labels.getValue(it)) },
        selectedKey = sort.wire,
        onSelect = { key -> ServerTaskSort.fromWire(key)?.let { onIntent(TasksQueryIntent.SetSort(it)) } },
        heading = stringResource(Res.string.list_toolbar_sort),
        contentDescription = stringResource(Res.string.tasks_sort_trigger_label, label),
        applied = sort != ServerTaskSort.Default,
        testTag = SharedTasksQueryToolbarTags.Sort,
        key = SharedTasksQueryToolbarTags.Sort,
    )
}

/** A toolbar icon filling the box its control gives it, in the control's ink. */
@Composable
private fun SharedTasksQueryToolbarIcon(name: RaftLucideIconName) {
    RaftLucideIcon(name, Modifier.fillMaxSize(), color = raftArgbHex(LocalRaftContentColor.current))
}
