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
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxItem
import build.raft.app.data.SearchErrorCodeTimeout
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.authSessionFixture
import build.raft.app.data.formatAgentUsageCount
import build.raft.app.data.messageSearchCodePointCount
import build.raft.app.data.messageSearchCutCharCount
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageSearchQuery
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.resources.StringDesc
import build.raft.app.settings.SharedHomeSearchPanel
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
 * Robolectric Compose UI parity tests for `botiverse/slock#19960` / `#19980` (`#wg-mobile-sync:#622`):
 * `HomeSearchTextCutNote` above full search results, empty results, and wide overlay results.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h720dp-xxhdpi")
class SearchTextCutNoteUiTest {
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
    fun fullSearchPanelShowsCutNoteForLongQueriesOnResultsAndEmptyStatesAndHidesWhenShortOrFailed() =
        runRobolectricComposeUiTest {
            val pasted = "发布失败两次，已经回滚。".repeat(200)
            val searched = toMessageSearchQuery(pasted)
            val expectedCount = messageSearchCodePointCount(searched)
            val expectedCopy = "This text is long, so only its first ${formatAgentUsageCount(expectedCount.toLong())} characters are searched."

            var searchState by mutableStateOf(
                SharedHomeSearchPanelState(
                    query = pasted,
                    resultQuery = searched,
                    items = emptyList(),
                    totalCount = 0,
                    searched = true,
                    empty = true,
                )
            )
            setContent {
                Host {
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
            waitForIdle()
            onNodeWithTag(HomeSearchTextCutNoteTag).assertExists()
            onNodeWithText(expectedCopy).assertExists()

            // With message hits present, the cut note stays under the summary.
            searchState =
                searchState.copy(
                    items = listOf(sampleHit()),
                    totalCount = 1,
                    empty = false,
                )
            waitForIdle()
            onNodeWithTag(HomeSearchTextCutNoteTag).assertExists()
            onNodeWithText(expectedCopy).assertExists()

            // Initial search error hides the cut note, matching historyNotice.
            searchState =
                searchState.copy(
                    items = emptyList(),
                    totalCount = 0,
                    errorCode = SearchErrorCodeTimeout,
                    errorSequence = 1L,
                    errorOnLoadMore = false,
                )
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(HomeSearchTextCutNoteTag).fetchSemanticsNodes().size)

            // Shortening the query hides the cut note.
            searchState =
                searchState.copy(
                    query = "发布失败",
                    resultQuery = "发布失败",
                    errorCode = null,
                    empty = true,
                )
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(HomeSearchTextCutNoteTag).fetchSemanticsNodes().size)
        }

    @Test
    fun overlayBodyRendersCutNoteWhenPresentAndFormatsGroupedCounts() =
        runRobolectricComposeUiTest {
            val longEnglish = "deploy failed twice, rolled back immediately. ".repeat(300)
            val cutCount = requireNotNull(messageSearchCutCharCount(longEnglish))
            val expectedCopy = "This text is long, so only its first ${formatAgentUsageCount(cutCount.toLong())} characters are searched."
            val content =
                HomeSearchOverlayContent(
                    typed = true,
                    recent = emptyList(),
                    exact = null,
                    entityGroups = emptyList(),
                    textCutCount = cutCount,
                    messages = emptyList(),
                    messageCount = null,
                    searched = true,
                    loading = false,
                )
            setContent {
                Host {
                    HomeSearchOverlayBody(
                        content = content,
                        query = longEnglish,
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
            onNodeWithTag(HomeSearchTextCutNoteTag).assertExists()
            onNodeWithText(expectedCopy).assertExists()
        }

    @Test
    fun cutNoteFormatsGroupedCountInResolvedUiLocaleForPortugueseRussianAndSpanish() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.BrazilianPortuguese.stringDescLocaleType
            setContent {
                Host {
                    HomeSearchTextCutNote(charCount = 4_852)
                }
            }
            waitForIdle()
            onNodeWithText("O texto é longo, então só os primeiros 4.852 caracteres são pesquisados.").assertExists()
        }

    @Test
    fun cutNoteFormatsGroupedCountInRussianLocale() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.Russian.stringDescLocaleType
            setContent {
                Host {
                    HomeSearchTextCutNote(charCount = 4_852)
                }
            }
            waitForIdle()
            onNodeWithText("Текст длинный, поэтому поиск идёт только по его началу (символов: 4\u00A0852).").assertExists()
        }

    @Test
    fun cutNoteFormatsGroupedCountInSpanishLocale() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.Spanish.stringDescLocaleType
            setContent {
                Host {
                    HomeSearchTextCutNote(charCount = 4_852)
                }
            }
            waitForIdle()
            onNodeWithText("El texto es largo, así que solo se buscan sus primeros 4852 caracteres.").assertExists()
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
            key = "channel:ch-1:m1",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("ch-1"),
            channelName = "general",
            lastMessageSenderName = "Alice",
            lastMessagePreview = "发布失败两次，已经回滚。",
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
