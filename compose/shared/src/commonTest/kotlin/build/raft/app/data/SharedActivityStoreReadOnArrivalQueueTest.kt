package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #proj-mobile:#722 (parity web slock#19544, Tenny #raft-architecture:#67): a live message Activity reads
 * on arrival (its stream is read on sight by a page at the live tail) has its read queued in the process
 * read coordinator at once, up to its seq, whether or not the page ever renders it and sends its own
 * visible read. A page left, scrolled up or cleared inside its coalesce window used to drop that read
 * while Activity kept the message read, so the server, other devices and a reinstall kept it unread.
 *
 * #proj-mobile:#723 (same rule as web, Scout 62c9247a / Tenny 0c533cc3): the read waits for 500 ms with no
 * newer arrival on the stream, at most 2 s from the burst's first, then ONE read goes to the highest seq. It
 * goes at once when the app goes to the background or the stream leaves the read-on-sight registry; a Mark
 * as Unread meanwhile drops it. The row shows the message read from its arrival, and if the read finally
 * fails the row is read again and shows it unread.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreReadOnArrivalQueueTest {
    private val owner = ReadReceiptOwner(environmentId = "test-env", accountId = "user-1", serverId = "server-1")
    private val channel = ChannelId("channel-1")

    private class Fixture(
        val store: SharedActivityStore,
        val readRepo: GatedReadReceiptRepository,
        val coordinator: ReadReceiptCoordinator,
        val registry: ConversationReadOnSight,
        val foreground: MutableStateFlow<Boolean>,
        val inbox: FakeInboxRepository,
        val checks: MutableList<ActivityInPlaceCheck> = mutableListOf(),
    )

    private val page = Any()

    /** Read-to-seq waits for [release] when gated; Mark as Unread is recorded in the same list. */
    private class GatedReadReceiptRepository(
        private var gated: Boolean,
        private val base: FakeReadReceiptRepository = FakeReadReceiptRepository(),
    ) : ReadReceiptRepository by base {
        val calls = mutableListOf<String>()
        var release = CompletableDeferred<Unit>()
        /** Null: the read is acknowledged. */
        var readAnswer: DataResult<ReadReceiptResult>? = null

        fun gateNext() {
            gated = true
            release = CompletableDeferred()
        }

        fun ungate() {
            gated = false
            if (!release.isCompleted) release.complete(Unit)
        }

        override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
            calls += "read:${channelId.value}@$seq"
            if (gated) release.await()
            return readAnswer ?: DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
        }

        override suspend fun markChannelReadAll(channelId: ChannelId): DataResult<ReadReceiptResult> {
            calls += "read:${channelId.value}@all"
            if (gated) release.await()
            return readAnswer ?: DataResult.Content(ReadReceiptResult(channelId = channelId))
        }

        override suspend fun markChannelUnread(channelId: ChannelId): DataResult<ReadReceiptResult> {
            calls += "unread:${channelId.value}"
            return base.markChannelUnread(channelId)
        }

        override suspend fun markChannelUnread(serverId: ServerId, channelId: ChannelId): DataResult<ReadReceiptResult> =
            markChannelUnread(channelId)
    }

    private fun TestScope.fixture(
        gated: Boolean = false,
        reading: String? = "channel-1",
        rowPosition: Boolean = true,
        /** The list's later answers (a refresh), after the first. */
        laterRows: List<InboxItem> = emptyList(),
        conversationsReadOnSightOverride: (() -> Set<String>?)? = null,
        readOnSightThrough: (String) -> Long? = { null },
        syncInboxRows: Boolean = false,
        withPendingStore: Boolean = false,
    ): Fixture {
        val readRepo = GatedReadReceiptRepository(gated)
        val pendingStore = if (withPendingStore) ReadReceiptPendingStore(InMemoryRaftKeyValueStore()) else null
        val coordinator =
            ReadReceiptCoordinator(
                scope = backgroundScope,
                repository = readRepo,
                pendingStore = pendingStore,
            )
        val registry = ConversationReadOnSight()
        reading?.let { registry.show(page, it) }
        val foreground = MutableStateFlow(true)
        val checks = mutableListOf<ActivityInPlaceCheck>()
        val row = activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val inbox = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(row))) + laterRows.map { snapshot(listOf(it)) })
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(environmentId = "test-env", accountId = accountId, serverId = serverId)
                },
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { rowPosition },
                inboxRowPositionEnabled = { rowPosition },
                syncInboxRowsEnabled = { syncInboxRows },
                inPlaceCheckSink = { _, check -> checks += check },
                conversationsReadOnSight = conversationsReadOnSightOverride ?: registry::readingChannels,
                subscribeReadOnSightLeft = registry::addLeftListener,
                readOnSightThrough = readOnSightThrough,
                appForeground = foreground,
            )
        store.updateRuntimeIntegrations(readReceiptCoordinator = coordinator)
        // As the app does: the coordinator's final failures reach the list.
        backgroundScope.launch {
            coordinator.failures.collect { store.dispatch(SharedActivityIntent.ApplyReadReceiptFailure(it.request)) }
        }
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, readRepo, coordinator, registry, foreground, inbox, checks)
    }

    private fun syncChanges(vararg changes: String): List<RaftSyncInboxRowChange> =
        parseSyncChangesPage(syncChangesBody("c1.1.1", changes = changes.toList()))!!
            .changes
            .filterIsInstance<RaftSyncInboxRowChange>()

    /** Moves virtual time by [millis] and runs what is due then. */
    private fun TestScope.wait(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private val Fixture.unread: Int get() = store.state.value.items.first().unreadCount

    private fun live(id: String, seq: Long, authorId: String = "user-2", channelId: String = "channel-1") =
        SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message(id, channelId = channelId, authorId = authorId, seq = seq)))

    @Test
    fun oneMessageReadOnArrivalIsReadAtItsSeqAfterAQuietGapWithoutThePage() = runTest {
        val f = fixture()

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        wait(ActivityReadOnArrivalQuietMillis - 1)
        assertEquals(emptyList(), f.readRepo.calls, "nothing before the quiet gap")
        assertEquals(0, f.unread, "Activity shows it read from its arrival")

        wait(1)
        // No page read at all: the coordinator sent the read through 11 by itself.
        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
        assertEquals(0, f.unread)
    }

    @Test
    fun aBurstSendsOneReadAtTheMaxWaitAndOneForItsTail() = runTest {
        val f = fixture()

        // 8 replies over 2.2 s, never 500 ms apart: the first seven go at 2 s (the max wait from the first) as one
        // read to the highest of them; the eighth, after it, starts a new wait and goes 500 ms later.
        val at = listOf(0L, 314L, 628L, 942L, 1256L, 1570L, 1884L, 2200L)
        var now = 0L
        at.forEachIndexed { index, t ->
            wait(t - now)
            now = t
            f.store.dispatch(live("m-${11 + index}", seq = 11L + index))
            runCurrent()
            if (t == 1884L) {
                wait(ActivityReadOnArrivalMaxWaitMillis - t)
                now = ActivityReadOnArrivalMaxWaitMillis
                assertEquals(listOf("read:channel-1@17"), f.readRepo.calls, "one read at the max wait, to the highest seq")
            }
        }
        wait(ActivityReadOnArrivalQuietMillis)

        assertEquals(listOf("read:channel-1@17", "read:channel-1@18"), f.readRepo.calls)
        assertEquals(0, f.unread)

        // The page renders the messages later and sends its visible read through the same coordinator.
        val pageRead = f.coordinator.awaitReadToSeq(owner, channel, 18L)
        assertTrue(pageRead is DataResult.Content)
        assertEquals(2, f.readRepo.calls.size, "no further POST")
    }

    @Test
    fun theRowStaysReadThroughTheWaitEvenAgainstAnAnswerFromBeforeTheRead() = runTest {
        // The server still counts the message until the read lands: an answer read meanwhile says unread 1.
        val serverCounts = activityItem("channel-1", unreadCount = 1).copy(latestActivitySeq = "11", readStateLatestActivitySeq = "11")
        val f = fixture(laterRows = listOf(serverCounts))

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(emptyMap(), f.coordinator.queuedReadSeqs(owner), "nothing queued yet")
        assertEquals(0, f.unread)

        f.store.dispatch(SharedActivityIntent.Refresh)
        wait(100)
        assertEquals(2, f.inbox.initialLoadCount, "the answer came in the wait")
        assertEquals(0, f.unread, "still read: the read on arrival covers it")
        assertEquals(emptyList(), f.readRepo.calls)

        wait(ActivityReadOnArrivalQuietMillis)
        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
        assertEquals(0, f.unread)
    }

    @Test
    fun theReadIsSavedBeforeItsPostSoItOutlivesThePage() = runTest {
        val f = fixture(gated = true)

        f.store.dispatch(live("m-11", seq = 11L))
        wait(ActivityReadOnArrivalQuietMillis)

        assertEquals(mapOf(channel to 11L), f.coordinator.queuedReadSeqs(owner), "queued at the message's seq")
        f.readRepo.release.complete(Unit)
        runCurrent()
        assertEquals(emptyMap(), f.coordinator.queuedReadSeqs(owner))
        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
    }

    @Test
    fun goingToTheBackgroundSendsTheHeldReadAtOnce() = runTest {
        val f = fixture()
        f.store.dispatch(live("m-11", seq = 11L))
        f.store.dispatch(live("m-12", seq = 12L))
        wait(100)

        f.foreground.value = false
        runCurrent()

        assertEquals(listOf("read:channel-1@12"), f.readRepo.calls)
        wait(ActivityReadOnArrivalMaxWaitMillis)
        assertEquals(listOf("read:channel-1@12"), f.readRepo.calls, "nothing more when its timers would have ended")
    }

    @Test
    fun theStreamLeavingTheRegistrySendsTheHeldReadAtOnce() = runTest {
        // The page is left, hidden, scrolled off its tail or disposed.
        val f = fixture()
        f.store.dispatch(live("m-11", seq = 11L))
        wait(100)

        f.registry.hide(page)
        runCurrent()

        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls, "sent at the hide, not at the timers")
        wait(ActivityReadOnArrivalMaxWaitMillis)
        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
    }

    @Test
    fun thePagesVisibleReadPassIsNoLeave() = runTest {
        // ThreadVisibleRead.markVisibleRead takes its stream out and shows it again in one call.
        val f = fixture()
        f.store.dispatch(live("m-11", seq = 11L))
        wait(100)

        f.registry.hide(page)
        f.registry.show(page, "channel-1")
        runCurrent()
        f.store.dispatch(live("m-12", seq = 12L))
        wait(ActivityReadOnArrivalQuietMillis - 1)
        assertEquals(emptyList(), f.readRepo.calls, "still waiting for the quiet gap")

        wait(1)
        assertEquals(listOf("read:channel-1@12"), f.readRepo.calls)
    }

    @Test
    fun clearingTheStoreSendsTheHeldReadForItsReader() = runTest {
        val f = fixture()
        f.store.dispatch(live("m-11", seq = 11L))
        wait(100)

        f.store.clear()
        runCurrent()

        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
    }

    @Test
    fun markAsUnreadInsideTheWaitDropsTheHeldRead() = runTest {
        val f = fixture()
        f.store.dispatch(live("m-11", seq = 11L))
        wait(100)

        // Marked unread (from its Activity row, or a menu) while the page still reads it on sight.
        val unread = backgroundScope.launch { f.coordinator.markUnread(owner, channel) }
        runCurrent()
        unread.join()
        wait(ActivityReadOnArrivalMaxWaitMillis)

        // No read undoes the mark.
        assertEquals(listOf("unread:channel-1"), f.readRepo.calls)
    }

    @Test
    fun aReadOnArrivalTheServerRefusesShowsTheMessageUnreadAgain() = runTest {
        // The server never took the read (a final refusal: the coordinator gives up): the next answer, which
        // counts the message, is shown.
        val serverCounts = activityItem("channel-1", unreadCount = 1).copy(latestActivitySeq = "11", readStateLatestActivitySeq = "11")
        val f = fixture(laterRows = listOf(serverCounts))
        f.readRepo.readAnswer = DataResult.Error(ScreenError(code = "http_403", retryable = false))

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(0, f.unread)
        wait(ActivityReadOnArrivalQuietMillis)
        runCurrent()

        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
        assertEquals(2, f.inbox.initialLoadCount, "the list is read again")
        assertEquals(1, f.unread, "unread, as the server counts it")
    }

    @Test
    fun aThreadReplyReadOnArrivalIsReadOnItsThreadChannel() = runTest {
        val f = fixture(reading = "thread-ch-1")

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ThreadUpdated(
                    parentMessageId = MessageId("parent-1"),
                    threadChannelId = ChannelId("thread-ch-1"),
                    replyCount = 3,
                    lastReplyAt = "2026-12-20T10:00:00Z",
                    participantIds = emptyList(),
                    latestReply =
                        ReplyPreview(
                            messageId = "reply-7",
                            seq = 7L,
                            content = "on it",
                            senderId = "user-2",
                            senderType = "user",
                            senderName = "User Two",
                            createdAt = "2026-12-20T10:00:00Z",
                        ),
                )
            )
        )
        wait(ActivityReadOnArrivalQuietMillis)

        assertEquals(listOf("read:thread-ch-1@7"), f.readRepo.calls)
    }

    @Test
    fun aMessageNotReadOnSightSendsNoRead() = runTest {
        // Scrolled up, covered, in the background, held unread or left: the page takes the stream out of
        // the registry, and the message counts as the server counts it.
        val f = fixture(reading = null)

        f.store.dispatch(live("m-11", seq = 11L))
        wait(ActivityReadOnArrivalMaxWaitMillis)

        assertEquals(emptyList(), f.readRepo.calls)
        assertEquals(1, f.unread)
    }

    @Test
    fun anotherConversationReadOnSightSendsNothingHere() = runTest {
        val f = fixture(reading = "channel-9")

        f.store.dispatch(live("m-11", seq = 11L))
        wait(ActivityReadOnArrivalMaxWaitMillis)

        assertEquals(emptyList(), f.readRepo.calls)
    }

    @Test
    fun theReadersOwnMessageSendsNoRead() = runTest {
        // The server reads through the reader's own send.
        val f = fixture()

        f.store.dispatch(live("m-11", seq = 11L, authorId = "user-1"))
        wait(ActivityReadOnArrivalMaxWaitMillis)

        assertEquals(emptyList(), f.readRepo.calls)
    }

    @Test
    fun theReadIsSentWhateverTheListFlags() = runTest {
        // The read follows the read-on-sight decision, not the in-place row path.
        val f = fixture(rowPosition = false)

        f.store.dispatch(live("m-11", seq = 11L))
        wait(ActivityReadOnArrivalQuietMillis)

        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
    }

    @Test
    fun readOnSightAppearingMidEventCannotMarkLocalReadWithoutEnqueuingSend() = runTest {
        // #raft-architecture:#67 (Tenny 033d9f4b): simulates readOnSight.show() landing between
        // enqueueReadOnArrival and applyLiveByPositionLocked. Without a single readOnSight snapshot,
        // the first read sees emptySet() (skips enqueuing) while the second sees setOf("channel-1")
        // (marks the local row read with unread=0), silently dropping the read receipt.
        var readCalls = 0
        val f =
            fixture(
                reading = null,
                conversationsReadOnSightOverride = {
                    if (readCalls++ == 0) emptySet() else setOf("channel-1")
                },
            )

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                event = MessageNew(message("m-11", channelId = "channel-1", authorId = "user-2", seq = 11L)),
                activeConversationId = "channel-1",
            )
        )
        wait(ActivityReadOnArrivalMaxWaitMillis + 1_000L)

        assertEquals(emptyList(), f.readRepo.calls, "no receipt enqueued when arrival snapshot was not reading on sight")
        assertEquals(1, f.unread, "must not mark local row read without enqueuing a read receipt")
    }

    @Test
    fun readOnSightAppearingMidHiddenSummaryEventCannotMarkLocalReadWithoutEnqueuingSend() = runTest {
        var readCalls = 0
        val f =
            fixture(
                reading = null,
                conversationsReadOnSightOverride = {
                    if (readCalls++ == 0) emptySet() else setOf("channel-1")
                },
            )
        f.store.dispatch(SharedActivityIntent.SurfaceActive(false))
        runCurrent()

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(
                event = MessageNew(message("m-11", channelId = "channel-1", authorId = "user-2", seq = 11L)),
                activeConversationId = "channel-1",
                primarySurfaceVisible = true,
            )
        )
        wait(ActivityReadOnArrivalMaxWaitMillis + 1_000L)

        assertEquals(emptyList(), f.readRepo.calls, "hidden summary path must not enqueue when initial snapshot was empty")
        assertEquals(1, f.unread, "hidden summary path must not mark local row read without enqueuing")
    }

    @Test
    fun readOnSightDisappearingMidEventStillEnqueuesAndMarksReadConsistently() = runTest {
        var readCalls = 0
        val f =
            fixture(
                reading = null,
                conversationsReadOnSightOverride = {
                    if (readCalls++ == 0) setOf("channel-1") else emptySet()
                },
            )

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                event = MessageNew(message("m-11", channelId = "channel-1", authorId = "user-2", seq = 11L)),
                activeConversationId = "channel-1",
            )
        )
        wait(ActivityReadOnArrivalQuietMillis + 100L)

        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls, "single snapshot saw reading -> must enqueue and send")
        assertEquals(0, f.unread, "single snapshot saw reading -> local row stays read")
    }

    @Test
    fun sentReadSeqIncludesPersistedOutboxAndTagsPendingReplayDuringBackoff() = runTest {
        // #raft-architecture:#67 (Tenny 033d9f4b): when POST fails with a retryable error and enters
        // 5s/15s/45s replay backoff, channels[key] is empty while pendingStore retains seq 11.
        // sentReadSeqLocked must still surface sent_read_seq=11 and append ;pending_replay=1.
        val f = fixture(gated = true, syncInboxRows = true, withPendingStore = true)
        f.readRepo.readAnswer = DataResult.Error(ScreenError(code = "http_503", retryable = true))

        f.store.dispatch(live("m-11", seq = 11L))
        wait(ActivityReadOnArrivalQuietMillis)

        // While initial attempt (replay = false) is actively in flight, it is NOT a backoff replay.
        assertEquals(mapOf(channel to 11L), f.coordinator.queuedReadSeqs(owner))
        assertEquals(emptyMap(), f.coordinator.pendingReplayReadSeqs(owner), "initial in-flight POST is not pending_replay")

        // Release initial attempt -> fails with retryable 503 -> enters 5s backoff in pendingStore.
        f.readRepo.release.complete(Unit)
        runCurrent()
        assertEquals(emptyMap(), f.coordinator.queuedReadSeqs(owner), "in-memory queue cleared after failure")
        assertEquals(mapOf(channel to 11L), f.coordinator.pendingReadSeqs(owner), "outbox retains seq 11")
        assertEquals(mapOf(channel to 11L), f.coordinator.pendingReplayReadSeqs(owner), "backoff read flagged as pending replay")

        // sync_inbox_rows arrives before the 5s replay fires: must report sent_read_seq=11 + pending_replay=1.
        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(1, "channel-1", syncInboxChannelRow("channel-1", "11", unread = 1, maxReadSeq = "10"))),
        )
        val conflict = f.checks.single()
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, conflict.outcome)
        assertEquals("unread", conflict.result)
        assertTrue(";sent_read_seq=11;" in conflict.outcomeDetail || conflict.outcomeDetail.endsWith(";sent_read_seq=11"), conflict.outcomeDetail)
        assertTrue(";served_read_seq=10" in conflict.outcomeDetail, conflict.outcomeDetail)
        assertTrue(";pending_replay=1" in conflict.outcomeDetail, conflict.outcomeDetail)

        // Replay succeeds after 5s backoff -> outbox cleared, acknowledgedSeqs raised, no longer pending_replay.
        f.readRepo.readAnswer = null
        wait(readReceiptReplayRetryDelayMillis(1) + 500L)
        assertEquals(emptyMap(), f.coordinator.pendingReadSeqs(owner))
        assertEquals(emptyMap(), f.coordinator.pendingReplayReadSeqs(owner))
        assertEquals(mapOf(channel to 11L), f.coordinator.acknowledgedReadSeqs(owner))
    }

    @Test
    fun pendingReplayStaysTrueDuringActiveReplayPostAndClearsOnMarkUnreadOrFreshReadAll() = runTest {
        val f = fixture(gated = true, syncInboxRows = true, withPendingStore = true)

        // 1. Initial in-flight ReadReceiptTarget.All(knownSeq=11) is NOT a backoff replay.
        f.coordinator.markReadAll(owner, channel, knownSeq = 11L)
        runCurrent()
        assertEquals(
            ReadReceiptSentSeqSnapshot(seq = 11L, pendingReplay = false),
            f.coordinator.sentReadSeqSnapshot(owner, channel),
            "initial in-flight markReadAll must not set pendingReplay",
        )
        f.readRepo.ungate()
        runCurrent()
        assertEquals(
            ReadReceiptSentSeqSnapshot(seq = null, pendingReplay = false),
            f.coordinator.sentReadSeqSnapshot(owner, channel),
            "completed markReadAll clears outbox cleanly without false pendingReplay",
        )

        // 2. Retryable failure -> gated replay POST stays flagged pendingReplay=true while actively in flight.
        f.readRepo.readAnswer = DataResult.Error(ScreenError(code = "http_503", retryable = true))
        f.store.dispatch(live("m-12", seq = 12L))
        wait(ActivityReadOnArrivalQuietMillis)
        assertEquals(
            ReadReceiptSentSeqSnapshot(seq = 12L, pendingReplay = true),
            f.coordinator.sentReadSeqSnapshot(owner, channel),
        )
        f.readRepo.gateNext()
        wait(readReceiptReplayRetryDelayMillis(1))
        assertEquals(mapOf(channel to 12L), f.coordinator.queuedReadSeqs(owner), "replay POST is actively in flight")
        assertEquals(
            ReadReceiptSentSeqSnapshot(seq = 12L, pendingReplay = true),
            f.coordinator.sentReadSeqSnapshot(owner, channel),
            "active replay=true POST must stay marked pendingReplay=true",
        )

        // 3. Mark as Unread clears outbox and pendingReplay.
        f.readRepo.ungate()
        runCurrent()
        val markJob = backgroundScope.launch { f.coordinator.markUnread(owner, channel) }
        runCurrent()
        markJob.join()
        assertEquals(
            ReadReceiptSentSeqSnapshot(seq = null, pendingReplay = false),
            f.coordinator.sentReadSeqSnapshot(owner, channel),
        )
        assertEquals(emptyMap(), f.coordinator.pendingReplayReadSeqs(owner))
    }

    @Test
    fun dropUnfilledReadOnArrivalRetractsLocalReadImmediatelyAndTagsMissedMessages() = runTest {
        // #raft-architecture:#67 (Tenny condition 3): unfilled hole drop must immediately retract the
        // suppressed local unread/mention (even on background where no load(refresh=true) runs) and
        // tag the drift check with ;arrival_read_dropped=missed_messages at sampleRate=1.
        val f =
            fixture(
                syncInboxRows = true,
                readOnSightThrough = { 10L },
            )
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("m-14", channelId = "channel-1", authorId = "user-2", seq = 14L).copy(
                        mentions = listOf(MessageMention(type = "user", id = "user-1")),
                    )
                )
            )
        )
        runCurrent()
        assertEquals(0, f.unread, "suppressed while read on arrival is held")
        assertFalse(f.store.state.value.items.first().hasMention)

        // Background triggers flushAllReadsOnArrival("background") -> dropUnfilledReadOnArrival without list reload.
        f.foreground.value = false
        runCurrent()
        assertEquals(emptyList(), f.readRepo.calls, "unfilled read is never sent past the hole")
        assertEquals(1, f.unread, "suppressed unread retracted immediately")
        assertTrue(f.store.state.value.items.first().hasMention, "suppressed mention retracted immediately")

        // Server sync row arrives with 4 unreads (m11-m14) -> check carries ;arrival_read_dropped=missed_messages.
        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(2, "channel-1", syncInboxChannelRow("channel-1", "14", unread = 4, hasMention = true, maxReadSeq = "10"))),
        )
        val check = f.checks.single()
        assertEquals(1, check.sampleRate)
        assertTrue(";arrival_read_dropped=missed_messages" in check.outcomeDetail, check.outcomeDetail)
        assertEquals(4, f.unread, "adopts server unread count cleanly after read withdrawal")
    }

    @Test
    fun dropUnfilledReadOnArrivalMatchIsStillEmittedWithTagAndSampleRateOne() = runTest {
        // Even when the retracted local unread (1) matches the server (1), the check is not sampled out
        // and carries ;arrival_read_dropped=missed_messages so observability counts every drop.
        val f =
            fixture(
                syncInboxRows = true,
                readOnSightThrough = { 10L },
            )
        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        assertEquals(0, f.unread)

        f.foreground.value = false
        runCurrent()
        assertEquals(1, f.unread)

        // Send 1 sync row whose unread=1 matches retracted local unread=1.
        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(1, "channel-1", syncInboxChannelRow("channel-1", "11", unread = 1, maxReadSeq = "10"))),
        )
        val check = f.checks.single()
        assertEquals("match", check.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, check.outcome)
        assertEquals(1, check.sampleRate)
        assertTrue(";arrival_read_dropped=missed_messages" in check.outcomeDetail, check.outcomeDetail)
    }

    @Test
    fun markedUnreadInsideCoalesceWindowRetractsLocalReadAndTagsMarkedUnread() = runTest {
        val f = fixture(syncInboxRows = true)

        f.store.dispatch(live("m-11", seq = 11L))
        wait(100)
        assertEquals(0, f.unread)

        // Mark as Unread from outside SharedActivityStore (e.g. Thread screen) inside the coalesce window.
        val unread = backgroundScope.launch { f.coordinator.markUnread(owner, channel) }
        runCurrent()
        unread.join()
        wait(ActivityReadOnArrivalMaxWaitMillis)

        assertEquals(listOf("unread:channel-1"), f.readRepo.calls, "dropped arrival read must not undo Mark as Unread")
        assertEquals(1, f.unread, "suppressed local unread retracted on marked_unread drop")

        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(3, "channel-1", syncInboxChannelRow("channel-1", "11", unread = 1, maxReadSeq = "10"))),
        )
        val check = f.checks.single()
        assertEquals(1, check.sampleRate)
        assertTrue(";arrival_read_dropped=marked_unread" in check.outcomeDetail, check.outcomeDetail)
    }

    @Test
    fun dropUnfilledReadOnArrivalDoesNotResurrectUnreadWhenAlreadyReadElsewhere() = runTest {
        val f = fixture(readOnSightThrough = { 10L })

        f.store.dispatch(live("m-14", seq = 14L))
        runCurrent()
        assertEquals(0, f.unread)

        // Another explicit read covers seq 14 before the unfilled drop fires.
        val acked = f.coordinator.awaitReadToSeq(owner, channel, 14L)
        assertTrue(acked is DataResult.Content)

        f.foreground.value = false
        runCurrent()
        assertEquals(0, f.unread, "must not bump unread back to 1 when seq 14 is already acknowledged")
    }

    @Test
    fun markedUnreadDropDoesNotResurrectUnreadWhenReplacedByNewerArrivalReadOrExplicitAck() = runTest {
        // Reproduces P1-2: when held1 (seq 11) is replaced after Mark as Unread by a newer arrival read (seq 12),
        // dropping held1 must NOT resurrect unread, wipe rowPositions, or mis-tag m-12's drift expectation.
        val f = fixture(syncInboxRows = true)

        f.store.dispatch(live("m-11", seq = 11L))
        wait(100)
        val unread = backgroundScope.launch { f.coordinator.markUnread(owner, channel) }
        runCurrent()
        unread.join()

        // New message m-12 arrives while still reading on sight -> replaces held1 (dropped as replaced/marked_unread).
        f.store.dispatch(live("m-12", seq = 12L))
        runCurrent()
        assertEquals(0, f.unread, "active newer arrival read at seq 12 must not be resurrected by dropped seq 11")

        // Confirming sync row at seq 12, unread=0 must NOT carry stale ;arrival_read_dropped=marked_unread.
        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(1, "channel-1", syncInboxChannelRow("channel-1", "12", unread = 0, maxReadSeq = "12"))),
        )
        assertTrue(
            f.checks.none { ";arrival_read_dropped=" in it.outcomeDetail },
            "replaced drop covered by active arrival read must not mis-tag newer expectation: ${f.checks}",
        )

        // Wait for m-12 read to land, then test explicit read ack before old marked_unread timer fires.
        wait(ActivityReadOnArrivalQuietMillis)
        f.store.dispatch(live("m-13", seq = 13L))
        wait(100)
        val unread2 = backgroundScope.launch { f.coordinator.markUnread(owner, channel) }
        runCurrent()
        unread2.join()
        assertTrue(f.coordinator.awaitReadToSeq(owner, channel, 13L) is DataResult.Content)
        wait(ActivityReadOnArrivalMaxWaitMillis)
        assertEquals(0, f.unread, "must not resurrect unread when seq 13 was explicitly read after Mark as Unread")
    }

    @Test
    fun dropUnfilledPreservesLiveMoveStateAndDoesNotDoubleCountDuplicatesOrNewerAnswers() = runTest {
        // Reproduces P1-3:
        // 1) Duplicate live delivery (after == before) must not double-count suppressedUnreadCount.
        // 2) Restoring suppressed applied entries preserves position so a lagging server answer merges cleanly (3 + 1 = 4).
        val f = fixture(syncInboxRows = true, readOnSightThrough = { 10L })

        f.store.dispatch(live("m-14", seq = 14L))
        // Duplicate delivery of m-14 (already applied -> after == before).
        f.store.dispatch(live("m-14", seq = 14L))
        runCurrent()
        assertEquals(0, f.unread)

        f.foreground.value = false
        runCurrent()
        assertEquals(1, f.unread, "duplicate delivery must not double-count retracted unread")
        assertEquals("10", f.store.rowPositionStateForTest("channel-1")?.position, "server position preserved instead of forgotten")
        assertEquals("14", f.store.rowPositionStateForTest("channel-1")?.liveMovedSeq, "#66 liveMovedSeq preserved across drop")

        // Lagging server sync row at seq 13 (unread=3) merges with restored applied m-14 (counts=true) -> unread=4.
        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(1, "channel-1", syncInboxChannelRow("channel-1", "13", unread = 3, maxReadSeq = "10"))),
        )
        assertEquals(4, f.unread, "lagging answer at seq 13 + restored applied m-14 = 4")

        // 3) If a server answer strictly past held.seq already landed before drop, drop must not add on top of it.
        f.foreground.value = true
        runCurrent()
        f.store.dispatch(live("m-15", seq = 15L))
        runCurrent()
        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(2, "channel-1", syncInboxChannelRow("channel-1", "16", unread = 6, maxReadSeq = "10"))),
        )
        assertEquals(6, f.unread)
        f.foreground.value = false
        runCurrent()
        assertEquals(6, f.unread, "server answer past held.seq=15 already counted m-15; drop must not double-count to 7")
    }

    @Test
    fun absentLiveMessageDoesNotReSuppressAfterItsHeldArrivalReadWasDropped() = runTest {
        // Reproduces P1-4: unlisted channel receives m-14 while reading on sight over a hole -> held read drops ->
        // sync_inbox_rows later lists the channel at seq 10 and replays absentLive m-14 -> must count as unread=1!
        val f = fixture(reading = "channel-unlisted", syncInboxRows = true, readOnSightThrough = { 10L })

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                event = MessageNew(message("m-14", channelId = "channel-unlisted", authorId = "user-2", seq = 14L)),
                activeConversationId = "channel-unlisted",
            )
        )
        runCurrent()

        // Drop the unfilled arrival read while channel-unlisted is still absent from snapshot.items.
        f.foreground.value = false
        runCurrent()
        assertEquals(emptyList(), f.readRepo.calls)

        // Now sync_inbox_rows inserts channel-unlisted at seq 10 (unread=0) and replays absentLive m-14.
        f.store.applySyncInboxRows(
            "server-1",
            syncChanges(syncInboxRowUpsert(1, "channel-unlisted", syncInboxChannelRow("channel-unlisted", "10", unread = 0, maxReadSeq = "10"))),
        )
        val listed = f.store.state.value.items.first { it.key == "channel:channel-unlisted" }
        assertEquals("14", listed.latestActivitySeq)
        assertEquals(1, listed.unreadCount, "replayed absentLive message must count unread after its arrival read was dropped")
    }
}
