package build.raft.app

import build.raft.app.data.DataRequestPriority
import build.raft.app.data.EmptySavedRepository
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RAFT_CLIENT_CAPABILITIES_HEADER
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RealSearchRepository
import build.raft.app.data.SearchSort
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeSearchSavedIntent
import build.raft.app.data.SharedHomeSearchSavedStore
import build.raft.app.data.authSessionFixture
import build.raft.app.model.ServerId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #proj-mobile:#721: a relevance search (the default sort) that the server answered newest first
 * (`relevanceFallback`) and stopped at its scan budget (`incomplete`, `nextCursor`) is "No matches
 * yet" with where it got to and Continue searching, as on the web, not "no results"; Continue
 * searching sends the cursor (no offset, no sort) and keeps the rest of the search.
 */
class HomeSearchIncompleteRelevanceTest {
    @Test
    fun anEmptyIncompleteRelevanceAnswerSaysNoMatchesYetAndContinuesFromItsCursor() = runTest {
        val network = IncompleteRelevanceNetwork()
        val store =
            SharedHomeSearchSavedStore(
                authStore = InMemoryRaftAuthSessionStore(authSessionFixture()),
                savedRepository = EmptySavedRepository,
                searchRepository = RealSearchRepository(InMemoryRaftAuthSessionStore(authSessionFixture()), network),
                scope = backgroundScope,
                searchDebounceMillis = 0L
            )
        assertEquals(SearchSort.Relevance, store.state.value.search.sort)
        store.dispatch(SharedHomeSearchSavedIntent.SearchQueryChanged("release"))
        store.awaitSearch { it.searched && !it.loading && !it.querySearchPending }

        val incomplete = store.state.value.search
        assertEquals(
            listOf(true, true, true, true),
            listOf(incomplete.searched, incomplete.searchIncomplete, incomplete.hasMore, incomplete.relevanceFallback),
            "errorCode=${incomplete.errorCode} queries=${network.queries}",
        )
        assertEquals("2026-09-30T08:00:00.000Z" to "cursor-1", incomplete.searchedThrough to incomplete.nextCursor)
        assertEquals(emptyList(), incomplete.items)

        // The panel's entries (SettingsHomeSearchPanel: a note only while searchIncomplete).
        val note = homeSearchSearchedThroughLabel(incomplete.searchedThrough, null).takeIf { incomplete.searchIncomplete }
        val entries =
            HomeSearchOverlayContent(
                typed = true,
                recent = emptyList(),
                exact = null,
                entityGroups = emptyList(),
                messages = emptyList(),
                messageCount = null,
                searched = incomplete.searched,
                loading = false,
                historyWindowDays = null,
                incompleteNote = note,
            ).entries()
        assertTrue(entries.any { it is HomeSearchOverlayEntry.NoMatchesYet }, "$entries")
        assertTrue(entries.none { it == HomeSearchOverlayEntry.NoResults }, "$entries")

        store.dispatch(SharedHomeSearchSavedIntent.LoadMoreSearch)
        store.awaitSearch { it.items.isNotEmpty() || it.errorCode != null }

        assertEquals(2, network.queries.size)
        val first = network.queries[0].toMap()
        val next = network.queries[1].toMap()
        assertEquals(listOf("0", null, null), listOf(first["offset"], first["cursor"], first["sort"]))
        assertEquals(listOf(null, "cursor-1", null, "release"), listOf(next["offset"], next["cursor"], next["sort"], next["q"]))
        assertTrue(network.headers.all { it[RAFT_CLIENT_CAPABILITIES_HEADER] == "search-incomplete-relevance@1" }, "${network.headers}")
        val after = store.state.value.search
        assertEquals(listOf("message-9"), after.items.mapNotNull { it.lastMessageId?.value })
        assertEquals(false to null, after.searchIncomplete to after.searchedThrough)
    }

    /**
     * RealSearchRepository parses on RaftJsonParseDispatcher (a real thread), so virtual time alone
     * does not deliver the answer: wait for it in real time.
     */
    private suspend fun SharedHomeSearchSavedStore.awaitSearch(done: (SharedHomeSearchPanelState) -> Boolean) {
        withContext(Dispatchers.Default) { withTimeout(10_000) { state.first { done(it.search) } } }
    }

    /** First page: empty, incomplete, relevanceFallback; the cursor page: one hit and complete. */
    private class IncompleteRelevanceNetwork : RaftNetworkClient {
        val queries = mutableListOf<List<Pair<String, String>>>()
        val headers = mutableListOf<Map<String, String>>()

        override suspend fun requestWithHeaders(
            priority: DataRequestPriority,
            path: String,
            headers: Map<String, String>,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            this.headers += headers
            return request(priority, path, method, query, serverIdOverride, bodyText)
        }

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            check(path.trim('/') == "messages/search") { "unexpected $method $path" }
            queries += query
            val body =
                if (query.none { it.first == "cursor" }) {
                    """{"results":[],"hasMore":false,"incomplete":true,"nextCursor":"cursor-1","searchedThrough":"2026-09-30T08:00:00.000Z","searchedMessages":10000,"relevanceFallback":"too_broad","historyLimited":false}"""
                } else {
                    """{"results":[{"id":"message-9","seq":9,"channelId":"channel-1","channelName":"general","channelType":"channel","parentChannelId":"channel-1","parentChannelName":"general","parentChannelType":"channel","senderId":"user-1","senderType":"user","senderName":"Artin","content":"release","snippet":"release","createdAt":"2026-09-29T00:00:00Z"}],"hasMore":false,"relevanceFallback":"too_broad","historyLimited":false}"""
                }
            return HomeNetworkResponse(code = 200, bodyText = body)
        }
    }
}
