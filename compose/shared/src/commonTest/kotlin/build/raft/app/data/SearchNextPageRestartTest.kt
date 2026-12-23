package build.raft.app.data

import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Asking again after a failed next page (web `classifyNextPageFailure`, slock#19844): when the
 * server cannot go on with a list it continued by cursor, the same search starts over from its
 * first page; every other failure, and any page by offset, asks for the same page again.
 */
class SearchNextPageRestartTest {
    @Test
    fun aCursorPageThatIsUnavailableStartsTheSearchOver() = runTest {
        assertRetry(backgroundScope, cursor = "r1.next", status = 503, code = "SEARCH_UNAVAILABLE", restarts = true)
    }

    @Test
    fun aRefusedCursorStartsTheSearchOver() = runTest {
        assertRetry(backgroundScope, cursor = "r1.next", status = 400, code = "search_cursor_invalid", restarts = true)
    }

    @Test
    fun anOffsetPageThatIsUnavailableIsAskedForAgain() = runTest {
        assertRetry(backgroundScope, cursor = null, status = 503, code = "SEARCH_UNAVAILABLE", restarts = false)
    }

    @Test
    fun anyOtherFailureOfACursorPageAsksForThatPageAgain() = runTest {
        assertRetry(backgroundScope, cursor = "r1.next", status = 503, code = "SEARCH_TIMEOUT", restarts = false)
        assertRetry(backgroundScope, cursor = "r1.next", status = 500, code = "OTHER", restarts = false)
        assertRetry(backgroundScope, cursor = "r1.next", status = 400, code = "OTHER", restarts = false)
        assertRetry(backgroundScope, cursor = "r1.next", status = 503, code = null, restarts = false)
    }

    @Test
    fun aRestartThatFailsKeepsTheRowsAndStartsOverAgain() = runTest {
        val network = FailingNextPageNetwork(cursor = "r1.next", status = 503, code = "SEARCH_UNAVAILABLE")
        val store = searchStore(backgroundScope, network)
        store.failNextPage()
        val rows = store.state.value.search.items

        network.firstPageFails = true
        store.dispatch(SharedHomeSearchSavedIntent.LoadMoreSearch)
        store.awaitSearch { it.errorSequence == 2L }
        assertEquals(rows, store.state.value.search.items)
        assertEquals(true, store.state.value.search.errorOnLoadMore, "said below the rows, with Retry")

        network.firstPageFails = false
        store.dispatch(SharedHomeSearchSavedIntent.LoadMoreSearch)
        store.awaitSearch { it.settledWithoutError() }
        val (first, _, restart, again) = network.queries
        assertEquals(listOf(first, first), listOf(restart, again))
        assertEquals(false, store.state.value.search.nextPageRestartsSearch)
    }

    private suspend fun assertRetry(scope: CoroutineScope, cursor: String?, status: Int, code: String?, restarts: Boolean) {
        val case = "cursor=$cursor $status $code"
        val network = FailingNextPageNetwork(cursor, status, code)
        val store = searchStore(scope, network)
        store.failNextPage()
        val failed = store.state.value.search
        assertEquals(listOf("message-0"), failed.items.mapNotNull { it.lastMessageId?.value }, case)
        assertEquals(restarts, failed.nextPageRestartsSearch, case)

        store.dispatch(SharedHomeSearchSavedIntent.LoadMoreSearch)
        store.awaitSearch { if (restarts) it.settledWithoutError() else it.errorSequence == 2L }

        assertEquals(3, network.queries.size, case)
        val (first, next, retry) = network.queries
        val firstParams = first.toMap()
        assertEquals(
            listOf("release", "recent", "user-2", "0", null),
            listOf("q", "sort", "senderId", "offset", "cursor").map { firstParams[it] },
            case,
        )
        val nextParams = next.toMap()
        assertEquals(if (cursor == null) "1" to null else null to cursor, nextParams["offset"] to nextParams["cursor"], case)
        assertEquals(if (restarts) first else next, retry, case)
    }

    private fun searchStore(scope: CoroutineScope, network: RaftNetworkClient): SharedHomeSearchSavedStore {
        val auth = InMemoryRaftAuthSessionStore(authSessionFixture())
        return SharedHomeSearchSavedStore(
            authStore = auth,
            savedRepository = EmptySavedRepository,
            searchRepository = RealSearchRepository(auth, network),
            scope = scope,
            searchDebounceMillis = 0L,
        )
    }

    private suspend fun SharedHomeSearchSavedStore.failNextPage() {
        dispatch(SharedHomeSearchSavedIntent.SetSearchSort(SearchSort.Recent))
        dispatch(SharedHomeSearchSavedIntent.SetSearchSender("user-2"))
        dispatch(SharedHomeSearchSavedIntent.SearchQueryChanged("release"))
        awaitSearch { it.items.isNotEmpty() && !it.loading }
        dispatch(SharedHomeSearchSavedIntent.LoadMoreSearch)
        awaitSearch { it.errorSequence == 1L }
    }

    private fun SharedHomeSearchPanelState.settledWithoutError(): Boolean =
        errorCode == null && !loading && !refreshing && !loadingMore

    /** RealSearchRepository parses on a real thread, so wait for its answer in real time. */
    private suspend fun SharedHomeSearchSavedStore.awaitSearch(done: (SharedHomeSearchPanelState) -> Boolean) {
        withContext(Dispatchers.Default) { withTimeout(10_000) { state.first { done(it.search) } } }
    }

    /** One hit with more to come; every next page fails with [status] and [code]. */
    private class FailingNextPageNetwork(
        private val cursor: String?,
        private val status: Int,
        private val code: String?,
    ) : RaftNetworkClient {
        val queries = mutableListOf<List<Pair<String, String>>>()
        var firstPageFails = false

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            queries += query
            val firstPage = query.any { it == ("offset" to "0") }
            if (!firstPage || firstPageFails) {
                val codeField = code?.let { ""","code":"$it"""" }.orEmpty()
                return HomeNetworkResponse(status, null, """{"error":"failed"$codeField}""")
            }
            val cursorField = cursor?.let { ""","nextCursor":"$it"""" }.orEmpty()
            return HomeNetworkResponse(
                200,
                """{"results":[{"id":"message-0","seq":1,"channelId":"channel-1","channelName":"general","channelType":"channel","parentChannelId":"channel-1","parentChannelName":"general","parentChannelType":"channel","senderId":"user-2","senderType":"user","senderName":"Alice","content":"release","snippet":"release","createdAt":"2026-10-01T00:00:00Z"}],"hasMore":true$cursorField}""",
            )
        }
    }
}
