package build.raft.app.data

import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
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
 * #raft-architecture:#67, class A (`inbox_row_position_v1`): a local read hold covers the live seqs up to the read,
 * not a live message that arrived after it. Before, every answer merged while the hold stood marked every applied
 * live seq read (`withAllAppliedRead`), so a background answer at the old position took a newer live reply's unread
 * away (1 -> 0, `background_reread` / `list_refresh`, `cause=none`). Web releases its hold on such a message
 * (`releaseActivityReadHoldForMessage`); here the hold reaches only through its seq, so the hold still keeps a stale
 * served copy at the old position read while the newer message counts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreReadHoldLiveTest {
    /** List reads answer from [lists] (the last one repeats); row reads wait for [rowAnswer]. */
    private class RecordingInbox(private val lists: List<InboxSnapshot>) : InboxRepository by FakeInboxRepository(lists) {
        private var listReads = 0
        var rowReads = 0
        var rowAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> =
            DataResult.Content(lists.getOrElse(listReads++) { lists.last() })

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            rowReads += 1
            val answer = CompletableDeferred<DataResult<InboxSnapshot>>()
            rowAnswer = answer
            return answer.await()
        }
    }

    private class Fixture(val store: SharedActivityStore, val inbox: RecordingInbox) {
        fun row(): InboxItem = store.state.value.items.first { it.key == "channel:channel-1" }
    }

    private fun TestScope.loadedStore(
        lists: List<InboxSnapshot>,
        versions: PerReceiverStateVersionStore = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore()),
    ): Fixture {
        val inbox = RecordingInbox(lists)
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = versions,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, inbox)
    }

    /** The row at 10, as served (its read marker at 10 too). */
    private fun rowAt10(unread: Int) =
        activityItem("channel-1", unread).copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")

    private fun live(id: String, seq: Long) =
        SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message(id, channelId = "channel-1", seq = seq)))

    private val owner = ReadReceiptOwner("production", "user-1", "server-1")

    /** The reader reads channel-1 here (Activity tap / open): the row's read hold starts, the write still in flight. */
    private fun localRead(revision: Long = 1L) =
        SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, ChannelId("channel-1"), revision, ReadReceiptTarget.All))

    private fun readState(maxReadSeq: Long, version: Long = 2L) =
        SharedActivityIntent.ApplyRealtimeEvent(
            PerReceiverReadStateChanged(
                serverId = ServerId("server-1"),
                scopes = listOf(PerReceiverReadStateScope(ChannelId("channel-1"), maxReadSeq = maxReadSeq, readStateVersion = version))
            )
        )

    /** Read at 10 (hold), then live 11 from someone else: the row shows 1. */
    private fun TestScope.heldThenNewerLive(vararg answers: InboxSnapshot): Fixture {
        val f = loadedStore(listOf(snapshot(listOf(rowAt10(unread = 1)))) + answers)
        f.store.dispatch(localRead())
        runCurrent()
        assertEquals(0, f.row().unreadCount, "the read clears the row")
        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(1 to "11", f.row().let { it.unreadCount to it.latestActivitySeq }, "the reply after the read counts")
        return f
    }

    @Test
    fun aListAnswerAtTheOldPositionKeepsALiveReplyNewerThanTheRead() = runTest {
        // #13's shape on list_refresh. The view has the read (0 at 10), or not yet (still 1 at 10): either way the
        // read covers 10 and the reply at 11 stays unread. Forgetting the hold instead would show the stale 1 + 1.
        for (servedUnread in listOf(0, 1)) {
            val f = heldThenNewerLive(snapshot(listOf(rowAt10(unread = servedUnread))))
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            assertEquals(1 to "11", f.row().let { it.unreadCount to it.latestActivitySeq }, "served $servedUnread at 10")
        }
    }

    @Test
    fun aRowReReadAtTheOldPositionKeepsALiveReplyNewerThanTheRead() = runTest {
        // background_reread: a row read (`?ids=`, here asked by an ambiguous seq at or below the row's position).
        for (servedUnread in listOf(0, 1)) {
            val f = heldThenNewerLive()
            f.store.dispatch(live("m-9", seq = 9L))
            advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
            runCurrent()
            assertEquals(1, f.inbox.rowReads)
            f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(rowAt10(unread = servedUnread)))))
            runCurrent()
            assertEquals(1 to "11", f.row().let { it.unreadCount to it.latestActivitySeq }, "served $servedUnread at 10")
        }
    }

    @Test
    fun aSyncRowAtTheOldPositionKeepsALiveReplyNewerThanTheRead() = runTest {
        val f = heldThenNewerLive()
        val upsert = syncInboxRowUpsert(1, "channel-1", syncInboxChannelRow("channel-1", "10", unread = 0, maxReadSeq = "10"))
        val changes = parseSyncChangesPage(syncChangesBody("c1.1.1", changes = listOf(upsert)))!!.changes.filterIsInstance<RaftSyncInboxRowChange>()
        f.store.applySyncInboxRows("server-1", changes)
        runCurrent()
        assertEquals(1 to "11", f.row().let { it.unreadCount to it.latestActivitySeq })
    }

    @Test
    fun aLiveMessageAtOrBelowTheReadKeepsTheHold() = runTest {
        // Live 11 lands first, then the reader reads the row as shown (through 11): the hold covers 11, so an answer
        // at the old position does not bring it back. A later reply (12) is past the read and counts, alone.
        val f = loadedStore(listOf(snapshot(listOf(rowAt10(unread = 0)))))
        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(1, f.row().unreadCount)
        f.store.dispatch(localRead())
        runCurrent()
        assertEquals(0, f.row().unreadCount)

        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(0 to "11", f.row().let { it.unreadCount to it.latestActivitySeq }, "11 is covered by the read")

        f.store.dispatch(live("m-12", seq = 12L))
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1 to "12", f.row().let { it.unreadCount to it.latestActivitySeq }, "only 12 counts")
    }

    @Test
    fun aRemoteReadBelowALiveReplyAfterTheHoldDoesNotCoverTheReply() = runTest {
        // The remote-read projection also read every applied seq while a hold stood, and then re-armed the hold at
        // the row's current marker (the reply's). A read of 10 from elsewhere must leave the reply at 11 unread.
        val f = heldThenNewerLive(snapshot(listOf(rowAt10(unread = 0))))
        f.store.dispatch(readState(maxReadSeq = 10L))
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1 to "11", f.row().let { it.unreadCount to it.latestActivitySeq })
    }

    @Test
    fun aLedgerReadBelowTheLiveReplyLowersOnlyWhatItCovers() = runTest {
        // AndyLok's `list_row_corrected step=ledger`: the ledger's read covers the served row (10), not the reply
        // (11). Its fold reads applied seqs at or below its cursor only; list and row answers keep the reply.
        val versions = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        val f = loadedStore(listOf(snapshot(listOf(rowAt10(unread = 1))), snapshot(listOf(rowAt10(unread = 1)))), versions)
        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(2, f.row().unreadCount)
        versions.applyOrObserveReadStateFact(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1"), 2L, 10L)
        f.store.dispatch(readState(maxReadSeq = 10L))
        runCurrent()
        assertEquals("10", f.store.rowPositionReadSeqForTest("channel-1").first)

        // list_refresh: a stale answer at 10 (1 unread, computed before the read).
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1 to "11", f.row().let { it.unreadCount to it.latestActivitySeq })

        // background_reread: the same answer by row read.
        f.store.dispatch(live("m-9", seq = 9L))
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(rowAt10(unread = 1)))))
        runCurrent()
        assertEquals(1 to "11", f.row().let { it.unreadCount to it.latestActivitySeq })
    }

    /** The first list read answers at once; each later one waits for [listAnswer] (a read in flight). Row reads wait too. */
    private class GatedInbox(private val initial: InboxSnapshot) : InboxRepository by FakeInboxRepository(listOf(initial)) {
        private var listReads = 0
        var listAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null
        var rowAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            if (listReads++ == 0) return DataResult.Content(initial)
            val answer = CompletableDeferred<DataResult<InboxSnapshot>>()
            listAnswer = answer
            return answer.await()
        }

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            val answer = CompletableDeferred<DataResult<InboxSnapshot>>()
            rowAnswer = answer
            return answer.await()
        }
    }

    private fun TestScope.gatedStore(initial: InboxItem = rowAt10(unread = 0)): Pair<SharedActivityStore, GatedInbox> {
        val inbox = GatedInbox(snapshot(listOf(initial)))
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return store to inbox
    }

    private fun SharedActivityStore.shown(): Pair<Int, String?> =
        state.value.items.first { it.key == "channel:channel-1" }.let { it.unreadCount to it.latestActivitySeq }

    @Test
    fun withNoReadHoldAListReadInFlightBeforeTheLivePatchKeepsIt() = runTest {
        // AndyLok (#67 dbd069e7): the list read was sent before the patch and answers without the message.
        val (store, inbox) = gatedStore()
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(1 to "11", store.shown())
        inbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(rowAt10(unread = 0)))))
        runCurrent()
        assertEquals(1 to "11", store.shown(), "list_refresh")
    }

    @Test
    fun withNoReadHoldABackgroundListReadInFlightBeforeTheLivePatchKeepsIt() = runTest {
        // realtime_fallback (background_reread): asked by a message for a row the list lacks.
        val (store, inbox) = gatedStore()
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-1", channelId = "channel-9", seq = 1L))))
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()
        val inFlight = inbox.listAnswer!!
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(1 to "11", store.shown())
        inFlight.complete(DataResult.Content(snapshot(listOf(rowAt10(unread = 0)))))
        runCurrent()
        assertEquals(1 to "11", store.shown(), "background list read")
    }

    @Test
    fun withNoReadHoldARowReadInFlightBeforeTheLivePatchKeepsIt() = runTest {
        val (store, inbox) = gatedStore()
        store.dispatch(live("m-9", seq = 9L))
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        val inFlight = inbox.rowAnswer!!
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(1 to "11", store.shown())
        inFlight.complete(DataResult.Content(snapshot(listOf(rowAt10(unread = 0)))))
        runCurrent()
        assertEquals(1 to "11", store.shown(), "row read")
    }

    @Test
    fun withNoReadHoldASyncRowAtTheOldPositionKeepsIt() = runTest {
        // A sync pull in flight before the patch: its upsert at the old position lands after it.
        val (store, _) = gatedStore()
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        val upsert = syncInboxRowUpsert(1, "channel-1", syncInboxChannelRow("channel-1", "10", unread = 0))
        val changes = parseSyncChangesPage(syncChangesBody("c1.1.1", changes = listOf(upsert)))!!.changes.filterIsInstance<RaftSyncInboxRowChange>()
        store.applySyncInboxRows("server-1", changes)
        runCurrent()
        assertEquals(1 to "11", store.shown(), "sync row")
    }

    // A joint row takes a live message created after its latest message as served (#67, Tenny 9959d843); live
    // messages here are created at message()'s default, 2026-07-13T03:00:00Z.
    private val jointChannelRow =
        rowAt10(unread = 0).copy(channelKind = ConversationKind.Joint, channelType = "joint", lastMessageAt = "2026-07-13T02:00:00Z")
    private val jointThreadRow =
        threadItem("thread-1").copy(
            parentChannelType = "joint",
            replyCount = 2,
            latestActivitySeq = "20",
            readStateLatestActivitySeq = "20",
            latestActivityAt = "2026-07-13T02:00:00Z",
        )

    @Test
    fun aJointChannelRowsLivePatchSurvivesAnOlderListReadInFlight() = runTest {
        // Scout's web cause (#67 1680c2a7): the per-row rule does not take a joint row's live message. Here it is
        // patched the earlier way and held by its realtime high-water against an answer that lacks it.
        val (store, inbox) = gatedStore(jointChannelRow)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(1 to "11", store.shown())
        inbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(jointChannelRow))))
        runCurrent()
        assertEquals(1 to "11", store.shown(), "joint channel row")
    }

    @Test
    fun aJointThreadRowsLivePatchSurvivesAnOlderListReadInFlight() = runTest {
        val (store, inbox) = gatedStore(jointThreadRow)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("r-21", channelId = "thread-1", seq = 21L))))
        runCurrent()
        fun shownThread() = store.state.value.items.first { it.key == jointThreadRow.key }.let { it.unreadCount to it.latestActivityMessageId }
        assertEquals(1 to MessageId("r-21"), shownThread())
        inbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(jointThreadRow))))
        runCurrent()
        assertEquals(1 to MessageId("r-21"), shownThread(), "joint thread row")
    }


    @Test
    fun aReadHoldReachesThroughTheHigherOfItsMarkerAndTheAppliedSeqs() {
        val overlay = ActivityLocalMutationOverlay(nowMillis = { 0L })
        val owner = ActivityOverlayOwner("server-1", "user-1")
        val row = rowAt10(unread = 1)
        assertEquals(ActivityHeldRead.None, overlay.heldRead(owner, row.key))
        overlay.remember(owner, row)
        assertEquals(ActivityHeldRead.Through("10"), overlay.heldRead(owner, row.key))
        // A live message that did not move the marker (applied at 12) is covered by a read of the row as shown.
        overlay.remember(owner, row, readThroughSeq = "12")
        assertEquals(ActivityHeldRead.Through("12"), overlay.heldRead(owner, row.key))
        // No seq to bound it (an anchor-only marker): every applied seq, as before.
        overlay.remember(owner, row.copy(readStateLatestActivitySeq = null, latestActivityMessageId = MessageId("m-10")))
        assertEquals(ActivityHeldRead.All, overlay.heldRead(owner, row.key))

        val state =
            ActivityRowState(
                unreadCount = 2,
                hasMention = true,
                position = "10",
                mentionOnly = false,
                applied = listOf(ActivityRowAppliedSeq("11", counts = true, mention = false), ActivityRowAppliedSeq("12", counts = true, mention = true)),
            )
        assertEquals(listOf(false, true), state.withHeldReadApplied(ActivityHeldRead.Through("11")).applied.map { it.counts })
        assertEquals(listOf(false, false), state.withHeldReadApplied(ActivityHeldRead.All).applied.map { it.counts })
        assertEquals(state, state.withHeldReadApplied(ActivityHeldRead.None))
    }
}
