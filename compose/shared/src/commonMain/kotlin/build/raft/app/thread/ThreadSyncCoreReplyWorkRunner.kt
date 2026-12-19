package build.raft.app.thread

import build.raft.app.data.RaftStoreThreading
import build.raft.app.nav.RaftConversationOpenAttribution
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * #proj-mobile:#269: runs a thread store's SyncCore reply-store work (the rebaseline commit after a
 * refresh or secondary hydration, and the monotonic summary ingest: O(reply parents) scans and
 * merges under the store lock). Since 1.42.0 that work ran inline on the store's main-thread scope
 * on every conversation refresh, inside the open transition.
 *
 * Called on the main thread, the work goes to [dispatcher], one serial queue per store, so commits
 * and ingests keep the order they were issued in; called anywhere else it runs inline. Queued work
 * starts [CoroutineStart.ATOMIC]: it still runs if the store's scope is cancelled first, so a
 * started rebaseline generation is never left parked in the SyncCore store. The SyncCore store is
 * thread-safe and generation-fenced: a commit that lost to a newer rebaseline folds monotonically,
 * the path an overlapping refresh and secondary hydration already took.
 *
 * Each run inside an open transition window reports its duration and thread to
 * [RaftConversationOpenAttribution].
 */
internal class ThreadSyncCoreReplyWorkRunner(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val isOnMainThread: () -> Boolean = { RaftStoreThreading.isOnMainThread },
) {
    fun run(work: () -> Unit) {
        if (isOnMainThread()) {
            scope.launch(dispatcher, start = CoroutineStart.ATOMIC) { timed(work) }
        } else {
            timed(work)
        }
    }

    private fun timed(work: () -> Unit) {
        if (!RaftConversationOpenAttribution.isTiming()) {
            work()
            return
        }
        val started = TimeSource.Monotonic.markNow()
        work()
        RaftConversationOpenAttribution.recordReplyRebaseline(
            durationNanos = started.elapsedNow().inWholeNanoseconds,
            onMain = isOnMainThread(),
        )
    }
}
