package build.raft.app

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.data.CHANNEL_MESSAGE_WINDOW_DOMAIN
import build.raft.app.data.CHANNEL_MESSAGE_WINDOW_SCHEMA_VERSION
import build.raft.app.data.CanonicalMessageV2AdjacentPageWriter
import build.raft.app.data.CanonicalMessageV2EnteredScopeLoader
import build.raft.app.data.CanonicalMessageV2RestSnapshotFetcher
import build.raft.app.data.ChannelMessageWindow
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RaftOfflineResourceCache
import build.raft.app.data.RaftOfflineResourceSpec
import build.raft.app.data.RaftSqlDatabase
import build.raft.app.data.RaftStoreThreading
import build.raft.app.data.RawMessagePage
import build.raft.app.data.RawMessagePageWitness
import build.raft.app.data.RecordingNetworkClient
import build.raft.app.data.ScreenError
import build.raft.app.data.SqlDelightRaftOfflineResourceRows
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.data.ThreadSnapshot
import build.raft.app.data.adjacentPageNode
import build.raft.app.data.adjacentPageOf
import build.raft.app.data.canonicalV2TestPage
import build.raft.app.data.raftSimulatedMainThreadDispatcherForTest
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.Presence
import build.raft.app.model.ThreadId
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2Coverage
import build.raft.app.network.sync.CanonicalMessageV2DurableLastKnownReader
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2ProductionCanary
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.ReadStateV1CommitGuard
import build.raft.app.network.sync.ReadStateV1CommitMode
import build.raft.app.network.sync.ReadStateV1Fact
import build.raft.app.network.sync.ReadStateV1Scope
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.network.sync.SqlDelightReadStateV1Store
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadDurableTimelineAnchor
import build.raft.app.network.sync.ThreadDurableTimelinePage
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.resolveThreadRouteIdentity
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer

/**
 * Verifies that blocking SQLite reads and writes (offline resource cache, canonical message V2
 * store, read-state store, and `SharedThreadStore` / `ThreadDurableCacheGateway` durable open +
 * enter-page + latest-page persistence) never run on the UI/main thread, while nested SQLite
 * operations inside a transaction stay on the connection-pinned background thread.
 */
class MainThreadSqliteOffloadTest {
    @AfterTest
    fun resetTestHooks() {
        RaftStoreThreading.installBlockingIoDispatcherForTest(null)
    }

