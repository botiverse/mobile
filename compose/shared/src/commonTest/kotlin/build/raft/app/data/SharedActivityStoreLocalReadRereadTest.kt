package build.raft.app.data

import build.raft.app.data.realtime.PerReceiverReadStateCheckpoint
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #raft-architecture:#81 (AndyLok, Android 1.43.0): a thread just opened, and a channel just read, showed their unread
 * again on a background re-read (`?ids=`) at the same latest seq (`cause=open_read_reverted`, `seq_changed=none`).
 *
 * The read's ack raised the row's read seq without its `readStateVersion`. A read state older than the ack that was
 * folded after it (an earlier read's socket fact, or a checkpoint saved before the read) has a lower cursor, so it was
 * taken for a Mark as Unread elsewhere: the read seq and the read hold went, and the next answer computed before the
 * read brought the unread back. Web takes the ack into its ledger with its version (`applyReadAllAck`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreLocalReadRereadTest {
    private class RecordingInbox(var list: InboxSnapshot) : InboxRepository by FakeInboxRepository(listOf(list)) {
        var rows: InboxSnapshot = list
        var rowReads = 0

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> =
            DataResult.Content(list)

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            rowReads += 1
            return DataResult.Content(rows)
        }
    }

    /** One row kind and how it is read here: a thread opened from the list (all), a channel by its page's visible read (to a seq). */
    private enum class Shape(val scopeId: String, val target: ReadReceiptTarget) {
        OpenedThread("thread-1", ReadReceiptTarget.All),
        ReadChannel("channel-1", ReadReceiptTarget.ToSeq(100L)),
    }

    /** The read marker an answer computed before the read carries. */
    private enum class AnswerMarker(val seq: String?, val version: Long?) { None(null, null), Older("95", 1L) }

    private val owner = ReadReceiptOwner("production", "user-1", "server-1")

    private fun row(shape: Shape, seq: Long, unread: Int, marker: AnswerMarker = AnswerMarker.None, replies: Int = 5): InboxItem =
        when (shape) {
            Shape.OpenedThread -> threadItem(shape.scopeId, unreadCount = unread).copy(replyCount = replies)
            Shape.ReadChannel -> activityItem(shape.scopeId, unread)
        }.copy(
            hasMention = unread > 0,
            latestActivitySeq = seq.toString(),
            readStateLatestActivitySeq = seq.toString(),
            readStateMaxReadSeq = marker.seq,
            readStateVersion = marker.version,
        )

    private class Fixture(
        val shape: Shape,
        val store: SharedActivityStore,
        val inbox: RecordingInbox,
        val versions: PerReceiverStateVersionStore,
    ) {
        fun unread(): Pair<Int, Boolean> = store.state.value.items.single().let { it.unreadCount to it.hasMention }
    }

    private fun TestScope.loadedStore(shape: Shape, rowPosition: Boolean = true): Fixture {
        val inbox = RecordingInbox(snapshot(listOf(row(shape, seq = 100L, unread = 5))))
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = versions,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { rowPosition },
                inboxRowPositionEnabled = { rowPosition },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(shape, store, inbox, versions).also { assertEquals(5 to true, it.unread()) }
    }

    /** The read here, then its write's answer 90 ms later. */
    private fun TestScope.readHere(f: Fixture, ackVersion: Long? = 3L) {
        val channelId = ChannelId(f.shape.scopeId)
        f.store.dispatch(SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, channelId, 1L, f.shape.target)))
        runCurrent()
        assertEquals(0 to false, f.unread(), "${f.shape}: read at once")
        advanceTimeBy(90L)
        val request =
            when (val target = f.shape.target) {
                ReadReceiptTarget.All -> ReadReceiptRequest.All(channelId, owner, revision = 1L)
                is ReadReceiptTarget.ToSeq -> ReadReceiptRequest.ToSeq(channelId, target.seq, owner, revision = 1L)
            }
        f.store.dispatch(
            SharedActivityIntent.ApplyReadReceiptResult(request, succeeded = true, maxReadSeq = 100L, readStateVersion = ackVersion)
        )
        runCurrent()
    }

    private fun TestScope.readState(f: Fixture, maxReadSeq: Long, version: Long) {
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(PerReceiverReadStateScope(ChannelId(f.shape.scopeId), maxReadSeq = maxReadSeq, readStateVersion = version)),
                )
            )
        )
        runCurrent()
    }

    /** A background row re-read (asked by a message at or below the row's position), answered with [answer]. */
    private fun TestScope.reread(f: Fixture, answer: InboxItem) {
        f.inbox.rows = snapshot(listOf(answer))
        val before = f.inbox.rowReads
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-old-$before", channelId = f.shape.scopeId, seq = 90L - before)))
        )
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertTrue(f.inbox.rowReads > before, "the row was re-read")
    }

    private val cases = Shape.entries.flatMap { shape -> AnswerMarker.entries.map { marker -> shape to marker } }

    @Test
    fun anEarlierReadsStateAfterTheAckDoesNotBringTheUnreadBack() = runTest {
        for ((shape, marker) in cases) {
            val label = "$shape, answer marker $marker"
            val f = loadedStore(shape)
            readHere(f)
            // An earlier read's `read_state:updated` (version 2) comes after this read's answer (version 3).
            readState(f, maxReadSeq = 97L, version = 2L)
            reread(f, row(shape, seq = 100L, unread = 5, marker = marker))
            assertEquals(0 to false, f.unread(), "$label: computed before the read, same latest seq: stays read")

            // This read's own state, then one more lagging answer.
            readState(f, maxReadSeq = 100L, version = 3L)
            reread(f, row(shape, seq = 100L, unread = 5, marker = marker))
            assertEquals(0 to false, f.unread(), "$label: still read")

            reread(f, row(shape, seq = 101L, unread = 1, marker = marker, replies = 6))
            assertEquals(1 to true, f.unread(), "$label: a newer latest seq is unread")
        }
    }

    @Test
    fun aCheckpointSavedBeforeTheReadDoesNotBringTheUnreadBack() = runTest {
        for ((shape, marker) in cases) {
            val label = "$shape, answer marker $marker"
            val f = loadedStore(shape)
            // Held from before (another store of this process, or an earlier run), not folded into this row yet.
            f.versions.writeReadStateCheckpoint(
                ServerId("server-1"),
                MemberId("user-1"),
                ChannelId(shape.scopeId),
                PerReceiverReadStateCheckpoint(version = 1L, maxReadSeq = 95L),
            )
            readHere(f)
            // The first answer after the ack is a list one (the log's `local_read` at 34.492), the second the re-read.
            f.inbox.list = snapshot(listOf(row(shape, seq = 100L, unread = 5, marker = marker)))
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            assertEquals(0 to false, f.unread(), "$label: the list answer")
            reread(f, row(shape, seq = 100L, unread = 5, marker = marker))
            assertEquals(0 to false, f.unread(), "$label: the row re-read")

            reread(f, row(shape, seq = 101L, unread = 1, marker = marker, replies = 6))
            assertEquals(1 to true, f.unread(), "$label: a newer latest seq is unread")
        }
    }

    @Test
    fun aMarkAsUnreadElsewhereAfterTheReadStillShowsTheUnread() = runTest {
        for (shape in Shape.entries) {
            val f = loadedStore(shape)
            readHere(f)
            // Newer than the ack, its cursor moved back: a counted Mark as Unread on another device.
            readState(f, maxReadSeq = 95L, version = 4L)
            reread(f, row(shape, seq = 100L, unread = 5).copy(readStateMaxReadSeq = "95", readStateVersion = 4L))
            assertEquals(5 to true, f.unread(), "$shape")
        }
    }

    @Test
    fun aHoldOutlastsAMarkerPastTheAckAtTheSameLatestSeq() = runTest {
        // Without the position rule the hold alone keeps the row: a quiet line (102) stored past the read moves the
        // read-state marker, not the row's latest seq, so the unread served at 100 is all read.
        val f = loadedStore(Shape.ReadChannel, rowPosition = false)
        readHere(f)
        for (marker in AnswerMarker.entries) {
            f.inbox.list =
                snapshot(listOf(row(Shape.ReadChannel, seq = 100L, unread = 5, marker = marker).copy(readStateLatestActivitySeq = "102")))
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            assertEquals(0 to false, f.unread(), "answer marker $marker")
        }
        // An answer that has the read (its marker at it) is the server's word: taken.
        f.inbox.list =
            snapshot(
                listOf(row(Shape.ReadChannel, seq = 100L, unread = 1).copy(readStateLatestActivitySeq = "102", readStateMaxReadSeq = "100", readStateVersion = 3L))
            )
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1 to true, f.unread(), "a read marker at the local read wins")
    }
}
