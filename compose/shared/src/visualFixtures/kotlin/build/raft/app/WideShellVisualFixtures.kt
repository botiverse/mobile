package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.base.BasePager
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Page
import build.raft.app.compat.pager.Pager
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.InboxFilter
import build.raft.app.data.RaftListPaneKind
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.ServerTaskCounts
import build.raft.app.data.ServerTaskMineCounts
import build.raft.app.data.ServerTaskRelation
import build.raft.app.data.SettingsAppearanceSnapshot
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.TasksLaneState
import build.raft.app.data.TasksPageQuery
import build.raft.app.data.TasksPageScope
import build.raft.app.data.TasksQueryState
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksPresentationState
import build.raft.app.data.TasksUiState
import build.raft.app.data.TasksViewMode
import build.raft.app.data.TaskAmendResult
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.parseSharedServerTasksPayload
import build.raft.app.data.summaryCounts
import build.raft.app.data.tasksCountsKey
import build.raft.app.data.tasksQueryLanes
import build.raft.app.data.tasksQueryScopeFilters
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.model.AvatarReference
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.settings.LocalSettingsAppearancePreviewTimeLabel
import build.raft.app.settings.LocalSettingsAppearanceVisualSwitches
import build.raft.app.settings.SettingsAppearanceContent
import build.raft.app.settings.SettingsAppearanceVisualSwitches
import build.raft.app.settings.SettingsDetailShell
import build.raft.app.settings.RaftSettingsSearchContext
import build.raft.app.settings.SettingsNativeDetailPage
import build.raft.app.settings.SettingsSearchHost
import build.raft.app.settings.SettingsWideListDetail
import build.raft.app.settings.appShellSettingsHomePayload
import build.raft.app.settings.iconName
import build.raft.app.settings.observe
import build.raft.app.settings.rememberSettingsSearchState
import build.raft.app.settings.settingsAppearanceShowsModeCard
import build.raft.app.settings.settingsThemeServer
import build.raft.app.shell.LocalRaftAppShellTopBar
import build.raft.app.shell.LocalRaftPaneGridStore
import build.raft.app.shell.LocalRaftSidePanePage
import build.raft.app.shell.RaftAdaptiveListDetailSplit
import build.raft.app.shell.RaftAppShellTopBar
import build.raft.app.shell.RaftAppShellTopBarState
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.RaftListPaneWidths
import build.raft.app.shell.RaftNavigationRailTabBar
import build.raft.app.shell.RaftPaneGridStore
import build.raft.app.shell.RaftRailSidebarToggle
import build.raft.app.shell.RaftSidePanePage
import build.raft.app.shell.appShellCollapsibleColumn
import build.raft.app.shell.raftSidebarToggleShortcutLabel
import build.raft.app.thread.ConversationSideCardsState
import build.raft.app.thread.LocalThreadHeaderMenuEventBus
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadComposerDock
import build.raft.app.thread.ThreadDateDivider
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadHeaderSideCardToggles
import build.raft.app.thread.ThreadHistoryStatusRow
import build.raft.app.thread.ThreadTimelineStart
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.ThreadReplyPageTitle
import build.raft.app.thread.ThreadSplitDetailEdgeInset
import build.raft.app.thread.threadComposerBottomPadding
import build.raft.app.thread.threadHeaderFallbackDisplayModel
import build.raft.app.thread.threadOlderMessagesStatusSpec
import build.raft.app.thread.threadRuleOutset
import build.raft.app.thread.threadTimelineOuterInset
import build.raft.app.thread.key
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.designsystem.components.RaftKeyGlyph
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiDimensionTokens
import kotlin.time.Instant

/**
 * The wide layout's first parity cases (#proj-mobile:#195, headers-and-visual.md): the app shell (top
 * bar, rail, list and detail columns) as a tablet draws it, captured on the Android wide lane
 * (1280x800dp, `wm size 2560x1600`, `wm density 320`, touch). pageData `scene`:
 *  - `activity-task`: Activity (head, toolbar, rows) beside an open task conversation;
 *  - `channel`: the Chat sidebar beside a channel conversation and its composer;
 *  - `channel-thread`: the channel with a thread column beside it;
 *  - `settings`: Settings groups with Appearance open;
 *  - `tasks-task`: the Tasks list with a task open in its column.
 * The production composables with fixture state, no session or network.
 */
@Page(WIDE_SHELL_VISUAL_PAGE, supportInLocal = true)
internal class WideShellVisualFixture : BasePager() {
    override fun willInit() {
        super.willInit()
        setContent { WideShellVisualContent() }
    }
}

