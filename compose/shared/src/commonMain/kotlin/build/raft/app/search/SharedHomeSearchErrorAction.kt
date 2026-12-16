package build.raft.app

import build.raft.app.data.SearchErrorCodeQueryTooBroad
import build.raft.app.data.SearchErrorCodeRangeTimeout
import build.raft.app.data.SearchSort
import build.raft.app.data.SharedHomeSearchSavedIntent

/** A broad relevance query cannot recover by retrying the same request. */
internal fun sharedHomeSearchErrorAction(code: String, sort: SearchSort): SharedHomeSearchSavedIntent? =
    when {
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
