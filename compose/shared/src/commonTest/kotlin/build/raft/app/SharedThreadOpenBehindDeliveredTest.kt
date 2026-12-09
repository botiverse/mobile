package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.joinedHomeSnapshot
import build.raft.app.SharedThreadStoreTestFixtures.virtualForegroundLoadGate
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadDurableReplyParent
import build.raft.app.network.sync.ThreadDurableTimelineAnchor
import build.raft.app.network.sync.ThreadDurableTimelinePage
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadDeliveredMessage
import build.raft.app.thread.dispatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * #proj-mobile:#601: a retained memory copy that misses the newest message realtime delivered is not
 * shown on a latest open only behind the gap hold flag; anchored opens keep it; and a network page that
 * lands clears the delivered record so it cannot latch every later open as "behind".
 */
class SharedThreadOpenBehindDeliveredTest {
    @Test
    fun flagOffKeepsTheMemoryCopyThatMissesTheDeliveredMessage() = runTest {
        val fixture = seededFixture(gapHoldEnabled = false)
        fixture.recordDelivered("m9", seq = 9L)
        fixture.parkReopen()

        val reopened = SharedThreadStore(dataSource = fixture.dataSource, scope = fixture.scope)
        reopened.dispatch(SharedThreadIntent.Start(channelRoute("channel-1")))

        // Frame 1 is the memory copy, exactly as before #601.
        assertEquals("content", reopened.state.value.payload.status)
        assertEquals(listOf("m1", "m2"), reopened.state.value.payload.messages.map { it.id })
        fixture.scopeJob.cancelAndJoin()
    }

    @Test
    fun flagOnDropsTheMemoryCopyAndMarksTheDurableFrameBehind() = runTest {
        val fixture = seededFixture(gapHoldEnabled = true)
        fixture.recordDelivered("m9", seq = 9L)
        fixture.parkReopen()

        val reopened = SharedThreadStore(dataSource = fixture.dataSource, scope = fixture.scope)
        reopened.dispatch(SharedThreadIntent.Start(channelRoute("channel-1")))

        // The memory copy (m1, m2) misses m9: not shown; the open waits on the parked disk read.
        assertTrue(reopened.state.value.payload.messages.none { it.id == "m1" || it.id == "m2" })

        fixture.reader.releaseRead.complete(Unit)
        advanceTimeBy(30L)
        runCurrent()
        val durable = reopened.state.value.payload
        assertEquals(listOf("v2-1", "v2-2", "v2-3", "v2-4"), durable.messages.map { it.id })
        assertTrue(durable.durableLastKnown)
        assertTrue(durable.durableTailGapKnown)
        fixture.scopeJob.cancelAndJoin()
    }

    @Test
    fun flagOnAnchoredOpenKeepsTheMemoryCopy() = runTest {
        val fixture = seededFixture(gapHoldEnabled = true)
        fixture.recordDelivered("m9", seq = 9L)
        fixture.parkReopen()
        fixture.repository.messageContextDelayMillis = 500L

        val reopened = SharedThreadStore(dataSource = fixture.dataSource, scope = fixture.scope)
        reopened.dispatch(SharedThreadIntent.Start(channelRoute("channel-1").copy(focusedMessageId = "m1")))

        // An anchored open positions on m1, not on the tail: the instant memory copy stays.
        assertEquals("content", reopened.state.value.payload.status)
        assertEquals(listOf("m1", "m2"), reopened.state.value.payload.messages.map { it.id })
        fixture.scopeJob.cancelAndJoin()
    }

    @Test
    fun aNetworkPageClearsADeliveredMessageItNeverShowsSoLaterOpensKeepMemory() = runTest {
        // m9 is delivered but the list never renders it: the network page holds only m1, m2.
        val fixture = seededFixture(gapHoldEnabled = true, deliveredBeforeSeed = ThreadDeliveredMessage("m9", 9L))

        // The seed open's network page landed: the record no longer marks copies as behind.
        assertNull(fixture.dataSource.latestDeliveredMessage("channel-1", fixture.provenance()))

        fixture.parkReopen()
        val reopened = SharedThreadStore(dataSource = fixture.dataSource, scope = fixture.scope)
        reopened.dispatch(SharedThreadIntent.Start(channelRoute("channel-1")))

        // Not stuck: the fresh memory copy is shown on Frame 1.
        assertEquals("content", reopened.state.value.payload.status)
        assertEquals(listOf("m1", "m2"), reopened.state.value.payload.messages.map { it.id })
        fixture.scopeJob.cancelAndJoin()
    }

    private class Fixture(
        val scopeJob: kotlinx.coroutines.Job,
        val scope: CoroutineScope,
        val payloadStore: SharedThreadPayloadStore,
        val repository: FakeConversationRepository,
        val reader: ControllableDurableReader,
        val dataSource: SharedThreadDataSource,
    ) {
        suspend fun provenance() = assertNotNull(dataSource.captureReplyCacheProducerContext()).provenance

        suspend fun recordDelivered(messageId: String, seq: Long) {
            payloadStore.recordDeliveredMessage(
                serverId = "server-1",
                threadId = "channel-1",
                ownerScopeId = provenance().threadPayloadOwnerScopeId.orEmpty(),
                messageId = messageId,
                seq = seq,
            )
        }

        /** The reopen's disk read and network page wait until released. */
        fun parkReopen() {
            reader.parkNextRead()
            repository.getThreadStarted = CompletableDeferred()
            repository.releaseGetThread = CompletableDeferred()
        }
    }