internal const val WIDE_SHELL_VISUAL_PAGE = "compose_wide_shell_visual"

@Composable
private fun WideShellVisualContent() {
    val pager = LocalActivity.current.getPager() as Pager
    val scene = remember(pager.pageData.params.toString()) { pager.pageData.params.optString("scene").trim() }
    val grid = remember { RaftPaneGridStore() }
    CompositionLocalProvider(
        LocalRaftAppShellTopBar provides remember { RaftAppShellTopBarState() },
        LocalRaftPaneGridStore provides grid,
        LocalThreadHeaderMenuEventBus provides WideShellQuietEventBus,
        LocalActivityAvatarSource provides visualFixtureAvatarSource,
    ) {
        RaftDesignSystemTheme {
            when (scene) {
                "activity-task" -> WideShellFrame("activity") { WideActivityTask() }
                "channel" -> WideShellFrame("home") { WideChannel(withThread = false) }
                "channel-thread" -> WideShellFrame("home") { WideChannel(withThread = true) }
                "settings" -> WideShellFrame("settings") { WideSettingsAppearance() }
                "tasks-task" -> WideShellFrame("tasks") { WideTasksTask() }
                else -> RaftText("Unknown wide scene: $scene")
            }
        }
    }
}

/** The top bar over the rail and the columns; [selectedTab] is the rail's selected item. */
@Composable
private fun WideShellFrame(selectedTab: String, content: @Composable () -> Unit) {
    val fixture = VisualFixtureData.HomeChannelList
    val servers = listOf(RaftServerSwitcherItem(id = VisualFixtureData.Server.ID, name = fixture.SERVER_NAME, slug = VisualFixtureData.Server.SLUG))
    val topBar = LocalRaftAppShellTopBar.current
    Column(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
        RaftAppShellTopBar(
            currentServer = servers.first(),
            servers = servers,
            serverMenuOpen = false,
            onWorkspaceClick = {},
            onServerPick = {},
            searchLabel = "Search",
            onSearchClick = {},
            // As the shell passes it (SettingsHomePage): Ctrl+K off Apple platforms, as the web shows.
            searchShortcut = RaftKeyGlyph.searchShortcut(apple = false),
            windowWidth = 1280.dp,
            bell = topBar,
        )
        Row(Modifier.weight(1f)) {
            RaftNavigationRailTabBar(
                items =
                    listOf(
                        RaftBottomTabItemPayload("home", "Home", RaftLucideIconName.House, selected = selectedTab == "home"),
                        RaftBottomTabItemPayload("activity", "Activity", RaftLucideIconName.Activity, selected = selectedTab == "activity"),
                        RaftBottomTabItemPayload("tasks", "Tasks", RaftLucideIconName.ListTodo, selected = selectedTab == "tasks"),
                        RaftBottomTabItemPayload("members", "Members", RaftLucideIconName.Users),
                    ),
                onSelect = {},
                modifier = Modifier.fillMaxHeight(),
                bottomItems = listOf(RaftBottomTabItemPayload("settings", "Settings", RaftLucideIconName.Settings, selected = selectedTab == "settings")),
                // Match SettingsHomePage: show Collapse Sidebar on screens with a collapsible list
                // column (Home, Activity, Settings) and omit it on Tasks / Members (#proj-mobile:#495).
                sidebarToggle =
                    appShellCollapsibleColumn(
                        navRailActive = true,
                        selectedTab = selectedTab,
                        selectedHomeDestination = null,
                        railInlineSecondaryDestination = null,
                    )?.let {
                        RaftRailSidebarToggle(
                            hidden = false,
                            onHiddenChange = {},
                            shortcutLabel = raftSidebarToggleShortcutLabel(apple = false),
                        )
                    },
            )
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
        }
    }
}

// ---- Activity + task ------------------------------------------------------------------------

// The rows, counts and clock of the web side of this case: its MainLayout primes Activity with the shared
// activityResultsFixture.json (slock packages/visual-testing/shared; the thread in #design, the
// #android-artifacts channel, the DM with Cindy; 3 conversations, 3 unread) and renders at
// fixtureData.locale's instant, the same rows and clock the phone's Activity fixture ports
// ([homeActivityVisualSnapshot], [homeVisualFixtureTimeContext]). The task open beside it is none of
// the rows, so no row is selected.
private val wideActivity = homeActivityVisualSnapshot

