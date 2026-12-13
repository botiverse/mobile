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
import build.raft.app.data.SharedActivityState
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
    }

    @AfterTest
    fun tearDown() {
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
    fun threadHeaderPublishesRefreshingOnlyWhenNoContentIsDisplayedYet() = runRobolectricComposeUiTest {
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
                    ThreadPageHeader(
                        payload = payload,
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

        waitForIdle()
        val cachedExtras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive(false), cachedExtras["refreshing"] ?: JsonPrimitive(false))
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()

        // When no content is displayed yet, the native bar refresh indicator remains available.
        runOnIdle {
            payload =
                RaftThreadScreenPayload(
                    title = "engineering",
                    status = "loading",
                    backgroundRefreshing = true,
                    messages = emptyList(),
                )
        }
        waitForIdle()
        val uncachedExtras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive(true), uncachedExtras["refreshing"])
    }

    @Test
    fun homeHeaderHidesSpinnerOverCachedRowsAndShowsItWhenEmptyAndRefreshing() = runRobolectricComposeUiTest {
        var channels by
            mutableStateOf(
                listOf(RaftHomeConversationItem(id = "c-general", name = "general", kind = "channel", joined = true))
            )
        var loadingSkeletons by mutableStateOf(false)

        setContent {
            val pager = remember { testPager() }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftStructuralHomeShell(
                    currentServerId = "srv-1",
                    currentServerName = "Raft",
                    channels = channels,
                    contentRefreshing = true,
                    showLoadingSkeletons = loadingSkeletons,
                    showBottomBar = false,
                    searchAndActivityOnShellNav = true,
                    applyTopSafeArea = false,
                )
            }
        }

        waitForIdle()
        onNodeWithText("general", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()

        // Without displayed conversations (initial loading), the header spinner still renders.
        runOnIdle {
            channels = emptyList()
            loadingSkeletons = true
        }
        waitForIdle()
        onNodeWithContentDescription("Refreshing").assertIsDisplayed()
    }

    @Test
    fun activityHeaderHidesSpinnerWhenActiveFilterSnapshotIsDisplayedAndShowsItWhilePending() =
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
                        selectedFilter = InboxFilter.All,
                        snapshot = snapshot,
                        loaded = true,
                        refreshing = true,
                        headerRefreshAllowed = true,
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

            settleFrames()
            mainClock.advanceTimeBy(500L)
            settleFrames()
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()

            // When no snapshot is displayed yet, the delayed header indicator can still reveal.
            runOnIdle {
                state =
                    SharedActivityState(
                        selectedFilter = InboxFilter.Mentions,
                        snapshot = null,
                        loading = true,
                        refreshing = true,
                        headerRefreshAllowed = true,
                    )
            }
            settleFrames()
            mainClock.advanceTimeBy(500L)
            settleFrames()
            onNodeWithContentDescription("Refreshing").assertIsDisplayed()
        }
}
