package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.ProcessRaftHostNetworkState
import build.raft.app.data.SharedActivityState
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.TaskStatus
import build.raft.app.resources.StringDesc
import build.raft.app.shell.LocalRaftAppShellTopBar
import build.raft.app.shell.LocalRaftHeaderStatusShowDelayOverride
import build.raft.app.shell.RaftAppShellTopBar
import build.raft.app.shell.RaftAppShellTopBarState
import build.raft.app.shell.rememberRaftHeaderSyncStatusUi
import build.raft.app.thread.LocalThreadHeaderCatchUpFlow
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.rememberThreadHeaderSyncStatusUi
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftFonts
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Wired Telegram-style header connection / sync status screenshots (#proj-mobile:#653):
 * - Home phone (`en` light + `zh` dark): workspace name replaced by `"Connecting…"` with the chevron right after it.
 * - Activity (`en` light): `"Updating…"` during catch-up while preserving the unread subtitle.
 * - Channel thread (`en` light): `"Connecting…"` in place of `#engineering`.
 * - Task conversation bar (`en` light, desktop wide fine-pointer): `FirstBaseline`-aligned `"Updating…"` beside `#engineering:#7`.
 * - Wide top bar (`en` light): workspace button `"Connecting…"` + chevron beside the workspace strip and search trigger.
 *
 * Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeaderSyncStatusScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        ProcessRaftHostNetworkState.resetForTests()
        ProcessRaftSocketDowntime.resetForTests()
    }

    @AfterTest
    fun tearDown() {
        ProcessRaftHostNetworkState.resetForTests()
        ProcessRaftSocketDowntime.resetForTests()
        StringDesc.localeType = previousLocale
    }

    private fun testPager(): Pager =
        object : Pager() {}.apply {
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
        }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h160dp-xxhdpi")
    fun homePhoneConnectingEnLight() {
        ProcessRaftSocketDowntime.noteNotConnected("srv-1")
        captureHomePhone("header.sync-status.home-phone", RaftAppAppearance.Light)
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h160dp-xxhdpi")
    fun homePhoneConnectingZhDark() {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        ProcessRaftSocketDowntime.noteNotConnected("srv-1")
        captureHomePhone("header.sync-status.home-phone.zh.dark", RaftAppAppearance.Dark)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h160dp-xxhdpi")
    fun activityUpdatingEnLight() {
        val snapshot =
            InboxSnapshot(
                server = ServerSummary(ServerId("srv-1"), "Botiverse"),
                items =
                    listOf(
                        InboxItem(
                            key = "channel:engineering",
                            kind = InboxItemKind.Channel,
                            channelId = ChannelId("engineering"),
                            channelName = "engineering",
                            channelKind = ConversationKind.Channel,
                            unreadCount = 2,
                        )
                    ),
                totalCount = 1,
                totalUnreadCount = 2,
            )
        val state =
            SharedActivityState(
                ownerServerId = "srv-1",
                selectedFilter = InboxFilter.All,
                snapshot = snapshot,
                loaded = true,
                catchUpRefreshing = true,
            )
        RaftRobolectricScreenshot.capture(
            name = "header.sync-status.activity",
            appearance = RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager = remember { testPager() }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftHeaderStatusShowDelayOverride provides 0L,
            ) {
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    Box(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                        SharedHomeActivityScreen(
                            state = state,
                            onIntent = {},
                            onOpenItem = {},
                            includeTopSafeArea = false,
                            foregroundEpoch = 0L,
                            mainTab = true,
                        )
                    }
                }
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h96dp-xxhdpi")
    fun channelThreadConnectingEnLight() {
        ProcessRaftSocketDowntime.noteNotConnected("srv-1")
        val payload =
            RaftThreadScreenPayload(
                title = "engineering",
                subtitle = "Mobile & platform engineering",
                status = "content",
            )
        RaftRobolectricScreenshot.capture(
            name = "header.sync-status.channel-thread",
            appearance = RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager = remember { testPager() }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftHeaderStatusShowDelayOverride provides 0L,
            ) {
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    Box(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                        val statusUi = rememberThreadHeaderSyncStatusUi(serverId = "srv-1")
                        ThreadPageHeader(
                            payload = payload,
                            headerDisplay =
                                ThreadHeaderDisplayModel(
                                    title = "engineering",
                                    subtitle = "Mobile & platform engineering",
                                    surfaceKind = RaftThreadSurfaceKind.Channel,
                                    channelKind = "public",
                                ),
                            headerStatus = statusUi.text,
                            headerStatusShowDelayMillis = statusUi.showDelayMillis,
                            applyTopSafeArea = false,
                            showBack = true,
                            onBack = {},
                            onOpenInChannel = {},
                            onOpenMemberProfile = {},
                            onOpenSearch = {},
                            onShowMembers = {},
                            onShowSettings = {},
                        )
                    }
                }
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w840dp-h96dp-xxhdpi")
    fun taskConversationBarBaselineAlignedUpdatingEnLight() {
        val catchUpFlow = MutableStateFlow(true)
        val payload =
            RaftThreadScreenPayload(
                title = "Task #7",
                status = "content",
            )
        val taskChrome =
            TaskConversationHeaderChrome(
                ref = "#engineering:#7",
                taskNumber = 7,
                status = TaskStatus.InProgress,
                assigneeName = "Reef",
                assigneeKind = MemberKind.Agent,
                summarized = false,
                followed = true,
                onToggleHeadFloat = {},
                onViewInChannel = {},
                onToggleFollow = {},
            )
        RaftRobolectricScreenshot.capture(
            name = "header.sync-status.task-bar",
            appearance = RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager = remember { testPager() }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadHeaderCatchUpFlow provides catchUpFlow,
                LocalRaftHeaderStatusShowDelayOverride provides 0L,
            ) {
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    val fonts =
                        remember {
                            RaftFonts(
                                sans = raftMultiWeightFontFamily("sans"),
                                mono = raftMultiWeightFontFamily("mono"),
                            )
                        }
                    RaftTheme(
                        appearance = RaftAppearance.Light,
                        fonts = fonts,
                        scale = RaftScale.Wide,
                        pointerInput = RaftPointerInput.Fine,
                        localeList = RaftUiTextLocaleState.localeList,
                        shortHead = false,
                    ) {
                        RaftProvideAppTypeScale {
                            Box(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                                val statusUi = rememberThreadHeaderSyncStatusUi(serverId = "srv-1")
                                ThreadPageHeader(
                                    payload = payload,
                                    taskConversationChrome = taskChrome,
                                    headerStatus = statusUi.text,
                                    headerStatusShowDelayMillis = statusUi.showDelayMillis,
                                    applyTopSafeArea = false,
                                    showBack = false,
                                    onBack = {},
                                    onOpenInChannel = {},
                                    onOpenMemberProfile = {},
                                    onOpenSearch = {},
                                    onShowMembers = {},
                                    onShowSettings = {},
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1024dp-h96dp-xxhdpi")
    fun wideTopBarConnectingEnLight() {
        ProcessRaftSocketDowntime.noteNotConnected("srv-1")
        val servers =
            listOf(
                RaftServerSwitcherItem(id = "srv-1", name = "Botiverse", slug = "botiverse"),
                RaftServerSwitcherItem(id = "srv-2", name = "Design", slug = "design", activityUnreadCount = 2L),
                RaftServerSwitcherItem(id = "srv-3", name = "Research", slug = "research"),
            )
        RaftRobolectricScreenshot.capture(
            name = "header.sync-status.wide-top-bar",
            appearance = RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager = remember { testPager() }
            val topBar = remember { RaftAppShellTopBarState() }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftAppShellTopBar provides topBar,
                LocalRaftHeaderStatusShowDelayOverride provides 0L,
            ) {
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    Box(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                        val statusUi = rememberRaftHeaderSyncStatusUi(serverId = "srv-1", updating = false)
                        RaftAppShellTopBar(
                            currentServer = servers.first(),
                            servers = servers,
                            serverMenuOpen = false,
                            onWorkspaceClick = {},
                            onServerPick = {},
                            searchLabel = "Search",
                            onSearchClick = {},
                            windowWidth = 1024.dp,
                            bell = topBar,
                            headerStatus = statusUi.text,
                            headerStatusShowDelayMillis = statusUi.showDelayMillis,
                        )
                    }
                }
            }
        }
    }

    private fun captureHomePhone(name: String, appearance: RaftAppAppearance) {
        val servers =
            listOf(
                RaftServerSwitcherItem(id = "srv-1", name = "Botiverse", slug = "botiverse"),
                RaftServerSwitcherItem(id = "srv-2", name = "Design", slug = "design"),
            )
        RaftRobolectricScreenshot.capture(
            name = name,
            appearance = appearance,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager = remember { testPager() }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftHeaderStatusShowDelayOverride provides 0L,
            ) {
                RaftDesignSystemTheme(forceDark = appearance == RaftAppAppearance.Dark, shortHead = false) {
                    Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
                        RaftStructuralHomeShell(
                            currentServerId = "srv-1",
                            currentServerName = "Botiverse",
                            servers = servers,
                            channels =
                                listOf(
                                    RaftHomeConversationItem(
                                        id = "c-engineering",
                                        name = "engineering",
                                        kind = "channel",
                                        joined = true,
                                    )
                                ),
                            homeServerAvatarEnabled = true,
                            showBottomBar = false,
                            searchAndActivityOnShellNav = true,
                            applyTopSafeArea = false,
                            outerPadding = 0.dp,
                        )
                    }
                }
            }
        }
    }
}
