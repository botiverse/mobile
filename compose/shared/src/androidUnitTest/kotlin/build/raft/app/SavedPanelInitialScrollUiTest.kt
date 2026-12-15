package build.raft.app

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.SharedHomeSavedPanelState
import build.raft.app.data.SharedHomeSearchSavedIntent
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.settings.SharedHomeSavedPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class SavedPanelInitialScrollUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun savedItem(id: Int, prefix: String = "Saved message"): InboxItem =
        InboxItem(
            key = "saved:$prefix-$id",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("c-mobile"),
            channelName = "proj-mobile",
            channelKind = ConversationKind.Channel,
            lastMessageId = MessageId("$prefix-$id"),
            latestActivityMessageId = MessageId("$prefix-$id"),
            lastMessagePreview = "$prefix #$id",
            lastMessageAt = "2026-12-15T08:00:00Z",
            lastMessageSenderName = "artin",
            lastMessageSenderKind = MemberKind.Human,
        )

    @Test
    fun coldOpenFromEmptyDefaultStateStaysAtTopWithoutSpuriousLoadMore() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var state by mutableStateOf(SharedHomeSavedPanelState())
            lateinit var capturedListState: LazyListState
            val dispatchedIntents = mutableListOf<SharedHomeSearchSavedIntent>()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = "srv-a",
                                onIntent = { dispatchedIntents += it },
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            // Frame 1: default state before OpenSaved populates items.
            waitForIdle()

            // First page arrives (e.g., from offline StandIn or network) with hasMore = true.
            val page1 = (1..40).map { savedItem(it) }
            runOnIdle {
                state =
                    SharedHomeSavedPanelState(
                        items = page1,
                        totalCount = 120,
                        hasMore = true,
                        nextOffset = 40,
                        loaded = true,
                    )
            }
            waitForIdle()

            assertEquals(
                0,
                capturedListState.firstVisibleItemIndex,
                "Expected Saved list to open at index 0, not index ${capturedListState.firstVisibleItemIndex}"
            )
            assertEquals(0, capturedListState.firstVisibleItemScrollOffset)
            onNodeWithText("Saved message #1", useUnmergedTree = true).assertIsDisplayed()
            assertFalse(
                dispatchedIntents.contains(SharedHomeSearchSavedIntent.LoadMoreSaved),
                "Opening Saved at the top must not compose the bottom load-more sentinel and fire LoadMoreSaved"
            )
        }

    @Test
    fun coldOpenThroughLoadingSpinnerStaysAtTop() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var state by mutableStateOf(SharedHomeSavedPanelState())
            lateinit var capturedListState: LazyListState
            val dispatchedIntents = mutableListOf<SharedHomeSearchSavedIntent>()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = "srv-a",
                                onIntent = { dispatchedIntents += it },
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            // Frame 1: default empty state (before OpenSaved runs).
            waitForIdle()

            // Frame 2: OpenSaved sets loading = true (unmounts LazyColumn while hoisted listState stays alive).
            runOnIdle {
                state = SharedHomeSavedPanelState(loading = true)
            }
            waitForIdle()

            // Frame 3: First page arrives with hasMore = true.
            val page1 = (1..40).map { savedItem(it) }
            runOnIdle {
                state =
                    SharedHomeSavedPanelState(
                        items = page1,
                        totalCount = 120,
                        hasMore = true,
                        nextOffset = 40,
                        loaded = true,
                    )
            }
            waitForIdle()

            assertEquals(0, capturedListState.firstVisibleItemIndex)
            assertEquals(0, capturedListState.firstVisibleItemScrollOffset)
            onNodeWithText("Saved message #1", useUnmergedTree = true).assertIsDisplayed()
            assertFalse(dispatchedIntents.contains(SharedHomeSearchSavedIntent.LoadMoreSaved))
        }

    @Test
    fun refreshPrependingNewItemsWhileParkedAtTopKeepsViewportAtTop() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val cachedItems = (6..35).map { savedItem(it) }
            var state by
                mutableStateOf(
                    SharedHomeSavedPanelState(
                        items = cachedItems,
                        totalCount = 30,
                        loaded = true,
                        refreshing = true,
                    )
                )
            lateinit var capturedListState: LazyListState

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = "srv-a",
                                onIntent = {},
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            assertEquals(0, capturedListState.firstVisibleItemIndex)
            onNodeWithText("Saved message #6", useUnmergedTree = true).assertIsDisplayed()

            // Network refresh prepends 5 newer bookmarks above the cached head.
            val freshItems = (1..35).map { savedItem(it) }
            runOnIdle {
                state =
                    SharedHomeSavedPanelState(
                        items = freshItems,
                        totalCount = 35,
                        loaded = true,
                        refreshing = false,
                    )
            }
            waitForIdle()

            assertEquals(0, capturedListState.firstVisibleItemIndex)
            assertEquals(0, capturedListState.firstVisibleItemScrollOffset)
            onNodeWithText("Saved message #1", useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun refreshPrependingNewItemsWhileScrolledDownPreservesReadingPosition() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val cachedItems = (6..35).map { savedItem(it) }
            var state by
                mutableStateOf(
                    SharedHomeSavedPanelState(
                        items = cachedItems,
                        totalCount = 30,
                        loaded = true,
                    )
                )
            lateinit var capturedListState: LazyListState
            lateinit var capturedScope: CoroutineScope

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                capturedScope = rememberCoroutineScope()
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = "srv-a",
                                onIntent = {},
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            runOnIdle {
                capturedScope.launch { capturedListState.scrollToItem(12) }
            }
            waitForIdle()
            assertEquals(12, capturedListState.firstVisibleItemIndex)

            // Prepending 5 new items while user is scrolled down must NOT hijack viewport back to top.
            val freshItems = (1..35).map { savedItem(it) }
            runOnIdle {
                state =
                    SharedHomeSavedPanelState(
                        items = freshItems,
                        totalCount = 35,
                        loaded = true,
                    )
            }
            waitForIdle()

            assertEquals(
                17,
                capturedListState.firstVisibleItemIndex,
                "Scrolled user should remain anchored on the same row (index 12 + 5 prepended = 17)"
            )
        }

    @Test
    fun refreshPrependingNewItemsWhenSlightlyScrolledAtIndexZeroDoesNotSnapToTop() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val cachedItems = (6..35).map { savedItem(it) }
            var state by
                mutableStateOf(
                    SharedHomeSavedPanelState(
                        items = cachedItems,
                        totalCount = 30,
                        loaded = true,
                    )
                )
            lateinit var capturedListState: LazyListState
            lateinit var capturedScope: CoroutineScope

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                capturedScope = rememberCoroutineScope()
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = "srv-a",
                                onIntent = {},
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            runOnIdle {
                capturedScope.launch { capturedListState.scroll(MutatePriority.UserInput) { scrollBy(30f) } }
            }
            waitForIdle()
            assertEquals(0, capturedListState.firstVisibleItemIndex)
            assertTrue(capturedListState.firstVisibleItemScrollOffset > 0)

            val freshItems = (1..35).map { savedItem(it) }
            runOnIdle {
                state =
                    SharedHomeSavedPanelState(
                        items = freshItems,
                        totalCount = 35,
                        loaded = true,
                    )
            }
            waitForIdle()

            assertEquals(
                5,
                capturedListState.firstVisibleItemIndex,
                "User who moved away from offset 0 should keep their anchor when newer items prepend"
            )
        }

    @Test
    fun activeUserScrollAtTopDoesNotSnapToTopOnPrepend() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val cachedItems = (6..35).map { savedItem(it) }
            var state by
                mutableStateOf(
                    SharedHomeSavedPanelState(
                        items = cachedItems,
                        totalCount = 30,
                        loaded = true,
                    )
                )
            lateinit var capturedListState: LazyListState
            lateinit var capturedScope: CoroutineScope

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                capturedScope = rememberCoroutineScope()
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = "srv-a",
                                onIntent = {},
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            val releaseUserScroll = CompletableDeferred<Unit>()
            try {
                runOnIdle {
                    capturedScope.launch {
                        capturedListState.scroll(MutatePriority.UserInput) {
                            releaseUserScroll.await()
                        }
                    }
                }
                waitForIdle()
                assertTrue(capturedListState.isScrollInProgress)

                val freshItems = (1..35).map { savedItem(it) }
                runOnIdle {
                    state =
                        SharedHomeSavedPanelState(
                            items = freshItems,
                            totalCount = 35,
                            loaded = true,
                        )
                }
                waitForIdle()
            } finally {
                releaseUserScroll.complete(Unit)
            }
            waitForIdle()

            assertEquals(
                5,
                capturedListState.firstVisibleItemIndex,
                "Active user scroll at the top must not be overridden when newer items prepend"
            )
        }

    @Test
    fun paginationAppendDoesNotResetScrollPosition() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val page1 = (1..30).map { savedItem(it) }
            var state by
                mutableStateOf(
                    SharedHomeSavedPanelState(
                        items = page1,
                        totalCount = 60,
                        hasMore = true,
                        nextOffset = 30,
                        loaded = true,
                    )
                )
            lateinit var capturedListState: LazyListState
            lateinit var capturedScope: CoroutineScope

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                capturedScope = rememberCoroutineScope()
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = "srv-a",
                                onIntent = {},
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            runOnIdle {
                capturedScope.launch { capturedListState.scrollToItem(15) }
            }
            waitForIdle()
            assertEquals(15, capturedListState.firstVisibleItemIndex)

            val pages1And2 = (1..60).map { savedItem(it) }
            runOnIdle {
                state =
                    SharedHomeSavedPanelState(
                        items = pages1And2,
                        totalCount = 60,
                        hasMore = false,
                        loaded = true,
                    )
            }
            waitForIdle()

            assertEquals(15, capturedListState.firstVisibleItemIndex)
        }

    @Test
    fun serverSwitchResetsScrollPositionToTop() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var serverId by mutableStateOf<String?>("srv-a")
            var state by
                mutableStateOf(
                    SharedHomeSavedPanelState(
                        items = (1..30).map { savedItem(it, prefix = "Server A saved") },
                        totalCount = 30,
                        loaded = true,
                    )
                )
            lateinit var capturedListState: LazyListState
            lateinit var capturedScope: CoroutineScope

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val listState = rememberLazyListState()
                capturedListState = listState
                capturedScope = rememberCoroutineScope()
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize()) {
                            SharedHomeSavedPanel(
                                state = state,
                                cacheServerId = serverId,
                                onIntent = {},
                                onClose = {},
                                onOpenItem = {},
                                bottomContentPadding = 24.dp,
                                includeTopSafeArea = false,
                                listState = listState,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            runOnIdle {
                capturedScope.launch { capturedListState.scrollToItem(18) }
            }
            waitForIdle()
            assertEquals(18, capturedListState.firstVisibleItemIndex)

            // Switch server: old items cleared and loading begins, then Server B items populate.
            runOnIdle {
                serverId = "srv-b"
                state = SharedHomeSavedPanelState(loading = true)
            }
            waitForIdle()

            runOnIdle {
                state =
                    SharedHomeSavedPanelState(
                        items = (1..30).map { savedItem(it, prefix = "Server B saved") },
                        totalCount = 30,
                        loaded = true,
                    )
            }
            waitForIdle()

            assertEquals(0, capturedListState.firstVisibleItemIndex)
            assertEquals(0, capturedListState.firstVisibleItemScrollOffset)
            onNodeWithText("Server B saved #1", useUnmergedTree = true).assertIsDisplayed()
        }
}
