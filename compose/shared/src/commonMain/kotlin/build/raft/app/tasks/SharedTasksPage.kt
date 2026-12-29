package build.raft.app

import build.raft.app.components.enabled
import build.raft.app.components.rememberRaftRealtimePagePullToRefreshMode
import build.raft.app.components.silent
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftSlot
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.shell.AppShellLazyListPosition
import build.raft.app.shell.AppShellScrollToTopRequestFence
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.toAppShellLazyListPosition
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.app.thread.localizedLabel
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftFitToolbar
import build.raft.designsystem.components.RaftFitToolbarAction
import build.raft.designsystem.components.RaftFitToolbarChoice
import build.raft.designsystem.components.RaftFitToolbarDefaults
import build.raft.designsystem.components.RaftFitToolbarPrimary
import build.raft.designsystem.components.RaftFitToolbarView
import build.raft.designsystem.components.RaftFitToolbarViewOption
import build.raft.designsystem.components.raftComboboxPickerInPlace
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import androidx.compose.ui.platform.testTag
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftTextField
import build.raft.app.components.rememberRaftDesignSystemEditor
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import build.raft.app.components.RaftSlotIcon
import build.raft.designsystem.gesture.rememberRaftBackSwipeScroll
import androidx.compose.ui.draw.clip
import build.raft.app.components.raftCardSurface
import build.raft.app.components.RaftAnchorPlacement
import build.raft.app.components.RaftAnchoredMetaChip
import build.raft.app.designtokens.RaftUiPalette
import build.raft.app.iconName
import build.raft.app.localizedLabel
import build.raft.app.markdown.RaftTaskStatusPixel
import build.raft.app.markdown.RaftTaskStatusPixelStyle
import build.raft.app.markdown.raftTaskStatusColor
import build.raft.app.markdown.raftTaskStatusSoft
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.iconName
import build.raft.app.members.localizedLabel
import build.raft.app.markdown.raftTaskStatusOutline
import build.raft.app.markdown.raftTaskStatusPixelStyle
import build.raft.app.data.KeyValueTasksViewPreferenceRepository
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.RaftAgentLounge
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.data.loungeSlugAgent
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedFollowedTaskUnreadState
import build.raft.app.data.SharedFollowedTaskUnreadStore
import build.raft.app.data.SharedTasksRouteIntent
import build.raft.app.data.taskStatusChoices
import build.raft.app.data.openTaskAfterNumbers
import build.raft.app.data.taskAfterHoldingStart
import build.raft.app.data.taskStatusPickAsksBacklogReason
import build.raft.app.data.currentTaskSummary
import build.raft.app.data.ChannelTasksScope
import build.raft.app.data.ChannelTasksScopeCounts
import build.raft.app.data.ChannelWorkingNowChannelState
import build.raft.app.data.DefaultTaskCreateStatus
import build.raft.app.data.effectiveFor
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksPageFolds
import build.raft.app.data.TasksPresentationIntent
import build.raft.app.data.TasksPresentationState
import build.raft.app.data.TasksUiState
import build.raft.app.data.TasksUnassignedAssigneeFilterId
import build.raft.app.data.TasksVisibleContent
import build.raft.app.data.TasksViewMode
import build.raft.app.data.TasksBatchAction
import build.raft.app.data.TasksBatchOutcome
import build.raft.app.data.TasksBatchViewer
import build.raft.app.data.TasksPageScope
import build.raft.app.data.TasksQueryIntent
import build.raft.app.data.TasksQuerySection
import build.raft.app.data.TasksQuerySectionRows
import build.raft.app.data.TasksQueryState
import build.raft.app.data.tasksBatchViewer
import build.raft.app.data.headNumber
import build.raft.app.network.raftValidTraceIdOrNull
import build.raft.app.data.scopeCounts
import build.raft.app.data.sections
import build.raft.app.data.hasCompletedTasksSnapshot
import build.raft.app.data.boardColumns
import build.raft.app.data.channelTasksScopeCounts
import build.raft.app.data.inConversationSectionOrder
import build.raft.app.data.isCreatingTasksFor
import build.raft.app.data.LocalTaskChannelWriteCheck
import build.raft.app.data.needsConversationReplyCount
import build.raft.app.data.reduce
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.tasksAssigneeDisplayName
import build.raft.app.data.tasksAvailableAssigneeFilterIds
import build.raft.app.data.tasksDisplayTitle
import build.raft.app.data.tasksIdentityFilterId
import build.raft.app.data.dmPeerLabel
import build.raft.app.data.tasksSourceLabel
import build.raft.app.data.visibleContent
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.showsConversationUnread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.rotate
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftStorePullToRefreshBox
import build.raft.app.components.raftHeaderRefreshIndicatorVisible
import build.raft.app.components.rememberRaftStorePullRefreshState
import androidx.compose.ui.unit.sp
import build.raft.app.compat.pager.Pager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.RaftSelectionToolbarDefaults

private const val TasksListMaxBeyondBoundsItemCount = 4

@Composable
internal fun SharedTasksScreen(
    state: TasksUiState,
    onIntent: (SharedTasksRouteIntent) -> Unit,
    scrollToTopRequest: Int = 0,
    modifier: Modifier = Modifier,
    onOpenTask: ((TaskSummary) -> Unit)? = null,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    draftProjection: SharedThreadComposerDraftProjection = SharedThreadComposerDraftProjection.Empty,
    initialListPosition: AppShellLazyListPosition = AppShellLazyListPosition(),
    onListPositionSnapshot: (AppShellLazyListPosition) -> Unit = {},
    identityOptions: List<MemberProfile> = emptyList(),
    timeContext: RaftTimeContext? = null,
    /** The Tasks page's server query (Mine / All, search, status, sort); null: the projection's list. */
    query: SharedTasksQueryBinding? = null,
    /** Where the page keeps its folds for its server ([TasksPageFolds]); null keeps them for the page only. */
    folds: TasksPageFolds? = null,
    /** The task open beside the list on the wide layout (RaftTasksTaskColumn.kt): its card shows it. */
    openTaskId: String? = null,
    /** Whether the reader may write a channel's tasks ([LocalTaskChannelWriteCheck]); unknown: yes. */
    canWriteTaskChannel: (ChannelId?) -> Boolean = { true },
    /** Current signed-in user id for Tasks v2 bulk actions (creator delete check & "Me" assignee). */
    viewerUserId: String? = null,
    /** Current server role ("owner", "admin", "member", "guest") for Tasks v2 bulk action permissions. */
    serverRole: String? = null,
    /** Executes a Tasks v2 bulk action against the store/server; null when read-only/preview. */
    onBatchAction: (suspend (TasksBatchAction, List<TaskSummary>, TasksBatchViewer) -> TasksBatchOutcome?)? = null,
    /** Bottom safe-area padding for the floating bulk selection bar; null uses [raftBottomSafeAreaPadding]. */
    selectionBarBottomSafeArea: Dp? = null,
    /** True while the Tasks tab itself is active and visible, gating [RaftNativeTabBarCover]. */
    selectionHostActive: Boolean = true,
    /** Opens the global Tasks page "New task" dialog (web `TasksPage.onNewTask`); null hides the button. */
    onGlobalNewTask: (() -> Unit)? = null,
    /** Active server id + conversation directory for resolving DM peer names and Channels & DMs filter options (slock #17709). */
    serverId: String? = null,
    conversationDirectory: SharedConversationDirectoryState = SharedConversationDirectoryState(),
    loungesEnabled: Boolean = false,
    /** Live followed-task-unread state matching web `threadStore.followedThreads` (`#proj-mobile:#576`). */
    followedTaskUnread: SharedFollowedTaskUnreadState = SharedFollowedTaskUnreadState(),
    /** Optional live store so rows subscribe individually instead of recomposing [SharedTasksScreen] (`#proj-mobile:#638`). */
    followedTaskUnreadStore: SharedFollowedTaskUnreadStore? = null,
) {
    val followedTaskUnreadContext =
        remember(serverId, followedTaskUnread, followedTaskUnreadStore) {
            SharedFollowedTaskUnreadContext(
                serverId = serverId,
                state = followedTaskUnread,
                store = followedTaskUnreadStore,
            )
        }
    CompositionLocalProvider(
        LocalSharedTasksOpenTaskId provides openTaskId,
        LocalTaskChannelWriteCheck provides canWriteTaskChannel,
        LocalSharedFollowedTaskUnread provides followedTaskUnreadContext,
    ) {
    SharedTasksPanel(
        state = state,
        onIntent = onIntent,
        scrollToTopRequest = scrollToTopRequest,
        modifier = modifier,
        showHeader = true,
        showChannelFilter = true,
        query = query,
        onOpenTask = onOpenTask,
        bottomContentPadding = bottomContentPadding,
        draftProjection = draftProjection,
        initialListPosition = initialListPosition,
        onListPositionSnapshot = onListPositionSnapshot,
        identityOptions = identityOptions,
        timeContext = timeContext,
        folds = folds,
        serverId = serverId,
        viewerUserId = viewerUserId,
        serverRole = serverRole,
        onBatchAction = onBatchAction,
        selectionBarBottomSafeArea = selectionBarBottomSafeArea,
        selectionHostActive = selectionHostActive,
        onGlobalNewTask = onGlobalNewTask,
        conversationDirectory = conversationDirectory,
        loungesEnabled = loungesEnabled,
    )
    }
}

/**
 * The task open beside the Tasks page's list, by id (web TaskCard `current`: the cell's selected
 * fill); null everywhere else, the channel's Tasks card included.
 */
internal val LocalSharedTasksOpenTaskId = compositionLocalOf<String?> { null }

/**
 * Live followed-task-unread context for task rows/cards (web `TaskChipList.ReplyCount` reading
 * `threadStore.followedThreads`, `#proj-mobile:#576`). When loaded for the active server, overrides
 * stale board-page `conversationUnreadCount` snapshots and clears immediately on read/unfollow.
 */
internal data class SharedFollowedTaskUnreadContext(
    val serverId: String? = null,
    val state: SharedFollowedTaskUnreadState = SharedFollowedTaskUnreadState(),
    val store: SharedFollowedTaskUnreadStore? = null,
) {
    fun showsConversationUnread(task: TaskSummary, fallbackServerId: String? = null): Boolean =
        (store?.state?.value ?: state).showsConversationUnread(fallbackServerId ?: serverId, task)

    @Composable
    fun rememberShowsConversationUnread(task: TaskSummary, fallbackServerId: String? = null): Boolean {
        if (task.conversationFollowed == false) return false
        val liveStore = store ?: return showsConversationUnread(task, fallbackServerId)
        val resolvedServerId = fallbackServerId ?: serverId
        val taskId = task.id
        val conversationChannelId = task.conversationChannelId
        val fallbackUnread = task.showsConversationUnread
        return key(liveStore, resolvedServerId, taskId, conversationChannelId, fallbackUnread) {
            val unreadFlow =
                remember(liveStore, resolvedServerId, taskId, conversationChannelId, fallbackUnread) {
                    liveStore.state
                        .map { unreadState -> unreadState.showsConversationUnread(resolvedServerId, task) }
                        .distinctUntilChanged()
                }
            unreadFlow.collectAsState(
                initial = liveStore.state.value.showsConversationUnread(resolvedServerId, task)
            ).value
        }
    }
}

internal val LocalSharedFollowedTaskUnread = compositionLocalOf { SharedFollowedTaskUnreadContext() }

/**
 * The Tasks page's server query (server scope, [build.raft.app.data.SharedTasksQueryStore]): its
 * state and where its intents go. With one, the page shows what the server listed for the query
 * instead of filtering the projection on the device.
 */
internal class SharedTasksQueryBinding(
    val state: TasksQueryState,
    val onIntent: (TasksQueryIntent) -> Unit,
)

@Composable
internal fun SharedTasksPanel(
    state: TasksUiState,
    onIntent: (SharedTasksRouteIntent) -> Unit,
    scrollToTopRequest: Int = 0,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    showChannelFilter: Boolean = true,
    /** When non-null, render the New Task button and dispatch [SharedTasksRouteIntent.CreateTasks] against this channel.
     *  Server-mode (no implicit channel) leaves this null and the button is hidden. */
    createTasksChannelId: ChannelId? = null,
    onOpenTask: ((TaskSummary) -> Unit)? = null,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    draftProjection: SharedThreadComposerDraftProjection = SharedThreadComposerDraftProjection.Empty,
    initialListPosition: AppShellLazyListPosition = AppShellLazyListPosition(),
    onListPositionSnapshot: (AppShellLazyListPosition) -> Unit = {},
    /** Fixture hook (same pattern as SharedHomeSearchPanel.initialOpenFilterId): when
     *  non-null, the loaded body starts from this presentation state instead of
     *  [TasksPresentationState.Default] + the persisted view-mode preference and [folds]. The
     *  components.tasks.panel.states visual case starts in List mode with Done expanded,
     *  mirroring the React capture's "Show Done" click (task #330/#353). */
    initialPresentationOverride: TasksPresentationState? = null,
    identityOptions: List<MemberProfile> = emptyList(),
    timeContext: RaftTimeContext? = null,
    query: SharedTasksQueryBinding? = null,
    /** The Tasks page's folds on its server; null (a channel's tasks, fixtures): for the page only. */
    folds: TasksPageFolds? = null,
    /** Optional server id for resolving assignee avatars and agent presence; falls back to [folds]. */
    serverId: String? = null,
    viewerUserId: String? = null,
    serverRole: String? = null,
    onBatchAction: (suspend (TasksBatchAction, List<TaskSummary>, TasksBatchViewer) -> TasksBatchOutcome?)? = null,
    selectionBarBottomSafeArea: Dp? = null,
    selectionHostActive: Boolean = true,
    onGlobalNewTask: (() -> Unit)? = null,
    conversationDirectory: SharedConversationDirectoryState = SharedConversationDirectoryState(),
    loungesEnabled: Boolean = false,
    channelWorkingNowEnabled: Boolean = false,
    channelWorkingNowState: ChannelWorkingNowChannelState = ChannelWorkingNowChannelState(),
    onOpenWorkingTask: ((taskId: String, task: TaskSummary?) -> Unit)? = null,
    onOpenWorkingThread: ((parentMessageId: String) -> Unit)? = null,
    memberAvatarResolver: RaftMemberAvatarResolver? = null,
    agentStatusResolver: RaftAgentStatusResolver? = null,
) {
    val resolvedServerId = serverId ?: folds?.serverId
    var lastContent by remember { mutableStateOf<TasksContent?>(null) }
    val currentContent = (state.loadState as? ScreenLoadState.Content)?.data
    if (currentContent != null) {
        lastContent = currentContent
    }
    val displayState =
        if (state.refreshing && lastContent != null) {
            ScreenLoadState.Content(lastContent!!)
        } else {
            state.loadState
        }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RaftColor.SurfaceWhite)
    ) {
        if (query != null) {
            // The page's rows are the query's: the projection's own load state does not gate them.
            SharedTasksLoadedBody(
                state = state,
                content = currentContent ?: lastContent ?: TasksContent(summaryCounts = emptyMap(), tasks = emptyList()),
                showHeader = showHeader,
                showChannelFilter = showChannelFilter,
                createTasksChannelId = createTasksChannelId,
                onOpenTask = onOpenTask,
                onIntent = onIntent,
                scrollToTopRequest = scrollToTopRequest,
                bottomContentPadding = bottomContentPadding,
                draftProjection = draftProjection,
                initialListPosition = initialListPosition,
                onListPositionSnapshot = onListPositionSnapshot,
                initialPresentationOverride = initialPresentationOverride,
                identityOptions = identityOptions,
                timeContext = timeContext,
                query = query,
                folds = folds,
                serverId = resolvedServerId,
                viewerUserId = viewerUserId,
                serverRole = serverRole,
                onBatchAction = onBatchAction,
                selectionBarBottomSafeArea = selectionBarBottomSafeArea,
                selectionHostActive = selectionHostActive,
                onGlobalNewTask = onGlobalNewTask,
                conversationDirectory = conversationDirectory,
                loungesEnabled = loungesEnabled,
                channelWorkingNowEnabled = channelWorkingNowEnabled,
                channelWorkingNowState = channelWorkingNowState,
                onOpenWorkingTask = onOpenWorkingTask,
                onOpenWorkingThread = onOpenWorkingThread,
                memberAvatarResolver = memberAvatarResolver,
                agentStatusResolver = agentStatusResolver,
            )
        } else when (val loadState = displayState) {
            ScreenLoadState.Loading -> {
                if (showHeader) {
                    SharedTasksHeader(
                        refreshing =
                            sharedTasksHeaderRefreshIndicatorVisible(
                                refreshing = state.refreshing,
                                coldLoading = true,
                            )
                    )
                }
                SharedTasksStateBody(
                    title = stringResource(Res.string.common_loading),
                    detail = "",
                    loading = true
                )
            }
            is ScreenLoadState.Content ->
                SharedTasksLoadedBody(
                    state = state,
                    content = loadState.data,
                    showHeader = showHeader,
                    showChannelFilter = showChannelFilter,
                    createTasksChannelId = createTasksChannelId,
                    onOpenTask = onOpenTask,
                    onIntent = onIntent,
                    scrollToTopRequest = scrollToTopRequest,
                    bottomContentPadding = bottomContentPadding,
                    draftProjection = draftProjection,
                    initialListPosition = initialListPosition,
                    onListPositionSnapshot = onListPositionSnapshot,
                    initialPresentationOverride = initialPresentationOverride,
                    identityOptions = identityOptions,
                    timeContext = timeContext,
                    folds = folds,
                    serverId = resolvedServerId,
                    viewerUserId = viewerUserId,
                    serverRole = serverRole,
                    onBatchAction = onBatchAction,
                    selectionBarBottomSafeArea = selectionBarBottomSafeArea,
                    selectionHostActive = selectionHostActive,
                    onGlobalNewTask = onGlobalNewTask,
                    conversationDirectory = conversationDirectory,
                    loungesEnabled = loungesEnabled,
                    channelWorkingNowEnabled = channelWorkingNowEnabled,
                    channelWorkingNowState = channelWorkingNowState,
                    onOpenWorkingTask = onOpenWorkingTask,
                    onOpenWorkingThread = onOpenWorkingThread,
                    memberAvatarResolver = memberAvatarResolver,
                    agentStatusResolver = agentStatusResolver,
                )
            is ScreenLoadState.Empty -> {
                val showEmptyToolbar = sharedTasksEmptyToolbarVisible(createTasksChannelId) || (onGlobalNewTask != null && !state.standIn)
                if (showEmptyToolbar) {
                    // Reuse the loaded body instead of maintaining a second toolbar
                    // implementation: empty channel mode keeps the same live identity
                    // popovers, whole-chip hit targets, create dialog, and prune rules.
                    SharedTasksLoadedBody(
                        state = state,
                        content = TasksContent(summaryCounts = emptyMap(), tasks = emptyList()),
                        showHeader = showHeader,
                        showChannelFilter = showChannelFilter,
                        createTasksChannelId = createTasksChannelId,
                        onOpenTask = onOpenTask,
                        onIntent = onIntent,
                        scrollToTopRequest = scrollToTopRequest,
                        bottomContentPadding = bottomContentPadding,
                        draftProjection = draftProjection,
                        initialListPosition = initialListPosition,
                        onListPositionSnapshot = onListPositionSnapshot,
                        initialPresentationOverride =
                            initialPresentationOverride
                                ?: TasksPresentationState.Default.copy(selectedMode = TasksViewMode.List),
                        identityOptions = identityOptions,
                        timeContext = timeContext,
                        folds = folds,
                        serverId = resolvedServerId,
                        viewerUserId = viewerUserId,
                        serverRole = serverRole,
                        onBatchAction = onBatchAction,
                        selectionBarBottomSafeArea = selectionBarBottomSafeArea,
                        selectionHostActive = selectionHostActive,
                        onGlobalNewTask = onGlobalNewTask,
                        conversationDirectory = conversationDirectory,
                        loungesEnabled = loungesEnabled,
                        channelWorkingNowEnabled = channelWorkingNowEnabled,
                        channelWorkingNowState = channelWorkingNowState,
                        onOpenWorkingTask = onOpenWorkingTask,
                        onOpenWorkingThread = onOpenWorkingThread,
                        memberAvatarResolver = memberAvatarResolver,
                        agentStatusResolver = agentStatusResolver,
                    )
                } else {
                    if (showHeader) {
                        SharedTasksHeader(
                            refreshing =
                                sharedTasksHeaderRefreshIndicatorVisible(
                                    refreshing = state.refreshing,
                                    hasDisplayedContent = true,
                                )
                        )
                    }
                    val emptyCopy =
                        localizedSharedTasksEmptyStateCopy(
                            hasAnyFilter = state.selectedFilter != null,
                            isChannelMode = false
                        )
                    SharedTasksStateBody(
                        title = emptyCopy.title,
                        detail = emptyCopy.description,
                        iconName = RaftLucideIconName.ListTodo
                    )
                }
            }
            is ScreenLoadState.Error -> {
                if (showHeader) {
                    SharedTasksHeader(
                        refreshing = sharedTasksHeaderRefreshIndicatorVisible(refreshing = state.refreshing)
                    )
                }
                SharedTasksStateBody(
                    title = stringResource(Res.string.tasks_error_load),
                    detail = null,
                    actionLabel = stringResource(Res.string.tasks_error_retry),
                    onAction = { onIntent(SharedTasksRouteIntent.Refresh) },
                    traceId = loadState.error.traceId,
                )
            }
            is ScreenLoadState.NoPermission -> {
                if (showHeader) {
                    SharedTasksHeader(
                        refreshing =
                            sharedTasksHeaderRefreshIndicatorVisible(
                                refreshing = state.refreshing,
                                hasDisplayedContent = true,
                            )
                    )
                }
                SharedTasksStateBody(
                    title = stringResource(Res.string.tasks_unavailable),
                    detail = loadState.blocker.localizedUserFacingMessage(),
                    traceId = loadState.blocker.traceId,
                )
            }
        }
    }
}

