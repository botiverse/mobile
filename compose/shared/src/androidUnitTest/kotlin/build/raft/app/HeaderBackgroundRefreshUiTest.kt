package build.raft.app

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
import build.raft.app.shell.RaftNativeNavBarBridge
import build.raft.app.shell.RaftNativeNavBarListener
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.rememberThreadHeaderSyncStatusUi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun threadHeaderPublishesStatusOnlyPastDelayAndNeverLegacyRefreshingSpinner() =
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

            var payload by
                mutableStateOf(
                    RaftThreadScreenPayload(
                        title = "engineering",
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
                )

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftNativeNavBar provides bridge,
                ) {
                    RaftDesignSystemTheme {
                        val statusUi = rememberThreadHeaderSyncStatusUi(serverId = "srv-1", payload = payload)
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
            // Before 500ms, neither legacy refreshing spinner nor "Updating…" appears.
            mainClock.advanceTimeBy(300L)
            settleFrames()
            val earlyExtras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
            assertEquals(JsonPrimitive(false), earlyExtras["refreshing"] ?: JsonPrimitive(false))
            assertEquals(null, earlyExtras["status"])
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()

            // Past 500ms, native nav bar publishes "Updating…".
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
    fun homeHeaderShowsInPlaceStatusPastDelayAndKeepsTitleCleanWhenFast() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            fun settleFrames() {
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            var contentRefreshing by mutableStateOf(true)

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
                        showLoadingSkeletons = false,
                        showBottomBar = false,
                        searchAndActivityOnShellNav = true,
                        applyTopSafeArea = false,
                    )
                }
            }

            settleFrames()
            onNodeWithText("general", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            // Past 500ms, the server name cross-fades to "Updating…".
            mainClock.advanceTimeBy(550L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()

            // Realtime disconnect swaps immediately to "Connecting…" without waiting again.
            runOnIdle { ProcessRaftSocketDowntime.noteNotConnected("srv-1") }
            mainClock.advanceTimeBy(50L)
            settleFrames()
            onNodeWithContentDescription("Connecting…", useUnmergedTree = true).assertIsDisplayed()

            // Recovery clears after the minimum visible dwell (600ms).
            runOnIdle {
                ProcessRaftSocketDowntime.noteConnected("srv-1")
                contentRefreshing = false
            }
            mainClock.advanceTimeBy(700L)
            settleFrames()
            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Connecting…", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun activityHeaderShowsUpdatingPastDelayForSlowSilentPullAndClearsWhenDone() =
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
                        backgroundRefreshing = true,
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

            // Quiet background reconcile never triggers header status.
            settleFrames()
            mainClock.advanceTimeBy(600L)
            settleFrames()
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()

            // Slow user silent pull surfaces "Updating…" after 500ms while preserving the unread subtitle.
            runOnIdle {
                state = state.copy(silentPullRefreshing = true)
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
                state = state.copy(silentPullRefreshing = false)
            }
            mainClock.advanceTimeBy(700L)
            settleFrames()
            mainClock.advanceTimeBy(250L)
            settleFrames()
            onNodeWithContentDescription("Updating…", useUnmergedTree = true).assertDoesNotExist()
        }
}
