package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #raft-architecture:#81 (case 4, AndyLok): the same person read a Joint channel on iOS; Android got the read (a sync
 * pull 5 s later) but its Activity row kept the old unread for 13.7 s more. A Joint row is never cleared by a read's
 * seq (shared contract `joint_row_read_elsewhere_by_seq_rereads`), and the read only asked for the throttled list
 * re-read (2.5 s window, 30 s hidden). Now the row alone is re-read (`?ids=`, repeats coalesced) and its answer
 * taken; `activity:joint_remote_read` says the read was received, deferred to that re-read, and applied.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreJointRemoteReadTest {
    /** Each list read is counted and answers [list] ([initial] until a test sets it); row reads wait for [rowAnswer]. */
    private class RecordingInbox(initial: InboxSnapshot) : InboxRepository by FakeInboxRepository(listOf(initial)) {
        var list: InboxSnapshot = initial
        var listReads = 0
        val rowReads = mutableListOf<List<String>>()
        var rowAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            listReads += 1
            return DataResult.Content(list)
        }

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            rowReads += rowIds
            val answer = CompletableDeferred<DataResult<InboxSnapshot>>()
            rowAnswer = answer
            return answer.await()
        }
    }

    private class Fixture(val store: SharedActivityStore, val inbox: RecordingInbox, val traces: MutableList<ActivityJointRemoteRead>) {
        fun row(): InboxItem = store.state.value.items.first { it.key == "channel:joint-1" }
    }

    private fun TestScope.loadedStore(rowPosition: Boolean): Fixture {
        val inbox = RecordingInbox(snapshot(listOf(jointChannel)))
        val traces = mutableListOf<ActivityJointRemoteRead>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { rowPosition },
                jointRemoteReadSink = { _, event -> traces += event },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, inbox, traces)
    }

    /** Served unread 2 at storage seq 10. */
    private val jointChannel =
        activityItem("joint-1", unreadCount = 2).copy(
            channelKind = ConversationKind.Joint,
            channelType = "joint",
            latestActivitySeq = "10",
            readStateLatestActivitySeq = "10",
            lastMessageAt = "2026-12-16T15:31:39.000Z",
        )

    private fun remoteRead(maxReadSeq: Long, version: Long) =
        SharedActivityIntent.ApplyRealtimeEvent(
            PerReceiverReadStateChanged(
                serverId = ServerId("server-1"),
                scopes = listOf(PerReceiverReadStateScope(ChannelId("joint-1"), maxReadSeq = maxReadSeq, readStateVersion = version))
            )
        )

    @Test
    fun aRemoteReadReReadsTheJointRowAloneAndTakesItsAnswer() = runTest {
        for (rowPosition in listOf(true, false)) {
            val label = "inbox_row_position_v1=$rowPosition"
            val f = loadedStore(rowPosition)
            assertEquals(1, f.inbox.listReads, label)

            f.store.dispatch(remoteRead(maxReadSeq = 10L, version = 2L))
            runCurrent()
            assertEquals(2, f.row().unreadCount, "never cleared by seq: $label")

            advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
            runCurrent()
            assertEquals(listOf(listOf("joint-1")), f.inbox.rowReads, "the row alone is re-read: $label")
            assertEquals(1, f.inbox.listReads, "no list re-read: $label")

            f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(jointChannel.copy(unreadCount = 1)))))
            runCurrent()
            assertEquals(1, f.row().unreadCount, "the answer is taken: $label")
            assertEquals(1, f.store.state.value.snapshot!!.totalUnreadCount, label)

            assertEquals(
                listOf(
                    ActivityJointRemoteReadOutcome.Received to null,
                    ActivityJointRemoteReadOutcome.Deferred to ActivityJointRemoteReadDeferReason.RowReread,
                    ActivityJointRemoteReadOutcome.Applied to null,
                ),
                f.traces.map { it.outcome to it.reason },
                label,
            )
            assertEquals(listOf(2, 2, 2), f.traces.map { it.unreadBefore }, label)
            assertEquals(1, f.traces.last().unreadAfter, label)
            assertEquals("source=realtime;read_seq=10;row_frontier=10;unread=2;reason=row_reread", f.traces[1].outcomeDetail(), label)
        }
    }

    @Test
    fun repeatedRemoteReadsBeforeTheReReadAreOneRead() = runTest {
        val f = loadedStore(rowPosition = true)
        f.store.dispatch(remoteRead(maxReadSeq = 10L, version = 2L))
        runCurrent()
        f.store.dispatch(remoteRead(maxReadSeq = 11L, version = 3L))
        runCurrent()
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(listOf(listOf("joint-1")), f.inbox.rowReads)
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(jointChannel.copy(unreadCount = 0)))))
        runCurrent()
        assertEquals(0, f.row().unreadCount)
        assertEquals(11L, f.traces.last { it.outcome == ActivityJointRemoteReadOutcome.Applied }.readSeq, "the newest read is reported")
        assertEquals(1, f.inbox.listReads)
    }

    /** [jointChannel] as an answer at read-state [version] serves it: unread 1 until the read is in it. */
    private fun served(version: Long, unread: Int) =
        jointChannel.copy(unreadCount = unread, readStateVersion = version, readStateMaxReadSeq = if (version >= 5L) "10" else "8")

    private fun TestScope.rowAnswer(f: Fixture, row: InboxItem) {
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(row))))
        runCurrent()
    }

    private fun TestScope.listAnswer(f: Fixture, row: InboxItem) {
        f.inbox.list = snapshot(listOf(row))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
    }

    /** The read elsewhere (version 5), and the re-read's answer that has it. */
    private fun TestScope.readElsewhere(rowPosition: Boolean = true): Fixture {
        val f = loadedStore(rowPosition)
        f.store.dispatch(remoteRead(maxReadSeq = 10L, version = 5L))
        runCurrent()
        rowAnswer(f, served(version = 5L, unread = 0))
        assertEquals(0, f.row().unreadCount)
        return f
    }

    @Test
    fun anAnswerBehindTheRemoteReadIsReadAgainUntilOneHasIt() = runTest {
        // #proj-mobile:#740: the read model did not have the read at the first re-read; its unread stayed until a list read.
        for (rowPosition in listOf(true, false)) {
            val label = "inbox_row_position_v1=$rowPosition"
            val f = loadedStore(rowPosition)
            f.store.dispatch(remoteRead(maxReadSeq = 10L, version = 5L))
            runCurrent()
            rowAnswer(f, served(version = 4L, unread = 1))
            assertEquals(1, f.row().unreadCount, "the answer decides: $label")
            val behind = assertNotNull(f.traces.last().answer, label)
            assertTrue(behind.behind && behind.rereads, label)
            assertEquals(1, behind.servedUnread, label)
            assertEquals("last-joint-1", behind.servedMessageId, label)
            assertEquals(4L to 5L, behind.servedReadVersion to behind.knownReadVersion, label)

            rowAnswer(f, served(version = 5L, unread = 0))
            assertEquals(0, f.row().unreadCount, "the answer with the read: $label")
            assertEquals(0, f.store.state.value.snapshot!!.totalUnreadCount, label)
            assertFalse(assertNotNull(f.traces.last().answer).behind, label)
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(2, f.inbox.rowReads.size, "settled: $label")
            assertEquals(1, f.inbox.listReads, "no list re-read: $label")
        }
    }

    @Test
    fun answersThatStayBehindAreReadAgainTwiceOnly() = runTest {
        val f = loadedStore(rowPosition = true)
        f.store.dispatch(remoteRead(maxReadSeq = 10L, version = 5L))
        runCurrent()
        repeat(1 + ActivityJointBehindRereadsMax) { rowAnswer(f, served(version = 4L, unread = 1)) }
        assertFalse(assertNotNull(f.traces.last().answer).rereads)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1 + ActivityJointBehindRereadsMax, f.inbox.rowReads.size)
        assertEquals(1, f.row().unreadCount)
    }

    @Test
    fun anOlderServedStateDoesNotBringTheUnreadBack() = runTest {
        for (rowPosition in listOf(true, false)) {
            val label = "inbox_row_position_v1=$rowPosition"
            val f = readElsewhere(rowPosition)
            listAnswer(f, served(version = 4L, unread = 1))
            assertEquals(2, f.inbox.listReads, label)
            assertEquals(0, f.row().unreadCount, "same message, before the read: $label")
            assertEquals(0, f.store.state.value.snapshot!!.totalUnreadCount, label)
            listAnswer(f, served(version = 4L, unread = 1).copy(lastMessageId = MessageId("m-9"), lastMessageAt = "2026-12-16T15:00:00.000Z"))
            assertEquals(0, f.row().unreadCount, "an earlier message: $label")
        }
    }

    @Test
    fun aNewerMessageAfterTheRemoteReadIsUnreadAgain() = runTest {
        val newer = MessageId("m-11")
        for (version in listOf(4L, 5L)) {
            val f = readElsewhere()
            listAnswer(f, served(version, unread = 1).copy(lastMessageId = newer, lastMessageAt = "2026-12-16T15:40:00.000Z"))
            assertEquals(1 to newer, f.row().let { it.unreadCount to it.lastMessageId }, "answer at read-state version $version")
        }
    }

    @Test
    fun markedUnreadElsewhereAfterTheReadShowsUnread() = runTest {
        val f = readElsewhere()
        listAnswer(f, served(version = 6L, unread = 1))
        assertEquals(1, f.row().unreadCount)
    }

    @Test
    fun theLedgerPlacesAnswersByReadStateVersionOnly() {
        var now = 0L
        val ledger = ActivityJointRemoteReadLedger(nowMillis = { now })
        ledger.note("joint-1", readSeq = 10L, version = 5L, source = ActivityJointRemoteReadSource.Realtime)
        assertNull(ledger.askAgain(jointChannel), "no version served: cannot tell")
        assertNull(ledger.askAgain(served(version = 5L, unread = 1)), "the answer has the read")
        assertFalse(ledger.olderThanSettled(served(version = 4L, unread = 1)), "no answer showed it read yet")

        ledger.noteServed(served(version = 5L, unread = 0))
        assertTrue(ledger.olderThanSettled(served(version = 4L, unread = 1)))
        val unknownTime = served(version = 4L, unread = 1).copy(lastMessageId = MessageId("m-x"), lastMessageAt = null)
        assertFalse(ledger.olderThanSettled(unknownTime), "a message it cannot place is shown")
        now = ActivityLocalMutationHoldMillis + 1L
        assertFalse(ledger.olderThanSettled(served(version = 4L, unread = 1)), "past the bound the answer is taken")

        // The server's read state is gone: its versions begin again.
        ledger.noteServed(jointChannel.copy(readStateAbsent = true))
        assertNull(ledger.versionOf("joint-1"))
    }
}
