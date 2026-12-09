package build.raft.app

import build.raft.app.SharedThreadStoreMarkThreadUnreadTest.RecordingReadReceiptRepository
import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.replyPayload
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RaftPrefetchRequestContext
import build.raft.app.data.RaftPrefetchTier
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.ReadReceiptCoordinator
import build.raft.app.data.ReadReceiptOwner
import build.raft.app.data.ReadReceiptResult
import build.raft.app.data.SelectedServerStore
import build.raft.app.data.SyncCorePrefetchKind
import build.raft.app.data.SyncCorePrefetchResult
import build.raft.app.data.SyncCorePrefetchTarget
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadConversation
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * #proj-mobile:#604 (Tenny's point 1): a Sync Core P1 prefetch of a reply thread reads the thread's
 * stream with one GET, never POSTs `channels/:parent/threads`, never marks anything read, and leaves
 * the page where the open takes it without another request.
 */
class ThreadSyncCorePrefetchLoaderTest {
    @Test
    fun aReplyThreadPrefetchReadsTheStreamWithoutWritesAndTheOpenConsumesIt() = runTest {
        val rig = prefetchRig()
        val readScope = rig.readScope
        val readReceipts = rig.readReceipts
        val networkApi = rig.networkApi
        val repository = rig.repository
        val dataSource = rig.dataSource
        val target = rig.target
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)

        val owner = assertNotNull(dataSource.syncCorePrefetchOwnerKey())
        val outcome = withContext(request) { dataSource.syncCorePrefetchFetcher.fetch(target, owner) }

        assertEquals(SyncCorePrefetchResult.Fetched, outcome.result, "outcome=$outcome")
        assertEquals(listOf(ThreadId("thread-m1")), repository.getThreadRequests, "one read of the stream")
        assertEquals(emptyList(), repository.getReplyThreadRequests, "no reply-by-parent (POST channels/:parent/threads)")
        assertEquals(emptyList(), repository.createOrOpenRequests, "no createOrOpenThread")
        assertTrue(dataSource.syncCorePrefetchFetcher.isFresh(target), "the memory cache now holds it")

        val opened =
            assertIs<DataResult.Content<RaftThreadScreenPayload>>(
                dataSource.fetchThreadPayload(
                    basePayload = replyPayload(parentMessageId = "m1", threadId = "thread-m1"),
                    reusePrewarm = true,
                )
            )
        assertEquals(listOf("reply-1", "reply-2"), opened.data.messages.map { it.id })
        assertEquals(1, repository.getThreadRequests.size, "the open took the prefetched page without a request")
        assertFalse(dataSource.syncCorePrefetchFetcher.isFresh(target), "consumed: another open would fetch for itself")