@Composable
private fun WideActivityTask() {
    val activityTaskHead =
        remember {
            RaftTaskColumnHead(
                expanded = false,
                onToggleExpand = null,
                onClose = {},
                taskConversationOnly = true,
            )
        }
    RaftAdaptiveListDetailSplit(
        kind = RaftListPaneKind.List,
        widths = remember { RaftListPaneWidths(store = null) },
        dualPane = true,
        active = true,
        hasSelection = true,
        detailBottomInset = 0.dp,
        listPane = { WideActivityList() },
        detailPane = { modifier ->
            Box(modifier) {
                CompositionLocalProvider(LocalRaftTaskColumnHead provides activityTaskHead) {
                    WideTaskPage()
                }
            }
        },
    )
}

@Composable
private fun WideActivityList() {
    val context =
        ActivityConversationListContext(
            channelSymbolsByChannelId = mapOf("channel-design" to "#", "channel-android" to "#"),
        )
    Column(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
        SharedActivityHeader(
            totalCount = wideActivity.totalCount,
            totalUnreadCount = wideActivity.totalUnreadCount,
            onClose = null,
            topSafeAreaPadding = 0.dp,
            refreshing = false,
            mainTab = true,
        )
        SharedActivityFilterBar(
            selectedFilter = InboxFilter.All,
            totalUnreadCount = wideActivity.totalUnreadCount,
            onFilterSelected = {},
            onMarkAllRead = {},
        )
        // As SharedInboxPanel's list: listTop above the first entry, rows rowGap apart, and the day
        // heading at the rows' content edge (the 4dp top, no gap and 16dp heading inset drew the
        // rows 8dp high and 2dp tighter than the app and the web).
        val rowLayout = activityRowLayout
        Column(
            Modifier.fillMaxWidth().padding(top = rowLayout.listTop),
            verticalArrangement = Arrangement.spacedBy(rowLayout.rowGap),
        ) {
            activityConversationListEntries(wideActivity.items, homeVisualFixtureTimeContext).forEach { entry ->
                if (entry is ActivityConversationListEntry.DayHeading) {
                    ActivityDayHeading(
                        entry.label,
                        first = entry.first,
                        background = RaftColor.SurfaceWhite,
                        horizontalPadding = rowLayout.contentEdge,
                    )
                    return@forEach
                }
                val item = (entry as ActivityConversationListEntry.Row).item
                ActivityConversationListRow(
                    item = item,
                    model = item.activityConversationRowModel(context, InboxFilter.All, visualFixtureSenderProfiles),
                    divider = entry.divider,
                    selected = false,
                    timeContext = homeVisualFixtureTimeContext,
                    agentStatusResolver = EmptyRaftAgentStatusResolver,
                    canMarkDone = true,
                    openGestureKey = item.key,
                    captureMenuAnchor = false,
                    onOpen = {},
                    onOpenMenu = {},
                    modifier = Modifier.fillMaxWidth(),
                    // By touch in the wide layout, every row shows its Mark as Done at rest (web InboxRowDone).
                    onRowDone = {},
                )
            }
        }
    }
}

// ---- Task conversation (Activity's detail and the Tasks column) ------------------------------

private val wide = VisualFixtureData.WideShell

// The `GET /tasks/server` body the web side loads (slock tasksFixture.json), as TasksVisualFixtures reads it.
private val wideTasks: List<TaskSummary> =
    checkNotNull(parseSharedServerTasksPayload(VisualFixtureWire.TASKS)) { "tasksFixture.json does not parse" }.tasks

private val wideOpenTask = checkNotNull(wideTasks.firstOrNull { it.id.value == wide.TASK_ID }) { "wideShell.taskId is not a task" }

private val wideTaskRef = "#${VisualFixtureData.Channels.Design.NAME}:#${wide.TASK_NUMBER}"

