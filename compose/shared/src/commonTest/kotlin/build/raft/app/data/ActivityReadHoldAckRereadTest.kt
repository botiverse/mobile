package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #raft-architecture:#67 (web slock#19036 `releaseInFlightRead`): a read hold remembers the newest activity of the
 * answers it kept read before the read's ack. When the ack lands below it, or it had no seq, or the ack has none,
 * that answer had something the read may not cover, which no later answer may come to show: the row is read once
 * (`row_unjudged`). An answer the ack covers asks nothing. Plus Tenny's 480ca4ee: a live counted message the ack
 * covers no longer lets an answer through.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityReadHoldAckRereadTest {
    private val owner = ReadReceiptOwner("production", "user-1", "server-1")
    private val overlayOwner = ActivityOverlayOwner("server-1", "user-1")

    private fun rowAt(seq: Long?, unread: Int) =
        activityItem("channel-1", unread).copy(latestActivitySeq = seq?.toString(), readStateLatestActivitySeq = seq?.toString())

    /** List reads answer from [lists] (the last one repeats); row reads (`?ids=`) are counted and answer [rowAnswer]. */
    private class RecordingInbox(private val lists: List<InboxSnapshot>, var rowAnswer: InboxSnapshot) :
        InboxRepository by FakeInboxRepository(lists) {
        var listReads = 0
        var rowReads = 0

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> =
            DataResult.Content(lists.getOrElse(listReads++) { lists.last() })

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            rowReads += 1
            return DataResult.Content(rowAnswer)
        }
    }

    private class Fixture(val store: SharedActivityStore, val inbox: RecordingInbox) {
        fun unread(): Int = store.state.value.items.first { it.key == "channel:channel-1" }.unreadCount
    }

    private fun TestScope.readThenKeptAnswer(
        kept: InboxItem,
        rowPosition: Boolean,
        filter: InboxFilter = InboxFilter.All,
    ): Fixture {
        val inbox = RecordingInbox(listOf(snapshot(listOf(rowAt(100, unread = 1))), snapshot(listOf(kept))), rowAnswer = snapshot(listOf(kept)))
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { rowPosition },
                inboxRowPositionEnabled = { rowPosition },
            )
        if (filter != InboxFilter.All) {
            store.dispatch(SharedActivityIntent.SetFilter(filter))
            runCurrent()
        } else {
            store.dispatch(SharedActivityIntent.LoadInitial)
            runCurrent()
        }
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, ChannelId("channel-1"), 1L, ReadReceiptTarget.All))
        )
        runCurrent()
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        val f = Fixture(store, inbox)
        if (filter == InboxFilter.Unread) {
            assertTrue(store.state.value.items.isEmpty(), "rowPosition=$rowPosition: hidden in Unread before the ack")
        } else {
            assertEquals(0, f.unread(), "rowPosition=$rowPosition: kept read before the ack")
        }
        return f
    }

    private fun TestScope.ack(f: Fixture, maxReadSeq: Long?) {
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(
                request = ReadReceiptRequest.All(ChannelId("channel-1"), owner, revision = 1L),
                succeeded = true,
                maxReadSeq = maxReadSeq,
            )
        )
        runCurrent()
        advanceTimeBy(ActivityRowRereadDelayMillis + ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()
    }

    @Test
    fun anAnswerKeptPastTheAckIsReReadOnceWhenTheAckLands() = runTest {
        for (rowPosition in listOf(false, true)) {
            val f = readThenKeptAnswer(rowAt(107, unread = 1), rowPosition)
            assertEquals(0, f.inbox.rowReads)
            assertEquals(2, f.inbox.listReads)
            ack(f, maxReadSeq = 105L)
            if (rowPosition) {
                assertEquals(1, f.inbox.rowReads, "rowPosition=true: 107 is past the ack at 105: the row is read once")
                assertEquals(2, f.inbox.listReads, "rowPosition=true: no full list reload")
            } else {
                assertEquals(0, f.inbox.rowReads, "rowPosition=false: reconciles through the list read")
                assertEquals(3, f.inbox.listReads, "rowPosition=false: one list read after the ack")
            }
            assertEquals(1, f.unread(), "rowPosition=$rowPosition: the re-read shows 107's unread")
        }
    }

    @Test
    fun anUnreadFilterRowHiddenByTheReadComesBackWhenTheAckIsBehind() = runTest {
        for (rowPosition in listOf(false, true)) {
            val f = readThenKeptAnswer(rowAt(107, unread = 1), rowPosition, filter = InboxFilter.Unread)
            ack(f, maxReadSeq = 105L)
            assertEquals(1, f.unread(), "rowPosition=$rowPosition: Unread brings the row back")
        }
    }

    @Test
    fun anAnswerTheAckCoversAsksNothing() = runTest {
        for (rowPosition in listOf(false, true)) {
            val f = readThenKeptAnswer(rowAt(105, unread = 1), rowPosition)
            ack(f, maxReadSeq = 105L)
            assertEquals(0, f.inbox.rowReads, "rowPosition=$rowPosition: the ack at 105 covers 105")
            assertEquals(2, f.inbox.listReads, "rowPosition=$rowPosition: no extra list read")
            assertEquals(0, f.unread())
        }
    }

    @Test
    fun theOverlayJudgesTheKeptAnswersByTheAck() {
        val overlay = ActivityLocalMutationOverlay(nowMillis = { 0L })
        val row = rowAt(100, unread = 1)
        fun keptThenAck(kept: List<InboxItem>, ack: String?): ActivityReadAckOutcome {
            val generation = overlay.remember(overlayOwner, row, readCursor = true)!!
            kept.forEach { assertTrue(overlay.holds(overlayOwner, it)) }
            return overlay.confirmRead(overlayOwner, row.key, generation, ack)
        }
        assertEquals(ActivityReadAckOutcome.Held, keptThenAck(emptyList(), "105"), "nothing kept")
        assertEquals(ActivityReadAckOutcome.Held, keptThenAck(listOf(rowAt(103, 1), rowAt(105, 1)), "105"))
        assertEquals(ActivityReadAckOutcome.Reread, keptThenAck(listOf(rowAt(107, 1), rowAt(103, 1)), "105"), "the newest kept is 107")
        assertEquals(ActivityReadAckOutcome.Reread, keptThenAck(listOf(rowAt(null, 1)), "105"), "a kept answer with no seq")
        assertEquals(ActivityReadAckOutcome.Reread, keptThenAck(listOf(rowAt(103, 1)), null), "an ack with no seq")
        assertEquals(ActivityReadAckOutcome.NotArmed, overlay.confirmRead(overlayOwner, row.key, generation = -1L, ackSeq = "105"))
    }

    @Test
    fun aLiveCountedMessageTheAckCoversNoLongerLetsAnAnswerThrough() {
        // Tenny (#67 480ca4ee): read at 100, live 103 recorded, ack 105: a late answer at 104 stays read.
        val overlay = ActivityLocalMutationOverlay(nowMillis = { 0L })
        val row = rowAt(100, unread = 1)
        val generation = overlay.remember(overlayOwner, row, readCursor = true)!!
        assertTrue(overlay.noteLiveCounted(overlayOwner, row.key, "103"))
        overlay.confirmRead(overlayOwner, row.key, generation, "105")
        assertTrue(overlay.holds(overlayOwner, rowAt(104, unread = 2)), "103 is under the ack: read")
        assertFalse(overlay.holds(overlayOwner, rowAt(106, unread = 1)), "106 is past the ack")

        // A live message past the ack still lets an answer that has it through.
        val again = overlay.remember(overlayOwner, row, readCursor = true)!!
        assertTrue(overlay.noteLiveCounted(overlayOwner, row.key, "107"))
        overlay.confirmRead(overlayOwner, row.key, again, "105")
        assertFalse(overlay.holds(overlayOwner, rowAt(107, unread = 2)))
    }
}