        // Zero "seen" side effects: nothing marked read, no read cursor or unread change was sent.
        testScheduler.advanceUntilIdle()
        assertEquals(emptyList(), readReceipts.calls)
        assertEquals(emptyList(), networkApi.readAllChannels)
        assertEquals(emptyList(), networkApi.readSeqRequests)
        assertEquals(0, request.refusedWrites, "the prefetch did not even try a write")
        readScope.cancel()
    }

    @Test
    fun aTargetOnAnotherServerIsNotFetched() = runTest {
        val repository = FakeConversationRepository()
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                selectedServerStore = SelectedServerStore(RaftShellStoreScope.create("sync-core-prefetch-other", "server-1")),
                conversationRepository = repository,
            )
        val outcome =
            dataSource.syncCorePrefetchFetcher.fetch(
                SyncCorePrefetchTarget(serverId = "server-2", kind = SyncCorePrefetchKind.TaskConversation, channelId = "task-1"),
                submittedOwner = assertNotNull(dataSource.syncCorePrefetchOwnerKey()),
            )
        assertEquals(SyncCorePrefetchResult.Error, outcome.result)
        assertEquals("prefetch_server_changed", outcome.errorCode)
        assertEquals(emptyList(), repository.getThreadRequests)
    }

    @Test
    fun aPrefetchOlderThanTheOpensReadyWindowIsNoLongerFresh() = runTest {
        // Review of #6663: the open takes a prefetch as its answer only within the 120 s ready window, but
        // isFresh said true for as long as the cache entry lived, so the target was never prefetched again.
        val readyClock = TestTimeSource()
        val rig = prefetchRig(readyClock)
        val owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey())
        val outcome =
            withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, owner) }
        assertEquals(SyncCorePrefetchResult.Fetched, outcome.result, "outcome=$outcome")
        readyClock += 119.seconds
        assertTrue(rig.dataSource.syncCorePrefetchFetcher.isFresh(rig.target), "inside the ready window")
        readyClock += 2.seconds
        assertFalse(rig.dataSource.syncCorePrefetchFetcher.isFresh(rig.target), "past it the open would fetch for itself")
        rig.readScope.cancel()
    }

    @Test
    fun aTargetQueuedUnderAnotherOwnerIsDroppedAtFetchTime() = runTest {
        // Review of #6663: the loader read the owner at fetch time and never compared it with the owner the
        // target was queued under (sign-out / account / auth generation change in between).
        val rig = prefetchRig()
        val outcome =
            withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) {
                rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, submittedOwner = "another-namespace\u001f0")
            }
        assertEquals(SyncCorePrefetchResult.Error, outcome.result)
        assertEquals("prefetch_owner_changed", outcome.errorCode)
        assertEquals(emptyList(), rig.repository.getThreadRequests, "nothing was read for the old owner")
        rig.readScope.cancel()
    }

    private class PrefetchRig(
        val readScope: CoroutineScope,
        val readReceipts: RecordingReadReceiptRepository,
        val networkApi: FakeThreadApi,
        val repository: FakeConversationRepository,
        val dataSource: build.raft.app.thread.SharedThreadDataSource,
        val target: SyncCorePrefetchTarget,
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun TestScope.prefetchRig(readyClock: TestTimeSource = TestTimeSource()): PrefetchRig {
        val readScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val readReceipts = RecordingReadReceiptRepository(DataResult.Content(ReadReceiptResult()))
        val networkApi = FakeThreadApi()
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = "thread-m1",
                            messages =
                                listOf(
                                    message(threadId = "thread-m1", id = "reply-1", seq = 2, body = "reply one"),
                                    message(threadId = "thread-m1", id = "reply-2", seq = 3, body = "reply two"),
                                ),
                            parentMessage = message(threadId = "channel-1", id = "m1", seq = 1, body = "parent"),
                            conversation =
                                conversationSummary("thread-m1").copy(
                                    kind = ConversationKind.Thread,
                                    channelId = ChannelId("thread-m1"),
                                    thread =
                                        ThreadConversation(
                                            parentChannelId = ChannelId("channel-1"),
                                            parentMessageId = MessageId("m1"),
                                            streamChannelId = ChannelId("thread-m1"),
                                        ),
                                ),
                        )
                    )
            )
        val payloadStore = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L, prewarmReadyTimeSource = readyClock)
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = networkApi,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                selectedServerStore = SelectedServerStore(RaftShellStoreScope.create("sync-core-prefetch", "server-1")),
                conversationRepository = repository,
                payloadStore = payloadStore,
                readReceiptCoordinator = ReadReceiptCoordinator(scope = readScope, repository = readReceipts),
                readReceiptOwnerFactory = { serverId, accountId -> ReadReceiptOwner("production", accountId, serverId) },
            )
        val target =
            SyncCorePrefetchTarget(
                serverId = "server-1",
                kind = SyncCorePrefetchKind.ReplyThread,
                channelId = "thread-m1",
                parentChannelId = "channel-1",
                parentMessageId = "m1",
                replyCount = 2,
                unread = true,
            )
        return PrefetchRig(readScope, readReceipts, networkApi, repository, dataSource, target)
    }
}