/**
 * Whether the Tasks top-bar refresh spinner shows: silent once cached or settled tasks are already
 * rendered on screen, and suppressed during a cold load so it never duplicates the centered loading
 * state. During a user pull the pull indicator owns the chrome alone (artin task #22).
 */
internal fun sharedTasksHeaderRefreshIndicatorVisible(
    refreshing: Boolean,
    pullRefreshing: Boolean = false,
    hasDisplayedContent: Boolean = false,
    coldLoading: Boolean = false,
): Boolean =
    !hasDisplayedContent &&
        !coldLoading &&
        raftHeaderRefreshIndicatorVisible(refreshing = refreshing, pullRefreshing = pullRefreshing)

@Composable
private fun SharedTasksHeader(
    subtitle: String? = null,
    refreshing: Boolean = false,
    startPadding: Dp = RaftMainTabHeaderStartPadding,
    countSubtitle: Boolean = false,
) {
    RaftMainTabPageHeader(
        title = stringResource(Res.string.tasks_title),
        subtitle = subtitle ?: stringResource(Res.string.tasks_header_channel_tasks),
        refreshing = refreshing,
        contentStartPadding = startPadding,
        inlineSubtitleStyle = if (countSubtitle) RaftTheme.typography.monoMeta else RaftType.Caption,
    )
}

@Composable
private fun localizedTasksHeaderSubtitle(totalTasks: Int, visibleTasks: Int = totalTasks): String {
    val safeTotal = totalTasks.coerceAtLeast(0)
    val safeVisible = visibleTasks.coerceIn(0, safeTotal)
    return if (safeVisible != safeTotal) {
        stringResource(Res.string.tasks_header_channel_tasks_filtered, safeVisible, safeTotal)
    } else {
        stringResource(Res.string.tasks_header_channel_tasks_count, safeTotal)
    }
}

internal fun tasksHeaderSubtitle(totalTasks: Int, visibleTasks: Int = totalTasks): String {
    val safeTotal = totalTasks.coerceAtLeast(0)
    val safeVisible = visibleTasks.coerceIn(0, safeTotal)
    return if (safeVisible != safeTotal) {
        "$safeVisible of $safeTotal channel tasks"
    } else {
        "$safeTotal channel tasks"
    }
}

internal data class SharedTasksEmptyStateCopy(
    val title: String,
    val description: String? = null
)

@Composable
private fun localizedSharedTasksEmptyStateCopy(
    hasAnyFilter: Boolean,
    isChannelMode: Boolean
): SharedTasksEmptyStateCopy =
    when {
        hasAnyFilter ->
            SharedTasksEmptyStateCopy(
                title = stringResource(Res.string.tasks_empty_filtered),
                description = stringResource(Res.string.tasks_empty_filtered_detail)
            )
        isChannelMode ->
            SharedTasksEmptyStateCopy(
                title = stringResource(Res.string.tasks_empty),
                description = stringResource(Res.string.tasks_create_hint)
            )
        else -> SharedTasksEmptyStateCopy(title = stringResource(Res.string.tasks_empty))
    }

internal fun sharedTasksEmptyToolbarVisible(createTasksChannelId: ChannelId?): Boolean =
    createTasksChannelId != null

/**
 * A task's status, Backlog-reason and assignee menus open: the task is not read-only (historical
 * joint), not the offline stand-in, and the reader may write its channel ([canWriteTaskChannel],
 * web canWriteTasksInChannel).
 */
internal fun TaskSummary.opensTaskMutationMenus(standIn: Boolean, canWriteTaskChannel: (ChannelId?) -> Boolean): Boolean =
    readOnlyReason == null && !standIn && canWriteTaskChannel(channelId)

private fun TasksVisibleContent.hasAnyPresentationFilter(): Boolean =
    selectedChannelNames.isNotEmpty() ||
        selectedCreatorIds.isNotEmpty() ||
        selectedAssigneeIds.isNotEmpty()

@Composable
private fun SharedTasksLoadedBody(
    state: TasksUiState,
    content: TasksContent,
    showHeader: Boolean,
    showChannelFilter: Boolean,
    createTasksChannelId: ChannelId?,
    onOpenTask: ((TaskSummary) -> Unit)?,
    onIntent: (SharedTasksRouteIntent) -> Unit,
    scrollToTopRequest: Int,
    bottomContentPadding: Dp,
    draftProjection: SharedThreadComposerDraftProjection,
    initialListPosition: AppShellLazyListPosition,
    onListPositionSnapshot: (AppShellLazyListPosition) -> Unit,
    initialPresentationOverride: TasksPresentationState?,
    identityOptions: List<MemberProfile>,
    timeContext: RaftTimeContext?,
    query: SharedTasksQueryBinding? = null,
    folds: TasksPageFolds? = null,
    serverId: String? = null,
    viewerUserId: String? = null,
    serverRole: String? = null,
    onBatchAction: (suspend (TasksBatchAction, List<TaskSummary>, TasksBatchViewer) -> TasksBatchOutcome?)? = null,
    selectionBarBottomSafeArea: Dp? = null,
    selectionHostActive: Boolean = true,
    onGlobalNewTask: (() -> Unit)? = null,
    conversationDirectory: SharedConversationDirectoryState = SharedConversationDirectoryState(),
    loungesEnabled: Boolean = false,
    channelWorkingNowEnabled: Boolean = false,
    channelWorkingNowState: ChannelWorkingNowChannelState = ChannelWorkingNowChannelState(),
    onOpenWorkingTask: ((taskId: String, task: TaskSummary?) -> Unit)? = null,
    onOpenWorkingThread: ((parentMessageId: String) -> Unit)? = null,
    memberAvatarResolver: RaftMemberAvatarResolver? = null,
    agentStatusResolver: RaftAgentStatusResolver? = null,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        SharedTasksLoadedBodyContent(
            state = state,
            content = content,
            showHeader = showHeader,
            showChannelFilter = showChannelFilter,
            createTasksChannelId = createTasksChannelId,
            onOpenTask = onOpenTask,
            onIntent = onIntent,
            scrollToTopRequest = scrollToTopRequest,
            availableWidth = maxWidth,
            defaultViewMode = defaultTasksViewMode(maxWidth),
            bottomContentPadding = bottomContentPadding,
            draftProjection = draftProjection,
            initialListPosition = initialListPosition,
            onListPositionSnapshot = onListPositionSnapshot,
            initialPresentationOverride = initialPresentationOverride,
            identityOptions = identityOptions,
            timeContext = timeContext,
            query = query,
            folds = folds,
            serverId = serverId,
            viewerUserId = viewerUserId,
            serverRole = serverRole,
            onBatchAction = onBatchAction,
            selectionBarBottomSafeArea = selectionBarBottomSafeArea,
            selectionHostActive = selectionHostActive,
            onGlobalNewTask = onGlobalNewTask,
            conversationDirectory = conversationDirectory,
            loungesEnabled = loungesEnabled,
            channelWorkingNowEnabled = channelWorkingNowEnabled,
            channelWorkingNowState = channelWorkingNowState,
            onOpenWorkingTask = onOpenWorkingTask,
            onOpenWorkingThread = onOpenWorkingThread,
            memberAvatarResolver = memberAvatarResolver,
            agentStatusResolver = agentStatusResolver,
        )
    }
}

/**
 * Seed value for a filter-search caller-local editor at a session open, or null to
 * leave the editor untouched. The filter search inputs are the sole owners of their
 * [TextFieldValue] within a session; this is invoked only from a LaunchedEffect
 * keyed on the `openFilterId` session token, so a filter is reseeded from its
 * durable String only when its popover becomes the open session (SetOpenFilter
 * clears the non-active boxes). Returning null for every non-active filter is what
 * stops a stale or echoed durable String from re-injecting into a live editor and
 * clobbering its selection/composition. The seed always places the caret at the end
 * of the durable text; within the session the local editor owns the selection.
 */
internal fun raftFilterSearchSessionSeed(
    openFilterId: String?,
    thisFilterId: String,
    durableSearch: String
): TextFieldValue? =
    if (openFilterId == thisFilterId) {
        TextFieldValue(durableSearch, selection = TextRange(durableSearch.length))
    } else {
        null
    }

