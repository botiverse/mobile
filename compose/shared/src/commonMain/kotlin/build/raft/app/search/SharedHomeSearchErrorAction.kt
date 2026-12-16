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
 * Web `useMessageSearchQuery` (`slock#19259`): when loading more results hits a scoped 422
 * `SEARCH_TIMEOUT` while earlier hits stay on screen, show a warning toast guiding the user to
 * narrow the Time filter.
 */
internal fun shouldShowSearchRangeTimeoutLoadMoreToast(
    errorCode: String?,
    errorOnLoadMore: Boolean,
): Boolean = errorOnLoadMore && errorCode == SearchErrorCodeRangeTimeout
