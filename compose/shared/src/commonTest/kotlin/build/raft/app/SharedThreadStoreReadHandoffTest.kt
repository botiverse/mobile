package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.cachePayloadForTest
import build.raft.app.SharedThreadStoreTestFixtures.contentPayload
import build.raft.app.SharedThreadStoreTestFixtures.member
import build.raft.app.data.ChannelUnreadSnapshot
import build.raft.app.data.ConversationReadOnSight
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.ReadReceiptCoordinator
import build.raft.app.data.ReadReceiptOwner
import build.raft.app.data.ReadReceiptRepository
import build.raft.app.data.ReadReceiptResult
import build.raft.app.model.ChannelId
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.dispatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #proj-mobile:#722 (parity web slock#19544): a read the page queued for what it showed is handed to the
 * process read coordinator, which saves and sends it on its own scope. Sent from the page's scope, a page
 * cleared or disposed inside the coalesce window dropped it, and the read parked behind one in flight
 * waited for a loop that died with the page. Scrolling up inside the window no longer replaces the
 * deferred read of the newest shown message with an older one.
 */
class SharedThreadStoreReadHandoffTest {
    @Test
    fun aPageClearedInsideTheWindowStillSendsTheDeferredRead() = runTest {
        val h = harness()
        h.store.accept(SharedThreadIntent.MarkVisibleRead())
        assertEquals(listOf("read:channel-1@10"), h.repository.calls)

        h.store.accept(newMessage("m2", 11L))
        h.store.accept(SharedThreadIntent.MarkVisibleRead()) // shown inside the 2 s window: deferred
        // onCleared before onDispose: clear() used to cancel the deferred read without sending it.
        h.store.clear()
        h.pageScope.cancel()
        settle()

        assertEquals(listOf("read:channel-1@10", "read:channel-1@11"), h.repository.calls)
    }

    @Test
    fun aPageDisposedInsideTheWindowStillSendsTheDeferredRead() = runTest {
        val h = harness()
        h.store.accept(SharedThreadIntent.MarkVisibleRead())
        h.store.accept(newMessage("m2", 11L))
        h.store.accept(SharedThreadIntent.MarkVisibleRead())

        h.store.dispatch(SharedThreadIntent.VisibleReadHidden) // onDispose
        h.pageScope.cancel() // and the page's scope goes with it
        settle()

        assertEquals(listOf("read:channel-1@10", "read:channel-1@11"), h.repository.calls)
    }

    @Test
    fun aReadParkedBehindOneInFlightIsSentAfterThePageIsGone() = runTest {
        val h = harness(gateReads = true)
        h.store.dispatch(SharedThreadIntent.MarkVisibleRead())
        testScheduler.runCurrent()
        assertEquals(listOf("read:channel-1@10"), h.repository.calls, "in flight")

        h.store.accept(newMessage("m2", 11L))
        h.store.accept(SharedThreadIntent.MarkVisibleRead()) // parked behind the read in flight
        h.store.dispatch(SharedThreadIntent.VisibleReadHidden)
        h.pageScope.cancel() // the page's read loop dies here
        h.store.accept(newMessage("m3", 12L)) // arrives after leaving: never read

        h.repository.release.complete(Unit)
        settle()
        assertEquals(listOf("read:channel-1@10", "read:channel-1@11"), h.repository.calls)
    }

    @Test
    fun scrollingUpInsideTheWindowKeepsTheNewerDeferredRead() = runTest {
        val h = harness()
        h.store.accept(SharedThreadIntent.MarkVisibleRead())
        assertEquals(listOf("read:channel-1@10"), h.repository.calls)

        h.store.accept(newMessage("m2", 11L))
        h.store.accept(newMessage("m3", 12L))
        h.store.accept(SharedThreadIntent.MarkVisibleRead()) // m3 shown at the tail: deferred
        h.store.setViewportFollowsLatest(false)
        h.store.accept(SharedThreadIntent.MarkVisibleRead(visibleTailIndex = 1)) // scrolled up: m2 is the tail
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()

        // The older tail used to replace the deferred m3: only 11 went out, and m3 stayed unread on the server.
        assertEquals(listOf("read:channel-1@10", "read:channel-1@12"), h.repository.calls)
        h.pageScope.cancel()
    }

