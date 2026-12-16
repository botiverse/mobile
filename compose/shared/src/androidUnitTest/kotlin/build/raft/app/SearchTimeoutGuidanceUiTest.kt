package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxItem
import build.raft.app.data.SearchErrorCodeRangeTimeout
import build.raft.app.data.SearchErrorCodeTimeout
import build.raft.app.data.SearchSort
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.authSessionFixture
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.resources.StringDesc
import build.raft.app.settings.SharedHomeSearchPanel
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftToastHostState
import build.raft.designsystem.components.RaftToastIntent
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h720dp-xxhdpi")
class SearchTimeoutGuidanceUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun initial422RangeTimeoutGuidesUserToNarrowTimeFilter() =
        runRobolectricComposeUiTest {
            val toastHost = RaftToastHostState()
            var searchState by mutableStateOf(
                SharedHomeSearchPanelState(
                    query = "release",
                    selectedChannelId = "ch-1",
                    searched = false,
                    errorCode = null,
                    errorSequence = 0L,
                    errorOnLoadMore = false,
                )
            )
            setContent {
                Host(toastHost = toastHost) {
                    SharedHomeSearchPanel(
                        state = searchState,
                        homeState = minimalHomeState(),
                        onIntent = {},
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                    )
                }
            }
            searchState =
                searchState.copy(
                    searched = true,
                    errorCode = SearchErrorCodeRangeTimeout,
                    errorSequence = 1L,
                    errorOnLoadMore = false,
                )
            waitForIdle()
            onNodeWithText("Search timed out").assertExists()
            onNodeWithText("Use the Time filter to add or narrow the date range, then try again.").assertExists()
            onNodeWithText("Retry").assertExists()
            assertTrue(toastHost.toasts.value.isEmpty())
        }

    @Test
    fun initial503ServerTimeoutShowsFilterAndSortGuidance() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    SharedHomeSearchPanel(
                        state =
                            SharedHomeSearchPanelState(
                                query = "release",
                                searched = true,
                                errorCode = SearchErrorCodeTimeout,
                                errorSequence = 1L,
                                errorOnLoadMore = false,
                            ),
                        homeState = minimalHomeState(),
                        onIntent = {},
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                    )
                }
            }
            onNodeWithText("Search timed out").assertExists()
            onNodeWithText("Add a channel or sender filter, or sort by newest, then try again.").assertExists()
            onNodeWithText("Retry").assertExists()
        }

    @Test
    fun loadMore422RangeTimeoutWithRetainedHitsPostsWarningToastOnlyWhenActive() =
        runRobolectricComposeUiTest {
            val toastHost = RaftToastHostState()
            val retainedHit = retainedMessageHit()
            var searchState by mutableStateOf(
                SharedHomeSearchPanelState(
                    query = "release",
                    selectedChannelId = "ch-1",
                    items = listOf(retainedHit),
                    totalCount = 1,
                    hasMore = true,
                    searched = true,
                    sort = SearchSort.Recent,
                    errorCode = null,
                    errorSequence = 0L,
                    errorOnLoadMore = false,
                )
            )
            var active by mutableStateOf(true)
            setContent {
                Host(toastHost = toastHost) {
                    SharedHomeSearchPanel(
                        state = searchState,
                        homeState = minimalHomeState(),
                        inputActive = active,
                        onIntent = {},
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                    )
                }
            }
            assertTrue(toastHost.toasts.value.isEmpty())

            searchState =
                searchState.copy(
                    errorCode = SearchErrorCodeRangeTimeout,
                    errorSequence = 1L,
                    errorOnLoadMore = true,
                )
            waitForIdle()
            onNodeWithText("Release check ready").assertExists()
            val shown = toastHost.toasts.value
            assertEquals(1, shown.size)
            assertEquals("Search timed out", shown.single().title)
            assertEquals(
                "Use the Time filter to add or narrow the date range, then try again.",
                shown.single().description,
            )
            assertEquals(RaftToastIntent.Warning, shown.single().intent)

            // Hidden kept-alive search tab consumes the sequence without posting a stray toast.
            toastHost.dismissAll()
            active = false
            waitForIdle()
            searchState = searchState.copy(errorSequence = 2L)
            waitForIdle()
            assertTrue(toastHost.toasts.value.isEmpty())
        }

    @Test
    fun continueSearchingEmptyIncompletePage422TimeoutKeepsIncompleteStateAndPostsToastOnly() =
        runRobolectricComposeUiTest {
            val toastHost = RaftToastHostState()
            var searchState by mutableStateOf(
                SharedHomeSearchPanelState(
                    query = "release",
                    selectedChannelId = "ch-1",
                    items = emptyList(),
                    hasMore = true,
                    nextCursor = "cursor-1",
                    searchIncomplete = true,
                    searchedThrough = "2026-09-30T08:00:00Z",
                    searched = true,
                    sort = SearchSort.Recent,
                    errorCode = null,
                    errorSequence = 0L,
                    errorOnLoadMore = false,
                )
            )
            setContent {
                Host(toastHost = toastHost) {
                    SharedHomeSearchPanel(
                        state = searchState,
                        homeState = minimalHomeState(),
                        onIntent = {},
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                        timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = 20773L, nowEpochMillis = 1_794_830_400_000L),
                    )
                }
            }
            onNodeWithText("No matches yet").assertExists()
            onNodeWithText("Continue searching").assertExists()

            searchState =
                searchState.copy(
                    errorCode = SearchErrorCodeRangeTimeout,
                    errorSequence = 1L,
                    errorOnLoadMore = true,
                )
            waitForIdle()
            // Keeps the incomplete empty state + Continue searching instead of duplicating an inline error banner.
            onNodeWithText("No matches yet").assertExists()
            onNodeWithText("Continue searching").assertExists()
            onNodeWithText("Search timed out").assertDoesNotExist()
            val shown = toastHost.toasts.value
            assertEquals(1, shown.size)
            assertEquals("Search timed out", shown.single().title)
            assertEquals(
                "Use the Time filter to add or narrow the date range, then try again.",
                shown.single().description,
            )
            assertEquals(RaftToastIntent.Warning, shown.single().intent)
        }

    @Test
    fun inPlaceRefresh422RangeTimeoutWithRetainedRowsPostsWarningToastWithoutInlineBanner() =
        runRobolectricComposeUiTest {
            val toastHost = RaftToastHostState()
            val retainedHit = retainedMessageHit()
            var searchState by mutableStateOf(
                SharedHomeSearchPanelState(
                    query = "release",
                    selectedChannelId = "ch-1",
                    items = listOf(retainedHit),
                    totalCount = 1,
                    hasMore = false,
                    searched = true,
                    sort = SearchSort.Recent,
                    errorCode = null,
                    errorSequence = 0L,
                    errorOnLoadMore = false,
                )
            )
            setContent {
                Host(toastHost = toastHost) {
                    SharedHomeSearchPanel(
                        state = searchState,
                        homeState = minimalHomeState(),
                        onIntent = {},
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                    )
                }
            }
            assertTrue(toastHost.toasts.value.isEmpty())

            // Non-load-more refresh/filter timeout while previous rows stay on screen (hasSearchRows == true && !errorOnLoadMore).
            searchState =
                searchState.copy(
                    errorCode = SearchErrorCodeRangeTimeout,
                    errorSequence = 1L,
                    errorOnLoadMore = false,
                )
            waitForIdle()
            onNodeWithText("Release check ready").assertExists()
            onNodeWithText("Search timed out").assertDoesNotExist()
            val shown = toastHost.toasts.value
            assertEquals(1, shown.size)
            assertEquals("Search timed out", shown.single().title)
            assertEquals(
                "Use the Time filter to add or narrow the date range, then try again.",
                shown.single().description,
            )
            assertEquals(RaftToastIntent.Warning, shown.single().intent)
        }

    @Composable
    private fun Host(
        toastHost: RaftToastHostState? = null,
        content: @Composable () -> Unit,
    ) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(
            LocalActivity provides RaftPageActivity(pager),
            LocalRaftToastHostState provides toastHost,
        ) {
            RaftTheme(appearance = RaftAppearance.Light) { content() }
        }
    }

    private fun retainedMessageHit(): InboxItem =
        InboxItem(
            key = "channel:ch-1:m1",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("ch-1"),
            channelName = "general",
            lastMessageSenderName = "Alice",
            lastMessagePreview = "Release check ready",
            lastMessageAt = "2026-10-01T00:00:00Z",
        )

    private fun minimalHomeState(): SharedHomeState =
        SharedHomeState(
            content =
                SharedHomeContentState.Content(
                    snapshot =
                        HomeSnapshot(
                            server = ServerSummary(ServerId("s1"), "Acme", plan = null),
                            currentMember =
                                MemberProfile(
                                    id = MemberId("user-1"),
                                    displayName = "Me",
                                    handle = "me",
                                    kind = MemberKind.Human,
                                ),
                            channels = emptyList(),
                            directMessages = emptyList(),
                            unreadTotal = 0,
                        ),
                    session = authSessionFixture(),
                )
        )
}
