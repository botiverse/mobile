package build.raft.app

import build.raft.app.data.SearchErrorCodeQueryTooBroad
import build.raft.app.data.SearchErrorCodeRangeTimeout
import build.raft.app.data.SearchErrorCodeTimeout
import build.raft.app.data.SearchErrorCodeWordTooLong
import build.raft.app.data.SearchSort
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeSearchSavedIntent

/**
 * A broad relevance query cannot recover by retrying the same request; a word too long for search
 * (`search_word_too_long`, `slock#20250`) has no retry action at all.
 */
internal fun sharedHomeSearchErrorAction(code: String, sort: SearchSort): SharedHomeSearchSavedIntent? =
    when {
        code == SearchErrorCodeWordTooLong -> null
        code != SearchErrorCodeQueryTooBroad -> SharedHomeSearchSavedIntent.RefreshSearch
        sort != SearchSort.Recent -> SharedHomeSearchSavedIntent.SetSearchSort(SearchSort.Recent)
        else -> null
    }

/**
 * Web `useMessageSearchQuery` (`slock#19259`): when a scoped 422 `SEARCH_TIMEOUT` occurs while the
 * inline initial-search error banner is not shown (loading more results, keeping existing message,
 * entity, or artifact rows on screen during an in-place refresh/filter change, or inside the `⌘K`
 * search overlay), show a warning toast guiding the user to narrow the Time filter.
 */
internal fun shouldShowSearchRangeTimeoutToast(
    errorCode: String?,
    errorOnLoadMore: Boolean,
    hasSearchRows: Boolean,
    inlineBannerSupported: Boolean = true,
): Boolean =
    errorCode == SearchErrorCodeRangeTimeout &&
        (errorOnLoadMore || hasSearchRows || !inlineBannerSupported)

/** What the banner below the message hits says about a next page that failed. */
internal data class HomeSearchLoadMoreFailure(val timedOut: Boolean, val offersNewestFirst: Boolean)

/**
 * The failed next page (web `SearchLoadMoreFooter`, slock#19813), else null. A ranked page that
 * timed out would time out again, so it also offers the same search newest first, unless the hits
 * already are: that sort, a filter-only search, or `relevanceFallback`.
 */
internal fun SharedHomeSearchPanelState.loadMoreFailure(): HomeSearchLoadMoreFailure? {
    val code = errorCode
    if (!errorOnLoadMore || code == null || loadingMore) return null
    val timedOut = code == SearchErrorCodeTimeout || code == SearchErrorCodeRangeTimeout
    val newestFirst = sort == SearchSort.Recent || relevanceFallback || query.isBlank()
    return HomeSearchLoadMoreFailure(timedOut = timedOut, offersNewestFirst = timedOut && !newestFirst)
}