    /** One open of channel-1 whose network page (m1, m2) landed and stayed in memory. */
    private suspend fun TestScope.seededFixture(
        gapHoldEnabled: Boolean,
        deliveredBeforeSeed: ThreadDeliveredMessage? = null,
    ): Fixture {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val payloadStore = SharedThreadPayloadStore(backgroundScope, foregroundLoadGate = virtualForegroundLoadGate())
        val repository = FakeConversationRepository(threadResult = channelSnapshot("channel-1", "m1" to 1L, "m2" to 2L))
        val reader = ControllableDurableReader(frames = mapOf(partition(ownerA) to durableFrame("channel-1", 1..4)))
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                payloadStore = payloadStore,
                networkApi = FakeThreadApi(failChannelMessages = true),
                conversationRepository = repository,
                channelRepository = FakeChannelRepository { DataResult.Content(joinedHomeSnapshot()) },
                sessionStore = InMemoryRaftAuthSessionStore(ownerA.session),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { ownerA },
                durableLastKnownReader = reader,
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadOpenGapHoldEnabled = { gapHoldEnabled },
            )
        val fixture = Fixture(scopeJob, scope, payloadStore, repository, reader, dataSource)
        deliveredBeforeSeed?.let { fixture.recordDelivered(it.messageId, it.seq) }
        val seedStore = SharedThreadStore(dataSource = dataSource, scope = scope)
        seedStore.accept(SharedThreadIntent.Start(channelRoute("channel-1")))
        advanceUntilIdle()
        assertEquals(listOf("m1", "m2"), seedStore.state.value.payload.messages.map { it.id })
        seedStore.clear()
        return fixture
    }

    private class ControllableDurableReader(
        private val frames: Map<DurablePartitionKey, ThreadDurableLastKnownFrame>,
    ) : ThreadDurableLastKnownReader {
        private var parkRead = false
        var releaseRead = CompletableDeferred<Unit>()
            private set

        fun parkNextRead() {
            parkRead = true
            releaseRead = CompletableDeferred()
        }

        override suspend fun read(
            partition: DurablePartitionKey,
            channelId: SyncScopeId,
        ): ThreadDurableLastKnownFrame? {
            if (parkRead) {
                parkRead = false
                releaseRead.await()
            }
            val frame = frames[partition] ?: return null
            return frame.takeIf { it.scope.scopeId == channelId }
        }

        override suspend fun readTimeline(
            partition: DurablePartitionKey,
            channelId: SyncScopeId,
            anchor: ThreadDurableTimelineAnchor,
            touchUserAccess: Boolean,
        ): ThreadDurableTimelinePage? = null

        override suspend fun readReplyThreadTimeline(
            partition: DurablePartitionKey,
            threadChannelId: SyncScopeId,
            replyParent: ThreadDurableReplyParent,
            anchor: ThreadDurableTimelineAnchor,
            touchUserAccess: Boolean,
        ): ThreadDurableTimelinePage? = null

        override suspend fun touchUserAccess(scope: SyncScopeKey) = Unit
    }

    private fun channelRoute(channelId: String): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = "shared-shell-thread-$channelId",
            title = channelId,
            sourceThreadId = channelId,
            streamChannelId = channelId,
            status = "loading",
            canSend = true,
        )

    private fun channelSnapshot(
        channelId: String,
        vararg messages: Pair<String, Long>,
    ) = DataResult.Content(
        threadSnapshot(
            threadId = channelId,
            messages =
                messages.map { (id, seq) ->
                    message(
                        threadId = channelId,
                        channelId = channelId,
                        id = id,
                        seq = seq,
                        body = "body $id",
                    ).copy(
                        createdAtEpochMillis =
                            build.raft.app.model.parseRaftTimestampEpochMillisOrNull("2026-05-19T16:00:00Z"),
                    )
                },
            conversation = conversationSummary(channelId).copy(joined = true),
        ),
    )

    private fun durableFrame(channelId: String, seqRange: IntRange): ThreadDurableLastKnownFrame =
        ThreadDurableLastKnownFrame(
            scope = SyncScopeKey(partition(ownerA), channelId, "channel"),
            envelopes =
                seqRange.map { index ->
                    CanonicalMessageEnvelopeV2(
                        fact =
                            CanonicalMessageNodeV2(
                                id = "v2-$index",
                                seq = index.toLong(),
                                senderType = "user",
                                senderId = "u-a",
                                content = "durable $index",
                                messageType = "chat",
                                createdAt = "2026-11-22T10:00:${index.toString().padStart(2, '0')}Z",
                                senderName = "Owner A",
                            ),
                        context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", channelId)),
                    )
                },
            cursor =
                PersistedCursor(
                    latestSeq = seqRange.last.toLong(),
                    oldestLoadedSeq = seqRange.first.toLong(),
                    newestLoadedSeq = seqRange.last.toLong(),
                    hasLoadedOldest = true,
                    epoch = "epoch-v2",
                ),
        )

    private fun partition(identity: ThreadReplyCacheIdentitySnapshot): DurablePartitionKey =
        DurablePartitionKey(
            serverId = identity.serverId,
            principalId = identity.principalId,
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            environmentId = identity.environmentId,
        )

    private val ownerA =
        ThreadReplyCacheIdentitySnapshot(
            session =
                StoredAuthSession(
                    user = StoredAuthUser(id = "u-a", email = "u-a@example.test", displayName = "Owner A"),
                    accessToken = "access-u-a",
                    refreshToken = "refresh-u-a",
                    selectedServerId = "server-1",
                ),
            environmentId = TestThreadEnvironmentId,
            principalId = "u-a",
            serverId = "server-1",
            authGeneration = 1L,
            selectionGeneration = 1L,
            bindingGeneration = 1L,
        )
}
