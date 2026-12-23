package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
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
    )

    private val page = Any()

    /** Read-to-seq waits for [release] when gated; Mark as Unread is recorded in the same list. */
    private class GatedReadReceiptRepository(
        private val gated: Boolean,
        private val base: FakeReadReceiptRepository = FakeReadReceiptRepository(),
    ) : ReadReceiptRepository by base {
        val calls = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        /** Null: the read is acknowledged. */
        var readAnswer: DataResult<ReadReceiptResult>? = null

        override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
            calls += "read:${channelId.value}@$seq"
            if (gated) release.await()
            return readAnswer ?: DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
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
    ): Fixture {
        val readRepo = GatedReadReceiptRepository(gated)
        val coordinator = ReadReceiptCoordinator(scope = backgroundScope, repository = readRepo)
        val registry = ConversationReadOnSight()
        reading?.let { registry.show(page, it) }
        val foreground = MutableStateFlow(true)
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
                conversationsReadOnSight = registry::readingChannels,
                subscribeReadOnSightLeft = registry::addLeftListener,
                appForeground = foreground,
            )
        store.updateRuntimeIntegrations(readReceiptCoordinator = coordinator)
        // As the app does: the coordinator's final failures reach the list.
        backgroundScope.launch {
            coordinator.failures.collect { store.dispatch(SharedActivityIntent.ApplyReadReceiptFailure(it.request)) }
        }
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, readRepo, coordinator, registry, foreground, inbox)
    }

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
}
