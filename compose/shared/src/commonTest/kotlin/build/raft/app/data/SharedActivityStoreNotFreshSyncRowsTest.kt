package build.raft.app.data

import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #raft-architecture:#81 (AndyLok, Android 1.39.1, rows A `thread_reply` 4/9 and D `message_new` 1/2,
 * `resumed=1`, `fetch_reason=visibility`): back in the foreground, the Activity list was not fresh (its
 * last reset read failed or was a remembered page), so the summary kept the badge (`limit=1` reads), the
 * foreground sync's `inbox_row` changes came back NotApplied (`inbox_rows_applied=0`), and the fallback
 * list read waited for the show (the list hidden, not owning the badge). Live messages still patched
 * those rows in place, one at a time over the old count, until Activity was shown 47 s later.
 *
 * Now the listed rows such changes name are read again (`?ids=`) at once, even hidden, and an in-place
 * check of a patch on a list that is not fresh says `;list_fresh=0`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreNotFreshSyncRowsTest {
    /** The first list read answers [first]; every later one fails until [later] says otherwise. */
    private class Inbox(private val first: InboxSnapshot) :
        InboxRepository by FakeInboxRepository(listOf(snapshot(emptyList()))) {
        val reasons = mutableListOf<InboxFetchReason?>()
        val rowReads = mutableListOf<List<String>>()
        // The real inbox read's 503 (no `rw_overloaded`): a transient failure the list reads again.
        var later: DataResult<InboxSnapshot> = DataResult.Error(ScreenError(code = "server_unavailable", httpStatus = 503))
        var rowAnswer: DataResult<InboxSnapshot> = DataResult.Empty(EmptyReason.NoInboxItems)

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            reasons += currentCoroutineContext()[InboxFetchReasonContext]?.reason
            return if (reasons.size == 1) DataResult.Content(first) else later
        }

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            rowReads += rowIds
            return rowAnswer
        }
    }

    private class Fixture(
        val store: SharedActivityStore,
        val inbox: Inbox,
        val checks: MutableList<ActivityInPlaceCheck>,
    ) {
        fun row(): InboxItem = store.state.value.items.single { it.key == "channel:ch-1" }
    }

    private val shown = activityItem("ch-1", unreadCount = 3).copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")

    private fun changes(vararg changes: String): List<RaftSyncInboxRowChange> =
        parseSyncChangesPage(syncChangesBody("c1.1.1", changes = changes.toList()))!!.changes.filterIsInstance<RaftSyncInboxRowChange>()

    /** A list loaded fresh, then made not fresh by a failed return read, then hidden. */
    private fun TestScope.notFreshHiddenList(rows: List<InboxItem> = listOf(shown)): Fixture {
        val inbox = Inbox(snapshot(rows))
        val foreground = MutableStateFlow(true)
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                hiddenRealtimeBackgroundRefreshIntervalMillis = 30_000L,
                nowMillis = { testScheduler.currentTime },
                appForeground = foreground,
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                inPlaceCheckSink = { _, check -> checks += check },
                // The failed read's recovery read is armed, not yet due while the list is checked.
                staleRecoveryDelayMillis = { _, _ -> RecoveryDelayMillis },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        foreground.value = false
        runCurrent()
        foreground.value = true
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(listOf<InboxFetchReason?>(InboxFetchReason.Initial, InboxFetchReason.Visibility), inbox.reasons.take(2))
        store.dispatch(SharedActivityIntent.SurfaceActive(false))
        runCurrent()
        return Fixture(store, inbox, checks)
    }

    @Test
    fun syncRowsANotFreshListCannotTakeAreReadAgainEvenHidden() = runTest {
        val f = notFreshHiddenList()
        // While the app was away, 5 messages came to ch-1: the server row is at 15 with 8 unread.
        f.inbox.rowAnswer =
            DataResult.Content(snapshot(listOf(shown.copy(unreadCount = 8, latestActivitySeq = "15", readStateLatestActivitySeq = "15"))))

        val outcome =
            f.store.applySyncInboxRows("server-1", changes(syncInboxRowUpsert(1, "ch-1", syncInboxChannelRow("ch-1", "15", unread = 8))))
        assertEquals(RaftSyncInboxRowsOutcome.NotApplied, outcome, "a list that is not fresh still takes no change")
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()

        assertEquals(listOf(listOf("ch-1")), f.inbox.rowReads, "the row the change names is read, hidden as the list is")
        assertEquals("15" to 8, f.row().latestActivitySeq to f.row().unreadCount)

        // The next live message counts on the served count, not on the old one.
        f.store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-16", channelId = "ch-1", seq = 16L))))
        runCurrent()
        assertEquals("16" to 9, f.row().latestActivitySeq to f.row().unreadCount)
    }

    @Test
    fun aPatchOnANotFreshListIsCheckedWithListFresh0() = runTest {
        // The show's read: the server row at the live message, with the 5 messages missed while away.
        val served = shown.copy(unreadCount = 9, latestActivitySeq = "16", readStateLatestActivitySeq = "16")
        val f = notFreshHiddenList()

        f.store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-16", channelId = "ch-1", seq = 16L))))
        runCurrent()
        assertEquals("16" to 4, f.row().latestActivitySeq to f.row().unreadCount, "+1 over the old count")

        f.inbox.later = DataResult.Content(snapshot(listOf(served)))
        f.store.dispatch(SharedActivityIntent.SurfaceActive(true))
        f.store.dispatch(SharedActivityIntent.Refresh)
        advanceTimeBy(1_000L)
        runCurrent()

        val check = f.checks.single { it.entityId == "channel:ch-1" && it.result == "unread" }
        assertTrue(";unread=4/9;" in check.outcomeDetail, check.outcomeDetail)
        assertTrue(";list_fresh=0;not_fresh=failed" in check.outcomeDetail, check.outcomeDetail)
        // Tenny bd6923e8: when the failed read was, what it was, and what its retry has come to.
        assertTrue(
            Regex(";not_fresh=failed;failed_ago_ms=\\d+;failed_class=http_5xx;retry=scheduled;retry_attempts=0").containsMatchIn(check.outcomeDetail),
            check.outcomeDetail
        )
        assertEquals(9, f.row().unreadCount, "the show's read puts the row right")
    }

    /**
     * Tenny (mobile#6821 review): the hidden read is bounded. A sync page naming more listed rows than one
     * read takes ([ActivityRowRereadIdsMax], a long time away) reads none of them: they wait for the one
     * list read on the show, as before.
     */
    @Test
    fun moreRowsThanOneReadAreLeftToTheShow() = runTest {
        val others = (1..ActivityRowRereadIdsMax).map { activityItem("ch-x$it", unreadCount = 1).copy(latestActivitySeq = "5", readStateLatestActivitySeq = "5") }
        val f = notFreshHiddenList(listOf(shown) + others)
        val named =
            (listOf("ch-1") + others.map { it.channelId.value }).mapIndexed { index, id ->
                syncInboxRowUpsert((index + 1).toLong(), id, syncInboxChannelRow(id, "20", unread = 2))
            }
        assertEquals(ActivityRowRereadIdsMax + 1, named.size)

        val outcome = f.store.applySyncInboxRows("server-1", changes(*named.toTypedArray()))
        assertEquals(RaftSyncInboxRowsOutcome.NotApplied, outcome)
        advanceTimeBy(ActivityRowRereadDelayMillis * 4)
        runCurrent()

        assertEquals(emptyList<List<String>>(), f.inbox.rowReads, "past one read: no row read while hidden")
        assertEquals(3, f.row().unreadCount)
    }

    private companion object {
        const val RecoveryDelayMillis = 60_000L
    }
}