    @Test
    fun offlineResourceCacheAndV2StoreNeverRunSqliteOnMainThread() = withAssertingDatabase { database, driver ->
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-ui-main") }
        val mainDispatcher = raftSimulatedMainThreadDispatcherForTest(mainExecutor.asCoroutineDispatcher())
        try {
            runBlocking {
                val offlineCache =
                    RaftOfflineResourceCache(
                        rows = SqlDelightRaftOfflineResourceRows(database),
                        environmentId = { TestThreadEnvironmentId },
                    )
                val resource =
                    offlineCache.resource(
                        RaftOfflineResourceSpec<String, String>(
                            name = "main_thread_offload_test",
                            version = 1,
                            serializer = String.serializer(),
                            paramsId = { it },
                            maxEntriesPerAccount = 8,
                            maxBytesPerEntry = 1024,
                        )
                    )
                val v2Store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1_000L })
                val readStateStore = SqlDelightReadStateV1Store(database = database, now = { 1_000L })
                val partition = partition()
                val scopeKey = SyncScopeKey(partition, "channel-1", "channel")

                withContext(mainDispatcher) {
                    assertTrue(RaftStoreThreading.isOnMainThread)

                    val key = requireNotNull(resource.key(accountId = "u-a", serverId = "server-1", params = "p1"))
                    assertTrue(resource.write(key, "cached-value"))
                    assertEquals("cached-value", resource.read(key))
                    resource.remove(key)
                    offlineCache.wipeAll()

                    v2Store.applyCoverage(
                        scope = scopeKey,
                        envelopes = (1L..5L).map(::envelope),
                        coverage =
                            CanonicalMessageV2Coverage(
                                lowSeq = 1L,
                                highSeq = 5L,
                                reachesOldest = true,
                                headAtVerify = true,
                                source = CanonicalMessageV2SegmentSource.Latest,
                            ),
                        revAtRequest = 0L,
                        userDriven = true,
                    )
                    assertEquals(listOf("channel"), v2Store.baselinedScopeKinds(partition, "channel-1"))
                    assertNotNull(v2Store.readCursor(scopeKey))
                    assertEquals(1, v2Store.readSegments(scopeKey).size)
                    assertEquals(5, v2Store.readFactsBefore(scopeKey, beforeSeq = 10L, limit = 10).envelopes.size)
                    assertEquals(3, v2Store.readFactsAfter(scopeKey, afterSeq = 2L, limit = 10).envelopes.size)
                    assertEquals(5, v2Store.restore(scopeKey).envelopes.size)
                    assertEquals(1, v2Store.locateFact(partition, "m3").size)
                    assertNotNull(v2Store.readFactById(scopeKey, "m3"))
                    assertTrue(v2Store.maxLocalRev(partition) > 0L)
                    assertTrue(v2Store.readPreviews(scopeKey).isEmpty())
                    assertTrue(v2Store.readPreviewById(partition, "m3").isEmpty())
                    v2Store.readKnownReplyCount(scopeKey)
                    v2Store.touchUserAccess(scopeKey)

                    val readScope = ReadStateV1Scope("server-1", "u-a", "channel-1")
                    readStateStore.commit(
                        readScope,
                        ReadStateV1Fact("channel-1", readStateVersion = 1L, maxReadSeq = 5L),
                        ReadStateV1CommitMode.Snapshot,
                        ReadStateV1CommitGuard { true },
                    )
                    assertEquals(5L, readStateStore.restore(readScope)?.maxReadSeq)

                    assertTrue(RaftStoreThreading.isOnMainThread, "caller resumes on main thread")
                }

                assertEquals(
                    emptyList(),
                    driver.mainThreadViolations.toList(),
                    "SQLite I/O must never run on the main thread",
                )
                assertTrue(driver.offMainExecutions.get() > 0, "expected SQLite operations off main thread")
            }
        } finally {
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun nestedSqliteCallsInsideTransactionStayOnConnectionThreadWithoutRehopping() = withAssertingDatabase { database, driver ->
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-ui-main") }
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-io-worker") }
        val mainDispatcher = raftSimulatedMainThreadDispatcherForTest(mainExecutor.asCoroutineDispatcher())
        val countingIo = CountingDispatcher(ioExecutor.asCoroutineDispatcher())
        RaftStoreThreading.installBlockingIoDispatcherForTest(countingIo)
        try {
            runBlocking {
                withContext(mainDispatcher) {
                    assertTrue(RaftStoreThreading.isOnMainThread)
                    database.transaction {
                        val transactionThread = Thread.currentThread()
                        assertFalse(RaftStoreThreading.isOnMainThread)
                        val rows = query("SELECT 1")
                        assertEquals(1, rows.rows.size)
                        assertEquals(transactionThread, Thread.currentThread(), "nested query must keep transaction thread")
                    }
                    assertTrue(RaftStoreThreading.isOnMainThread)
                }

                assertEquals(1, countingIo.dispatchCount.get(), "enclosing transaction hops once; nested query stays in place")
                assertEquals(emptyList(), driver.mainThreadViolations.toList())
            }
        } finally {
            mainExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun sharedThreadStoreDurableOpenPersistAndLatestPageOffloadSqliteOffMainThread() = withAssertingDatabase { database, driver ->
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-ui-main") }
        val mainDispatcher = raftSimulatedMainThreadDispatcherForTest(mainExecutor.asCoroutineDispatcher())
        try {
            runBlocking {
                val logs = CopyOnWriteArrayList<String>()
                val sqlStore = SqlDelightCanonicalMessageV2Store(database = database, now = { 1_000L })
                val engine =
                    CanonicalMessageV2GenerationEngine(
                        coordinator = CanonicalMessageV2BaselineCoordinator(),
                        store = sqlStore,
                        snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
                    )
                val canary = CanonicalMessageV2ProductionCanary(generationEngine = engine)
                val reader = CanonicalMessageV2DurableLastKnownReader(sqlStore)
                val fetcher = CanonicalMessageV2RestSnapshotFetcher(RecordingNetworkClient(canonicalV2TestPage()), logs::add)
                val loader = CanonicalMessageV2EnteredScopeLoader(canary = canary, generationEngine = engine, fetcher = fetcher, logger = logs::add)
                val writer = CanonicalMessageV2AdjacentPageWriter(canary = canary, generationEngine = engine, fetcher = fetcher, logger = logs::add)
                val partition = partition()
                val scopeKey = SyncScopeKey(partition, "channel-1", "channel")

                // Seed durable window [1..5] on background thread before entering simulated main thread.
                sqlStore.applyCoverage(
                    scope = scopeKey,
                    envelopes = (1L..5L).map(::envelope),
                    coverage =
                        CanonicalMessageV2Coverage(
                            lowSeq = 1L,
                            highSeq = 5L,
                            reachesOldest = true,
                            headAtVerify = true,
                            source = CanonicalMessageV2SegmentSource.Latest,
                        ),
                    revAtRequest = 0L,
                    userDriven = true,
                )
                driver.offMainExecutions.set(0)

                val repo =
                    SharedThreadStoreTestFakes.FakeConversationRepository(
                        threadResult = DataResult.Content(enteredSnapshot(seqs = listOf(4L, 5L, 6L, 7L))),
                    )
                val dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repo,
                        cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = reader,
                        enteredScopeSnapshotLoader = loader,
                        durablePageExtender = writer,
                        diagnosticsLogger = logs::add,
                    )
                val storeJob = SupervisorJob()
                val storeScope = CoroutineScope(mainDispatcher + storeJob)
                val store = SharedThreadStore(dataSource = dataSource, scope = storeScope)

                try {
                    withContext(mainDispatcher) {
                        assertTrue(RaftStoreThreading.isOnMainThread)
                        store.accept(SharedThreadIntent.Start(basePayload("channel-1")))
                        assertTrue(RaftStoreThreading.isOnMainThread)

                        // Wait for background enter-page write-through to commit seq 7 to SQLite.
                        withTimeout(5_000L) {
                            while ((sqlStore.readCursor(scopeKey)?.latestSeq ?: 0L) < 7L) {
                                delay(10L)
                            }
                        }

                        // Also exercise applyDurableLatestPageIfCurrent directly from the main thread.
                        val context = requireNotNull(dataSource.captureReplyCacheProducerContext())
                        val routeIdentity = basePayload("channel-1").resolveThreadRouteIdentity()
                        val rawLatest =
                            RawMessagePage(
                                messages = adjacentPageOf(adjacentPageNode("m7", 7L), adjacentPageNode("m8", 8L)),
                                requestedLimit = 30,
                                messageWindow =
                                    ChannelMessageWindow(
                                        schemaVersion = CHANNEL_MESSAGE_WINDOW_SCHEMA_VERSION,
                                        domain = CHANNEL_MESSAGE_WINDOW_DOMAIN,
                                        serverId = "server-1",
                                        scopeId = "channel-1",
                                        coveredAfterSeq = 6L,
                                        coveredThroughSeq = 8L,
                                        completeThroughLatest = true,
                                    ),
                            )
                        assertTrue(
                            dataSource.applyDurableLatestPageIfCurrent(
                                routeIdentity = routeIdentity,
                                context = context,
                                rawPage = rawLatest,
                            )
                        )
                        assertEquals(8L, sqlStore.readCursor(scopeKey)?.latestSeq)
                        assertTrue(RaftStoreThreading.isOnMainThread)
                    }

                    assertEquals(listOf(4L, 5L, 6L, 7L), store.state.value.payload.messages.mapNotNull { it.seq })
                    assertEquals(
                        emptyList(),
                        driver.mainThreadViolations.toList(),
                        "SharedThreadStore durable reads and writes must never touch SQLite on the main thread",
                    )
                    assertTrue(driver.offMainExecutions.get() > 0)
                } finally {
                    storeJob.cancelAndJoin()
                }
            }
        } finally {
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun sharedThreadStoreGenerationFenceDropsStaleOffloadedDurableRead() {
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-ui-main") }
        val mainDispatcher = raftSimulatedMainThreadDispatcherForTest(mainExecutor.asCoroutineDispatcher())
        try {
            runBlocking {
                val channel1ReadStarted = CompletableDeferred<Unit>()
                val releaseChannel1Read = CompletableDeferred<Unit>()
                val channel1RanOffMain = CompletableDeferred<Boolean>()
                val gatedReader =
                    object : ThreadDurableLastKnownReader {
                        override val supportsTimelineReads: Boolean = true

                        override suspend fun read(partition: DurablePartitionKey, channelId: SyncScopeId): ThreadDurableLastKnownFrame? = null

                        override suspend fun readTimeline(
                            partition: DurablePartitionKey,
                            channelId: SyncScopeId,
                            anchor: ThreadDurableTimelineAnchor,
                            touchUserAccess: Boolean,
                        ): ThreadDurableTimelinePage? {
                            if (channelId == "channel-1") {
                                channel1RanOffMain.complete(!RaftStoreThreading.isOnMainThread)
                                channel1ReadStarted.complete(Unit)
                                releaseChannel1Read.await()
                                return timelinePage("channel-1", 1L..3L)
                            }
                            return timelinePage("channel-2", 10L..12L)
                        }
                    }

                val repo =
                    SharedThreadStoreTestFakes.FakeConversationRepository(
                        threadResult = DataResult.Error(ScreenError(code = "offline", retryable = true)),
                    )
                val dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repo,
                        cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = gatedReader,
                        durableDbDispatcher = Dispatchers.Unconfined,
                    )
                val storeJob = SupervisorJob()
                val storeScope = CoroutineScope(mainDispatcher + storeJob)
                val store = SharedThreadStore(dataSource = dataSource, scope = storeScope)

                try {
                    withContext(mainDispatcher) {
                        store.dispatch(SharedThreadIntent.Start(basePayload("channel-1")))
                    }
                    withTimeout(5_000L) { channel1ReadStarted.await() }
                    assertTrue(channel1RanOffMain.await(), "durable read must run off the main thread")

                    // Switch to channel-2 while channel-1's offloaded SQLite read is still in flight.
                    withContext(mainDispatcher) {
                        store.accept(SharedThreadIntent.Start(basePayload("channel-2")))
                    }
                    releaseChannel1Read.complete(Unit)
                    delay(50L)

                    val shown = store.state.value.payload
                    assertEquals("channel-2", shown.sourceThreadId)
                    assertEquals(listOf(10L, 11L, 12L), shown.messages.mapNotNull { it.seq })
                } finally {
                    storeJob.cancelAndJoin()
                }
            }
        } finally {
            mainExecutor.shutdownNow()
        }
    }

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val dispatchCount = AtomicInteger(0)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchCount.incrementAndGet()
            delegate.dispatch(context, block)
        }
    }

    private class MainThreadAssertingSqlDriver(
        private val delegate: SqlDriver,
    ) : SqlDriver by delegate {
        val mainThreadViolations = CopyOnWriteArrayList<String>()
        val offMainExecutions = AtomicInteger(0)

        private fun checkNotOnMain(op: String, sql: String) {
            if (RaftStoreThreading.isOnMainThread) {
                mainThreadViolations += "$op: $sql"
            } else {
                offMainExecutions.incrementAndGet()
            }
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            checkNotOnMain("query", sql)
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            checkNotOnMain("execute", sql)
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun newTransaction(): QueryResult<Transacter.Transaction> {
            checkNotOnMain("transaction", "BEGIN")
            return delegate.newTransaction()
        }
    }

    private fun withAssertingDatabase(block: (RaftSqlDatabase, MainThreadAssertingSqlDriver) -> Unit) {
        val jdbc = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val driver = MainThreadAssertingSqlDriver(jdbc)
        try {
            RaftSqlDatabase.Schema.create(driver).value
            val database = RaftSqlDatabase(driver)
            driver.offMainExecutions.set(0)
            block(database, driver)
        } finally {
            driver.close()
        }
    }

    private fun enteredSnapshot(seqs: List<Long>): ThreadSnapshot {
        val channelId = ChannelId("channel-1")
        return ThreadSnapshot(
            conversation =
                ConversationSummary(
                    threadId = ThreadId("channel-1"),
                    channelId = channelId,
                    kind = ConversationKind.Channel,
                    name = "general",
                    joined = true,
                    permissions = ConversationPermissions(canRead = true, canSend = true),
                ),
            messages =
                seqs.map { seq ->
                    Message(
                        id = MessageId("m$seq"),
                        threadId = ThreadId("channel-1"),
                        channelId = channelId,
                        author =
                            MemberProfile(
                                id = MemberId("u-a"),
                                displayName = "Owner A",
                                handle = "owner-a",
                                kind = MemberKind.Human,
                                presence = Presence.Active,
                            ),
                        seq = seq,
                        timestampLabel = "2026-07-17T00:00:00.000Z",
                        body = "hello m$seq",
                    )
                },
            canLoadMoreBefore = false,
            canLoadMoreAfter = false,
            rawMessagePage =
                RawMessagePageWitness(
                    RawMessagePage(
                        messages = adjacentPageOf(*seqs.map { adjacentPageNode("m$it", it) }.toTypedArray()),
                        requestedLimit = 30,
                        messageWindow =
                            ChannelMessageWindow(
                                schemaVersion = CHANNEL_MESSAGE_WINDOW_SCHEMA_VERSION,
                                domain = CHANNEL_MESSAGE_WINDOW_DOMAIN,
                                serverId = "server-1",
                                scopeId = "channel-1",
                                coveredAfterSeq = seqs.first() - 1L,
                                coveredThroughSeq = seqs.last(),
                                completeThroughLatest = true,
                            ),
                    )
                ),
        )
    }

    private fun timelinePage(channelId: String, seqs: LongRange): ThreadDurableTimelinePage {
        val scope = SyncScopeKey(partition(), channelId, "channel")
        val envelopes = seqs.map { seq -> envelope(seq, channelId) }
        return ThreadDurableTimelinePage(
            scope = scope,
            envelopes = envelopes,
            cursor =
                PersistedCursor(
                    latestSeq = seqs.last,
                    oldestLoadedSeq = seqs.first,
                    newestLoadedSeq = seqs.last,
                    hasLoadedOldest = true,
                    hasLoadedNewest = true,
                    epoch = null,
                ),
            segments = emptyList(),
            hasOlderStored = false,
            hasNewerStored = false,
            reachesOldest = true,
            reachesHead = true,
            insideProvenSegment = true,
        )
    }

    private fun envelope(seq: Long, channelId: String = "channel-1"): CanonicalMessageEnvelopeV2 =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = "m$seq",
                    seq = seq,
                    senderType = "user",
                    senderId = "u-a",
                    content = "hello m$seq",
                    messageType = "chat",
                    createdAt = "2026-07-17T00:${((seq / 60) % 60).toString().padStart(2, '0')}:${(seq % 60).toString().padStart(2, '0')}.000Z",
                    senderName = "Owner A",
                ),
            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", channelId)),
        )

    private fun partition(): DurablePartitionKey =
        DurablePartitionKey(
            serverId = "server-1",
            principalId = "u-a",
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            environmentId = TestThreadEnvironmentId,
        )

    private val owner =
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
        )

    private fun basePayload(channelId: String): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = "shared-shell-thread-$channelId",
            title = channelId,
            sourceThreadId = channelId,
            status = "loading",
            canSend = true,
        )
}
