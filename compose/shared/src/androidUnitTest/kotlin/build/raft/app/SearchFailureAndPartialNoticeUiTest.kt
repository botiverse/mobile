package build.raft.app

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxItem
import build.raft.app.data.SearchErrorCodeUnavailable
import build.raft.app.data.SearchErrorCodeWordTooLong
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeSearchSavedIntent
import build.raft.app.data.SharedHomeState
import build.raft.app.data.authSessionFixture
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.resources.StringDesc
import build.raft.app.settings.HomeSearchResultGroup
import build.raft.app.settings.SearchEntityResult
import build.raft.app.settings.SearchEntityType
import build.raft.app.settings.SharedHomeSearchPanel
import build.raft.app.settings.localizedSharedHomeSearchErrorDisplay
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI parity tests for `botiverse/slock#20250`:
 * - Failed message search shows the Messages heading and failure banner even when channels/people match,
 *   without showing a misleading count or "No results".
 * - `search_word_too_long` shows the word-too-long message under Messages without a Retry button.
 * - `mayLackMessages` renders the partial-results note right above message hits and refreshes on re-entry.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h720dp-xxhdpi")
class SearchFailureAndPartialNoticeUiTest {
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
    fun failedMessageSearchShowsMessagesHeadingAndRetryBannerAlongsideMatchedChannelWithoutCounts() =
        runRobolectricComposeUiTest {
            val intents = mutableListOf<SharedHomeSearchSavedIntent>()
            setContent {
                Host {
                    SharedHomeSearchPanel(
                        state =
                            SharedHomeSearchPanelState(
                                query = "release",
                                searched = true,
                                items = emptyList(),
                                totalCount = 0,
                                errorCode = SearchErrorCodeUnavailable,
                                errorSequence = 1L,
                                errorOnLoadMore = false,
                            ),
                        homeState = homeWithChannel("release-notes"),
                        onIntent = { intents += it },
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                    )
                }
            }
            waitForIdle()
            onNodeWithText("release-notes").assertExists()
            onNodeWithText("Messages").assertExists()
            onNodeWithTag(HomeSearchMessagesFailedTag).assertExists()
            onNodeWithText("Search failed").assertExists()
            onNodeWithText("Search didn't finish. Try again.").assertExists()
            onNodeWithText("0 results").assertDoesNotExist()
            onNodeWithText("1 results").assertDoesNotExist()
            onNodeWithText("No results", substring = true).assertDoesNotExist()

            onNodeWithText("Retry").performClick()
            waitForIdle()
            assertEquals(1, intents.count { it == SharedHomeSearchSavedIntent.RefreshSearch }, "intents=$intents")
        }