    @Test
    fun markAsUnreadInsideTheWindowStillWins() = runTest {
        val h = harness()
        h.store.accept(SharedThreadIntent.MarkVisibleRead())
        h.store.accept(newMessage("m2", 11L))
        h.store.accept(SharedThreadIntent.MarkVisibleRead()) // deferred

        h.store.accept(SharedThreadIntent.MarkConversationUnread)
        h.store.dispatch(SharedThreadIntent.VisibleReadHidden)
        h.pageScope.cancel()
        settle()

        assertEquals(listOf("read:channel-1@10", "unread:channel-1"), h.repository.calls, "the deferred read is dropped")
    }

    @Test
    fun aHiddenPageHandsOffNothingItDidNotShow() = runTest {
        val readOnSight = ConversationReadOnSight()
        val h = harness(readOnSight = readOnSight)
        h.store.accept(SharedThreadIntent.MarkVisibleRead())
        h.store.dispatch(SharedThreadIntent.VisibleReadHidden)
        h.store.accept(newMessage("m2", 11L))
        h.store.clear()
        h.pageScope.cancel()
        settle()

        assertEquals(listOf("read:channel-1@10"), h.repository.calls)
        assertEquals(emptySet(), readOnSight.readingChannels())
    }

    /**
     * Runs the coordinator's work too: it is on the background scope, which advanceUntilIdle leaves alone
     * once no foreground task is left.
     */
    private fun TestScope.settle() {
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
    }

    private class Harness(
        val store: SharedThreadStore,
        val repository: SeqReadReceiptRepository,
        val pageScope: CoroutineScope,
    )

    /** The page on its own scope; the read coordinator on the process' (the test's background scope). */
    private suspend fun TestScope.harness(
        gateReads: Boolean = false,
        readOnSight: ConversationReadOnSight = ConversationReadOnSight(),
    ): Harness {
        val pageScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val repository = SeqReadReceiptRepository(gateReads)
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(failChannelMessages = true).also { it.failReadAll = false },
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository =
                    FakeConversationRepository(
                        threadResult = DataResult.Content(threadSnapshot(body = "cached body", seq = 10))
                    ),
                readReceiptCoordinator = ReadReceiptCoordinator(scope = backgroundScope, repository = repository),
                readReceiptOwnerFactory = { serverId, accountId -> ReadReceiptOwner("production", accountId, serverId) },
            )
        dataSource.cachePayloadForTest(
            contentPayload("cached body").let { content ->
                content.copy(messages = content.messages.map { message -> message.copy(seq = 10L) })
            }
        )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = pageScope,
                readCoalesceTimeSource = testScheduler.timeSource,
                readOnSight = readOnSight,
            )
        store.accept(SharedThreadIntent.Start(basePayload()))
        return Harness(store, repository, pageScope)
    }

    private fun newMessage(id: String, seq: Long) =
        SharedThreadIntent.ApplyRealtimeEvent(
            MessageNew(
                Message(
                    id = MessageId(id),
                    threadId = ThreadId("channel-1"),
                    channelId = ChannelId("channel-1"),
                    seq = seq,
                    author = member("u2", "Stdrc"),
                    timestampLabel = "2026-12-20T10:00:00Z",
                    body = "body $id"
                )
            )
        )

    private class SeqReadReceiptRepository(private val gateReads: Boolean) : ReadReceiptRepository {
        val calls = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()

        override suspend fun getUnreadCounts(serverId: ServerId): DataResult<ChannelUnreadSnapshot> =
            throw UnsupportedOperationException("not used")

        override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
            calls += "read:${channelId.value}@$seq"
            if (gateReads) release.await()
            return DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
        }

        override suspend fun markChannelReadAll(channelId: ChannelId): DataResult<ReadReceiptResult> {
            calls += "read:${channelId.value}"
            return DataResult.Content(ReadReceiptResult(channelId = channelId))
        }

        override suspend fun markChannelUnread(channelId: ChannelId): DataResult<ReadReceiptResult> {
            calls += "unread:${channelId.value}"
            return DataResult.Content(ReadReceiptResult(unreadCount = 1, readStateVersion = 9L))
        }

        override suspend fun markInboxReadAll(serverId: ServerId): DataResult<ReadReceiptResult> =
            throw UnsupportedOperationException("not used")
    }
}
