package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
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

/**
 * #raft-architecture:#81 (case 4, AndyLok): the same person read a Joint channel on iOS; Android got the read (a sync
 * pull 5 s later) but its Activity row kept the old unread for 13.7 s more. A Joint row is never cleared by a read's
 * seq (shared contract `joint_row_read_elsewhere_by_seq_rereads`), and the read only asked for the throttled list
 * re-read (2.5 s window, 30 s hidden). Now the row alone is re-read (`?ids=`, repeats coalesced) and its answer
 * taken; `activity:joint_remote_read` says the read was received, deferred to that re-read, and applied.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreJointRemoteReadTest {
    /** The first list read answers [initial]; later list reads are counted and answer it again; row reads wait for [rowAnswer]. */
    private class RecordingInbox(private val initial: InboxSnapshot) : InboxRepository by FakeInboxRepository(listOf(initial)) {
        var listReads = 0
        val rowReads = mutableListOf<List<String>>()
        var rowAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            listReads += 1
            return DataResult.Content(initial)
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
}
