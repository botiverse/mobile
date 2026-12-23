package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.RaftAppUpdateCoordinator
import build.raft.app.data.RaftAppUpdatePromptStore
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.SharedActivityState
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedSettingsUpdateCheckSnapshot
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.settings.RaftSettingsHomePayload
import build.raft.app.settings.SettingsDetailShell
import build.raft.app.settings.SettingsHomeContent
import build.raft.app.settings.SettingsHomePageLinkPayload
import build.raft.app.settings.SharedHomeSearchPanel
import build.raft.app.shell.RaftAppShellNetworkStatus
import build.raft.app.shell.RaftAppShellScope
import build.raft.app.shell.RaftAppShellSurface
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.appShellTabIcon
import build.raft.app.thread.LocalThreadHeaderMenuEventBus
import kotlinx.serialization.json.JsonObject

/** The pages [UpdateNoticeShell] shows: the main tabs, then pages that are not a tab's root. */
internal enum class UpdateNoticePage { Home, Activity, Tasks, Search, Settings, Chat, SettingsDetail }

internal const val UPDATE_NOTICE_NOW_MS = 1_795_514_400_000L

internal fun updateNoticeCoordinator(
    transactionState: SharedSettingsUpdateTransactionState = SharedSettingsUpdateTransactionState.Idle,
): RaftAppUpdateCoordinator =
    RaftAppUpdateCoordinator(
        store = RaftAppUpdatePromptStore(InMemoryRaftKeyValueStore()),
        now = { UPDATE_NOTICE_NOW_MS },
    ).apply { publishSnapshot(updateNoticeSnapshot(transactionState)) }

internal fun updateNoticeSnapshot(transactionState: SharedSettingsUpdateTransactionState) =
    SharedSettingsUpdateCheckSnapshot(
        supported = true,
        updateAvailable = true,
        currentVersionLabel = "1.44.0",
        currentVersionCode = 14_400_000L,
        latestVersionLabel = "1.45.0",
        latestVersionCode = 14_500_000L,
        transactionState = transactionState,
    )

private object UpdateNoticeQuietEventBus : RaftEventBus {
    override fun observe(eventName: String, crossProcess: Boolean, listener: (JsonObject?) -> Unit) = RealtimeSubscription {}

    override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
}

/** The real app shell around [page] on a phone: no top bar, the bottom bar shown. */
@Composable
internal fun UpdateNoticeShell(
    page: UpdateNoticePage,
    coordinator: RaftAppUpdateCoordinator,
    networkStatus: RaftAppShellNetworkStatus = RaftAppShellNetworkStatus.Online,
    topNavigation: (@Composable () -> Unit)? = null,
    backgroundKillNotice: (@Composable () -> Unit)? = null,
    onOpenAppUpdate: () -> Unit = {},
) {
    val pager =
        remember {
            object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
        }
    CompositionLocalProvider(
        LocalActivity provides RaftPageActivity(pager),
        LocalThreadHeaderMenuEventBus provides UpdateNoticeQuietEventBus,
        LocalRaftTimeContextProvider provides RaftTimeContextProvider(updateNoticeTime),
    ) {
        RaftDesignSystemTheme(forceDark = false, shortHead = false) {
            RaftAppShellSurface(
                shellScope =
                    RaftAppShellScope(
                        topSafeArea = 0.dp,
                        bottomSafeArea = 0.dp,
                        bottomTabBarContentInset = 72.dp,
                        bottomTabBarOverlaysContent = false,
                    ),
                bottomTabs =
                    listOf("home" to "Home", "activity" to "Activity", "tasks" to "Tasks", "search" to "Search").map { (key, label) ->
                        RaftBottomTabItemPayload(
                            key = key,
                            label = label,
                            iconName = appShellTabIcon(key),
                            selected = page.name.lowercase() == key,
                        )
                    },
                onBottomTabSelected = {},
                networkStatus = networkStatus,
                showBottomTabs = page <= UpdateNoticePage.Search,
                topNavigation = topNavigation,
                topNoticeBanner = backgroundKillNotice,
                onOpenAppUpdate = onOpenAppUpdate,
                appUpdateCoordinator = coordinator,
            ) {
                UpdateNoticePageContent(page)
            }
        }
    }
}

