package build.raft.app

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.data.CanonicalMessageV2EnteredScopeLoader
import build.raft.app.data.CanonicalMessageV2RestSnapshotFetcher
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.PathNetworkClient
import build.raft.app.data.RaftPrefetchRequestContext
import build.raft.app.data.RaftPrefetchTier
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftSqlDatabase
import build.raft.app.data.RawMessagePage
import build.raft.app.data.RawMessagePageWitness
import build.raft.app.data.SelectedServerStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.SyncCorePrefetchKind
import build.raft.app.data.SyncCorePrefetchResult
import build.raft.app.data.SyncCorePrefetchTarget
import build.raft.app.data.replyNode
import build.raft.app.data.replyPage
import build.raft.app.data.replyPageArray
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2DurableLastKnownReader
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2ProductionCanary
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.resolveThreadRouteIdentity
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#604 on the real SQLite schema: the page a Sync Core P1 prefetch fetches goes through the
 * open's own verified entered-page write (ticket before the request, persist after it), so the stored head is
 * the prefetched page: the thread opens from disk with exactly that tail, and nothing newer than the durable
 * head is known (what #601's `tailGapKnown` reads stays false). Twin: a failed prefetch stores nothing.
 */
class SyncCorePrefetchDurableRoundTripTest {
    @Test
    fun aPrefetchedReplyPageIsTheDurableHead() = withFreshDatabase { database ->
        runBlocking {
            val rig = Rig(database, threadResult = DataResult.Content(prefetchSnapshot()))
            val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)

            val owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey())
            val outcome = withContext(request) { rig.dataSource.syncCorePrefetchFetcher.fetch(target, owner) }

            assertEquals(SyncCorePrefetchResult.Fetched, outcome.result, "outcome=$outcome logs=${rig.logs}")
            assertTrue(rig.repository.replyRequests.isEmpty(), "no reply-by-parent request")
            // The reply scope's parent is confirmed by the server (channel detail reads); the page itself is the
            // prefetch's, not fetched again.
            assertEquals(listOf("channels/thread-1", "channels/channel-1"), rig.network.paths)
            assertNotNull(rig.dataSource.cachedPayload("thread-1"), "the memory slot holds it too")

            // The memory copy is dropped (e.g. #601 invalidates a closed conversation on realtime): the open
            // still finds the prefetched tail on disk, as the newest stored page.
            rig.payloadStore.freshnessLedger.advanceAllOwners("server-1", "thread-1")
            assertNull(rig.dataSource.cachedPayload("thread-1"))
            val context = assertNotNull(rig.dataSource.captureReplyCacheProducerContext())
            val standIn =
                assertNotNull(
                    rig.dataSource.durableLastKnownPayloadIfCurrent(replyRoute(), replyRoute().resolveThreadRouteIdentity(), context),
                    rig.logs.toString(),
                )
            assertTrue(standIn.durableLastKnown)
            assertEquals(listOf("hello r20", "hello r30", "hello r40"), standIn.messages.map { it.body })
        }
    }

    @Test
    fun aFailedPrefetchStoresNothing() = withFreshDatabase { database ->
        runBlocking {
            val rig = Rig(database, threadResult = DataResult.Error(build.raft.app.data.ScreenError(code = "thread_network", retryable = true)))

            val owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey())
            val outcome =
                withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { rig.dataSource.syncCorePrefetchFetcher.fetch(target, owner) }

            assertEquals(SyncCorePrefetchResult.Error, outcome.result)
            val context = assertNotNull(rig.dataSource.captureReplyCacheProducerContext())
            assertNull(rig.dataSource.durableLastKnownPayloadIfCurrent(replyRoute(), replyRoute().resolveThreadRouteIdentity(), context))
        }
    }

    private class Rig(database: RaftSqlDatabase, threadResult: DataResult<build.raft.app.data.ThreadSnapshot>) {
        val logs: MutableList<String> = CopyOnWriteArrayList()
        val network = PathNetworkClient(
            mutableMapOf(
                "channels/thread-1" to """{"id":"thread-1","type":"thread","parentChannelId":"channel-1","parentMessageId":"root-1"}""",
                "channels/channel-1" to """{"id":"channel-1","type":"channel"}""",
                "messages/channel/thread-1" to replyPage(replyNode(20), replyNode(30), replyNode(40)),
            ),
        )
        private val sqlStore = SqlDelightCanonicalMessageV2Store(database = database, now = { 1L })
        private val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = sqlStore,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val payloadStore = SharedThreadPayloadStore(prewarmStartIntervalMillis = 0L)
        val repository =
            ReplyThreadAccessConversationRepositoryRecorder(
                replyResult = DataResult.Error(build.raft.app.data.ScreenError(code = "reply_by_parent_unused", retryable = false)),
                threadResult = threadResult,
            )
        private val loader =
            CanonicalMessageV2EnteredScopeLoader(
                canary = CanonicalMessageV2ProductionCanary(generationEngine = engine),
                generationEngine = engine,
                fetcher = CanonicalMessageV2RestSnapshotFetcher(network, logs::add),
                logger = logs::add,
            )
        val dataSource =
            testSharedThreadDataSource(
                networkApi = SharedThreadStoreTest.FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(session),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                selectedServerStore = SelectedServerStore(RaftShellStoreScope.create("sync-core-prefetch-durable", "server-1")),
                conversationRepository = repository,
                payloadStore = payloadStore,
                durableLastKnownReader = CanonicalMessageV2DurableLastKnownReader(sqlStore, logger = logs::add),
                enteredScopeSnapshotLoader = loader,
                diagnosticsLogger = logs::add,
            )
    }

    private fun withFreshDatabase(block: (RaftSqlDatabase) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            RaftSqlDatabase.Schema.create(driver).value
            block(RaftSqlDatabase(driver))
        } finally {
            driver.close()
        }
    }

    private companion object {
        val session = StoredAuthSession(
            user = StoredAuthUser(id = "u-a", email = "u-a@example.test", displayName = "Owner A"),
            accessToken = "access-u-a",
            refreshToken = "refresh-u-a",
            selectedServerId = "server-1",
        )

        val target = SyncCorePrefetchTarget(
            serverId = "server-1",
            kind = SyncCorePrefetchKind.ReplyThread,
            channelId = "thread-1",
            parentChannelId = "channel-1",
            parentMessageId = "root-1",
            replyCount = 3,
        )

        /** What the real repository returns for the stream read: the projection plus the raw page it came from. */
        fun prefetchSnapshot() =
            replyThreadAccessSnapshot(
                parentMessageIdValue = "root-1",
                streamChannelIdValue = "thread-1",
                joined = true,
                canSend = true,
            ).copy(rawMessagePage = RawMessagePageWitness(RawMessagePage(replyPageArray(20, 30, 40), requestedLimit = 30)))

        fun replyRoute(): RaftThreadScreenPayload =
            RaftThreadScreenPayload(
                instanceId = "shared-shell-thread-thread-1",
                title = "Thread",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "thread-1",
                streamChannelId = "thread-1",
                parentChannelId = "channel-1",
                parentMessageId = "root-1",
                originParentMessageId = "root-1",
                status = "loading",
                canSend = true,
            )
    }
}
