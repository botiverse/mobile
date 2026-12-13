package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #raft-architecture:#67 (Tenny f9020bd2): a read hold ends by the read's own cursor, not by the row as shown.
 *
 * The failing input: a channel row shown at m-100 (unread 1) has a quiet line q-105 stored after it (a quiet line
 * does not move the shown row). The reader reads it here, so the server's read cursor goes to 105. An answer the
 * server computed before the read committed carries `readState.latestActivity` 105 (no quiet filter) and unread 1.
 * The hold used to end on any served marker past the one shown (105 > 100) and the row showed unread 1 again
 * until the next answer. Now: before the read's ack no served answer ends the hold, except one that has a live
 * counted message after the read; after it, a marker past the ack's `maxReadSeq` does too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityReadHoldAckBoundTest {
    private val owner = ReadReceiptOwner("production", "user-1", "server-1")
    private val overlayOwner = ActivityOverlayOwner("server-1", "user-1")

    /** The channel row as served at [seq] (its read marker at [seq] too). */
    private fun rowAt(seq: Long, unread: Int) =
        activityItem("channel-1", unread).copy(latestActivitySeq = seq.toString(), readStateLatestActivitySeq = seq.toString())

    private fun threadRowAt(seq: Long, replies: Int, unread: Int = 1) =
        threadItem("thread-1", unreadCount = unread)
            .copy(latestActivitySeq = seq.toString(), readStateLatestActivitySeq = seq.toString(), replyCount = replies)

    private class Fixture(val store: SharedActivityStore) {
        fun unread(): Int = store.state.value.items.first { it.key == "channel:channel-1" }.unreadCount
    }

    private fun TestScope.loadedStore(lists: List<InboxSnapshot>, rowPosition: Boolean): Fixture {
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(lists),
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { rowPosition },
                inboxRowPositionEnabled = { rowPosition },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store)
    }

    private fun Fixture.readHere(revision: Long = 1L) {
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, ChannelId("channel-1"), revision, ReadReceiptTarget.All))
        )
    }

    private fun Fixture.readAck(maxReadSeq: Long?, revision: Long = 1L) {
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(
                request = ReadReceiptRequest.All(ChannelId("channel-1"), owner, revision = revision),
                succeeded = true,
                maxReadSeq = maxReadSeq,
            )
        )
    }

    private fun TestScope.refresh(f: Fixture) {
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
    }

    @Test
    fun anAnswerPastTheShownRowBeforeTheReadAckKeepsTheRowRead() = runTest {
        for (rowPosition in listOf(false, true)) {
            val f =
                loadedStore(
                    listOf(
                        snapshot(listOf(rowAt(100, unread = 1))),
                        // Computed before the read committed: the quiet line's 105 as its marker, still unread 1.
                        snapshot(listOf(rowAt(105, unread = 1))),
                        snapshot(listOf(rowAt(105, unread = 1))),
                        // A message after the read (106): unread.
                        snapshot(listOf(rowAt(106, unread = 1))),
                    ),
                    rowPosition,
                )
            assertEquals(1, f.unread())
            f.readHere()
            runCurrent()
            assertEquals(0, f.unread(), "rowPosition=$rowPosition: the read clears the row")

            refresh(f)
            assertEquals(0, f.unread(), "rowPosition=$rowPosition: no ack yet: the answer at 105 does not end the hold")

            f.readAck(maxReadSeq = 105L)
            runCurrent()
            refresh(f)
            assertEquals(0, f.unread(), "rowPosition=$rowPosition: the ack covers 105: still read")

            refresh(f)
            assertEquals(1, f.unread(), "rowPosition=$rowPosition: 106 is past the ack: unread")
        }
    }

    @Test
    fun aReadAnsweredWithoutAMaxReadSeqEndsOnANewerMarker() = runTest {
        // No cursor to hold by once the write answered with none: as web (no ack hold then), a newer marker ends it.
        val f =
            loadedStore(
                listOf(snapshot(listOf(rowAt(100, unread = 1))), snapshot(listOf(rowAt(100, unread = 1))), snapshot(listOf(rowAt(106, unread = 1)))),
                rowPosition = false,
            )
        f.readHere()
        runCurrent()
        f.readAck(maxReadSeq = null)
        runCurrent()
        refresh(f)
        assertEquals(0, f.unread(), "the same marker: still the row as read")
        refresh(f)
        assertEquals(1, f.unread(), "a newer marker, with no cursor to judge it by")
    }

    @Test
    fun anAnswerWithALiveCountedMessageAfterTheReadIsTakenBeforeTheAck() = runTest {
        val f =
            loadedStore(
                listOf(snapshot(listOf(rowAt(100, unread = 1))), snapshot(listOf(rowAt(101, unread = 2)))),
                rowPosition = false,
            )
        f.readHere()
        runCurrent()
        assertEquals(0, f.unread())
        f.store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-101", channelId = "channel-1", seq = 101L))))
        runCurrent()
        refresh(f)
        assertEquals(2, f.unread(), "the answer has 101, a message after the read: it is taken")
    }

    @Test
    fun theOverlayEndsAReadCursorHoldOnlyPastItsAck() {
        val overlay = ActivityLocalMutationOverlay(nowMillis = { 0L })
        val row = rowAt(100, unread = 1)
        val generation = overlay.remember(overlayOwner, row, readCursor = true)!!

        assertTrue(overlay.holds(overlayOwner, rowAt(105, unread = 1)), "no ack: a marker past the shown row holds")
        assertTrue(overlay.holds(overlayOwner, rowAt(500, unread = 3)), "no ack: any served marker holds")

        overlay.confirm(overlayOwner, row.key, generation, ackSeq = "105")
        assertTrue(overlay.holds(overlayOwner, rowAt(105, unread = 1)), "at the ack: held")
        assertFalse(overlay.holds(overlayOwner, rowAt(106, unread = 1)), "past the ack: released")
        assertFalse(overlay.contains(overlayOwner, row.key))

        // Not a read cursor hold (an object's read, a Done): any newer served marker ends it, as before.
        overlay.remember(overlayOwner, row)
        assertFalse(overlay.holds(overlayOwner, rowAt(105, unread = 1)))
    }

    @Test
    fun anotherDevicesReadAtTheShownRowIsNotThisReadsAck() = runTest {
        // Tenny (#67): a read from elsewhere at exactly the shown position (100) lands while this read (to 105) waits
        // for its ack. It must not stand in for the ack: a stale answer at 105 would then end the hold.
        for (rowPosition in listOf(false, true)) {
            val f =
                loadedStore(
                    listOf(snapshot(listOf(rowAt(100, unread = 1))), snapshot(listOf(rowAt(105, unread = 1)))),
                    rowPosition,
                )
            f.readHere()
            runCurrent()
            f.store.dispatch(
                SharedActivityIntent.ApplyRealtimeEvent(
                    PerReceiverReadStateChanged(
                        serverId = ServerId("server-1"),
                        scopes = listOf(PerReceiverReadStateScope(ChannelId("channel-1"), maxReadSeq = 100L, readStateVersion = 2L)),
                    )
                )
            )
            runCurrent()
            refresh(f)
            assertEquals(0, f.unread(), "rowPosition=$rowPosition: still held: the read at 100 is not this read's ack")
        }
    }

    @Test
    fun aLiveCountedMessagePastWhatTheReadCoveredLetsOnlyAnAnswerThatHasItThrough() {
        val overlay = ActivityLocalMutationOverlay(nowMillis = { 0L })
        val row = rowAt(100, unread = 1)
        overlay.remember(overlayOwner, row, readThroughSeq = "102", readCursor = true)
        assertFalse(overlay.noteLiveCounted(overlayOwner, row.key, "102"), "applied when read: covered")
        assertTrue(overlay.noteLiveCounted(overlayOwner, row.key, "103"))
        assertTrue(overlay.holds(overlayOwner, rowAt(102, unread = 2)), "an answer older than 103 still counts read messages")
        assertFalse(overlay.holds(overlayOwner, rowAt(103, unread = 2)), "an answer that has 103 is taken")

        val generation = overlay.remember(overlayOwner, row, readCursor = true)!!
        overlay.confirm(overlayOwner, row.key, generation, ackSeq = "105")
        assertFalse(overlay.noteLiveCounted(overlayOwner, row.key, "105"), "the ack covers it")
        assertTrue(overlay.holds(overlayOwner, rowAt(105, unread = 1)))
    }

    @Test
    fun aThreadRowPastTheAckAlsoNeedsAHigherReplyCount() {
        val overlay = ActivityLocalMutationOverlay(nowMillis = { 0L })
        val row = threadRowAt(100, replies = 4)
        val generation = overlay.remember(overlayOwner, row, readCursor = true)!!
        overlay.confirm(overlayOwner, row.key, generation, ackSeq = "105")
        assertTrue(overlay.holds(overlayOwner, threadRowAt(106, replies = 4)), "same reply count: an older copy")
        assertFalse(overlay.holds(overlayOwner, threadRowAt(106, replies = 5)))
    }
}