@Composable
internal fun UpdateNoticePageContent(page: UpdateNoticePage) {
    when (page) {
        UpdateNoticePage.Home -> SamplePhoneHome(topSafeArea = 0.dp, showBottomBar = false)
        UpdateNoticePage.Activity ->
            SharedHomeActivityScreen(
                state = SharedActivityState(snapshot = updateNoticeInbox, loaded = true),
                onIntent = {},
                onOpenItem = {},
                includeTopSafeArea = false,
                timeContext = updateNoticeTime,
                foregroundEpoch = 0L,
                mainTab = true,
            )
        UpdateNoticePage.Tasks -> RaftMainTabPageHeader(title = "Tasks")
        UpdateNoticePage.Search ->
            SharedHomeSearchPanel(
                state = SharedHomeSearchPanelState(),
                homeState = SharedHomeState(),
                onIntent = {},
                showCloseButton = false,
                tabHead = true,
                includeTopSafeArea = false,
                onOpenItem = {},
                onOpenEntity = {},
                bottomContentPadding = 0.dp,
            )
        UpdateNoticePage.Settings ->
            SettingsHomeContent(
                payload =
                    RaftSettingsHomePayload(
                        title = "Settings",
                        items =
                            listOf(
                                SettingsHomePageLinkPayload("account", "Account", iconName = RaftLucideIconName.User, value = "Ada", section = "Personal"),
                                SettingsHomePageLinkPayload("appearance", "Appearance", iconName = RaftLucideIconName.Type, section = "Personal"),
                                SettingsHomePageLinkPayload("notifications", "Notifications", iconName = RaftLucideIconName.Bell, section = "Personal"),
                                SettingsHomePageLinkPayload("server", "Server", iconName = RaftLucideIconName.Building2, value = "Owner", section = "Workspace"),
                                SettingsHomePageLinkPayload("about", "About", iconName = RaftLucideIconName.BadgeInfo, section = "About", attentionDot = true),
                            ),
                    ),
                applyTopSafeArea = false,
                // The phone opens Settings from the server panel, so its head has Back.
                onBack = {},
                onSelect = {},
            )
        UpdateNoticePage.Chat -> SamplePhoneChannel(applyTopSafeArea = false)
        UpdateNoticePage.SettingsDetail -> SettingsDetailShell(title = "About", subtitle = "", onBack = {}) {}
    }
}

private val updateNoticeTime =
    RaftTimeContext(
        localOffsetMinutes = 0,
        todayEpochDay = raftEpochDayForDate(2026, 11, 24),
        nowEpochMillis = UPDATE_NOTICE_NOW_MS,
    )

private val updateNoticeInbox =
    InboxSnapshot(
        server = ServerSummary(id = ServerId("s1"), name = "Botiverse"),
        items =
            listOf(
                updateNoticeRow("proj-mobile", "Ada", "The new build is on the alpha channel.", "2026-11-24T09:40:00Z", unread = 3),
                updateNoticeRow("design", "Lagoon", "Posted the header spacing for review.", "2026-11-24T08:15:00Z", unread = 1),
                updateNoticeRow("general", "Remy", "Lunch at noon?", "2026-11-23T11:30:00Z", unread = 0),
            ),
        totalCount = 3,
        totalUnreadCount = 4,
        hasMore = false,
    )

private fun updateNoticeRow(channel: String, sender: String, preview: String, at: String, unread: Int) =
    InboxItem(
        key = "channel-$channel",
        kind = InboxItemKind.Channel,
        channelId = ChannelId("c-$channel"),
        channelName = channel,
        unreadCount = unread,
        lastMessageId = MessageId("m-$channel"),
        lastMessagePreview = preview,
        lastMessageAt = at,
        lastMessageSenderName = sender,
        lastMessageSenderId = "u-$sender",
        lastMessageSenderKind = MemberKind.Human,
    )
