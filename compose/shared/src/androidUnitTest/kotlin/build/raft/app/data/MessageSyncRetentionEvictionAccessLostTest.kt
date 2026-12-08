@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.SharedThreadStoreTest
import build.raft.app.SharedThreadStoreTestFakes
import build.raft.app.TestThreadEnvironmentId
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
import build.raft.app.network.sync.CanonicalMessageV2RetentionPolicy
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.CanonicalMessageV2SnapshotFrame
import build.raft.app.network.sync.CanonicalMessageV2ThreadParent
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.app.network.sync.MessagePreviewSource
import build.raft.app.network.sync.MessageRefV2
import build.raft.app.network.sync.MessageSyncParentWatch
import build.raft.app.network.sync.MessageSyncScopeChangeEvent
import build.raft.app.network.sync.MessageSyncScopeChangeReason
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.ReplyMembershipV2
import build.raft.app.network.sync.ReplyScopeRefV2
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.shared.data.local.RaftDatabase
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.applyUnifiedScopeProjectionToPayload
import build.raft.messagesync.core.ScopeCoverageSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Regression tests for Hands 00147c5f:
 * 1. Local LRU/TTL/cap retention pruning emits [MessageSyncScopeChangeReason.RetentionPruned],
 *    NEVER [MessageSyncScopeChangeReason.ScopeEvicted] (reserved for authoritative access loss).
 * 2. Actively observed scopes (and the parent channel/DM of an actively observed reply thread) are
 *    pinned against local retention pruning (`thread_cap`, `scope_cap`, `ttl`, `fact_cap`, `byte_cap`).
 * 3. [SharedThreadStore] and [applyUnifiedScopeProjectionToPayload] preserve visible messages and
 *    keep `conversationAccessLost == false` / `channelAccessDenied == false` on `RetentionPruned`
 *    and `PartitionCleared`, while still kicking the user out on genuine `ScopeEvicted`.
 * 4. Opening a cached conversation from memory refreshes `lastUserAccessAtMs` off-main in SQLite.
 */
class MessageSyncRetentionEvictionAccessLostTest {
    private val env = TestThreadEnvironmentId
    private val serverA = "server-1"
    private val userA = "u-a"

    private fun partition(): DurablePartitionKey =
        DurablePartitionKey(
            environmentId = env,
            serverId = serverA,
            principalId = userA,
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
        )

    private fun ownerIdentity(): ThreadReplyCacheIdentitySnapshot =
        ThreadReplyCacheIdentitySnapshot(
            session =
                StoredAuthSession(
                    user = StoredAuthUser(id = userA, email = "$userA@example.test", displayName = "User A"),
                    accessToken = "access-$userA",
                    refreshToken = "refresh-$userA",
                    selectedServerId = serverA,
                ),
            environmentId = env,
            principalId = userA,
            serverId = serverA,
            authGeneration = 1L,
            selectionGeneration = 1L,
        )

