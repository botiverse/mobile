package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #raft-architecture:#81 (AndyLok, Android 1.43.0 `activity:unread_flip` / `activity:inplace_check`), with the per-row
 * position rule on (`inbox_row_position_v1`):
 * 1. DM 0/1: a message read on arrival (the conversation open at its tail) left the row read, but its read went out
 *    ~2.4 s later (the page's coalesce window); a list answer computed before the read landed brought it back
 *    (`list_refresh`, `cause=open_read_reverted`).
 * 2. Thread 0/1: a visible read through a seq below the row's newest reply (`local_read`) cleared the whole row; the
 *    server kept the newer reply unread and the next answer brought it back (`background_reread`).
 * 3. Channel 1/2: a message for a row the list did not show, then the row listed by a sync change at a position
 *    before that message (the view behind the write), then a second message: shown 1 while the server counted 2.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreUnreadMismatch143Test {
    private val owner = ReadReceiptOwner("production", "user-1", "server-1")

    private fun TestScope.loadedStore(
        lists: List<List<InboxItem>>,
        readingOnSight: Set<String> = emptySet(),
        /** `sync_inbox_rows_v0`: on, a visible Refresh of a fresh list is skipped (the sync keeps it). */
        syncRows: Boolean = true,
    ): SharedActivityStore {
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = lists.map(::snapshot)),
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                syncInboxRowsEnabled = { syncRows },
                conversationsReadOnSight = { readingOnSight },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return store
    }

    private fun SharedActivityStore.row(channelId: String = "channel-1"): InboxItem =
        state.value.items.first { it.key == "channel:$channelId" }

    private fun SharedActivityStore.unreadAt(channelId: String = "channel-1"): Pair<Int, String?> =
        row(channelId).let { it.unreadCount to it.latestActivitySeq }

    private val row10 = activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")

    /** The row as a view that has message 11 but not the read of it serves it. */
    private val served11 =
        row10.copy(
            latestActivitySeq = "11",
            readStateLatestActivitySeq = "11",
            lastMessageId = MessageId("m-11"),
            latestActivityMessageId = MessageId("m-11"),
            unreadCount = 1,
        )

    private fun live(id: String, seq: Long, channelId: String = "channel-1", active: String? = null) =
        SharedActivityIntent.ApplyRealtimeEvent(
            event = MessageNew(message(id, channelId = channelId, seq = seq)),
            activeConversationId = active,
        )

    private fun SharedActivityStore.syncRows(vararg rows: Pair<String, String>) {
        val changes =
            parseSyncChangesPage(
                syncChangesBody(
                    "c1.1.1",
                    changes = rows.mapIndexed { index, (id, row) -> syncInboxRowUpsert(index + 1L, id, row) },
                )
            )!!.changes.filterIsInstance<RaftSyncInboxRowChange>()
        applySyncInboxRows("server-1", changes)
    }

    private fun readThrough(seq: Long?, revision: Long = 1L) =
        SharedActivityIntent.ApplyReadReceiptPrediction(
            ReadReceiptPrediction(owner, ChannelId("channel-1"), revision, seq?.let(ReadReceiptTarget::ToSeq) ?: ReadReceiptTarget.All)
        )

    // 1. DM 0/1 -----------------------------------------------------------------------------------------------------

    @Test
    fun aListAnswerBeforeTheReadOnArrivalLandsKeepsTheMessageRead() = runTest {
        val store = loadedStore(listOf(listOf(row10), listOf(served11)), readingOnSight = setOf("channel-1"), syncRows = false)
        store.dispatch(live("m-11", seq = 11L, active = "channel-1"))
        runCurrent()
        assertEquals(0 to "11", store.unreadAt(), "read on arrival")

        // list_refresh (fetch_reason=visibility) answered before the page's read landed: still counting 11.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0 to "11", store.unreadAt(), "an answer computed before the read does not bring 11 back")
    }

    @Test
    fun aSyncRowBeforeTheReadOnArrivalLandsKeepsTheMessageRead() = runTest {
        val store = loadedStore(listOf(listOf(row10)), readingOnSight = setOf("channel-1"))
        store.dispatch(live("m-11", seq = 11L, active = "channel-1"))
        runCurrent()
        store.syncRows("channel-1" to syncInboxChannelRow("channel-1", "11", unread = 1, maxReadSeq = "10"))
        runCurrent()
        assertEquals(0 to "11", store.unreadAt())
    }

    @Test
    fun aMessageAfterTheReadOnArrivalStillCounts() = runTest {
        // The page left: 12 is not read on arrival. The read on arrival covers 11 only.
        val store = loadedStore(listOf(listOf(row10)), readingOnSight = setOf("channel-1"))
        store.dispatch(live("m-11", seq = 11L, active = "channel-1"))
        runCurrent()
        store.dispatch(live("m-12", seq = 12L))
        runCurrent()
        assertEquals(1 to "12", store.unreadAt(), "11 stays read, 12 counts")
        // Once the read of 11 landed, the server says the same.
        store.syncRows("channel-1" to syncInboxChannelRow("channel-1", "12", unread = 1, maxReadSeq = "11"))
        runCurrent()
        assertEquals(1 to "12", store.unreadAt())
    }

    // 2. Thread 0/1 (the rule is the row kind's; shown on a channel row) --------------------------------------------

    @Test
    fun aReadBelowTheRowsNewestMessageDoesNotClearTheRow() = runTest {
        val store = loadedStore(listOf(listOf(row10)))
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(1 to "11", store.unreadAt())

        // The page read through 10 only (11 not on its screen yet): the server keeps 11 unread.
        store.dispatch(readThrough(10L))
        runCurrent()
        assertEquals(1 to "11", store.unreadAt(), "a read below 11 does not clear it")

        // background_reread: the server's row after that read, still counting 11.
        store.syncRows("channel-1" to syncInboxChannelRow("channel-1", "11", unread = 1, maxReadSeq = "10"))
        runCurrent()
        assertEquals(1 to "11", store.unreadAt())
    }

    @Test
    fun aReadThroughTheRowsNewestMessageClearsIt() = runTest {
        for (seq in listOf(11L, 12L, null)) {
            val store = loadedStore(listOf(listOf(row10)))
            store.dispatch(live("m-11", seq = 11L))
            runCurrent()
            store.dispatch(readThrough(seq))
            runCurrent()
            assertEquals(0 to "11", store.unreadAt(), "read through ${seq ?: "all"}")
        }
    }

    // 3. Channel 1/2 ------------------------------------------------------------------------------------------------

    private val other = activityItem("channel-2").copy(latestActivitySeq = "5", readStateLatestActivitySeq = "5")

    @Test
    fun aRowListedBehindALiveMessageItMissedCountsThatMessage() = runTest {
        val store = loadedStore(listOf(listOf(other)))
        // 11 arrives for a row the list does not show (a sync pull is asked for).
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        // The sync change lists the row from a view behind the write: at 10, not counting 11.
        store.syncRows("channel-1" to syncInboxChannelRow("channel-1", "10", unread = 0, maxReadSeq = "10"))
        runCurrent()
        assertEquals(1 to "11", store.unreadAt(), "11 counts on the listed row")

        store.dispatch(live("m-12", seq = 12L))
        runCurrent()
        assertEquals(2 to "12", store.unreadAt(), "each message counts")
    }

    @Test
    fun aRowListedAtOrPastTheMissedMessageTakesTheAnswer() = runTest {
        val store = loadedStore(listOf(listOf(other)))
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        store.syncRows("channel-1" to syncInboxChannelRow("channel-1", "11", unread = 1, maxReadSeq = "10"))
        runCurrent()
        assertEquals(1 to "11", store.unreadAt(), "the answer counted 11: not twice")

        store.dispatch(live("m-12", seq = 12L))
        runCurrent()
        assertEquals(2 to "12", store.unreadAt())
    }

    @Test
    fun twoLiveMessagesOnAListedRowCountTwo() = runTest {
        val store = loadedStore(listOf(listOf(row10)))
        store.dispatch(live("m-11", seq = 11L))
        store.dispatch(live("m-12", seq = 12L))
        runCurrent()
        assertEquals(2 to "12", store.unreadAt())
    }
}
