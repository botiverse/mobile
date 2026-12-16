@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.SharedThreadReplyCountFact
import build.raft.app.SharedThreadStoreTest
import build.raft.app.SharedThreadStoreTestFakes
import build.raft.app.TestThreadEnvironmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ConversationSummary
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.Presence
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2Coverage
import build.raft.app.network.sync.CanonicalMessageV2DurableLastKnownReader
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.CanonicalMessageV2ThreadParent
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.app.network.sync.MessagePreviewSource
import build.raft.app.network.sync.MessageRefV2
import build.raft.app.network.sync.MessageSyncScopeChangeEvent
import build.raft.app.network.sync.MessageSyncScopeChangeReason
import build.raft.app.network.sync.RaftInMemoryThreadReplyWindowStorage
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyMembershipV2
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ReplyScopeRefV2
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope
import build.raft.app.network.sync.ThreadRepliesSyncWindowProducer
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.shared.data.local.RaftDatabase
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.threadInlineReplyPresentation
import build.raft.app.thread.toThreadReplyMetadata
import kotlinx.coroutines.CompletableDeferred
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * Unified Message Sync Engine Phase 2a (RFC v9) end-to-end verification against real in-memory
 * SQLite and [SharedThreadStore]:
 * 1. Reactive scope invalidation bus emissions for canonical writes, preview writes, viewer
 *    `hiddenForMe` overlays, tombstones, scope eviction, partition clear, and burst coalescing.
 * 2. Strict `(environmentId, serverId, principalId, consumerId)` cross-partition isolation and
 *    provenance-change emission cutoff.
 * 3. [SharedThreadStore] reactive projection when `mobile_unified_message_store_v0` is ON
 *    (out-of-band reply/parent edits, tombstones, `hiddenForMe`, and scope eviction) vs completely
 *    inert when flag OFF.
 * 4. Gap-driven `loadOlder`, `loadNewer`, and anchor jump short-circuiting via `:message-sync-core`'s
 *    `planScopeGapFetch` when local segments prove coverage vs network fetch on real gaps,
 *    `historyLimited`, or pending newer hints.
 */
class MessageSyncEnginePhase2aTest {
    private val env = TestThreadEnvironmentId
    private val serverA = "server-1"
    private val serverB = "server-2"
    private val userA = "u-a"
    private val userB = "u-b"

    private fun partition(principal: String = userA, server: String = serverA): DurablePartitionKey =
        DurablePartitionKey(
            environmentId = env,
            serverId = server,
            principalId = principal,
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
        )