    private fun withFreshDatabase(block: suspend (RaftSqlDatabase) -> Unit) {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            RaftDatabase.Schema.create(driver).value
            runBlocking { block(RaftSqlDatabase(driver)) }
        }
    }

    private fun channelEnvelope(
        channelId: String,
        id: String,
        seq: Long,
        content: String = "body $id",
        replyCount: Int = 0,
    ): CanonicalMessageEnvelopeV2 =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = id,
                    seq = seq,
                    senderType = "user",
                    senderId = userA,
                    content = content,
                    messageType = "chat",
                    createdAt = "2026-12-08T10:00:${(seq % 60).toString().padStart(2, '0')}.000Z",
                    senderName = "Owner A",
                    bodyRevision = "1",
                    replyCount = replyCount,
                ),
            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverA, channelId)),
        )

    private fun replyEnvelope(
        threadId: String,
        parentChannelId: String,
        parentMessageId: String,
        id: String,
        seq: Long,
        content: String = "reply $id",
    ): CanonicalMessageEnvelopeV2 =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = id,
                    seq = seq,
                    senderType = "user",
                    senderId = userA,
                    content = content,
                    messageType = "chat",
                    createdAt = "2026-12-08T11:00:${(seq % 60).toString().padStart(2, '0')}.000Z",
                    senderName = "Owner A",
                    bodyRevision = "1",
                ),
            context =
                CanonicalConversationContextV2.Thread(
                    replyScope = ReplyScopeRefV2(serverA, threadId),
                    parentTopLevelScope = TopLevelScopeRefV2.Channel(serverA, parentChannelId),
                    rootMessageRef = MessageRefV2(serverA, parentMessageId),
                ),
            replyMembership =
                ReplyMembershipV2(
                    root = MessageRefV2(serverA, parentMessageId),
                    parentScope = ReplyScopeRefV2(serverA, threadId),
                ),
        )

    private fun lastUserAccessAtMs(db: RaftSqlDatabase, scope: SyncScopeKey): Long? =
        db.queries.selectCanonicalScopeRetentionStats(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
        ).executeAsList()
            .firstOrNull { it.scopeKind == scope.scopeKind && it.scopeId == scope.scopeId }
            ?.lastUserAccessAtMs

    private suspend fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10L)
            }
        }
    }

    @Test
    fun localRetentionPruningEmitsRetentionPrunedNotScopeEvictedAcrossAllReasons() {
        val part = partition()

        // 1. thread_cap via applyCoverage
        withFreshDatabase { db ->
            var clock = 100L
            val logs = CopyOnWriteArrayList<String>()
            val store =
                SqlDelightCanonicalMessageV2Store(
                    database = db,
                    now = { clock },
                    retention = CanonicalMessageV2RetentionPolicy(maxThreadScopesPerPartition = 1),
                    logger = logs::add,
                )
            val busEvents = CopyOnWriteArrayList<MessageSyncScopeChangeEvent>()
            val job = SupervisorJob()
            val coro = CoroutineScope(Dispatchers.Unconfined + job)
            val collector =
                coro.launch(start = CoroutineStart.UNDISPATCHED) {
                    store.scopeInvalidationBus.events.collect { busEvents += it }
                }
            try {
                val parent = SyncScopeKey(part, "ch-1", "channel")
                val t1 = SyncScopeKey(part, "t-1", "thread")
                val t2 = SyncScopeKey(part, "t-2", "thread")
                val parentMeta1 = CanonicalMessageV2ThreadParent("channel", "ch-1", "m1")
                val parentMeta2 = CanonicalMessageV2ThreadParent("channel", "ch-1", "m2")
                store.applyCoverage(
                    scope = parent,
                    envelopes = listOf(channelEnvelope("ch-1", "m1", 1L), channelEnvelope("ch-1", "m2", 2L)),
                    coverage = CanonicalMessageV2Coverage(1L, 2L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = true,
                )
                clock = 200L
                store.applyCoverage(
                    scope = t1,
                    envelopes = listOf(replyEnvelope("t-1", "ch-1", "m1", "r1", 1L)),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = true,
                    threadParent = parentMeta1,
                )
                clock = 300L
                val result =
                    store.applyCoverage(
                        scope = t2,
                        envelopes = listOf(replyEnvelope("t-2", "ch-1", "m2", "r2", 1L)),
                        coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                        revAtRequest = 0L,
                        userDriven = true,
                        threadParent = parentMeta2,
                    )
                assertEquals(setOf(t1), result.evictedScopes)
                assertTrue(logs.any { "scope=t-1" in it && "reason=thread_cap" in it }, logs.toString())
                assertTrue(
                    busEvents.any { it.scopeId == "t-1" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                    "thread_cap must emit RetentionPruned: $busEvents",
                )
                assertTrue(
                    busEvents.none { it.reason == MessageSyncScopeChangeReason.ScopeEvicted },
                    "thread_cap must NEVER emit ScopeEvicted: $busEvents",
                )
            } finally {
                collector.cancel()
                job.cancelAndJoin()
            }
        }

        // 2. scope_cap (plus parent_evicted) via applyCoverage & applySnapshot & upsertPreviews
        withFreshDatabase { db ->
            var clock = 100L
            val logs = CopyOnWriteArrayList<String>()
            val store =
                SqlDelightCanonicalMessageV2Store(
                    database = db,
                    now = { clock },
                    retention = CanonicalMessageV2RetentionPolicy(maxScopesPerPartition = 1),
                    logger = logs::add,
                )
            val busEvents = CopyOnWriteArrayList<MessageSyncScopeChangeEvent>()
            val job = SupervisorJob()
            val coro = CoroutineScope(Dispatchers.Unconfined + job)
            val collector =
                coro.launch(start = CoroutineStart.UNDISPATCHED) {
                    store.scopeInvalidationBus.events.collect { busEvents += it }
                }
            try {
                val c1 = SyncScopeKey(part, "ch-1", "channel")
                val c2 = SyncScopeKey(part, "ch-2", "channel")
                val c3 = SyncScopeKey(part, "ch-3", "channel")
                val t1 = SyncScopeKey(part, "t-1", "thread")
                store.applyCoverage(
                    scope = c1,
                    envelopes = listOf(channelEnvelope("ch-1", "m1", 1L)),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = true,
                )
                store.applyCoverage(
                    scope = t1,
                    envelopes = listOf(replyEnvelope("t-1", "ch-1", "m1", "r1", 1L)),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = true,
                    threadParent = CanonicalMessageV2ThreadParent("channel", "ch-1", "m1"),
                )
                clock = 200L
                val covEvict =
                    store.applyCoverage(
                        scope = c2,
                        envelopes = listOf(channelEnvelope("ch-2", "m2", 1L)),
                        coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                        revAtRequest = 0L,
                        userDriven = true,
                    )
                assertEquals(setOf(c1, t1), covEvict.evictedScopes)
                assertTrue(logs.any { "scope=ch-1" in it && "reason=scope_cap" in it }, logs.toString())
                assertTrue(logs.any { "scope=t-1" in it && "reason=parent_evicted" in it }, logs.toString())

                clock = 300L
                val snapEvict =
                    store.applySnapshot(
                        CanonicalMessageV2SnapshotFrame(
                            scope = c3,
                            envelopes = listOf(channelEnvelope("ch-3", "m3", 1L)),
                            cursor = PersistedCursor(latestSeq = 1L, oldestLoadedSeq = 1L, newestLoadedSeq = 1L, hasLoadedOldest = true, hasLoadedNewest = true),
                        ),
                    )
                assertEquals(setOf(c2), snapEvict.evictedScopes)

                assertTrue(
                    busEvents.any { it.scopeId == "ch-1" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                    "scope_cap must emit RetentionPruned: $busEvents",
                )
                assertTrue(
                    busEvents.any { it.scopeId == "t-1" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                    "parent_evicted must emit RetentionPruned: $busEvents",
                )
                assertTrue(
                    busEvents.any { it.scopeId == "ch-2" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                    "applySnapshot retention must emit RetentionPruned: $busEvents",
                )
                assertTrue(
                    busEvents.none { it.reason == MessageSyncScopeChangeReason.ScopeEvicted },
                    "local retention must NEVER emit ScopeEvicted: $busEvents",
                )

                // Authoritative clearScope and reconcileServerVisibleScopes MUST still emit ScopeEvicted.
                store.clearScope(c3)
                assertTrue(
                    busEvents.any { it.scopeId == "ch-3" && it.reason == MessageSyncScopeChangeReason.ScopeEvicted },
                    "explicit clearScope must still emit ScopeEvicted: $busEvents",
                )

                clock = 400L
                val c4 = SyncScopeKey(part, "ch-4", "channel")
                store.applyCoverage(
                    scope = c4,
                    envelopes = listOf(channelEnvelope("ch-4", "m4", 1L)),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = true,
                )
                store.reconcileServerVisibleScopes(part, authoritativeVisibleScopeIds = emptySet())
                assertTrue(
                    busEvents.any { it.scopeId == "ch-4" && it.reason == MessageSyncScopeChangeReason.ScopeEvicted },
                    "reconcileServerVisibleScopes must still emit ScopeEvicted: $busEvents",
                )
            } finally {
                collector.cancel()
                job.cancelAndJoin()
            }
        }

        // 3. ttl, fact_cap, and byte_cap (plus preview-triggered retention) emit RetentionPruned, NOT ScopeEvicted
        withFreshDatabase { db ->
            var clock = 100L
            val logs = CopyOnWriteArrayList<String>()
            val store =
                SqlDelightCanonicalMessageV2Store(
                    database = db,
                    now = { clock },
                    retention =
                        CanonicalMessageV2RetentionPolicy(
                            maxFactsPerScope = 2,
                            scopeTtlMs = 1_000L,
                            maxFactsPerPartition = 2L,
                        ),
                    logger = logs::add,
                )
            val busEvents = CopyOnWriteArrayList<MessageSyncScopeChangeEvent>()
            val job = SupervisorJob()
            val coro = CoroutineScope(Dispatchers.Unconfined + job)
            val collector =
                coro.launch(start = CoroutineStart.UNDISPATCHED) {
                    store.scopeInvalidationBus.events.collect { busEvents += it }
                }
            try {
                val cTtl = SyncScopeKey(part, "ch-ttl", "channel")
                val cFact1 = SyncScopeKey(part, "ch-fact-1", "channel")
                val cFact2 = SyncScopeKey(part, "ch-fact-2", "channel")
                store.applyCoverage(
                    scope = cTtl,
                    envelopes = listOf(channelEnvelope("ch-ttl", "m1", 1L)),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = true,
                )
                clock = 5_000L
                val ttlRes =
                    store.applyCoverage(
                        scope = cFact1,
                        envelopes = listOf(channelEnvelope("ch-fact-1", "m2", 1L), channelEnvelope("ch-fact-1", "m3", 2L)),
                        coverage = CanonicalMessageV2Coverage(1L, 2L, true, true, CanonicalMessageV2SegmentSource.Latest),
                        revAtRequest = 0L,
                        userDriven = true,
                    )
                assertEquals(setOf(cTtl), ttlRes.evictedScopes)
                assertTrue(logs.any { "scope=ch-ttl" in it && "reason=ttl" in it }, logs.toString())

                clock = 5_100L
                val factRes =
                    store.applyCoverage(
                        scope = cFact2,
                        envelopes = listOf(channelEnvelope("ch-fact-2", "m4", 1L), channelEnvelope("ch-fact-2", "m5", 2L)),
                        coverage = CanonicalMessageV2Coverage(1L, 2L, true, true, CanonicalMessageV2SegmentSource.Latest),
                        revAtRequest = 0L,
                        userDriven = true,
                    )
                assertEquals(setOf(cFact1), factRes.evictedScopes)
                assertTrue(logs.any { "scope=ch-fact-1" in it && "reason=fact_cap" in it }, logs.toString())

                // Trigger ttl via upsertPreviews
                clock = 10_000L
                val previewWrite =
                    store.upsertPreviews(
                        scope = SyncScopeKey(part, "ch-preview", "channel"),
                        previews =
                            listOf(
                                MessagePreviewRecord(
                                    id = "p1",
                                    content = "preview",
                                    source = MessagePreviewSource.ActivityReply,
                                    writtenAtMs = clock,
                                ),
                            ),
                    )
                assertEquals(setOf(cFact2), previewWrite.evictedScopes)
                assertTrue(
                    busEvents.any { it.scopeId == "ch-ttl" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                )
                assertTrue(
                    busEvents.any { it.scopeId == "ch-fact-1" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                )
                assertTrue(
                    busEvents.any { it.scopeId == "ch-fact-2" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                )
                assertTrue(
                    busEvents.none { it.reason == MessageSyncScopeChangeReason.ScopeEvicted },
                    "ttl/fact_cap/preview pruning must NEVER emit ScopeEvicted: $busEvents",
                )
            } finally {
                collector.cancel()
                job.cancelAndJoin()
            }
        }

        // 4. byte_cap emits RetentionPruned, NOT ScopeEvicted
        withFreshDatabase { db ->
            var clock = 100L
            val logs = CopyOnWriteArrayList<String>()
            val store =
                SqlDelightCanonicalMessageV2Store(
                    database = db,
                    now = { clock },
                    retention = CanonicalMessageV2RetentionPolicy(maxBytesPerPartition = 1_500.0),
                    logger = logs::add,
                )
            val busEvents = CopyOnWriteArrayList<MessageSyncScopeChangeEvent>()
            val job = SupervisorJob()
            val coro = CoroutineScope(Dispatchers.Unconfined + job)
            val collector =
                coro.launch(start = CoroutineStart.UNDISPATCHED) {
                    store.scopeInvalidationBus.events.collect { busEvents += it }
                }
            try {
                val c1 = SyncScopeKey(part, "ch-big-1", "channel")
                val c2 = SyncScopeKey(part, "ch-big-2", "channel")
                store.applyCoverage(
                    scope = c1,
                    envelopes = listOf(channelEnvelope("ch-big-1", "mb1", 1L, content = "x".repeat(700))),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = true,
                )
                clock = 200L
                val byteRes =
                    store.applyCoverage(
                        scope = c2,
                        envelopes = listOf(channelEnvelope("ch-big-2", "mb2", 1L, content = "y".repeat(700))),
                        coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                        revAtRequest = 0L,
                        userDriven = true,
                    )
                assertEquals(setOf(c1), byteRes.evictedScopes)
                assertTrue(logs.any { "scope=ch-big-1" in it && "reason=byte_cap" in it }, logs.toString())
                assertTrue(
                    busEvents.any { it.scopeId == "ch-big-1" && it.reason == MessageSyncScopeChangeReason.RetentionPruned },
                )
                assertTrue(
                    busEvents.none { it.reason == MessageSyncScopeChangeReason.ScopeEvicted },
                    "byte_cap must NEVER emit ScopeEvicted: $busEvents",
                )
            } finally {
                collector.cancel()
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun activelyObservedThreadAndParentChannelArePinnedAgainstRetentionPruning() = withFreshDatabase { db ->
        var clock = 100L
        val logs = CopyOnWriteArrayList<String>()
        val store =
            SqlDelightCanonicalMessageV2Store(
                database = db,
                now = { clock },
                retention =
                    CanonicalMessageV2RetentionPolicy(
                        maxScopesPerPartition = 1,
                        maxThreadScopesPerPartition = 1,
                        scopeTtlMs = 1_000L,
                    ),
                logger = logs::add,
            )
        val engine =
            CanonicalMessageV2GenerationEngine(
                coordinator = CanonicalMessageV2BaselineCoordinator(),
                store = store,
                snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
            )
        val part = partition()
        val parentScope = SyncScopeKey(part, "ch-parent", "channel")
        val openThread = SyncScopeKey(part, "t-open", "thread")
        val otherChannel = SyncScopeKey(part, "ch-other", "channel")
        val bgThread1 = SyncScopeKey(part, "t-bg-1", "thread")
        val bgThread2 = SyncScopeKey(part, "t-bg-2", "thread")

        // Seed parent channel and open thread at t=100 (oldest, never accessed by user).
        store.applyCoverage(
            scope = parentScope,
            envelopes = listOf(channelEnvelope("ch-parent", "m-parent", 1L)),
            coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = false,
        )
        store.applyCoverage(
            scope = openThread,
            envelopes = listOf(replyEnvelope("t-open", "ch-parent", "m-parent", "r-open", 1L)),
            coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = false,
            threadParent = CanonicalMessageV2ThreadParent("channel", "ch-parent", "m-parent"),
        )
        assertTrue(store.restore(parentScope).envelopes.isNotEmpty(), "parentScope must be stored before observation starts")
        assertTrue(store.restore(openThread).envelopes.isNotEmpty(), "openThread must be stored before observation starts")

        val job = SupervisorJob()
        val coro = CoroutineScope(Dispatchers.Default + job)
        val observer = engine.createScopeObserver(defaultDbDispatcher = Dispatchers.Unconfined)
        val obsJob =
            coro.launch(start = CoroutineStart.UNDISPATCHED) {
                observer.observeConversationProjection(
                    partition = part,
                    scopeId = "t-open",
                    allowedScopeKinds = setOf("thread"),
                    fallbackScopeKind = "thread",
                    unifiedMessageStoreEnabled = true,
                    parentWatch = MessageSyncParentWatch(parentChannelId = "ch-parent", parentMessageId = "m-parent"),
                    emitInitialSnapshot = false,
                ).collect {}
            }
        try {
            assertTrue(store.scopeInvalidationBus.isScopeActivelyObserved(openThread))
            assertTrue(store.scopeInvalidationBus.isScopeActivelyObserved(parentScope))

            // Advance past TTL and run background resume writes that exceed scope_cap and thread_cap.
            clock = 5_000L
            val bgParentWrite =
                store.applyCoverage(
                    scope = otherChannel,
                    envelopes = listOf(channelEnvelope("ch-other", "m-other", 1L)),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = false,
                )
            // parentScope is pinned (cap=1), so otherChannel is evicted instead of parentScope!
            assertFalse(parentScope in bgParentWrite.evictedScopes, "pinned parent channel must not be evicted")
            assertFalse(openThread in bgParentWrite.evictedScopes, "pinned open thread must not be evicted")
            assertNotNull(store.readCursor(parentScope))
            assertNotNull(store.readCursor(openThread))

            clock = 5_100L
            val bgThreadWrite1 =
                store.applyCoverage(
                    scope = bgThread1,
                    envelopes = listOf(replyEnvelope("t-bg-1", "ch-parent", "m-parent", "r-bg-1", 1L)),
                    coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = false,
                    threadParent = CanonicalMessageV2ThreadParent("channel", "ch-parent", "m-parent"),
                )
            assertFalse(openThread in bgThreadWrite1.evictedScopes, "pinned open thread must survive thread_cap")
            assertTrue(bgThread1 in bgThreadWrite1.evictedScopes, "unpinned background thread yields budget to pinned open thread")
            assertNotNull(store.readCursor(openThread))
            assertNotNull(store.readCursor(parentScope))
        } finally {
            obsJob.cancelAndJoin()
        }

        // Once the observer closes, pinning releases immediately and normal TTL/thread_cap resumes.
        assertFalse(store.scopeInvalidationBus.isScopeActivelyObserved(openThread))
        assertFalse(store.scopeInvalidationBus.isScopeActivelyObserved(parentScope))

        // Also verify pinning works via SQLite header parent lookup even without parentWatch.
        val headerOnlyObsJob =
            coro.launch(start = CoroutineStart.UNDISPATCHED) {
                observer.observeScopeProjection(
                    scope = openThread,
                    unifiedMessageStoreEnabled = true,
                    emitInitialSnapshot = false,
                ).collect {}
            }
        try {
            clock = 6_000L
            val bgWrite =
                store.applyCoverage(
                    scope = otherChannel,
                    envelopes = listOf(channelEnvelope("ch-other", "m-other-2", 2L)),
                    coverage = CanonicalMessageV2Coverage(2L, 2L, true, true, CanonicalMessageV2SegmentSource.Latest),
                    revAtRequest = 0L,
                    userDriven = false,
                )
            assertFalse(parentScope in bgWrite.evictedScopes, "parent of pinned thread must stay pinned even without parentWatch")
            assertFalse(openThread in bgWrite.evictedScopes)
        } finally {
            headerOnlyObsJob.cancelAndJoin()
            job.cancelAndJoin()
        }

        // With no active observer, background write at t=7000 prunes stale openThread by ttl/thread_cap.
        clock = 7_000L
        val afterClose =
            store.applyCoverage(
                scope = bgThread2,
                envelopes = listOf(replyEnvelope("t-bg-2", "ch-parent", "m-parent", "r-bg-2", 1L)),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
                threadParent = CanonicalMessageV2ThreadParent("channel", "ch-parent", "m-parent"),
            )
        assertTrue(openThread in afterClose.evictedScopes, "unobserved stale thread should now prune normally")
        assertNull(store.readCursor(openThread))
    }

    @Test
    fun activelyObservedScopesArePinnedAgainstFactCapAndByteCapPruning() {
        val part = partition()
        val parentScope = SyncScopeKey(part, "ch-parent", "channel")
        val openThread = SyncScopeKey(part, "t-open", "thread")
        val bgThread = SyncScopeKey(part, "t-bg", "thread")
        val otherChannel = SyncScopeKey(part, "ch-other", "channel")

        suspend fun verifyPinnedUnderPressure(
            store: SqlDelightCanonicalMessageV2Store,
            logs: CopyOnWriteArrayList<String>,
            expectedReason: String,
            setClock: (Long) -> Unit,
        ) {
            assertTrue(store.restore(parentScope).envelopes.isNotEmpty(), "parentScope must be stored before observation starts")
            assertTrue(store.restore(openThread).envelopes.isNotEmpty(), "openThread must be stored before observation starts")
            val engine =
                CanonicalMessageV2GenerationEngine(
                    coordinator = CanonicalMessageV2BaselineCoordinator(),
                    store = store,
                    snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
                )
            val job = SupervisorJob()
            val coro = CoroutineScope(Dispatchers.Default + job)
            val observer = engine.createScopeObserver(defaultDbDispatcher = Dispatchers.Unconfined)
            val obsJob =
                coro.launch(start = CoroutineStart.UNDISPATCHED) {
                    observer.observeScopeProjection(
                        scope = openThread,
                        unifiedMessageStoreEnabled = true,
                        emitInitialSnapshot = false,
                    ).collect {}
                }
            try {
                setClock(200L)
                val threadPressure =
                    store.applyCoverage(
                        scope = bgThread,
                        envelopes = listOf(replyEnvelope("t-bg", "ch-parent", "m-parent", "r-bg", 1L, content = "b".repeat(1_000))),
                        coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                        revAtRequest = 0L,
                        userDriven = true,
                        threadParent = CanonicalMessageV2ThreadParent("channel", "ch-parent", "m-parent"),
                    )
                assertFalse(openThread in threadPressure.evictedScopes, "pinned thread must survive $expectedReason")
                assertFalse(parentScope in threadPressure.evictedScopes, "pinned thread's parent must survive $expectedReason")
                assertTrue(bgThread in threadPressure.evictedScopes, "unpinned thread relieves $expectedReason instead")
                assertTrue(
                    logs.any { "scope=t-bg" in it && "reason=$expectedReason" in it },
                    "expected $expectedReason eviction for bgThread, logs=$logs",
                )

                setClock(300L)
                val channelPressure =
                    store.applyCoverage(
                        scope = otherChannel,
                        envelopes = listOf(channelEnvelope("ch-other", "m-other", 1L, content = "o".repeat(1_000))),
                        coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                        revAtRequest = 0L,
                        userDriven = true,
                    )
                assertFalse(openThread in channelPressure.evictedScopes, "pinned thread must survive top-level $expectedReason")
                assertFalse(parentScope in channelPressure.evictedScopes, "pinned parent must survive top-level $expectedReason")
                assertTrue(otherChannel in channelPressure.evictedScopes, "unpinned channel relieves $expectedReason instead")
                assertTrue(
                    logs.any { "scope=ch-other" in it && "reason=$expectedReason" in it },
                    "expected $expectedReason eviction for otherChannel, logs=$logs",
                )
            } finally {
                obsJob.cancelAndJoin()
                job.cancelAndJoin()
            }
        }

        // 1. Pure fact_cap pressure
        withFreshDatabase { db ->
            var clock = 100L
            val logs = CopyOnWriteArrayList<String>()
            val store =
                SqlDelightCanonicalMessageV2Store(
                    database = db,
                    now = { clock },
                    retention =
                        CanonicalMessageV2RetentionPolicy(
                            maxFactsPerScope = 2,
                            maxScopesPerPartition = 10,
                            maxThreadScopesPerPartition = 10,
                            maxFactsPerPartition = 2L,
                            maxBytesPerPartition = 10_000_000.0,
                        ),
                    logger = logs::add,
                )
            store.applyCoverage(
                scope = parentScope,
                envelopes = listOf(channelEnvelope("ch-parent", "m-parent", 1L, content = "p".repeat(1_000))),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = false,
            )
            store.applyCoverage(
                scope = openThread,
                envelopes = listOf(replyEnvelope("t-open", "ch-parent", "m-parent", "r-open", 1L, content = "r".repeat(1_000))),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = false,
                threadParent = CanonicalMessageV2ThreadParent("channel", "ch-parent", "m-parent"),
            )
            verifyPinnedUnderPressure(store = store, logs = logs, expectedReason = "fact_cap", setClock = { clock = it })
        }

        // 2. Pure byte_cap pressure (budget derived from exact stored SQLite byteCount so setup never self-evicts)
        withFreshDatabase { db ->
            var clock = 100L
            val seedStore = SqlDelightCanonicalMessageV2Store(database = db, now = { clock })
            seedStore.applyCoverage(
                scope = parentScope,
                envelopes = listOf(channelEnvelope("ch-parent", "m-parent", 1L, content = "p".repeat(1_000))),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = false,
            )
            seedStore.applyCoverage(
                scope = openThread,
                envelopes = listOf(replyEnvelope("t-open", "ch-parent", "m-parent", "r-open", 1L, content = "r".repeat(1_000))),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = false,
                threadParent = CanonicalMessageV2ThreadParent("channel", "ch-parent", "m-parent"),
            )
            val initialBytes =
                db.queries.selectCanonicalScopeRetentionStats(
                    environmentId = part.environmentId,
                    serverId = part.serverId,
                    principalId = part.principalId,
                    consumerId = part.consumerId,
                ).executeAsList().sumOf { it.byteCount }
            assertTrue(initialBytes > 2_000.0, "expected seeded SQLite byte count > 2000, got $initialBytes")

            val logs = CopyOnWriteArrayList<String>()
            val store =
                SqlDelightCanonicalMessageV2Store(
                    database = db,
                    now = { clock },
                    retention =
                        CanonicalMessageV2RetentionPolicy(
                            maxFactsPerScope = 10,
                            maxScopesPerPartition = 10,
                            maxThreadScopesPerPartition = 10,
                            maxFactsPerPartition = 100L,
                            maxBytesPerPartition = initialBytes + 200.0,
                        ),
                    logger = logs::add,
                )
            verifyPinnedUnderPressure(store = store, logs = logs, expectedReason = "byte_cap", setClock = { clock = it })
        }
    }

    @Test
    fun sharedThreadStorePreservesVisibleThreadOnRetentionPrunedAndKicksOnlyOnGenuineScopeEvicted() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val parentScope = SyncScopeKey(part, "channel-1", "channel")
        val threadScope = SyncScopeKey(part, "thread-1", "thread")
        val threadParent = CanonicalMessageV2ThreadParent("channel", "channel-1", "m-parent")

        store.applyCoverage(
            scope = parentScope,
            envelopes = listOf(channelEnvelope("channel-1", "m-parent", 10L, content = "Original parent", replyCount = 2)),
            coverage = CanonicalMessageV2Coverage(10L, 10L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = threadScope,
            envelopes =
                listOf(
                    replyEnvelope("thread-1", "channel-1", "m-parent", "r1", 1L, content = "Reply 1"),
                    replyEnvelope("thread-1", "channel-1", "m-parent", "r2", 2L, content = "Reply 2"),
                ),
            coverage = CanonicalMessageV2Coverage(1L, 2L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
            threadParent = threadParent,
        )

        val owner = ownerIdentity()
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        val logs = CopyOnWriteArrayList<String>()
        val repo =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Error(ScreenError(code = "offline", retryable = true)),
            )
        val job = SupervisorJob()
        val coro = CoroutineScope(Dispatchers.Default + job)
        val threadStore =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repo,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = reader,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        diagnosticsLogger = logs::add,
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = coro,
                diagnosticsLogger = logs::add,
            )

        try {
            val routePayload =
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    instanceId = "thread-1",
                    title = "Thread",
                    sourceThreadId = "thread-1",
                    streamChannelId = "thread-1",
                    parentChannelId = "channel-1",
                    parentMessageId = "m-parent",
                    originParentMessageId = "m-parent",
                    originStatus = "loading",
                    status = "loading",
                )
            threadStore.accept(SharedThreadIntent.Start(routePayload))
            assertEquals(listOf("r1", "r2"), threadStore.state.value.payload.messages.map { it.id })
            assertEquals("Original parent", threadStore.state.value.payload.originMessage?.body)
            assertFalse(threadStore.state.value.conversationAccessLost)
            assertFalse(threadStore.state.value.channelAccessDenied)

            // 1. Direct projection helper guard: RetentionPruned and PartitionCleared return exact currentPayload.
            val currentPayload = threadStore.state.value.payload
            val emptyCoverage =
                ScopeCoverageSummary(
                    reachesOldest = false,
                    headAtVerify = false,
                    highestCoveredSeq = null,
                    lowestCoveredSeq = null,
                    hasOlderGap = false,
                    hasNewerGap = false,
                    segmentCount = 0,
                    hasLocalCoverage = false,
                )
            assertSame(
                currentPayload,
                applyUnifiedScopeProjectionToPayload(
                    currentPayload = currentPayload,
                    projection =
                        UnifiedScopeProjection(
                            scope = threadScope,
                            canonicalEnvelopes = emptyList(),
                            coverageSummary = emptyCoverage,
                            evicted = true,
                            lastChangeReason = MessageSyncScopeChangeReason.RetentionPruned,
                        ),
                    currentUserId = userA,
                ),
            )
            assertSame(
                currentPayload,
                applyUnifiedScopeProjectionToPayload(
                    currentPayload = currentPayload,
                    projection =
                        UnifiedScopeProjection(
                            scope = threadScope,
                            canonicalEnvelopes = emptyList(),
                            coverageSummary = emptyCoverage,
                            evicted = true,
                            lastChangeReason = MessageSyncScopeChangeReason.PartitionCleared,
                        ),
                    currentUserId = userA,
                ),
            )

            // 2. Reactive bus emits RetentionPruned for open thread: visible UI stays intact, NO access-lost kick!
            store.scopeInvalidationBus.emit(
                partition = part,
                scopeKind = "thread",
                scopeId = "thread-1",
                reason = MessageSyncScopeChangeReason.RetentionPruned,
            )
            awaitCondition {
                logs.any { "unified_scope_observer_retention_pruned" in it && "reason=RetentionPruned" in it }
            }
            assertEquals(listOf("r1", "r2"), threadStore.state.value.payload.messages.map { it.id })
            assertEquals("Original parent", threadStore.state.value.payload.originMessage?.body)
            assertFalse(threadStore.state.value.conversationAccessLost)
            assertFalse(threadStore.state.value.channelAccessDenied)

            // 3. Reactive bus emits PartitionCleared: visible UI stays intact, NO access-lost kick!
            store.scopeInvalidationBus.emit(
                partition = part,
                scopeKind = null,
                scopeId = null,
                reason = MessageSyncScopeChangeReason.PartitionCleared,
            )
            awaitCondition {
                logs.any { "unified_scope_observer_retention_pruned" in it && "reason=PartitionCleared" in it }
            }
            assertEquals(listOf("r1", "r2"), threadStore.state.value.payload.messages.map { it.id })
            assertFalse(threadStore.state.value.conversationAccessLost)
            assertFalse(threadStore.state.value.channelAccessDenied)

            // 4. Genuine authoritative ScopeEvicted (e.g. server access revoked) still clears and flags access lost!
            store.clearScope(threadScope)
            awaitCondition {
                threadStore.state.value.conversationAccessLost &&
                    threadStore.state.value.channelAccessDenied &&
                    threadStore.state.value.payload.messages.isEmpty()
            }
        } finally {
            threadStore.clear()
            job.cancelAndJoin()
        }
    }

    @Test
    fun sharedThreadStoreMemoryCacheOpenRefreshesLastUserAccessAtMs() = withFreshDatabase { db ->
        var clock = 100L
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { clock })
        val part = partition()
        val parentScope = SyncScopeKey(part, "channel-1", "channel")
        val threadScope = SyncScopeKey(part, "thread-1", "thread")
        val threadParent = CanonicalMessageV2ThreadParent("channel", "channel-1", "m-parent")

        // Seed parent and thread via background prewarm (userDriven = false -> lastUserAccessAtMs == null).
        store.applyCoverage(
            scope = parentScope,
            envelopes = listOf(channelEnvelope("channel-1", "m-parent", 10L, content = "Parent body", replyCount = 1)),
            coverage = CanonicalMessageV2Coverage(10L, 10L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = false,
        )
        store.applyCoverage(
            scope = threadScope,
            envelopes = listOf(replyEnvelope("thread-1", "channel-1", "m-parent", "r1", 1L, content = "Reply 1")),
            coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = false,
            threadParent = threadParent,
        )
        assertNull(lastUserAccessAtMs(db, threadScope))
        assertNull(lastUserAccessAtMs(db, parentScope))

        val owner = ownerIdentity()
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        val cid = ChannelId("thread-1")
        val replySnapshot =
            ThreadSnapshot(
                conversation =
                    ConversationSummary(
                        threadId = ThreadId("thread-1"),
                        channelId = cid,
                        kind = ConversationKind.Thread,
                        name = "Thread",
                        joined = true,
                        permissions = ConversationPermissions(canRead = true, canSend = true),
                    ),
                messages =
                    listOf(
                        Message(
                            id = MessageId("r1"),
                            threadId = ThreadId("thread-1"),
                            channelId = cid,
                            author =
                                MemberProfile(
                                    id = MemberId(userA),
                                    displayName = "Owner A",
                                    handle = "owner-a",
                                    kind = MemberKind.Human,
                                    presence = Presence.Active,
                                ),
                            seq = 1L,
                            timestampLabel = "2026-12-08T11:00:01.000Z",
                            body = "Reply 1",
                        ),
                    ),
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
            )
        val logs = CopyOnWriteArrayList<String>()
        val repo = SharedThreadStoreTestFakes.FakeConversationRepository(threadResult = DataResult.Content(replySnapshot))
        val dataSource =
            SharedThreadDataSource(
                networkApi = SharedThreadStoreTest.FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                conversationRepository = repo,
                cacheEnvironmentIdProvider = { env },
                replyCacheIdentityAuthority = { owner },
                durableLastKnownReader = reader,
                durableDbDispatcher = Dispatchers.Unconfined,
                diagnosticsLogger = logs::add,
                isUnifiedMessageStoreEnabled = { true },
            )

        val routePayload =
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                instanceId = "thread-1",
                title = "Thread",
                sourceThreadId = "thread-1",
                streamChannelId = "thread-1",
                parentChannelId = "channel-1",
                parentMessageId = "m-parent",
                originParentMessageId = "m-parent",
                originStatus = "loading",
                status = "loading",
            )

        val job = SupervisorJob()
        val coro = CoroutineScope(Dispatchers.Default + job)
        val firstOpen = SharedThreadStore(dataSource = dataSource, scope = coro, diagnosticsLogger = logs::add)
        try {
            // First open populates in-memory cache on dataSource and touches access at t=100.
            firstOpen.accept(SharedThreadIntent.Start(routePayload))
            awaitCondition { lastUserAccessAtMs(db, threadScope) == 100L }
            firstOpen.clear()

            // Re-opening from hot memory cache at t=50_000 (while offline so no network write occurs)
            // skips durableLastKnownResultIfCurrent, yet must still bump lastUserAccessAtMs for BOTH
            // the thread and its parent channel!
            logs.clear()
            repo.threadResult = DataResult.Error(ScreenError(code = "offline", retryable = true))
            clock = 50_000L
            val cachedReopen = SharedThreadStore(dataSource = dataSource, scope = coro, diagnosticsLogger = logs::add)
            try {
                cachedReopen.accept(SharedThreadIntent.Start(routePayload))
                awaitCondition {
                    lastUserAccessAtMs(db, threadScope) == 50_000L &&
                        lastUserAccessAtMs(db, parentScope) == 50_000L
                }
                assertTrue(
                    logs.any { "thread_start threadId=thread-1 cachedMemory=true durableLastKnown=false" in it },
                    "expected hot memory-cache open without durable read: $logs",
                )
            } finally {
                cachedReopen.clear()
            }
        } finally {
            job.cancelAndJoin()
        }
    }
}
