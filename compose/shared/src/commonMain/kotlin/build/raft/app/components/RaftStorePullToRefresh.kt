package build.raft.app.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.designsystem.components.RaftPullToRefresh

// The store side of pull-to-refresh: the gesture and the indicator are the design system's RaftPullToRefresh.

/**
 * Whether a page header's refresh spinner shows (artin task #22). While the user's pull owns the
 * refresh, the pull indicator is the only refresh chrome: the header spinner would duplicate it.
 * Refreshes the user did not pull keep the header spinner.
 */
internal fun raftHeaderRefreshIndicatorVisible(refreshing: Boolean, pullRefreshing: Boolean): Boolean =
    refreshing && !pullRefreshing

/**
 * Hoistable pull state of [RaftStorePullToRefreshBox], so a page header can tell a pulled refresh
 * from any other refresh of the same store flag ([raftHeaderRefreshIndicatorVisible]).
 */
internal class RaftStorePullRefreshState {
    var pulled by mutableStateOf(false)
        internal set

    /** The store is refreshing because of a pull on this box. */
    fun pullRefreshing(refreshing: Boolean): Boolean = refreshing && pulled

    /** The header spinner for the same [refreshing] flag: hidden while the pull indicator shows. */
    fun headerRefreshing(refreshing: Boolean): Boolean =
        raftHeaderRefreshIndicatorVisible(refreshing, pullRefreshing(refreshing))
}

@Composable
internal fun rememberRaftStorePullRefreshState(): RaftStorePullRefreshState = remember { RaftStorePullRefreshState() }

/**
 * [RaftPullToRefresh] over a store whose [refreshing] flag also covers refreshes the user did
 * not pull (open, resume, realtime, retry). The indicator follows only a refresh this box asked
 * for; a pull while the store is already refreshing joins that refresh instead of starting
 * another, so [onRefresh] (the page's store Refresh intent) runs once per idle pull.
 */
@Composable
internal fun RaftStorePullToRefreshBox(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    silent: Boolean = false,
    onSilentRefresh: () -> Unit = {},
    contentAlignment: Alignment = Alignment.TopStart,
    pullState: RaftStorePullRefreshState = rememberRaftStorePullRefreshState(),
    content: @Composable BoxScope.() -> Unit,
) {
    LaunchedEffect(refreshing, silent) {
        if (!refreshing || silent) pullState.pulled = false
    }
    // A hoisted state outlives this box: if the box leaves mid-refresh, nothing would clear the
    // pull, and a later refresh the user did not pull would read as pulled.
    DisposableEffect(pullState) {
        onDispose { pullState.pulled = false }
    }
    val latestRefreshing by rememberUpdatedState(refreshing)
    RaftPullToRefresh(
        isRefreshing = if (silent) false else pullState.pullRefreshing(refreshing),
        onRefresh = {
            if (!silent) {
                pullState.pulled = true
                if (!latestRefreshing) onRefresh()
            }
        },
        modifier = modifier,
        enabled = enabled,
        silent = silent,
        onSilentRefresh = onSilentRefresh,
        contentAlignment = contentAlignment,
        content = content,
    )
}