    @Test
    fun wordTooLongShowsNonRetryableMessageUnderMessagesHeading() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    SharedHomeSearchPanel(
                        state =
                            SharedHomeSearchPanelState(
                                query = "release superlongword",
                                searched = true,
                                items = emptyList(),
                                totalCount = 0,
                                errorCode = SearchErrorCodeWordTooLong,
                                errorSequence = 1L,
                                errorOnLoadMore = false,
                            ),
                        homeState = homeWithChannel("release"),
                        onIntent = {},
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                    )
                }
            }
            waitForIdle()
            onNodeWithText("Messages").assertExists()
            onNodeWithTag(HomeSearchMessagesFailedTag).assertExists()
            onNodeWithText("One of the words is too long to search for").assertExists()
            onNodeWithText("Leave it out, and search for other words.").assertExists()
            onNodeWithText("Retry").assertDoesNotExist()
        }

    @Test
    fun mayLackMessagesNoticeRendersAboveMessageResultsAndRefreshesOnTabReturn() =
        runRobolectricComposeUiTest {
            val intents = mutableListOf<SharedHomeSearchSavedIntent>()
            var active by mutableStateOf(true)
            var searchState by mutableStateOf(
                SharedHomeSearchPanelState(
                    query = "release",
                    resultQuery = "release",
                    searched = true,
                    items = listOf(sampleHit()),
                    totalCount = 1,
                    mayLackMessages = true,
                )
            )
            setContent {
                Host {
                    SharedHomeSearchPanel(
                        state = searchState,
                        homeState = homeWithChannel("general"),
                        inputActive = active,
                        onIntent = { intents += it },
                        onOpenItem = {},
                        onOpenEntity = {},
                        bottomContentPadding = 0.dp,
                    )
                }
            }
            waitForIdle()
            onNodeWithTag(HomeSearchMayLackNoteTag).assertExists()
            onNodeWithText("Some messages may be missing from these results. Search again in a few minutes.").assertExists()
            onNodeWithText("Release checklist ready").assertExists()
            assertEquals(0, intents.count { it == SharedHomeSearchSavedIntent.RefreshSearch })

            // Leaving and returning to the kept-alive tab triggers one RefreshSearch.
            active = false
            waitForIdle()
            active = true
            waitForIdle()
            assertEquals(1, intents.count { it == SharedHomeSearchSavedIntent.RefreshSearch }, "intents=$intents")

            // Clearing mayLackMessages hides the partial-results note.
            searchState = searchState.copy(mayLackMessages = false)
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(HomeSearchMayLackNoteTag).fetchSemanticsNodes().size)
        }

    @Test
    fun overlayBodyShowsMessageFailureWithoutRetryForWordTooLongAndShowsMayLackNote() =
        runRobolectricComposeUiTest {
            val channelEntity =
                SearchEntityResult(
                    key = "channel:c1",
                    type = SearchEntityType.Channel,
                    title = "release-notes",
                    subtitle = "Channel",
                    threadId = "c1",
                    memberIdentity = null,
                    conversationIdentity = null,
                )
            val entityGroup =
                HomeSearchEntityGroupView(
                    id = HomeSearchEntityGroupId.Channels,
                    results = listOf(channelEntity),
                    total = 1,
                    fromServer = true,
                )
            var showWordTooLong by mutableStateOf(true)
            var showMayLack by mutableStateOf(false)
            setContent {
                Host {
                    val errorDisplay =
                        if (showWordTooLong) {
                            localizedSharedHomeSearchErrorDisplay(SearchErrorCodeWordTooLong, action = null)
                        } else {
                            null
                        }
                    HomeSearchOverlayBody(
                        content =
                            HomeSearchOverlayContent(
                                typed = true,
                                recent = emptyList(),
                                exact = null,
                                entityGroups = listOf(entityGroup),
                                messages = if (showMayLack) listOf(HomeSearchResultGroup.Message(sampleHit())) else emptyList(),
                                messageCount = if (showMayLack) 1 else null,
                                searched = true,
                                loading = false,
                                messageError = errorDisplay,
                                messageErrorShowAction = false,
                                mayLackMessages = showMayLack,
                            ),
                        query = "release",
                        selectedKey = null,
                        listState = rememberLazyListState(),
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                        cacheServerId = "s1",
                        timeContext = null,
                        onToggleEntities = {},
                        onOpenEntity = {},
                        onOpenItem = {},
                        onOpenFullResults = {},
                    )
                }
            }
            waitForIdle()
            onNodeWithText("release-notes").assertExists()
            onNodeWithText("Messages").assertExists()
            onNodeWithText("One of the words is too long to search for").assertExists()
            onNodeWithText("Retry").assertDoesNotExist()

            showWordTooLong = false
            showMayLack = true
            waitForIdle()
            onNodeWithTag(HomeSearchMayLackNoteTag).assertExists()
            onNodeWithText("Some messages may be missing from these results. Search again in a few minutes.").assertExists()
        }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftTheme(appearance = RaftAppearance.Light) { content() }
        }
    }

    private fun sampleHit(): InboxItem =
        InboxItem(
            key = "channel:c1:m1",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("c1"),
            channelName = "general",
            lastMessageSenderName = "Alice",
            lastMessagePreview = "Release checklist ready",
            lastMessageAt = "2026-10-01T00:00:00Z",
        )

    private fun homeWithChannel(channelName: String): SharedHomeState =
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
                            channels =
                                listOf(
                                    HomeChannelRow(
                                        threadId = ThreadId("c1"),
                                        channelId = ChannelId("c1"),
                                        name = channelName,
                                    )
                                ),
                            directMessages = emptyList(),
                            unreadTotal = 0,
                        ),
                    session = authSessionFixture(),
                )
        )
}
