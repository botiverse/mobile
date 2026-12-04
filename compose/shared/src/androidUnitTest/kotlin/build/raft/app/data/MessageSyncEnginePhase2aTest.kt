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
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.CanonicalMessageV2ThreadParent
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.app.network.sync.MessagePreviewSource
import build.raft.app.network.sync.MessageRefV2
import build.raft.app.network.sync.MessageSyncScopeChangeEvent
import build.raft.app.network.sync.MessageSyncScopeChangeReason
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
import kotlin.test.assertTrue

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
}
