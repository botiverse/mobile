package build.raft.app.data

import build.raft.app.model.ActivityDoneRowKind
import build.raft.app.model.ActivityDoneUpdated
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageType
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for `#wg-mobile-sync:#346` (`botiverse/slock` `#17177`
 * `inboxDoneReappearedAfterCommit.test.ts`): `slock.activity.item_reappeared` after a committed
 * Done (`after_commit_sync_reread`, `after_commit_new_message`, `after_commit_other_device`,
 * `unknown`), deduplication with `suppression_marker_newer` / `done_failed`, frontier catch-up
 * `was_unread_at_click` preservation, bounded 200-entry map, and server/reset cleanup.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreDoneReappearedAfterCommitTest {
    private val serverId = ServerId("server-1")

    private fun storageRow(
        channelId: String = "ch-1",
        unread: Int = 1,
        latestActivitySeq: String = "10",
        readStateSeq: String = "10",
        doneFrontierSeq: String = "10",
    ): InboxItem =
        InboxItem(
            key = "channel:$channelId",
            kind = InboxItemKind.Channel,
            channelId = ChannelId(channelId),
            channelName = channelId,
            channelKind = ConversationKind.Channel,
            channelType = "channel",
            unreadCount = unread,
            firstUnreadMessageId = if (unread > 0) MessageId("m-$latestActivitySeq") else null,
            lastMessageId = MessageId("m-$latestActivitySeq"),
            latestActivityMessageId = MessageId("m-$latestActivitySeq"),
            latestActivitySeq = latestActivitySeq,
            readStateLatestActivitySeq = readStateSeq,
            doneFrontierSeq = doneFrontierSeq,
            doneFrontierSeqPresent = true,
        )

    private class MutableInboxRepository(
        var serving: InboxSnapshot,
        var failNextDone: Boolean = false,
        var failOnDoneCallNumber: Int? = null,
        var failErrorCode: String = "done_failed",
        var doneGate: CompletableDeferred<Unit>? = null,
    ) : InboxRepository {
        val doneCalls = mutableListOf<Pair<ChannelId, InboxDoneFrontier>>()
        var loadInitialCount = 0

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            loadInitialCount += 1
            return DataResult.Content(serving)
        }

        override suspend fun loadMore(serverId: ServerId, filter: InboxFilter, offset: Int, limit: Int): DataResult<InboxSnapshot> =
            DataResult.Content(serving)

        override suspend fun markDone(channelId: ChannelId, frontier: InboxDoneFrontier): DataResult<InboxDoneResult> {
            doneCalls += channelId to frontier
            doneGate?.await()
            val shouldFail = failNextDone || (failOnDoneCallNumber != null && doneCalls.size == failOnDoneCallNumber)
            return if (shouldFail) {
                DataResult.Error(ScreenError(failErrorCode))
            } else {
                DataResult.Content(InboxDoneResult(channelId))
            }
        }
    }

    private fun TestScope.testStore(
        inbox: InboxRepository,
        traces: MutableList<Pair<String, ActivityDoneTraceEvent>>,
        holdMillis: Long = ActivityLocalMutationHoldMillis,
        conversationRepository: FakeConversationRepository = FakeConversationRepository(),
    ): SharedActivityStore =
        activityStore(
            scope = backgroundScope,
            inboxRepository = inbox,
            conversationRepository = conversationRepository,
            authStore = InMemoryRaftAuthSessionStore(sampleSession()),
            localMutationHoldMillis = holdMillis,
            nowMillis = { testScheduler.currentTime },
            realtimeBackgroundRefreshIntervalMillis = 60_000L,
            activityDoneTraceSink = { sid, event -> traces += sid to event },
        )

    private fun List<Pair<String, ActivityDoneTraceEvent>>.reappeared(): List<ActivityDoneTraceEvent.ItemReappeared> =
        mapNotNull { it.second as? ActivityDoneTraceEvent.ItemReappeared }

    @Test
    fun staleListRereadPastHoldReportsAfterCommitSyncRereadOnce() = runTest {
        val row = storageRow(unread = 2, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        advanceTimeBy(1_000L)
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        assertTrue(store.state.value.items.isEmpty())
        assertTrue(traces.reappeared().isEmpty())

        // Past the 90s hold, server still lists the same row with unchanged seq.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 5_000L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val events = traces.reappeared()
        assertEquals(1, events.size)
        val event = events.single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, event.cause)
        assertEquals(ActivityDoneTraceRowKind.Channel, event.rowKind)
        assertEquals(true, event.wasUnreadAtClick)
        assertEquals(ActivitySeqChange.None, event.seqChanged)
        assertEquals(ActivityLocalMutationHoldMillis + 5_000L, event.msSinceClick)
        assertEquals(true, event.held)
        assertEquals(ActivityDoneHoldKind.Marker, event.hold)
        assertEquals(true, event.toTraceAttrs()["held"]?.jsonPrimitive?.boolean)
        assertEquals("marker", event.toTraceAttrs()["hold"]?.jsonPrimitive?.content)

        // A second refresh must not report again.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(1, traces.reappeared().size)
    }

    @Test
    fun newerLatestActivitySeqPastHoldReportsAfterCommitNewMessage() = runTest {
        val row = storageRow(unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        inbox.serving = snapshot(listOf(storageRow(unread = 1, latestActivitySeq = "11", readStateSeq = "11", doneFrontierSeq = "11")))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitNewMessage, event.cause)
        assertEquals(ActivitySeqChange.Both, event.seqChanged)
    }

    @Test
    fun remoteUndoFlagsAfterCommitOtherDeviceAndSubsequentRemoteDoneClearsFlag() = runTest {
        val row = storageRow(channelId = "ch-1", unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val row2 = storageRow(channelId = "ch-2", unread = 1, latestActivitySeq = "20", readStateSeq = "20", doneFrontierSeq = "20")
        val inbox = MutableInboxRepository(snapshot(listOf(row, row2)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(row))
        store.dispatch(SharedActivityIntent.MarkDone(row2))
        runCurrent()
        assertTrue(store.state.value.items.isEmpty())

        // Remote undo on ch-1 -> releases hold and marks otherDeviceCleared = true.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = serverId,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-1",
                    done = false,
                    position = null,
                )
            )
        )
        // Remote undo then remote done on ch-2 -> clears otherDeviceCleared back to false.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = serverId,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-2",
                    done = false,
                    position = null,
                )
            )
        )
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = serverId,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-2",
                    done = true,
                    position = "20",
                )
            )
        )
        runCurrent()

        // Reload serves both rows with unchanged seqs past hold.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        inbox.serving = snapshot(listOf(row, row2))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val events = traces.reappeared()
        assertEquals(2, events.size)
        assertEquals(ActivityReappearCause.AfterCommitOtherDevice, events[0].cause)
        assertEquals(ActivitySeqChange.None, events[0].seqChanged)
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, events[1].cause)
        assertEquals(ActivitySeqChange.None, events[1].seqChanged)
    }

    @Test
    fun holdLiftedDuringFlightOrAfterCommitReportsSuppressionMarkerNewerOnlyOnce() = runTest {
        val row = storageRow(channelId = "ch-1", unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val row2 = storageRow(channelId = "ch-2", unread = 1, latestActivitySeq = "20", readStateSeq = "20", doneFrontierSeq = "20")
        val gate = CompletableDeferred<Unit>()
        val inbox = MutableInboxRepository(snapshot(listOf(row, row2)), doneGate = gate)
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        // 1) Start Done on ch-1 (in flight), then a newer row lifts the hold before Done confirms.
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        val newerRow1 = storageRow(channelId = "ch-1", unread = 1, latestActivitySeq = "11", readStateSeq = "11", doneFrontierSeq = "11")
        inbox.serving = snapshot(listOf(newerRow1, row2))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        // Hold lifted mid-flight: reported once as suppression_marker_newer.
        assertEquals(listOf(ActivityReappearCause.SuppressionMarkerNewer), traces.reappeared().map { it.cause })

        // Now the in-flight Done finishes: confirm() returns false, so committedDones does NOT record ch-1.
        gate.complete(Unit)
        inbox.doneGate = null
        runCurrent()
        assertEquals(listOf(ActivityReappearCause.SuppressionMarkerNewer), traces.reappeared().map { it.cause })

        // Empty then re-list ch-1 -> proves committedDones stayed empty for ch-1 (no after_commit_*).
        inbox.serving = snapshot(listOf(row2))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        inbox.serving = snapshot(listOf(newerRow1, row2))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(ActivityReappearCause.SuppressionMarkerNewer), traces.reappeared().map { it.cause })

        // 2) Post-commit hold lift on ch-2: Done commits cleanly, then within hold a newer row lifts hold.
        store.dispatch(SharedActivityIntent.MarkDone(row2))
        runCurrent()
        val newerRow2 = storageRow(channelId = "ch-2", unread = 1, latestActivitySeq = "21", readStateSeq = "21", doneFrontierSeq = "21")
        inbox.serving = snapshot(listOf(newerRow1, newerRow2))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(
            listOf(ActivityReappearCause.SuppressionMarkerNewer, ActivityReappearCause.SuppressionMarkerNewer),
            traces.reappeared().map { it.cause },
        )

        // Empty then re-list ch-2 -> proves post-commit lift forgot ch-2 from committedDones (no double-report).
        inbox.serving = snapshot(listOf(newerRow1))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        inbox.serving = snapshot(listOf(newerRow1, newerRow2))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(
            listOf(ActivityReappearCause.SuppressionMarkerNewer, ActivityReappearCause.SuppressionMarkerNewer),
            traces.reappeared().map { it.cause },
        )
    }

    @Test
    fun frontierCatchUpPreservesOriginalWasUnreadAtClickOnFailureAndOnLaterReread() = runTest {
        val initialRow = storageRow(channelId = "ch-1", unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(initialRow)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        // 1) Catch-up success: in-place message moves latestActivitySeq to 12 while storage frontier stays 10.
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("msg-12", channelId = "ch-1", seq = 12L))))
        assertEquals("12", store.state.value.items.single().latestActivitySeq)
        assertEquals("10", store.state.value.items.single().doneFrontierSeq)
        // Server returns caught-up row with unread=0 (already read) and frontier=12.
        val caughtUpRow = storageRow(channelId = "ch-1", unread = 0, latestActivitySeq = "12", readStateSeq = "12", doneFrontierSeq = "12")
        inbox.serving = snapshot(listOf(caughtUpRow))
        store.dispatch(SharedActivityIntent.MarkDone(store.state.value.items.single()))
        runCurrent()
        assertTrue(store.state.value.items.isEmpty())
        assertEquals(2, inbox.doneCalls.size)

        // Past hold, server still lists the caught-up row -> after_commit_sync_reread with ORIGINAL wasUnreadAtClick=true.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val rereadEvent = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, rereadEvent.cause)
        assertEquals(true, rereadEvent.wasUnreadAtClick)
        assertEquals(ActivitySeqChange.None, rereadEvent.seqChanged)

        // 2) Catch-up failure (fresh store): fails on catch-up re-Done -> done_failed preserves ORIGINAL wasUnreadAtClick=true, no after_commit_*.
        val failInitial = storageRow(channelId = "ch-2", unread = 1, latestActivitySeq = "20", readStateSeq = "20", doneFrontierSeq = "20")
        val failInbox = MutableInboxRepository(snapshot(listOf(failInitial)), failOnDoneCallNumber = 2)
        val failTraces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val failStore = testStore(failInbox, failTraces)
        failStore.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        failStore.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("msg-22", channelId = "ch-2", seq = 22L))))
        assertEquals("22", failStore.state.value.items.single().latestActivitySeq)
        assertEquals("20", failStore.state.value.items.single().doneFrontierSeq)
        val failCaughtUp = storageRow(channelId = "ch-2", unread = 0, latestActivitySeq = "22", readStateSeq = "22", doneFrontierSeq = "22")
        failInbox.serving = snapshot(listOf(failCaughtUp))
        failStore.dispatch(SharedActivityIntent.MarkDone(failStore.state.value.items.single()))
        runCurrent()

        assertEquals(2, failInbox.doneCalls.size)
        val failEvents = failTraces.reappeared()
        assertEquals(1, failEvents.size)
        assertEquals(ActivityReappearCause.DoneFailed, failEvents.single().cause)
        assertEquals(true, failEvents.single().wasUnreadAtClick)
    }

    @Test
    fun resetClearsCommittedDoneTraceSoLaterLoadEmitsNothing() = runTest {
        val row = storageRow(channelId = "ch-1", unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        assertTrue(store.state.value.items.isEmpty())

        // Server switch / reset clears committed trace before next load.
        store.reset()
        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        assertTrue(traces.reappeared().isEmpty())
    }

    @Test
    fun pureTraceUnitChecksUserActionUnknownCapAndNonConversationExclusion() {
        var now = 10_000L
        val trace = ActivityDoneReappearTrace(nowMillis = { now }, maxCommitted = 2)
        val meta =
            ActivityLocalDoneMeta(
                shownLatestActivitySeq = "10",
                isJoint = false,
                rowKind = ActivityDoneTraceRowKind.Channel,
                wasUnreadAtClick = true,
                clickedAtMillis = 5_000L,
            )

        // Bounded cap (maxCommitted = 2): oldest key ch-1 evicted when ch-3 is added.
        val r1 = storageRow("ch-1")
        val r2 = storageRow("ch-2")
        val r3 = storageRow("ch-3")
        trace.noteCommitted(r1.key, r1, meta)
        trace.noteCommitted(r2.key, r2, meta)
        trace.noteCommitted(r3.key, r3, meta)

        // UserAction consumes ch-2 without emitting.
        assertTrue(trace.detectReappeared(emptyList(), listOf(r1, r2), ActivityDoneRowChange.UserAction).isEmpty())
        // ch-2 already consumed; ch-3 under Other reports unknown.
        val unknown = trace.detectReappeared(emptyList(), listOf(r2, r3), ActivityDoneRowChange.Other)
        assertEquals(1, unknown.size)
        assertEquals(ActivityReappearCause.Unknown, unknown.single().cause)
        assertEquals(5_000L, unknown.single().msSinceClick)

        // Object & mention rows are ignored.
        val obj =
            InboxItem(
                key = "object:artifact:pt_9",
                kind = InboxItemKind.Object,
                channelId = ChannelId("ch-1"),
                channelName = "general",
            )
        trace.noteCommitted(obj.key, obj, meta)
        assertTrue(trace.detectReappeared(emptyList(), listOf(obj), ActivityDoneRowChange.ListRead).isEmpty())
    }

    @Test
    fun http404OnMarkDoneKeepsRowClosedSkipsDoneFailedAndRefreshesInBackground() = runTest {
        val deletedRow = storageRow(channelId = "ch-deleted", unread = 2, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val keptRow = storageRow(channelId = "ch-kept", unread = 1, latestActivitySeq = "20", readStateSeq = "20", doneFrontierSeq = "20")
        val inbox =
            MutableInboxRepository(
                serving = snapshot(listOf(deletedRow, keptRow)),
                failNextDone = true,
                failErrorCode = "http_404",
            )
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, inbox.loadInitialCount)

        // Even if the next refresh transiently still serves the row during the hold, 404 keeps it closed
        // without rolling back, setting an error banner, emitting done_failed, or recording noteCommitted.
        store.dispatch(SharedActivityIntent.MarkDone(deletedRow))
        runCurrent()

        assertEquals(listOf("channel:ch-kept"), store.state.value.items.map { it.key })
        assertNull(store.state.value.errorCode)
        assertEquals(2, inbox.loadInitialCount, "404 must trigger background refresh")
        assertTrue(traces.reappeared().isEmpty(), "404 must not emit done_failed")

        // Past the hold, even if a stale list still had the row, noteCommitted was skipped so no after_commit_* fires.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(traces.reappeared().isEmpty(), "404 must not arm committed-reappear tracking")
    }

    @Test
    fun http404OnFrontierCatchUpDoneKeepsRowClosedWithoutDoneFailed() = runTest {
        val initialRow = storageRow(channelId = "ch-gone", unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val inbox =
            MutableInboxRepository(
                serving = snapshot(listOf(initialRow)),
                failOnDoneCallNumber = 2,
                failErrorCode = "http_404",
            )
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("msg-12", channelId = "ch-gone", seq = 12L))))
        inbox.serving = snapshot(listOf(storageRow(channelId = "ch-gone", unread = 0, latestActivitySeq = "12", readStateSeq = "12", doneFrontierSeq = "12")))
        store.dispatch(SharedActivityIntent.MarkDone(store.state.value.items.single()))
        runCurrent()

        assertEquals(2, inbox.doneCalls.size)
        assertTrue(store.state.value.items.isEmpty(), "404 on catch-up Done must keep row closed")
        assertNull(store.state.value.errorCode)
        assertTrue(traces.reappeared().isEmpty(), "404 on catch-up Done must not emit done_failed")
    }

    @Test
    fun non404ErrorStillRollsBackAndEmitsDoneFailed() = runTest {
        val row = storageRow(channelId = "ch-conflict", unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val inbox =
            MutableInboxRepository(
                serving = snapshot(listOf(row)),
                failNextDone = true,
                failErrorCode = "http_409",
            )
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        assertEquals(listOf("channel:ch-conflict"), store.state.value.items.map { it.key })
        assertEquals(listOf(ActivityReappearCause.DoneFailed), traces.reappeared().map { it.cause })
    }

    @Test
    fun http404OnThreadMarkDoneKeepsRowClosedWithoutDoneFailed() = runTest {
        val threadRow =
            threadItem("thread-gone", unreadCount = 1).copy(
                latestActivitySeq = "30",
                readStateLatestActivitySeq = "30",
                doneFrontierSeq = "30",
                doneFrontierSeqPresent = true,
            )
        val inbox = MutableInboxRepository(serving = snapshot(listOf(threadRow)))
        val conversations =
            FakeConversationRepository().apply {
                markThreadDoneResult = DataResult.Error(ScreenError("http_404"))
            }
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces, conversationRepository = conversations)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(threadRow))
        runCurrent()

        assertEquals(listOf(ChannelId("thread-gone")), conversations.doneThreadChannelIds)
        assertTrue(store.state.value.items.isEmpty(), "404 on thread Done must keep row closed")
        assertNull(store.state.value.errorCode)
        assertEquals(2, inbox.loadInitialCount, "404 on thread Done must trigger background refresh")
        assertTrue(traces.reappeared().isEmpty(), "404 on thread Done must not emit done_failed")
    }

    private fun unmarkedRow(
        channelId: String = "ch-unmarked",
        unread: Int = 1,
        latestActivitySeq: String = "10",
    ): InboxItem =
        InboxItem(
            key = "channel:$channelId",
            kind = InboxItemKind.Channel,
            channelId = ChannelId(channelId),
            channelName = channelId,
            channelKind = ConversationKind.Channel,
            channelType = "channel",
            unreadCount = unread,
            firstUnreadMessageId = null,
            lastMessageId = null,
            latestActivityMessageId = null,
            latestActivitySeq = latestActivitySeq,
            readStateLatestActivitySeq = null,
            doneFrontierSeq = null,
            doneFrontierSeqPresent = false,
        )

    @Test
    fun unheldMarkerNullDoneRelistReportsAfterCommitSyncRereadWithHeldFalseOnce() = runTest {
        val row = unmarkedRow(unread = 1, latestActivitySeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        advanceTimeBy(1_000L)
        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        val initialReappeared = traces.reappeared()
        assertEquals(1, initialReappeared.size)
        assertEquals(ActivityReappearCause.MarkerNull, initialReappeared.single().cause)
        assertNull(initialReappeared.single().held)
        assertFalse("held" in initialReappeared.single().toTraceAttrs())

        traces.clear()
        advanceTimeBy(2_000L)
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val relistEvents = traces.reappeared()
        assertEquals(1, relistEvents.size)
        val event = relistEvents.single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, event.cause)
        assertEquals(false, event.held)
        assertNull(event.hold)
        assertEquals(false, event.toTraceAttrs()["held"]?.jsonPrimitive?.boolean)
        assertFalse("hold" in event.toTraceAttrs())
        assertEquals(true, event.wasUnreadAtClick)
        assertEquals(ActivitySeqChange.None, event.seqChanged)

        // Once per Done: a second refresh must not report again.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(1, traces.reappeared().size)
    }

    @Test
    fun unheldMarkerNullDoneRelistWithNewerActivityReportsAfterCommitNewMessageWithHeldFalse() = runTest {
        val row = unmarkedRow(unread = 1, latestActivitySeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        inbox.serving = snapshot(listOf(unmarkedRow(unread = 1, latestActivitySeq = "12")))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitNewMessage, event.cause)
        assertEquals(false, event.held)
        assertEquals(ActivitySeqChange.Latest, event.seqChanged)
    }

    @Test
    fun unheldMarkerNullDoneStaysRememberedAcrossInFlightListRefresh() = runTest {
        val row = unmarkedRow(unread = 1, latestActivitySeq = "10")
        val gate = CompletableDeferred<Unit>()
        val inbox = MutableInboxRepository(snapshot(listOf(row)), doneGate = gate)
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        // While the unheld write is in flight, a list refresh past the hold window must not wipe unheld state.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        gate.complete(Unit)
        runCurrent()
        traces.clear()

        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, event.cause)
        assertEquals(false, event.held)
    }

    @Test
    fun unheldMarkerNullDoneFailureDoesNotReportAfterCommitRelist() = runTest {
        val row = unmarkedRow(unread = 1, latestActivitySeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(row)), failNextDone = true)
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        assertEquals(
            listOf(ActivityReappearCause.MarkerNull, ActivityReappearCause.DoneFailed),
            traces.reappeared().map { it.cause },
        )
        assertTrue(traces.reappeared().all { it.held == null })
        traces.clear()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(traces.reappeared().isEmpty(), "Failed unheld Done must not arm after_commit tracking")
    }

    // --- #wg-mobile-sync:#422 (botiverse/slock #17912): no-marker exact doneFrontierSeq hold ---

    private fun unmarkedFrontierRow(
        channelId: String = "ch-frontier",
        unread: Int = 1,
        latestActivitySeq: String = "100",
        doneFrontierSeq: String = latestActivitySeq,
        lastMessageId: String = "m-$latestActivitySeq",
    ): InboxItem =
        InboxItem(
            key = "channel:$channelId",
            kind = InboxItemKind.Channel,
            channelId = ChannelId(channelId),
            channelName = channelId,
            channelKind = ConversationKind.Channel,
            channelType = "channel",
            unreadCount = unread,
            firstUnreadMessageId = if (unread > 0) MessageId(lastMessageId) else null,
            lastMessageId = MessageId(lastMessageId),
            latestActivityMessageId = MessageId(lastMessageId),
            latestActivitySeq = latestActivitySeq,
            readStateLatestActivitySeq = null,
            doneFrontierSeq = doneFrontierSeq,
            doneFrontierSeqPresent = true,
        )

    private fun noReplyThreadRow(
        threadId: String = "thread-694",
        parentMessageId: String = "parent-694",
        parentChannelId: String = "ch-parent",
        latestActivityMessageId: String = parentMessageId,
        latestActivitySeq: String = "500",
        doneFrontierSeq: String = latestActivitySeq,
        replyCount: Int = 0,
        unreadCount: Int = 0,
        latestActivityAt: String = "2026-07-30T00:00:00.000Z",
    ): InboxItem =
        InboxItem(
            key = "thread:$threadId",
            kind = InboxItemKind.Thread,
            channelId = ChannelId(threadId),
            channelName = "general",
            threadChannelId = ChannelId(threadId),
            parentChannelId = ChannelId(parentChannelId),
            parentChannelName = "general",
            parentChannelKind = ConversationKind.Channel,
            parentChannelType = "channel",
            parentMessageId = MessageId(parentMessageId),
            parentMessagePreview = "hi",
            parentMessageSenderId = "user-2",
            parentMessageSenderKind = MemberKind.Human,
            latestActivityMessageId = MessageId(latestActivityMessageId),
            latestActivityPreview = "hi",
            latestActivityAt = latestActivityAt,
            latestActivitySenderId = "user-2",
            latestActivitySenderKind = MemberKind.Human,
            latestActivitySeq = latestActivitySeq,
            doneFrontierSeq = doneFrontierSeq,
            doneFrontierSeqPresent = true,
            readStateLatestActivitySeq = null,
            replyCount = replyCount,
            unreadCount = unreadCount,
            isFollowing = true,
        )

    @Test
    fun frontierHoldKeepsMarkerLessRowHiddenInsideCapAndShowsAfterCapWithHoldFrontier() = runTest {
        val row = unmarkedFrontierRow(unread = 1, latestActivitySeq = "100")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        assertEquals(listOf(ActivityReappearCause.MarkerNull), traces.reappeared().map { it.cause })
        assertNull(traces.reappeared().single().held)
        assertNull(traces.reappeared().single().hold)
        traces.clear()

        // Lagging answers with the same frontier stay hidden inside the 90 s cap.
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "held: same exact frontier")

        advanceTimeBy(ActivityDoneFrontierHoldMillis / 2)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "still held inside the 90 s cap")
        assertTrue(traces.reappeared().isEmpty())

        // Past the 90 s cap, the list shows what the server sent and reports hold=frontier once.
        advanceTimeBy(ActivityDoneFrontierHoldMillis / 2 + 1L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })

        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, event.cause)
        assertEquals(true, event.held)
        assertEquals(ActivityDoneHoldKind.Frontier, event.hold)
        assertEquals(ActivitySeqChange.None, event.seqChanged)
        assertEquals(true, event.wasUnreadAtClick)
        assertEquals(true, event.toTraceAttrs()["held"]?.jsonPrimitive?.boolean)
        assertEquals("frontier", event.toTraceAttrs()["hold"]?.jsonPrimitive?.content)

        // Once per Done: a subsequent refresh must not report again.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(1, traces.reappeared().size)
    }

    @Test
    fun frontierHoldShowsImmediatelyOnDifferentFrontierAndDropsHold() = runTest {
        val row = unmarkedFrontierRow(unread = 1, latestActivitySeq = "100")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        val replied = unmarkedFrontierRow(unread = 1, latestActivitySeq = "102", lastMessageId = "m-102")
        inbox.serving = snapshot(listOf(replied))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitNewMessage, event.cause)
        assertEquals(true, event.held)
        assertEquals(ActivityDoneHoldKind.Frontier, event.hold)

        // Hold is gone: a later lagging answer with the old frontier must not hide it again.
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
    }

    @Test
    fun frontierHoldComparesEqualityNeverOrderLowerFrontierShowsImmediately() = runTest {
        val row = unmarkedFrontierRow(unread = 1, latestActivitySeq = "500")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        val lower = unmarkedFrontierRow(unread = 1, latestActivitySeq = "7", lastMessageId = "reply-1")
        inbox.serving = snapshot(listOf(lower))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
    }

    @Test
    fun frontierHoldCapRunsFromWriteCommitNotPress() = runTest {
        val row = unmarkedFrontierRow(unread = 1, latestActivitySeq = "100")
        val gate = CompletableDeferred<Unit>()
        val inbox = MutableInboxRepository(snapshot(listOf(row)), doneGate = gate)
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        // Write lands 15 s after the press (past the old 10 s cap, inside the 90 s in-flight bound);
        // an intervening refresh while in flight keeps the row hidden, and the 90 s cap restarts at commit.
        advanceTimeBy(12_000L)
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "held while write is in flight past old 10 s cap")

        advanceTimeBy(3_000L)
        gate.complete(Unit)
        runCurrent()
        traces.clear()

        // 60 s after press, 45 s after write: still hidden.
        advanceTimeBy(ActivityDoneFrontierHoldMillis / 2)
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "held: within 90 s from write commit")

        // Past 90 s from write commit: shown.
        advanceTimeBy(ActivityDoneFrontierHoldMillis / 2 + 1L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
        assertEquals(ActivityDoneHoldKind.Frontier, traces.reappeared().single().hold)
    }

    @Test
    fun noReplyThreadHeldOnParentFrontierFirstReplyLowerSeqAndEqualSeqDifferentMessageShowImmediately() = runTest {
        // Case 1: first reply with a lower seq in the thread's own domain shows at once.
        val row = noReplyThreadRow(latestActivitySeq = "500", doneFrontierSeq = "500", latestActivityMessageId = "parent-694")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        assertEquals(
            listOf(ActivityReappearCause.MarkerNull to ActivityDoneTraceRowKind.Thread),
            traces.reappeared().map { it.cause to it.rowKind },
        )
        traces.clear()

        // Same parent frontier stays hidden.
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "held: same parent frontier")

        // First reply at seq 1 in thread domain shows immediately.
        val firstReply =
            noReplyThreadRow(
                latestActivityMessageId = "reply-1",
                latestActivitySeq = "1",
                doneFrontierSeq = "1",
                replyCount = 1,
            )
        inbox.serving = snapshot(listOf(firstReply))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, event.cause)
        assertEquals(true, event.held)
        assertEquals(ActivityDoneHoldKind.Frontier, event.hold)
        assertEquals(ActivityDoneTraceRowKind.Thread, event.rowKind)
        assertEquals(ActivitySeqChange.Frontier, event.seqChanged)

        // Case 2: first reply whose seq equals the parent's seq by chance still shows because latestActivityMessageId differs.
        val inbox2 = MutableInboxRepository(snapshot(listOf(row)))
        val traces2 = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store2 = testStore(inbox2, traces2)
        store2.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        inbox2.serving = snapshot(emptyList())
        store2.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        val equalSeqReply =
            noReplyThreadRow(
                latestActivityMessageId = "reply-1",
                latestActivitySeq = "500",
                doneFrontierSeq = "500",
                replyCount = 1,
            )
        inbox2.serving = snapshot(listOf(equalSeqReply))
        store2.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store2.state.value.items.map { it.key })
    }

    @Test
    fun liveMessageEndsChannelFrontierHold() = runTest {
        val row = unmarkedFrontierRow(channelId = "ch-live", unread = 1, latestActivitySeq = "100")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("msg-live", channelId = "ch-live", seq = 101L))))
        runCurrent()

        // Even a lagging server answer without the new message yet shows the row once released.
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
    }

    @Test
    fun liveReplyEndsThreadFrontierHoldWhileQuietLineKeepsIt() = runTest {
        val row = noReplyThreadRow()
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        // A quiet line does not bring a Done row back, so it keeps the frontier hold.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ThreadUpdated(
                    parentMessageId = MessageId("parent-694"),
                    threadChannelId = ChannelId("thread-694"),
                    replyCount = 1,
                    lastReplyAt = "2026-07-30T00:00:01.000Z",
                    participantIds = listOf(MemberId("user-2")),
                    latestReply =
                        ReplyPreview(
                            messageId = "sys-quiet",
                            seq = 1L,
                            content = "converted to a task",
                            senderId = "system",
                            senderType = "system",
                            senderName = "System",
                            createdAt = "2026-07-30T00:00:01.000Z",
                        ),
                    parentChannelId = ChannelId("ch-parent"),
                    parentChannelType = "channel",
                    latestReplyChannelType = "thread",
                    latestReplyMessageType = MessageType.System,
                    latestReplyQuietForPeople = true,
                )
            )
        )
        runCurrent()
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "quiet line must keep the frontier hold")

        // A person's reply ends the frontier hold so even a lagging answer shows the row.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ThreadUpdated(
                    parentMessageId = MessageId("parent-694"),
                    threadChannelId = ChannelId("thread-694"),
                    replyCount = 1,
                    lastReplyAt = "2026-07-30T00:00:02.000Z",
                    participantIds = listOf(MemberId("user-2")),
                    latestReply =
                        ReplyPreview(
                            messageId = "reply-1",
                            seq = 2L,
                            content = "hello",
                            senderId = "user-2",
                            senderType = "user",
                            senderName = "alice",
                            createdAt = "2026-07-30T00:00:02.000Z",
                        ),
                    parentChannelId = ChannelId("ch-parent"),
                    parentChannelType = "channel",
                    latestReplyChannelType = "thread",
                    latestReplyMessageType = MessageType.Chat,
                )
            )
        )
        runCurrent()
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
    }

    @Test
    fun frontierHoldDoesNotBlockLiveUnlistedThreadInsert() = runTest {
        val row = noReplyThreadRow(latestActivitySeq = "10", doneFrontierSeq = "10", latestActivityAt = "2026-07-30T00:00:00.000Z")
        val sibling =
            storageRow(channelId = "ch-other", unread = 0, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
                .copy(lastMessageAt = "2026-07-30T00:00:00.000Z")
        val inbox = MutableInboxRepository(snapshot(listOf(row, sibling)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                authStore = InMemoryRaftAuthSessionStore(sampleSession()),
                nowMillis = { testScheduler.currentTime },
                realtimeBackgroundRefreshIntervalMillis = 60_000L,
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                activityDoneTraceSink = { sid, event -> traces += sid to event },
                knownThreadContext = { _, threadId, _, _ ->
                    if (threadId == "thread-694") {
                        ActivityUnlistedThreadContext(
                            follow = ActivityKnownThreadFollow.Followed,
                            followed =
                                ActivityKnownFollowedThread(
                                    threadChannelId = "thread-694",
                                    parentMessageId = "parent-694",
                                    parentChannelId = "ch-parent",
                                    parentChannelName = "general",
                                    parentChannelType = "channel",
                                    parentMessagePreview = "hi",
                                    parentMessageSenderId = "user-2",
                                    parentMessageSenderKind = MemberKind.Human,
                                    parentInHistory = true,
                                    latestActivitySeq = "10",
                                    replyCount = 0,
                                    unreadCount = 0,
                                ),
                            parentChannel = ActivityKnownParentChannel(id = "ch-parent", name = "general", type = "channel"),
                        )
                    } else {
                        ActivityUnlistedThreadContext()
                    }
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(listOf(sibling))
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        assertEquals(listOf(sibling.key), store.state.value.items.map { it.key })

        // Frontier hold is kept apart from hasLocalRowHoldLocked, so a live reply inserts immediately.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ThreadUpdated(
                    parentMessageId = MessageId("parent-694"),
                    threadChannelId = ChannelId("thread-694"),
                    replyCount = 1,
                    lastReplyAt = "2026-07-30T00:00:05.000Z",
                    participantIds = listOf(MemberId("user-1"), MemberId("user-2")),
                    latestReply =
                        ReplyPreview(
                            messageId = "reply-1",
                            seq = 11L,
                            content = "first reply",
                            senderId = "user-2",
                            senderType = "user",
                            senderName = "alice",
                            createdAt = "2026-07-30T00:00:05.000Z",
                        ),
                    parentChannelId = ChannelId("ch-parent"),
                    parentChannelType = "channel",
                    latestReplyChannelType = "thread",
                    latestReplyMessageType = MessageType.Chat,
                )
            )
        )
        runCurrent()
        assertEquals(listOf("thread:thread-694", sibling.key), store.state.value.items.map { it.key })
    }

    @Test
    fun failedNoMarkerDoneDropsFrontierHoldAndReportsDoneFailed() = runTest {
        val row = unmarkedFrontierRow(unread = 1, latestActivitySeq = "100")
        val inbox = MutableInboxRepository(snapshot(listOf(row)), failNextDone = true)
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
        assertEquals(
            listOf(ActivityReappearCause.MarkerNull, ActivityReappearCause.DoneFailed),
            traces.reappeared().map { it.cause },
        )
        assertTrue(traces.reappeared().all { it.held == null && it.hold == null })
    }

    @Test
    fun frontierHoldLapsedBeforeWriteCommitReportsHeldFalse() = runTest {
        val row = unmarkedFrontierRow(unread = 1, latestActivitySeq = "100")
        val gate = CompletableDeferred<Unit>()
        val inbox = MutableInboxRepository(snapshot(listOf(row)), doneGate = gate)
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()

        // Advance past every hold and run a list refresh while write is still in flight so the frontier hold sweeps.
        advanceTimeBy(ActivityLocalMutationHoldMillis + 1_000L)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        gate.complete(Unit)
        runCurrent()
        traces.clear()

        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, event.cause)
        assertEquals(false, event.held)
        assertNull(event.hold)
        assertFalse("hold" in event.toTraceAttrs())
    }

    @Test
    fun remoteUndoDropsFrontierHoldAndReportsAfterCommitOtherDevice() = runTest {
        val row = unmarkedFrontierRow(channelId = "ch-undo", unread = 1, latestActivitySeq = "100")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = serverId,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-undo",
                    done = false,
                    position = null,
                )
            )
        )
        runCurrent()

        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()

        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitOtherDevice, event.cause)
        assertEquals(true, event.held)
        assertEquals(ActivityDoneHoldKind.Frontier, event.hold)
    }

    @Test
    fun markerHeldDoneStaysHiddenPastFrontierHoldCapWithHoldMarker() = runTest {
        val row = storageRow(unread = 1, latestActivitySeq = "10", readStateSeq = "10", doneFrontierSeq = "10")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        // Inside the 90 s marker hold, marker-held Done stays hidden on its own hold.
        advanceTimeBy(ActivityLocalMutationHoldMillis / 2)
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "marker hold runs to its own 90 s cap")

        advanceTimeBy(ActivityLocalMutationHoldMillis)
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
        val event = traces.reappeared().single()
        assertEquals(ActivityReappearCause.AfterCommitSyncReread, event.cause)
        assertEquals(true, event.held)
        assertEquals(ActivityDoneHoldKind.Marker, event.hold)
        assertEquals("marker", event.toTraceAttrs()["hold"]?.jsonPrimitive?.content)
    }

    // #triage:#767: cap matches ActivityLocalMutationHoldMillis (90 s), survives 25 s burst lag,
    // and still releases immediately inside the 90 s cap when a newer latest message arrives.
    @Test
    fun frontierHoldCapMatchesMarkerHoldSurvivesBurstLagAndReleasesEarlyOnNewMessage() = runTest {
        assertEquals(ActivityLocalMutationHoldMillis, ActivityDoneFrontierHoldMillis)
        val row = noReplyThreadRow(latestActivitySeq = "500", doneFrontierSeq = "500", latestActivityMessageId = "parent-767")
        val inbox = MutableInboxRepository(snapshot(listOf(row)))
        val traces = mutableListOf<Pair<String, ActivityDoneTraceEvent>>()
        val store = testStore(inbox, traces)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        inbox.serving = snapshot(emptyList())
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        traces.clear()

        // 25 s after write: same frontier and latest message stays hidden (past the old 10 s cap).
        advanceTimeBy(25_000L)
        inbox.serving = snapshot(listOf(row))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty(), "held through 25 s read-model lag")
        assertTrue(traces.reappeared().isEmpty())

        // 30 s after write: server reports a new latest message id -> hold ends immediately.
        advanceTimeBy(5_000L)
        val updated = noReplyThreadRow(latestActivitySeq = "500", doneFrontierSeq = "500", latestActivityMessageId = "reply-767")
        inbox.serving = snapshot(listOf(updated))
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        assertEquals(listOf(row.key), store.state.value.items.map { it.key })
        val event = traces.reappeared().single()
        assertEquals(true, event.held)
        assertEquals(ActivityDoneHoldKind.Frontier, event.hold)
    }
}
