package build.raft.app.data

import build.raft.app.activityArrivedTopRowKeys
import build.raft.app.activityPillKeysAfterChange
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `#raft-architecture:01d79dc0` / Hands `3b977610` (Web `loadInbox` + `preserveLoadedInboxTail`
 * parity): a refresh of a deep-loaded Activity list reads one window at `offset = 0` with
 * `limit <= 100` in a single request and preserves the loaded All tail below it instead of
 * chaining sequential `offset = 0 / 100 / 200` pages that can drop rows moving across boundaries.
 */
class SharedActivityStoreProgressiveRefreshTest {
    private val rows = (0 until 250).map { index -> activityItem("r$index") }

    /** Every read suspends until the test answers it, in call order. */
    private class ScriptedInboxRepository : InboxRepository {
        data class Call(val offset: Int, val limit: Int, val answer: CompletableDeferred<DataResult<InboxSnapshot>>)

        val calls = mutableListOf<Call>()

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> =
            Call(0, limit, CompletableDeferred()).also { calls += it }.answer.await()

        override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int): DataResult<InboxSnapshot> =
            Call(offset, limit, CompletableDeferred()).also { calls += it }.answer.await()

        override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier): DataResult<InboxDoneResult> =
            DataResult.Content(InboxDoneResult(channelId))

        fun answer(callIndex: Int, result: DataResult<InboxSnapshot>) {
            calls[callIndex].answer.complete(result)
        }
    }

    private fun page(
        items: List<InboxItem>,
        nextOffset: Int,
        hasMore: Boolean = true,
        totalCount: Int = 250,
        totalUnreadCount: Int = 0
    ) =
        DataResult.Content(
            snapshot(
                items,
                hasMore = hasMore,
                nextOffset = nextOffset,
                totalCount = totalCount,
                totalUnreadCount = totalUnreadCount
            )
        )

    /** Loads [rows] as the user scrolled them in: 100 + 100 + 50 (250 loaded rows). */
    private fun loadedStore(
        scope: CoroutineScope,
        inbox: ScriptedInboxRepository,
        logs: MutableList<String> = mutableListOf(),
        tailHasMore: Boolean = false,
        totalCount: Int = 250
    ): SharedActivityStore {
        val store = activityStore(scope, inbox, diagnosticsLogger = { line -> logs += line })
        store.dispatch(SharedActivityIntent.LoadInitial)
        inbox.answer(0, page(rows.take(100), nextOffset = 100, totalCount = totalCount))
        store.dispatch(SharedActivityIntent.LoadMore)
        inbox.answer(1, page(rows.slice(100 until 200), nextOffset = 200, totalCount = totalCount))
        store.dispatch(SharedActivityIntent.LoadMore)
        inbox.answer(2, page(rows.slice(200 until 250), nextOffset = 250, hasMore = tailHasMore, totalCount = totalCount))
        assertEquals(250, store.state.value.items.size)
        return store
    }

    private val SharedActivityStore.keys: List<String>
        get() = state.value.items.map(InboxItem::key)

    @Test
    fun deepLoadedRefreshReadsOneSingleWindowAndPreservesTheLoadedTail() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val inbox = ScriptedInboxRepository()
        val logs = mutableListOf<String>()
        val store = loadedStore(scope, inbox, logs)
        val fresh = activityItem("fresh", unreadCount = 2)

        store.dispatch(SharedActivityIntent.Refresh)
        assertEquals(listOf(0 to 100), inbox.calls.drop(3).map { it.offset to it.limit }, "refresh reads one <=100 window")
        assertTrue(store.state.value.refreshing)

        inbox.answer(3, page(listOf(fresh) + rows.take(99), nextOffset = 100, totalCount = 251, totalUnreadCount = 2))

        // No continuation loadMore calls were issued; the loaded tail below stays intact without duplicates.
        assertEquals(listOf(0 to 100), inbox.calls.drop(3).map { it.offset to it.limit })
        assertEquals(listOf(fresh.key) + rows.map(InboxItem::key), store.keys, "window on top, loaded tail below, none twice")
        assertEquals(2, store.state.value.totalUnreadCount)
        assertEquals(250, store.state.value.nextOffset)
        assertFalse(store.state.value.hasMore, "all 251 rows are already loaded")
        assertFalse(store.state.value.refreshing)
        assertNull(store.state.value.errorCode)
        assertTrue(logs.any { "refresh=true" in it && "result=content items=100" in it }, logs.joinToString("\n"))
        scope.cancel()
    }

    @Test
    fun pullSpinnerEndsInOneWindowAndPreservesHasMoreWhenMoreRowsExistPastTail() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val inbox = ScriptedInboxRepository()
        val store = loadedStore(scope, inbox, tailHasMore = true, totalCount = 400)

        store.dispatch(SharedActivityIntent.PullRefresh)
        assertTrue(store.state.value.pullRefreshing)

        inbox.answer(3, page(rows.take(100), nextOffset = 100, hasMore = true, totalCount = 400))

        assertEquals(4, inbox.calls.size, "only one request for pull refresh")
        assertFalse(store.state.value.pullRefreshing)
        assertFalse(store.state.value.refreshing)
        assertEquals(rows.map(InboxItem::key), store.keys)
        assertTrue(store.state.value.hasMore, "still more rows beyond the preserved 250-row tail")
        assertEquals(250, store.state.value.nextOffset)

        // LoadMore continues past the preserved tail at offset 250.
        store.dispatch(SharedActivityIntent.LoadMore)
        assertEquals(250 to 30, inbox.calls.last().let { it.offset to it.limit })
        scope.cancel()
    }

    @Test
    fun singleWindowRefreshNeverDropsARowThatMovedFromTailIntoTheFirstPageAfterReadStarted() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val inbox = ScriptedInboxRepository()
        val store = loadedStore(scope, inbox)
        // r160 moved up before the single window read; r150 stayed below row 100 in this read
        // (even if the server promotes r150 immediately afterward, no second offset=100 read runs).
        val early = rows[160].copy(latestActivityMessageId = MessageId("newer-r160"), unreadCount = 1)
        val served1 = listOf(early) + rows.take(99)

        store.dispatch(SharedActivityIntent.Refresh)
        inbox.answer(3, page(served1, nextOffset = 100, hasMore = true, totalCount = 250, totalUnreadCount = 1))

        assertEquals(4, inbox.calls.size, "no second offset page that could miss r150")
        val final = store.keys
        assertEquals(final.distinct(), final, "no row listed twice")
        assertEquals(rows.map(InboxItem::key).toSet(), final.toSet(), "neither r150 nor any other tail row is dropped")
        assertEquals(early.key, final.first())
        scope.cancel()
    }

    @Test
    fun singleWindowWithHasMoreFalseDropsStaleTailRows() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val inbox = ScriptedInboxRepository()
        val store = loadedStore(scope, inbox)

        store.dispatch(SharedActivityIntent.Refresh)
        // Server list shrunk to 40 rows total (hasMore = false): stale tail is not kept.
        inbox.answer(3, page(rows.take(40), nextOffset = 40, hasMore = false, totalCount = 40))

        assertEquals(rows.take(40).map(InboxItem::key), store.keys)
        assertFalse(store.state.value.hasMore)
        scope.cancel()
    }

    @Test
    fun theNewUpdatesPillCountsTheRefreshedWindowArrivalsOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val inbox = ScriptedInboxRepository()
        val store = loadedStore(scope, inbox)
        val bumped = rows[40].copy(lastMessageId = MessageId("newer-r40"), latestActivityMessageId = MessageId("newer-r40"), unreadCount = 1)
        val fresh = activityItem("fresh", unreadCount = 1)
        val served = listOf(fresh, bumped) + rows.filterNot { it.key == bumped.key }

        val before = store.state.value.items
        store.dispatch(SharedActivityIntent.Refresh)
        inbox.answer(3, page(served.take(100), nextOffset = 100, totalCount = 251, totalUnreadCount = 2))
        val after = store.state.value.items

        assertEquals(setOf(fresh.key, bumped.key), activityArrivedTopRowKeys(before, after))
        val pill = activityPillKeysAfterChange(emptySet(), before, after, listAtTop = false)
        assertEquals(setOf(fresh.key, bumped.key), pill)
        assertEquals(served.map(InboxItem::key), after.map(InboxItem::key))
        scope.cancel()
    }

    @Test
    fun pullOverInFlightSingleWindowRefreshJoinsInsteadOfRestarting() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val inbox = ScriptedInboxRepository()
        val logs = mutableListOf<String>()
        val store = loadedStore(scope, inbox, logs)

        store.dispatch(SharedActivityIntent.Refresh)
        store.dispatch(SharedActivityIntent.PullRefresh)

        assertTrue(store.state.value.pullRefreshing)
        assertEquals(4, inbox.calls.size, "pull joined the in-flight refresh")
        assertTrue(logs.any { "phase=pull_joined" in it }, logs.joinToString("\n"))
        inbox.answer(3, page(rows.take(100), nextOffset = 100, totalCount = 250))
        assertFalse(store.state.value.pullRefreshing)
        scope.cancel()
    }
}