    private fun ownerIdentity(principal: String = userA, server: String = serverA): ThreadReplyCacheIdentitySnapshot =
        ThreadReplyCacheIdentitySnapshot(
            session =
                StoredAuthSession(
                    user = StoredAuthUser(id = principal, email = "$principal@example.test", displayName = "User $principal"),
                    accessToken = "access-$principal",
                    refreshToken = "refresh-$principal",
                    selectedServerId = server,
                ),
            environmentId = env,
            principalId = principal,
            serverId = server,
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
        channelId: String = "channel-1",
        serverId: String = serverA,
        id: String,
        seq: Long,
        content: String = "body $id",
        bodyRevision: String? = "1",
        editedAt: String? = null,
        deletedAt: String? = null,
        replyCount: Int = 0,
        childReplyScope: ReplyScopeRefV2? = null,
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
                    createdAt = "2026-12-03T10:${((seq / 60) % 60).toString().padStart(2, '0')}:${(seq % 60).toString().padStart(2, '0')}.000Z",
                    senderName = "Owner A",
                    bodyRevision = bodyRevision,
                    editedAt = editedAt,
                    deletedAt = deletedAt,
                    replyCount = replyCount,
                ),
            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverId, channelId)),
            childReplyScope = childReplyScope,
        )

    private fun replyEnvelope(
        threadId: String = "thread-1",
        parentChannelId: String = "channel-1",
        parentMessageId: String = "m-parent",
        serverId: String = serverA,
        id: String,
        seq: Long,
        content: String = "reply $id",
        bodyRevision: String? = "1",
        editedAt: String? = null,
        deletedAt: String? = null,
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
                    createdAt = "2026-12-03T11:${((seq / 60) % 60).toString().padStart(2, '0')}:${(seq % 60).toString().padStart(2, '0')}.000Z",
                    senderName = "Owner A",
                    bodyRevision = bodyRevision,
                    editedAt = editedAt,
                    deletedAt = deletedAt,
                ),
            context =
                CanonicalConversationContextV2.Thread(
                    replyScope = ReplyScopeRefV2(serverId, threadId),
                    parentTopLevelScope = TopLevelScopeRefV2.Channel(serverId, parentChannelId),
                    rootMessageRef = MessageRefV2(serverId, parentMessageId),
                ),
            replyMembership =
                ReplyMembershipV2(
                    root = MessageRefV2(serverId, parentMessageId),
                    parentScope = ReplyScopeRefV2(serverId, threadId),
                ),
        )

    private fun channelSnapshot(
        channelId: String = "channel-1",
        seqs: List<Long>,
        canLoadMoreBefore: Boolean = true,
        canLoadMoreAfter: Boolean = false,
        idPrefix: String = "m",
    ): ThreadSnapshot {
        val cid = ChannelId(channelId)
        return ThreadSnapshot(
            conversation =
                ConversationSummary(
                    threadId = ThreadId(channelId),
                    channelId = cid,
                    kind = ConversationKind.Channel,
                    name = "general",
                    joined = true,
                    permissions = ConversationPermissions(canRead = true, canSend = true),
                ),
            messages =
                seqs.map { seq ->
                    Message(
                        id = MessageId("$idPrefix$seq"),
                        threadId = ThreadId(channelId),
                        channelId = cid,
                        author =
                            MemberProfile(
                                id = MemberId(userA),
                                displayName = "Owner A",
                                handle = "owner-a",
                                kind = MemberKind.Human,
                                presence = Presence.Active,
                            ),
                        seq = seq,
                        timestampLabel = "2026-12-03T10:00:00.000Z",
                        body = "body $idPrefix$seq",
                    )
                },
            canLoadMoreBefore = canLoadMoreBefore,
            canLoadMoreAfter = canLoadMoreAfter,
        )
    }

    private suspend fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10L)
            }
        }
    }

    @Test
    fun reactiveBusEmitsOnCanonicalPreviewOverlayTombstoneAndScopeEviction() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val engine =
            CanonicalMessageV2GenerationEngine(
                coordinator = CanonicalMessageV2BaselineCoordinator(),
                store = store,
                snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
            )
        val part = partition()
        val scope = SyncScopeKey(part, "channel-1", "channel")
        val busEvents = CopyOnWriteArrayList<MessageSyncScopeChangeEvent>()
        val projections = CopyOnWriteArrayList<UnifiedScopeProjection>()

        val job = SupervisorJob()
        val scopeCoro = CoroutineScope(Dispatchers.Default + job)
        try {
            val busJob =
                scopeCoro.launch(start = CoroutineStart.UNDISPATCHED) {
                    store.scopeInvalidationBus.events.collect { busEvents += it }
                }
            val observer = engine.createScopeObserver(defaultDbDispatcher = Dispatchers.Unconfined)
            val obsJob =
                scopeCoro.launch(start = CoroutineStart.UNDISPATCHED) {
                    observer.observeScopeProjection(scope = scope, unifiedMessageStoreEnabled = true).collect {
                        projections += it
                    }
                }

            // Initial empty snapshot emits immediately.
            awaitCondition { projections.isNotEmpty() }
            assertEquals(0, projections.first().canonicalEnvelopes.size)
            assertFalse(projections.first().evicted)

            // 1. Canonical write.
            val gen = engine.partitionGeneration(part)
            engine.applyCoverage(
                scope = scope,
                envelopes = listOf(channelEnvelope(id = "m1", seq = 1L, content = "v1", bodyRevision = "1")),
                coverage = CanonicalMessageV2Coverage(1L, 1L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
                expectedPartitionGeneration = gen,
            )
            awaitCondition { projections.last().canonicalEnvelopes.any { it.fact.id == "m1" && it.fact.content == "v1" } }
            assertTrue(busEvents.any { it.reason == MessageSyncScopeChangeReason.CanonicalWrite && "m1" in it.touchedMessageIds })
            assertTrue(projections.last().coverageSummary.reachesOldest)
            assertTrue(projections.last().coverageSummary.headAtVerify)

            // 2. Preview write.
            engine.upsertPreviews(
                scope = scope,
                previews =
                    listOf(
                        MessagePreviewRecord(
                            id = "m2",
                            content = "preview m2",
                            source = MessagePreviewSource.ActivityReply,
                            writtenAtMs = 10_001L,
                        ),
                    ),
                expectedPartitionGeneration = gen,
                knownReplyCount = 2,
            )
            awaitCondition { projections.last().previews.any { it.id == "m2" } }
            assertTrue(busEvents.any { it.reason == MessageSyncScopeChangeReason.PreviewWrite && "m2" in it.touchedMessageIds })

            // 3. Viewer overlay (hiddenForMe).
            val inserted = engine.recordHiddenForMeOverlay(scope = scope, messageId = "m1", expectedPartitionGeneration = gen)
            assertTrue(inserted)
            awaitCondition { "m1" in projections.last().hiddenForMeMessageIds }
            assertTrue(busEvents.any { it.reason == MessageSyncScopeChangeReason.ViewerOverlayWrite && "m1" in it.touchedMessageIds })

            // 4. Tombstone canonical write.
            engine.applyCoverage(
                scope = scope,
                envelopes =
                    listOf(
                        channelEnvelope(
                            id = "m1",
                            seq = 1L,
                            content = "",
                            bodyRevision = "2",
                            deletedAt = "2026-12-03T10:05:00.000Z",
                        ),
                    ),
                coverage = null,
                revAtRequest = engine.storedLocalRev(part),
                userDriven = false,
                expectedPartitionGeneration = gen,
            )
            awaitCondition { projections.last().canonicalEnvelopes.firstOrNull { it.fact.id == "m1" }?.fact?.deletedAt != null }

            // 5. Burst writes coalesce without losing final revision.
            for (rev in 3..25) {
                engine.applyCoverage(
                    scope = scope,
                    envelopes = listOf(channelEnvelope(id = "m3", seq = 3L, content = "burst-$rev", bodyRevision = rev.toString())),
                    coverage = null,
                    revAtRequest = engine.storedLocalRev(part),
                    userDriven = false,
                    expectedPartitionGeneration = gen,
                )
            }
            awaitCondition { projections.last().canonicalEnvelopes.firstOrNull { it.fact.id == "m3" }?.fact?.content == "burst-25" }
            assertTrue(busEvents.zipWithNext().all { (a, b) -> b.revision > a.revision }, "revisions must be strictly monotonic")

            // 6. Scope eviction emits evicted=true.
            engine.clearScope(scope)
            awaitCondition { projections.last().evicted && projections.last().lastChangeReason == MessageSyncScopeChangeReason.ScopeEvicted }

            // 7. Partition clear emits PartitionCleared.
            engine.clearPartition(part)
            awaitCondition { busEvents.any { it.reason == MessageSyncScopeChangeReason.PartitionCleared && it.partition == part } }

            busJob.cancel()
            obsJob.cancel()
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun crossPartitionIsolationAccountBAndServerBNeverWakeAccountAScopeObserver() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val engine =
            CanonicalMessageV2GenerationEngine(
                coordinator = CanonicalMessageV2BaselineCoordinator(),
                store = store,
                snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
            )
        val partA = partition(principal = userA, server = serverA)
        val partAccountB = partition(principal = userB, server = serverA)
        val partServerB = partition(principal = userA, server = serverB)
        val scopeA = SyncScopeKey(partA, "channel-1", "channel")
        val scopeAccountB = SyncScopeKey(partAccountB, "channel-1", "channel")
        val scopeServerB = SyncScopeKey(partServerB, "channel-1", "channel")
        val scopeOtherChannel = SyncScopeKey(partA, "channel-other", "channel")

        val sessionCurrent = AtomicBoolean(true)
        val projections = CopyOnWriteArrayList<UnifiedScopeProjection>()
        val job = SupervisorJob()
        val scopeCoro = CoroutineScope(Dispatchers.Default + job)
        try {
            val observer = engine.createScopeObserver(defaultDbDispatcher = Dispatchers.Unconfined)
            val obsJob =
                scopeCoro.launch(start = CoroutineStart.UNDISPATCHED) {
                    observer.observeScopeProjection(
                        scope = scopeA,
                        unifiedMessageStoreEnabled = true,
                        isSessionCurrent = sessionCurrent::get,
                    ).collect { projections += it }
                }

            awaitCondition { projections.size == 1 }

            // Writes in Account B, Server B, and unrelated channel-other must NEVER wake Account A's observer.
            store.applyCoverage(
                scope = scopeAccountB,
                envelopes = listOf(channelEnvelope(channelId = "channel-1", serverId = serverA, id = "mb1", seq = 1L)),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.applyCoverage(
                scope = scopeServerB,
                envelopes = listOf(channelEnvelope(channelId = "channel-1", serverId = serverB, id = "ms1", seq = 1L)),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.applyCoverage(
                scope = scopeOtherChannel,
                envelopes = listOf(channelEnvelope(channelId = "channel-other", serverId = serverA, id = "mo1", seq = 1L)),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.clearScope(scopeAccountB)
            store.clearPartition(partServerB)
            delay(80L)
            assertEquals(1, projections.size, "cross-partition and unrelated-scope writes must never wake Account A's observer")

            // Once session provenance flips non-current, even writes on scopeA must drop and stop emissions.
            sessionCurrent.set(false)
            store.applyCoverage(
                scope = scopeA,
                envelopes = listOf(channelEnvelope(channelId = "channel-1", serverId = serverA, id = "ma1", seq = 1L)),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )
            delay(80L)
            assertEquals(1, projections.size, "stale session provenance must drop subsequent emissions")

            obsJob.cancel()
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun sharedThreadStoreReactiveProjectionUpdatesParentEditTombstoneHiddenAndEvictionWhenFlagOnVsInertWhenOff() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val parentScope = SyncScopeKey(part, "channel-1", "channel")
        val threadScope = SyncScopeKey(part, "thread-1", "thread")
        val threadParent = CanonicalMessageV2ThreadParent("channel", "channel-1", "m-parent")

        // Seed parent message in channel-1 and two replies in thread-1.
        store.applyCoverage(
            scope = parentScope,
            envelopes = listOf(channelEnvelope(channelId = "channel-1", id = "m-parent", seq = 10L, content = "Original parent", bodyRevision = "1", replyCount = 2)),
            coverage = CanonicalMessageV2Coverage(10L, 10L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = threadScope,
            envelopes =
                listOf(
                    replyEnvelope(id = "r1", seq = 1L, content = "Reply 1 original", bodyRevision = "1"),
                    replyEnvelope(id = "r2", seq = 2L, content = "Reply 2 original", bodyRevision = "1"),
                ),
            coverage = CanonicalMessageV2Coverage(1L, 2L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
            threadParent = threadParent,
        )

        val owner = ownerIdentity()
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        val repo =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Error(ScreenError(code = "offline", retryable = true)),
            )

        fun buildRoutePayload(): RaftThreadScreenPayload =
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

        // --- Part A: Flag OFF must be 100% inert to reactive SQLite mutations ---
        val offJob = SupervisorJob()
        val offScope = CoroutineScope(Dispatchers.Default + offJob)
        val offStore =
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
                        isUnifiedMessageStoreEnabled = { false },
                    ),
                scope = offScope,
            )
        try {
            offStore.accept(SharedThreadIntent.Start(buildRoutePayload()))
            assertEquals("Reply 1 original", offStore.state.value.payload.messages.first { it.id == "r1" }.body)

            // Mutate r1 out-of-band in SQLite while flag is OFF.
            store.applyCoverage(
                scope = threadScope,
                envelopes = listOf(replyEnvelope(id = "r1", seq = 1L, content = "Reply 1 edited while off", bodyRevision = "2")),
                coverage = null,
                revAtRequest = store.maxLocalRev(part),
                userDriven = false,
                threadParent = threadParent,
            )
            delay(80L)
            assertEquals(
                "Reply 1 original",
                offStore.state.value.payload.messages.first { it.id == "r1" }.body,
                "flag OFF must NOT subscribe to reactive scope observer",
            )
        } finally {
            offStore.clear()
            offJob.cancelAndJoin()
        }

        // --- Part B: Flag ON reacts immediately to out-of-band parent edit, reply edit, tombstone, hiddenForMe, and eviction ---
        val onJob = SupervisorJob()
        val onScope = CoroutineScope(Dispatchers.Default + onJob)
        val onStore =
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
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = onScope,
            )
        try {
            onStore.accept(SharedThreadIntent.Start(buildRoutePayload()))
            assertEquals("Original parent", onStore.state.value.payload.originMessage?.body)
            assertEquals("Reply 1 edited while off", onStore.state.value.payload.messages.first { it.id == "r1" }.body)

            // 1. Out-of-band parent edit in channel-1 propagates to open reply thread's originMessage!
            store.applyCoverage(
                scope = parentScope,
                envelopes =
                    listOf(
                        channelEnvelope(
                            channelId = "channel-1",
                            id = "m-parent",
                            seq = 10L,
                            content = "Edited parent body",
                            bodyRevision = "2",
                            editedAt = "2026-12-03T12:00:00.000Z",
                            replyCount = 2,
                        ),
                    ),
                coverage = null,
                revAtRequest = store.maxLocalRev(part),
                userDriven = false,
            )
            awaitCondition { onStore.state.value.payload.originMessage?.body == "Edited parent body" }

            // 2. Out-of-band reply tombstone in thread-1 propagates immediately!
            store.applyCoverage(
                scope = threadScope,
                envelopes =
                    listOf(
                        replyEnvelope(
                            id = "r1",
                            seq = 1L,
                            content = "",
                            bodyRevision = "3",
                            deletedAt = "2026-12-03T12:01:00.000Z",
                        ),
                    ),
                coverage = null,
                revAtRequest = store.maxLocalRev(part),
                userDriven = false,
                threadParent = threadParent,
            )
            awaitCondition { onStore.state.value.payload.messages.firstOrNull { it.id == "r1" }?.deletedAt != null }

            // 3. Out-of-band hiddenForMe overlay on r2 (no replies) removes r2 from viewport; on parent turns origin into hidden placeholder!
            assertTrue(store.recordHiddenForMeOverlay(threadScope, "r2"))
            awaitCondition { onStore.state.value.payload.messages.none { it.id == "r2" } }

            assertTrue(store.recordHiddenForMeOverlay(parentScope, "m-parent"))
            awaitCondition { onStore.state.value.payload.originMessage?.hiddenForMe == true }

            // 4. Out-of-band eviction of parent channel-1 cascades to thread-1 and clears in-memory state cleanly!
            store.clearScope(parentScope)
            awaitCondition {
                onStore.state.value.payload.messages.isEmpty() &&
                    onStore.state.value.payload.originMessage == null &&
                    onStore.state.value.conversationAccessLost
            }
        } finally {
            onStore.clear()
            onJob.cancelAndJoin()
        }
    }

    @Test
    fun gapDrivenLoadOlderShortCircuitsWhenProvenOldestAndFetchesOnHistoryLimitedOrRealGap() = withFreshDatabase { db ->
        RaftHiddenHistoryStore.clear()
        try {
            val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
            val part = partition()
            val scopeKey = SyncScopeKey(part, "channel-1", "channel")
            val owner = ownerIdentity()
            val reader = CanonicalMessageV2DurableLastKnownReader(store)

            // Seed proven full segment [1..5, reachesOldest=true, headAtVerify=true].
            store.applyCoverage(
                scope = scopeKey,
                envelopes = (1L..5L).map { seq -> channelEnvelope(id = "m$seq", seq = seq) },
                coverage = CanonicalMessageV2Coverage(1L, 5L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )

            // --- Case 1: Flag ON + reachesOldest + !historyLimited -> short-circuits with ZERO network calls ---
            val logs = CopyOnWriteArrayList<String>()
            val repo =
                SharedThreadStoreTestFakes.FakeConversationRepository(
                    threadResult = DataResult.Content(channelSnapshot(seqs = (1L..5L).toList(), canLoadMoreBefore = true)),
                    olderResult = DataResult.Content(channelSnapshot(seqs = emptyList(), canLoadMoreBefore = false)),
                )
            val job1 = SupervisorJob()
            val coro1 = CoroutineScope(Dispatchers.Default + job1)
            val threadStore =
                SharedThreadStore(
                    dataSource =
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
                        ),
                    scope = coro1,
                    diagnosticsLogger = logs::add,
                )
            try {
                threadStore.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
                assertTrue(threadStore.state.value.payload.canLoadMoreBefore)

                threadStore.accept(SharedThreadIntent.LoadOlder)
                assertEquals(0, repo.olderRequests.size, "proven reachesOldest with flag ON must skip redundant older network fetch")
                assertFalse(threadStore.state.value.payload.canLoadMoreBefore)
                assertTrue(logs.any { "unified_gap_covered_locally direction=older" in it }, "expected unified_gap_covered_locally log: $logs")

                // --- Case 2: Same segment when free-plan historyLimited is active -> MUST fetch from network ---
                RaftHiddenHistoryStore.record(
                    channelId = "channel-1",
                    historyLimited = true,
                    hiddenHistory = HiddenHistory(hiddenCount = 20, hiddenCountCapped = false, parentHidden = false, latest = emptyList()),
                )
                threadStore.accept(SharedThreadIntent.SetPagingAvailability(canLoadMoreBefore = true, canLoadMoreAfter = false))
                threadStore.accept(SharedThreadIntent.LoadOlder)
                assertEquals(1, repo.olderRequests.size, "historyLimited must NEVER suppress older network fetch")
            } finally {
                threadStore.clear()
                job1.cancelAndJoin()
                RaftHiddenHistoryStore.clear()
            }

            // --- Case 3: Disjoint segments [1..10] and [50..55] -> real gap below 50 MUST fetch from network ---
            val scopeGap = SyncScopeKey(part, "channel-gap", "channel")
            store.applyCoverage(
                scope = scopeGap,
                envelopes = (1L..10L).map { seq -> channelEnvelope(channelId = "channel-gap", id = "g$seq", seq = seq) },
                coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.applyCoverage(
                scope = scopeGap,
                envelopes = (50L..55L).map { seq -> channelEnvelope(channelId = "channel-gap", id = "g$seq", seq = seq) },
                coverage = CanonicalMessageV2Coverage(50L, 55L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )
            val gapRepo =
                SharedThreadStoreTestFakes.FakeConversationRepository(
                    threadResult = DataResult.Content(channelSnapshot(channelId = "channel-gap", seqs = (50L..55L).toList(), canLoadMoreBefore = true, idPrefix = "g")),
                    olderResult = DataResult.Content(channelSnapshot(channelId = "channel-gap", seqs = (40L..49L).toList(), canLoadMoreBefore = true, idPrefix = "g")),
                )
            val job2 = SupervisorJob()
            val coro2 = CoroutineScope(Dispatchers.Default + job2)
            val gapStore =
                SharedThreadStore(
                    dataSource =
                        SharedThreadDataSource(
                            networkApi = SharedThreadStoreTest.FakeThreadApi(),
                            sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                            conversationRepository = gapRepo,
                            cacheEnvironmentIdProvider = { env },
                            replyCacheIdentityAuthority = { owner },
                            durableLastKnownReader = reader,
                            durableDbDispatcher = Dispatchers.Unconfined,
                            isUnifiedMessageStoreEnabled = { true },
                        ),
                    scope = coro2,
                )
            try {
                gapStore.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-gap", sourceThreadId = "channel-gap", status = "loading")))
                gapStore.accept(SharedThreadIntent.LoadOlder)
                assertEquals(1, gapRepo.olderRequests.size, "real gap (10, 50) must hit network")
                assertEquals(50L, gapRepo.olderRequests.single().second)
            } finally {
                gapStore.clear()
                job2.cancelAndJoin()
            }
        } finally {
            RaftHiddenHistoryStore.clear()
        }
    }

    @Test
    fun gapDrivenLoadNewerShortCircuitsAtVerifiedHeadWithoutHintAndFetchesWhenNewerHintExists() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val scopeKey = SyncScopeKey(part, "channel-1", "channel")
        val owner = ownerIdentity()
        val reader = CanonicalMessageV2DurableLastKnownReader(store)

        // Seed verified head segment [1..10, reachesOldest=true, headAtVerify=true].
        store.applyCoverage(
            scope = scopeKey,
            envelopes = (1L..10L).map { seq -> channelEnvelope(id = "m$seq", seq = seq) },
            coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )

        val logs = CopyOnWriteArrayList<String>()
        val repo =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Content(channelSnapshot(seqs = (1L..10L).toList(), canLoadMoreBefore = false, canLoadMoreAfter = true)),
                newerResult = DataResult.Content(channelSnapshot(seqs = listOf(11L, 12L), canLoadMoreBefore = false, canLoadMoreAfter = false)),
            )
        val job = SupervisorJob()
        val coro = CoroutineScope(Dispatchers.Default + job)
        val threadStore =
            SharedThreadStore(
                dataSource =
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
                    ),
                scope = coro,
                diagnosticsLogger = logs::add,
            )
        try {
            threadStore.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
            assertTrue(threadStore.state.value.payload.canLoadMoreAfter)

            // 1. At verified head 10 with no pending newer hint -> CoveredLocally, ZERO network calls!
            threadStore.accept(SharedThreadIntent.LoadNewer)
            assertEquals(0, repo.newerRequests.size, "verified head without newer hint must short-circuit locally")
            assertFalse(threadStore.state.value.payload.canLoadMoreAfter)
            assertTrue(logs.any { "unified_gap_covered_locally direction=newer" in it }, "expected unified_gap_covered_locally newer log: $logs")

            // 2. When head verification is cleared (e.g. sync:resume horizonReset), LoadNewer MUST hit network!
            store.clearHeadVerification(part)
            threadStore.accept(SharedThreadIntent.SetPagingAvailability(canLoadMoreBefore = false, canLoadMoreAfter = true))
            threadStore.accept(SharedThreadIntent.LoadNewer)
            assertEquals(1, repo.newerRequests.size, "unverified head must never suppress LoadNewer")
            assertEquals(10L, repo.newerRequests.single().second)
        } finally {
            threadStore.clear()
            job.cancelAndJoin()
        }
    }

    @Test
    fun gapDrivenAnchorJumpShortCircuitsInsideProvenSegmentAndFetchesContextInGapOrWhenFlagOff() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val scopeKey = SyncScopeKey(part, "channel-1", "channel")
        val owner = ownerIdentity()
        val reader = CanonicalMessageV2DurableLastKnownReader(store)

        // Seed two disjoint proven segments: [1..10] and [50..60].
        store.applyCoverage(
            scope = scopeKey,
            envelopes = (1L..10L).map { seq -> channelEnvelope(id = "m$seq", seq = seq) },
            coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = scopeKey,
            envelopes = (50L..60L).map { seq -> channelEnvelope(id = "m$seq", seq = seq) },
            coverage = CanonicalMessageV2Coverage(50L, 60L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )

        // --- Flag ON: jump to m5 (inside proven [1..10]) skips context fetch; jump to m30 (gap) fetches context ---
        val logsOn = CopyOnWriteArrayList<String>()
        val repoOn =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Content(channelSnapshot(seqs = (50L..60L).toList(), canLoadMoreBefore = true, canLoadMoreAfter = false)),
                messageContextResult = DataResult.Content(channelSnapshot(seqs = (28L..32L).toList(), canLoadMoreBefore = true, canLoadMoreAfter = true)),
            )
        val jobOn = SupervisorJob()
        val coroOn = CoroutineScope(Dispatchers.Default + jobOn)
        val storeOn =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repoOn,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = reader,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        diagnosticsLogger = logsOn::add,
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = coroOn,
                diagnosticsLogger = logsOn::add,
            )
        try {
            storeOn.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
            assertEquals((50L..60L).toList(), storeOn.state.value.payload.messages.mapNotNull { it.seq })

            // Jump to m5 (inside proven segment [1..10]) -> instant local jump, ZERO context requests!
            storeOn.accept(SharedThreadIntent.JumpToMessage(messageId = "m5", switchToTab = null, unreadThreadPill = false))
            assertEquals(0, repoOn.getMessageContextRequests.size, "anchor inside proven segment must skip context network fetch")
            assertTrue(storeOn.state.value.payload.messages.any { it.id == "m5" })
            assertTrue(logsOn.any { "unified_gap_covered_locally direction=anchor" in it }, "expected unified_gap_covered_locally anchor log: $logsOn")

            // Jump to m30 (inside gap (10, 50)) -> fetches context from server!
            storeOn.accept(SharedThreadIntent.JumpToMessage(messageId = "m30", switchToTab = null, unreadThreadPill = false))
            assertEquals(listOf(MessageId("m30")), repoOn.getMessageContextRequests)
            assertTrue(storeOn.state.value.payload.messages.any { it.id == "m30" })
        } finally {
            storeOn.clear()
            jobOn.cancelAndJoin()
        }

        // --- Flag OFF: jump to m5 still runs legacy context fetch (zero behavioral change) ---
        val repoOff =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Content(channelSnapshot(seqs = (50L..60L).toList(), canLoadMoreBefore = true, canLoadMoreAfter = false)),
                messageContextResult = DataResult.Content(channelSnapshot(seqs = (1L..10L).toList(), canLoadMoreBefore = false, canLoadMoreAfter = true)),
            )
        val jobOff = SupervisorJob()
        val coroOff = CoroutineScope(Dispatchers.Default + jobOff)
        val storeOff =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repoOff,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = reader,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        isUnifiedMessageStoreEnabled = { false },
                    ),
                scope = coroOff,
            )
        try {
            storeOff.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
            storeOff.accept(SharedThreadIntent.JumpToMessage(messageId = "m5", switchToTab = null, unreadThreadPill = false))
            assertEquals(listOf(MessageId("m5")), repoOff.getMessageContextRequests, "flag OFF must preserve legacy context fetch on anchor jump")
        } finally {
            storeOff.clear()
            jobOff.cancelAndJoin()
        }
    }

    @Test
    fun locallyCoveredAnchorJumpRestoresInlineReplyPreviewsWhenHostAlreadySeededWithZeroNewlySeeded() = withFreshDatabase { db ->
        // Hands 69e907e3 / #wg-mobile-feedback:#386: channel already opened (`cached=N seeded=N`),
        // then jumping to a mid-channel message inside a proven local segment used to log
        // `cached=N seeded=0` and leave `inlineReplies == null` (chip only, no reply preview).
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val scopeKey = SyncScopeKey(part, "channel-1", "channel")
        val owner = ownerIdentity()
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cacheJob = SupervisorJob()
        val cacheScope = CoroutineScope(Dispatchers.Unconfined + cacheJob)
        val replyWindowCache = RaftThreadReplyWindowCache(storage = storage, scope = cacheScope)
        val page =
            ThreadRepliesPageIdentity(
                serverId = serverA,
                principalId = userA,
                parentScopeKind = "channel",
                parentScopeId = "channel-1",
            )
        val cachedReplies =
            listOf(
                ReplyPreview("r18", 18L, "reply 18", userA, "user", "Owner A", null, "2026-12-03T10:18:00.000Z"),
                ReplyPreview("r19", 19L, "reply 19", userA, "user", "Owner A", null, "2026-12-03T10:19:00.000Z"),
                ReplyPreview("r20", 20L, "reply 20", userA, "user", "Owner A", null, "2026-12-03T10:20:00.000Z"),
            )
        replyWindowCache.record(
            listOf(
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(page, parentMessageId = "m5", threadChannelId = "thread-5"),
                    model = initialThreadRepliesReadModel(cachedReplies, replyCount = 20, limit = InlineThreadReplyPreviewLimit),
                    revision = 1L,
                )
            )
        )
        val reader = CanonicalMessageV2DurableLastKnownReader(store = store, replyWindowCache = replyWindowCache)

        store.applyCoverage(
            scope = scopeKey,
            envelopes =
                (1L..10L).map { seq ->
                    if (seq == 5L) {
                        channelEnvelope(
                            id = "m5",
                            seq = 5L,
                            replyCount = 20,
                            childReplyScope = ReplyScopeRefV2(serverA, "thread-5"),
                        )
                    } else {
                        channelEnvelope(id = "m$seq", seq = seq)
                    }
                },
            coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = scopeKey,
            envelopes =
                (50L..60L).map { seq ->
                    if (seq == 55L) {
                        channelEnvelope(
                            id = "m55",
                            seq = 55L,
                            replyCount = 1,
                            childReplyScope = ReplyScopeRefV2(serverA, "thread-55"),
                        )
                    } else {
                        channelEnvelope(id = "m$seq", seq = seq)
                    }
                },
            coverage = CanonicalMessageV2Coverage(50L, 60L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )

        val logs = CopyOnWriteArrayList<String>()
        val repo =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Content(channelSnapshot(seqs = (50L..60L).toList(), canLoadMoreBefore = true, canLoadMoreAfter = false)),
            )
        val job = SupervisorJob()
        val coro = CoroutineScope(Dispatchers.Default + job)
        val threadStore =
            SharedThreadStore(
                dataSource =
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
                    ),
                scope = coro,
                diagnosticsLogger = logs::add,
            )
        try {
            threadStore.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
            awaitCondition {
                logs.any { "thread_reply_windows_seed" in it && "seeded=1" in it } &&
                    logs.any { "thread_secondary_refresh_result" in it }
            }
            repo.getThreadReplySummariesRequests.clear()

            threadStore.accept(SharedThreadIntent.JumpToMessage(messageId = "m5", switchToTab = null, unreadThreadPill = false))

            val payload = threadStore.state.value.payload
            assertEquals("m5", payload.focusedMessageId)
            assertEquals(0, repo.getMessageContextRequests.size, "proven segment jump must not call getMessageContext")
            assertEquals(0, repo.getThreadReplySummariesRequests.size, "already-fresh cached reply window needs no extra summary fetch")
            assertTrue(logs.any { "unified_gap_covered_locally direction=anchor" in it }, "expected anchor local cover log: $logs")
            assertTrue(logs.any { "thread_reply_windows_seed" in it && "seeded=0 projected=1" in it }, "expected seeded=0 projected=1 log: $logs")

            val jumpedParent = assertNotNull(payload.messages.firstOrNull { it.id == "m5" })
            assertEquals(20, jumpedParent.replyCount)
            assertEquals(listOf("r18", "r19", "r20"), jumpedParent.inlineReplies?.replies?.map { it.messageId })
            val presentation =
                assertNotNull(
                    threadInlineReplyPresentation(
                        model = jumpedParent.inlineReplies,
                        replyMetadata = jumpedParent.toThreadReplyMetadata(),
                        hasDraft = false,
                    )
                )
            assertEquals(20, presentation.replyCount)
            assertEquals(listOf("r18", "r19", "r20"), presentation.replies.map { it.messageId })
        } finally {
            threadStore.clear()
            job.cancelAndJoin()
            cacheJob.cancelAndJoin()
        }
    }

    @Test
    fun locallyCoveredAnchorJumpSynthesizesInlineRepliesFromLocalChildThreadWhenReplyWindowCacheEmpty() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val channelScope = SyncScopeKey(part, "channel-1", "channel")
        val childScope = SyncScopeKey(part, "thread-5", "thread")
        val owner = ownerIdentity()
        val reader = CanonicalMessageV2DurableLastKnownReader(store = store)

        store.applyCoverage(
            scope = channelScope,
            envelopes =
                (1L..10L).map { seq ->
                    if (seq == 5L) {
                        channelEnvelope(
                            id = "m5",
                            seq = 5L,
                            replyCount = 2,
                            childReplyScope = ReplyScopeRefV2(serverA, "thread-5"),
                        )
                    } else {
                        channelEnvelope(id = "m$seq", seq = seq)
                    }
                },
            coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = channelScope,
            envelopes = (50L..60L).map { seq -> channelEnvelope(id = "m$seq", seq = seq) },
            coverage = CanonicalMessageV2Coverage(50L, 60L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        // Child thread replies exist locally in unified SQLite even with no replyWindowCache row.
        store.applyCoverage(
            scope = childScope,
            envelopes =
                listOf(
                    replyEnvelope(threadId = "thread-5", parentChannelId = "channel-1", parentMessageId = "m5", id = "r1", seq = 1L, content = "first local reply"),
                    replyEnvelope(threadId = "thread-5", parentChannelId = "channel-1", parentMessageId = "m5", id = "r2", seq = 2L, content = "second local reply"),
                ),
            coverage = CanonicalMessageV2Coverage(1L, 2L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
            threadParent = CanonicalMessageV2ThreadParent(parentScopeId = "channel-1", parentScopeKind = "channel", rootMessageId = "m5"),
        )

        val logs = CopyOnWriteArrayList<String>()
        val repo =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Content(channelSnapshot(seqs = (50L..60L).toList(), canLoadMoreBefore = true, canLoadMoreAfter = false)),
            )
        val job = SupervisorJob()
        val coro = CoroutineScope(Dispatchers.Default + job)
        val threadStore =
            SharedThreadStore(
                dataSource =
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
                    ),
                scope = coro,
                diagnosticsLogger = logs::add,
            )
        try {
            threadStore.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
            awaitCondition { logs.any { "thread_secondary_refresh_result" in it } }
            repo.getThreadReplySummariesRequests.clear()

            threadStore.accept(SharedThreadIntent.JumpToMessage(messageId = "m5", switchToTab = null, unreadThreadPill = false))

            val payload = threadStore.state.value.payload
            assertEquals("m5", payload.focusedMessageId)
            assertEquals(0, repo.getMessageContextRequests.size)
            assertEquals(0, repo.getThreadReplySummariesRequests.size)
            assertTrue(logs.any { "unified_gap_covered_locally direction=anchor" in it }, "expected anchor local cover log: $logs")

            val jumpedParent = assertNotNull(payload.messages.firstOrNull { it.id == "m5" })
            assertEquals(2, jumpedParent.replyCount)
            assertEquals(listOf("r1", "r2"), jumpedParent.inlineReplies?.replies?.map { it.messageId })
        } finally {
            threadStore.clear()
            job.cancelAndJoin()
        }
    }

    @Test
    fun locallyCoveredAnchorJumpHydratesMissingOrBehindInlineRepliesViaSecondaryRefreshWithoutAlteringAnchorOrUnreadCount() =
        withFreshDatabase { db ->
            val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
            val part = partition()
            val scopeKey = SyncScopeKey(part, "channel-1", "channel")
            val owner = ownerIdentity()

            // --- Part A: NO local child-thread rows & NO cached summary (DiRenJie regression case) ---
            store.applyCoverage(
                scope = scopeKey,
                envelopes =
                    (1L..10L).map { seq ->
                        if (seq == 5L) {
                            channelEnvelope(id = "m5", seq = 5L, replyCount = 20)
                        } else {
                            channelEnvelope(id = "m$seq", seq = seq)
                        }
                    },
                coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.applyCoverage(
                scope = scopeKey,
                envelopes = (50L..60L).map { seq -> channelEnvelope(id = "m$seq", seq = seq) },
                coverage = CanonicalMessageV2Coverage(50L, 60L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )

            val readerNoCache = CanonicalMessageV2DurableLastKnownReader(store = store)
            val logsA = CopyOnWriteArrayList<String>()
            val serverRepliesA =
                listOf(
                    ReplyPreview("r19", 19L, "unread reply 19", userA, "user", "Owner A", null, "2026-12-03T10:19:00.000Z"),
                    ReplyPreview("r20", 20L, "unread reply 20", userA, "user", "Owner A", null, "2026-12-03T10:20:00.000Z"),
                )
            val repoA =
                SharedThreadStoreTestFakes.FakeConversationRepository(
                    threadResult = DataResult.Content(channelSnapshot(seqs = (50L..60L).toList(), canLoadMoreBefore = true, canLoadMoreAfter = false)),
                    threadReplySummariesProvider = { _, parentIds ->
                        if (MessageId("m5") in parentIds) {
                            DataResult.Content(
                                ThreadReplySummariesSnapshot(
                                    threads =
                                        listOf(
                                            InboxItem(
                                                key = "thread:thread-5",
                                                kind = InboxItemKind.Thread,
                                                channelId = ChannelId("thread-5"),
                                                channelName = "reply thread",
                                                threadChannelId = ChannelId("thread-5"),
                                                parentChannelId = ChannelId("channel-1"),
                                                parentMessageId = MessageId("m5"),
                                                replyCount = 20,
                                                unreadCount = 2,
                                                latestReplies = serverRepliesA,
                                            )
                                        ),
                                    followedThreadKeys = setOf("thread:thread-5"),
                                )
                            )
                        } else {
                            DataResult.Content(ThreadReplySummariesSnapshot(threads = emptyList()))
                        }
                    },
                )
            val jobA = SupervisorJob()
            val coroA = CoroutineScope(Dispatchers.Default + jobA)
            val storeA =
                SharedThreadStore(
                    dataSource =
                        SharedThreadDataSource(
                            networkApi = SharedThreadStoreTest.FakeThreadApi(),
                            sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                            conversationRepository = repoA,
                            cacheEnvironmentIdProvider = { env },
                            replyCacheIdentityAuthority = { owner },
                            durableLastKnownReader = readerNoCache,
                            durableDbDispatcher = Dispatchers.Unconfined,
                            diagnosticsLogger = logsA::add,
                            isUnifiedMessageStoreEnabled = { true },
                        ),
                    scope = coroA,
                    diagnosticsLogger = logsA::add,
                )
            try {
                storeA.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
                awaitCondition { logsA.any { "thread_secondary_refresh_result" in it } }
                repoA.getThreadReplySummariesRequests.clear()

                val summaryStarted = CompletableDeferred<Unit>()
                val releaseSummary = CompletableDeferred<Unit>()
                repoA.threadReplySummariesStarted = summaryStarted
                repoA.releaseThreadReplySummaries = releaseSummary

                storeA.accept(
                    SharedThreadIntent.JumpToMessage(
                        messageId = "m5",
                        switchToTab = null,
                        prewarmThreadChannelId = "thread-5",
                        unreadThreadPill = true,
                    )
                )
                val anchorNonceBefore = storeA.state.value.payload.focusedMessageRequestNonce
                assertEquals("m5", storeA.state.value.payload.focusedMessageId)
                assertTrue(anchorNonceBefore > 0)
                assertEquals(0, repoA.getMessageContextRequests.size)
                assertTrue(logsA.any { "unified_gap_covered_locally direction=anchor" in it }, "expected anchor local cover log: $logsA")

                withTimeout(5_000L) { summaryStarted.await() }
                assertTrue(repoA.getThreadReplySummariesRequests.any { (_, ids) -> MessageId("m5") in ids })
                releaseSummary.complete(Unit)

                awaitCondition {
                    storeA.state.value.payload.messages.firstOrNull { it.id == "m5" }?.inlineReplies?.replies?.size == 2
                }
                val afterA = storeA.state.value.payload
                assertEquals("m5", afterA.focusedMessageId, "secondary reply hydration must not change focused anchor")
                assertEquals(anchorNonceBefore, afterA.focusedMessageRequestNonce, "secondary reply hydration must not re-fire anchor scroll nonce")
                assertEquals(0, repoA.getMessageContextRequests.size)
                val parentA = assertNotNull(afterA.messages.firstOrNull { it.id == "m5" })
                assertEquals(20, parentA.replyCount)
                assertEquals(2, parentA.unreadReplyCount)
                assertEquals(listOf("r19", "r20"), parentA.inlineReplies?.replies?.map { it.messageId })
            } finally {
                storeA.clear()
                jobA.cancelAndJoin()
            }

            // --- Part B: Stale SQLite replyCount=1 + cached 1-reply window lifted to replyCount=2 by freshnessLedger ---
            val scopeKeyB = SyncScopeKey(part, "channel-2", "channel")
            store.applyCoverage(
                scope = scopeKeyB,
                envelopes =
                    (1L..10L).map { seq ->
                        if (seq == 5L) {
                            channelEnvelope(
                                channelId = "channel-2",
                                id = "b5",
                                seq = 5L,
                                replyCount = 1,
                                childReplyScope = ReplyScopeRefV2(serverA, "thread-b5"),
                            )
                        } else {
                            channelEnvelope(channelId = "channel-2", id = "b$seq", seq = seq)
                        }
                    },
                coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.applyCoverage(
                scope = scopeKeyB,
                envelopes =
                    (50L..60L).map { seq ->
                        if (seq == 55L) {
                            channelEnvelope(
                                channelId = "channel-2",
                                id = "b55",
                                seq = 55L,
                                replyCount = 1,
                                childReplyScope = ReplyScopeRefV2(serverA, "thread-b55"),
                            )
                        } else {
                            channelEnvelope(channelId = "channel-2", id = "b$seq", seq = seq)
                        }
                    },
                coverage = CanonicalMessageV2Coverage(50L, 60L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )

            val storageB = RaftInMemoryThreadReplyWindowStorage()
            val cacheJobB = SupervisorJob()
            val cacheScopeB = CoroutineScope(Dispatchers.Unconfined + cacheJobB)
            val replyWindowCacheB = RaftThreadReplyWindowCache(storage = storageB, scope = cacheScopeB)
            val pageB =
                ThreadRepliesPageIdentity(
                    serverId = serverA,
                    principalId = userA,
                    parentScopeKind = "channel",
                    parentScopeId = "channel-2",
                )
            val r1 = ReplyPreview("rb1", 1L, "older reply 1", userA, "user", "Owner A", null, "2026-12-03T10:01:00.000Z")
            val r2 = ReplyPreview("rb2", 2L, "newer reply 2", userA, "user", "Owner A", null, "2026-12-03T10:02:00.000Z")
            replyWindowCacheB.record(
                listOf(
                    ThreadRepliesAcceptedProjection(
                        identity = ThreadRepliesScopeIdentity(pageB, parentMessageId = "b5", threadChannelId = "thread-b5"),
                        model = initialThreadRepliesReadModel(listOf(r1), replyCount = 1, limit = InlineThreadReplyPreviewLimit),
                        revision = 1L,
                    )
                )
            )
            val readerB = CanonicalMessageV2DurableLastKnownReader(store = store, replyWindowCache = replyWindowCacheB)
            val payloadStoreB = SharedThreadPayloadStore()
            val repoB =
                SharedThreadStoreTestFakes.FakeConversationRepository(
                    threadResult =
                        DataResult.Content(
                            channelSnapshot(
                                channelId = "channel-2",
                                seqs = (50L..60L).toList(),
                                canLoadMoreBefore = true,
                                canLoadMoreAfter = false,
                                idPrefix = "b",
                            )
                        ),
                    threadReplySummariesProvider = { _, parentIds ->
                        if (MessageId("b5") in parentIds) {
                            DataResult.Content(
                                ThreadReplySummariesSnapshot(
                                    threads =
                                        listOf(
                                            InboxItem(
                                                key = "thread:thread-b5",
                                                kind = InboxItemKind.Thread,
                                                channelId = ChannelId("thread-b5"),
                                                channelName = "reply thread",
                                                threadChannelId = ChannelId("thread-b5"),
                                                parentChannelId = ChannelId("channel-2"),
                                                parentMessageId = MessageId("b5"),
                                                replyCount = 2,
                                                unreadCount = 1,
                                                latestReplies = listOf(r1, r2),
                                            )
                                        ),
                                    followedThreadKeys = setOf("thread:thread-b5"),
                                )
                            )
                        } else {
                            DataResult.Content(ThreadReplySummariesSnapshot(threads = emptyList()))
                        }
                    },
                )
            val logsB = CopyOnWriteArrayList<String>()
            val jobB = SupervisorJob()
            val coroB = CoroutineScope(Dispatchers.Default + jobB)
            val storeB =
                SharedThreadStore(
                    dataSource =
                        SharedThreadDataSource(
                            payloadStore = payloadStoreB,
                            networkApi = SharedThreadStoreTest.FakeThreadApi(),
                            sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                            conversationRepository = repoB,
                            cacheEnvironmentIdProvider = { env },
                            replyCacheIdentityAuthority = { owner },
                            durableLastKnownReader = readerB,
                            durableDbDispatcher = Dispatchers.Unconfined,
                            diagnosticsLogger = logsB::add,
                            isUnifiedMessageStoreEnabled = { true },
                        ),
                    scope = coroB,
                    diagnosticsLogger = logsB::add,
                )
            try {
                storeB.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-2", sourceThreadId = "channel-2", status = "loading")))
                awaitCondition {
                    logsB.any { "thread_reply_windows_seed" in it && "seeded=1" in it } &&
                        logsB.any { "thread_secondary_refresh_result" in it }
                }
                repoB.getThreadReplySummariesRequests.clear()

                // Record fresher replyCount=2 in ledger while SQLite & reply-window cache still hold 1.
                payloadStoreB.recordReplyCountFacts(
                    serverId = serverA,
                    threadId = "channel-2",
                    environmentId = env,
                    principalId = userA,
                    facts = listOf("b5" to SharedThreadReplyCountFact("thread-b5", 2, TimeSource.Monotonic.markNow())),
                )

                val summaryStartedB = CompletableDeferred<Unit>()
                val releaseSummaryB = CompletableDeferred<Unit>()
                repoB.threadReplySummariesStarted = summaryStartedB
                repoB.releaseThreadReplySummaries = releaseSummaryB

                storeB.accept(SharedThreadIntent.JumpToMessage(messageId = "b5", switchToTab = null, unreadThreadPill = false))

                // Frame 1 immediately shows the cached reply preview and lifted replyCount=2, then triggers secondary refresh.
                val frame1 = storeB.state.value.payload
                val anchorNonceB = frame1.focusedMessageRequestNonce
                val frame1Parent = assertNotNull(frame1.messages.firstOrNull { it.id == "b5" })
                assertEquals("b5", frame1.focusedMessageId)
                assertEquals(2, frame1Parent.replyCount)
                assertEquals(listOf("rb1"), frame1Parent.inlineReplies?.replies?.map { it.messageId })
                assertEquals(1, frame1Parent.inlineReplies?.replyCount)

                withTimeout(5_000L) { summaryStartedB.await() }
                releaseSummaryB.complete(Unit)

                awaitCondition {
                    storeB.state.value.payload.messages.firstOrNull { it.id == "b5" }?.inlineReplies?.replies?.size == 2
                }
                val afterB = storeB.state.value.payload
                val parentB = assertNotNull(afterB.messages.firstOrNull { it.id == "b5" })
                assertEquals("b5", afterB.focusedMessageId)
                assertEquals(anchorNonceB, afterB.focusedMessageRequestNonce)
                assertEquals(2, parentB.replyCount)
                assertEquals(1, parentB.unreadReplyCount)
                assertEquals(listOf("rb1", "rb2"), parentB.inlineReplies?.replies?.map { it.messageId })
                assertEquals(0, repoB.getMessageContextRequests.size)
            } finally {
                storeB.clear()
                jobB.cancelAndJoin()
                cacheJobB.cancelAndJoin()
            }
        }

    @Test
    fun locallyCoveredAnchorJumpHydratesUnreadPillOnAuthoritativeOwnerAndPreservesAuthoritativeDeletionOnNonPillJump() =
        withFreshDatabase { db ->
            val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
            val part = partition()
            val owner = ownerIdentity()

            // --- Part 1: Unread-pill jump to a parent already owned authoritatively in threadRepliesSyncHost ---
            val scope1 = SyncScopeKey(part, "channel-1", "channel")
            store.applyCoverage(
                scope = scope1,
                envelopes =
                    (1L..10L).map { seq ->
                        if (seq == 5L) {
                            channelEnvelope(
                                id = "m5",
                                seq = 5L,
                                replyCount = 20,
                                childReplyScope = ReplyScopeRefV2(serverA, "thread-5"),
                            )
                        } else {
                            channelEnvelope(id = "m$seq", seq = seq)
                        }
                    },
                coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.applyCoverage(
                scope = scope1,
                envelopes = (50L..60L).map { seq -> channelEnvelope(id = "m$seq", seq = seq) },
                coverage = CanonicalMessageV2Coverage(50L, 60L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )

            val r18 = ReplyPreview("r18", 18L, "reply 18", userA, "user", "Owner A", null, "2026-12-03T10:18:00.000Z")
            val r19 = ReplyPreview("r19", 19L, "reply 19", userA, "user", "Owner A", null, "2026-12-03T10:19:00.000Z")
            val r20 = ReplyPreview("r20", 20L, "reply 20", userA, "user", "Owner A", null, "2026-12-03T10:20:00.000Z")
            val logs1 = CopyOnWriteArrayList<String>()
            val repo1 =
                SharedThreadStoreTestFakes.FakeConversationRepository(
                    threadResult = DataResult.Content(channelSnapshot(seqs = (50L..60L).toList(), canLoadMoreBefore = true, canLoadMoreAfter = false)),
                    threadReplySummariesProvider = { _, parentIds ->
                        if (MessageId("m5") in parentIds) {
                            DataResult.Content(
                                ThreadReplySummariesSnapshot(
                                    threads =
                                        listOf(
                                            InboxItem(
                                                key = "thread:thread-5",
                                                kind = InboxItemKind.Thread,
                                                channelId = ChannelId("thread-5"),
                                                channelName = "reply thread",
                                                threadChannelId = ChannelId("thread-5"),
                                                parentChannelId = ChannelId("channel-1"),
                                                parentMessageId = MessageId("m5"),
                                                replyCount = 20,
                                                unreadCount = 2,
                                                latestReplies = listOf(r18, r19, r20),
                                            )
                                        ),
                                    followedThreadKeys = setOf("thread:thread-5"),
                                )
                            )
                        } else {
                            DataResult.Content(ThreadReplySummariesSnapshot(threads = emptyList()))
                        }
                    },
                )
            val reader1 = CanonicalMessageV2DurableLastKnownReader(store = store)
            val job1 = SupervisorJob()
            val coro1 = CoroutineScope(Dispatchers.Default + job1)
            val store1 =
                SharedThreadStore(
                    dataSource =
                        SharedThreadDataSource(
                            networkApi = SharedThreadStoreTest.FakeThreadApi(),
                            sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                            conversationRepository = repo1,
                            cacheEnvironmentIdProvider = { env },
                            replyCacheIdentityAuthority = { owner },
                            durableLastKnownReader = reader1,
                            durableDbDispatcher = Dispatchers.Unconfined,
                            diagnosticsLogger = logs1::add,
                            isUnifiedMessageStoreEnabled = { true },
                        ),
                    scope = coro1,
                    diagnosticsLogger = logs1::add,
                )
            try {
                store1.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-1", sourceThreadId = "channel-1", status = "loading")))
                awaitCondition { logs1.any { "thread_secondary_refresh_result" in it } }
                repo1.getThreadReplySummariesRequests.clear()

                // Live ThreadUpdated while viewing [50..60] creates an authoritative (fromLocalCache=false) owner for m5.
                store1.accept(
                    SharedThreadIntent.ApplyRealtimeEvent(
                        event =
                            ThreadUpdated(
                                parentMessageId = MessageId("m5"),
                                threadChannelId = ChannelId("thread-5"),
                                replyCount = 20,
                                lastReplyAt = "2026-12-03T10:20:00.000Z",
                                participantIds = emptyList(),
                                latestReply = r20,
                                syncCoreReplyWindow =
                                    ThreadRepliesSyncWindowEnvelope(
                                        producer = ThreadRepliesSyncWindowProducer,
                                        rootKind = "message",
                                        rootServerId = serverA,
                                        rootMessageId = "m5",
                                        relationKind = "replies",
                                        parentScopeServerId = serverA,
                                        parentScopeKind = "channel",
                                        parentScopeId = "channel-1",
                                        backing = "sync-scope",
                                        windowKind = "sync-scope-window",
                                    ),
                            )
                    )
                )

                val summaryStarted1 = CompletableDeferred<Unit>()
                val releaseSummary1 = CompletableDeferred<Unit>()
                repo1.threadReplySummariesStarted = summaryStarted1
                repo1.releaseThreadReplySummaries = releaseSummary1

                store1.accept(
                    SharedThreadIntent.JumpToMessage(
                        messageId = "m5",
                        switchToTab = null,
                        prewarmThreadChannelId = "thread-5",
                        unreadThreadPill = true,
                    )
                )
                // Frame 1 immediately shows r20 from the live authoritative owner while unread badge hydrates.
                val frame1 = store1.state.value.payload
                val anchorNonce1 = frame1.focusedMessageRequestNonce
                val frame1Parent = assertNotNull(frame1.messages.firstOrNull { it.id == "m5" })
                assertEquals("m5", frame1.focusedMessageId)
                assertEquals(listOf("r20"), frame1Parent.inlineReplies?.replies?.map { it.messageId })
                assertEquals(0, repo1.getMessageContextRequests.size)

                withTimeout(5_000L) { summaryStarted1.await() }
                releaseSummary1.complete(Unit)

                awaitCondition {
                    store1.state.value.payload.messages.firstOrNull { it.id == "m5" }?.unreadReplyCount == 2
                }
                val after1 = store1.state.value.payload
                val parent1 = assertNotNull(after1.messages.firstOrNull { it.id == "m5" })
                assertEquals("m5", after1.focusedMessageId)
                assertEquals(anchorNonce1, after1.focusedMessageRequestNonce)
                assertEquals(20, parent1.replyCount)
                assertEquals(2, parent1.unreadReplyCount)
                assertTrue(parent1.isThreadFollowed)
                assertEquals(listOf("r18", "r19", "r20"), parent1.inlineReplies?.replies?.map { it.messageId })
            } finally {
                store1.clear()
                job1.cancelAndJoin()
            }

            // --- Part 2: Authoritative deletion (5 -> 4) & remembered read thread on non-pill jump ---
            val scope3 = SyncScopeKey(part, "channel-3", "channel")
            store.applyCoverage(
                scope = scope3,
                envelopes =
                    (1L..10L).map { seq ->
                        if (seq == 5L) {
                            channelEnvelope(
                                channelId = "channel-3",
                                id = "c5",
                                seq = 5L,
                                replyCount = 5, // stale SQLite count before reply deletion
                                childReplyScope = ReplyScopeRefV2(serverA, "thread-c5"),
                            )
                        } else {
                            channelEnvelope(channelId = "channel-3", id = "c$seq", seq = seq)
                        }
                    },
                coverage = CanonicalMessageV2Coverage(1L, 10L, reachesOldest = true, headAtVerify = false, source = CanonicalMessageV2SegmentSource.Older),
                revAtRequest = 0L,
                userDriven = true,
            )
            store.applyCoverage(
                scope = scope3,
                envelopes = (50L..60L).map { seq -> channelEnvelope(channelId = "channel-3", id = "c$seq", seq = seq) },
                coverage = CanonicalMessageV2Coverage(50L, 60L, reachesOldest = false, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )

            val rc2 = ReplyPreview("rc2", 2L, "reply 2", userA, "user", "Owner A", null, "2026-12-03T10:02:00.000Z")
            val rc3 = ReplyPreview("rc3", 3L, "reply 3", userA, "user", "Owner A", null, "2026-12-03T10:03:00.000Z")
            val rc4 = ReplyPreview("rc4", 4L, "reply 4", userA, "user", "Owner A", null, "2026-12-03T10:04:00.000Z")
            val logs3 = CopyOnWriteArrayList<String>()
            val repo3 =
                SharedThreadStoreTestFakes.FakeConversationRepository(
                    threadResult =
                        DataResult.Content(
                            channelSnapshot(
                                channelId = "channel-3",
                                seqs = (50L..60L).toList(),
                                canLoadMoreBefore = true,
                                canLoadMoreAfter = false,
                                idPrefix = "c",
                            )
                        ),
                    threadReplySummariesProvider = { _, parentIds ->
                        if (MessageId("c5") in parentIds) {
                            DataResult.Content(
                                ThreadReplySummariesSnapshot(
                                    threads =
                                        listOf(
                                            InboxItem(
                                                key = "thread:thread-c5",
                                                kind = InboxItemKind.Thread,
                                                channelId = ChannelId("thread-c5"),
                                                channelName = "reply thread",
                                                threadChannelId = ChannelId("thread-c5"),
                                                parentChannelId = ChannelId("channel-3"),
                                                parentMessageId = MessageId("c5"),
                                                replyCount = 4, // authoritative deletion lowered 5 -> 4
                                                unreadCount = 0,
                                                latestReplies = listOf(rc2, rc3, rc4),
                                            )
                                        ),
                                    followedThreadKeys = emptySet(),
                                )
                            )
                        } else {
                            DataResult.Content(ThreadReplySummariesSnapshot(threads = emptyList()))
                        }
                    },
                )
            val reader3 = CanonicalMessageV2DurableLastKnownReader(store = store)
            val job3 = SupervisorJob()
            val coro3 = CoroutineScope(Dispatchers.Default + job3)
            val store3 =
                SharedThreadStore(
                    dataSource =
                        SharedThreadDataSource(
                            networkApi = SharedThreadStoreTest.FakeThreadApi(),
                            sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                            conversationRepository = repo3,
                            cacheEnvironmentIdProvider = { env },
                            replyCacheIdentityAuthority = { owner },
                            durableLastKnownReader = reader3,
                            durableDbDispatcher = Dispatchers.Unconfined,
                            diagnosticsLogger = logs3::add,
                            isUnifiedMessageStoreEnabled = { true },
                        ),
                    scope = coro3,
                    diagnosticsLogger = logs3::add,
                )
            try {
                store3.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-3", sourceThreadId = "channel-3", status = "loading")))
                awaitCondition { logs3.any { "thread_secondary_refresh_result" in it } }

                // First jump to c5 hydrates authoritative deletion (replyCount = 4, unreadCount = 0).
                val secondaryResultsBeforeC5 = logs3.count { "thread_secondary_refresh_result" in it }
                store3.accept(SharedThreadIntent.JumpToMessage(messageId = "c5", switchToTab = null, unreadThreadPill = false))
                awaitCondition {
                    store3.state.value.payload.messages.firstOrNull { it.id == "c5" }?.inlineReplies?.replyCount == 4 &&
                        logs3.count { "thread_secondary_refresh_result" in it } > secondaryResultsBeforeC5
                }
                assertEquals(4, store3.state.value.payload.messages.first { it.id == "c5" }.replyCount)

                // Pill jump away to c55 remembers c5 in unreadThreadParents via loadedChannelThreadParents.
                val secondaryResultsBeforeC55 = logs3.count { "thread_secondary_refresh_result" in it }
                store3.accept(SharedThreadIntent.JumpToMessage(messageId = "c55", switchToTab = null, unreadThreadPill = true))
                assertTrue(store3.state.value.payload.messages.any { it.id == "c55" })
                assertTrue("thread-c5" in store3.state.value.unreadThreadParents)
                awaitCondition { logs3.count { "thread_secondary_refresh_result" in it } > secondaryResultsBeforeC55 }
                repo3.getThreadReplySummariesRequests.clear()

                // Non-pill jump back to c5 must preserve authoritative replyCount=4 (not stale SQLite 5)
                // and must NOT trigger a redundant getThreadReplySummaries fetch.
                store3.accept(SharedThreadIntent.JumpToMessage(messageId = "c5", switchToTab = null, unreadThreadPill = false))
                val jumped3 = store3.state.value.payload
                val parent3 = assertNotNull(jumped3.messages.firstOrNull { it.id == "c5" })
                assertEquals("c5", jumped3.focusedMessageId)
                assertEquals(4, parent3.replyCount)
                assertEquals(listOf("rc2", "rc3", "rc4"), parent3.inlineReplies?.replies?.map { it.messageId })
                assertEquals(0, repo3.getMessageContextRequests.size)
                assertEquals(0, repo3.getThreadReplySummariesRequests.size)
            } finally {
                store3.clear()
                job3.cancelAndJoin()
            }
        }

    @Test
    fun localOlderPagingUsesUnifiedReplyPreviewHydratorAndFallsBackOnlineWhenMissingOrBehind() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val owner = ownerIdentity()

        // --- Part A: Proven local older page synthesizes local unified child-thread preview with 0 network calls ---
        val scopeA = SyncScopeKey(part, "channel-older-local", "channel")
        val childScopeA = SyncScopeKey(part, "thread-ol5", "thread")
        store.applyCoverage(
            scope = scopeA,
            envelopes =
                (1L..20L).map { seq ->
                    if (seq == 5L) {
                        channelEnvelope(
                            channelId = "channel-older-local",
                            id = "ol5",
                            seq = 5L,
                            replyCount = 2,
                            childReplyScope = ReplyScopeRefV2(serverA, "thread-ol5"),
                        )
                    } else {
                        channelEnvelope(channelId = "channel-older-local", id = "ol$seq", seq = seq)
                    }
                },
            coverage = CanonicalMessageV2Coverage(1L, 20L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = childScopeA,
            envelopes =
                listOf(
                    replyEnvelope(threadId = "thread-ol5", parentChannelId = "channel-older-local", parentMessageId = "ol5", id = "rol1", seq = 1L, content = "older local reply 1"),
                    replyEnvelope(threadId = "thread-ol5", parentChannelId = "channel-older-local", parentMessageId = "ol5", id = "rol2", seq = 2L, content = "older local reply 2"),
                ),
            coverage = CanonicalMessageV2Coverage(1L, 2L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
            threadParent = CanonicalMessageV2ThreadParent(parentScopeId = "channel-older-local", parentScopeKind = "channel", rootMessageId = "ol5"),
        )
        val logsA = CopyOnWriteArrayList<String>()
        val repoA =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        channelSnapshot(
                            channelId = "channel-older-local",
                            seqs = (11L..20L).toList(),
                            canLoadMoreBefore = true,
                            canLoadMoreAfter = false,
                            idPrefix = "ol",
                        )
                    ),
            )
        val readerA = CanonicalMessageV2DurableLastKnownReader(store = store)
        val jobA = SupervisorJob()
        val coroA = CoroutineScope(Dispatchers.Default + jobA)
        val storeA =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repoA,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = readerA,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        threadPageSizeProvider = { 10 },
                        diagnosticsLogger = logsA::add,
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = coroA,
                diagnosticsLogger = logsA::add,
            )
        try {
            storeA.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-ol", sourceThreadId = "channel-older-local", status = "loading")))
            awaitCondition { logsA.any { "thread_secondary_refresh_result" in it } }
            repoA.getThreadReplySummariesRequests.clear()

            storeA.accept(SharedThreadIntent.LoadOlder)

            val payloadA = storeA.state.value.payload
            val parentA = assertNotNull(payloadA.messages.firstOrNull { it.id == "ol5" })
            assertEquals(2, parentA.replyCount)
            assertEquals(listOf("rol1", "rol2"), parentA.inlineReplies?.replies?.map { it.messageId })
            assertEquals(0, repoA.olderRequests.size, "proven local older page must not hit network")
            assertEquals(0, repoA.getThreadReplySummariesRequests.size, "complete local child-thread replies need no summary fetch")
        } finally {
            storeA.clear()
            jobA.cancelAndJoin()
        }

        // --- Part B: Proven local older page with missing preview online triggers background summary fallback ---
        val scopeB = SyncScopeKey(part, "channel-older-missing", "channel")
        store.applyCoverage(
            scope = scopeB,
            envelopes =
                (1L..20L).map { seq ->
                    if (seq == 5L) {
                        channelEnvelope(
                            channelId = "channel-older-missing",
                            id = "om5",
                            seq = 5L,
                            replyCount = 6,
                        )
                    } else {
                        channelEnvelope(channelId = "channel-older-missing", id = "om$seq", seq = seq)
                    }
                },
            coverage = CanonicalMessageV2Coverage(1L, 20L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        val rom5 = ReplyPreview("rom5", 5L, "server older reply 5", userA, "user", "Owner A", null, "2026-12-03T10:05:00.000Z")
        val rom6 = ReplyPreview("rom6", 6L, "server older reply 6", userA, "user", "Owner A", null, "2026-12-03T10:06:00.000Z")
        val logsB = CopyOnWriteArrayList<String>()
        val repoB =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        channelSnapshot(
                            channelId = "channel-older-missing",
                            seqs = (11L..20L).toList(),
                            canLoadMoreBefore = true,
                            canLoadMoreAfter = false,
                            idPrefix = "om",
                        )
                    ),
                threadReplySummariesProvider = { _, parentIds ->
                    if (MessageId("om5") in parentIds) {
                        DataResult.Content(
                            ThreadReplySummariesSnapshot(
                                threads =
                                    listOf(
                                        InboxItem(
                                            key = "thread:thread-om5",
                                            kind = InboxItemKind.Thread,
                                            channelId = ChannelId("thread-om5"),
                                            channelName = "reply thread",
                                            threadChannelId = ChannelId("thread-om5"),
                                            parentChannelId = ChannelId("channel-older-missing"),
                                            parentMessageId = MessageId("om5"),
                                            replyCount = 6,
                                            unreadCount = 2,
                                            latestReplies = listOf(rom5, rom6),
                                        )
                                    ),
                                followedThreadKeys = setOf("thread:thread-om5"),
                            )
                        )
                    } else {
                        DataResult.Content(ThreadReplySummariesSnapshot(threads = emptyList()))
                    }
                },
            )
        val readerB = CanonicalMessageV2DurableLastKnownReader(store = store)
        val jobB = SupervisorJob()
        val coroB = CoroutineScope(Dispatchers.Default + jobB)
        val storeB =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repoB,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = readerB,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        threadPageSizeProvider = { 10 },
                        diagnosticsLogger = logsB::add,
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = coroB,
                diagnosticsLogger = logsB::add,
            )
        try {
            storeB.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-om", sourceThreadId = "channel-older-missing", status = "loading")))
            awaitCondition { logsB.any { "thread_secondary_refresh_result" in it } }
            repoB.getThreadReplySummariesRequests.clear()

            val summaryStartedB = CompletableDeferred<Unit>()
            val releaseSummaryB = CompletableDeferred<Unit>()
            repoB.threadReplySummariesStarted = summaryStartedB
            repoB.releaseThreadReplySummaries = releaseSummaryB

            storeB.accept(SharedThreadIntent.LoadOlder)
            assertEquals(0, repoB.olderRequests.size, "local older page still skips network older fetch")
            assertNotNull(storeB.state.value.payload.messages.firstOrNull { it.id == "om5" })

            withTimeout(5_000L) { summaryStartedB.await() }
            assertTrue(repoB.getThreadReplySummariesRequests.any { (_, ids) -> MessageId("om5") in ids })
            releaseSummaryB.complete(Unit)

            awaitCondition {
                storeB.state.value.payload.messages.firstOrNull { it.id == "om5" }?.inlineReplies?.replies?.size == 2
            }
            val parentB = assertNotNull(storeB.state.value.payload.messages.firstOrNull { it.id == "om5" })
            assertEquals(6, parentB.replyCount)
            assertEquals(2, parentB.unreadReplyCount)
            assertEquals(listOf("rom5", "rom6"), parentB.inlineReplies?.replies?.map { it.messageId })
            assertEquals(0, repoB.olderRequests.size)
        } finally {
            storeB.clear()
            jobB.cancelAndJoin()
        }

        // --- Part C: Offline durable stand-in older page with missing preview must NOT fire summary request ---
        val repoC =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Error(ScreenError(code = "network_error", retryable = true)),
            )
        val jobC = SupervisorJob()
        val coroC = CoroutineScope(Dispatchers.Default + jobC)
        val storeC =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repoC,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = readerB,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        threadPageSizeProvider = { 10 },
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = coroC,
            )
        try {
            storeC.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-om-off", sourceThreadId = "channel-older-missing", status = "loading")))
            assertTrue(storeC.state.value.payload.durableLastKnown)
            assertTrue(storeC.state.value.payload.mainLoadFailed)
            assertEquals((11L..20L).toList(), storeC.state.value.payload.messages.mapNotNull { it.seq })
            repoC.getThreadReplySummariesRequests.clear()

            storeC.accept(SharedThreadIntent.LoadOlder)
            assertTrue(storeC.state.value.payload.messages.any { it.id == "om5" })
            assertEquals(0, repoC.olderRequests.size)
            assertEquals(0, repoC.getThreadReplySummariesRequests.size, "offline stand-in older page must not issue network summary request")
        } finally {
            storeC.clear()
            jobC.cancelAndJoin()
        }
    }

    @Test
    fun localNewerPagingUsesUnifiedReplyPreviewHydratorAndFallsBackOnlineWhenMissing() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val part = partition()
        val owner = ownerIdentity()

        // --- Part A: Complete local child-thread replies on local newer page -> 0 network requests ---
        val scopeA = SyncScopeKey(part, "channel-newer-local", "channel")
        val childScopeA = SyncScopeKey(part, "thread-nl15", "thread")
        store.applyCoverage(
            scope = scopeA,
            envelopes =
                (1L..20L).map { seq ->
                    if (seq == 15L) {
                        channelEnvelope(
                            channelId = "channel-newer-local",
                            id = "nl15",
                            seq = 15L,
                            replyCount = 2,
                            childReplyScope = ReplyScopeRefV2(serverA, "thread-nl15"),
                        )
                    } else {
                        channelEnvelope(channelId = "channel-newer-local", id = "nl$seq", seq = seq)
                    }
                },
            coverage = CanonicalMessageV2Coverage(1L, 20L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = childScopeA,
            envelopes =
                listOf(
                    replyEnvelope(threadId = "thread-nl15", parentChannelId = "channel-newer-local", parentMessageId = "nl15", id = "rnl1", seq = 1L, content = "newer local reply 1"),
                    replyEnvelope(threadId = "thread-nl15", parentChannelId = "channel-newer-local", parentMessageId = "nl15", id = "rnl2", seq = 2L, content = "newer local reply 2"),
                ),
            coverage = CanonicalMessageV2Coverage(1L, 2L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
            threadParent = CanonicalMessageV2ThreadParent(parentScopeId = "channel-newer-local", parentScopeKind = "channel", rootMessageId = "nl15"),
        )
        val logsA = CopyOnWriteArrayList<String>()
        val repoA =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        channelSnapshot(
                            channelId = "channel-newer-local",
                            seqs = (1L..10L).toList(),
                            canLoadMoreBefore = false,
                            canLoadMoreAfter = true,
                            idPrefix = "nl",
                        )
                    ),
            )
        val readerA = CanonicalMessageV2DurableLastKnownReader(store = store)
        val jobA = SupervisorJob()
        val coroA = CoroutineScope(Dispatchers.Default + jobA)
        val storeA =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repoA,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = readerA,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        threadPageSizeProvider = { 10 },
                        diagnosticsLogger = logsA::add,
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = coroA,
                diagnosticsLogger = logsA::add,
            )
        try {
            storeA.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-nl", sourceThreadId = "channel-newer-local", status = "loading")))
            awaitCondition { logsA.any { "thread_secondary_refresh_result" in it } }
            repoA.getThreadReplySummariesRequests.clear()

            storeA.accept(SharedThreadIntent.LoadNewer)

            val parentA = assertNotNull(storeA.state.value.payload.messages.firstOrNull { it.id == "nl15" })
            assertEquals(2, parentA.replyCount)
            assertEquals(listOf("rnl1", "rnl2"), parentA.inlineReplies?.replies?.map { it.messageId })
            assertEquals(0, repoA.newerRequests.size, "proven local newer page must not hit network")
            assertEquals(0, repoA.getThreadReplySummariesRequests.size, "complete local child-thread replies need no summary fetch")
        } finally {
            storeA.clear()
            jobA.cancelAndJoin()
        }

        // --- Part B: Local newer page with one local child-thread parent AND one missing parent hydrates missing online ---
        val scopeB = SyncScopeKey(part, "channel-newer-missing", "channel")
        val childScopeB = SyncScopeKey(part, "thread-nm15", "thread")
        store.applyCoverage(
            scope = scopeB,
            envelopes =
                (1L..20L).map { seq ->
                    when (seq) {
                        15L ->
                            channelEnvelope(
                                channelId = "channel-newer-missing",
                                id = "nm15",
                                seq = 15L,
                                replyCount = 2,
                                childReplyScope = ReplyScopeRefV2(serverA, "thread-nm15"),
                            )
                        18L ->
                            channelEnvelope(
                                channelId = "channel-newer-missing",
                                id = "nm18",
                                seq = 18L,
                                replyCount = 8,
                            )
                        else -> channelEnvelope(channelId = "channel-newer-missing", id = "nm$seq", seq = seq)
                    }
                },
            coverage = CanonicalMessageV2Coverage(1L, 20L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        store.applyCoverage(
            scope = childScopeB,
            envelopes =
                listOf(
                    replyEnvelope(threadId = "thread-nm15", parentChannelId = "channel-newer-missing", parentMessageId = "nm15", id = "rnm1", seq = 1L, content = "local nm15 reply 1"),
                    replyEnvelope(threadId = "thread-nm15", parentChannelId = "channel-newer-missing", parentMessageId = "nm15", id = "rnm2", seq = 2L, content = "local nm15 reply 2"),
                ),
            coverage = CanonicalMessageV2Coverage(1L, 2L, reachesOldest = true, headAtVerify = true, source = CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
            threadParent = CanonicalMessageV2ThreadParent(parentScopeId = "channel-newer-missing", parentScopeKind = "channel", rootMessageId = "nm15"),
        )
        val rnm7 = ReplyPreview("rnm7", 7L, "server nm18 reply 7", userA, "user", "Owner A", null, "2026-12-03T10:07:00.000Z")
        val rnm8 = ReplyPreview("rnm8", 8L, "server nm18 reply 8", userA, "user", "Owner A", null, "2026-12-03T10:08:00.000Z")
        val logsB = CopyOnWriteArrayList<String>()
        val repoB =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        channelSnapshot(
                            channelId = "channel-newer-missing",
                            seqs = (1L..10L).toList(),
                            canLoadMoreBefore = false,
                            canLoadMoreAfter = true,
                            idPrefix = "nm",
                        )
                    ),
                threadReplySummariesProvider = { _, parentIds ->
                    if (MessageId("nm18") in parentIds) {
                        DataResult.Content(
                            ThreadReplySummariesSnapshot(
                                threads =
                                    listOf(
                                        InboxItem(
                                            key = "thread:thread-nm18",
                                            kind = InboxItemKind.Thread,
                                            channelId = ChannelId("thread-nm18"),
                                            channelName = "reply thread",
                                            threadChannelId = ChannelId("thread-nm18"),
                                            parentChannelId = ChannelId("channel-newer-missing"),
                                            parentMessageId = MessageId("nm18"),
                                            replyCount = 8,
                                            unreadCount = 3,
                                            latestReplies = listOf(rnm7, rnm8),
                                        )
                                    ),
                                followedThreadKeys = setOf("thread:thread-nm18"),
                            )
                        )
                    } else {
                        DataResult.Content(ThreadReplySummariesSnapshot(threads = emptyList()))
                    }
                },
            )
        val readerB = CanonicalMessageV2DurableLastKnownReader(store = store)
        val jobB = SupervisorJob()
        val coroB = CoroutineScope(Dispatchers.Default + jobB)
        val storeB =
            SharedThreadStore(
                dataSource =
                    SharedThreadDataSource(
                        networkApi = SharedThreadStoreTest.FakeThreadApi(),
                        sessionStore = InMemoryRaftAuthSessionStore(owner.session),
                        conversationRepository = repoB,
                        cacheEnvironmentIdProvider = { env },
                        replyCacheIdentityAuthority = { owner },
                        durableLastKnownReader = readerB,
                        durableDbDispatcher = Dispatchers.Unconfined,
                        threadPageSizeProvider = { 10 },
                        diagnosticsLogger = logsB::add,
                        isUnifiedMessageStoreEnabled = { true },
                    ),
                scope = coroB,
                diagnosticsLogger = logsB::add,
            )
        try {
            storeB.accept(SharedThreadIntent.Start(RaftThreadScreenPayload(instanceId = "ch-nm", sourceThreadId = "channel-newer-missing", status = "loading")))
            awaitCondition { logsB.any { "thread_secondary_refresh_result" in it } }
            repoB.getThreadReplySummariesRequests.clear()

            val summaryStartedB = CompletableDeferred<Unit>()
            val releaseSummaryB = CompletableDeferred<Unit>()
            repoB.threadReplySummariesStarted = summaryStartedB
            repoB.releaseThreadReplySummaries = releaseSummaryB

            storeB.accept(SharedThreadIntent.LoadNewer)
            assertEquals(0, repoB.newerRequests.size, "local newer page still skips network newer fetch")
            // Frame 1 immediately renders nm15's locally synthesized child-thread preview while nm18 hydrates.
            val frame1Nm15 = assertNotNull(storeB.state.value.payload.messages.firstOrNull { it.id == "nm15" })
            assertEquals(listOf("rnm1", "rnm2"), frame1Nm15.inlineReplies?.replies?.map { it.messageId })

            withTimeout(5_000L) { summaryStartedB.await() }
            assertTrue(repoB.getThreadReplySummariesRequests.any { (_, ids) -> MessageId("nm18") in ids })
            releaseSummaryB.complete(Unit)

            awaitCondition {
                storeB.state.value.payload.messages.firstOrNull { it.id == "nm18" }?.inlineReplies?.replies?.size == 2
            }
            val afterB = storeB.state.value.payload
            val afterNm15 = assertNotNull(afterB.messages.firstOrNull { it.id == "nm15" })
            val afterNm18 = assertNotNull(afterB.messages.firstOrNull { it.id == "nm18" })
            assertEquals(listOf("rnm1", "rnm2"), afterNm15.inlineReplies?.replies?.map { it.messageId })
            assertEquals(8, afterNm18.replyCount)
            assertEquals(3, afterNm18.unreadReplyCount)
            assertEquals(listOf("rnm7", "rnm8"), afterNm18.inlineReplies?.replies?.map { it.messageId })
            assertEquals(0, repoB.newerRequests.size)
        } finally {
            storeB.clear()
            jobB.cancelAndJoin()
        }
    }
}