@Composable
private fun SharedTasksLoadedBodyContent(
    state: TasksUiState,
    content: TasksContent,
    showHeader: Boolean,
    showChannelFilter: Boolean,
    createTasksChannelId: ChannelId?,
    onOpenTask: ((TaskSummary) -> Unit)?,
    onIntent: (SharedTasksRouteIntent) -> Unit,
    scrollToTopRequest: Int,
    availableWidth: Dp,
    defaultViewMode: TasksViewMode,
    bottomContentPadding: Dp,
    draftProjection: SharedThreadComposerDraftProjection,
    initialListPosition: AppShellLazyListPosition,
    onListPositionSnapshot: (AppShellLazyListPosition) -> Unit,
    initialPresentationOverride: TasksPresentationState?,
    identityOptions: List<MemberProfile>,
    timeContext: RaftTimeContext?,
    query: SharedTasksQueryBinding?,
    folds: TasksPageFolds?,
    serverId: String?,
    viewerUserId: String?,
    serverRole: String?,
    onBatchAction: (suspend (TasksBatchAction, List<TaskSummary>, TasksBatchViewer) -> TasksBatchOutcome?)?,
    selectionBarBottomSafeArea: Dp?,
    selectionHostActive: Boolean,
    onGlobalNewTask: (() -> Unit)?,
    conversationDirectory: SharedConversationDirectoryState,
    loungesEnabled: Boolean,
    channelWorkingNowEnabled: Boolean = false,
    channelWorkingNowState: ChannelWorkingNowChannelState = ChannelWorkingNowChannelState(),
    onOpenWorkingTask: ((taskId: String, task: TaskSummary?) -> Unit)? = null,
    onOpenWorkingThread: ((parentMessageId: String) -> Unit)? = null,
    memberAvatarResolver: RaftMemberAvatarResolver? = null,
    agentStatusResolver: RaftAgentStatusResolver? = null,
) {
    val narrowContainer = availableWidth < SharedTasksCompactNarrowBreakpoint
    val surfaceInset = sharedTasksSurfaceInset(availableWidth)
    val pager = LocalActivity.current.getPager() as Pager
    val viewModeRepository =
        remember(pager) {
            KeyValueTasksViewPreferenceRepository(raftSharedPreferenceStore())
        }
    val initialPresentationState =
        remember(viewModeRepository, defaultViewMode, folds) {
            initialPresentationOverride
                ?: TasksPresentationState.Default.copy(
                    selectedMode = viewModeRepository.getTasksViewModeSync(defaultViewMode),
                    // The folds kept for the page's server come back (web tasksPageStore, slock eb63aec86e).
                    collapsedStatuses = folds?.collapsedStatuses() ?: TasksPresentationState.Default.collapsedStatuses
                )
        }
    // Another server's folds (its own route) start the page from them.
    var presentationState by remember(viewModeRepository, folds) { mutableStateOf(initialPresentationState) }
    // Web canWriteTasksInChannel (slock #15155): task writes only where the reader may write the channel.
    val canWriteTaskChannel = LocalTaskChannelWriteCheck.current
    val useServerQuery = query != null
    val channelMode = !showChannelFilter
    val effectiveChannelScope = presentationState.channelScope.effectiveFor(workingEnabled = channelWorkingNowEnabled)
    val effectivePresentationState =
        if (effectiveChannelScope == presentationState.channelScope) {
            presentationState
        } else {
            presentationState.copy(channelScope = effectiveChannelScope)
        }
    val resolvedViewerUserId = viewerUserId ?: query?.state?.viewerId
    val resolvedViewerIdentityId = resolvedViewerUserId?.trim()?.takeIf { it.isNotBlank() }?.let { "user:$it" }
    val sharedIdentityOptions =
        remember(identityOptions) {
            identityOptions
                .distinctBy { it.tasksIdentityFilterId() }
                .sortedWith(compareBy({ it.displayName.lowercase() }, { it.tasksIdentityFilterId() }))
        }
    val sortedContent =
        remember(content, useServerQuery) {
            // Server-query mode renders server-sorted lanes directly; skip O(N log N) client sort on large servers.
            if (useServerQuery) content else content.copy(tasks = content.tasks.sortedByTaskDisplayOrder())
        }
    val channelScopeCounts =
        remember(sortedContent.tasks, resolvedViewerUserId, channelMode) {
            if (channelMode) sortedContent.tasks.channelTasksScopeCounts(resolvedViewerUserId) else null
        }
    val visibleContent =
        remember(sortedContent, state.selectedFilter, effectivePresentationState, sharedIdentityOptions, showChannelFilter, useServerQuery, resolvedViewerUserId) {
            if (useServerQuery) {
                TasksVisibleContent(
                    channelOptions = emptyList(),
                    selectedChannelNames = emptySet(),
                    creatorOptions = sharedIdentityOptions,
                    selectedCreatorIds = emptySet(),
                    assigneeOptions = sharedIdentityOptions,
                    selectedAssigneeIds = emptySet(),
                    channelScopedContent = sortedContent,
                    filteredContent = sortedContent,
                    filteredTasks = emptyList(),
                )
            } else {
                sortedContent.visibleContent(
                    selectedFilter = state.selectedFilter,
                    presentationState = effectivePresentationState,
                    showChannelFilter = showChannelFilter,
                    identityOptions = sharedIdentityOptions,
                    viewerUserId = resolvedViewerUserId,
                )
            }
        }
    val availableChannelIds = remember(visibleContent.channelOptions) {
        visibleContent.channelOptions.toSet()
    }
    val availableCreatorIds = remember(visibleContent.creatorOptions, resolvedViewerIdentityId) {
        buildSet {
            resolvedViewerIdentityId?.let(::add)
            visibleContent.creatorOptions.forEach { add(it.tasksIdentityFilterId()) }
        }
    }
    val availableAssigneeIds = remember(visibleContent.assigneeOptions, resolvedViewerIdentityId, channelMode) {
        buildSet {
            if (!channelMode) resolvedViewerIdentityId?.let(::add)
            addAll(tasksAvailableAssigneeFilterIds(visibleContent.assigneeOptions))
            if (channelMode && resolvedViewerIdentityId != null) remove(resolvedViewerIdentityId)
        }
    }
    // Preserve selected channel filter across channel renames, then drop stale chip selections
    // when the underlying option pool changes (e.g. a server refresh removed a channel).
    var previousChannelNameById by remember(serverId) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(content.tasks, availableChannelIds) {
        val currentChannelNameById =
            buildMap {
                content.tasks.forEach { task ->
                    val cid = task.channelId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
                    val cname = task.channelName?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
                    put(cid, cname)
                }
            }
        var next = presentationState
        previousChannelNameById.forEach { (cid, oldName) ->
            val newName = currentChannelNameById[cid]
            if (newName != null && newName != oldName) {
                next = next.reduce(TasksPresentationIntent.RenameChannel(oldName = oldName, newName = newName))
            }
        }
        next = next.reduce(TasksPresentationIntent.PruneUnavailableChannels(availableChannelIds))
        previousChannelNameById = currentChannelNameById
        if (next != presentationState) presentationState = next
    }
    LaunchedEffect(availableCreatorIds) {
        val next =
            presentationState.reduce(
                TasksPresentationIntent.PruneUnavailableCreators(availableCreatorIds)
            )
        if (next != presentationState) presentationState = next
    }
    LaunchedEffect(availableAssigneeIds) {
        val next =
            presentationState.reduce(
                TasksPresentationIntent.PruneUnavailableAssignees(availableAssigneeIds)
            )
        if (next != presentationState) presentationState = next
    }

    // boardColumns covers every TaskStatus so the user can see empty columns
    // (you can't drop a task into a column that doesn't exist), except In Review
    // (retired by task v2): only while a pre-v2 task is still in it. renderLimit = 0 means
    // "include all tasks per column" — pagination would be a separate feature.
    val boardColumns = remember(visibleContent.filteredContent, useServerQuery) {
        if (useServerQuery) emptyList() else visibleContent.filteredContent.boardColumns(renderLimit = 0)
    }
    // For list mode we hide totally-empty status groups; otherwise the screen looks
    // like a wall of "No X tasks" headers.
    // Beside a conversation (no page header) Backlog waits after the active groups.
    val listColumns =
        remember(boardColumns, showHeader, useServerQuery) {
            if (useServerQuery) {
                emptyList()
            } else {
                boardColumns.filter { it.totalCount > 0 }.let { columns -> if (showHeader) columns else columns.inConversationSectionOrder() }
            }
        }
    val collapsedStatuses = presentationState.collapsedStatuses
    // A column or section folded or opened by hand stays so on the page's server (web
    // tasksPageStore `setCollapsed`, slock eb63aec86e).
    val toggleCollapsed: (TaskStatus) -> Unit = { status ->
        val next = presentationState.reduce(TasksPresentationIntent.ToggleStatusCollapsed(status))
        presentationState = next
        folds?.setCollapsed(status, status in next.collapsedStatuses)
    }

    // The status chip provides a root-space BottomEnd anchor. Keep that exact trigger
    // coordinate after a LazyColumn scroll; reconstructing it from item layout offsets
    // moves the menu away from the chip and can leave the menu under the touch barrier.
    var statusMenuTask by remember { mutableStateOf<TaskSummary?>(null) }
    // A move into Backlog picked from the status menu: its reason is asked first (web TaskBacklogReasonPopover).
    var backlogReasonTask by remember { mutableStateOf<TaskSummary?>(null) }
    // Assigning to another member asks an optional handoff reason (web TaskHandoffReasonPanel).
    var handoffReasonTarget by remember { mutableStateOf<Pair<TaskSummary, MemberProfile>?>(null) }
    var statusMenuAnchor by remember { mutableStateOf<RaftPopoverAnchor?>(null) }
    var assigneeMenuTask by remember { mutableStateOf<TaskSummary?>(null) }
    var assigneeMenuAnchor by remember { mutableStateOf<RaftPopoverAnchor?>(null) }
    var assigneeMenuSearch by remember { mutableStateOf("") }
    val listModeListState =
        rememberLazyListState(
            initialFirstVisibleItemIndex = initialListPosition.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = initialListPosition.firstVisibleItemScrollOffset
        )
    val listScrollToTopRequestFence = remember { AppShellScrollToTopRequestFence(scrollToTopRequest) }
    LaunchedEffect(scrollToTopRequest) {
        if (
            listScrollToTopRequestFence.consume(scrollToTopRequest) &&
                presentationState.selectedMode == TasksViewMode.List
        ) {
            listModeListState.animateScrollToTopExpressive()
        }
    }
    val latestOnListPositionSnapshot by rememberUpdatedState(onListPositionSnapshot)
    DisposableEffect(listModeListState) {
        onDispose { latestOnListPositionSnapshot(listModeListState.toAppShellLazyListPosition()) }
    }

    // Pagination sentinel (task #345): when the list-mode viewport scrolls near
    // the end and another page is available, ask the host for it. Keyed on the
    // list state and the current page's total/loading flags so it re-arms after
    // each page lands; `shouldRequestNextTasksPage` is pure and unit-tested.
    LaunchedEffect(listModeListState, listColumns, state.hasMore, state.loadingMore, query != null) {
        // The page's query pages its own lanes (below).
        if (query != null) return@LaunchedEffect
        val totalItems = listColumns.sumOf { if (it.status in collapsedStatuses) 0 else it.tasks.size }
        snapshotFlow { listModeListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisibleIndex ->
                if (
                    shouldRequestNextTasksPage(
                        totalItems = totalItems,
                        lastVisibleIndex = lastVisibleIndex,
                        hasMore = state.hasMore,
                        loadingMore = state.loadingMore
                    )
                ) {
                    onIntent(SharedTasksRouteIntent.LoadMore)
                }
            }
    }

    // The page's query (server scope): what the server listed, by section, and the board's per-status columns.
    val queryState = query?.state
    val querySections = remember(queryState) { queryState?.sections().orEmpty() }
    val queryBoardColumns = remember(queryState) { queryState?.boardColumns().orEmpty() }
    val queryHasMore =
        if (presentationState.selectedMode == TasksViewMode.Board) {
            queryBoardColumns.any { it.hasMore }
        } else {
            querySections.any { it.hasMore }
        }
    val queryLoading =
        if (presentationState.selectedMode == TasksViewMode.Board) {
            queryBoardColumns.any { it.loading }
        } else {
            querySections.any { it.loading }
        }
    val queryListItemCount = querySections.sumOf { it.rows.size + 1 }
    // Paging the query's list lanes as the list nears its end (board columns page independently via onReachedEnd).
    LaunchedEffect(listModeListState, queryListItemCount, queryHasMore, queryLoading, presentationState.selectedMode) {
        if (presentationState.selectedMode != TasksViewMode.List) return@LaunchedEffect
        val onQueryIntent = query?.onIntent ?: return@LaunchedEffect
        snapshotFlow { listModeListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisibleIndex ->
                if (shouldRequestNextTasksPage(totalItems = queryListItemCount, lastVisibleIndex = lastVisibleIndex, hasMore = queryHasMore, loadingMore = queryLoading)) {
                    onQueryIntent(TasksQueryIntent.LoadMore)
                }
            }
    }
    // DM peer lookup by DM channel id (web `useDmPeerNameLookup`, slock #17709): prefers the
    // peer's handle from the server roster, falling back to the local DM directory title.
    val dmPeerNamesByChannelId =
        remember(conversationDirectory, serverId, identityOptions) {
            tasksDmPeerNamesByChannelId(
                directory = conversationDirectory,
                serverId = serverId,
                members = identityOptions,
            )
        }
    val dmPeerNameOf: (ChannelId?) -> String? =
        remember(dmPeerNamesByChannelId) {
            { channelId -> channelId?.let { dmPeerNamesByChannelId[it] } }
        }
    // The channel filter's choices on the page (web `ChannelFilterChip`, slock #17709 / #17823 / #18141):
    // channels first (`#name`) under "Channels", then the viewer's own DMs (`@peer`) under
    // "Direct messages", then Lounges (from loaded tasks / active selection) under "Lounges".
    val channelsGroupLabel = stringResource(Res.string.tasks_filter_channel_group_channels)
    val dmsGroupLabel = stringResource(Res.string.tasks_filter_channel_group_dms)
    val loungesGroupLabel = stringResource(Res.string.tasks_filter_channel_group_lounges)
    val knownLoungesByServer by RaftAgentLounges.lounges.collectAsState()
    val knownLounges =
        remember(knownLoungesByServer, serverId) {
            serverId?.let { knownLoungesByServer[it]?.values?.toList() }.orEmpty()
        }
    val queryChannelOptions =
        remember(
            conversationDirectory,
            serverId,
            identityOptions,
            dmPeerNamesByChannelId,
            content.tasks,
            queryState?.tasks,
            queryState?.query?.channelIds,
            channelsGroupLabel,
            dmsGroupLabel,
            loungesGroupLabel,
            loungesEnabled,
            knownLounges,
        ) {
            tasksQueryChannelFilterOptions(
                directory = conversationDirectory,
                serverId = serverId,
                members = identityOptions,
                dmPeerNamesByChannelId = dmPeerNamesByChannelId,
                tasks = content.tasks.asSequence() + queryState?.tasks?.values.orEmpty().asSequence(),
                channelsGroupLabel = channelsGroupLabel,
                dmsGroupLabel = dmsGroupLabel,
                selectedChannelIds = queryState?.query?.channelIds.orEmpty(),
                loungesEnabled = loungesEnabled,
                knownLounges = knownLounges,
                loungesGroupLabel = loungesGroupLabel,
            )
        }

    // Tasks v2 bulk selection (web `useTaskSelection` / `TasksSelectionBar`, slock #13852).
    val shownSelectableTasks =
        remember(showHeader, query != null, querySections, queryBoardColumns, presentationState.selectedMode, visibleContent.filteredTasks) {
            if (!showHeader) {
                emptyList()
            } else if (query != null) {
                val rows =
                    if (presentationState.selectedMode == TasksViewMode.Board) {
                        queryBoardColumns.flatMap { it.rows }
                    } else {
                        querySections.flatMap { it.rows }
                    }
                rows.distinctBy { it.id.value }.filterNot { it.isLegacy }
            } else {
                visibleContent.filteredTasks.distinctBy { it.id.value }.filterNot { it.isLegacy }
            }
        }
    val shownSelectableIds =
        remember(shownSelectableTasks) {
            shownSelectableTasks.mapTo(LinkedHashSet()) { it.id.value }
        }
    val selectedTasks =
        remember(shownSelectableTasks, state.selectedTaskIds) {
            if (state.selectedTaskIds.isEmpty()) {
                emptyList()
            } else {
                shownSelectableTasks.filter { it.id.value in state.selectedTaskIds }
            }
        }
    val selecting = showHeader && selectedTasks.isNotEmpty()
    val hasMoreUnloaded = if (query != null) queryHasMore else state.hasMore
    val batchViewer =
        remember(viewerUserId, queryState?.viewerId, serverRole, canWriteTaskChannel) {
            tasksBatchViewer(
                userId = viewerUserId ?: queryState?.viewerId,
                serverRole = serverRole,
                canWriteChannel = canWriteTaskChannel,
            )
        }
    val toggleTaskSelection: (TaskSummary) -> Unit = { task ->
        if (!task.isLegacy && !state.batchActionInFlight) {
            onIntent(SharedTasksRouteIntent.ToggleTaskSelection(task.id.value))
        }
    }
    // Changing tab, view, sort, filters, search, or server clears active selection (web `TasksPage.tsx`).
    val selectionScopeKey =
        remember(
            queryState?.query,
            presentationState.selectedMode,
            state.selectedFilter,
            presentationState.selectedChannelNames,
            presentationState.selectedCreatorIds,
            presentationState.selectedAssigneeIds,
            presentationState.channelScope,
            serverId,
        ) {
            listOf(
                queryState?.query,
                presentationState.selectedMode,
                state.selectedFilter,
                presentationState.selectedChannelNames,
                presentationState.selectedCreatorIds,
                presentationState.selectedAssigneeIds,
                presentationState.channelScope,
                serverId,
            )
        }
    var lastSelectionScopeKey by remember { mutableStateOf(selectionScopeKey) }
    LaunchedEffect(selectionScopeKey) {
        if (lastSelectionScopeKey != selectionScopeKey) {
            lastSelectionScopeKey = selectionScopeKey
            if (state.selectedTaskIds.isNotEmpty()) {
                onIntent(SharedTasksRouteIntent.ClearTaskSelection)
            }
        }
    }
    LaunchedEffect(selecting) {
        if (selecting) {
            statusMenuTask = null
            assigneeMenuTask = null
            assigneeMenuSearch = ""
            backlogReasonTask = null
            handoffReasonTarget = null
        }
    }
    val resolvedSelectionBottomSafeArea = selectionBarBottomSafeArea ?: raftBottomSafeAreaPadding()
    val batchScope = rememberCoroutineScope()
    val effectiveBottomContentPadding =
        if (selecting) {
            bottomContentPadding + RaftSelectionToolbarDefaults.Height + RaftSelectionToolbarDefaults.BottomOffset + RaftAppSpacing.Md
        } else {
            bottomContentPadding
        }

    var createDialogOpen by remember { mutableStateOf(false) }
    var createSubmitted by remember { mutableStateOf(false) }
    var createFailureVisible by remember { mutableStateOf(false) }
    var createBaselineAttempt by remember { mutableStateOf(state.createAttempt) }
    val createLoading =
        createSubmitted || createTasksChannelId?.let { state.isCreatingTasksFor(it) } == true
    LaunchedEffect(
        createDialogOpen,
        createSubmitted,
        createBaselineAttempt,
        state.createTerminalAttempt,
        state.createErrorCode
    ) {
        val terminalAttempt = state.createTerminalAttempt ?: return@LaunchedEffect
        if (!createDialogOpen || !createSubmitted || terminalAttempt <= createBaselineAttempt) {
            return@LaunchedEffect
        }
        if (state.createErrorCode == null) {
            createDialogOpen = false
            createFailureVisible = false
        } else {
            createFailureVisible = true
        }
        createSubmitted = false
    }
    val dmDisplayNamesByChannelId =
        remember(conversationDirectory, serverId, identityOptions) {
            tasksDmDisplayNamesByChannelId(
                directory = conversationDirectory,
                serverId = serverId,
                members = identityOptions,
            )
        }
    val channelFilterOptions =
        remember(
            useServerQuery,
            visibleContent.channelOptions,
            content.tasks,
            dmPeerNamesByChannelId,
            conversationDirectory,
            serverId,
            identityOptions,
            channelsGroupLabel,
            dmsGroupLabel,
            loungesGroupLabel,
            loungesEnabled,
            knownLounges,
        ) {
            if (useServerQuery) {
                return@remember emptyList<RaftFilterOption>()
            }
            val dmTaskByChannelName = LinkedHashMap<String, TaskSummary>()
            val taskByChannelName = LinkedHashMap<String, TaskSummary>()
            for (task in content.tasks) {
                val chName = task.channelName
                if (!chName.isNullOrBlank()) {
                    taskByChannelName[chName] = task
                    if (parseConversationKindOrNull(task.channelType) == ConversationKind.DirectMessage) {
                        dmTaskByChannelName[chName] = task
                    }
                }
            }
            val knownLoungeByChannelId = knownLounges.associateBy { it.channelId.value }
            val membersById = identityOptions.associateBy { it.id.value }
            val agentIdentityOptions = identityOptions.filter { it.kind == MemberKind.Agent }
            val channels = mutableListOf<RaftFilterOption>()
            val dms = mutableListOf<RaftFilterOption>()
            val rawLounges = mutableListOf<Triple<String, String?, String>>()
            visibleContent.channelOptions.forEach { name ->
                val dmTask = dmTaskByChannelName[name]
                if (dmTask != null) {
                    val peer =
                        dmTask.channelId?.let { dmPeerNamesByChannelId[it] }
                            ?: name.trim().removePrefix("@").removePrefix("#").takeIf { it.isNotBlank() }
                            ?: dmTask.channelId?.value
                            ?: name
                    val projection =
                        dmTask.channelId?.value
                            ?.let { conversationDirectory.resolve(it) }
                            ?.takeIf { serverId == null || it.serverId == serverId }
                    val peerKind = projection?.peerIdentity?.kind
                    dms +=
                        RaftFilterOption(
                            id = name,
                            label = dmPeerLabel(peer),
                            icon = if (peerKind == MemberKind.Agent) RaftLucideIconName.Bot else RaftLucideIconName.CircleUserRound,
                            group = dmsGroupLabel,
                        )
                } else {
                    val sampleTask = taskByChannelName[name]
                    val channelId = sampleTask?.channelId?.value
                    val projection =
                        channelId?.let { conversationDirectory.resolve(it) }?.takeIf { serverId == null || it.serverId == serverId }
                    val heldLounge = channelId?.let { knownLoungeByChannelId[it] }
                    val slugMatch = loungeSlugAgent(name, agentIdentityOptions)
                    val loungeAgentId =
                        heldLounge?.agentId?.takeIf { it.isNotBlank() }
                            ?: projection?.loungeAgentId?.takeIf { it.isNotBlank() }
                            ?: slugMatch?.agentId
                    if (heldLounge != null || !projection?.loungeAgentId.isNullOrBlank() || slugMatch != null) {
                        if (loungesEnabled) {
                            val displayName =
                                loungeAgentId?.let { membersById[it]?.displayName?.trim()?.takeIf(String::isNotEmpty) }
                                    ?: heldLounge?.displayAgentName
                                    ?: slugMatch?.slugName
                            rawLounges += Triple(name, loungeAgentId, agentLoungeTitleNow(displayName))
                        }
                    } else {
                        channels += RaftFilterOption(id = name, label = name, icon = RaftLucideIconName.Hash, group = channelsGroupLabel)
                    }
                }
            }
            val loungeLabelCounts = rawLounges.groupingBy { it.third }.eachCount()
            val lounges =
                rawLounges
                    .map { (optionId, agentId, baseLabel) ->
                        val shortId = taskByChannelName[optionId]?.channelId?.value?.take(4) ?: optionId.take(4)
                        val label =
                            if ((loungeLabelCounts[baseLabel] ?: 0) > 1) {
                                tasksFilterLoungeTwinNow(baseLabel, shortId)
                            } else {
                                baseLabel
                            }
                        RaftFilterOption(
                            id = optionId,
                            label = label,
                            group = loungesGroupLabel,
                            isLounge = true,
                            loungeAgentId = agentId,
                        )
                    }
                    .sortedWith(compareBy<RaftFilterOption> { it.label.lowercase() }.thenBy { it.id })
            channels + dms + lounges
        }
    val activeChannelFilterOptions = if (query != null) queryChannelOptions else channelFilterOptions
    val channelComboboxOptions =
        remember(activeChannelFilterOptions, dmDisplayNamesByChannelId) {
            tasksChannelComboboxOptions(activeChannelFilterOptions, dmDisplayNamesByChannelId)
        }
    val channelIconsById =
        remember(activeChannelFilterOptions) {
            activeChannelFilterOptions.mapNotNull { option -> option.icon?.let { option.id to it } }.toMap()
        }
    val channelLoungeAgentIdsById =
        remember(activeChannelFilterOptions) {
            activeChannelFilterOptions.filter { it.isLounge }.associate { it.id to it.loungeAgentId }
        }
    val createdByMeLabel = stringResource(Res.string.tasks_filter_created_by_me)
    val assignedToMeLabel = stringResource(Res.string.tasks_filter_assigned_to_me)
    val unassignedAssigneeLabel = stringResource(Res.string.tasks_assignee_unassigned)
    val creatorComboboxOptions =
        remember(visibleContent.creatorOptions, resolvedViewerUserId, createdByMeLabel, query != null) {
            tasksIdentityComboboxOptions(
                members = visibleContent.creatorOptions,
                viewerUserId = resolvedViewerUserId,
                selfLabel = createdByMeLabel,
                queryOnly = query != null,
            )
        }
    val assigneeComboboxOptions =
        remember(visibleContent.assigneeOptions, resolvedViewerUserId, assignedToMeLabel, unassignedAssigneeLabel, query != null) {
            tasksIdentityComboboxOptions(
                members = visibleContent.assigneeOptions,
                viewerUserId = resolvedViewerUserId,
                selfLabel = assignedToMeLabel,
                unassignedLabel = unassignedAssigneeLabel,
                queryOnly = query != null,
            )
        }
    // Channel Tasks leaves out "Assigned to me" under Assignee because "For me" sits beside Filter (botiverse/slock#20100).
    val channelAssigneeComboboxOptions =
        remember(visibleContent.assigneeOptions, resolvedViewerUserId, unassignedAssigneeLabel) {
            tasksIdentityComboboxOptions(
                members = visibleContent.assigneeOptions,
                viewerUserId = resolvedViewerUserId,
                selfLabel = null,
                unassignedLabel = unassignedAssigneeLabel,
                queryOnly = false,
            )
        }
    val membersByIdentityId =
        remember(visibleContent.creatorOptions, visibleContent.assigneeOptions) {
            (visibleContent.creatorOptions + visibleContent.assigneeOptions).associateBy { it.tasksIdentityFilterId() }
        }
    // A filter's picker closes its own session only: a late dismiss never closes the next one.
    val closeFilter: (String) -> Unit = { id ->
        if (presentationState.openFilterId == id) {
            presentationState = presentationState.reduce(TasksPresentationIntent.SetOpenFilter(null))
        }
    }
    // Assignee editor (task v2 port, task #244). Per the web ruling the assignee
    // picker reuses the searchable filter picker (stdrc msg=4c357cb1) — humans
    // first, then agents, "unassigned" sentinel always first and never filtered
    // away. Matching is on the visible display name, mirroring TaskProperties.tsx.
    // On a wide window it hangs from the tapped card's assignee chip (composed in the card,
    // [cardAssigneePicker]); on a phone it is the bottom sheet, composed with the page's other
    // overlays, never in a card that the keyboard of its search may scroll out of the list.
    val assigneePickerInPlace = raftComboboxPickerInPlace()
    val assigneePicker: @Composable (TaskSummary) -> Unit = { shown ->
        assigneeMenuTask?.takeIf { it.id == shown.id && it.opensTaskMutationMenus(state.standIn, canWriteTaskChannel) }?.let { task ->
            val updating = state.isTaskUpdating(task.id.value)
            // The picker opens for the task whose assignee chip was tapped.
            assigneeMenuAnchor?.takeIf { it.belongsTo(tasksStatusMenuOwnerIdentity(task.id.value)) }
                ?: return@let
            val unassignedLabel = stringResource(Res.string.tasks_assignee_unassigned)
            val needle = assigneeMenuSearch.trim().lowercase()
            val people =
                remember(visibleContent.assigneeOptions, needle) {
                    visibleContent.assigneeOptions
                        .filter { it.kind != MemberKind.System }
                        .filter { needle.isEmpty() || it.displayName.lowercase().contains(needle) }
                        .sortedWith(compareByDescending<MemberProfile> { it.kind == MemberKind.Human }.thenBy { it.displayName.lowercase() })
                }
            val selectedId = task.assignee?.tasksIdentityFilterId() ?: TasksUnassignedAssigneeFilterId
            RaftFilterPicker(
                title = stringResource(Res.string.tasks_filter_assignee),
                searchPlaceholder = stringResource(Res.string.tasks_search_assignees),
                searchText = assigneeMenuSearch,
                onSearchChange = { assigneeMenuSearch = it },
                options =
                    listOf(
                        RaftFilterOption(
                            id = TasksUnassignedAssigneeFilterId,
                            label = unassignedLabel
                        )
                    ) +
                        people.map { member ->
                            RaftFilterOption(
                                id = member.tasksIdentityFilterId(),
                                label = member.displayName
                            )
                        },
                selectedIds = setOf(selectedId),
                onToggle = { id ->
                    assigneeMenuTask = null
                    assigneeMenuSearch = ""
                    if (!updating && id != selectedId) {
                        val member = people.firstOrNull { it.tasksIdentityFilterId() == id }
                        if (member != null && taskAssigneePickAsksHandoffReason(member, viewerUserId ?: queryState?.viewerId)) {
                            handoffReasonTarget = task to member
                        } else {
                            onIntent(SharedTasksRouteIntent.AssignTask(task, member))
                        }
                    }
                },
                onClear = { assigneeMenuSearch = "" },
                // Only this task's: a late dismiss never closes another card's picker.
                onDismiss = {
                    if (assigneeMenuTask?.id == task.id) {
                        assigneeMenuTask = null
                        assigneeMenuSearch = ""
                    }
                },
                multiSelect = false,
                showClear = false
            )
        }
    }
    // What a card composes beside its assignee chip: the picker in place, on a wide window.
    val cardAssigneePicker: @Composable (TaskSummary) -> Unit = { task -> if (assigneePickerInPlace) assigneePicker(task) }
    RaftBackHandler(
        enabled = createDialogOpen || statusMenuTask != null || assigneeMenuTask != null || presentationState.openFilterId != null || selecting
    ) {
        when {
            createDialogOpen && !createLoading -> createDialogOpen = false
            createDialogOpen -> Unit
            statusMenuTask != null -> statusMenuTask = null
            assigneeMenuTask != null -> {
                assigneeMenuTask = null
                assigneeMenuSearch = ""
            }
            presentationState.openFilterId != null ->
                presentationState = presentationState.reduce(TasksPresentationIntent.SetOpenFilter(null))
            selecting && !state.batchActionInFlight ->
                onIntent(SharedTasksRouteIntent.ClearTaskSelection)
        }
    }

    // artin task #22: a pulled refresh shows the pull indicator only, not the header spinner too.
    val tasksPullState = rememberRaftStorePullRefreshState()
    val queryInitialLoading =
        query != null &&
            queryState != null &&
            queryState.error == null &&
            if (presentationState.selectedMode == TasksViewMode.Board) {
                queryBoardColumns.none { it.rows.isNotEmpty() } && queryBoardColumns.any { !it.loaded }
            } else {
                querySections.none { it.rows.isNotEmpty() } && querySections.any { !it.loaded }
            }
    val hasDisplayedTasksContent =
        if (query != null && queryState != null) {
            if (presentationState.selectedMode == TasksViewMode.Board) {
                queryBoardColumns.any { it.rows.isNotEmpty() } || queryBoardColumns.all { it.loaded }
            } else {
                querySections.any { it.rows.isNotEmpty() } || querySections.all { it.loaded }
            }
        } else {
            true
        }
    // The head's meta sits beside the title on a wide window (RaftTopPageHeader `subtitleInline`).
    val wideCountHead = RaftTheme.scale == RaftScale.Wide
    Column(modifier = Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
        if (showHeader) {
            SharedTasksHeader(
                subtitle =
                    if (queryState != null) {
                        // Web TasksPage head: the view's count, "N / total" when narrowed. Under the
                        // title it is named as tasks, so it reads as a count (artin 11-22: a bare
                        // "111" under "Tasks" said nothing; the web's narrow head has the same line).
                        // Beside the title (wide) it is the web's bare number in mono-meta ("Tasks 3").
                        queryState.headNumber()?.let { number ->
                            if (wideCountHead) number else stringResource(Res.string.tasks_header_view_count, number)
                        }.orEmpty()
                    } else {
                        localizedTasksHeaderSubtitle(
                            totalTasks = content.tasks.size,
                            visibleTasks = visibleContent.filteredTasks.size
                        )
                    },
                refreshing =
                    sharedTasksHeaderRefreshIndicatorVisible(
                        refreshing = state.refreshing,
                        pullRefreshing = tasksPullState.pullRefreshing(state.refreshing),
                        hasDisplayedContent = hasDisplayedTasksContent,
                        coldLoading = queryInitialLoading,
                    ),
                countSubtitle = queryState != null && wideCountHead,
                // Web TasksPage: head and toolbar in `px-4 @min-md/tasks:px-(--surface-inset)`.
                startPadding = if (showChannelFilter && !narrowContainer) surfaceInset else RaftMainTabHeaderStartPadding
            )
        }
        Box(modifier = Modifier.weight(1f).background(RaftColor.SurfaceWhite)) {
            Column(modifier = Modifier.fillMaxSize()) {
                state.navigationErrorCode?.let { code ->
                    SharedTasksNotice(stringResource(Res.string.tasks_error_action_unavailable), code, modifier = Modifier.padding(RaftAppSpacing.Md))
                }
                state.statusUpdateErrorCode?.let { code ->
                    SharedTasksNotice(stringResource(Res.string.tasks_error_update_status), code, modifier = Modifier.padding(RaftAppSpacing.Md))
                }
                (queryState?.error ?: queryState?.countsError)?.let { error ->
                    // The rows already shown stay; the failed read's trace id can be copied.
                    SharedTasksNotice(
                        stringResource(Res.string.tasks_error_load),
                        detail = null,
                        modifier = Modifier.padding(RaftAppSpacing.Md),
                        traceId = error.traceId,
                    )
                }
                val showToolbarCreateButton =
                    (createTasksChannelId != null && canWriteTaskChannel(createTasksChannelId)) ||
                        (createTasksChannelId == null && onGlobalNewTask != null && !state.standIn)
                val handleToolbarModeSelected: (TasksViewMode) -> Unit = { mode ->
                    viewModeRepository.selectTasksViewModeSync(mode)
                    presentationState = presentationState.reduce(TasksPresentationIntent.SelectMode(mode))
                }
                val handleToolbarCreateClick: () -> Unit = {
                    if (createTasksChannelId == null && onGlobalNewTask != null) {
                        onGlobalNewTask()
                    } else {
                        createBaselineAttempt = state.createAttempt
                        createSubmitted = false
                        createFailureVisible = false
                        createDialogOpen = true
                    }
                }
                val showChannelViewModeSwitch = effectiveChannelScope != ChannelTasksScope.Working
                val channelHeadController = LocalChannelTasksHeadController.current
                if (query == null && channelMode && channelHeadController != null) {
                    SideEffect {
                        channelHeadController.selectedMode = presentationState.selectedMode
                        channelHeadController.onSelectMode = handleToolbarModeSelected
                        channelHeadController.showViewModeSwitch = showChannelViewModeSwitch
                        channelHeadController.showCreateButton = showToolbarCreateButton
                        channelHeadController.onCreateClick = handleToolbarCreateClick
                        channelHeadController.registered = true
                    }
                    DisposableEffect(channelHeadController) {
                        onDispose {
                            channelHeadController.registered = false
                            channelHeadController.showViewModeSwitch = true
                            channelHeadController.onSelectMode = null
                            channelHeadController.onCreateClick = null
                        }
                    }
                }
                if (query != null && queryState != null) {
                    val toolbarServerPublicPageLive =
                        remember(serverId) {
                            RaftSharedStoreRegistry.currentOrNull()
                                ?.authStore
                                ?.readCommittedSessionSnapshot()
                                ?.servers
                                ?.firstOrNull { it.id == serverId }
                                ?.publicPageLive == true
                        }
                    SharedTasksQueryToolbar(
                        state = queryState,
                        scopeCounts = queryState.scopeCounts(),
                        onIntent = query.onIntent,
                        selectedMode = presentationState.selectedMode,
                        onModeSelected = { mode ->
                            viewModeRepository.selectTasksViewModeSync(mode)
                            presentationState = presentationState.reduce(TasksPresentationIntent.SelectMode(mode))
                            query.onIntent(TasksQueryIntent.SetViewMode(mode))
                        },
                        openFilterId = presentationState.openFilterId,
                        onFilterClick = { id ->
                            presentationState =
                                presentationState.reduce(
                                    TasksPresentationIntent.SetOpenFilter(
                                        if (presentationState.openFilterId == id) null else id
                                    )
                                )
                        },
                        horizontalPadding = surfaceInset,
                        onNewTask = onGlobalNewTask?.takeIf { !state.standIn },
                        channelOptions = channelComboboxOptions,
                        channelIcons = channelIconsById,
                        channelLoungeAgentIds = channelLoungeAgentIdsById,
                        creatorOptions = creatorComboboxOptions,
                        assigneeOptions = assigneeComboboxOptions,
                        membersByIdentityId = membersByIdentityId,
                        viewerIdentityId = resolvedViewerIdentityId,
                        serverId = serverId,
                        serverPublicPageLive = toolbarServerPublicPageLive,
                        onDismissFilter = closeFilter,
                    )
                } else if (channelMode) {
                    if (channelHeadController == null) {
                        ChannelTasksTitleLine(
                            selectedMode = presentationState.selectedMode,
                            onSelectMode = handleToolbarModeSelected,
                            showCreateButton = showToolbarCreateButton,
                            onCreateClick = handleToolbarCreateClick,
                            showViewModeSwitch = showChannelViewModeSwitch,
                        )
                    }
                    ChannelTasksToolbarAndChips(
                        scope = effectiveChannelScope,
                        scopeCounts = channelScopeCounts ?: ChannelTasksScopeCounts(0, 0),
                        onSelectScope = { scope ->
                            presentationState = presentationState.reduce(TasksPresentationIntent.SelectChannelScope(scope))
                        },
                        assigneeOptions = channelAssigneeComboboxOptions,
                        creatorOptions = creatorComboboxOptions,
                        selectedAssigneeIds = visibleContent.selectedAssigneeIds,
                        selectedCreatorIds = visibleContent.selectedCreatorIds,
                        onToggleAssignee = { assigneeId ->
                            presentationState = presentationState.reduce(TasksPresentationIntent.ToggleAssignee(assigneeId))
                        },
                        onClearAssignees = {
                            presentationState = presentationState.reduce(TasksPresentationIntent.ClearAssignees)
                        },
                        onToggleCreator = { creatorId ->
                            presentationState = presentationState.reduce(TasksPresentationIntent.ToggleCreator(creatorId))
                        },
                        onClearCreators = {
                            presentationState = presentationState.reduce(TasksPresentationIntent.ClearCreators)
                        },
                        onClearAll = {
                            presentationState = presentationState.reduce(TasksPresentationIntent.ClearAllFilters)
                        },
                        filterOpen = presentationState.openFilterId == "channel-filter",
                        onFilterOpenChange = { open ->
                            presentationState =
                                presentationState.reduce(
                                    TasksPresentationIntent.SetOpenFilter(if (open) "channel-filter" else null)
                                )
                        },
                        membersByIdentityId = membersByIdentityId,
                        viewerIdentityId = resolvedViewerIdentityId,
                        serverId = serverId,
                        horizontalPadding = surfaceInset,
                        workingEnabled = channelWorkingNowEnabled,
                        workingCount = channelWorkingNowState.rows?.size ?: 0,
                    )
                } else SharedTasksToolbar(
                    channelMode = false,
                    selectedChannels = visibleContent.selectedChannelNames,
                    selectedCreatorIds = visibleContent.selectedCreatorIds,
                    selectedAssigneeIds = visibleContent.selectedAssigneeIds,
                    selectedMode = presentationState.selectedMode,
                    showChannelFilter = showChannelFilter,
                    openFilterId = presentationState.openFilterId,
                    showCreateButton = showToolbarCreateButton,
                    onModeSelected = handleToolbarModeSelected,
                    onFilterClick = { id ->
                        presentationState =
                            presentationState.reduce(
                                TasksPresentationIntent.SetOpenFilter(
                                    if (presentationState.openFilterId == id) null else id
                                )
                            )
                    },
                    onDismissFilter = closeFilter,
                    onToggleChannel = { channelId ->
                        presentationState = presentationState.reduce(TasksPresentationIntent.ToggleChannel(channelId))
                    },
                    onClearChannels = {
                        presentationState = presentationState.reduce(TasksPresentationIntent.ClearChannels)
                    },
                    onToggleCreator = { creatorId ->
                        presentationState = presentationState.reduce(TasksPresentationIntent.ToggleCreator(creatorId))
                    },
                    onClearCreators = {
                        presentationState = presentationState.reduce(TasksPresentationIntent.ClearCreators)
                    },
                    onToggleAssignee = { assigneeId ->
                        presentationState = presentationState.reduce(TasksPresentationIntent.ToggleAssignee(assigneeId))
                    },
                    onClearAssignees = {
                        presentationState = presentationState.reduce(TasksPresentationIntent.ClearAssignees)
                    },
                    onClearAll = {
                        presentationState = presentationState.reduce(TasksPresentationIntent.ClearAllFilters)
                    },
                    onCreateClick = handleToolbarCreateClick,
                    channelOptions = channelComboboxOptions,
                    channelIcons = channelIconsById,
                    channelLoungeAgentIds = channelLoungeAgentIdsById,
                    creatorOptions = creatorComboboxOptions,
                    assigneeOptions = assigneeComboboxOptions,
                    membersByIdentityId = membersByIdentityId,
                    viewerIdentityId = resolvedViewerIdentityId,
                    serverId = serverId,
                    horizontalPadding =
                        if (showChannelFilter && !narrowContainer) surfaceInset else RaftFitToolbarDefaults.HorizontalPadding
                )
                // Keep the server query store's view mode in sync with the page's selected mode
                // (e.g. saved Board preference or wide default) so Board mode reads per-status columns.
                LaunchedEffect(presentationState.selectedMode, query != null, queryState?.query?.viewMode) {
                    if (query != null && queryState != null && queryState.query.viewMode != presentationState.selectedMode) {
                        query.onIntent(TasksQueryIntent.SetViewMode(presentationState.selectedMode))
                    }
                }
                // Task #363: the per-status Board seeds each column's first page
                // (its rows AND cursor) once it becomes the active view. List mode
                // never dispatches this, so the global walk issues no extra
                // requests and the #345 path stays byte-identical.
                LaunchedEffect(presentationState.selectedMode, state.hasCompletedTasksSnapshot(), query != null) {
                    // The page's query board reads its rows through the query, not the per-status walk.
                    if (query == null &&
                        presentationState.selectedMode == TasksViewMode.Board &&
                        state.hasCompletedTasksSnapshot()
                    ) {
                        onIntent(SharedTasksRouteIntent.EnterBoard)
                    }
                }
                // Pull-to-refresh over both views (board columns scroll vertically inside the
                // horizontal board, so their overscroll reaches this box through the LazyRow).
                val pullMode = rememberRaftRealtimePagePullToRefreshMode(pageEnabled = !queryInitialLoading)
                RaftStorePullToRefreshBox(
                    refreshing = state.refreshing,
                    onRefresh = { onIntent(SharedTasksRouteIntent.Refresh) },
                    enabled = pullMode.enabled,
                    silent = pullMode.silent,
                    onSilentRefresh = { onIntent(SharedTasksRouteIntent.SilentPull) },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    pullState = tasksPullState,
                ) {
                if (channelMode && effectiveChannelScope == ChannelTasksScope.Working) {
                    val workingRows = channelWorkingNowState.rows
                    val workingTasksById =
                        remember(sortedContent.tasks) {
                            sortedContent.tasks.associateBy { it.id.value }
                        }
                    val workingMembersById =
                        remember(sharedIdentityOptions) {
                            sharedIdentityOptions.associateBy { it.id.value }
                        }
                    when {
                        !workingRows.isNullOrEmpty() ->
                            ChannelWorkingNowList(
                                rows = workingRows,
                                tasksById = workingTasksById,
                                membersById = workingMembersById,
                                narrow = narrowContainer,
                                surfaceInset = surfaceInset,
                                bottomContentPadding = bottomContentPadding,
                                serverId = serverId,
                                timeContext = timeContext,
                                memberAvatarResolver = memberAvatarResolver,
                                agentStatusResolver = agentStatusResolver,
                                onOpenTask = { taskId, task ->
                                    if (onOpenWorkingTask != null) {
                                        onOpenWorkingTask(taskId, task)
                                    } else if (task != null) {
                                        onOpenTask?.invoke(task)
                                    }
                                },
                                onOpenThread = { parentMessageId ->
                                    onOpenWorkingThread?.invoke(parentMessageId)
                                },
                            )
                        workingRows != null ->
                            SharedTasksStateBody(
                                title = stringResource(Res.string.tasks_side_panel_empty_working),
                                detail = null,
                                iconName = RaftLucideIconName.ListTodo,
                                modifier = Modifier.testTag(ChannelWorkingNowTags.Empty),
                            )
                        channelWorkingNowState.showsFailure ->
                            SharedTasksStateBody(
                                title = stringResource(Res.string.tasks_side_panel_working_failed),
                                detail = null,
                                iconName = RaftLucideIconName.ListTodo,
                                modifier = Modifier.testTag(ChannelWorkingNowTags.Error),
                            )
                        else -> Box(Modifier.fillMaxSize())
                    }
                } else when (presentationState.selectedMode) {
                    TasksViewMode.Board -> {
                        // Horizontal board: each TaskStatus is a fixed-width column the user can
                        // scroll between left/right. Mirrors the React `overflow-x-auto` panel.
                        val backSwipeRowState = rememberLazyListState()
                        val backSwipeRow = rememberRaftBackSwipeScroll(backSwipeRowState)
                        LazyRow(
                            state = backSwipeRowState,
                            userScrollEnabled = backSwipeRow.userScrollEnabled,
                            // The board's columns are cards: they keep out of the safe area.
                            modifier = Modifier.then(backSwipeRow.modifier).fillMaxSize().raftSafeAreaHorizontalPadding(),
                            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md),
                            contentPadding =
                                PaddingValues(
                                    horizontal = if (query != null || (showChannelFilter && !narrowContainer)) surfaceInset else RaftAppSpacing.Md,
                                    vertical = RaftAppSpacing.Md,
                                )
                        ) {
                            // The page's query: per-status board columns (20 tasks per column, independent paging).
                            val shownBoardColumns =
                                if (query != null && queryState != null) {
                                    queryBoardColumns.map { column ->
                                        val columnTotal = column.total
                                        val pendingModeSwitch =
                                            queryState.query.viewMode != TasksViewMode.Board &&
                                                (columnTotal == null || columnTotal > 0)
                                        SharedTasksBoardColumnDisplay(
                                            status = column.status,
                                            totalCount = columnTotal ?: column.rows.size,
                                            tasks = column.rows,
                                            loading =
                                                column.rows.isEmpty() &&
                                                    queryState.error == null &&
                                                    (column.loading || !column.loaded || pendingModeSwitch),
                                        )
                                    }
                                } else {
                                    boardColumns.map { column ->
                                        val page = state.statusPages[column.status]
                                        SharedTasksBoardColumnDisplay(
                                            status = column.status,
                                            totalCount = column.totalCount,
                                            tasks = column.tasks,
                                            loading = column.tasks.isEmpty() && page?.loadingMore == true,
                                        )
                                    }
                                }
                            val boardLiveTasks =
                                if (shownBoardColumns.isNotEmpty()) {
                                    shownBoardColumns.flatMap { it.tasks }
                                } else {
                                    sortedContent.tasks
                                }
                            items(shownBoardColumns.size, key = { i -> "board-col-${shownBoardColumns[i].status}" }) { index ->
                                val column = shownBoardColumns[index]
                                SharedTasksBoardColumn(
                                    status = column.status,
                                    totalCount = column.totalCount,
                                    tasks = column.tasks,
                                    loading = column.loading,
                                    allBoardTasks = boardLiveTasks,
                                    collapsed = column.status in collapsedStatuses,
                                    onToggleCollapsed = { toggleCollapsed(column.status) },
                                    onOpenTask = { task ->
                                        if (selecting) {
                                            toggleTaskSelection(task)
                                        } else {
                                            onOpenTask?.invoke(task)
                                        }
                                    },
                                    timeContext = timeContext,
                                    onStatusBadgeClick = { task, anchor ->
                                        if (selecting) {
                                            toggleTaskSelection(task)
                                        } else {
                                            statusMenuTask = task
                                            statusMenuAnchor = anchor
                                        }
                                    },
                                    onAssigneeBadgeClick = { task, anchor ->
                                        if (selecting) {
                                            toggleTaskSelection(task)
                                        } else {
                                            assigneeMenuTask = task
                                            assigneeMenuAnchor = anchor
                                        }
                                    },
                                    assigneePicker = cardAssigneePicker,
                                    serverId = serverId,
                                    fallbackChannelId = createTasksChannelId,
                                    onLongPressTask = { task, anchor ->
                                        if (showHeader) {
                                            toggleTaskSelection(task)
                                        } else {
                                            statusMenuTask = task
                                            statusMenuAnchor = anchor
                                        }
                                    },
                                    onReachedEnd = onReachedEnd@{ columnStatus ->
                                        if (query != null) {
                                            val queryColumn = queryBoardColumns.firstOrNull { it.status == columnStatus }
                                            if (queryColumn != null && queryColumn.hasMore && !queryColumn.loading) {
                                                query.onIntent(TasksQueryIntent.LoadMoreColumn(columnStatus))
                                            }
                                            return@onReachedEnd
                                        }
                                        // task #363: per-status pagination is the
                                        // ONLY walk for a Board column. A column
                                        // advances its own cursor (single-flight
                                        // per status); an exhausted column is a
                                        // no-op. It never falls back to the global
                                        // cursor — that would consume another
                                        // column's page (@LoveArk). Every column
                                        // is seeded, including empty ones, so a
                                        // missing entry means "not seeded yet"
                                        // (no-op), never "use the global walk".
                                        val page = state.statusPages[columnStatus]
                                        if (page != null && page.hasMore && !page.loadingMore) {
                                            onIntent(SharedTasksRouteIntent.LoadMoreStatus(columnStatus))
                                        }
                                    },
                                    bottomContentPadding = effectiveBottomContentPadding,
                                    draftProjection = draftProjection,
                                    scrollToTopRequest = scrollToTopRequest,
                                    selecting = selecting,
                                    selectedTaskIds = state.selectedTaskIds,
                                    dmPeerNameOf = dmPeerNameOf,
                                )
                            }
                        }
                    }
                    TasksViewMode.List -> if (query != null && queryState != null) {
                        SharedTasksQueryList(
                            state = queryState,
                            sections = querySections,
                            listState = listModeListState,
                            narrow = narrowContainer,
                            surfaceInset = surfaceInset,
                            serverId = serverId,
                            bottomContentPadding = effectiveBottomContentPadding,
                            draftProjection = draftProjection,
                            timeContext = timeContext,
                            onOpenTask = { task ->
                                if (selecting) {
                                    toggleTaskSelection(task)
                                } else {
                                    onOpenTask?.invoke(task)
                                }
                            },
                            onStatusMenu = { task, anchor ->
                                if (showHeader) {
                                    toggleTaskSelection(task)
                                } else {
                                    statusMenuTask = task
                                    statusMenuAnchor = anchor
                                }
                            },
                            onRetry = { query.onIntent(TasksQueryIntent.Refresh) },
                            selecting = selecting,
                            selectedTaskIds = state.selectedTaskIds,
                            dmPeerNameOf = dmPeerNameOf,
                        )
                    } else {
                        if (visibleContent.filteredTasks.isEmpty()) {
                            val hasPresentationFilter = state.selectedFilter != null || visibleContent.hasAnyPresentationFilter()
                            val emptyCopy =
                                if (channelMode && !hasPresentationFilter && presentationState.channelScope == ChannelTasksScope.ForMe) {
                                    SharedTasksEmptyStateCopy(
                                        title = stringResource(Res.string.tasks_side_panel_empty_mine)
                                    )
                                } else {
                                    localizedSharedTasksEmptyStateCopy(
                                        hasAnyFilter = hasPresentationFilter,
                                        isChannelMode = createTasksChannelId != null
                                    )
                                }
                            SharedTasksStateBody(
                                title = emptyCopy.title,
                                detail = emptyCopy.description,
                                iconName = RaftLucideIconName.ListTodo
                            )
                        } else if (showHeader) {
                            LazyColumn(
                                state = listModeListState,
                                // Grouped compact rows inside `COMPACT_LIST_PAGE` containers, aligned to web TasksListView.
                                modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding().raftDismissKeyboardOnScroll(),
                                contentPadding =
                                    PaddingValues(
                                        start = RaftTheme.sizes.pageInset,
                                        top = RaftTheme.sizes.pageTop,
                                        end = RaftTheme.sizes.pageInset,
                                        bottom = effectiveBottomContentPadding
                                    ),
                            ) {
                                listColumns.forEachIndexed { columnIndex, column ->
                                    val collapsed = column.status in collapsedStatuses
                                    item(key = "list-header-${column.status.name}") {
                                        BoardSectionHeader(
                                            modifier =
                                                Modifier.padding(
                                                    top = if (columnIndex == 0) 0.dp else SharedTasksCompactStatusSectionGap,
                                                    bottom = if (collapsed) 0.dp else 6.dp
                                                ),
                                            status = column.status,
                                            count = column.totalCount,
                                            collapsed = collapsed,
                                            onClick = { toggleCollapsed(column.status) },
                                            horizontalPadding = 0.dp
                                        )
                                    }
                                    if (!collapsed) {
                                        items(
                                            column.tasks.size,
                                            key = { index -> "list-card-${column.status.name}-${column.tasks[index].id.value}" }
                                        ) { index ->
                                            val task = column.tasks[index]
                                            SharedTasksCompactRow(
                                                task = task,
                                                variant = SharedTasksCompactRowVariant.Page,
                                                narrow = narrowContainer,
                                                firstInGroup = index == 0,
                                                lastInGroup = index == column.tasks.lastIndex,
                                                showChannel = showChannelFilter,
                                                showStatus = true,
                                                showAssignee = true,
                                                showUnassigned = true,
                                                showTime = true,
                                                hasDraft = draftProjection.hasDraftForTask(task),
                                                surfaceInset = surfaceInset,
                                                timeContext = timeContext,
                                                serverId = serverId,
                                                fallbackChannelId = createTasksChannelId,
                                                captureLongPressAnchor = !listModeListState.isScrollInProgress,
                                                dmPeerName = dmPeerNameOf(task.channelId),
                                                onClick = {
                                                    if (selecting) {
                                                        toggleTaskSelection(task)
                                                    } else {
                                                        onOpenTask?.invoke(task)
                                                    }
                                                },
                                                onLongPress = { toggleTaskSelection(task) },
                                                selecting = selecting,
                                                selected = task.id.value in state.selectedTaskIds,
                                                openAfterTaskNumbers = openTaskAfterNumbers(task, sortedContent.tasks),
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            // Channel Tasks side panel (web ChannelTasksPanel): edge-to-edge plain compact rows.
                            LazyColumn(
                                state = listModeListState,
                                modifier = Modifier.fillMaxSize().raftSafeAreaHorizontalPadding().raftDismissKeyboardOnScroll(),
                                contentPadding = PaddingValues(top = 4.dp, bottom = bottomContentPadding),
                            ) {
                                listColumns.forEachIndexed { columnIndex, column ->
                                    val collapsed = column.status in collapsedStatuses
                                    item(key = "list-header-${column.status.name}") {
                                        SharedTasksCompactChannelSectionHeader(
                                            status = column.status,
                                            count = column.totalCount,
                                            collapsed = collapsed,
                                            onClick = { toggleCollapsed(column.status) },
                                            horizontalPadding = surfaceInset,
                                            modifier = Modifier.padding(top = if (columnIndex == 0) 0.dp else 12.dp)
                                        )
                                    }
                                    if (!collapsed) {
                                        items(
                                            column.tasks.size,
                                            key = { index -> "list-card-${column.status.name}-${column.tasks[index].id.value}" }
                                        ) { index ->
                                            val task = column.tasks[index]
                                            SharedTasksCompactRow(
                                                task = task,
                                                variant = SharedTasksCompactRowVariant.Plain,
                                                narrow = narrowContainer,
                                                firstInGroup = index == 0,
                                                lastInGroup = index == column.tasks.lastIndex,
                                                showChannel = false,
                                                showStatus = false,
                                                showAssignee = true,
                                                showUnassigned = false,
                                                showTime = true,
                                                compactTime = true,
                                                hasDraft = draftProjection.hasDraftForTask(task),
                                                surfaceInset = surfaceInset,
                                                timeContext = timeContext,
                                                viewerId = resolvedViewerUserId,
                                                serverId = serverId,
                                                fallbackChannelId = createTasksChannelId,
                                                agentStatusResolver = agentStatusResolver,
                                                captureLongPressAnchor = !listModeListState.isScrollInProgress,
                                                dmPeerName = dmPeerNameOf(task.channelId),
                                                onClick = { onOpenTask?.invoke(task) },
                                                onLongPress = { anchor ->
                                                    statusMenuTask = task
                                                    statusMenuAnchor = anchor
                                                },
                                                openAfterTaskNumbers = openTaskAfterNumbers(task, sortedContent.tasks),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }

        // --- Overlays. Rendered in z-order: selection bar, popovers, then status menu, then create dialog.
        // Each overlay short-circuits on null state so unmounting tears down the gesture
        // capture overlay too (otherwise the dim layer would swallow taps). The filters'
        // Filter pickers are owned by the toolbar's RaftComboboxTagFilter controls.

        if (selecting) {
            SharedTasksSelectionBar(
                selectedTasks = selectedTasks,
                shownSelectableIds = shownSelectableIds,
                hasMoreUnloaded = hasMoreUnloaded,
                viewer = batchViewer,
                identityOptions = visibleContent.assigneeOptions,
                busy = state.batchActionInFlight,
                onRunBatch = { action, batchTasks, viewer ->
                    onBatchAction?.invoke(action, batchTasks, viewer)
                },
                onToggleSelectAll = {
                    val next = tasksBulkSelectAllNext(state.selectedTaskIds, shownSelectableIds)
                    if (next.isEmpty()) {
                        onIntent(SharedTasksRouteIntent.ClearTaskSelection)
                    } else {
                        onIntent(SharedTasksRouteIntent.SelectTasks(next))
                    }
                },
                onClear = { onIntent(SharedTasksRouteIntent.ClearTaskSelection) },
                bottomSafeArea = resolvedSelectionBottomSafeArea,
                hostActive = selectionHostActive,
                batchScope = batchScope,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        // Read-only tasks (e.g. historical joint tasks) never open mutation menus, like web; nor do
        // tasks of a channel the reader may not write (not joined, archived), nor does the stored
        // offline stand-in before the network confirmed it.
        statusMenuTask?.takeIf { it.opensTaskMutationMenus(state.standIn, canWriteTaskChannel) }?.let { task ->
            val updating = state.isTaskUpdating(task.id.value)
            val resolvedStatusAnchor =
                statusMenuAnchor?.takeIf { it.belongsTo(tasksStatusMenuOwnerIdentity(task.id.value)) }
                    ?: return@let
            val statusMenuBoardTasks =
                if (sortedContent.tasks.isNotEmpty()) {
                    sortedContent.tasks
                } else if (querySections.isNotEmpty()) {
                    querySections.flatMap { it.rows }
                } else {
                    queryBoardColumns.flatMap { it.rows }
                }
            val openAfterForMenu = taskAfterHoldingStart(task, statusMenuBoardTasks)
            val startHintForMenu = if (openAfterForMenu.isNotEmpty()) taskAfterStartHint(openAfterForMenu) else null
            // artin msg=2736fb22: task-tab status click keeps the OLD anchored
            // menu interaction (Todo / In progress / …) — no modal.
            RaftTaskStatusMenuOverlay(
                anchor = resolvedStatusAnchor,
                items = task.statusMenuChoices().map { status ->
                    val heldByAfter = status == TaskStatus.InProgress && startHintForMenu != null
                    RaftBaseMenuItem(
                        id = status.name,
                        label = status.localizedLabel(),
                        enabled = !heldByAfter,
                        description = if (heldByAfter) startHintForMenu else null,
                    )
                },
                selectedId = task.status.name,
                onDismiss = { statusMenuTask = null },
                onSelect = { selectedId ->
                    statusMenuTask = null
                    val next = TaskStatus.values().firstOrNull { it.name == selectedId }
                    if (!updating && next != null && next != task.status) {
                        if (taskStatusPickAsksBacklogReason(task.status, next)) {
                            backlogReasonTask = task
                        } else {
                            onIntent(SharedTasksRouteIntent.UpdateStatus(task, next))
                        }
                    }
                }
            )
        }

        backlogReasonTask?.takeIf { it.opensTaskMutationMenus(state.standIn, canWriteTaskChannel) }?.let { task ->
            TaskBacklogReasonDialog(
                taskNumber = task.taskNumber,
                onDismiss = { backlogReasonTask = null },
                onConfirm = { reason ->
                    backlogReasonTask = null
                    // Someone else may have parked it meanwhile: then there is nothing left to write.
                    val current = state.currentTaskSummary(task.id.value) ?: task
                    if (current.status != TaskStatus.Backlog) {
                        onIntent(SharedTasksRouteIntent.UpdateStatus(current, TaskStatus.Backlog, reason))
                    }
                }
            )
        }

        handoffReasonTarget?.let { (task, target) ->
            val live = state.currentTaskSummary(task.id.value) ?: task
            if (live.status != TaskStatus.Done && live.opensTaskMutationMenus(state.standIn, canWriteTaskChannel)) {
                TaskHandoffReasonDialog(
                    assigneeName = target.displayName,
                    targetKey = Triple(task.id, target.kind, target.id),
                    onDismiss = { handoffReasonTarget = null },
                    onConfirm = { reason ->
                        handoffReasonTarget = null
                        val current = state.currentTaskSummary(task.id.value) ?: task
                        val currentAssignee = current.assignee?.let { it.kind to it.id }
                        if (current.status != TaskStatus.Done && currentAssignee != (target.kind to target.id)) {
                            onIntent(SharedTasksRouteIntent.AssignTask(current, target, reason))
                        }
                    },
                    onConfirmWithAnswers = { reason, answers ->
                        handoffReasonTarget = null
                        val current = state.currentTaskSummary(task.id.value) ?: task
                        val currentAssignee = current.assignee?.let { it.kind to it.id }
                        if (current.status != TaskStatus.Done && currentAssignee != (target.kind to target.id)) {
                            onIntent(SharedTasksRouteIntent.AssignTask(current, target, reason, answers))
                        }
                    },
                )
            }
        }

        // The assignee picker as a phone's bottom sheet ([assigneePicker]; in place on a wide window).
        if (!assigneePickerInPlace) assigneeMenuTask?.let { assigneePicker(it) }

        if (createDialogOpen && createTasksChannelId != null && !state.standIn && canWriteTaskChannel(createTasksChannelId)) {
            TasksCreateDialog(
                loading = createLoading,
                errorCode = state.createErrorCode.takeIf { createFailureVisible && !createLoading },
                onDismiss = {
                    if (!createLoading) createDialogOpen = false
                },
                onSubmit = { titles, status ->
                    if (!createLoading) {
                        createFailureVisible = false
                        createSubmitted = true
                        onIntent(SharedTasksRouteIntent.CreateTasks(createTasksChannelId, titles, status))
                    }
                }
            )
        }
        }
    }
}

internal fun tasksAssigneeFilterOptions(
    assignees: List<MemberProfile>,
    unassignedLabel: String
): List<RaftFilterOption> =
    listOf(
        RaftFilterOption(
            id = TasksUnassignedAssigneeFilterId,
            label = unassignedLabel,
            icon = RaftLucideIconName.User
        )
    ) + assignees.map {
        RaftFilterOption(
            id = it.tasksIdentityFilterId(),
            label = it.displayName,
            icon = RaftLucideIconName.User
        )
    }

internal fun sharedTasksLazyItemCount(
    mode: TasksViewMode,
    filteredTasksCount: Int,
    boardColumnCount: Int,
    hasNavigationError: Boolean,
    hasStatusUpdateError: Boolean
): Int {
    // Retained for tests. The body no longer uses a single LazyColumn but this pure
    // helper still answers the question "how many top-level items would the loaded
    // body render?" given the same inputs as before.
    val fixedItems = 1 + 1 // toolbar + bottom spacer
    val errorItems = (if (hasNavigationError) 1 else 0) + (if (hasStatusUpdateError) 1 else 0)
    val bodyItems =
        when (mode) {
            TasksViewMode.Board -> boardColumnCount
            TasksViewMode.List -> filteredTasksCount.takeIf { it > 0 } ?: 1
        }
    return fixedItems + errorItems + bodyItems
}

internal fun sharedTasksBeyondBoundsItemCount(itemCount: Int): Int =
    itemCount.coerceAtLeast(0).coerceAtMost(TasksListMaxBeyondBoundsItemCount)

/**
 * How close (in items) to the end the list must scroll before the next page is
 * requested (task #345). Small enough to feel seamless, large enough that a
 * fast flick still triggers before the user hits the bottom.
 */
internal const val SharedTasksLoadMoreThreshold = 5

/**
 * Whether scrolling to [lastVisibleIndex] over [totalItems] items should request
 * the next page. Pure so it can be unit-tested: requests when a page is
 * available, not already loading, and the visible window has reached the
 * threshold. A single-item/short list always qualifies (index 0 over <threshold
 * items).
 */
internal fun shouldRequestNextTasksPage(
    totalItems: Int,
    lastVisibleIndex: Int,
    hasMore: Boolean,
    loadingMore: Boolean,
): Boolean {
    if (!hasMore || loadingMore || totalItems <= 0) return false
    return totalItems - 1 - lastVisibleIndex < SharedTasksLoadMoreThreshold
}

private fun defaultTasksViewMode(maxWidth: Dp): TasksViewMode =
    if (maxWidth < 768.dp) TasksViewMode.List else TasksViewMode.Board

/** Test tags of the Tasks toolbar (web `tasks-page-*` / channel `tasks-toolbar-*` data-testids). */
internal object SharedTasksToolbarTags {
    const val Toolbar = "tasks-toolbar"
    const val Filters = "tasks-toolbar-filters"
    const val Channel = "tasks-filter-channel"
    const val Creator = "tasks-filter-creator"
    const val Assignee = "tasks-filter-assignee"
    const val Clear = "tasks-clear-filters"
    /** The view switch; its segments are `tasks-view-list` / `tasks-view-board`. */
    const val View = "tasks-view"
    const val NewTask = "tasks-new-task"
}

/**
 * The toolbar over the tasks, on [RaftFitToolbar] (raft-design responsive.md › The toolbar over a
 * list; slock staging b76fbb9ea1):
 *
 * - The Tasks page (web `TasksPageToolbar`, [channelMode] false), wrapping:
 *   `[Channel] [Creator] [Assignee] [Clear all] [List | Board] [⋯]`.
 * - A channel's Tasks (web `TasksPanel` in channel mode, [channelMode] true), one line:
 *   `[Creator] [Assignee] [Clear all] [Board | List] [⋯] [New Task]`.
 *
 * The applied filters come first as [build.raft.designsystem.components.RaftComboboxTagFilter]
 * groups with removable tags and a clear ×; Clear all ends them while any is applied. Only one
 * filter list opens at a time (`openFilterId`: `channel`, `creator`, `assignee`), and applied-first
 * order + Clear all hold until it closes. As the toolbar narrows the view switch shows its icons,
 * then the filters theirs (on the page they then move to a scrolling second line with their words
 * back), New Task becomes +, and the view switch folds into ⋯.
 */
@Composable
private fun SharedTasksToolbar(
    channelMode: Boolean,
    selectedChannels: Set<String>,
    selectedCreatorIds: Set<String>,
    selectedAssigneeIds: Set<String>,
    selectedMode: TasksViewMode,
    showChannelFilter: Boolean,
    openFilterId: String?,
    showCreateButton: Boolean,
    onModeSelected: (TasksViewMode) -> Unit,
    onFilterClick: (String) -> Unit,
    onDismissFilter: (String) -> Unit,
    onToggleChannel: (String) -> Unit,
    onClearChannels: () -> Unit,
    onToggleCreator: (String) -> Unit,
    onClearCreators: () -> Unit,
    onToggleAssignee: (String) -> Unit,
    onClearAssignees: () -> Unit,
    onClearAll: () -> Unit,
    onCreateClick: () -> Unit,
    channelOptions: List<RaftComboboxOption<String>> = emptyList(),
    channelIcons: Map<String, RaftLucideIconName> = emptyMap(),
    channelLoungeAgentIds: Map<String, String?> = emptyMap(),
    creatorOptions: List<RaftComboboxOption<String>> = emptyList(),
    assigneeOptions: List<RaftComboboxOption<String>> = emptyList(),
    membersByIdentityId: Map<String, MemberProfile> = emptyMap(),
    viewerIdentityId: String? = null,
    serverId: String? = null,
    horizontalPadding: Dp = RaftFitToolbarDefaults.HorizontalPadding,
) {
    val anyFilterActive = selectedChannels.isNotEmpty() || selectedCreatorIds.isNotEmpty() || selectedAssigneeIds.isNotEmpty()
    // Trigger carries the filter's full name matching the picker title (web `ChannelFilterChip`, slock#17823).
    val channelLabel = stringResource(Res.string.tasks_filter_channel)
    val creatorLabel = stringResource(Res.string.tasks_chip_creator)
    val assigneeLabel = stringResource(Res.string.tasks_chip_assignee)
    val boardLabel = stringResource(Res.string.tasks_view_board)
    val listLabel = stringResource(Res.string.tasks_view_list)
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
                    channelIcons[option.value]?.let { RaftSlotIcon(it, size = 16.dp) }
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
        if (showChannelFilter) {
            tasksTagFilterChoice(
                name = channelLabel,
                icon = RaftLucideIconName.Hash,
                options = channelOptions,
                selected = selectedChannels,
                onToggle = onToggleChannel,
                onClear = onClearChannels,
                testTag = SharedTasksToolbarTags.Channel,
                expanded = openFilterId == "channel",
                onExpandedChange = { open ->
                    if (open) {
                        if (openFilterId != "channel") onFilterClick("channel")
                    } else {
                        onDismissFilter("channel")
                    }
                },
                searchable = true,
                searchPlaceholder = stringResource(Res.string.tasks_search_channels),
                optionLeading = channelLeading,
            )
        } else {
            null
        }
    val creatorFilter =
        tasksTagFilterChoice(
            name = creatorLabel,
            icon = RaftLucideIconName.CircleUserRound,
            options = creatorOptions,
            selected = selectedCreatorIds,
            onToggle = onToggleCreator,
            onClear = onClearCreators,
            testTag = SharedTasksToolbarTags.Creator,
            expanded = openFilterId == "creator",
            onExpandedChange = { open ->
                if (open) {
                    if (openFilterId != "creator") onFilterClick("creator")
                } else {
                    onDismissFilter("creator")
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
            selected = selectedAssigneeIds,
            onToggle = onToggleAssignee,
            onClear = onClearAssignees,
            testTag = SharedTasksToolbarTags.Assignee,
            expanded = openFilterId == "assignee",
            onExpandedChange = { open ->
                if (open) {
                    if (openFilterId != "assignee") onFilterClick("assignee")
                } else {
                    onDismissFilter("assignee")
                }
            },
            searchable = true,
            searchPlaceholder = stringResource(Res.string.tasks_search_assignees),
            optionLeading = identityLeading,
        )
    // Web: the applied filters first, so they are in view before any scrolling.
    val filters =
        listOfNotNull(channelFilter, creatorFilter, assigneeFilter)
            .sortedByDescending { (_, applied) -> applied }
            .map { it.first }
    // The page lists first (web TasksPageToolbar); a channel's Tasks shows its board first (web TasksPanel).
    val modes = if (channelMode) listOf(TasksViewMode.Board, TasksViewMode.List) else listOf(TasksViewMode.List, TasksViewMode.Board)
    val view =
        RaftFitToolbarView(
            options =
                modes.map { mode ->
                    RaftFitToolbarViewOption(
                        key = mode.name.lowercase(),
                        label = if (mode == TasksViewMode.Board) boardLabel else listLabel,
                        icon = {
                            SharedTasksToolbarIcon(if (mode == TasksViewMode.Board) RaftLucideIconName.Columns3 else RaftLucideIconName.LayoutList)
                        },
                    )
                },
            selectedKey = selectedMode.name.lowercase(),
            onSelect = { key -> TasksViewMode.entries.firstOrNull { it.name.lowercase() == key }?.let(onModeSelected) },
            label = stringResource(Res.string.tasks_view_label),
            heading = stringResource(Res.string.list_toolbar_view),
            testTag = SharedTasksToolbarTags.View,
        )
    val clearAll =
        if (anyFilterActive) {
            RaftFitToolbarAction(
                text = stringResource(Res.string.tasks_action_clear_all),
                icon = { SharedTasksToolbarIcon(RaftLucideIconName.X) },
                onClick = onClearAll,
                testTag = SharedTasksToolbarTags.Clear,
            )
        } else {
            null
        }
    val newTask =
        if (showCreateButton) {
            RaftFitToolbarPrimary(
                text = stringResource(Res.string.tasks_action_new_task),
                onClick = onCreateClick,
                icon = { SharedTasksToolbarIcon(RaftLucideIconName.Plus) },
                testTag = SharedTasksToolbarTags.NewTask,
            )
        } else {
            null
        }
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(RaftColor.SurfaceWhite)
                .testTag(SharedTasksToolbarTags.Toolbar)
                .raftSlot("tasks-panel-toolbar")
    ) {
        RaftFitToolbar(
            filters = filters,
            filtersEnd = clearAll,
            view = view,
            primary = newTask,
            moreLabel = stringResource(Res.string.list_toolbar_more),
            // The page's filters may move to a second line; a channel's Tasks keeps one line (web).
            wrap = !channelMode,
            horizontalPadding = horizontalPadding,
            filtersTestTag = SharedTasksToolbarTags.Filters,
            // A picker the page draws is open: the chips and Clear all hold until it closes (web slock#17594).
            filterMenuOpen = openFilterId != null,
        )
    }
}

/** A toolbar icon filling the box its control gives it, in the control's ink. */
@Composable
private fun SharedTasksToolbarIcon(name: RaftLucideIconName) {
    RaftLucideIcon(name, Modifier.fillMaxSize(), color = raftArgbHex(LocalRaftContentColor.current))
}

/** Board column width matching Web's 232px column (~1.5 columns visible on phone as a horizontal scroll cue). */
internal val SharedTasksBoardColumnWidth: Dp = 232.dp

internal object SharedTasksBoardTags {
    fun columnSlot(status: TaskStatus): String = "tasks-board-column-slot-${status.toWireValue()}"
    fun columnCard(status: TaskStatus): String = "tasks-board-column-card-${status.toWireValue()}"
    fun columnLoading(status: TaskStatus): String = "tasks-board-column-loading-${status.toWireValue()}"
}

private data class SharedTasksBoardColumnDisplay(
    val status: TaskStatus,
    val totalCount: Int,
    val tasks: List<TaskSummary>,
    val loading: Boolean = false,
)

/** Vertical board column. Header is always visible (so collapsed columns can re-expand). */
@Composable
private fun SharedTasksBoardColumn(
    status: TaskStatus,
    totalCount: Int,
    tasks: List<TaskSummary>,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onOpenTask: ((TaskSummary) -> Unit)?,
    timeContext: RaftTimeContext?,
    onStatusBadgeClick: (TaskSummary, RaftPopoverAnchor) -> Unit,
    onAssigneeBadgeClick: (TaskSummary, RaftPopoverAnchor) -> Unit,
    onLongPressTask: (TaskSummary, RaftPopoverAnchor) -> Unit,
    bottomContentPadding: Dp,
    draftProjection: SharedThreadComposerDraftProjection,
    scrollToTopRequest: Int,
    onReachedEnd: (TaskStatus) -> Unit,
    loading: Boolean = false,
    /** What a card composes beside its assignee chip ([SharedTaskCard]). */
    assigneePicker: @Composable (TaskSummary) -> Unit = {},
    selecting: Boolean = false,
    selectedTaskIds: Set<String> = emptySet(),
    dmPeerNameOf: (ChannelId?) -> String? = { null },
    serverId: String? = null,
    fallbackChannelId: ChannelId? = null,
    allBoardTasks: List<TaskSummary> = emptyList(),
) {
    val columnListState = rememberLazyListState()
    val scrollToTopRequestFence = remember { AppShellScrollToTopRequestFence(scrollToTopRequest) }
    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequestFence.consume(scrollToTopRequest) && !collapsed) {
            columnListState.animateScrollToTopExpressive()
        }
    }
    // Board pagination sentinel (#345): the board has no single list state, so
    // each column reports when its own viewport reaches the end. The host
    // guards with the shared single-flight predicate, so only one request is in
    // flight regardless of how many columns fire.
    LaunchedEffect(columnListState, tasks.size, collapsed) {
        if (collapsed) return@LaunchedEffect
        snapshotFlow { columnListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { lastVisibleIndex ->
                if (lastVisibleIndex >= 0 && lastVisibleIndex >= tasks.lastIndex - SharedTasksLoadMoreThreshold) {
                    onReachedEnd(status)
                }
            }
    }
    // Outer slot spans full LazyRow height so future drag-and-drop drop targets cover the
    // full column height cleanly, while empty and collapsed cards stay compact at the top.
    // Populated expanded columns keep fillMaxHeight so the inner LazyColumn has bounded
    // height and scrolls independently inside the horizontal LazyRow.
    val hasScrollableCards = !collapsed && tasks.isNotEmpty()
    Box(
        modifier =
            Modifier
                .width(SharedTasksBoardColumnWidth)
                .fillMaxHeight()
                .testTag(SharedTasksBoardTags.columnSlot(status)),
        contentAlignment = Alignment.TopStart,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (hasScrollableCards) Modifier.fillMaxHeight() else Modifier)
                    .testTag(SharedTasksBoardTags.columnCard(status)),
            // raft-ui TaskBoardColumn: no frame, a bare heading 8dp over cards 8dp apart.
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BoardSectionHeader(
                status = status,
                count = totalCount,
                collapsed = collapsed,
                onClick = onToggleCollapsed,
                chevronLeading = false,
                horizontalPadding = 0.dp,
            )
            if (!collapsed) {
                if (tasks.isEmpty()) {
                    if (loading) {
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                                    .testTag(SharedTasksBoardTags.columnLoading(status)),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RaftSpinner(
                                size = RaftSpinnerSize.Xs,
                                color = RaftTheme.colors.foregroundHint,
                            )
                            Text(
                                text = stringResource(Res.string.common_loading),
                                style = RaftType.Caption,
                                color = RaftColor.TextMutedGray,
                            )
                        }
                    } else {
                        SharedTasksEmptySectionBox(text = localizedTasksEmptyStatus(status))
                    }
                } else {
                    // Nested LazyColumn inside the outer LazyRow lets each column scroll its
                    // own cards independently — mirrors the React board's per-column overflow.
                    LazyColumn(
                        state = columnListState,
                        modifier = Modifier.fillMaxSize().raftDismissKeyboardOnScroll(),
                        contentPadding = PaddingValues(bottom = bottomContentPadding),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(tasks.size, key = { i -> "board-task-${tasks[i].id.value}" }) { index ->
                            val task = tasks[index]
                            SharedTaskCard(
                                task = task,
                                hasDraft = draftProjection.hasDraftForTask(task),
                                captureLongPressAnchor = !columnListState.isScrollInProgress,
                                timeContext = timeContext,
                                onClick = { onOpenTask?.invoke(task) },
                                onStatusBadgeClick = { anchor -> onStatusBadgeClick(task, anchor) },
                                onAssigneeBadgeClick = { anchor -> onAssigneeBadgeClick(task, anchor) },
                                assigneePicker = { assigneePicker(task) },
                                onLongPress = { anchor -> onLongPressTask(task, anchor) },
                                selecting = selecting,
                                selected = task.id.value in selectedTaskIds,
                                dmPeerName = dmPeerNameOf(task.channelId),
                                serverId = serverId,
                                fallbackChannelId = fallbackChannelId,
                                openAfterTaskNumbers = openTaskAfterNumbers(task, allBoardTasks),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun localizedTasksEmptyStatus(status: TaskStatus): String =
    stringResource(tasksEmptyStatusStringResource(status))

internal fun tasksEmptyStatusStringResource(status: TaskStatus) =
    when (status) {
        TaskStatus.Backlog -> Res.string.tasks_empty_backlog
        TaskStatus.Todo -> Res.string.tasks_empty_todo
        TaskStatus.InProgress -> Res.string.tasks_empty_in_progress
        TaskStatus.InReview -> Res.string.tasks_empty_in_review
        TaskStatus.Done -> Res.string.tasks_empty_done
        TaskStatus.Closed -> Res.string.tasks_empty_closed
        TaskStatus.Unknown -> Res.string.tasks_empty_unknown
    }

/**
 * raft-ui TaskSectionTrigger / TaskBoardColumnTrigger (web TasksPanel `TaskSection` /
 * `TaskBoardColumn`): a 32dp row, `px-2 gap-2`, the status pixel, the label in footnote bold
 * hint ink and the count in mono-meta hint ink. The whole row toggles the section, and the
 * raft-ui chevron (14dp `chevron-down`, hint ink, turned -90° while collapsed) shows that it
 * does: leading in the list (`-order-1`), trailing in a board column (`justify-between`).
 * Without it a collapsed Done read as "Done 1" over nothing to tap.
 */
@Composable
internal fun BoardSectionHeader(
    status: TaskStatus,
    count: Int,
    collapsed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    chevronLeading: Boolean = true,
    horizontalPadding: Dp = 8.dp,
) {
    val colors = RaftAppThemeState.colors
    val toggleStateLabel =
        stringResource(
            if (collapsed) Res.string.common_state_collapsed else Res.string.common_state_expanded
        )
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .raftSlot("task-section-trigger")
                .height(32.dp)
                .raftClickable(
                    onClick = onClick,
                    role = Role.Button,
                    tier = RaftHoverTier.Subtle,
                )
                .semantics { stateDescription = toggleStateLabel }
                .padding(horizontal = horizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (chevronLeading) TaskSectionChevron(collapsed)
        RaftTaskStatusPixel(
            style = status.raftTaskStatusPixelStyle(colors)
        )
        Text(
            text = status.localizedLabel(),
            style = RaftType.SectionLabel,
            color = RaftColor.ForegroundHint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = count.toString(),
            style = SharedTaskMonoMetaStyle,
            color = RaftColor.ForegroundHint,
            maxLines = 1
        )
        if (!chevronLeading) {
            Spacer(Modifier.weight(1f))
            TaskSectionChevron(collapsed)
        }
    }
}

/** raft-ui `chevron` slot rotation: `-rotate-90` while collapsed, `rotate-0` open. */
internal fun taskSectionChevronRotation(collapsed: Boolean): Float = if (collapsed) -90f else 0f

@Composable
private fun TaskSectionChevron(collapsed: Boolean) {
    RaftGlyphIcon(
        RaftGlyph.ChevronDown,
        Modifier.rotate(taskSectionChevronRotation(collapsed)),
        size = 14.dp,
        color = RaftTheme.colors.foregroundHint,
    )
}

/**
 * raft-ui TaskCard (web `task/TaskCard.tsx`): card surface, mono-meta source + number,
 * body-semibold title, callout-muted description, and the status chip in the foot. Android
 * keeps its declared extras (platformDivergences.json): the relative timestamp at the top
 * right and the assignee chip after the status chip.
 */
@Composable
private fun SharedTaskCard(
    modifier: Modifier = Modifier,
    task: TaskSummary,
    hasDraft: Boolean,
    captureLongPressAnchor: Boolean = true,
    timeContext: RaftTimeContext? = null,
    onClick: () -> Unit,
    onStatusBadgeClick: (RaftPopoverAnchor) -> Unit,
    onAssigneeBadgeClick: (RaftPopoverAnchor) -> Unit = {},
    /** Composed beside the assignee chip, in its box: the page's assignee picker hanging from it (a wide window's popover). */
    assigneePicker: @Composable () -> Unit = {},
    onLongPress: (RaftPopoverAnchor) -> Unit,
    selecting: Boolean = false,
    selected: Boolean = false,
    dmPeerName: String? = null,
    serverId: String? = null,
    fallbackChannelId: ChannelId? = null,
    openAfterTaskNumbers: List<Int> = emptyList(),
) {
    // Keep a live card coordinate so long-press conversion remains correct after scrolling.
    val rootAnchor =
        remember(task.id.value) { RaftLiveRootAnchorRef(identity = tasksStatusMenuOwnerIdentity(task.id.value)) }
    val gestureOwner =
        rememberRaftGestureOwner(
            surface = "tasks-card",
            semanticIdentity = task.id.value,
            callbacks =
                SharedTaskCardGestureCallbacks(
                    onClick = onClick,
                    onLongPress = onLongPress,
                    rootAnchor = rootAnchor
                )
        )
    val description = task.description?.takeIf { it.isNotBlank() }
    // The task open beside the list (web TaskCard `current`): the cell's selected fill.
    val current = LocalSharedTasksOpenTaskId.current == task.id.value
    val highlighted = current || selected
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (highlighted) Modifier.semantics { this.selected = true } else Modifier)
            .then(
                if (captureLongPressAnchor) {
                    Modifier.raftCaptureLiveRootAnchor(rootAnchor)
                } else {
                    Modifier
                }
            )
    ) {
        // raft-ui card: container radius, card layer, 1dp hairline; no ink frame or offset shadow.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .raftSlot("task-card")
                .clip(RoundedCornerShape(RaftAppRadius.Container))
                .raftCardSurface(fill = if (highlighted) RaftTheme.colors.fillCellSelected else RaftColor.Card)
                .raftGesturePointerInput(gestureOwner) { owner ->
                    var gesture: RaftGestureSession<SharedTaskCardGestureCallbacks>? = null
                    // tap = open task; long-press = open status menu. Wrapping both in the
                    // same pointer input keeps gesture semantics consistent and avoids
                    // clickable() swallowing the long-press.
                    // raw-click: gesture-owner card (tap opens, long press opens the status menu at the finger).
                    detectTapGestures(
                        onPress = {
                            gesture = owner.beginGesture()
                            tryAwaitRelease()
                        },
                        onTap = {
                            (gesture ?: owner.beginGesture()).currentCallbacksOrNull()?.onClick()
                        },
                        onLongPress = { localOffset ->
                            (gesture ?: owner.beginGesture()).currentCallbacksOrNull()?.let { callbacks ->
                                callbacks.rootAnchor
                                    .resolve(RaftPopoverLocalPoint.Exact(localOffset))
                                    ?.let(callbacks.onLongPress)
                            }
                        }
                    )
                }
                // web card: 1dp hairline + `p-3`; the meta row sits 4dp lower (measured
                // 17dp from the card's top edge to the meta line box).
                .padding(start = 13.dp, end = 13.dp, top = 17.dp, bottom = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (selecting) {
                    RaftCheckboxIndicator(
                        checked = selected,
                        enabled = !task.isLegacy,
                        modifier = Modifier.testTag(SharedTasksBulkTags.RowCheckbox),
                    )
                }
                val effectiveServerId = serverId ?: LocalSharedFollowedTaskUnread.current.serverId
                val resolvedTaskChannelId = (task.channelId ?: fallbackChannelId)?.value
                val isNonDmChannelTask =
                    parseConversationKindOrNull(task.channelType) != ConversationKind.DirectMessage &&
                        !isAgentLoungeSlug(task.channelName)
                val canonicalDisplay =
                    if (isNonDmChannelTask && resolvedTaskChannelId != null) {
                        rememberChannelDisplay(
                            serverId = effectiveServerId,
                            channelId = resolvedTaskChannelId,
                            fallbackName = task.channelName.orEmpty(),
                            fallbackType = task.channelType,
                        )
                    } else {
                        null
                    }
                val sourceTask =
                    if (canonicalDisplay != null && !isAgentLoungeSlug(canonicalDisplay.name)) {
                        val nextName = canonicalDisplay.name.takeIf { it.isNotBlank() } ?: task.channelName
                        if (nextName != task.channelName) task.copy(channelName = nextName) else task
                    } else {
                        task
                    }
                sourceTask.tasksSourceLabel(dmPeerName = dmPeerName)?.takeIf { it.isNotBlank() }?.let { source ->
                    Text(
                        text = source,
                        style = SharedTaskMonoMetaStyle,
                        color = RaftColor.ForegroundHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                task.taskNumber?.let { taskNumber ->
                    Text(
                        text = "#$taskNumber",
                        style = SharedTaskMonoMetaStyle,
                        color = RaftColor.ForegroundHint,
                        maxLines = 1
                    )
                }
                if (openAfterTaskNumbers.isNotEmpty()) {
                    TaskAfterBadge(openAfter = openAfterTaskNumbers)
                }
                if (hasDraft) {
                    RaftLucideIcon(
                        RaftLucideIconName.Pencil,
                        modifier = Modifier.size(13.dp),
                        color = RaftColor.TextMutedGrayArgb
                    )
                }
                Spacer(Modifier.weight(1f))
                task.updatedAtLabel.takeIf { it.isNotBlank() }?.let { updatedAt ->
                    RaftRelativeTimestampText(
                        value = updatedAt,
                        timeContext = timeContext,
                        style = SharedTaskMonoMetaStyle,
                        color = RaftColor.ForegroundHint,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.height(7.dp))
            Text(
                text = task.tasksMeaningfulDisplayTitle(),
                // `text-body` 16/24 at 600 (task titles).
                style = RaftType.ListItem,
                color = RaftColor.TextBlack,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            description?.let { desc ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = desc,
                    style = RaftType.Button.withRaftFontWeight(FontWeight.Normal),
                    color = RaftColor.TextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // web foot: `mt-2` + the chip's `mt-0.5`.
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Status first, at the card's leading edge like web's TaskCard foot; the menu
                // opens from the chip's bottom-left (`dropdownAlign="left"`).
                RaftTaskStatusChip(
                    status = task.status,
                    onClick = onStatusBadgeClick,
                    clickIdentity = tasksStatusChipClickIdentity(task.id.value, task.status),
                    anchorOwnerIdentity = tasksStatusMenuOwnerIdentity(task.id.value)
                )
                // Android-only assignee chip (declared divergence). Task #251: it
                // shrink-wraps its label like Web's InlineBadgeEditor; long display names
                // are capped and ellipsized.
                val assigneeLabel =
                    rememberTaskAssigneeChipOrLegacyLabel(
                        task = task,
                        fallbackName = task.tasksAssigneeDisplayName(),
                        serverId = serverId,
                    ) ?: stringResource(Res.string.tasks_assignee_unassigned)
                // The chip's own box: a picker in place anchors to it.
                Box {
                    RaftAnchoredMetaChip(
                        label = assigneeLabel,
                        iconName = null,
                        color = RaftColor.SurfaceWhite,
                        onClick = onAssigneeBadgeClick,
                        clickIdentity = tasksAssigneeChipClickIdentity(task.id.value),
                        anchorOwnerIdentity = tasksStatusMenuOwnerIdentity(task.id.value),
                        modifier = Modifier.widthIn(max = SharedTaskCardAssigneeChipMaxWidth),
                        trailingIconName = RaftLucideIconName.Pencil,
                        minHeight = RaftTheme.controls.compactHeight,
                        horizontalPadding = 6.dp,
                        verticalPadding = 0.dp,
                        labelFontSize = 12.sp,
                        labelLineHeight = 16.sp,
                        labelFontWeight = FontWeight.SemiBold,
                        borderWidth = RaftAppStroke.Thin,
                        borderColor = RaftColor.BorderHairline,
                        anchorPlacement = RaftAnchorPlacement.BottomEnd
                    )
                    assigneePicker()
                }
                val replyCount = task.taskCardReplyCount()
                RequestTaskReplyCountEffect(
                    serverId = serverId ?: LocalSharedFollowedTaskUnread.current.serverId,
                    channelId = task.channelId ?: fallbackChannelId,
                    taskId = task.id,
                    needed = task.needsConversationReplyCount(),
                )
                val repliesUnread = LocalSharedFollowedTaskUnread.current.rememberShowsConversationUnread(task)
                if (replyCount != null || repliesUnread) {
                    Spacer(Modifier.weight(1f))
                    SharedTaskReplyCount(replyCount ?: 0, repliesUnread)
                }
            }
            val waitingCount = LocalToAnswerWaitingIndex.current.waitingInTask(task)
            if (waitingCount > 0) {
                Spacer(Modifier.height(6.dp))
                WaitingOnYouTag(
                    count = waitingCount,
                    testTag = "message-task-chip-waiting-on-you",
                )
            }
        }
    }
}

/**
 * Task v2: the size of the task's own conversation (web `taskReplyCount.ts` `hasOwnConversation`):
 * only a task with its own conversation and at least one reply; a pre-v2 task talks in its host
 * message's thread. On `detail=summary` board pages (`!conversationDetailsLoaded`), the server
 * omits `conversationChannelId`, so non-legacy Task v2 rows still show their `conversationReplyCount`.
 */
internal fun TaskSummary.taskCardReplyCount(): Int? =
    conversationReplyCount?.takeIf { count ->
        count > 0 && (conversationChannelId != null || (!conversationDetailsLoaded && !isLegacy))
    }

/**
 * Requests a missing `conversationReplyCount` for a visible channel task row (slock#19439).
 *
 * Waits while `liveEpoch == 0L` (offline stand-in before live `canonicalTaskFacts` commit) so
 * stand-in rows do not drop counts or suppress the post-load fetch. Keyed on `(loader, serverId,
 * channelId, taskId, liveEpoch)` while [needed] is true:
 * - Server-omitted rows (deleted/moved) stay quiet because `/reply-counts` hydration does not
 *   bump `liveEpoch`.
 * - Pull-to-refresh, reconnect, and post-join live reloads bump `liveEpoch` for that channel so
 *   rows that hit a transient error or pre-join channel-visibility 404 recover cleanly.
 */
@Composable
internal fun RequestTaskReplyCountEffect(
    serverId: String?,
    channelId: ChannelId?,
    taskId: TaskId,
    needed: Boolean,
) {
    if (!needed) return
    val stores = RaftSharedStoreRegistry.currentOrNull() ?: return
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val cleanChannelId = channelId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val cleanTaskId = taskId.value.trim().takeIf { it.isNotEmpty() } ?: return
    val resolvedChannelId = ChannelId(cleanChannelId)
    val liveEpoch by
        remember(stores.tasksDataStore, cleanServerId, cleanChannelId) {
            stores.tasksDataStore.liveChannelReplyCountEpochFlow(cleanServerId, resolvedChannelId)
        }.collectAsState(
            initial = stores.tasksDataStore.currentLiveChannelReplyCountEpoch(cleanServerId, resolvedChannelId),
        )
    if (liveEpoch <= 0L) return
    val loader = stores.taskReplyCountLoader
    LaunchedEffect(loader, cleanServerId, cleanChannelId, cleanTaskId, liveEpoch) {
        loader.request(cleanServerId, resolvedChannelId, TaskId(cleanTaskId), channelLiveEpoch = liveEpoch)
    }
}

/**
 * The tasks of one rendered task list whose reply count is unknown, by channel, in list order
 * (#proj-mobile:#269). Blank channel or task ids are dropped, as [RequestTaskReplyCountEffect] does.
 */
internal fun taskReplyCountRequestsByChannel(
    tasks: List<Pair<String?, String>>,
): Map<String, List<TaskId>> {
    val byChannel = LinkedHashMap<String, MutableList<TaskId>>()
    tasks.forEach { (channelId, taskId) ->
        val cleanChannelId = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
        val cleanTaskId = taskId.trim().takeIf { it.isNotEmpty() } ?: return@forEach
        val ids = byChannel.getOrPut(cleanChannelId) { mutableListOf() }
        if (ids.none { it.value == cleanTaskId }) ids += TaskId(cleanTaskId)
    }
    return byChannel
}

/**
 * [RequestTaskReplyCountEffect] for a whole rendered task list (the tasks under a message in a
 * channel, DM or thread timeline): one live-epoch collector and one batched request per channel
 * instead of one of each per row (#proj-mobile:#269). [tasks]: (channel id, task id) of the rows
 * actually composed whose count is unknown; folded Done rows are left out until opened. The loader
 * still micro-batches and dedupes across lists.
 */
@Composable
internal fun RequestTaskReplyCountsEffect(
    serverId: String?,
    tasks: List<Pair<String?, String>>,
) {
    if (tasks.isEmpty()) return
    val stores = RaftSharedStoreRegistry.currentOrNull() ?: return
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val requests = remember(tasks) { taskReplyCountRequestsByChannel(tasks) }
    requests.forEach { (channelId, taskIds) ->
        key(channelId) {
            val resolvedChannelId = ChannelId(channelId)
            val liveEpoch by
                remember(stores.tasksDataStore, cleanServerId, channelId) {
                    stores.tasksDataStore.liveChannelReplyCountEpochFlow(cleanServerId, resolvedChannelId)
                }.collectAsState(
                    initial = stores.tasksDataStore.currentLiveChannelReplyCountEpoch(cleanServerId, resolvedChannelId),
                )
            if (liveEpoch > 0L) {
                val loader = stores.taskReplyCountLoader
                LaunchedEffect(loader, cleanServerId, channelId, taskIds, liveEpoch) {
                    loader.request(cleanServerId, resolvedChannelId, taskIds, channelLiveEpoch = liveEpoch)
                }
            }
        }
    }
}

/**
 * web `ReplyCount`: the pink unread pixel while [unread] (a followed conversation with something
 * new, slock #17919), then a 12dp `ThreadIcon` and the count in `text-mono-meta` `foreground-hint`.
 */
@Composable
private fun SharedTaskReplyCount(count: Int, unread: Boolean) {
    val description =
        if (unread || count <= 0) {
            sharedTaskReplyCountDescription(count, unread)
        } else {
            stringResource(Res.string.tasks_reply_count_description, count)
        }
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (unread) SharedTaskUnreadPixel()
        if (count > 0) {
            RaftLucideIcon(RaftLucideIconName.Thread, Modifier.size(12.dp), color = raftArgbHex(RaftColor.ForegroundHint))
            Text(text = count.toString(), style = SharedTaskMonoMetaStyle, color = RaftColor.ForegroundHint, maxLines = 1)
        }
    }
}

/**
 * raft-ui TaskStatusBadge as an editable trigger (web InlineBadgeEditor with `badgeStatus`):
 * a 22dp soft chip in the status `-soft` wash, `px-1.5`, the 9dp status pixel, the label in
 * caption semibold foreground ink and a 12dp chevron. Tapping hands the chip's bottom-left
 * anchor to [onClick] so the status menu drops below it, left-aligned.
 */
@Composable
internal fun RaftTaskStatusChip(
    status: TaskStatus,
    onClick: ((RaftPopoverAnchor) -> Unit)?,
    modifier: Modifier = Modifier,
    clickIdentity: Any? = null,
    anchorOwnerIdentity: Any? = null
) {
    val colors = RaftAppThemeState.colors
    RaftAnchoredMetaChip(
        label = status.localizedLabel(),
        iconName = null,
        color = status.raftTaskStatusSoft(colors),
        onClick = onClick,
        clickIdentity = clickIdentity,
        anchorOwnerIdentity = anchorOwnerIdentity,
        modifier = modifier,
        trailingIconName = RaftLucideIconName.ChevronDown,
        trailingIconSize = 12.dp,
        trailingIconColorArgb = RaftColor.TextBlackArgb,
        // Backlog's chip is outlined (`line-hairline`, no tint); the tinted statuses have no edge.
        borderWidth = if (status.raftTaskStatusOutline(colors) != null) 1.dp else 0.dp,
        borderColor = status.raftTaskStatusOutline(colors),
        minHeight = RaftTheme.controls.compactHeight,
        horizontalPadding = 6.dp,
        verticalPadding = 0.dp,
        labelFontSize = 12.sp,
        labelLineHeight = 16.sp,
        labelFontWeight = FontWeight.SemiBold,
        contentSpacing = 4.dp,
        leadingContent = {
            RaftTaskStatusPixel(
                style = status.raftTaskStatusPixelStyle(colors),
                modifier = Modifier.padding(end = 1.dp)
            )
        },
        anchorPlacement = RaftAnchorPlacement.BottomStart
    )
}

/** `text-mono-meta` 12/16 Space Mono: card meta, timestamps and section counts. */
private val SharedTaskMonoMetaStyle: androidx.compose.ui.text.TextStyle
    get() = RaftType.Caption.copy(fontFamily = RaftMonoFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp)

// not a token: compact status-grouped section rhythm on the fallback Tasks list
private val SharedTasksCompactStatusSectionGap = 20.dp

private data class SharedTaskCardGestureCallbacks(
    val onClick: () -> Unit,
    val onLongPress: (RaftPopoverAnchor) -> Unit,
    val rootAnchor: RaftLiveRootAnchorRef
)

internal fun tasksStatusChipClickIdentity(taskId: String, status: TaskStatus): String =
    "tasks-status:$taskId:${status.name}"

internal fun tasksAssigneeChipClickIdentity(taskId: String): String =
    "tasks-assignee:$taskId"

internal fun tasksStatusMenuOwnerIdentity(taskId: String): String = "task:$taskId"

@Composable
private fun SharedTasksNotice(
    title: String,
    detail: String?,
    modifier: Modifier = Modifier,
    traceId: String? = null,
) {
    // A recoverable failure: the design-system warning banner (raft-ui keeps `destructive`
    // for what cannot be undone).
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftBanner(
            description = detail ?: title,
            status = RaftBannerStatus.Warning,
            modifier = Modifier.fillMaxWidth(),
            title = title.takeIf { detail != null },
            size = RaftBannerSize.Sm
        )
        RaftTraceIdNote(traceId)
    }
}

@Composable
private fun SharedTasksStateBody(
    title: String,
    detail: String?,
    loading: Boolean = false,
    iconName: RaftLucideIconName = RaftLucideIconName.ListTodo,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    traceId: String? = null,
    modifier: Modifier = Modifier,
) {
    if (loading) {
        RaftCenteredLoading(message = title)
        return
    }
    RaftEmptyState(
        title = title,
        modifier = modifier.fillMaxSize(),
        description = detail,
        icon = { RaftContentLucideIcon(iconName, size = RaftEmptyStateDefaults.IconSize) },
        actions =
            if ((actionLabel != null && onAction != null) || raftValidTraceIdOrNull(traceId) != null) {
                {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RaftTraceIdNote(traceId)
                        if (actionLabel != null && onAction != null) {
                            RaftButton(
                                text = actionLabel,
                                onClick = onAction,
                                size = RaftButtonSize.Md,
                            )
                        }
                    }
                }
            } else {
                null
            },
    )
}

@Composable
internal fun TaskStatus.localizedLabel(): String =
    stringResource(
        when (this) {
            TaskStatus.Backlog -> Res.string.tasks_status_backlog
            TaskStatus.Todo -> Res.string.tasks_status_todo
            TaskStatus.InProgress -> Res.string.tasks_status_in_progress
            TaskStatus.InReview -> Res.string.tasks_status_in_review
            TaskStatus.Done -> Res.string.tasks_status_done
            TaskStatus.Closed -> Res.string.tasks_status_closed
            TaskStatus.Unknown -> Res.string.tasks_status_unknown
        }
    )

private val SharedTaskCardAssigneeChipMaxWidth = 160.dp

private val TaskStatus.iconName: RaftLucideIconName
    get() =
        when (this) {
            TaskStatus.Backlog -> RaftLucideIconName.CircleDashed
            TaskStatus.Unknown -> RaftLucideIconName.CircleQuestionMark
            TaskStatus.Todo -> RaftLucideIconName.Circle
            TaskStatus.InProgress -> RaftLucideIconName.Play
            TaskStatus.InReview -> RaftLucideIconName.Eye
            // Registry only ships "circle-check-big"; the smaller variant is not bundled.
            TaskStatus.Done -> RaftLucideIconName.CircleCheckBig
            TaskStatus.Closed -> RaftLucideIconName.Ban
        }

private fun TaskStatus.nextStatus(): TaskStatus =
    when (this) {
        TaskStatus.Backlog, TaskStatus.Unknown -> TaskStatus.Todo
        TaskStatus.Todo -> TaskStatus.InProgress
        TaskStatus.InProgress -> TaskStatus.InReview
        TaskStatus.InReview -> TaskStatus.Done
        TaskStatus.Done -> TaskStatus.Closed
        TaskStatus.Closed -> TaskStatus.Todo
    }

internal fun TaskSummary.tasksMeaningfulDisplayTitle(): String {
    val raw = tasksDisplayTitle()
    val numberLabel = taskNumber?.let { "#$it" } ?: return raw
    return raw.removePrefix(numberLabel).trim().takeIf { it.isNotBlank() } ?: raw
}

internal data class TaskDisplayOrderKey(
    val updatedAt: Long,
    val taskNumber: Int,
    val normalizedTitle: String
)

internal fun TaskSummary.taskDisplayOrderKey(): TaskDisplayOrderKey =
    TaskDisplayOrderKey(
        updatedAt = updatedAtLabel.toTaskSortValue(),
        taskNumber = taskNumber ?: Int.MIN_VALUE,
        normalizedTitle = title.lowercase()
    )

internal fun List<TaskSummary>.sortedByTaskDisplayOrder(
    keyOf: (TaskSummary) -> TaskDisplayOrderKey = TaskSummary::taskDisplayOrderKey
): List<TaskSummary> =
    map { task -> task to keyOf(task) }
        .sortedWith(
            compareByDescending<Pair<TaskSummary, TaskDisplayOrderKey>> { it.second.updatedAt }
                .thenByDescending { it.second.taskNumber }
                .thenBy { it.second.normalizedTitle }
        )
        .map { it.first }

private fun String.toTaskSortValue(): Long {
    val trimmed = trim()
    if (trimmed.isBlank()) return Long.MIN_VALUE
    if (trimmed.all { it.isDigit() }) {
        val value = trimmed.toLongOrNull() ?: return Long.MIN_VALUE
        return when (trimmed.length) {
            10 -> value * 1_000L
            13 -> value
            else -> value
        }
    }
    return Long.MIN_VALUE
}


@Composable
private fun TasksStatusDialog(
    task: TaskSummary,
    updating: Boolean,
    errorCode: String?,
    onDismiss: () -> Unit,
    onSelect: (TaskStatus) -> Unit
) {
    RaftUnifiedDialog(
        title = stringResource(Res.string.tasks_label_status),
        onDismiss = onDismiss,
        dismissEnabled = !updating,
        contentSpacing = RaftAppSpacing.Sm
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
        ) {
            item(key = "status-task-title", contentType = "task_title") {
                Text(
                    text = task.tasksMeaningfulDisplayTitle(),
                    modifier = Modifier.raftCopyable(task.tasksMeaningfulDisplayTitle()),
                    style = RaftType.ButtonBold,
                    color = RaftColor.TextBlack,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            item(key = "status-current", contentType = "current_status") {
                Text(
                    text = stringResource(Res.string.tasks_current_status, task.status.localizedLabel()),
                    style = RaftType.Caption,
                    color = RaftColor.TextBlack.copy(alpha = 0.65f)
                )
            }
            val choices = taskStatusChoices(task.status, v2Task = false)
            items(
                count = choices.size,
                key = { idx -> choices[idx].name },
                contentType = { "status_choice" }
            ) { idx ->
                val status = choices[idx]
                val selected = status == task.status
                // The design-system radio row: the current status is the selected one.
                RaftRadioRow(
                    label = status.localizedLabel(),
                    selected = selected,
                    onClick = { if (!selected) onSelect(status) },
                    enabled = !updating
                )
            }
            errorCode?.takeIf { it.isNotBlank() }?.let { code ->
                item(key = "status-error", contentType = "error") {
                    Text(
                        text = "${stringResource(Res.string.tasks_error_update_status)}: $code",
                        style = RaftType.Caption,
                        color = RaftColor.DangerStrong
                    )
                }
            }
        }
    }
}

@Composable
internal fun TasksCreateDialog(
    loading: Boolean,
    errorCode: String?,
    onDismiss: () -> Unit,
    /**
     * The titles, and the Status field's value: task v2, a task can start in Backlog, Todo or In
     * Progress (web Create Task's Status field; Todo by default).
     */
    onSubmit: (List<String>, TaskStatus?) -> Unit,
) {
    var titles by remember { mutableStateOf(listOf("")) }
    var status by remember { mutableStateOf(DefaultTaskCreateStatus) }
    val anyNonBlank = titles.any { it.isNotBlank() }
    RaftUnifiedDialog(
        title = stringResource(Res.string.tasks_label_new_tasks),
        onDismiss = onDismiss,
        dismissEnabled = !loading,
        dismissOnOutsideTap = false,
        keyboardAvoidanceEnabled = true,
        minWidth = 280.dp,
        maxWidth = 360.dp,
        contentPadding = RaftAppSpacing.Md,
        contentSpacing = RaftAppSpacing.Sm
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
        ) {
            item(key = "create-hint", contentType = "hint") {
                Text(
                    text = stringResource(Res.string.tasks_create_multiple_hint),
                    style = RaftType.Caption,
                    color = RaftColor.TextMutedGray
                )
            }
            items(
                count = titles.size,
                key = { index -> "task-title-$index" },
                contentType = { "task_title_field" }
            ) { index ->
                val value = titles[index]
                val titleEditor =
                    rememberRaftDesignSystemEditor(
                        keyboardOptions = KeyboardOptions.Default,
                        keyboardActions = KeyboardActions.Default,
                        keyboardHeightChange = {},
                        focusRequester = remember { FocusRequester() },
                        autoFocus = index == 0,
                        onFocus = {},
                        onBlur = {}
                    )
                RaftTextField(
                    value = value,
                    onValueChange = { next ->
                        titles = titles.toMutableList().also { it[index] = next }
                    },
                    modifier = Modifier.fillMaxWidth().then(titleEditor.modifier),
                    placeholder = stringResource(Res.string.tasks_label_title),
                    enabled = !loading,
                    keyboardOptions = titleEditor.keyboardOptions
                )
            }
            item(key = "create-add-another", contentType = "add_another") {
                RaftPickerTriggerButton(
                    text = stringResource(Res.string.tasks_action_add_another),
                    onClick = { titles = titles + "" },
                    enabled = !loading,
                    showIndicator = false,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Plus) }
                )
            }
            item(key = "create-status", contentType = "status_field") {
                TaskCreateStatusField(
                    value = status,
                    onValueChange = { status = it },
                    titleCount = titles.count { it.isNotBlank() },
                    enabled = !loading
                )
            }
            errorCode?.takeIf { it.isNotBlank() }?.let { code ->
                item(key = "create-error", contentType = "error") {
                    Text(
                        text = code,
                        style = RaftType.Caption,
                        color = RaftColor.DangerStrong,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        RaftDialogFooter {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                enabled = !loading,
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg
            )
            RaftButton(
                text = if (loading) {
                        stringResource(Res.string.tasks_create_action_creating)
                    } else {
                        stringResource(Res.string.tasks_create_action)
                    },
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Check) },
                enabled = anyNonBlank && !loading,
                onClick = { onSubmit(titles, status) },
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg
            )
        }
    }
}

/** Whether a filter id is one the server's `creator` / `assignee` take (`user:<id>` / `agent:<id>`). */
internal fun String.isTasksQueryIdentity(): Boolean = startsWith("user:") || startsWith("agent:")

/** Test tags of the Tasks page's list (web `tasks-page-*` data-testids). */
internal object SharedTasksQueryListTags {
    const val List = "tasks-page-list"
    fun section(section: TasksQuerySection): String = "tasks-page-section-${section.name.lowercase()}"
    fun sectionCount(section: TasksQuerySection): String = "tasks-page-section-count-${section.name.lowercase()}"
}

/**
 * The Tasks page as a list (web `TasksListView`): Mine in two sections, Assigned and Started by
 * you, each headed with its server total ("No tasks" under an empty one); All as one flat list.
 * The rows are the server's for the query, in its order; an empty narrowed view says no task
 * matches (the toolbar's Clear all and the search's × undo it).
 */
@Composable
private fun SharedTasksQueryList(
    state: TasksQueryState,
    sections: List<TasksQuerySectionRows>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    narrow: Boolean,
    surfaceInset: Dp,
    serverId: String?,
    bottomContentPadding: Dp,
    draftProjection: SharedThreadComposerDraftProjection,
    timeContext: RaftTimeContext?,
    onOpenTask: ((TaskSummary) -> Unit)?,
    onStatusMenu: (TaskSummary, RaftPopoverAnchor) -> Unit,
    onRetry: () -> Unit,
    selecting: Boolean = false,
    selectedTaskIds: Set<String> = emptySet(),
    dmPeerNameOf: (ChannelId?) -> String? = { null },
) {
    val anyRows = sections.any { it.rows.isNotEmpty() }
    val allLoaded = sections.all { it.loaded }
    val error = state.error
    when {
        // Nothing to keep on screen: the failure takes the list's place, with a retry (its trace id is above).
        !anyRows && !allLoaded && error != null ->
            SharedTasksStateBody(
                title = stringResource(Res.string.tasks_error_load),
                detail = null,
                actionLabel = stringResource(Res.string.tasks_error_retry),
                onAction = onRetry
            )
        !anyRows && !allLoaded ->
            SharedTasksStateBody(title = stringResource(Res.string.common_loading), detail = "", loading = true)
        !anyRows && (state.query.narrowed || state.query.scope == TasksPageScope.All) ->
            SharedTasksStateBody(
                title = stringResource(if (state.query.narrowed) Res.string.tasks_no_match else Res.string.tasks_empty),
                detail = null,
                iconName = if (state.query.narrowed) RaftLucideIconName.SearchX else RaftLucideIconName.ListTodo
            )
        else -> {
            val sectioned = state.query.scope == TasksPageScope.Mine
            val allQueryTasks = remember(sections) { sections.flatMap { it.rows } }
            // Web `TasksListView` Mine: its sections `gap-9` apart, at every width.
            val sectionGap = 36.dp
            LazyColumn(
                state = listState,
                // Web `TasksListView` + `COMPACT_LIST_PAGE`: grouped compact rows inset from the safe area.
                modifier =
                    Modifier
                        .fillMaxSize()
                        .raftSafeAreaHorizontalPadding()
                        .raftDismissKeyboardOnScroll()
                        .testTag(SharedTasksQueryListTags.List),
                contentPadding =
                    PaddingValues(
                        start = surfaceInset,
                        top = RaftTheme.sizes.pageTop,
                        end = surfaceInset,
                        bottom = bottomContentPadding
                    ),
            ) {
                sections.forEachIndexed { sectionIndex, section ->
                    if (sectioned) {
                        item(key = "query-header-${section.section.name}") {
                            SharedTasksQuerySectionHeader(
                                section = section,
                                modifier =
                                    Modifier.padding(
                                        top = if (sectionIndex == 0) 0.dp else sectionGap,
                                        bottom = 12.dp
                                    )
                            )
                        }
                    }
                    if (sectioned && section.loaded && section.rows.isEmpty()) {
                        item(key = "query-empty-${section.section.name}") {
                            SharedTasksEmptySectionBox(
                                text = stringResource(Res.string.tasks_section_empty)
                            )
                        }
                    }
                    items(section.rows.size, key = { index -> "query-card-${section.section.name}-${section.rows[index].id.value}" }) { index ->
                        val task = section.rows[index]
                        SharedTasksCompactRow(
                            task = task,
                            variant = SharedTasksCompactRowVariant.Page,
                            narrow = narrow,
                            firstInGroup = index == 0,
                            lastInGroup = index == section.rows.lastIndex,
                            showChannel = true,
                            showStatus = true,
                            // Web `TasksListView`: Assigned section omits assignee (always the viewer).
                            showAssignee = section.section != TasksQuerySection.Assigned,
                            showUnassigned = true,
                            showTime = true,
                            hasDraft = draftProjection.hasDraftForTask(task),
                            surfaceInset = surfaceInset,
                            timeContext = timeContext,
                            viewerId = state.viewerId,
                            serverId = serverId,
                            captureLongPressAnchor = !listState.isScrollInProgress,
                            onClick = { onOpenTask?.invoke(task) },
                            onLongPress = { anchor -> onStatusMenu(task, anchor) },
                            selecting = selecting,
                            selected = task.id.value in selectedTaskIds,
                            dmPeerName = dmPeerNameOf(task.channelId),
                            openAfterTaskNumbers = openTaskAfterNumbers(task, allQueryTasks),
                        )
                    }
                }
            }
        }
    }
}

/**
 * A Mine section's head (web `TasksListView.tsx` `SectionHeading`): `text-subhead font-bold
 * text-foreground` with its server total in `mono-meta` `foreground-hint` (none while searching).
 */
@Composable
private fun SharedTasksQuerySectionHeader(section: TasksQuerySectionRows, modifier: Modifier = Modifier) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { heading() }
                .testTag(SharedTasksQueryListTags.section(section.section)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RaftText(
            text =
                stringResource(
                    if (section.section == TasksQuerySection.Assigned) Res.string.tasks_section_assigned else Res.string.tasks_section_started
                ),
            style = typography.subhead.copy(fontWeight = FontWeight.Bold),
            color = colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        section.total?.let { total ->
            RaftText(
                text = total.toString(),
                style = typography.monoMeta,
                color = colors.foregroundHint,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.testTag(SharedTasksQueryListTags.sectionCount(section.section))
            )
        }
    }
}

/**
 * Resolves each DM channel in [directory] on [serverId] to its peer's name (`@peer` without the
 * leading `@`), preferring the server roster handle (`MemberProfile.handle`, matching web
 * `dm.peerName` in `slock#17709`) and falling back to the local DM row title.
 */
internal fun resolveTaskDmPeerName(
    task: TaskSummary,
    serverId: String?,
    directory: SharedConversationDirectoryState,
    members: List<MemberProfile> = emptyList(),
): String? {
    if (parseConversationKindOrNull(task.channelType) != ConversationKind.DirectMessage) return null
    val channelId = task.channelId ?: return null
    val projection =
        directory.resolve(channelId.value)
            ?.takeIf { (serverId == null || it.serverId == serverId) && it.conversationKind == ConversationKind.DirectMessage }
            ?: return null
    val peerHandle =
        projection.peerIdentity
            ?.memberId
            ?.let { memberId -> members.firstOrNull { it.id == memberId }?.handle?.trim()?.removePrefix("@")?.takeIf(String::isNotEmpty) }
    val peerTitle =
        projection.title
            .trim()
            .removePrefix("@")
            .takeIf { it.isNotEmpty() && it != projection.canonicalChannelId }
    return peerHandle ?: peerTitle
}

internal fun tasksDmPeerNamesByChannelId(
    directory: SharedConversationDirectoryState,
    serverId: String?,
    members: List<MemberProfile>,
): Map<ChannelId, String> {
    val membersById = members.associateBy { it.id }
    val resolved = linkedMapOf<ChannelId, String>()
    directory.projectionsByCanonicalId.values.forEach { projection ->
        if (serverId != null && projection.serverId != serverId) return@forEach
        if (projection.conversationKind != ConversationKind.DirectMessage) return@forEach
        val peerHandle =
            projection.peerIdentity
                ?.memberId
                ?.let { membersById[it]?.handle?.trim()?.removePrefix("@")?.takeIf(String::isNotEmpty) }
        val peerTitle =
            projection.title
                .trim()
                .removePrefix("@")
                .takeIf { it.isNotEmpty() && it != projection.canonicalChannelId }
        val peerName = peerHandle ?: peerTitle ?: return@forEach
        resolved[ChannelId(projection.canonicalChannelId)] = peerName
    }
    return resolved
}

/**
 * Builds the Tasks page "Channels & DMs" filter options (web `ChannelFilterChip`, `slock#17709` /
 * `slock#18141`):
 * - regular/private/joint channels sorted alphabetically first (`#`),
 * - the viewer's own DMs sorted alphabetically by peer (`@peer`),
 * - Agent Lounges carried by loaded [tasks] or active [selectedChannelIds] (when [loungesEnabled]),
 *   named from their agent or reserved `_lounge-...` slug (never raw slug), disambiguating
 *   duplicate labels with the first 4 chars of their channel id.
 */
internal fun tasksQueryChannelFilterOptions(
    directory: SharedConversationDirectoryState,
    serverId: String?,
    members: List<MemberProfile>,
    dmPeerNamesByChannelId: Map<ChannelId, String>,
    tasks: Sequence<TaskSummary>,
    channelsGroupLabel: String? = null,
    dmsGroupLabel: String? = null,
    selectedChannelIds: Set<String> = emptySet(),
    loungesEnabled: Boolean = false,
    knownLounges: Collection<RaftAgentLounge> = emptyList(),
    loungesGroupLabel: String? = null,
    formatLoungeTitle: (String?) -> String = ::agentLoungeTitleNow,
    formatLoungeTwin: (String, String) -> String = ::tasksFilterLoungeTwinNow,
): List<RaftFilterOption> {
    val membersById = members.associateBy { it.id }
    val membersByIdValue = members.associateBy { it.id.value }
    val seenIds = linkedSetOf<String>()
    val channels = mutableListOf<RaftFilterOption>()
    val dms = mutableListOf<RaftFilterOption>()
    val knownLoungeByChannelId = linkedMapOf<String, RaftAgentLounge>()
    knownLounges.forEach { lounge ->
        val id = lounge.channelId.value.trim()
        if (id.isNotEmpty()) knownLoungeByChannelId[id] = lounge
    }
    val directoryLoungeAgentByChannelId = linkedMapOf<String, String>()

    directory.projectionsByCanonicalId.values.forEach { projection ->
        if (serverId != null && projection.serverId != serverId) return@forEach
        when (projection.conversationKind) {
            ConversationKind.Channel,
            ConversationKind.Joint -> {
                val loungeAgentId = projection.loungeAgentId?.trim()?.takeIf { it.isNotEmpty() }
                if (loungeAgentId != null) {
                    directoryLoungeAgentByChannelId[projection.canonicalChannelId] = loungeAgentId
                    return@forEach
                }
                if (
                    knownLoungeByChannelId.containsKey(projection.canonicalChannelId) ||
                    isAgentLoungeSlug(projection.title)
                ) {
                    return@forEach
                }
                if (projection.archived) return@forEach
                val cleanName =
                    projection.title.trim().removePrefix("#").ifBlank { projection.canonicalChannelId }
                if (seenIds.add(projection.canonicalChannelId)) {
                    channels += RaftFilterOption(
                        id = projection.canonicalChannelId,
                        label = cleanName,
                        icon = RaftLucideIconName.Hash,
                        group = channelsGroupLabel,
                    )
                }
            }
            ConversationKind.DirectMessage -> {
                val peerName = dmPeerNamesByChannelId[ChannelId(projection.canonicalChannelId)] ?: return@forEach
                val peerKind =
                    projection.peerIdentity?.kind
                        ?: projection.peerIdentity?.memberId?.let { membersById[it]?.kind }
                if (seenIds.add(projection.canonicalChannelId)) {
                    dms += RaftFilterOption(
                        id = projection.canonicalChannelId,
                        label = dmPeerLabel(peerName),
                        icon = if (peerKind == MemberKind.Agent) RaftLucideIconName.Bot else RaftLucideIconName.CircleUserRound,
                        group = dmsGroupLabel,
                    )
                }
            }
            else -> Unit
        }
    }

    val loungeChannelNames = linkedMapOf<String, String>()
    tasks.forEach { task ->
        val id = task.channelId?.value?.takeIf { it.isNotBlank() } ?: return@forEach
        val rawChannelName = task.channelName?.trim().orEmpty()
        val isKnownLounge =
            knownLoungeByChannelId.containsKey(id) ||
                directoryLoungeAgentByChannelId.containsKey(id) ||
                isAgentLoungeSlug(rawChannelName)
        if (isKnownLounge) {
            if (loungesEnabled && !seenIds.contains(id)) {
                val existing = loungeChannelNames[id]
                if (existing == null || (existing.isBlank() && rawChannelName.isNotBlank())) {
                    loungeChannelNames[id] = rawChannelName
                }
            }
            return@forEach
        }
        if (!seenIds.add(id)) return@forEach
        if (parseConversationKindOrNull(task.channelType) == ConversationKind.DirectMessage) {
            val peer =
                dmPeerNamesByChannelId[ChannelId(id)]
                    ?: rawChannelName.removePrefix("@").removePrefix("#").takeIf { it.isNotBlank() }
                    ?: id
            dms += RaftFilterOption(
                id = id,
                label = dmPeerLabel(peer),
                icon = RaftLucideIconName.CircleUserRound,
                group = dmsGroupLabel,
            )
        } else {
            val cleanName = rawChannelName.removePrefix("#").takeIf { it.isNotBlank() } ?: id
            channels += RaftFilterOption(
                id = id,
                label = cleanName,
                icon = RaftLucideIconName.Hash,
                group = channelsGroupLabel,
            )
        }
    }

    if (loungesEnabled) {
        selectedChannelIds.forEach { selectedId ->
            val id = selectedId.trim()
            if (id.isEmpty() || seenIds.contains(id) || loungeChannelNames.containsKey(id)) return@forEach
            val held = knownLoungeByChannelId[id]
            val dirAgentId = directoryLoungeAgentByChannelId[id]
            if (held != null || dirAgentId != null) {
                loungeChannelNames[id] = held?.channelName.orEmpty()
            }
        }
    }

    val lounges =
        if (!loungesEnabled || loungeChannelNames.isEmpty()) {
            emptyList()
        } else {
            val rawLounges =
                loungeChannelNames.entries.map { (id, rawName) ->
                    val held = knownLoungeByChannelId[id]
                    val slugSource = rawName.ifBlank { held?.channelName.orEmpty() }
                    val slugMatch = loungeSlugAgent(slugSource, members)
                    val agentId =
                        held?.agentId?.takeIf { it.isNotBlank() }
                            ?: directoryLoungeAgentByChannelId[id]
                            ?: slugMatch?.agentId
                    val displayName =
                        agentId?.let { membersByIdValue[it]?.displayName?.trim()?.takeIf(String::isNotEmpty) }
                            ?: held?.displayAgentName
                            ?: slugMatch?.slugName
                    Triple(id, agentId, formatLoungeTitle(displayName))
                }
            val labelCounts = rawLounges.groupingBy { it.third }.eachCount()
            rawLounges
                .map { (id, agentId, baseLabel) ->
                    val label =
                        if ((labelCounts[baseLabel] ?: 0) > 1) {
                            formatLoungeTwin(baseLabel, id.take(4))
                        } else {
                            baseLabel
                        }
                    RaftFilterOption(
                        id = id,
                        label = label,
                        group = loungesGroupLabel,
                        isLounge = true,
                        loungeAgentId = agentId,
                    )
                }
                .sortedWith(compareBy<RaftFilterOption> { it.label.lowercase() }.thenBy { it.id })
        }

    channels.sortWith(compareBy<RaftFilterOption> { it.label.lowercase() }.thenBy { it.id })
    dms.sortWith(compareBy<RaftFilterOption> { it.label.removePrefix("@").lowercase() }.thenBy { it.id })
    return channels + dms + lounges
}
