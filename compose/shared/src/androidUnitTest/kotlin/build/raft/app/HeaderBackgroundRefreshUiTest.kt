package build.raft.app

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.resources.StringDesc
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.RaftAppShellNetworkStatus
import build.raft.app.shell.RaftAppShellSurface
import build.raft.app.shell.RaftNativeNavBarBridge
import build.raft.app.shell.RaftNativeNavBarListener
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.shell.rememberRaftAppShellScope
import build.raft.app.thread.LocalThreadHeaderCatchUpFlow
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.rememberThreadHeaderSyncStatusUi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class HeaderBackgroundRefreshUiTest {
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

    private class NativeNavExtrasRecorder : RaftNativeNavBarListener {
        var lastExtrasJson: String = "{}"

        override fun onNativeNavBarChanged(
            title: String,
            subtitle: String?,
            actionsJson: String,
            extrasJson: String,
            titleMenuJson: String,
            hasBack: Boolean,
            nested: Boolean,
            titleImage: RaftNativeTabBarAvatar?,
        ) {
            lastExtrasJson = extrasJson
        }

        override fun onNativeNavBarCleared() = Unit

        override fun onNativeNavBarScroll(offset: Double, contentHeight: Double, dragging: Boolean) = Unit
    }

    @Test
    fun threadHeaderKeepsTitleOnInitialLoadAndBackgroundRefreshAndShowsUpdatingOnlyForCatchUp() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            fun settleFrames() {
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            val bridge = RaftNativeNavBarBridge()
            val recorder = NativeNavExtrasRecorder()
            bridge.attachListener(recorder)
            val catchUpFlow = MutableStateFlow(false)

            var payload by
                mutableStateOf(
                    RaftThreadScreenPayload(
                        title = "engineering",
                        status = "loading",
                        backgroundRefreshing = true,
                        messages = emptyList(),
                    )
                )

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftNativeNavBar provides bridge,
                    LocalThreadHeaderCatchUpFlow provides catchUpFlow,
                ) {
                    RaftDesignSystemTheme {
                        val statusUi =
                            rememberThreadHeaderSyncStatusUi(
                                serverId = "srv-1",
                                allowUpdating = payload.status != "loading",
                            )
                        ThreadPageHeader(
                            payload = payload,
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

            settleFrames()
            // Even if a freshness catch-up is active while initial loading skeleton is shown,
            // "Updating…" stays suppressed so the title renders immediately (#647).
            runOnIdle { catchUpFlow.value = true }
            mainClock.advanceTimeBy(1_200L)
            settleFrames()
            val loadingExtras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
            assertEquals(JsonPrimitive(false), loadingExtras["refreshing"] ?: JsonPrimitive(false))
            assertEquals(null, loadingExtras["status"])
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()

            // Even while loaded + backgroundRefreshing (without catch-up), routine background refreshes stay quiet.
            runOnIdle {
                catchUpFlow.value = false
                payload =
                    payload.copy(
                        status = "content",
                        backgroundRefreshing = true,
                        messages =
                            listOf(
                                RaftThreadMessageItem(
                                    id = "m1",
                                    authorId = "u1",
                                    authorName = "Artin",
                                    body = "Already cached",
                                )
                            ),
                    )
            }
            mainClock.advanceTimeBy(800L)
            settleFrames()
            assertEquals(null, Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject["status"])

            // A real freshness catch-up publishes "Updating…" only after 500ms.
            runOnIdle { catchUpFlow.value = true }
            mainClock.advanceTimeBy(300L)
            settleFrames()
            assertEquals(null, Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject["status"])

            mainClock.advanceTimeBy(250L)
            settleFrames()
            val updatingExtras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
            assertEquals(JsonPrimitive("Updating…"), updatingExtras["status"])
            assertEquals(JsonPrimitive(false), updatingExtras["refreshing"] ?: JsonPrimitive(false))

            // Offline escalates immediately while a status is already shown.
            runOnIdle { ProcessRaftHostNetworkState.update(false) }
            mainClock.advanceTimeBy(50L)
            settleFrames()
            val offlineExtras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
            assertEquals(JsonPrimitive("Waiting for network…"), offlineExtras["status"])
        }

    @Test
    fun threadLoadingShellStillShowsConnectingWhenSocketDisconnected() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            fun settleFrames() {
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            ProcessRaftSocketDowntime.noteNotConnected("srv-1")
            val payload = RaftThreadScreenPayload(title = "engineering", status = "loading")

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        val statusUi =
                            rememberThreadHeaderSyncStatusUi(
                                serverId = "srv-1",
                                allowUpdating = payload.status != "loading",
                            )
                        ThreadPageHeader(
                            payload = payload,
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

            settleFrames()
            mainClock.advanceTimeBy(900L)
            settleFrames()
            onNodeWithContentDescription("Connecting…", useUnmergedTree = true).assertDoesNotExist()

            mainClock.advanceTimeBy(200L)
            settleFrames()
            onNodeWithContentDescription("Connecting…", useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun homeHeaderShowsUpdatingOnlyForCatchUpOverContentAndNeverForRoutineRefreshOrSkeleton() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            fun settleFrames() {
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            var contentRefreshing by mutableStateOf(true)
            var headerSyncUpdating by mutableStateOf(false)
            var showLoadingSkeletons by mutableStateOf(false)

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftStructuralHomeShell(
                        currentServerId = "srv-1",
                        currentServerName = "Raft",
                        channels =
                            listOf(
                                RaftHomeConversationItem(
                                    id = "c-general",
                                    name = "general",
                                    kind = "channel",
                                    joined = true,
                                )
                            ),
                        contentRefreshing = contentRefreshing,
                        headerSyncUpdating = headerSyncUpdating,
                        showLoadingSkeletons = showLoadingSkeletons,
                        showBottomBar = false,
                        searchAndActivityOnShellNav = true,
                        applyTopSafeArea = false,
                    )
                }
            }

            // Routine background contentRefreshing over cached rows never triggers "Updating…".
            settleFrames()
            mainClock.advanceTimeBy(800L)
            settleFrames()
            onNodeWithText("general", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            // Initial skeleton also suppresses "Updating…" so the header does not double-indicate.
            runOnIdle {
                showLoadingSkeletons = true
                headerSyncUpdating = true
            }
            mainClock.advanceTimeBy(800L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            // Catch-up / silent pull over rendered rows surfaces "Updating…" after 500ms.
            runOnIdle {
                showLoadingSkeletons = false
                contentRefreshing = false
                headerSyncUpdating = true
            }
            settleFrames()
            mainClock.advanceTimeBy(550L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertIsDisplayed()

            // Realtime disconnect swaps immediately to "Connecting…" without waiting again.
            runOnIdle { ProcessRaftSocketDowntime.noteNotConnected("srv-1") }
            mainClock.advanceTimeBy(50L)
            settleFrames()
            onNodeWithContentDescription("Connecting…", useUnmergedTree = true).assertIsDisplayed()

            // Recovery clears after the minimum visible dwell (600ms).
            runOnIdle {
                ProcessRaftSocketDowntime.noteConnected("srv-1")
                headerSyncUpdating = false
            }
            mainClock.advanceTimeBy(700L)
            settleFrames()
            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Connecting…", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun activityHeaderShowsUpdatingOnlyForCatchUpOrSilentPullAndNeverForRoutineRefreshOrFirstLoad() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            fun settleFrames() {
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            val snapshot =
                InboxSnapshot(
                    server = ServerSummary(ServerId("srv-1"), "Raft"),
                    items =
                        listOf(
                            InboxItem(
                                key = "channel:general",
                                kind = InboxItemKind.Channel,
                                channelId = ChannelId("general"),
                                channelName = "general",
                                channelKind = ConversationKind.Channel,
                                unreadCount = 2,
                            )
                        ),
                    totalCount = 1,
                    totalUnreadCount = 2,
                )
            var state by
                mutableStateOf(
                    SharedActivityState(
                        ownerServerId = "srv-1",
                        selectedFilter = InboxFilter.All,
                        snapshot = snapshot,
                        loaded = true,
                        refreshing = true,
                        backgroundRefreshing = true,
                        catchUpRefreshing = false,
                        silentPullRefreshing = false,
                    )
                )

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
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

            // Routine refreshing / backgroundRefreshing over cached rows never triggers header status.
            settleFrames()
            mainClock.advanceTimeBy(800L)
            settleFrames()
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            // Reconnect/foreground catch-up surfaces "Updating…" after 500ms while preserving the unread subtitle.
            runOnIdle {
                state = state.copy(refreshing = false, backgroundRefreshing = false, catchUpRefreshing = true)
            }
            settleFrames()
            mainClock.advanceTimeBy(300L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("2 unread", useUnmergedTree = true).assertIsDisplayed()

            // Clearing returns smoothly after the 600ms dwell.
            runOnIdle {
                state = state.copy(catchUpRefreshing = false)
            }
            settleFrames()
            mainClock.advanceTimeBy(700L)
            settleFrames()
            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            // Slow user silent pull also surfaces "Updating…" after 500ms.
            runOnIdle {
                state = state.copy(silentPullRefreshing = true)
            }
            settleFrames()
            mainClock.advanceTimeBy(700L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertIsDisplayed()

            // Clearing silent pull returns to the title after dwell.
            runOnIdle {
                state = state.copy(silentPullRefreshing = false)
            }
            settleFrames()
            mainClock.advanceTimeBy(700L)
            settleFrames()
            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            // Slow return-to-Activity Visibility refresh also surfaces "Updating…" after 500ms
            // while preserving the unread subtitle, and clears smoothly once finished.
            runOnIdle {
                state = state.copy(visibilityRefreshing = true)
            }
            settleFrames()
            mainClock.advanceTimeBy(300L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("2 unread", useUnmergedTree = true).assertIsDisplayed()

            runOnIdle {
                state = state.copy(visibilityRefreshing = false)
            }
            settleFrames()
            mainClock.advanceTimeBy(700L)
            settleFrames()
            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun appShellSurfaceKeepsTopNoticeBannerVisibleWhileOffline() =
        runRobolectricComposeUiTest {
            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        val shellScope = rememberRaftAppShellScope()
                        RaftAppShellSurface(
                            shellScope = shellScope,
                            bottomTabs = emptyList(),
                            onBottomTabSelected = {},
                            networkStatus = RaftAppShellNetworkStatus.Offline,
                            showBottomTabs = false,
                            topNavigation = { Text("TopBar") },
                            topNoticeBanner = { Text("App update available") },
                        ) {
                            Text("Body")
                        }
                    }
                }
            }
            waitForIdle()
            onNodeWithText("App update available").assertIsDisplayed()
        }
}