@Composable
private fun WideTaskPage() {
    Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        ThreadPageHeader(
            payload =
                RaftThreadScreenPayload(
                    instanceId = "wide-task-conversation",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = RaftTaskConversationChannelKind,
                    status = "content",
                    showModeTabs = false,
                    showSettingsAction = false,
                    showMembersAction = false,
                ),
            headerDisplay =
                ThreadHeaderDisplayModel(
                    title = "$wideTaskRef ${wideOpenTask.title}",
                    subtitle = null,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = RaftTaskConversationChannelKind,
                ),
            applyTopSafeArea = false,
            showBack = false,
            onBack = {},
            onOpenInChannel = {},
            onOpenMemberProfile = {},
            onOpenSearch = {},
            onShowMembers = {},
            onShowSettings = {},
            taskConversationChrome =
                TaskConversationHeaderChrome(
                    ref = wideTaskRef,
                    taskNumber = wide.TASK_NUMBER,
                    status = TaskStatus.InProgress,
                    assigneeName = VisualFixtureData.Agents.Cindy.DISPLAY_NAME,
                    assigneeKind = MemberKind.Agent,
                    summarized = false,
                    followed = true,
                    onToggleHeadFloat = {},
                    onViewInChannel = {},
                    onToggleFollow = {},
                ),
        )
        // A task's conversation reads as replies (ThreadMessagesList: taskConversationSurface). Its first
        // row is the task's head (ThreadMessagesListItems: LocalTaskConversationHeadRow, as ThreadPage
        // provides it for a task conversation at every width), above where the replies begin.
        WideMessages(Modifier.weight(1f).fillMaxWidth(), wideTaskMessages, replies = true, head = { WideTaskHead() })
        WideComposer("Message this task", asTask = false)
    }
}

/**
 * The task's head as ThreadRouteBannerSubtrees draws it in the list's first row
 * ([TaskConversationHeadRoute], [TaskHeadPlacement.FirstRow]): the title, Status, Assignee, Created
 * by and History from the task as the stubs answer it; the channel's members name the people.
 */
@Composable
private fun WideTaskHead() {
    val scrollState = remember { TaskHeadScrollState() }
    // In its row, as ThreadMessagesListItems draws it: the head, its rule across the pane, then
    // `timeline-start` above the notice.
    val row = rememberTaskConversationHeadRow(scrollState) { WideTaskHeadRoute(scrollState) }
    TaskConversationHeadRowContent(row, ruleOutset = threadTimelineOuterInset())
    Spacer(Modifier.height(ThreadTimelineStart))
}

@Composable
private fun WideTaskHeadRoute(scrollState: TaskHeadScrollState) {
    val owner = VisualFixtureData.Humans.Owner
    TaskConversationHeadRoute(
        task = wideOpenTask,
        state = TaskConversationHeaderState(ChannelId(VisualFixtureData.WideShell.TASK_CONVERSATION_ID), lastSeenTask = wideOpenTask),
        details = TaskConversationDetailsState(taskId = wideOpenTask.id),
        statusUpdating = false,
        assigneeCandidates =
            listOf(
                MemberProfile(id = MemberId(owner.ID), displayName = owner.DISPLAY_NAME, handle = owner.HANDLE, kind = MemberKind.Human),
                MemberProfile(
                    id = MemberId(VisualFixtureData.Agents.Cindy.ID),
                    displayName = VisualFixtureData.Agents.Cindy.DISPLAY_NAME,
                    handle = VisualFixtureData.Agents.Cindy.NAME,
                    kind = MemberKind.Agent,
                    avatar = AvatarReference.fromWireValue(VisualFixtureData.Agents.Cindy.AVATAR),
                ),
            ),
        timeContext = homeVisualFixtureTimeContext,
        onUpdateStatus = {},
        onAssign = {},
        onOpenSource = null,
        onOpenEarlierDiscussion = null,
        onAmend = { _, _ -> TaskAmendResult.Saved(wideOpenTask) },
        scrollState = scrollState,
        placement = TaskHeadPlacement.FirstRow,
        viewerUserId = owner.ID,
    )
}

// ---- Channel (and its thread) ---------------------------------------------------------------

/** A `wideShell` message row (fixtureData.json), the web's wideShell.ts maps the same fields. */
private fun wideRow(row: Map<String, Any?>): RaftThreadMessageItem =
    RaftThreadMessageItem(
        id = row["id"] as String,
        authorId = row["authorId"] as String,
        authorName = row["authorName"] as String,
        authorDescription = row["authorDescription"] as String,
        authorKind = if (row["authorKind"] == "agent") "agent" else "human",
        isOwn = row["own"] as Boolean,
        avatarLabel = (row["authorName"] as String).take(1),
        seq = (row["seq"] as Int).toLong(),
        timestampLabel = row["timeLabel"] as String,
        body = row["body"] as String,
    )

private val wideChannelMessages = wide.MESSAGES.map(::wideRow)

private val wideThreadMessages =
    wideChannelMessages.filter { it.id == wide.THREAD_ROOT_ID } + wide.THREAD_MESSAGES.map(::wideRow)

private val wideTaskMessages = wide.TASK_MESSAGES.map(::wideRow)

