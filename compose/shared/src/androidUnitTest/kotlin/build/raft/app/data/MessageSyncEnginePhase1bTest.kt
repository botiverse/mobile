@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProvenance
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2Coverage
import build.raft.app.network.sync.CanonicalMessageV2DurableAccessEvictor
import build.raft.app.network.sync.CanonicalMessageV2DurableLastKnownReader
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2PreviewCommitResult
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.CanonicalMessageV2ThreadParent
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.MessagePreviewIngestionCoordinator
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.app.network.sync.MessagePreviewSource
import build.raft.app.network.sync.MessageRefV2
import build.raft.app.network.sync.MessageSyncScopeChangeReason
import build.raft.app.network.sync.MessageSyncScopeInvalidationBus
import build.raft.app.network.sync.MessageSyncScopeObserver
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyMembershipV2
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ReplyScopeRefV2
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.ScopedMessagePreviewCandidate
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesReadModel
import build.raft.app.network.sync.toJsonObject
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope
import build.raft.app.network.sync.ThreadRepliesSyncWindowProducer
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.extractInboxItemMessagePreviews
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.shared.data.local.RaftDatabase
import build.raft.app.shell.MobilePhoneTabCountStore
import build.raft.app.shell.RaftBesideMemoryRepository
import build.raft.app.thread.QuestionCardLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadOpenEnd
import build.raft.app.thread.ThreadOpenFrameInputs
import build.raft.app.thread.ThreadOpenFrameRows
import build.raft.app.thread.ThreadOpenTraceSession
import build.raft.app.thread.ThreadUnifiedLoadingSlot
import build.raft.app.thread.UnifiedLocalMemberProfile
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.applyUnifiedLocalThreadOpen
import build.raft.app.thread.applyUnifiedScopeProjectionToPayload
import build.raft.app.thread.foldProcessWideThreadUpdatedIntoReplyCaches
import build.raft.app.thread.questionCardLayout
import build.raft.app.thread.resolveThreadUnifiedLoadingState
import build.raft.app.thread.shouldUseSilentFirstFrameCalibration
import build.raft.app.thread.threadActionCard
import build.raft.app.thread.withUnifiedLocalChildThreadInlineReplies
import build.raft.messagesync.core.MessageWindowDirection
import build.raft.messagesync.core.MessageWindowProof
import build.raft.messagesync.core.ScopeCoverageSummary
import build.raft.messagesync.core.evaluateMessageWindowSegment
import build.raft.messagesync.core.evaluateThreadIdNonBodyEvolution
import build.raft.messagesync.core.isMessageBehindServerHistoryCutoff
import build.raft.messagesync.core.staleThreadPreviewScopeIdToDelete
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unified Message Sync Engine Phase 1b (RFC v9) end-to-end verification against real in-memory
 * SQLite (`slock_cache_v4.db` schema) and real MMKV-backed [RaftPendingOutboxStore]:
 * - Before/after loading-placeholder & TTFC comparison (flag ON vs flag OFF) for 1-reply thread
 *   opened from Activity & Channel, plus cold-miss `<= 1` loader cap.
 * - Strict `botiverse/slock#18192` revision isolation (`latestActivityBodyRevision` never compared
 *   against `parentMessageId`).
 * - Flag OFF strict zero-read / zero-write isolation on `messagePreviewEntity`.
 * - RFC v8 §7.1 transient `threadId` non-body evolution + atomic stale preview deletion.
 * - Per-server independent scope eviction + `historyLimited == true` server cutoff boundary.
 * - Retired `mobile_unified_message_store_v0` stays unregistered and always active in production.
 * - Tenny's 4 §6.3 guardrails: Settings clear local cache preserves MMKV outbox; sign-out unchecked
 *   preserves cache & fences writes; sign-out checked clears both; same-account re-login blocks
 *   cached display until channel-list reconciliation; preserved MMKV outbox never auto-sends on
 *   re-login and prompts Send / Discard.
 */
class MessageSyncEnginePhase1bTest {
    private val env = "https://api.raft.build"
    private val serverA = "server-a"
    private val serverB = "server-b"
    private val userA = "user-a"
    private val userB = "user-b"

    private fun partition(principal: String = userA, server: String = serverA): DurablePartitionKey =
        DurablePartitionKey(
            environmentId = env,
            serverId = server,
            principalId = principal,
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
        )

