package build.raft.app.data

import build.raft.app.home.activityOpenReadIntent
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * #raft-architecture:#67 (c393eeac): the server keeps a row's @ until the read cursor passes the message
 * carrying it, a message the unread does not count included (a task's `task.assignment_receipt`). The
 * phone sent a read through 26567016, below the receipt at 26567436, and cleared the @ the server kept.
 * Opening a mention-only row reads it; a read clears the @ only when it reaches the row's position;
 * a live @ is read on arrival only when a read is known to pass it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreMentionReadThroughTest {
    private val owner = ReadReceiptOwner(environmentId = "test-env", accountId = "user-1", serverId = "server-1")

    /** A row whose @ is on a message the unread does not count (no count, no first unread). */
    private val mentionOnlyRow =
        activityItem("channel-1").copy(
            hasMention = true,
            firstMentionMessageId = MessageId("receipt-11"),
            latestActivitySeq = "11",
            readStateLatestActivitySeq = "11",
        )

    private fun prediction(revision: Long, target: ReadReceiptTarget) =
        SharedActivityIntent.ApplyReadReceiptPrediction(ReadReceiptPrediction(owner, ChannelId("channel-1"), revision, target))

    private class Fixture(
        val store: SharedActivityStore,
        val readRepo: GatedReadReceiptRepository,
        val coordinator: ReadReceiptCoordinator,
    ) {
        fun row(key: String): InboxItem = store.state.value.items.first { it.key == key }
    }

    /** Read-to-seq waits for [release]; everything else as [FakeReadReceiptRepository]. */
    private class GatedReadReceiptRepository(
        private val base: FakeReadReceiptRepository = FakeReadReceiptRepository(),
    ) : ReadReceiptRepository by base {
        val readAllChannelIds: List<ChannelId> get() = base.readAllChannelIds
        val readToSeqCalls = mutableListOf<Pair<ChannelId, Long>>()
        val release = CompletableDeferred<Unit>()

        override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
            readToSeqCalls += channelId to seq
            release.await()
            return DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
        }
    }

    private fun TestScope.store(rows: List<InboxItem>, coordinated: Boolean = true): Fixture {
        val readRepo = GatedReadReceiptRepository()
        lateinit var store: SharedActivityStore
        val coordinator =
            ReadReceiptCoordinator(
                scope = backgroundScope,
                repository = readRepo,
                onPrediction = { prediction -> store.applyReadReceiptPrediction(prediction) },
            )
        store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(rows))),
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(environmentId = "test-env", accountId = accountId, serverId = serverId)
                },
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                conversationsReadOnSight = { emptySet() },
            )
        if (coordinated) store.updateRuntimeIntegrations(readReceiptCoordinator = coordinator)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, readRepo, coordinator)
    }

    @Test
    fun openingAMentionOnlyRowSendsARead() = runTest {
        // Unread 0 with an @: opening it used to send nothing, so the server kept the @ for good.
        assertIs<SharedActivityIntent.MarkRead>(mentionOnlyRow.activityOpenReadIntent())

        val f = store(listOf(mentionOnlyRow))
        f.store.dispatch(SharedActivityIntent.MarkRead(mentionOnlyRow, fromOpen = true))
        runCurrent()

        // A read of the whole conversation: the server moves the cursor to its latest message, past the @.
        assertEquals(listOf(ChannelId("channel-1")), f.readRepo.readAllChannelIds)
        assertEquals(false, f.row(mentionOnlyRow.key).hasMention)
    }

    @Test
    fun aReadBelowTheMentionKeepsTheAtAndOneThatReachesItClearsIt() = runTest {
        val f = store(listOf(mentionOnlyRow), coordinated = false)

        f.store.dispatch(prediction(1L, ReadReceiptTarget.ToSeq(10L)))
        runCurrent()
        assertEquals(true to MessageId("receipt-11"), f.row(mentionOnlyRow.key).let { it.hasMention to it.firstMentionMessageId })

        f.store.dispatch(prediction(2L, ReadReceiptTarget.ToSeq(11L)))
        runCurrent()
        assertEquals(false to null, f.row(mentionOnlyRow.key).let { it.hasMention to it.firstMentionMessageId })
    }

    @Test
    fun aReadBelowTheMentionOfAnUnreadRowLeavesTheRowAsServed() = runTest {
        val unreadRow =
            activityItem("channel-1", unreadCount = 1).copy(
                hasMention = true,
                firstUnreadMessageId = MessageId("m-11"),
                firstMentionMessageId = MessageId("m-11"),
                latestActivitySeq = "11",
                readStateLatestActivitySeq = "11",
            )
        val f = store(listOf(unreadRow), coordinated = false)

        f.store.dispatch(prediction(1L, ReadReceiptTarget.ToSeq(10L)))
        runCurrent()
        assertEquals(1 to true, f.row(unreadRow.key).let { it.unreadCount to it.hasMention })

        f.store.dispatch(prediction(2L, ReadReceiptTarget.ToSeq(11L)))
        runCurrent()
        assertEquals(0 to false, f.row(unreadRow.key).let { it.unreadCount to it.hasMention })
    }

    @Test
    fun aLiveMentionIsReadOnArrivalOnlyWhenAQueuedReadPassesIt() = runTest {
        // Web liveActivityUnread: a read already queued through the message's seq reads it on arrival.
        // The conversation is not read on sight here (no page at its live tail), so without one the @
        // lights as the server lights it.
        val row = activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val f = store(listOf(row))
        // The open conversation page's visible read goes through the same coordinator.
        f.coordinator.markReadToSeq(owner, ChannelId("channel-1"), 11L)
        runCurrent()
        assertEquals(listOf(ChannelId("channel-1") to 11L), f.readRepo.readToSeqCalls, "the read through 11 is in flight")

        f.store.dispatch(liveMention("receipt-11", seq = 11L))
        runCurrent()
        assertEquals(0 to false, f.row(row.key).let { it.unreadCount to it.hasMention }, "the queued read passes 11")

        f.store.dispatch(liveMention("m-12", seq = 12L))
        runCurrent()
        assertTrue(f.row(row.key).hasMention, "no read passes 12: its @ lights")
    }

    private fun liveMention(id: String, seq: Long) =
        SharedActivityIntent.ApplyRealtimeEvent(
            MessageNew(
                message(id, channelId = "channel-1", seq = seq)
                    .copy(mentions = listOf(MessageMention(type = "user", id = "user-1", name = "User One")))
            )
        )
}