/** The channel's rows; with its thread open, the root carries the reply count, as on the web. */
private fun wideChannelRows(withThread: Boolean): List<RaftThreadMessageItem> =
    wideChannelMessages.map { row ->
        if (!withThread || row.id != wide.THREAD_ROOT_ID) return@map row
        row.copy(threadChannelId = wide.THREAD_CHANNEL_ID, replyCount = wide.THREAD_MESSAGES.size)
    }

@Composable
private fun WideChannel(withThread: Boolean) {
    val fixture = VisualFixtureData.HomeChannelList
    val servers = listOf(RaftServerSwitcherItem(id = VisualFixtureData.Server.ID, name = fixture.SERVER_NAME, slug = VisualFixtureData.Server.SLUG))
    val channels = remember {
        // The open channel is read, as opening it makes it.
        fixture.CHANNELS.map(::homeChannelListChannel).map { if (it.id == wide.CHANNEL_ID) it.copy(unreadCount = 0) else it }
    }
    val directMessages = remember { fixture.DIRECT_MESSAGES.map(::homeChannelListDirectMessage) }
    val channelName = channels.first { it.id == wide.CHANNEL_ID }.name
    RaftAdaptiveListDetailSplit(
        kind = RaftListPaneKind.Sidebar,
        widths = remember { RaftListPaneWidths(store = null) },
        dualPane = true,
        active = true,
        hasSelection = true,
        detailBottomInset = 0.dp,
        listPane = {
            RaftStructuralHomeShell(
                currentServerName = fixture.SERVER_NAME,
                currentServerId = VisualFixtureData.Server.ID,
                servers = servers,
                channels = channels,
                directMessages = directMessages,
                selectedChannelId = wide.CHANNEL_ID,
                pinnedChannelIds = fixture.PINNED_CHANNEL_IDS,
                savedCount = fixture.SAVED_TOTAL,
                // As the phone Home fixture: web's Drafts row counts the rows flagged `draft`, and production passes the localized labels.
                draftsCount = channels.count { it.hasDraft },
                labels = RaftHomeShellLabels.localized(),
                contentRefreshEnabled = false,
                selectedTabKey = "home",
                showBottomBar = false,
                serverSwitcherInTopBar = true,
                searchAndActivityOnShellNav = true,
                outerPadding = 0.dp,
                applyTopSafeArea = false,
            )
        },
        detailPane = { modifier ->
            Row(modifier) {
                WideConversation(Modifier.weight(1f).fillMaxHeight(), "#$channelName", wideChannelRows(withThread), "Message #$channelName")
                if (withThread) {
                    Box(Modifier.width(RaftAppStroke.Thin).fillMaxHeight().background(RaftTheme.colors.lineSeam))
                    // A side pane's page: its head ends in Close and has no Back (as the shell's thread column).
                    CompositionLocalProvider(LocalRaftSidePanePage provides remember { RaftSidePanePage(depth = 1) {} }) {
                        // The thread's column shares the row with the conversation: its head has Expand
                        // (ThreadPage `raftPaneGridCellExpand(Thread)`, shown with more than one column in the row).
                        WideConversation(
                            Modifier.width(400.dp).fillMaxHeight(),
                            "Thread",
                            wideThreadMessages,
                            "Message thread",
                            sourceThreadId = wide.THREAD_CHANNEL_ID,
                            onToggleFocusMode = {},
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun WideConversation(
    modifier: Modifier,
    title: String,
    messages: List<RaftThreadMessageItem>,
    placeholder: String,
    sourceThreadId: String? = null,
    onToggleFocusMode: (() -> Unit)? = null,
) {
    val thread = sourceThreadId != null
    val payload =
        remember(title, sourceThreadId) {
            RaftThreadScreenPayload(
                instanceId = "wide-${sourceThreadId ?: wide.CHANNEL_ID}",
                sourceThreadId = sourceThreadId ?: wide.CHANNEL_ID,
                title = title,
                subtitle = if (thread) "#${VisualFixtureData.HomeChannelList.Channels1.NAME}" else wide.CHANNEL_DESCRIPTION,
                status = "content",
                surfaceKind = if (thread) RaftThreadSurfaceKind.ReplyThread else RaftThreadSurfaceKind.Channel,
                selectedTab = "chat",
                // As the route builds it (ThreadRoutePayload): a reply thread has no mode tabs.
                showModeTabs = !thread,
                showSettingsAction = !thread,
                showMembersAction = !thread,
                membersCount = 6,
                showOpenInChannelAction = false,
            )
        }
    Column(modifier.background(RaftColor.SurfaceWhite)) {
        ThreadPageHeader(
            payload = payload,
            // As ThreadPageContent passes them: a reply thread's head names its channel from the
            // directory (threadHeaderDisplayModelFromDirectory: "#announcements") and counts its
            // replies (threadHeaderReplyCount), "#announcements · 2 replies" under "Thread".
            headerDisplay =
                if (thread) {
                    ThreadHeaderDisplayModel(
                        title = ThreadReplyPageTitle,
                        subtitle = "#${VisualFixtureData.HomeChannelList.Channels1.NAME}",
                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                        channelKind = payload.channelKind,
                    )
                } else {
                    payload.threadHeaderFallbackDisplayModel()
                },
            originReplyCount = if (thread) messages.size - 1 else null,
            applyTopSafeArea = false,
            // The detail pane of the split, beside the sidebar: no Back (as ThreadPageContent).
            showBack = false,
            onBack = {},
            onOpenInChannel = {},
            onOpenMemberProfile = {},
            onOpenSearch = {},
            onShowMembers = {},
            onShowSettings = {},
            onToggleFocusMode = onToggleFocusMode,
            focusModeActive = false,
            // Task v2's Tasks / Files card toggles, as ThreadPageContent passes them where the page has
            // mode tabs (conversationSideCardsEnabled); Tasks as the channel has tasks (As task), none open.
            sideCardToggles =
                if (thread) {
                    null
                } else {
                    ThreadHeaderSideCardToggles(tasksAvailable = true, cards = ConversationSideCardsState(), onToggle = {})
                },
        )
        // A short channel stands on its composer, under the date it starts with; a thread starts at the top,
        // its root as the list's origin row.
        WideMessages(
            Modifier.weight(1f).fillMaxWidth(),
            messages,
            dateLabel = "Today".takeUnless { thread },
            replies = thread,
            originRows = if (thread) 1 else 0,
        )
        WideComposer(placeholder, asTask = !thread)
    }
}

@Composable
private fun WideMessages(
    modifier: Modifier,
    messages: List<RaftThreadMessageItem>,
    dateLabel: String? = null,
    replies: Boolean = false,
    originRows: Int = 0,
    head: (@Composable () -> Unit)? = null,
) {
    // ThreadMessagesList's history boundary row: the whole history is shown, so it says where the
    // conversation (or the replies) begins, after the origin row and above the first message.
    val beginning = threadOlderMessagesStatusSpec(canLoadMoreBefore = false, replyThread = replies)
    val outerInset = threadTimelineOuterInset()
    Column(
        // The timeline's side inset as ThreadMessagesList's contentPadding sets it; a reply
        // thread's parent starts `timeline-start` below the header, ends `timeline-end` above a
        // full-pane rule, and puts `timeline-start` + `TIMELINE_NOTICE_ROW` above its boundary notice.
        modifier
            .background(RaftColor.Canvas)
            .padding(top = if (originRows > 0) ThreadTimelineStart else RaftAppSpacing.Sm)
            .padding(horizontal = outerInset),
        verticalArrangement = if (dateLabel != null) Arrangement.Bottom else Arrangement.Top,
    ) {
        head?.invoke()
        if (originRows == 0) beginning?.let { ThreadHistoryStatusRow(it, loadingRevealDelayMs = 0L, timelineNotice = head != null) }
        dateLabel?.let { ThreadDateDivider(it) }
        messages.forEachIndexed { index, message ->
            if (originRows > 0 && index == originRows) {
                Spacer(Modifier.height(RaftUiDimensionTokens.Compact.spacingTimelineEnd))
                RaftSeparator(Modifier.threadRuleOutset(outerInset))
                Spacer(Modifier.height(ThreadTimelineStart))
                beginning?.let { ThreadHistoryStatusRow(it, loadingRevealDelayMs = 0L, timelineNotice = true) }
            }
            ThreadMessageCard(
                message = message,
                messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                isMarkdownTagValid = { false },
                timestampLabel = message.timestampLabel,
                onShowActions = {},
                onOpenMember = {},
                onOpenThread = {},
                onOpenTask = {},
                onOpenTaskStatusMenu = {},
                onToggleReaction = {},
                onOpenAttachment = {},
                onOpenMarkdownTag = { _, _ -> },
                onOpenMarkdownUrl = {},
            )
        }
    }
}

@Composable
private fun WideComposer(placeholder: String, asTask: Boolean) {
    // Every conversation here is a split's pane: the dock's edges as ThreadPageContent sets them there,
    // and the bottom as the route's (no content padding; the resting threadComposerBottomPadding under it).
    // The route's conversation column holds the composer's Expand state (ThreadRouteSupport), so a
    // wide window's composer shows Expand before Send (web ComposerExpandButton).
    val expandState = remember { ThreadComposerExpandState() }
    CompositionLocalProvider(LocalThreadComposerExpandState provides expandState) {
        ThreadComposerDock(
            edgePadding = ThreadSplitDetailEdgeInset,
            composerModifier = Modifier.padding(bottom = threadComposerBottomPadding(keyboardInsetDp = 0f, bottomSafeArea = 0.dp)),
        ) {
            ThreadComposerContent(
                payload = RaftThreadComposerPayload(instanceId = "wide-composer", placeholder = placeholder, showAsTaskToggle = asTask),
                onEvent = { _, _, _, _ -> },
                attachmentPreviewEnabled = false,
                contentPaddingBottom = 0.dp,
            )
        }
    }
}

// ---- Settings -------------------------------------------------------------------------------

@Composable
private fun WideSettingsAppearance() {
    // Signed in on the open server, as the app always is here: the list's "On <server>" group (Theme,
    // Notifications, App authorizations) and Appearance's "Theme on <server>" row instead of its own
    // Light / Dark card (settingsAppearanceShowsModeCard) come from the session's current server.
    val session = wideSettingsSession
    SettingsWideListDetail(
        payload = appShellSettingsHomePayload(session = session, imBridgesEnabled = false, billingOpensExternally = false, serverRole = "owner"),
        widths = remember { RaftListPaneWidths(store = null) },
        active = true,
        picked = SettingsNativeDetailPage.Appearance.key,
        onPick = {},
        onBackToDefault = {},
        detailBottomInset = 0.dp,
        bottomContentPadding = 0.dp,
        // Search settings on top of the list, as SettingsHomePage passes it: an empty field, nothing searched.
        search =
            SettingsSearchHost(
                state = rememberSettingsSearchState(VisualFixtureData.Server.ID),
                context = RaftSettingsSearchContext(rowKeys = emptyList(), role = "owner"),
                serverName = VisualFixtureData.HomeChannelList.SERVER_NAME,
                active = true,
                onOpen = {},
                onSearchEverywhere = {},
            ),
        detailPane = { _, modifier ->
            Box(modifier) {
                SettingsDetailShell(title = "Appearance", subtitle = "", iconName = RaftLucideIconName.Type, onBack = {}) {
                    CompositionLocalProvider(
                        LocalSettingsAppearancePreviewTimeLabel provides "20:30",
                        LocalSettingsAppearanceVisualSwitches provides
                            SettingsAppearanceVisualSwitches(
                                showLiveAgentActivity = true,
                                showAgentModelName = true,
                                showSenderDescription = true,
                                hideEmptySidebarSections = false,
                                showAppOnlyRows = false,
                            ),
                    ) {
                        SettingsAppearanceContent(
                            state = ScreenLoadState.Content(SettingsAppearanceSnapshot()),
                            actionState = null,
                            fontSizeDraft = "md",
                            bottomContentPadding = 0.dp,
                            onFontSizeDraftChange = {},
                            onSave = {},
                            onRetry = {},
                            showModeCard = settingsAppearanceShowsModeCard(session),
                            themeServerName = session.settingsThemeServer()?.name,
                        )
                    }
                }
            }
        },
    )
}

/** The owner signed in on the fixture's server (its name and slug as the sidebar's). */
private val wideSettingsSession =
    StoredAuthSession(
        user =
            StoredAuthUser(
                id = VisualFixtureData.Humans.Owner.ID,
                email = "artin@raft.build",
                displayName = VisualFixtureData.Humans.Owner.DISPLAY_NAME,
            ),
        accessToken = "visual-access-token",
        refreshToken = "visual-refresh-token",
        selectedServerId = VisualFixtureData.Server.ID,
        selectedServerSlug = VisualFixtureData.Server.SLUG,
        servers =
            listOf(
                StoredAuthServer(
                    id = VisualFixtureData.Server.ID,
                    name = VisualFixtureData.HomeChannelList.SERVER_NAME,
                    slug = VisualFixtureData.Server.SLUG,
                    role = "owner",
                ),
            ),
    )

// ---- Tasks + task ---------------------------------------------------------------------------

@Composable
private fun WideTasksTask() {
    RaftTasksTaskColumnLayout(
        open = true,
        expanded = false,
        active = true,
        onToggleExpand = {},
        onClose = {},
        onBack = {},
        modifier = Modifier.fillMaxSize().background(RaftColor.Canvas),
        task = { WideTaskPage() },
    ) {
        CompositionLocalProvider(LocalSharedTasksOpenTaskId provides wideOpenTask.id.value) {
            // As SettingsHomePage's SharedTasksScreen: the server query (Mine / All, search, filters, sort)
            // and the page's New task.
            SharedTasksPanel(
                state = TasksUiState(loadState = ScreenLoadState.Content(TasksContent(summaryCounts = wideTasks.summaryCounts(), tasks = wideTasks))),
                onIntent = {},
                timeContext = homeVisualFixtureTimeContext,
                initialPresentationOverride = TasksPresentationState.Default.copy(selectedMode = TasksViewMode.List),
                query = SharedTasksQueryBinding(wideTasksQueryState) {},
                onGlobalNewTask = {},
            )
        }
    }
}

/**
 * The Tasks page's query as it lands from the web side's stubs (react-provider.spec.ts): Mine, the
 * default scope, read by the owner; every lane's `GET /tasks/server` answers tasksFixture.json (each
 * lane keeps the rows that match it, as the store does), and the counts are those
 * `wideShellTaskCounts` answers, by section for Mine's lanes.
 */
private val wideTasksQueryState: TasksQueryState =
    run {
        val viewer = VisualFixtureData.Humans.Owner.ID
        val query = TasksPageQuery(scope = TasksPageScope.Mine)
        // The store's own bound: a day before the page's clock, to the minute (SharedTasksQueryStore.doneSinceNow).
        val doneSince = Instant.fromEpochMilliseconds((VisualFixtureData.Locale.NOW_EPOCH_MILLIS - 86_400_000L) / 60_000L * 60_000L).toString()
        val lanes = tasksQueryLanes(query, doneSince = doneSince)
        val ids = wideTasks.map { it.id.value }
        val keys = wideTasks.associate { it.id.value to (it.activityAt ?: it.updatedAtLabel) }
        // The stub's columns are the rows' raw statuses: its `in_review` is no board column, so the app
        // (parseSharedServerTaskCounts) reads none for it, as the web does.
        fun statusCounts(tasks: List<TaskSummary>): Map<TaskStatus, Int> =
            tasks.filter { it.status != TaskStatus.InReview }.groupingBy { it.status }.eachCount()
        val assigned = wideTasks.filter { it.assignee?.kind == MemberKind.Human && it.assignee?.id?.value == viewer }
        val created = wideTasks.filter { it.creator?.kind == MemberKind.Human && it.creator?.id?.value == viewer && it !in assigned }
        val relations = mapOf(ServerTaskRelation.AssignedToMe to assigned.size, ServerTaskRelation.CreatedByMe to created.size, ServerTaskRelation.FromMyMessage to 0)
        val laneTasks =
            mapOf(
                ServerTaskRelation.AssignedToMe to assigned.filter { it.status != TaskStatus.Done && it.status != TaskStatus.Closed },
                ServerTaskRelation.CreatedByMe to created.filter { it.status != TaskStatus.Closed },
                ServerTaskRelation.FromMyMessage to emptyList(),
            )
        TasksQueryState(
            query = query,
            started = true,
            viewerId = viewer,
            doneSince = doneSince,
            lanes = lanes,
            laneStates = lanes.associate { it.key to TasksLaneState(ids = ids, keys = keys, loaded = true) },
            tasks = wideTasks.associateBy { it.id.value },
            counts =
                lanes.associate { lane ->
                    lane.key to ServerTaskCounts(statuses = statusCounts(lane.filters.relation?.let { laneTasks[it] }.orEmpty()), relations = relations)
                } +
                    (
                        tasksCountsKey(tasksQueryScopeFilters(doneSince)) to
                            ServerTaskCounts(
                                statuses = statusCounts(wideTasks),
                                relations = relations,
                                mine = ServerTaskMineCounts(assigned = laneTasks.getValue(ServerTaskRelation.AssignedToMe).size, created = laneTasks.getValue(ServerTaskRelation.CreatedByMe).size, fromMyMessage = 0),
                            )
                    ),
        )
    }

/** The More menu's bus: nothing is opened in a still capture. */
private object WideShellQuietEventBus : build.raft.app.data.RaftEventBus {
    override fun observe(eventName: String, crossProcess: Boolean, listener: (kotlinx.serialization.json.JsonObject?) -> Unit) =
        build.raft.app.data.RealtimeSubscription {}

    override fun post(eventName: String, eventData: kotlinx.serialization.json.JsonObject, crossProcess: Boolean, source: String) = Unit
}
