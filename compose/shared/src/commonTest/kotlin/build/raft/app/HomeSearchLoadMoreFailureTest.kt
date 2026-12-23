package build.raft.app

import build.raft.app.data.SearchErrorCodeCursorInvalid
import build.raft.app.data.SearchErrorCodeQueryTooBroad
import build.raft.app.data.SearchErrorCodeRangeTimeout
import build.raft.app.data.SearchErrorCodeTimeout
import build.raft.app.data.SearchErrorCodeUnavailable
import build.raft.app.data.SearchSort
import build.raft.app.data.SharedHomeSearchPanelState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The banner in place of Load more after a failed next page (web `SearchLoadMoreFooter`, slock#19813). */
class HomeSearchLoadMoreFailureTest {
    private fun failed(code: String) =
        SharedHomeSearchPanelState(query = "release", hasMore = true, errorCode = code, errorOnLoadMore = true)

    @Test
    fun aTimedOutRankedPageOffersNewestFirst() {
        for (code in listOf(SearchErrorCodeTimeout, SearchErrorCodeRangeTimeout)) {
            assertEquals(HomeSearchLoadMoreFailure(timedOut = true, offersNewestFirst = true), failed(code).loadMoreFailure(), code)
        }
    }

    @Test
    fun aTimedOutPageAlreadyNewestFirstOffersRetryOnly() {
        val retryOnly = HomeSearchLoadMoreFailure(timedOut = true, offersNewestFirst = false)
        val timedOut = failed(SearchErrorCodeTimeout)
        assertEquals(retryOnly, timedOut.copy(sort = SearchSort.Recent).loadMoreFailure())
        assertEquals(retryOnly, timedOut.copy(relevanceFallback = true).loadMoreFailure())
        assertEquals(retryOnly, timedOut.copy(query = " ").loadMoreFailure())
    }

    @Test
    fun anyOtherFailureOffersRetryOnly() {
        val codes =
            listOf(SearchErrorCodeUnavailable, SearchErrorCodeCursorInvalid, SearchErrorCodeQueryTooBroad, "server_unavailable", "search_network")
        for (code in codes) {
            assertEquals(HomeSearchLoadMoreFailure(timedOut = false, offersNewestFirst = false), failed(code).loadMoreFailure(), code)
        }
    }

    @Test
    fun noBannerWithoutAFailedNextPage() {
        assertNull(SharedHomeSearchPanelState(query = "release", hasMore = true).loadMoreFailure())
        assertNull(failed(SearchErrorCodeTimeout).copy(errorOnLoadMore = false).loadMoreFailure())
        assertNull(failed(SearchErrorCodeTimeout).copy(loadingMore = true).loadMoreFailure())
    }
}