    private fun withDatabase(block: suspend (JdbcSqliteDriver, RaftSqlDatabase) -> Unit) {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            RaftDatabase.Schema.create(driver).value
            runBlocking { block(driver, RaftSqlDatabase(driver)) }
        }
    }

    private fun countPreviewRows(driver: JdbcSqliteDriver, serverId: String? = null, scopeId: String? = null): Long {
        val clauses = mutableListOf<String>()
        if (serverId != null) clauses += "serverId = ?"
        if (scopeId != null) clauses += "scopeId = ?"
        val sql = "SELECT COUNT(*) FROM messagePreviewEntity" + if (clauses.isEmpty()) "" else " WHERE ${clauses.joinToString(" AND ")}"
        return driver.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                cursor.next()
                QueryResult.Value(cursor.getLong(0) ?: 0L)
            },
            parameters = clauses.size,
            binders = {
                var idx = 0
                if (serverId != null) bindString(idx++, serverId)
                if (scopeId != null) bindString(idx++, scopeId)
            },
        ).value
    }

    @Test
    fun oneReplyThreadOpenedFromActivityHasZeroLoadersFlagOnVsTwoLoadersFlagOffAndMeasuresTtfc() = withDatabase { driver, db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val coordinator = MessagePreviewIngestionCoordinator(engine = engine, nowMillis = { 10_000L })
        val reader = CanonicalMessageV2DurableLastKnownReader(
            store = store,
            previewKnownReplyCountFallback = engine::cachedPreviewKnownReplyCount,
        )

        val item = InboxItem(
            key = "thread:th-1",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("ch-1"),
            channelName = "general",
            threadChannelId = ChannelId("th-1"),
            parentChannelId = ChannelId("ch-1"),
            parentChannelKind = ConversationKind.Channel,
            parentChannelType = "channel",
            parentMessageId = MessageId("m-parent"),
            parentMessagePreview = "Parent question from Activity",
            parentMessageBodyRevision = "2",
            parentMessageSenderId = "u-owner",
            parentMessageCreatedAt = "2026-12-03T10:00:00Z",
            latestActivityMessageId = MessageId("m-reply-1"),
            latestActivityPreview = "Single reply preview",
            latestActivityBodyRevision = "5",
            latestActivityAt = "2026-12-03T10:01:00Z",
            latestActivitySenderId = "u-replier",
            latestActivitySenderName = "Bob",
            latestActivitySenderKind = MemberKind.Human,
            replyCount = 1,
        )

        val part = partition()
        val gen = engine.partitionGeneration(part)

        // Flag OFF baseline: ZERO writes to messagePreviewEntity, ZERO reads, 2 concurrent loaders.
        val skipped = coordinator.ingestActivityItems(
            partition = part,
            items = listOf(item),
            expectedPartitionGeneration = gen,
            unifiedMessageStoreEnabled = false,
        )
        assertTrue(skipped.skippedFlagOff)
        assertEquals(0L, countPreviewRows(driver))

        val routePayload = RaftThreadScreenPayload(
            surfaceKind = RaftThreadSurfaceKind.ReplyThread,
            instanceId = "th-1",
            sourceThreadId = "th-1",
            streamChannelId = "th-1",
            parentChannelId = "ch-1",
            parentMessageId = "m-parent",
            originParentMessageId = "m-parent",
            originStatus = "loading",
            status = "loading",
        )

        val flagOffOpened = applyUnifiedLocalThreadOpen(
            routePayload = routePayload,
            baseDurablePayload = null,
            reader = reader,
            partition = part,
            threadChannelId = "th-1",
            currentUserId = userA,
            unifiedMessageStoreEnabled = false,
        )
        assertNull(flagOffOpened, "flag OFF must perform zero unified preview reads")

        val flagOffLoadingDecision = resolveThreadUnifiedLoadingState(
            unifiedMessageStoreEnabled = false,
            silentFirstFrameCalibration = false,
            originLoading = true,
            replySkeletonLoading = true,
            olderLoading = false,
            newerLoading = false,
        )
        assertEquals(2, flagOffLoadingDecision.visibleLoadingPlaceholderCount, "legacy flag-OFF path shows 2 stacked loaders")

        // Flag ON: ingest Activity previews -> instant parent + 1 reply with 0 visible loaders!
        val ingested = coordinator.ingestActivityItems(
            partition = part,
            items = listOf(item),
            expectedPartitionGeneration = gen,
            unifiedMessageStoreEnabled = true,
        )
        assertFalse(ingested.skippedFlagOff)
        assertEquals(2L, countPreviewRows(driver))

        val flagOnOpened = applyUnifiedLocalThreadOpen(
            routePayload = routePayload,
            baseDurablePayload = null,
            reader = reader,
            partition = part,
            threadChannelId = "th-1",
            currentUserId = userA,
            unifiedMessageStoreEnabled = true,
            fallbackKnownReplyCount = 1,
        )
        assertNotNull(flagOnOpened)
        assertEquals("loaded", flagOnOpened.originStatus)
        assertEquals("Parent question from Activity", flagOnOpened.originMessage?.body)
        assertTrue(flagOnOpened.originNeedsSilentHydration)
        assertEquals(listOf("m-reply-1"), flagOnOpened.messages.map { it.id })
        assertEquals("Single reply preview", flagOnOpened.messages.single().body)
        assertTrue(flagOnOpened.silentFirstFrameCalibration)

        val flagOnLoadingDecision = resolveThreadUnifiedLoadingState(
            unifiedMessageStoreEnabled = true,
            silentFirstFrameCalibration = flagOnOpened.silentFirstFrameCalibration,
            originLoading = flagOnOpened.originStatus == "loading",
            replySkeletonLoading = flagOnOpened.status == "loading",
            olderLoading = false,
            newerLoading = false,
        )
        assertEquals(0, flagOnLoadingDecision.visibleLoadingPlaceholderCount, "flag ON 1-reply thread opens with 0 visible loaders")
        assertNull(flagOnLoadingDecision.activeSlot)

        // Verify ThreadOpenTraceSession records first_content_ms (TTFC) and visible_loading_placeholder_count = 0.
        var traceClock = 1_000L
        val session = ThreadOpenTraceSession(
            surfaceKind = "thread",
            openKind = "latest",
            sampleRate = 1.0,
            recordCondition = "trace_sample",
            viewKey = "th-1",
            nowMs = { traceClock },
            nowEpochMs = { 1_700_000_000_000L + traceClock },
        )
        traceClock = 1_012L
        val emptyRows = object : ThreadOpenFrameRows {
            override val count: Int = 0
            override val totalItems: Int = 0
            override val viewportWidth: Int = 390
            override val viewportHeight: Int = 844
            override val contentPadding: Int = 0
            override fun key(index: Int): Any = index
            override fun offset(index: Int): Int = 0
            override fun size(index: Int): Int = 0
        }
        session.onFrame(
            rows = emptyRows,
            inputs = ThreadOpenFrameInputs().apply {
                status = "content"
                messageRows = flagOnOpened.messages.size
                durableLastKnown = true
                visibleLoadingPlaceholderCount = flagOnLoadingDecision.visibleLoadingPlaceholderCount
                hasOriginContent = flagOnOpened.originMessage != null
            },
        )
        session.finishAndReport(ThreadOpenEnd.Stable)
        assertEquals(12L, session.firstContentMs)
        assertEquals(0, session.firstFrameLoadingPlaceholderCount)
        assertEquals(0, session.maxVisibleLoadingPlaceholderCount)
    }

    @Test
    fun oneReplyThreadFromChannelSummaryPrePopulatesAndTrueColdMissCapsAtOneLoader() = withDatabase { driver, db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 20_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val coordinator = MessagePreviewIngestionCoordinator(engine = engine, nowMillis = { 20_000L })
        val reader = CanonicalMessageV2DurableLastKnownReader(
            store = store,
            previewKnownReplyCountFallback = engine::cachedPreviewKnownReplyCount,
        )

        val part = partition()
        val projection = ThreadRepliesAcceptedProjection(
            identity = ThreadRepliesScopeIdentity(
                page = ThreadRepliesPageIdentity(
                    serverId = serverA,
                    principalId = userA,
                    parentScopeKind = "channel",
                    parentScopeId = "ch-1",
                ),
                parentMessageId = "m-parent-2",
                threadChannelId = "th-2",
            ),
            model = ThreadRepliesReadModel(
                replies = listOf(
                    ReplyPreview(
                        messageId = "m-reply-ch",
                        seq = 1L,
                        content = "Channel summary reply",
                        senderId = "u-2",
                        senderType = "human",
                        senderName = "Alice",
                        createdAt = "2026-12-03T11:00:00Z",
                        truncated = false,
                        bodyRevision = "3",
                    ),
                ),
                replyCount = 1,
                snapshotSeq = 1L,
            ),
            revision = 1L,
            fromLocalCache = false,
        )

        val report = coordinator.ingestChannelThreadSummaries(
            partition = part,
            projections = listOf(projection),
            expectedPartitionGeneration = engine.partitionGeneration(part),
            unifiedMessageStoreEnabled = true,
        )
        assertEquals(1, report.previewsWritten)
        assertEquals(1L, countPreviewRows(driver, serverA, "th-2"))

        val silentCalibration = shouldUseSilentFirstFrameCalibration(
            unifiedMessageStoreEnabled = true,
            durableLastKnown = true,
            durableReachedOldest = false,
            mainLoadFailed = false,
            localReplyCount = 1,
            knownReplyCount = 1,
            hasTruncatedLocalReply = false,
            originReady = true,
        )
        assertTrue(silentCalibration)

        // True cold miss: originLoading=true AND replySkeletonLoading=true -> single arbiter caps at <= 1 loader.
        val coldMiss = resolveThreadUnifiedLoadingState(
            unifiedMessageStoreEnabled = true,
            silentFirstFrameCalibration = false,
            originLoading = true,
            replySkeletonLoading = true,
            olderLoading = true,
            newerLoading = false,
        )
        assertEquals(1, coldMiss.visibleLoadingPlaceholderCount)
        assertEquals(ThreadUnifiedLoadingSlot.ReplySkeleton, coldMiss.activeSlot)
        assertFalse(coldMiss.showOriginLoadingPlaceholder)
        assertTrue(coldMiss.showReplyLoadingSkeleton)
        assertFalse(coldMiss.showOlderLoadingIndicator)
    }

    @Test
    fun latestActivityBodyRevisionNeverBindsToParentMessageId() {
        val item = InboxItem(
            key = "thread:th-rev",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("ch-1"),
            channelName = "general",
            threadChannelId = ChannelId("th-rev"),
            parentChannelId = ChannelId("ch-1"),
            parentChannelKind = ConversationKind.Channel,
            parentChannelType = "channel",
            parentMessageId = MessageId("m-parent"),
            parentMessagePreview = "Parent text",
            parentMessageBodyRevision = "2",
            latestActivityMessageId = MessageId("m-attach-reply"),
            // Server attachment-only fallback copies parent text into latestActivityPreview,
            // while latestActivityBodyRevision still belongs strictly to latestActivityMessageId.
            latestActivityPreview = "Parent text",
            latestActivityBodyRevision = "9",
            replyCount = 1,
        )
        val candidates = extractInboxItemMessagePreviews(item, writtenAtMs = 100L)
        val parentCandidate = candidates.firstOrNull { it.preview.id == "m-parent" }
        assertNotNull(parentCandidate)
        assertEquals("2", parentCandidate.preview.bodyRevision, "parent must keep parentMessageBodyRevision=2, NEVER latestActivityBodyRevision=9")
        // Attachment-only reply whose preview copied parent text is NOT written as a misleading reply body stub.
        assertNull(candidates.firstOrNull { it.preview.id == "m-attach-reply" })
    }

    @Test
    fun threadIdEvolutionIsNonBodyAndMaterializedLocalThreadDeletesStalePreviewsAtomically() = withDatabase { driver, db ->
        // 1. Pure rule: threadId change on a message row is a non-body update (no body refetch / hydration).
        val evolution = evaluateThreadIdNonBodyEvolution(
            storedThreadId = "canonical-fallback-t1",
            incomingThreadId = "local-materialized-t1",
        )
        assertEquals("local-materialized-t1", evolution.effectiveThreadId)
        assertEquals("canonical-fallback-t1", evolution.stalePreviewThreadIdToDelete)
        assertFalse(evolution.needsFullHydration)
        assertEquals(
            "canonical-fallback-t1",
            staleThreadPreviewScopeIdToDelete("canonical-fallback-t1", "local-materialized-t1"),
        )
        assertNull(staleThreadPreviewScopeIdToDelete("local-materialized-t1", "local-materialized-t1"))

        // 2. Storage atomic cleanup: deleting stale previews under old fallback threadId preserves new materialized scope.
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 5_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val part = partition()
        val gen = engine.partitionGeneration(part)

        val oldScope = SyncScopeKey(part, "canonical-fallback-t1", "thread")
        val newScope = SyncScopeKey(part, "local-materialized-t1", "thread")
        engine.upsertPreviews(
            scope = oldScope,
            previews = listOf(
                MessagePreviewRecord(
                    id = "m-1",
                    content = "Stale fallback preview",
                    source = MessagePreviewSource.ActivityReply,
                    writtenAtMs = 5_000L,
                ),
            ),
            expectedPartitionGeneration = gen,
            knownReplyCount = 1,
        )
        engine.upsertPreviews(
            scope = newScope,
            previews = listOf(
                MessagePreviewRecord(
                    id = "m-1",
                    content = "Materialized local preview",
                    source = MessagePreviewSource.ActivityReply,
                    writtenAtMs = 5_001L,
                ),
            ),
            expectedPartitionGeneration = gen,
            knownReplyCount = 1,
        )
        assertEquals(1L, countPreviewRows(driver, serverA, "canonical-fallback-t1"))
        assertEquals(1L, countPreviewRows(driver, serverA, "local-materialized-t1"))

        val deleted = engine.clearStaleThreadPreviewsOnMaterializedId(
            partition = part,
            oldThreadScopeId = "canonical-fallback-t1",
            newThreadScopeId = "local-materialized-t1",
        )
        assertEquals(1, deleted)
        assertEquals(0L, countPreviewRows(driver, serverA, "canonical-fallback-t1"))
        assertEquals(1L, countPreviewRows(driver, serverA, "local-materialized-t1"))
        assertNull(engine.cachedPreviewKnownReplyCount(oldScope))
        assertEquals(1, engine.cachedPreviewKnownReplyCount(newScope))
    }

    @Test
    fun perServerScopeEvictionAndServerHistoryCutoffAreStrictlyIsolated() = withDatabase { driver, db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 30_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val evictor = CanonicalMessageV2DurableAccessEvictor(engine = engine)

        val partA = partition(userA, serverA)
        val partB = partition(userA, serverB)
        listOf(partA, partB).forEach { part ->
            val gen = engine.partitionGeneration(part)
            val chScope = SyncScopeKey(part, "ch-shared", "channel")
            val thScope = SyncScopeKey(part, "th-shared", "thread")
            // Persist cursor rows so reconcileServerVisibleScopes sees both channel and child thread.
            store.upsertScopeBaselineForTest(chScope, parentScopeId = null)
            store.upsertScopeBaselineForTest(thScope, parentScopeId = "ch-shared")
            engine.upsertPreviews(
                scope = thScope,
                previews = listOf(
                    MessagePreviewRecord(
                        id = "m-shared",
                        content = "Shared channel reply",
                        source = MessagePreviewSource.ChannelReplySummary,
                        writtenAtMs = 30_000L,
                    ),
                ),
                expectedPartitionGeneration = gen,
                knownReplyCount = 1,
            )
        }

        // Server B revokes ch-shared; Server A still has it.
        val evictedB = evictor.reconcileServerVisibleScopes(
            partition = partB,
            authoritativeVisibleScopeIds = setOf("ch-other"),
        )
        assertEquals(setOf("ch-shared", "th-shared"), evictedB.map { it.scopeId }.toSet())
        assertEquals(0L, countPreviewRows(driver, serverB, "th-shared"))
        assertEquals(1L, countPreviewRows(driver, serverA, "th-shared"), "Server A partition must remain untouched")

        // 30-day history window strictly obeys server flag & cutoff timestamp (never device clock).
        val historyLimitedSeg = assertNotNull(
            evaluateMessageWindowSegment(
                MessageWindowProof(
                    direction = MessageWindowDirection.Latest,
                    coveredAfterSeq = 0L,
                    coveredThroughSeq = 20L,
                    completeThroughLatest = true,
                    historyLimited = true,
                    serverHistoryCutoffIso = "2026-11-03T00:00:00Z",
                ),
            ),
        )
        assertFalse(historyLimitedSeg.reachesOldest, "historyLimited == true must NEVER set reachesOldest = 1")
        assertTrue(isMessageBehindServerHistoryCutoff("2026-11-01T00:00:00Z", historyLimited = true, serverHistoryCutoffIso = "2026-11-03T00:00:00Z"))
        assertFalse(isMessageBehindServerHistoryCutoff("2026-11-04T00:00:00Z", historyLimited = true, serverHistoryCutoffIso = "2026-11-03T00:00:00Z"))
        assertFalse(isMessageBehindServerHistoryCutoff("2026-11-01T00:00:00Z", historyLimited = true, serverHistoryCutoffIso = null))
    }

    @Test
    fun unifiedMessageStoreFlagIsRetiredAndUnregistered() {
        assertFalse("mobile_unified_message_store_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
    }

    @Test
    fun tennyGuardrailsLifecycleCacheClearSignOutReLoginReconcileAndPreservedOutboxPrompt() = withDatabase { driver, db ->
        val prefs = InMemoryRaftKeyValueStore()
        val outboxKv = InMemoryRaftKeyValueStore()
        val outboxStore = RaftPendingOutboxStore(outboxKv)
        val journal = ThreadPendingSendJournal(outboxStore, nowMillis = { 50_000L })
        val reLoginGate = AccountReLoginReconciliationGate(prefs)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val sqlStore = SqlDelightCanonicalMessageV2Store(database = db, now = { 50_000L })
            val engine = CanonicalMessageV2GenerationEngine(
                coordinator = CanonicalMessageV2BaselineCoordinator(),
                store = sqlStore,
                snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
            )
            val offline = RaftOfflineResourceCache(
                rows = SqlDelightRaftOfflineResourceRows(db),
                environmentId = { env },
                scope = scope,
            )
            val accountLocalData = AccountLocalData(
                homeSavedStateCache = SharedHomeSavedStateCache(offline.resource(SavedListResourceSpec)),
                offlineResourceCache = offline,
                homeRowHints = HomeRowHintPersistStorage(prefs),
                activityFirstPages = SharedActivityPersistStorage(prefs),
                notificationPreferences = SettingsServerNotificationLastKnownStore(prefs),
                messageEngine = engine,
                memberAvatarRefStore = RaftMemberAvatarRefStore(prefs),
                jointConnectionsCache = { RaftKeyedSnapshotCache() },
                agentDetailCache = RaftKeyedSnapshotCache(),
                replyWindowCache = RaftThreadReplyWindowCache(SqlDelightRaftThreadReplyWindowStorage(db, now = { 50_000L }), scope),
                threadPayloadStore = SharedThreadPayloadStore(scope),
                clearViewerMemoryCaches = {},
                besideMemory = RaftBesideMemoryRepository(prefs, nowMillis = { 50_000L }),
                mobilePhoneTabCount = MobilePhoneTabCountStore(preferenceStore = prefs, nowMillis = { 50_000L }),
                pendingOutboxStore = outboxStore,
                reLoginReconciliationGate = reLoginGate,
            )

            // Seed SQLite previews for User A and User B, plus a pending send in MMKV outbox for User A and User B.
            val partUserA = partition(userA, serverA)
            val partUserB = partition(userB, serverA)
            val genA1 = engine.partitionGeneration(partUserA)
            val genB1 = engine.partitionGeneration(partUserB)
            engine.upsertPreviews(
                scope = SyncScopeKey(partUserA, "th-a", "thread"),
                previews = listOf(MessagePreviewRecord("m-a", "User A preview", source = MessagePreviewSource.ActivityReply, writtenAtMs = 50_000L)),
                expectedPartitionGeneration = genA1,
            )
            engine.upsertPreviews(
                scope = SyncScopeKey(partUserB, "th-b", "thread"),
                previews = listOf(MessagePreviewRecord("m-b", "User B preview", source = MessagePreviewSource.ActivityReply, writtenAtMs = 50_000L)),
                expectedPartitionGeneration = genB1,
            )

            val route = resolveThreadRouteIdentity(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "channel",
                instanceId = "ch-1",
                sourceThreadId = "ch-1",
                streamChannelId = "ch-1",
                parentChannelId = null,
                parentMessageId = null,
            )
            val provA1 = ReplyCacheProvenance(env, userA, serverA, generation = 1L, authGeneration = 10L, selectionGeneration = 1L)
            val provB1 = ReplyCacheProvenance(env, userB, serverA, generation = 1L, authGeneration = 10L, selectionGeneration = 1L)
            val pendingMsgA = RaftThreadMessageItem(
                id = "local-send-a-1",
                authorId = userA,
                authorName = "User A",
                isOwn = true,
                body = "Unsent from A",
                randomId = "rand-a-1",
                threadChannelId = "ch-1",
                deliveryState = ThreadMessageDeliverySending,
                pendingSendContext = RaftThreadPendingSendContext("ch-1", "Unsent from A", streamChannelId = "ch-1", randomId = "rand-a-1"),
                createdAtEpochMillis = 50_000L,
            )
            val pendingMsgB = pendingMsgA.copy(
                id = "local-send-b-1",
                authorId = userB,
                body = "Unsent from B",
                randomId = "rand-b-1",
                pendingSendContext = RaftThreadPendingSendContext("ch-1", "Unsent from B", streamChannelId = "ch-1", randomId = "rand-b-1"),
            )
            assertTrue(journal.persistSending(provA1, route, pendingMsgA))
            assertTrue(journal.persistSending(provB1, route, pendingMsgB))

            // Guardrail 2a: Settings -> Storage -> "Clear local cache" clears User A's SQLite partition
            // while PRESERVING MMKV slockPendingOutbox and leaving User B untouched.
            assertTrue(accountLocalData.clearLocalCacheForAccount(env, userA, listOf(serverA)))
            assertEquals(0L, countPreviewRows(driver, serverA, "th-a"))
            assertEquals(1L, countPreviewRows(driver, serverA, "th-b"), "User B SQLite partition must stay intact")
            assertEquals(1, journal.restore(provA1, route).size, "MMKV outbox MUST be preserved by Settings Clear local cache")

            // Re-seed User A SQLite preview to test Sign-out unchecked + Guardrails 1, 3, 4.
            val genA2 = engine.partitionGeneration(partUserA)
            engine.upsertPreviews(
                scope = SyncScopeKey(partUserA, "th-a", "thread"),
                previews = listOf(MessagePreviewRecord("m-a2", "User A preview 2", source = MessagePreviewSource.ActivityReply, writtenAtMs = 50_001L)),
                expectedPartitionGeneration = genA2,
            )

            // Guardrails 1, 3, 4: Sign-out unchecked preserves SQLite + MMKV outbox, fences in-flight writes,
            // arms AccountReLoginReconciliationGate, and on re-login NEVER auto-sends preserved outbox.
            val presenceContext = MutableStateFlow<ProcessPresenceAuthContext?>(null)
            val binding = MutableStateFlow<RaftAccountBinding<ProcessPresenceAuthContext>>(RaftAccountBinding.Unknown)
            val promptCoordinator = PreservedOutboxReLoginCoordinator(journal = journal)
            val transition = processAccountBindingTransitionWithPendingSends(
                presenceAuthContext = presenceContext,
                accountBinding = binding,
                registry = ProcessMemberPresenceRegistry(),
                journal = journal,
                currentEnvironmentId = { env },
                diagnosticsLogger = {},
                onPreservedOutboxDetected = promptCoordinator::onPreservedEntriesDetected,
                onBindingRetiredExtra = { retired ->
                    reLoginGate.markSignedOut(retired.environmentId, retired.accountId)
                },
            )
            val sessionA = StoredAuthSession(
                user = StoredAuthUser(id = userA, email = "a@raft.test", displayName = "A"),
                accessToken = "tok",
                refreshToken = "ref",
                selectedServerId = serverA,
                servers = listOf(StoredAuthServer(id = serverA, name = "A", slug = "a")),
            )
            // Initial signed-in binding at authGen=10
            transition(
                RealtimeAuthRevision(10L, RealtimeAuthoritySession(userA, listOf(serverA), env)),
                RaftAuthSessionState.SignedIn(sessionA),
            )
            // Unchecked sign-out -> authGen=11 SignedOut
            transition(
                RealtimeAuthRevision(11L, null),
                RaftAuthSessionState.SignedOut,
            )
            accountLocalData.onSignOut(environmentId = env, accountId = userA, clearLocalData = false)
            accountLocalData.fencePartitionsOnSignOut(environmentId = env, accountId = userA)

            // Guardrail 1: stale in-flight write using pre-sign-out generation genA2 is rejected (zero post-logout writes),
            // while disk row m-a2 stays preserved on disk!
            val lateWrite = engine.upsertPreviews(
                scope = SyncScopeKey(partUserA, "th-a", "thread"),
                previews = listOf(MessagePreviewRecord("m-late", "Late write after sign-out", source = MessagePreviewSource.ActivityReply, writtenAtMs = 50_002L)),
                expectedPartitionGeneration = genA2,
            )
            assertEquals(CanonicalMessageV2PreviewCommitResult.PartitionRevoked, lateWrite)
            assertEquals(1L, countPreviewRows(driver, serverA, "th-a"), "preserved row stays on disk, late write rejected")

            // Guardrail 3: Same-account re-login blocks cached display until server channel-list reconciliation completes.
            assertTrue(reLoginGate.isReconciliationRequired(env, serverA, userA))
            reLoginGate.markServerReconciled(env, serverA, userA)
            assertFalse(reLoginGate.isReconciliationRequired(env, serverA, userA))

            // Guardrail 4: Re-login at authGen=12 detects preserved MMKV outbox and publishes prompt WITHOUT auto-sending!
            transition(
                RealtimeAuthRevision(12L, RealtimeAuthoritySession(userA, listOf(serverA), env)),
                RaftAuthSessionState.SignedIn(sessionA),
            )
            val provA12 = provA1.copy(authGeneration = 12L)
            assertEquals(0, journal.restore(provA12, route).size, "preserved outbox MUST NOT auto-send before user confirmation")
            val activePrompt = promptCoordinator.prompt.value
            assertNotNull(activePrompt)
            assertEquals(1, activePrompt.count)

            // User taps "Send" -> entry is released into authGen=12 and prompt clears.
            assertEquals(1, promptCoordinator.confirmSendAll(selectionGeneration = 1L))
            assertNull(promptCoordinator.prompt.value)
            assertEquals(1, journal.restore(provA12, route).size)

            // Guardrail 2b: Sign-out WITH checked "Also clear local data" clears BOTH SQLite partition & MMKV outbox for User A,
            // while User B's SQLite partition & MMKV outbox remain untouched.
            assertTrue(accountLocalData.clearAccountLocalDataOnSignOut(env, userA, listOf(serverA)))
            assertEquals(0L, countPreviewRows(driver, serverA, "th-a"))
            assertEquals(0, journal.restore(provA12, route).size)
            assertEquals(1L, countPreviewRows(driver, serverA, "th-b"))
            assertEquals(1, journal.restore(provB1, route).size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun canonicalLooseRealtimeFactBeatsPreviewStubAndMemberResolverPopulatesPreviewAuthors() = withDatabase { driver, db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 60_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val coordinator = MessagePreviewIngestionCoordinator(engine = engine, nowMillis = { 60_000L })
        val reader = CanonicalMessageV2DurableLastKnownReader(
            store = store,
            previewKnownReplyCountFallback = engine::cachedPreviewKnownReplyCount,
        )
        val part = partition()
        val gen = engine.partitionGeneration(part)
        val threadScope = SyncScopeKey(part, "th-3f83", "thread")

        // 1. Realtime writes a canonical loose fact for m-loose-reply into messageEntity
        //    (coverage = null -> outside any proven segment).
        val canonicalLooseReply =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "m-loose-reply",
                    seq = 50L,
                    senderType = "agent",
                    senderId = "agent-tenny",
                    content = "Full canonical loose realtime reply",
                    messageType = "chat",
                    createdAt = "2026-12-05T06:00:00Z",
                    senderName = "Tenny",
                    bodyRevision = "1",
                ),
                context = CanonicalConversationContextV2.Thread(
                    replyScope = ReplyScopeRefV2(serverA, "th-3f83"),
                    parentTopLevelScope = TopLevelScopeRefV2.Channel(serverA, "ch-1"),
                    rootMessageRef = MessageRefV2(serverA, "m-parent-3f83"),
                ),
                replyMembership = ReplyMembershipV2(
                    root = MessageRefV2(serverA, "m-parent-3f83"),
                    parentScope = ReplyScopeRefV2(serverA, "th-3f83"),
                ),
            )
        store.applyCoverage(
            scope = threadScope,
            envelopes = listOf(canonicalLooseReply),
            coverage = null,
            revAtRequest = 0L,
            userDriven = false,
            threadParent = CanonicalMessageV2ThreadParent(
                parentScopeKind = "channel",
                parentScopeId = "ch-1",
                rootMessageId = "m-parent-3f83",
            ),
        )

        // 2. Activity row carries parent preview (no senderName, only senderId+senderKind)
        //    + a lossy preview for m-loose-reply with a newer non-body timestamp (no bodyRevision),
        //    triggering KeepStoredBodyMarkNeedsFullHydration so BOTH the canonical loose fact in
        //    messageEntity and the lossy stub in messagePreviewEntity coexist on disk (Hands 3f83b320).
        val item = InboxItem(
            key = "thread-3f83",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("ch-1"),
            channelName = "proj-mobile",
            threadChannelId = ChannelId("th-3f83"),
            parentChannelId = ChannelId("ch-1"),
            parentChannelKind = ConversationKind.Channel,
            parentChannelType = "channel",
            parentMessageId = MessageId("m-parent-3f83"),
            parentMessagePreview = "Parent question needing member join",
            parentMessageBodyRevision = "1",
            parentMessageSenderId = "u-artin",
            parentMessageSenderKind = MemberKind.Human,
            parentMessageCreatedAt = "2026-12-05T05:59:00Z",
            latestActivityMessageId = MessageId("m-loose-reply"),
            latestActivityPreview = "Full canonical loose realtime reply",
            latestActivityBodyRevision = "2",
            latestActivityAt = "2026-12-05T06:01:00Z",
            latestActivitySenderId = "agent-tenny",
            latestActivitySenderName = null,
            latestActivitySenderKind = MemberKind.Agent,
            replyCount = 1,
        )

        // Verify extractInboxItemMessagePreviews preserves senderType for parent & latestActivity.
        val extracted = extractInboxItemMessagePreviews(item, writtenAtMs = 60_000L)
        assertEquals("user", extracted.first { it.preview.id == "m-parent-3f83" }.preview.senderType)
        assertEquals("agent", extracted.first { it.preview.id == "m-loose-reply" }.preview.senderType)

        coordinator.ingestActivityItems(
            partition = part,
            items = listOf(item),
            expectedPartitionGeneration = gen,
            unifiedMessageStoreEnabled = true,
        )
        assertEquals(1L, countPreviewRows(driver, serverA, "th-3f83"), "preview stub coexists with canonical loose fact")

        val members = mapOf(
            "u-artin" to UnifiedLocalMemberProfile(
                displayName = "Artin",
                handle = "artin",
                kind = "human",
                avatarWireValue = "https://cdn.raft.build/artin.png",
            ),
            "agent-tenny" to UnifiedLocalMemberProfile(
                displayName = "Tenny",
                handle = "Tenny",
                kind = "agent",
                avatarWireValue = "pixel:tenny",
            ),
        )
        val routePayload = RaftThreadScreenPayload(
            surfaceKind = RaftThreadSurfaceKind.ReplyThread,
            instanceId = "th-3f83",
            sourceThreadId = "th-3f83",
            streamChannelId = "th-3f83",
            parentChannelId = "ch-1",
            parentMessageId = "m-parent-3f83",
            originParentMessageId = "m-parent-3f83",
            originStatus = "loading",
            status = "loading",
        )

        // Base durable payload is null (simulating loose fact outside proven segment); unified open MUST:
        // (a) serve canonical loose fact for m-loose-reply (NOT the lossy preview stub), and
        // (b) resolve Artin's displayName & avatar on the ActivityParent preview stub via memberResolver.
        val opened = applyUnifiedLocalThreadOpen(
            routePayload = routePayload,
            baseDurablePayload = null,
            reader = reader,
            partition = part,
            threadChannelId = "th-3f83",
            currentUserId = userA,
            unifiedMessageStoreEnabled = true,
            fallbackKnownReplyCount = 1,
            memberResolver = { memberId -> members[memberId] },
        )
        assertNotNull(opened)
        val origin = assertNotNull(opened.originMessage)
        assertEquals("Artin", origin.authorName)
        assertEquals("artin", origin.authorHandle)
        assertEquals("human", origin.authorKind)
        assertEquals("https://cdn.raft.build/artin.png", origin.avatarWireValue)

        val reply = opened.messages.single()
        assertEquals("m-loose-reply", reply.id)
        assertFalse(reply.activityPreviewSeed, "canonical loose fact must beat preview stub")
        assertEquals("Full canonical loose realtime reply", reply.body)
        assertEquals("Tenny", reply.authorName)
        assertEquals("agent", reply.authorKind)
        assertEquals("pixel:tenny", reply.avatarWireValue)
        assertEquals(50L, reply.seq)

        // Verify reactive parent preview projection also joins memberResolver.
        val reactiveProjection = UnifiedScopeProjection(
            scope = threadScope,
            canonicalEnvelopes = emptyList(),
            coverageSummary = ScopeCoverageSummary(
                reachesOldest = false,
                headAtVerify = false,
                highestCoveredSeq = null,
                lowestCoveredSeq = null,
                hasOlderGap = true,
                hasNewerGap = true,
                segmentCount = 0,
                hasLocalCoverage = false,
            ),
            parentPreview = ScopedMessagePreviewCandidate(
                scopeKind = "channel",
                scopeId = "ch-1",
                preview = MessagePreviewRecord(
                    id = "m-parent-3f83",
                    content = "Parent question needing member join",
                    senderId = "u-artin",
                    senderName = null,
                    senderType = "user",
                    source = MessagePreviewSource.ActivityParent,
                    writtenAtMs = 60_000L,
                ),
            ),
        )
        val projected = applyUnifiedScopeProjectionToPayload(
            currentPayload = routePayload,
            projection = reactiveProjection,
            currentUserId = userA,
            memberResolver = { memberId -> members[memberId] },
        )
        assertEquals("Artin", projected.originMessage?.authorName)
        assertEquals("https://cdn.raft.build/artin.png", projected.originMessage?.avatarWireValue)
    }

    @Test
    fun unifiedChannelOpenSynthesizesInlineRepliesAndOffPageFoldPreservesDiskWindowAndReactiveAdoptsReplyCount() = withDatabase { _, db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 80_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val coordinator = MessagePreviewIngestionCoordinator(engine = engine, nowMillis = { 80_000L })
        val reader = CanonicalMessageV2DurableLastKnownReader(
            store = store,
            previewKnownReplyCountFallback = engine::cachedPreviewKnownReplyCount,
        )
        val part = partition(principal = userA, server = serverA)
        val gen = engine.partitionGeneration(part)

        // 1. Seed a child thread in SQLite with 1 canonical reply + 1 newer Activity preview reply.
        val childScope = SyncScopeKey(partition = part, scopeId = "th-inline", scopeKind = "thread")
        val canonicalReply1 =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "m-r1",
                    seq = 10L,
                    senderType = "user",
                    senderId = "u-artin",
                    content = "First canonical reply",
                    messageType = "chat",
                    createdAt = "2026-12-05T10:00:00Z",
                    senderName = "",
                    bodyRevision = "1",
                ),
                context = CanonicalConversationContextV2.Thread(
                    replyScope = ReplyScopeRefV2(serverA, "th-inline"),
                    parentTopLevelScope = TopLevelScopeRefV2.Channel(serverA, "ch-inline"),
                    rootMessageRef = MessageRefV2(serverA, "m-parent-inline"),
                ),
                replyMembership = ReplyMembershipV2(
                    root = MessageRefV2(serverA, "m-parent-inline"),
                    parentScope = ReplyScopeRefV2(serverA, "th-inline"),
                ),
            )
        store.applyCoverage(
            scope = childScope,
            envelopes = listOf(canonicalReply1),
            coverage = CanonicalMessageV2Coverage(
                lowSeq = 10L,
                highSeq = 10L,
                reachesOldest = true,
                headAtVerify = true,
                source = CanonicalMessageV2SegmentSource.Latest,
            ),
            revAtRequest = 0L,
            userDriven = true,
            threadParent = CanonicalMessageV2ThreadParent(
                parentScopeKind = "channel",
                parentScopeId = "ch-inline",
                rootMessageId = "m-parent-inline",
            ),
        )
        val activityItem = InboxItem(
            key = "thread-inline",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("ch-inline"),
            channelName = "proj-mobile",
            threadChannelId = ChannelId("th-inline"),
            parentChannelId = ChannelId("ch-inline"),
            parentChannelKind = ConversationKind.Channel,
            parentChannelType = "channel",
            parentMessageId = MessageId("m-parent-inline"),
            parentMessagePreview = "Parent message",
            parentMessageBodyRevision = "1",
            parentMessageSenderId = "u-artin",
            parentMessageSenderKind = MemberKind.Human,
            parentMessageCreatedAt = "2026-12-05T09:59:00Z",
            latestActivityMessageId = MessageId("m-r2"),
            latestActivityPreview = "Second preview reply",
            latestActivityBodyRevision = "1",
            latestActivityAt = "2026-12-05T10:01:00Z",
            latestActivitySenderId = "agent-tenny",
            latestActivitySenderName = null,
            latestActivitySenderKind = MemberKind.Agent,
            replyCount = 2,
        )
        coordinator.ingestActivityItems(
            partition = part,
            items = listOf(activityItem),
            expectedPartitionGeneration = gen,
            unifiedMessageStoreEnabled = true,
        )

        val channelPayload = RaftThreadScreenPayload(
            surfaceKind = RaftThreadSurfaceKind.Channel,
            instanceId = "ch-inline",
            sourceThreadId = "ch-inline",
            streamChannelId = "ch-inline",
            status = "content",
            messages = listOf(
                RaftThreadMessageItem(
                    id = "m-parent-inline",
                    seq = 5L,
                    authorId = "u-artin",
                    authorName = "Artin",
                    authorHandle = "artin",
                    authorKind = "human",
                    isOwn = false,
                    avatarLabel = "A",
                    timestampLabel = "2026-12-05T09:59:00Z",
                    body = "Parent message",
                    bodyRevision = 1L,
                    replyCount = 2,
                    threadChannelId = "th-inline",
                    inlineReplies = null,
                ),
            ),
        )
        val members = mapOf(
            "u-artin" to UnifiedLocalMemberProfile("Artin", "artin", "human", "https://cdn.raft.build/artin.png"),
            "agent-tenny" to UnifiedLocalMemberProfile("Tenny", "Tenny", "agent", "pixel:tenny"),
        )

        // Flag OFF: untouched exact reference.
        val flagOff = channelPayload.withUnifiedLocalChildThreadInlineReplies(
            reader = reader,
            partition = part,
            unifiedMessageStoreEnabled = false,
            memberResolver = { members[it] },
        )
        assertTrue(flagOff === channelPayload)

        // Flag ON: synthesizes both replies from local child thread scope on Frame 1.
        val enriched = channelPayload.withUnifiedLocalChildThreadInlineReplies(
            reader = reader,
            partition = part,
            unifiedMessageStoreEnabled = true,
            memberResolver = { members[it] },
        )
        val enrichedInline = assertNotNull(enriched.messages.single().inlineReplies)
        assertEquals(2, enrichedInline.replyCount)
        assertEquals(listOf("m-r1", "m-r2"), enrichedInline.replies.map { it.messageId })
        assertEquals("Artin", enrichedInline.replies[0].senderName)
        assertEquals("https://cdn.raft.build/artin.png", enrichedInline.replies[0].senderAvatarUrl)
        assertEquals("Tenny", enrichedInline.replies[1].senderName)
        assertEquals("pixel:tenny", enrichedInline.replies[1].senderAvatarUrl)

        // 2. Off-page ThreadUpdated folds monotonically into RaftThreadReplyWindowCache without clobbering disk [r1, r2],
        //    AND works for first replies & uncached parent channels (cachePatched=false).
        val cacheScope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val storage = SqlDelightRaftThreadReplyWindowStorage(db, now = { 80_000L })
            val writerCache = RaftThreadReplyWindowCache(storage = storage, scope = cacheScope)
            val page = ThreadRepliesPageIdentity(
                serverId = serverA,
                principalId = userA,
                parentScopeKind = "channel",
                parentScopeId = "ch-inline",
            )
            val existingIdentity = ThreadRepliesScopeIdentity(page, "m-parent-inline", "th-inline")
            val r1 = ReplyPreview("r1", 1L, "one", "u-1", "user", "Alice", null, "2026-12-05T10:00:00Z")
            val r2 = ReplyPreview("r2", 2L, "two", "u-2", "user", "Bob", null, "2026-12-05T10:00:10Z")
            writerCache.record(
                listOf(
                    ThreadRepliesAcceptedProjection(
                        identity = existingIdentity,
                        model = initialThreadRepliesReadModel(listOf(r1, r2), 2, 3),
                        revision = 1L,
                    ),
                ),
            )

            // Cold reader cache (page NOT loaded in memory yet; empty payloadStore -> cachePatched=false).
            val coldCache = RaftThreadReplyWindowCache(storage = storage, scope = cacheScope)
            val payloadStore = SharedThreadPayloadStore()
            val r3 = ReplyPreview("r3", 3L, "three", "u-3", "agent", "Tenny", null, "2026-12-05T10:00:20Z")
            val rFirst = ReplyPreview("rf1", 1L, "first!", "u-1", "user", "Alice", null, "2026-12-05T10:00:30Z")
            val folded3 = foldProcessWideThreadUpdatedIntoReplyCaches(
                event = ThreadUpdated(
                    parentMessageId = MessageId("m-parent-inline"),
                    threadChannelId = ChannelId("th-inline"),
                    replyCount = 3,
                    lastReplyAt = "2026-12-05T10:00:20Z",
                    participantIds = emptyList(),
                    latestReply = r3,
                    syncCoreReplyWindow = ThreadRepliesSyncWindowEnvelope(
                        producer = ThreadRepliesSyncWindowProducer,
                        rootKind = "message",
                        rootServerId = serverA,
                        rootMessageId = "m-parent-inline",
                        relationKind = "replies",
                        parentScopeServerId = serverA,
                        parentScopeKind = "channel",
                        parentScopeId = "ch-inline",
                        backing = "sync-scope",
                        windowKind = "sync-scope-window",
                    ),
                ),
                serverId = serverA,
                principalId = userA,
                environmentId = env,
                ownerScopeId = null,
                payloadCache = payloadStore,
                replyWindowCache = coldCache,
            )
            val foldedFirst = foldProcessWideThreadUpdatedIntoReplyCaches(
                event = ThreadUpdated(
                    parentMessageId = MessageId("m-first"),
                    threadChannelId = ChannelId("th-first"),
                    replyCount = 1,
                    lastReplyAt = "2026-12-05T10:00:30Z",
                    participantIds = emptyList(),
                    latestReply = rFirst,
                    syncCoreReplyWindow = ThreadRepliesSyncWindowEnvelope(
                        producer = ThreadRepliesSyncWindowProducer,
                        rootKind = "message",
                        rootServerId = serverA,
                        rootMessageId = "m-first",
                        relationKind = "replies",
                        parentScopeServerId = serverA,
                        parentScopeKind = "channel",
                        parentScopeId = "ch-inline",
                        backing = "sync-scope",
                        windowKind = "sync-scope-window",
                    ),
                ),
                serverId = serverA,
                principalId = userA,
                environmentId = env,
                ownerScopeId = null,
                payloadCache = payloadStore,
                replyWindowCache = coldCache,
            )
            assertTrue(folded3)
            assertTrue(foldedFirst)

            val loaded = coldCache.load(page)
            assertEquals(listOf("r1", "r2", "r3"), loaded["m-parent-inline"]?.model?.replies?.map { it.messageId })
            assertEquals(3, loaded["m-parent-inline"]?.model?.replyCount)
            assertEquals(listOf("rf1"), loaded["m-first"]?.model?.replies?.map { it.messageId })
            assertEquals(1, loaded["m-first"]?.model?.replyCount)
        } finally {
            cacheScope.cancel()
        }

        // 3. Reactive projection adopts replyCount advance even when bodyRevision & body are unchanged.
        val channelScope = SyncScopeKey(partition = part, scopeId = "ch-inline", scopeKind = "channel")
        val updatedParentEnvelope =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "m-parent-inline",
                    seq = 5L,
                    senderType = "user",
                    senderId = "u-artin",
                    content = "Parent message",
                    messageType = "chat",
                    createdAt = "2026-12-05T09:59:00Z",
                    senderName = "Artin",
                    replyCount = 4,
                    bodyRevision = "1",
                ),
                context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverA, "ch-inline")),
            )
        val reactiveProjection = UnifiedScopeProjection(
            scope = channelScope,
            canonicalEnvelopes = listOf(updatedParentEnvelope),
            coverageSummary = ScopeCoverageSummary(
                reachesOldest = true,
                headAtVerify = true,
                highestCoveredSeq = 5L,
                lowestCoveredSeq = 5L,
                hasOlderGap = false,
                hasNewerGap = false,
                segmentCount = 1,
                hasLocalCoverage = true,
            ),
        )
        val reactivelyProjected = applyUnifiedScopeProjectionToPayload(
            currentPayload = enriched,
            projection = reactiveProjection,
            currentUserId = userA,
            memberResolver = { members[it] },
        )
        assertEquals(4, reactivelyProjected.messages.single().replyCount)
        // Existing inline replies preserved monotonically (never wiped by replyCount-only update).
        assertEquals(listOf("m-r1", "m-r2"), reactivelyProjected.messages.single().inlineReplies?.replies?.map { it.messageId })
    }

    @Test
    fun applyUnifiedScopeProjectionToPayloadSkipsUnchangedAndOffPageEnvelopesWithoutProjecting() {
        val part = partition(principal = userA, server = serverA)
        val channelScope = SyncScopeKey(partition = part, scopeId = "ch-fast-path", scopeKind = "channel")
        val existingUnchanged =
            RaftThreadMessageItem(
                id = "m-unchanged",
                authorId = "u-artin",
                authorName = "Artin",
                authorKind = "user",
                isOwn = false,
                avatarLabel = "A",
                timestampLabel = "2026-12-06T10:00:00Z",
                seq = 10L,
                messageType = "Chat",
                body = "Same body",
                replyCount = 2,
                threadChannelId = "th-existing",
                bodyRevision = 3L,
                editedAt = "2026-12-06T10:01:00Z",
            )
        val existingToEdit =
            RaftThreadMessageItem(
                id = "m-edited",
                authorId = "u-artin",
                authorName = "Artin",
                authorKind = "user",
                isOwn = false,
                avatarLabel = "A",
                timestampLabel = "2026-12-06T10:02:00Z",
                seq = 11L,
                messageType = "Chat",
                body = "Before edit",
                bodyRevision = 1L,
            )
        val basePayload =
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                instanceId = "ch-fast-path",
                sourceThreadId = "ch-fast-path",
                streamChannelId = "ch-fast-path",
                messages = listOf(existingUnchanged, existingToEdit),
            )
        val coverage =
            ScopeCoverageSummary(
                reachesOldest = true,
                headAtVerify = true,
                highestCoveredSeq = 12L,
                lowestCoveredSeq = 10L,
                hasOlderGap = false,
                hasNewerGap = false,
                segmentCount = 1,
                hasLocalCoverage = true,
            )
        val unchangedEnvelope =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "m-unchanged",
                    seq = 10L,
                    senderType = "user",
                    senderId = "u-artin",
                    content = "Same body",
                    messageType = "chat",
                    createdAt = "2026-12-06T10:00:00Z",
                    senderName = "",
                    replyCount = 2,
                    bodyRevision = "3",
                    editedAt = "2026-12-06T10:01:00Z",
                ),
                context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverA, "ch-fast-path")),
                childReplyScope = ReplyScopeRefV2(serverA, "th-existing"),
            )
        val unchangedEditEnvelope =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "m-edited",
                    seq = 11L,
                    senderType = "user",
                    senderId = "u-artin",
                    content = "Before edit",
                    messageType = "chat",
                    createdAt = "2026-12-06T10:02:00Z",
                    senderName = "",
                    bodyRevision = "1",
                ),
                context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverA, "ch-fast-path")),
            )
        val offPageEnvelope =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "m-off-page",
                    seq = 12L,
                    senderType = "user",
                    senderId = "u-other",
                    content = "Off-page message",
                    messageType = "chat",
                    createdAt = "2026-12-06T10:03:00Z",
                    senderName = "",
                    bodyRevision = "1",
                ),
                context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverA, "ch-fast-path")),
            )

        val resolvedMemberIds = mutableListOf<String>()
        val noOpProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = basePayload,
                projection = UnifiedScopeProjection(
                    scope = channelScope,
                    canonicalEnvelopes = listOf(unchangedEnvelope, unchangedEditEnvelope, offPageEnvelope),
                    coverageSummary = coverage,
                ),
                currentUserId = userA,
                memberResolver = { memberId ->
                    resolvedMemberIds += memberId
                    UnifiedLocalMemberProfile(
                        displayName = "Artin",
                        handle = "artin",
                        kind = "human",
                        avatarWireValue = null,
                    )
                },
            )
        assertSame(basePayload, noOpProjected)
        assertSame(basePayload.messages, noOpProjected.messages)
        assertTrue(resolvedMemberIds.isEmpty(), "Expected 0 member lookups for unchanged/off-page envelopes, got $resolvedMemberIds")

        val emptyProjection =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = basePayload,
                projection = UnifiedScopeProjection(
                    scope = channelScope,
                    canonicalEnvelopes = emptyList(),
                    coverageSummary = coverage,
                ),
                currentUserId = userA,
            )
        assertSame(basePayload, emptyProjection)
        assertSame(basePayload.messages, emptyProjection.messages)

        val editedEnvelope =
            unchangedEditEnvelope.copy(
                fact = unchangedEditEnvelope.fact.copy(
                    content = "After edit",
                    bodyRevision = "2",
                    editedAt = "2026-12-06T10:04:00Z",
                ),
            )
        val updatedProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = basePayload,
                projection = UnifiedScopeProjection(
                    scope = channelScope,
                    canonicalEnvelopes = listOf(unchangedEnvelope, editedEnvelope, offPageEnvelope),
                    coverageSummary = coverage,
                ),
                currentUserId = userA,
                memberResolver = { memberId ->
                    resolvedMemberIds += memberId
                    UnifiedLocalMemberProfile(
                        displayName = "Artin",
                        handle = "artin",
                        kind = "human",
                        avatarWireValue = null,
                    )
                },
            )
        assertSame(existingUnchanged, updatedProjected.messages[0])
        assertEquals("After edit", updatedProjected.messages[1].body)
        assertEquals(2L, updatedProjected.messages[1].bodyRevision)
        assertEquals("Artin", updatedProjected.messages[1].authorName)
        assertEquals(listOf("u-artin"), resolvedMemberIds)
    }

    @Test
    fun scopeObserverSkipsInitialSnapshotWhenDisabledAndStillEmitsInvalidations() = withDatabase { _, db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 90_000L })
        val bus = MessageSyncScopeInvalidationBus()
        val observer = MessageSyncScopeObserver(store = store, invalidationBus = bus)
        val part = partition(principal = userA, server = serverA)
        val scope = SyncScopeKey(partition = part, scopeId = "ch-no-initial", scopeKind = "channel")
        store.upsertScopeBaselineForTest(scope = scope, parentScopeId = null)

        coroutineScope {
            val received = Channel<UnifiedScopeProjection>(Channel.UNLIMITED)
            val collectJob =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    observer.observeConversationProjection(
                        partition = part,
                        scopeId = "ch-no-initial",
                        allowedScopeKinds = setOf("channel"),
                        fallbackScopeKind = "channel",
                        unifiedMessageStoreEnabled = true,
                        emitInitialSnapshot = false,
                    ).collect { projection ->
                        received.trySend(projection)
                    }
                }
            try {
                // Let channelFlow's producer coroutine start and subscribe its invalidation listener
                // before asserting zero initial emission and emitting the first invalidation.
                repeat(3) { kotlinx.coroutines.yield() }
                assertNull(
                    received.tryReceive().getOrNull(),
                    "Expected no initial baseline emission when emitInitialSnapshot=false",
                )

                bus.emit(
                    partition = part,
                    scopeKind = "channel",
                    scopeId = "ch-no-initial",
                    reason = MessageSyncScopeChangeReason.CanonicalWrite,
                    touchedMessageIds = setOf("m-1"),
                )
                val updated = withTimeout(2_000L) { received.receive() }
                assertEquals("ch-no-initial", updated.scope.scopeId)
                assertEquals(MessageSyncScopeChangeReason.CanonicalWrite, updated.lastChangeReason)
                assertNull(received.tryReceive().getOrNull())
            } finally {
                collectJob.cancel()
            }
        }
    }

    @Test
    fun reactiveProjectionPreservesActionCardQuestionsAndAnsweredBodyAcrossPostReplyEmissions() {
        // Hands 4c92a239: CanonicalActionCardActionV2 omits `action.questions`. When the viewer
        // answers a 1-question single-choice `ButtonRow` card, SQLite V2 emits multiple invalidations
        // (`ActionCardUpdated` before `fact.content` catches up, stale `prepared` preview/page, and
        // `canonical_v2_latest_page` with `bodyRevision`). None of them may drop `actionCard.questions`
        // (which would morph `ButtonRow` -> `SlimCard` -> `ButtonRow`) or blank the answered summary.
        val part = partition(principal = userA, server = serverA)
        val threadScope = SyncScopeKey(partition = part, scopeId = "th-card-4c92a239", scopeKind = "thread")
        fun rawMsg(text: String) = """{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"$text"}}"""
        val askedRaw =
            """
            {"catalog":"action-card.v1","icon":"message","title":${rawMsg("Scout asks")},
             "spec":{"root":"root","elements":{
               "root":{"type":"Stack","props":{},"children":["properties","actions"]},
               "properties":{"type":"Stack","props":{},"children":["for","q_share"]},
               "for":{"type":"Field","props":{"label":{"key":"actionCard.question.for","text":{"en":"For"}},"value":{"key":"actionCard.question.anyone","text":{"en":"Anyone in this channel"}}}},
               "q_share":{"type":"Field","props":{"label":{"key":"actionCard.question.question","text":{"en":"Question"}},"value":"Share QA proxy with whom?"}},
               "actions":{"type":"Stack","props":{"direction":"row","wrap":true,"role":"actions"},"children":["answer"]},
               "answer":{"type":"Button","props":{"label":{"key":"actionCard.question.answer.one","text":{"en":"Answer Question"}},"emphasis":"primary","action":{"kind":"open_form","form":"answers"}}}}},
             "forms":{"answers":{"title":{"key":"actionCard.question.form.title.one","text":{"en":"Answer Question"}},
               "submitLabel":{"key":"actionCard.question.form.submit","text":{"en":"Answer"}},"placement":"inline",
               "fields":[{"type":"Choice","name":"share","label":${rawMsg("Share QA proxy with whom?")},"required":true,"multiple":false,
                 "options":[{"value":"all","label":${rawMsg("All agents")}},{"value":"none","label":${rawMsg("Only me")}}],
                 "other":{"label":{"key":"actionCard.question.other","text":{"en":"Other…"}},"maxLength":500}}]}}}
            """.trimIndent()
        val answeredRaw =
            """
            {"catalog":"action-card.v1","icon":"message","title":${rawMsg("Scout asks")},
             "spec":{"root":"root","elements":{
               "root":{"type":"Stack","props":{},"children":["properties"]},
               "properties":{"type":"Stack","props":{},"children":["for","q_share"]},
               "for":{"type":"Field","props":{"label":{"key":"actionCard.question.for","text":{"en":"For"}},"value":{"key":"actionCard.question.anyone","text":{"en":"Anyone in this channel"}}}},
               "q_share":{"type":"Field","props":{"label":{"key":"actionCard.question.question","text":{"en":"Question"}},"value":"Share QA proxy with whom?"}}}},
             "result":{"root":"root","elements":{
               "root":{"type":"Stack","props":{},"children":["summary"]},
               "summary":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredLine","text":{"en":"{user} answered {answer}"},"params":{"user":{"kind":"user","id":"11111111-1111-4111-8111-111111111111","fallback":"artin"},"answer":"All agents"}}}}}}}
            """.trimIndent()
        val askedElement = kotlinx.serialization.json.Json.parseToJsonElement(askedRaw)
        val answeredElement = kotlinx.serialization.json.Json.parseToJsonElement(answeredRaw)
        kotlin.test.assertNotNull(parseActionCardSpec(askedElement), "asked spec fixture must be valid action-card.v1")
        kotlin.test.assertNotNull(parseActionCardSpec(answeredElement), "answered spec fixture must be valid action-card.v1")
        val askedPresentationJson = askedElement.toString()
        val answeredPresentationJson = answeredElement.toString()
        val singleChoiceQuestions = listOf(ThreadActionCardQuestion(kind = "single", options = 2, widestOptionColumns = 14))
        val openCard =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                confirmationVersion = 1,
                presentationCardJson = askedPresentationJson,
                questions = singleChoiceQuestions,
            )
        val answeredSummary = "Share QA proxy with whom? artin answered: All agents"
        val answeredCard =
            openCard.copy(
                state = "executed",
                executedAt = "2026-12-14T09:37:35.098Z",
                executedByUserId = userA,
                executedByUserName = "artin",
                presentationCardJson = answeredPresentationJson,
            )
        val answeredOnScreen =
            RaftThreadMessageItem(
                id = "f1c87d3c",
                authorId = "agent-sindre",
                authorName = "sindresorhus",
                authorKind = "agent",
                isOwn = false,
                avatarLabel = "S",
                avatarWireValue = "https://cdn.raft.build/avatars/sindre.webp",
                timestampLabel = "2026-12-14T09:37:00.000Z",
                seq = 50L,
                messageType = "Chat",
                body = answeredSummary,
                metadata = answeredCard.toMessageMetadata(),
            )
        val livePayload =
            RaftThreadScreenPayload(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                instanceId = "th-card-4c92a239",
                sourceThreadId = "th-card-4c92a239",
                streamChannelId = "th-card-4c92a239",
                parentChannelId = "ch-testbed",
                messages = listOf(answeredOnScreen),
            )
        val coverage =
            ScopeCoverageSummary(
                reachesOldest = true,
                headAtVerify = true,
                highestCoveredSeq = 50L,
                lowestCoveredSeq = 50L,
                hasOlderGap = false,
                hasNewerGap = false,
                segmentCount = 1,
                hasLocalCoverage = true,
            )

        fun v2Envelope(
            state: String,
            content: String,
            presentationCardJson: String,
            executedAt: String? = null,
            bodyRevision: String? = null,
        ): CanonicalMessageEnvelopeV2 {
            val presentationObj =
                kotlinx.serialization.json.buildJsonObject {
                    put("card", kotlinx.serialization.json.Json.parseToJsonElement(presentationCardJson))
                }
            return CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "f1c87d3c",
                    seq = 50L,
                    senderType = "agent",
                    senderId = "agent-sindre",
                    content = content,
                    messageType = "chat",
                    createdAt = "2026-12-14T09:37:00.000Z",
                    senderName = "sindresorhus",
                    bodyRevision = bodyRevision,
                    actionMetadata =
                        build.raft.app.network.sync.CanonicalActionMetadataV2.ActionCard(
                            version = 1,
                            action = build.raft.app.network.sync.CanonicalActionCardActionV2(type = "question:ask"),
                            state = state,
                            executedAt = executedAt,
                            executedByUserName = executedAt?.let { "artin" },
                            executedByUserId = executedAt?.let { userA },
                            confirmationVersion = 1,
                            presentation = presentationObj,
                        ).toJsonObject(),
                ),
                context =
                    CanonicalConversationContextV2.Thread(
                        replyScope = ReplyScopeRefV2(serverA, "th-card-4c92a239"),
                        parentTopLevelScope = TopLevelScopeRefV2.Channel(serverA, "ch-testbed"),
                        rootMessageRef = MessageRefV2(serverA, "m-root"),
                    ),
            )
        }

        // 1. V2 emission right after `applyActionCardUpdated` (card is `executed`, SQLite `fact.content` still blank):
        // must be a strict no-op, keeping both `answeredSummary` and `actionCard.questions`.
        val afterLocalCardWrite =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = livePayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                v2Envelope(
                                    state = "executed",
                                    content = "",
                                    presentationCardJson = answeredPresentationJson,
                                    executedAt = "2026-12-14T09:37:35.098Z",
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        kotlin.test.assertSame(livePayload, afterLocalCardWrite)

        // 2. Stale pre-answer `prepared` V2 row from an overlapping preview/catch-up write: must not reopen or wipe body.
        val afterStalePrepared =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = livePayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                v2Envelope(
                                    state = "prepared",
                                    content = "",
                                    presentationCardJson = askedPresentationJson,
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        kotlin.test.assertSame(livePayload, afterStalePrepared)

        // 3. `canonical_v2_latest_page` commits `bodyRevision = "1"` with `answeredSummary` (still without V2 `questions`):
        // adopts `bodyRevision = 1` while backfilling V2-unprojected `actionCard.questions` (`ButtonRow`).
        val afterLatestPageCommit =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = livePayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                v2Envelope(
                                    state = "executed",
                                    content = answeredSummary,
                                    presentationCardJson = answeredPresentationJson,
                                    executedAt = "2026-12-14T09:37:35.098Z",
                                    bodyRevision = "1",
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val mergedRow = afterLatestPageCommit.messages.single()
        assertEquals(answeredSummary, mergedRow.body)
        assertEquals(1L, mergedRow.bodyRevision)
        val mergedCard = kotlin.test.assertNotNull(mergedRow.threadActionCard())
        assertEquals("executed", mergedCard.state)
        assertEquals(singleChoiceQuestions, mergedCard.questions)
        val mergedSpec = kotlin.test.assertNotNull(mergedCard.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES))
        assertEquals(QuestionCardLayout.ButtonRow, mergedCard.questionCardLayout(mergedSpec))

        // 4. Another client answers while this screen still shows the open `ButtonRow` card: V2 projection advances
        // straight to answered `ButtonRow` without ever dropping `actionCard.questions`.
        val openOnScreen = answeredOnScreen.copy(body = "", metadata = openCard.toMessageMetadata())
        val openPayload = livePayload.copy(messages = listOf(openOnScreen))
        val remoteAnsweredProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = openPayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                v2Envelope(
                                    state = "executed",
                                    content = answeredSummary,
                                    presentationCardJson = answeredPresentationJson,
                                    executedAt = "2026-12-14T09:37:35.098Z",
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val remoteCard = kotlin.test.assertNotNull(remoteAnsweredProjected.messages.single().threadActionCard())
        assertEquals("executed", remoteCard.state)
        assertEquals(singleChoiceQuestions, remoteCard.questions)

        // 5. Re-prepared question card at a higher confirmationVersion (e.g. server changed addressee
        // from a specific user to "anyone can answer"): V2 projection must NOT backfill stale
        // `questionAddresseeUserId` from confirmationVersion 1 onto confirmationVersion 2.
        val addressedV1Card =
            openCard.copy(
                confirmationVersion = 1,
                questionAddresseeUserId = "u-maya",
                questionAddresseeHandle = "maya",
            )
        val addressedPayload = livePayload.copy(messages = listOf(answeredOnScreen.copy(body = "", metadata = addressedV1Card.toMessageMetadata())))
        val repreparedV2Envelope =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "f1c87d3c",
                    seq = 50L,
                    senderType = "agent",
                    senderId = "agent-sindre",
                    content = "",
                    messageType = "chat",
                    createdAt = "2026-12-14T09:37:00.000Z",
                    senderName = "sindresorhus",
                    bodyRevision = "2",
                    actionMetadata =
                        build.raft.app.network.sync.CanonicalActionMetadataV2.ActionCard(
                            version = 1,
                            action = build.raft.app.network.sync.CanonicalActionCardActionV2(type = "question:ask"),
                            state = "prepared",
                            confirmationVersion = 2,
                            presentation =
                                kotlinx.serialization.json.buildJsonObject {
                                    put("card", kotlinx.serialization.json.Json.parseToJsonElement(askedPresentationJson))
                                },
                        ).toJsonObject(),
                ),
                context =
                    CanonicalConversationContextV2.Thread(
                        replyScope = ReplyScopeRefV2(serverA, "th-card-4c92a239"),
                        parentTopLevelScope = TopLevelScopeRefV2.Channel(serverA, "ch-testbed"),
                        rootMessageRef = MessageRefV2(serverA, "m-root"),
                    ),
            )
        val repreparedProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = addressedPayload,
                projection = UnifiedScopeProjection(scope = threadScope, canonicalEnvelopes = listOf(repreparedV2Envelope), coverageSummary = coverage),
                currentUserId = userA,
            )
        val repreparedCard = kotlin.test.assertNotNull(repreparedProjected.messages.single().threadActionCard())
        assertEquals(2, repreparedCard.confirmationVersion)
        assertNull(repreparedCard.questionAddresseeUserId)
        assertNull(repreparedCard.questionAddresseeHandle)

        // 5b. Real served `question:ask` cards omit `confirmationVersion` (`null`) until a
        // re-confirmation / channel conversion bumps it (slock #18809; Hands 4c92a239). When both
        // sides share the same card identity and `confirmationVersion == null`, reactive V2
        // emissions preserve `actionCard.questions` (`ButtonRow`) and open addressee metadata.
        val nullVersionOpenCard =
            openCard.copy(
                confirmationVersion = null,
                sourceServerId = serverA,
                questionAddresseeUserId = userA,
                questionAddresseeHandle = "artin",
            )
        val nullVersionAnsweredCard =
            answeredCard.copy(
                confirmationVersion = null,
                sourceServerId = serverA,
            )
        val nullVersionAnsweredOnScreen =
            answeredOnScreen.copy(
                metadata = nullVersionAnsweredCard.toMessageMetadata(),
            )
        val nullVersionLivePayload = livePayload.copy(messages = listOf(nullVersionAnsweredOnScreen))
        fun nullVersionV2Envelope(
            state: String,
            content: String,
            presentationCardJson: String,
            executedAt: String? = null,
            bodyRevision: String? = null,
            confirmationVersion: Int? = null,
            sourceServerId: String? = serverA,
            replyCount: Int = 0,
        ): CanonicalMessageEnvelopeV2 {
            val base =
                v2Envelope(
                    state = state,
                    content = content,
                    presentationCardJson = presentationCardJson,
                    executedAt = executedAt,
                    bodyRevision = bodyRevision,
                )
            val baseCard =
                kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromJsonElement(
                    build.raft.app.network.sync.CanonicalActionMetadataV2.serializer(),
                    requireNotNull(base.fact.actionMetadata),
                ) as build.raft.app.network.sync.CanonicalActionMetadataV2.ActionCard
            return base.copy(
                fact =
                    base.fact.copy(
                        replyCount = replyCount,
                        actionMetadata =
                            baseCard.copy(
                                confirmationVersion = confirmationVersion,
                                sourceServerId = sourceServerId,
                            ).toJsonObject(),
                    ),
            )
        }
        // (i) Local `ActionCardUpdated` V2 write (`executed`, blank `fact.content`, `confirmationVersion == null`):
        // must stay a strict no-op keeping `ButtonRow` and `answeredSummary`.
        val nullVersionAfterLocalWrite =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = nullVersionLivePayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                nullVersionV2Envelope(
                                    state = "executed",
                                    content = "",
                                    presentationCardJson = answeredPresentationJson,
                                    executedAt = "2026-12-14T09:37:35.098Z",
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        kotlin.test.assertSame(nullVersionLivePayload, nullVersionAfterLocalWrite)
        // (ii) `canonical_v2_latest_page` (`bodyRevision = "1"`, `confirmationVersion == null`, V2 omitting `questions`):
        // must adopt `bodyRevision = 1` while backfilling `actionCard.questions` so layout stays `ButtonRow`.
        val nullVersionAfterLatestPage =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = nullVersionLivePayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                nullVersionV2Envelope(
                                    state = "executed",
                                    content = answeredSummary,
                                    presentationCardJson = answeredPresentationJson,
                                    executedAt = "2026-12-14T09:37:35.098Z",
                                    bodyRevision = "1",
                                    replyCount = 1,
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val nullVersionMergedRow = nullVersionAfterLatestPage.messages.single()
        assertEquals(answeredSummary, nullVersionMergedRow.body)
        assertEquals(1L, nullVersionMergedRow.bodyRevision)
        assertEquals(1, nullVersionMergedRow.replyCount)
        val nullVersionMergedCard = kotlin.test.assertNotNull(nullVersionMergedRow.threadActionCard())
        assertNull(nullVersionMergedCard.confirmationVersion)
        assertEquals("executed", nullVersionMergedCard.state)
        assertEquals(singleChoiceQuestions, nullVersionMergedCard.questions)
        val nullVersionMergedSpec =
            kotlin.test.assertNotNull(nullVersionMergedCard.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES))
        assertEquals(QuestionCardLayout.ButtonRow, nullVersionMergedCard.questionCardLayout(nullVersionMergedSpec))
        // (iii) Open `prepared` card with `confirmationVersion == null` updated by V2 (`replyCount = 1`)
        // preserves both `questions` and addressee keys so the addressed viewer can still answer.
        val nullVersionOpenPayload =
            livePayload.copy(messages = listOf(answeredOnScreen.copy(body = "", metadata = nullVersionOpenCard.toMessageMetadata())))
        val nullVersionOpenUpdated =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = nullVersionOpenPayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                nullVersionV2Envelope(
                                    state = "prepared",
                                    content = "",
                                    presentationCardJson = askedPresentationJson,
                                    replyCount = 1,
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val nullVersionOpenCardAfter = kotlin.test.assertNotNull(nullVersionOpenUpdated.messages.single().threadActionCard())
        assertEquals(singleChoiceQuestions, nullVersionOpenCardAfter.questions)
        assertEquals(userA, nullVersionOpenCardAfter.questionAddresseeUserId)
        assertEquals("artin", nullVersionOpenCardAfter.questionAddresseeHandle)

        // 5c. Version transitions (`null -> 2` on channel conversion / re-confirmation, or `1 -> null`)
        // refuse backfilling V2-unprojected keys.
        val nullToV2Projected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = nullVersionOpenPayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                nullVersionV2Envelope(
                                    state = "prepared",
                                    content = "",
                                    presentationCardJson = askedPresentationJson,
                                    bodyRevision = "2",
                                    confirmationVersion = 2,
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val nullToV2Card = kotlin.test.assertNotNull(nullToV2Projected.messages.single().threadActionCard())
        assertEquals(2, nullToV2Card.confirmationVersion)
        assertNull(nullToV2Card.questionAddresseeUserId)
        assertNull(nullToV2Card.questionAddresseeHandle)
        assertTrue(nullToV2Card.questions.isEmpty())

        val v1ToNullProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = addressedPayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                nullVersionV2Envelope(
                                    state = "prepared",
                                    content = "",
                                    presentationCardJson = askedPresentationJson,
                                    bodyRevision = "2",
                                    confirmationVersion = null,
                                    sourceServerId = null,
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val v1ToNullCard = kotlin.test.assertNotNull(v1ToNullProjected.messages.single().threadActionCard())
        assertNull(v1ToNullCard.confirmationVersion)
        assertNull(v1ToNullCard.questionAddresseeUserId)
        assertNull(v1ToNullCard.questionAddresseeHandle)
        assertTrue(v1ToNullCard.questions.isEmpty())

        // 5d. Card identity conflict (`sourceServerId` differs) refuses backfilling even when
        // `confirmationVersion` matches (`null == null`), and a terminal -> non-terminal reopen
        // (`executed` v1 -> `prepared` v2) likewise refuses backfilling.
        val conflictingServerProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = nullVersionOpenPayload,
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes =
                            listOf(
                                nullVersionV2Envelope(
                                    state = "executed",
                                    content = answeredSummary,
                                    presentationCardJson = answeredPresentationJson,
                                    executedAt = "2026-12-14T09:37:35.098Z",
                                    bodyRevision = "2",
                                    confirmationVersion = null,
                                    sourceServerId = "server-other",
                                ),
                            ),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val conflictingServerCard = kotlin.test.assertNotNull(conflictingServerProjected.messages.single().threadActionCard())
        assertNull(conflictingServerCard.questionAddresseeUserId)
        assertTrue(conflictingServerCard.questions.isEmpty())

        val reopenedProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload =
                    livePayload.copy(
                        messages =
                            listOf(
                                answeredOnScreen.copy(
                                    metadata =
                                        answeredCard.copy(
                                            confirmationVersion = 1,
                                            questionAddresseeUserId = "u-maya",
                                            questionAddresseeHandle = "maya",
                                        ).toMessageMetadata(),
                                ),
                            ),
                    ),
                projection =
                    UnifiedScopeProjection(
                        scope = threadScope,
                        canonicalEnvelopes = listOf(repreparedV2Envelope),
                        coverageSummary = coverage,
                    ),
                currentUserId = userA,
            )
        val reopenedCard = kotlin.test.assertNotNull(reopenedProjected.messages.single().threadActionCard())
        assertEquals("prepared", reopenedCard.state)
        assertEquals(2, reopenedCard.confirmationVersion)
        assertNull(reopenedCard.questionAddresseeUserId)
        assertTrue(reopenedCard.questions.isEmpty())

        // 6. Deletion safety: when a V2 canonical update removes actionMetadata, attachments, or metadata keys,
        // reactive projection never resurrects removed cards, metadata keys, or attachments.
        val rowWithExtras =
            answeredOnScreen.copy(
                body = "Before edit",
                bodyRevision = 1L,
                metadata = openCard.toMessageMetadata() + ("custom.key" to "stale"),
                attachments =
                    listOf(
                        build.raft.app.thread.RaftThreadAttachmentItem(
                            id = "att-1",
                            name = "old.png",
                            mimeType = "image/png",
                            sizeBytes = 128L,
                        ),
                    ),
                reactions =
                    listOf(
                        build.raft.app.thread.RaftThreadReactionItem(
                            emoji = "👍",
                            count = 1,
                            selected = true,
                        ),
                    ),
            )
        val clearedEnvelope =
            CanonicalMessageEnvelopeV2(
                fact = CanonicalMessageNodeV2(
                    id = "f1c87d3c",
                    seq = 50L,
                    senderType = "agent",
                    senderId = "agent-sindre",
                    content = "After edit without attachments or card",
                    messageType = "chat",
                    createdAt = "2026-12-14T09:37:00.000Z",
                    senderName = "sindresorhus",
                    bodyRevision = "2",
                    editedAt = "2026-12-14T09:38:00.000Z",
                    actionMetadata = null,
                    attachments = emptyList(),
                    reactions = emptyList(),
                ),
                context =
                    CanonicalConversationContextV2.Thread(
                        replyScope = ReplyScopeRefV2(serverA, "th-card-4c92a239"),
                        parentTopLevelScope = TopLevelScopeRefV2.Channel(serverA, "ch-testbed"),
                        rootMessageRef = MessageRefV2(serverA, "m-root"),
                    ),
            )
        val clearedProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = livePayload.copy(messages = listOf(rowWithExtras)),
                projection = UnifiedScopeProjection(scope = threadScope, canonicalEnvelopes = listOf(clearedEnvelope), coverageSummary = coverage),
                currentUserId = userA,
            ).messages.single()
        assertEquals("After edit without attachments or card", clearedProjected.body)
        assertTrue(clearedProjected.metadata.isEmpty(), "Removed metadata / card must not return: ${clearedProjected.metadata}")
        assertTrue(clearedProjected.attachments.isEmpty(), "Removed attachments must not return")
        assertTrue(clearedProjected.reactions.isEmpty(), "Removed reactions must not return")

        // 7. #raft-architecture:#79: schema v7 persists `message-card` opaquely in `actionMetadata`,
        // protects newer card revisions from older reactive V2 copies, preserves live >64 KiB
        // `message-ui` snapshots and viewer-scoped `delegated-receipt.retractable`, and clears
        // metadata on retraction.
        val messageCardMeta = mapOf(
            "messageCard.card" to """{"version":1,"root":"r","elements":{}}""",
            "messageCard.revision" to "2",
        )
        val liveMessageCardRow =
            answeredOnScreen.copy(
                id = "m-card-687",
                seq = 51L,
                body = "Build green",
                metadata = messageCardMeta,
                replyCount = 0,
            )
        val olderCardRevisionEnvelope =
            clearedEnvelope.copy(
                fact = clearedEnvelope.fact.copy(
                    id = "m-card-687",
                    seq = 51L,
                    content = "Build green",
                    bodyRevision = null,
                    editedAt = null,
                    deletedAt = null,
                    actionMetadata =
                        kotlinx.serialization.json.Json.parseToJsonElement(
                            """{"kind":"message-card","revision":1,"card":{"version":1,"root":"r","elements":{}}}""",
                        ) as kotlinx.serialization.json.JsonObject,
                    replyCount = 2,
                ),
            )
        val replyBumpedProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = livePayload.copy(messages = listOf(liveMessageCardRow)),
                projection = UnifiedScopeProjection(scope = threadScope, canonicalEnvelopes = listOf(olderCardRevisionEnvelope), coverageSummary = coverage),
                currentUserId = userA,
            ).messages.single()
        assertEquals(2, replyBumpedProjected.replyCount)
        assertEquals(messageCardMeta, replyBumpedProjected.metadata)

        val retractedCardEnvelope =
            olderCardRevisionEnvelope.copy(
                fact = olderCardRevisionEnvelope.fact.copy(deletedAt = "2026-12-14T09:40:00.000Z"),
            )
        val retractedCardProjected =
            applyUnifiedScopeProjectionToPayload(
                currentPayload = livePayload.copy(messages = listOf(replyBumpedProjected)),
                projection = UnifiedScopeProjection(scope = threadScope, canonicalEnvelopes = listOf(retractedCardEnvelope), coverageSummary = coverage),
                currentUserId = userA,
            ).messages.single()
        assertTrue(retractedCardProjected.metadata.isEmpty(), "Retraction must still clear messageCard metadata")
    }
}

private suspend fun SqlDelightCanonicalMessageV2Store.upsertScopeBaselineForTest(
    scope: SyncScopeKey,
    parentScopeId: String?,
) {
    applyCoverage(
        scope = scope,
        envelopes = emptyList(),
        coverage = CanonicalMessageV2Coverage(
            lowSeq = 0L,
            highSeq = 0L,
            reachesOldest = true,
            headAtVerify = true,
            source = CanonicalMessageV2SegmentSource.Latest,
        ),
        revAtRequest = 0L,
        userDriven = true,
        threadParent = parentScopeId?.let {
            CanonicalMessageV2ThreadParent(
                parentScopeKind = "channel",
                parentScopeId = it,
                rootMessageId = "m-root-$it",
            )
        },
    )
}
