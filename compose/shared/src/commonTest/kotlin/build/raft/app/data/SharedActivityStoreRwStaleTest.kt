package build.raft.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task #164: `GET /channels/inbox` while the read warehouse is behind. The answers are the
 * server's (botiverse/slock f6ace2b9): `routes/rwStaleRead.ts` serves a remembered first page
 * with `X-Raft-Stale: rw_overloaded`; past 5 minutes or with nothing remembered
 * `routes/errorResponse.ts` answers `503` + `Retry-After: 2` +
 * `{"error":"Temporarily overloaded, retry shortly","code":"rw_overloaded","retryable":true}`.
 *
 * Runs the real [RealInboxRepository] (header and error parsing) under [SharedActivityStore] on
 * virtual time. The inbox's own single overload retry (2 s) is part of every 503 here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreRwStaleTest {

    @Test
    fun overloadKeepsTheShownRowsAndMarksThemStale() = runTest {
        val network = ScriptedInboxNetwork(this, listOf(fresh("general" to 3, "random" to 2), rwOverloadedInboxResponse(), rwOverloadedInboxResponse()))
        val store = store(network)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.Refresh)
        settleOverloadRetry()

        val state = store.state.value
        assertEquals(listOf("channel:general", "channel:random"), state.items.map(InboxItem::key))
        assertEquals(5, state.totalUnreadCount, "the counts are kept, never zeroed")
        assertTrue(state.stale)
        assertEquals("server_unavailable", state.errorCode, "the typed error is attached beside the kept rows")
    }

    @Test
    fun aRememberedPageNeverReplacesShownRowsButMarksThemStale() = runTest {
        val network = ScriptedInboxNetwork(this, listOf(fresh("general" to 3), rwStaleInboxResponse(fresh())))
        val store = store(network)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()

        val state = store.state.value
        assertEquals(listOf("channel:general"), state.items.map(InboxItem::key), "an empty remembered page is not 'No activity'")
        assertEquals(3, state.totalUnreadCount)
        assertTrue(state.stale)
        assertNull(state.errorCode)
    }

    @Test
    fun aFreshAnswerClearsStaleThroughOneBackgroundRecoveryRead() = runTest {
        val network =
            ScriptedInboxNetwork(this, listOf(fresh("general" to 3), rwStaleInboxResponse(fresh("general" to 9)), fresh("general" to 1)))
        val store = store(network)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertTrue(store.state.value.stale)
        assertEquals(2, network.requestTimes.size)

        advanceTimeBy(RecoveryDelayMillis - 1)
        runCurrent()
        assertEquals(2, network.requestTimes.size, "no read before the backoff")
        advanceTimeBy(1)
        runCurrent()

        val state = store.state.value
        assertEquals(3, network.requestTimes.size, "exactly one recovery read")
        assertFalse(state.stale, "the fresh answer clears the notice")
        assertEquals(1, state.totalUnreadCount, "and its counts apply")
        advanceTimeBy(10 * RecoveryDelayMillis)
        runCurrent()
        assertEquals(3, network.requestTimes.size, "nothing more is scheduled once fresh")
    }

    @Test
    fun coldStartWithACacheAndAnOverloadShowsTheCacheAsStale() = runTest {
        val storage = InMemoryPersistStorage()
        val first = store(ScriptedInboxNetwork(this, listOf(fresh("general" to 3, "random" to 2))), storage)
        first.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val reopened = store(ScriptedInboxNetwork(this, listOf(rwOverloadedInboxResponse(), rwOverloadedInboxResponse())), storage)
        reopened.dispatch(SharedActivityIntent.LoadInitial)
        settleOverloadRetry()

        val state = reopened.state.value
        assertEquals(listOf("channel:general", "channel:random"), state.items.map(InboxItem::key))
        assertEquals(5, state.totalUnreadCount)
        assertTrue(state.stale)
    }

    /**
     * A normal open shows the disk cache without the notice; once a non-empty remembered page
     * arrives on cold start (disk cache has unknown age), it replaces the disk cache and raises
     * the stale notice (Hands 46bd7a6b).
     */
    @Test
    fun coldStartShowsTheCacheWithoutTheNoticeUntilTheServerSaysItIsStale() = runTest {
        val storage = InMemoryPersistStorage()
        val first = store(ScriptedInboxNetwork(this, listOf(fresh("general" to 3))), storage)
        first.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val answer = CompletableDeferred<Unit>()
        val reopened = store(ScriptedInboxNetwork(this, listOf(rwStaleInboxResponse(fresh("general" to 9))), gate = answer), storage)
        reopened.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(listOf("channel:general"), reopened.state.value.items.map(InboxItem::key), "the cache is shown")
        assertFalse(reopened.state.value.stale, "no notice before the server answers")

        answer.complete(Unit)
        runCurrent()
        assertTrue(reopened.state.value.stale)
        assertEquals(9, reopened.state.value.totalUnreadCount, "the non-empty remembered page replaces an unknown-age disk cache")
    }

    /**
     * Hands 46bd7a6b: cold start hydrates an hours-old disk cache and receives `200 OK` +
     * `X-Raft-Stale: rw_slow`. The non-empty remembered page (<=60s old) must replace the disk
     * cache without paging, while preserving local read and done overlays on top of it.
     */
    @Test
    fun coldStartWithCacheAppliesNonEmptyRwSlowAndPreservesLocalReadAndDoneOverlays() = runTest {
        val storage = InMemoryPersistStorage()
        val first = store(ScriptedInboxNetwork(this, listOf(fresh("general" to 3, "random" to 2, "old" to 1))), storage)
        first.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val answer = CompletableDeferred<Unit>()
        val logs = mutableListOf<String>()
        val reopened =
            store(
                network =
                    ScriptedInboxNetwork(
                        this,
                        listOf(rwStaleInboxResponse(fresh("general" to 3, "random" to 2, "fresh" to 4), reason = "rw_slow")),
                        gate = answer,
                    ),
                storage = storage,
                diagnostics = logs,
            )
        reopened.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val cachedGeneral = reopened.state.value.items.first { it.key == "channel:general" }
        val cachedRandom = reopened.state.value.items.first { it.key == "channel:random" }
        reopened.dispatch(SharedActivityIntent.MarkRead(cachedGeneral))
        reopened.dispatch(SharedActivityIntent.MarkDone(cachedRandom))
        runCurrent()

        answer.complete(Unit)
        runCurrent()

        val state = reopened.state.value
        assertEquals(listOf("channel:general", "channel:fresh"), state.items.map(InboxItem::key))
        assertEquals(0, state.items.first { it.key == "channel:general" }.unreadCount, "local read overlay is preserved")
        assertEquals(4, state.totalUnreadCount, "locally read and done rows stay subtracted from unread count")
        assertTrue(state.stale)
        assertNull(state.errorCode)
        assertTrue(logs.any { it.contains("staleReason=rw_slow") && !it.contains("keptShown=true") && it.contains("shownUnread=4") })
    }

    @Test
    fun coldStartWithCacheKeepsRowsWhenRwSlowReturnsEmptyPage() = runTest {
        val storage = InMemoryPersistStorage()
        val first = store(ScriptedInboxNetwork(this, listOf(fresh("general" to 3))), storage)
        first.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val logs = mutableListOf<String>()
        val reopened =
            store(
                network = ScriptedInboxNetwork(this, listOf(rwStaleInboxResponse(fresh(), reason = "rw_slow"))),
                storage = storage,
                diagnostics = logs,
            )
        reopened.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val state = reopened.state.value
        assertEquals(listOf("channel:general"), state.items.map(InboxItem::key), "an empty rw_slow page never wipes cached rows")
        assertEquals(3, state.totalUnreadCount)
        assertTrue(state.stale)
        assertTrue(logs.any { it.contains("staleReason=rw_slow") && it.contains("keptShown=true") && it.contains("shownUnread=3") })
    }

    @Test
    fun recentFreshReadIsKeptWithinStaleWindowAndReplacedAfterWindowExpires() = runTest {
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(
                    fresh("general" to 3),
                    rwStaleInboxResponse(fresh("general" to 7), reason = "rw_slow"),
                    rwStaleInboxResponse(fresh("general" to 9), reason = "rw_slow"),
                    fresh("general" to 2),
                    rwStaleInboxResponse(fresh("general" to 6), reason = "rw_overloaded"),
                    rwStaleInboxResponse(fresh("general" to 8), reason = "rw_overloaded"),
                ),
            )
        val store = store(network, recoveryDelayMillis = 600_000L)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(3, store.state.value.totalUnreadCount)

        // Within rw_slow 60s server cache window: keep the fresher in-session read.
        advanceTimeBy(RaftStaleSoftMaxAgeMillis / 2)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(3, store.state.value.totalUnreadCount)
        assertTrue(store.state.value.stale)

        // Past rw_slow 60s window: server's <=60s remembered page is now fresher than our shown copy.
        advanceTimeBy(RaftStaleSoftMaxAgeMillis)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(9, store.state.value.totalUnreadCount)
        assertTrue(store.state.value.stale)

        // Fresh read resets the window for rw_overloaded (5m).
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(2, store.state.value.totalUnreadCount)
        assertFalse(store.state.value.stale)

        advanceTimeBy(RaftStaleOverloadMaxAgeMillis / 2)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(2, store.state.value.totalUnreadCount)
        assertTrue(store.state.value.stale)

        advanceTimeBy(RaftStaleOverloadMaxAgeMillis)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(8, store.state.value.totalUnreadCount)
        assertTrue(store.state.value.stale)
    }

    @Test
    fun subsequentRwSlowRefreshesAdvanceShownData() = runTest {
        val storage = InMemoryPersistStorage()
        val first = store(ScriptedInboxNetwork(this, listOf(fresh("old" to 1))), storage)
        first.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val reopened =
            store(
                network =
                    ScriptedInboxNetwork(
                        this,
                        listOf(
                            rwStaleInboxResponse(fresh("mid" to 2), reason = "rw_slow"),
                            rwStaleInboxResponse(fresh("newest" to 5), reason = "rw_slow"),
                        ),
                    ),
                storage = storage,
                recoveryDelayMillis = 600_000L,
            )
        reopened.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(listOf("channel:mid"), reopened.state.value.items.map(InboxItem::key))
        assertEquals(2, reopened.state.value.totalUnreadCount)

        reopened.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(listOf("channel:newest"), reopened.state.value.items.map(InboxItem::key))
        assertEquals(5, reopened.state.value.totalUnreadCount)
        assertTrue(reopened.state.value.stale)
    }

    @Test
    fun freshReadOnAllDoesNotBlockRwSlowOnAnotherFilter() = runTest {
        val storage = InMemoryPersistStorage()
        val seed = store(ScriptedInboxNetwork(this, listOf(fresh("old" to 1), fresh("old-unread" to 1))), storage)
        seed.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        seed.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        seed.dispatch(SharedActivityIntent.SetFilter(InboxFilter.All))
        runCurrent()

        val reopened =
            store(
                network =
                    ScriptedInboxNetwork(
                        this,
                        listOf(
                            fresh("all-fresh" to 2),
                            rwStaleInboxResponse(fresh("unread-fresh" to 4), reason = "rw_slow"),
                        ),
                    ),
                storage = storage,
                recoveryDelayMillis = 600_000L,
            )
        reopened.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(2, reopened.state.value.totalUnreadCount)

        reopened.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        assertEquals(listOf("channel:unread-fresh"), reopened.state.value.items.map(InboxItem::key))
        assertEquals(4, reopened.state.value.totalUnreadCount)
        assertTrue(reopened.state.value.stale)
    }

    @Test
    fun noCacheAndAnOverloadIsTheLoadFailedStateNotAnEmptyList() = runTest {
        val store = store(ScriptedInboxNetwork(this, listOf(rwOverloadedInboxResponse(), rwOverloadedInboxResponse())))
        store.dispatch(SharedActivityIntent.LoadInitial)
        settleOverloadRetry()

        val state = store.state.value
        assertNull(state.snapshot, "no rows: the page shows its load-failed state with Retry, not 'No activity'")
        assertEquals("server_unavailable", state.errorCode)
        assertFalse(state.stale, "nothing is shown, so nothing is stale")
    }

    @Test
    fun noCacheAndARememberedPageFillsTheListAsStale() = runTest {
        val store = store(ScriptedInboxNetwork(this, listOf(rwStaleInboxResponse(fresh("general" to 4)))))
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        val state = store.state.value
        assertEquals(listOf("channel:general"), state.items.map(InboxItem::key))
        assertEquals(4, state.totalUnreadCount)
        assertTrue(state.stale)
    }

    private fun TestScope.store(
        network: ScriptedInboxNetwork,
        storage: InMemoryPersistStorage? = null,
        diagnostics: MutableList<String>? = null,
        recoveryDelayMillis: Long = RecoveryDelayMillis,
    ): SharedActivityStore {
        val session = InMemoryRaftAuthSessionStore(sampleSession())
        return activityStore(
            scope = backgroundScope,
            inboxRepository = RealInboxRepository(session, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler)),
            authStore = session,
            persistSlices = listOfNotNull(storage?.let(::createSharedActivityPersistSlice)),
            staleRecoveryDelayMillis = { _, _ -> recoveryDelayMillis },
            diagnosticsLogger = { line -> diagnostics?.add(line) },
        )
    }

    /** The first 503, the inbox's own retry after `Retry-After: 2`, and the store apply. */
    private fun TestScope.settleOverloadRetry() {
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
    }

    private fun channelRow(channelId: String, unreadCount: Int): String =
        """
        {"kind":"channel","channelId":"$channelId","channelName":"$channelId","channelType":"channel",
         "lastMessageId":"m-$channelId","latestActivitySeq":"41","doneFrontierSeq":"41","firstUnreadMessageId":null,
         "firstMentionMessageId":null,"lastMessageAt":"2026-10-24T09:50:00Z","lastMessagePreview":"hi",
         "lastMessageSenderType":"user","lastMessageSenderId":"u-2","lastMessageSenderName":"U",
         "unreadCount":$unreadCount,"hasMention":false}
        """.trimIndent()

    private fun fresh(vararg rows: Pair<String, Int>): HomeNetworkResponse =
        HomeNetworkResponse(
            200,
            """{"items":[${rows.joinToString(",") { (id, unread) -> channelRow(id, unread) }}],""" +
                """"hasMore":false,"totalCount":${rows.size},"totalUnreadCount":${rows.sumOf { it.second }}}"""
        )

    private companion object {
        const val RecoveryDelayMillis = 15_000L
    }
}
