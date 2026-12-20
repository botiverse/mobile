package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreReadOnArrivalQueueTest {
    private val owner = ReadReceiptOwner(environmentId = "test-env", accountId = "user-1", serverId = "server-1")
    private val channel = ChannelId("channel-1")

    private class Fixture(
        val store: SharedActivityStore,
        val readRepo: GatedReadReceiptRepository,
        val coordinator: ReadReceiptCoordinator,
        val reading: MutableSet<String>,
    )

    /** Read-to-seq waits for [release] when gated; Mark as Unread is recorded in the same list. */
    private class GatedReadReceiptRepository(
        private val gated: Boolean,
        private val base: FakeReadReceiptRepository = FakeReadReceiptRepository(),
    ) : ReadReceiptRepository by base {
        val calls = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()

        override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
            calls += "read:${channelId.value}@$seq"
            if (gated) release.await()
            return DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
        }

        override suspend fun markChannelUnread(channelId: ChannelId): DataResult<ReadReceiptResult> {
            calls += "unread:${channelId.value}"
            return base.markChannelUnread(channelId)
        }
    }

    private fun TestScope.fixture(
        gated: Boolean = false,
        reading: MutableSet<String> = mutableSetOf("channel-1"),
        rowPosition: Boolean = true,
    ): Fixture {
        val readRepo = GatedReadReceiptRepository(gated)
        val coordinator = ReadReceiptCoordinator(scope = backgroundScope, repository = readRepo)
        val row = activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(row)))),
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(environmentId = "test-env", accountId = accountId, serverId = serverId)
                },
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { rowPosition },
                inboxRowPositionEnabled = { rowPosition },
                conversationsReadOnSight = { reading.toSet() },
            )
        store.updateRuntimeIntegrations(readReceiptCoordinator = coordinator)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, readRepo, coordinator, reading)
    }

    private fun live(id: String, seq: Long, authorId: String = "user-2", channelId: String = "channel-1") =
        SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message(id, channelId = channelId, authorId = authorId, seq = seq)))

    @Test
    fun aMessageReadOnArrivalIsQueuedAtItsSeqWithoutThePage() = runTest {
        val f = fixture()

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()

        // No page read at all: the coordinator sent the read through 11 by itself.
        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
        assertEquals(0, f.store.state.value.items.first().unreadCount, "Activity shows it read")
    }

    @Test
    fun theReadIsSavedBeforeItsPostSoItOutlivesThePage() = runTest {
        val f = fixture(gated = true)

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()

        assertEquals(mapOf(channel to 11L), f.coordinator.queuedReadSeqs(owner), "queued at the message's seq")
        f.readRepo.release.complete(Unit)
        runCurrent()
        assertEquals(emptyMap(), f.coordinator.queuedReadSeqs(owner))
        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
    }

    @Test
    fun aBurstIsCoalescedAndThePagesOwnReadSendsNothingMore() = runTest {
        val f = fixture(gated = true)

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()
        f.store.dispatch(live("m-12", seq = 12L))
        f.store.dispatch(live("m-13", seq = 13L))
        runCurrent()
        assertEquals(mapOf(channel to 13L), f.coordinator.queuedReadSeqs(owner))

        f.readRepo.release.complete(Unit)
        runCurrent()
        assertEquals(listOf("read:channel-1@11", "read:channel-1@13"), f.readRepo.calls, "one in flight, one after it")

        // The page renders the message later and sends its visible read through the same coordinator.
        val pageRead = f.coordinator.awaitReadToSeq(owner, channel, 13L)
        assertTrue(pageRead is DataResult.Content)
        assertEquals(listOf("read:channel-1@11", "read:channel-1@13"), f.readRepo.calls, "no second POST")
    }

    @Test
    fun aThreadReplyReadOnArrivalIsQueuedOnItsThreadChannel() = runTest {
        val f = fixture(reading = mutableSetOf("thread-ch-1"))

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
        runCurrent()

        assertEquals(listOf("read:thread-ch-1@7"), f.readRepo.calls)
    }

    @Test
    fun aMessageNotReadOnSightQueuesNoRead() = runTest {
        // Scrolled up, covered, in the background, held unread or left: the page takes the stream out of
        // the registry, and the message counts as the server counts it.
        val f = fixture(reading = mutableSetOf())

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()

        assertEquals(emptyList(), f.readRepo.calls)
        assertEquals(1, f.store.state.value.items.first().unreadCount)
    }

    @Test
    fun anotherConversationReadOnSightQueuesNothingHere() = runTest {
        val f = fixture(reading = mutableSetOf("channel-9"))

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()

        assertEquals(emptyList(), f.readRepo.calls)
    }

    @Test
    fun theReadersOwnMessageQueuesNoRead() = runTest {
        // The server reads through the reader's own send.
        val f = fixture()

        f.store.dispatch(live("m-11", seq = 11L, authorId = "user-1"))
        runCurrent()

        assertEquals(emptyList(), f.readRepo.calls)
    }

    @Test
    fun theReadIsQueuedWhateverTheListFlags() = runTest {
        // The read follows the read-on-sight decision, not the in-place row path.
        val f = fixture(rowPosition = false)

        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()

        assertEquals(listOf("read:channel-1@11"), f.readRepo.calls)
    }

    @Test
    fun markAsUnreadInsideTheWindowWins() = runTest {
        val f = fixture(gated = true)
        f.store.dispatch(live("m-11", seq = 11L))
        runCurrent()

        // The page holds the conversation unread (out of the registry), then marks it on the server.
        f.reading.clear()
        val unread = backgroundScope.launch { f.coordinator.markUnread(owner, channel) }
        f.store.dispatch(live("m-12", seq = 12L))
        runCurrent()
        f.readRepo.release.complete(Unit)
        runCurrent()
        unread.join()

        // The Unread goes out after the read already on its way, so it is the server's last word; the
        // message after the mark queues nothing.
        assertEquals(listOf("read:channel-1@11", "unread:channel-1"), f.readRepo.calls)
    }
}
