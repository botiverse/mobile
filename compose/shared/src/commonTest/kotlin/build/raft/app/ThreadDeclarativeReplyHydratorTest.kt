package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.localPendingMessage
import build.raft.app.SharedThreadStoreTestFixtures.replyPayload
import build.raft.app.SharedThreadStoreTestFixtures.startLocalSendForCurrentOwner
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.InboxItem
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.RaftFreshnessEvent
import build.raft.app.data.RaftFreshnessTrigger
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SavedMessageStatusSnapshot
import build.raft.app.data.SavedStatusRepository
import build.raft.app.data.ScreenError
import build.raft.app.data.SelectedServerStore
import build.raft.app.data.ThreadReplySummariesSnapshot
import build.raft.app.data.ThreadSnapshot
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
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2Segment
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.MessageRefV2
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.RaftInMemoryThreadReplyWindowStorage
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyMembershipV2
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ReplyScopeRefV2
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncCoreThreadRepliesStore
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadDurableReplyParent
import build.raft.app.network.sync.ThreadDurableTimelineAnchor
import build.raft.app.network.sync.ThreadDurableTimelinePage
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesAuthoritativeSnapshot
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope
import build.raft.app.network.sync.ThreadRepliesSyncWindowProducer
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * `#raft-architecture:#87` Step 3: declarative missing/behind targeted reply-summary hydrator
 * behind `mobile_thread_replies_sync_core_v0` (default OFF).
 */
@OptIn(RaftCoreInternalApi::class, ExperimentalCoroutinesApi::class)
class ThreadDeclarativeReplyHydratorTest {
    private val envId = TestThreadEnvironmentId
    private val partition =
        DurablePartitionKey(
            environmentId = envId,
            serverId = "server-1",
            principalId = "u1",
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
        )
    private val channelScope = SyncScopeKey(partition = partition, scopeId = "channel-1", scopeKind = "channel")
    private val page =
        ThreadRepliesPageIdentity(
            serverId = "server-1",
            principalId = "u1",
            parentScopeKind = "channel",
            parentScopeId = "channel-1",
        )

    private class CountingSavedStatusRepository(
        private val savedIds: Set<MessageId> = emptySet(),
        private val started: CompletableDeferred<Unit>? = null,
        private val release: CompletableDeferred<Unit>? = null,
    ) : SavedStatusRepository {
        val requests = mutableListOf<List<MessageId>>()
        override suspend fun checkSavedMessages(
            serverId: ServerId,
            messageIds: List<MessageId>,
        ): DataResult<SavedMessageStatusSnapshot> {
            requests += messageIds
            started?.complete(Unit)
            release?.await()
            return DataResult.Content(SavedMessageStatusSnapshot(savedIds))
        }
    }

    private class Step3DurableReader(
        override val replyWindowCache: RaftThreadReplyWindowCache,
        override val threadRepliesSyncStore: SyncCoreThreadRepliesStore,
        private val frame: ThreadDurableLastKnownFrame? = null,
        private val timelineProvider: ((ThreadDurableTimelineAnchor) -> ThreadDurableTimelinePage?)? = null,
        private val replyThreadTimelineProvider: ((String, ThreadDurableReplyParent) -> ThreadDurableTimelinePage?)? = null,
        private val segments: List<CanonicalMessageV2Segment> = emptyList(),
    ) : ThreadDurableLastKnownReader {
        override val supportsTimelineReads: Boolean
            get() = timelineProvider != null || replyThreadTimelineProvider != null

        override suspend fun read(partition: DurablePartitionKey, channelId: SyncScopeId): ThreadDurableLastKnownFrame? =
            if (channelId == "channel-1") frame else null

        override suspend fun readTimeline(
            partition: DurablePartitionKey,
            channelId: SyncScopeId,
            anchor: ThreadDurableTimelineAnchor,
            touchUserAccess: Boolean,
        ): ThreadDurableTimelinePage? = if (channelId == "channel-1") timelineProvider?.invoke(anchor) else null

        override suspend fun readReplyThreadTimeline(
            partition: DurablePartitionKey,
            threadChannelId: SyncScopeId,
            replyParent: ThreadDurableReplyParent,
            anchor: ThreadDurableTimelineAnchor,
            touchUserAccess: Boolean,
        ): ThreadDurableTimelinePage? = replyThreadTimelineProvider?.invoke(threadChannelId, replyParent)

        override suspend fun readSegments(
            partition: DurablePartitionKey,
            channelId: SyncScopeId,
            allowedScopeKinds: Set<String>,
        ): List<CanonicalMessageV2Segment> = if (channelId == "channel-1") segments else emptyList()
    }

    private fun reply(seq: Long, content: String, id: String = "r-$seq"): ReplyPreview =
        ReplyPreview(
            messageId = id,
            seq = seq,
            content = content,
            senderId = "u-peer",
            senderType = "user",
            senderName = "Peer",
            senderDisplayName = "Peer",
            createdAt = "2026-12-16T10:0$seq:00Z",
        )

    private fun threadUpdated(
        parentMessageId: String,
        threadChannelId: String,
        latestReply: ReplyPreview?,
        replyCount: Int,
        unreadCount: Int? = null,
        firstUnreadMessageId: String? = null,
    ): ThreadUpdated =
        ThreadUpdated(
            parentMessageId = MessageId(parentMessageId),
            threadChannelId = ChannelId(threadChannelId),
            replyCount = replyCount,
            lastReplyAt = latestReply?.createdAt,
            participantIds = latestReply?.let { listOf(MemberId(it.senderId)) }.orEmpty(),
            unreadCount = unreadCount,
            firstUnreadMessageId = firstUnreadMessageId?.let(::MessageId),
            latestReply = latestReply,
            parentChannelId = ChannelId("channel-1"),
            parentChannelType = "channel",
            syncCoreReplyWindow =
                ThreadRepliesSyncWindowEnvelope(
                    producer = ThreadRepliesSyncWindowProducer,
                    rootKind = "message",
                    rootServerId = page.serverId,
                    rootMessageId = parentMessageId,
                    relationKind = "replies",
                    parentScopeServerId = page.serverId,
                    parentScopeKind = page.parentScopeKind,
                    parentScopeId = page.parentScopeId,
                    backing = "sync-scope",
                    windowKind = "sync-scope-window",
                ),
        )

    private fun domainMessage(
        id: String,
        seq: Long,
        replyCount: Int = 0,
        threadChannelId: String? = null,
        unreadReplyCount: Int = 0,
    ): Message =
        Message(
            id = MessageId(id),
            threadId = ThreadId("channel-1"),
            channelId = ChannelId("channel-1"),
            threadChannelId = threadChannelId?.let(::ChannelId),
            seq = seq,
            author =
                MemberProfile(
                    id = MemberId("u-owner"),
                    displayName = "Owner",
                    handle = "owner",
                    kind = MemberKind.Human,
                    presence = Presence.Active,
                ),
            timestampLabel = "2026-12-16T09:00:00Z",
            body = "body-$id",
            replyCount = replyCount,
            unreadReplyCount = unreadReplyCount,
        )

    private fun threadSnapshotOf(
        messages: List<Message>,
        canLoadMoreBefore: Boolean = false,
        canLoadMoreAfter: Boolean = false,
    ): ThreadSnapshot =
        ThreadSnapshot(
            conversation =
                ConversationSummary(
                    threadId = ThreadId("channel-1"),
                    channelId = ChannelId("channel-1"),
                    name = "#general",
                    kind = ConversationKind.Channel,
                    joined = true,
                    permissions =
                        ConversationPermissions(
                            canRead = true,
                            canSend = true,
                            canAttach = true,
                            canCreateTask = true,
                        ),
                ),
            messages = messages,
            canLoadMoreBefore = canLoadMoreBefore,
            canLoadMoreAfter = canLoadMoreAfter,
        )

    private fun envelope(
        id: String,
        seq: Long,
        replyCount: Int = 0,
        threadChannelId: String? = null,
    ): CanonicalMessageEnvelopeV2 =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = id,
                    seq = seq,
                    senderType = "user",
                    senderId = "u-owner",
                    content = "body-$id",
                    messageType = "chat",
                    createdAt = "2026-12-16T09:00:00Z",
                    senderName = "Owner",
                    replyCount = replyCount,
                ),
            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
            childReplyScope = threadChannelId?.let { ReplyScopeRefV2("server-1", it) },
        )

    private fun childReplyEnvelope(
        threadChannelId: String,
        parentMessageId: String,
        id: String,
        seq: Long,
        content: String,
    ): CanonicalMessageEnvelopeV2 =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = id,
                    seq = seq,
                    senderType = "user",
                    senderId = "u-peer",
                    content = content,
                    messageType = "chat",
                    createdAt = "2026-12-16T09:0$seq:00Z",
                    senderName = "Peer",
                    replyCount = 0,
                ),
            context =
                CanonicalConversationContextV2.Thread(
                    replyScope = ReplyScopeRefV2("server-1", threadChannelId),
                    parentTopLevelScope = TopLevelScopeRefV2.Channel("server-1", "channel-1"),
                    rootMessageRef = MessageRefV2("server-1", parentMessageId),
                ),
            replyMembership =
                ReplyMembershipV2(
                    root = MessageRefV2("server-1", parentMessageId),
                    parentScope = ReplyScopeRefV2("server-1", "channel-1"),
                ),
        )

    private fun summaryItem(
        parentId: String,
        threadId: String,
        replyCount: Int,
        replies: List<ReplyPreview>,
        unreadCount: Int = 0,
        firstUnreadMessageId: String? = null,
        followed: Boolean? = null,
    ): InboxItem =
        InboxItem(
            key = "thread:$parentId",
            kind = InboxItemKind.Thread,
            channelId = ChannelId(threadId),
            channelName = "reply-thread",
            threadChannelId = ChannelId(threadId),
            parentChannelId = ChannelId("channel-1"),
            parentMessageId = MessageId(parentId),
            replyCount = replyCount,
            unreadCount = unreadCount,
            firstUnreadMessageId = firstUnreadMessageId?.let(::MessageId),
            latestReplies = replies,
            isFollowing = followed,
        )

    @Test
    fun flagOffPreservesLegacyImperativeSecondaryHydration() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val savedRepo = CountingSavedStatusRepository()
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("m-plain-1", seq = 10L),
                                domainMessage("p-missing", seq = 11L, replyCount = 2, threadChannelId = "t-missing"),
                            )
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, _ ->
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads = listOf(summaryItem("p-missing", "t-missing", 2, listOf(reply(1, "r1"), reply(2, "r2")))),
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = setOf("p-missing"),
                        )
                    )
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                savedStatusRepository = savedRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { false },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()

        assertEquals(
            1,
            repo.getThreadReplySummariesRequests.size,
            "flag OFF keeps legacy whole-screen secondary refresh",
        )
        assertEquals(
            listOf("m-plain-1", "p-missing"),
            repo.getThreadReplySummariesRequests.single().second.map { it.value },
            "flag OFF sends ALL visible messages to getThreadReplySummaries (legacy behavior)",
        )
        assertEquals(1, savedRepo.requests.size, "flag OFF runs enrichSavedStatus inside secondary refresh")
        store.clear()
        scope.cancel()
    }

    /**
     * #proj-mobile:#269: with mobile_thread_replies_sync_core_v0 off nothing reads the SyncCore reply store,
     * so a refresh must not run the SyncCore reply rebaseline; the reply windows must still be persisted
     * and shown through the legacy path.
     */
    private suspend fun kotlinx.coroutines.test.TestScope.startFlagOffWithSyncStore(
        verify: (SyncCoreThreadRepliesStore, RaftThreadReplyWindowCache, SharedThreadStore) -> Unit,
    ) {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("m-plain-1", seq = 10L),
                                domainMessage("p-missing", seq = 11L, replyCount = 2, threadChannelId = "t-missing"),
                            )
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, _ ->
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads = listOf(summaryItem("p-missing", "t-missing", 2, listOf(reply(1, "r1"), reply(2, "r2")))),
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = setOf("p-missing"),
                        )
                    )
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                savedStatusRepository = CountingSavedStatusRepository(),
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { false },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()

        assertEquals(1, repo.getThreadReplySummariesRequests.size, "flag OFF keeps the whole-screen secondary refresh")
        verify(syncStore, cache, store)
        store.clear()
        scope.cancel()
    }

    @Test
    fun flagOffDoesNotBeginSyncCoreReplyRebaseline() = runTest {
        startFlagOffWithSyncStore { syncStore, _, _ ->
            // The store's generations are monotonic: the first begin after the refresh is generation 1
            // only if the refresh began none.
            assertEquals(1L, syncStore.beginAuthoritativeRebaseline(envId, page))
        }
    }

    @Test
    fun flagOffStillPersistsReplyWindowsWithSyncStore() = runTest {
        var persisted: Map<String, build.raft.app.network.sync.RaftCachedThreadReplyWindow> = emptyMap()
        startFlagOffWithSyncStore { _, cache, _ -> persisted = cache.peekLoaded(page) }
        assertEquals(listOf("r1", "r2"), persisted["p-missing"]?.model?.replies?.map { it.content })
    }

    @Test
    fun flagOffStillShowsRepliesWithSyncStore() = runTest {
        startFlagOffWithSyncStore { _, _, store ->
            assertEquals(
                listOf("r1", "r2"),
                store.state.value.replyMetadataByParentId["p-missing"]?.inlineReplies?.replies?.map { it.content },
            )
        }
    }

    @Test
    fun localFirstZeroNetworkHydrationFromColdDiskAndUnifiedChildThreads() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        // Persist p-disk window to storage using a TestScope-backed writer, then open a COLD cache
        // whose in-memory peekLoaded is empty (disk-only!).
        val writerCache = RaftThreadReplyWindowCache(storage, this)
        writerCache.record(
            listOf(
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(page, "p-disk", "t-disk"),
                    model = initialThreadRepliesReadModel(listOf(reply(1, "disk-1"), reply(2, "disk-2")), 2, InlineThreadReplyPreviewLimit),
                    revision = 1L,
                    fromLocalCache = false,
                )
            )
        )
        advanceUntilIdle()

        val coldCache = RaftThreadReplyWindowCache(storage, this)
        assertTrue(coldCache.peekLoaded(page).isEmpty(), "cold cache must start without p-disk in memory")
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = coldCache)

        val childScope = SyncScopeKey(partition = partition, scopeId = "t-child", scopeKind = "thread")
        val childPage =
            ThreadDurableTimelinePage(
                scope = childScope,
                envelopes =
                    listOf(
                        childReplyEnvelope("t-child", "p-child", "c-1", 1L, "local-child-1"),
                        childReplyEnvelope("t-child", "p-child", "c-2", 2L, "local-child-2"),
                    ),
                cursor = PersistedCursor(2L, 1L, 2L, hasLoadedOldest = true, epoch = "e1"),
                segments = emptyList(),
                hasOlderStored = false,
                hasNewerStored = false,
                reachesOldest = true,
                reachesHead = true,
                insideProvenSegment = true,
            )
        val reader =
            Step3DurableReader(
                replyWindowCache = coldCache,
                threadRepliesSyncStore = syncStore,
                replyThreadTimelineProvider = { threadId, parent ->
                    if (threadId == "t-child" && parent.rootMessageId == "p-child") childPage else null
                },
            )
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("p-disk", seq = 10L, replyCount = 2, threadChannelId = "t-disk"),
                                domainMessage("p-child", seq = 11L, replyCount = 2, threadChannelId = "t-child"),
                            )
                        )
                    ),
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                durableLastKnownReader = reader,
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isUnifiedMessageStoreEnabled = { true },
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()

        assertTrue(
            repo.getThreadReplySummariesRequests.isEmpty(),
            "complete local disk + child-thread previews must require 0 network calls: ${repo.getThreadReplySummariesRequests}",
        )
        assertEquals(
            listOf("disk-1", "disk-2"),
            store.state.value.replyMetadataByParentId["p-disk"]?.inlineReplies?.replies?.map { it.content },
        )
        assertEquals(
            listOf("local-child-1", "local-child-2"),
            store.state.value.replyMetadataByParentId["p-child"]?.inlineReplies?.replies?.map { it.content },
        )
        store.clear()
        scope.cancel()
    }

    @Test
    fun targetedMissingOnlyHydrationDecoupledFromSavedStatusAndPreservesIdentity() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        syncStore.ingestAuthoritativeSummaries(
            envId,
            page,
            listOf(
                ThreadRepliesAuthoritativeSnapshot(
                    identity = ThreadRepliesScopeIdentity(page, "p-auth", "t-auth"),
                    replies = listOf(reply(1, "already-auth")),
                    replyCount = 1,
                )
            ),
        )
        val savedRepo = CountingSavedStatusRepository()
        val summaryGate = CompletableDeferred<Unit>()
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("plain-1", seq = 1L),
                                domainMessage("plain-2", seq = 2L),
                                domainMessage("p-auth", seq = 3L, replyCount = 1, threadChannelId = "t-auth"),
                                domainMessage("p-miss", seq = 4L, replyCount = 2),
                            )
                        )
                    ),
            ).apply {
                releaseThreadReplySummaries = summaryGate
                threadReplySummariesProvider = { _, ids ->
                    assertEquals(listOf(MessageId("p-miss")), ids, "must request ONLY missing parent")
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads =
                                listOf(
                                    summaryItem(
                                        parentId = "p-miss",
                                        threadId = "t-miss",
                                        replyCount = 2,
                                        replies = listOf(reply(1, "miss-1"), reply(2, "miss-2")),
                                        unreadCount = 1,
                                        firstUnreadMessageId = "r-2",
                                        followed = true,
                                    )
                                ),
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = setOf("p-miss"),
                        )
                    )
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                savedStatusRepository = savedRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        runCurrent()

        assertEquals(1, savedRepo.requests.size, "enrichSavedStatus must run independently of reply hydration")
        assertEquals(1, repo.getThreadReplySummariesRequests.size)
        assertEquals(listOf("p-miss"), repo.getThreadReplySummariesRequests.single().second.map { it.value })

        val sliceBefore = store.state.value.timelineSlice
        val authMetaBefore = assertNotNull(store.state.value.replyMetadataByParentId["p-auth"])

        summaryGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, savedRepo.requests.size, "targeted reply hydration must NOT re-trigger enrichSavedStatus")
        assertEquals(1, repo.getThreadReplySummariesRequests.size, "must not re-fetch after authoritative commit")
        assertSame(sliceBefore, store.state.value.timelineSlice, "timelineSlice must stay === when targeted hydration commits")
        assertSame(authMetaBefore, store.state.value.replyMetadataByParentId["p-auth"], "untouched sibling metadata must stay ===")
        val missMeta = assertNotNull(store.state.value.replyMetadataByParentId["p-miss"])
        assertEquals("t-miss", missMeta.threadChannelId)
        assertEquals(2, missMeta.replyCount)
        assertEquals(1, missMeta.unreadReplyCount)
        assertEquals("r-2", missMeta.firstUnreadReplyMessageId)
        assertTrue(missMeta.isThreadFollowed)
        assertEquals(listOf("miss-1", "miss-2"), missMeta.inlineReplies?.replies?.map { it.content })
        store.clear()
        scope.cancel()
    }

    @Test
    fun slowEnrichSavedStatusCompletingAfterDeclarativeHydrationPreservesViewerMetadataAndIsSaved() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val savedStarted = CompletableDeferred<Unit>()
        val savedRelease = CompletableDeferred<Unit>()
        val savedRepo =
            CountingSavedStatusRepository(
                savedIds = setOf(MessageId("p-miss")),
                started = savedStarted,
                release = savedRelease,
            )
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("plain-1", seq = 1L),
                                domainMessage("p-miss", seq = 2L, replyCount = 2),
                            )
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, _ ->
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads =
                                listOf(
                                    summaryItem(
                                        parentId = "p-miss",
                                        threadId = "t-miss",
                                        replyCount = 2,
                                        replies = listOf(reply(1, "r1"), reply(2, "r2")),
                                        unreadCount = 2,
                                        firstUnreadMessageId = "r-1",
                                        followed = true,
                                    )
                                ),
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = setOf("p-miss"),
                        )
                    )
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                savedStatusRepository = savedRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        savedStarted.await()
        runCurrent()

        // Declarative hydration already landed BEFORE slow enrichSavedStatus completed.
        val beforeSavedMeta = assertNotNull(store.state.value.replyMetadataByParentId["p-miss"])
        assertEquals("t-miss", beforeSavedMeta.threadChannelId)
        assertEquals(2, beforeSavedMeta.unreadReplyCount)
        assertEquals("r-1", beforeSavedMeta.firstUnreadReplyMessageId)
        assertTrue(beforeSavedMeta.isThreadFollowed)

        // Now slow enrichSavedStatus finishes: must set isSaved=true WITHOUT clobbering reply metadata!
        savedRelease.complete(Unit)
        advanceUntilIdle()

        val afterSavedMeta = assertNotNull(store.state.value.replyMetadataByParentId["p-miss"])
        assertEquals("t-miss", afterSavedMeta.threadChannelId, "slow enrichSavedStatus must not wipe threadChannelId")
        assertEquals(2, afterSavedMeta.unreadReplyCount, "slow enrichSavedStatus must not wipe unreadReplyCount")
        assertEquals("r-1", afterSavedMeta.firstUnreadReplyMessageId, "slow enrichSavedStatus must not wipe firstUnreadReplyMessageId")
        assertTrue(afterSavedMeta.isThreadFollowed, "slow enrichSavedStatus must not wipe isThreadFollowed")
        assertEquals(listOf("r1", "r2"), afterSavedMeta.inlineReplies?.replies?.map { it.content })
        assertTrue(
            store.state.value.payload.messages.single { it.id == "p-miss" }.isSaved,
            "slow enrichSavedStatus must still apply isSaved=true",
        )
        store.clear()
        scope.cancel()
    }

    @Test
    fun liveDeleteToZeroAndLiveNewReplyDuringInFlightTargetedFetchNeverResurrectOrClobberUnread() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val call1Started = CompletableDeferred<Unit>()
        val call1Release = CompletableDeferred<Unit>()
        val call2Started = CompletableDeferred<Unit>()
        val call2Release = CompletableDeferred<Unit>()
        var callCount = 0
        var call2Ids: List<String> = emptyList()
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("p-del", seq = 1L, replyCount = 2, threadChannelId = "t-del"),
                                domainMessage("p-live", seq = 2L, replyCount = 1, threadChannelId = "t-live"),
                            )
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, ids ->
                    callCount += 1
                    if (callCount == 1) {
                        call1Started.complete(Unit)
                        call1Release.await()
                        // Server snapshot from T1 (before live events): p-del still had 2 replies, p-live was omitted,
                        // plus a stale followed-threads row for p-live that is NOT in channelSummaryParentIds.
                        DataResult.Content(
                            ThreadReplySummariesSnapshot(
                                threads =
                                    listOf(
                                        summaryItem(
                                            parentId = "p-del",
                                            threadId = "t-del",
                                            replyCount = 2,
                                            replies = listOf(reply(1, "stale-deleted-1"), reply(2, "stale-deleted-2")),
                                            unreadCount = 1,
                                            firstUnreadMessageId = "r-2",
                                        ),
                                        summaryItem(
                                            parentId = "p-live",
                                            threadId = "t-live",
                                            replyCount = 0,
                                            replies = emptyList(),
                                        ),
                                    ),
                                channelSummariesAuthoritative = true,
                                channelSummaryParentIds = setOf("p-del"),
                            )
                        )
                    } else {
                        // Call 2 (T3 > T2): backfill the earlier slot under p-live's provisional live frame.
                        call2Ids = ids.map { it.value }
                        call2Started.complete(Unit)
                        call2Release.await()
                        DataResult.Content(
                            ThreadReplySummariesSnapshot(
                                threads =
                                    listOf(
                                        summaryItem(
                                            parentId = "p-live",
                                            threadId = "t-live",
                                            replyCount = 2,
                                            replies = listOf(reply(1, "older-r1", id = "r-live-1"), reply(2, "live-new-reply", id = "r-live-2")),
                                            unreadCount = 1,
                                            firstUnreadMessageId = "r-live-2",
                                        )
                                    ),
                                channelSummariesAuthoritative = true,
                                channelSummaryParentIds = setOf("p-live"),
                            )
                        )
                    }
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        call1Started.await()

        // While targeted fetch (requested at T1) is in flight:
        // 1. Live delete-to-zero arrives for p-del at T2 > T1.
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                threadUpdated("p-del", "t-del", latestReply = null, replyCount = 0),
            )
        )
        // 2. Live new reply with unread arrives for p-live at T2 > T1 (replyCount=2 provisional window).
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                threadUpdated(
                    parentMessageId = "p-live",
                    threadChannelId = "t-live",
                    latestReply = reply(2, "live-new-reply", id = "r-live-2"),
                    replyCount = 2,
                    unreadCount = 1,
                    firstUnreadMessageId = "r-live-2",
                )
            )
        )
        runCurrent()

        // Release stale T1 targeted fetch response; p-live triggers Call 2 to backfill its provisional window.
        call1Release.complete(Unit)
        call2Started.await()

        assertEquals(listOf("p-live"), call2Ids, "Call 2 must request ONLY p-live (p-del must NOT be refetched)")
        val delMetaAfterCall1 = assertNotNull(store.state.value.replyMetadataByParentId["p-del"])
        assertEquals(0, delMetaAfterCall1.replyCount, "stale T1 response must NEVER resurrect live delete-to-zero count")
        assertEquals(0, delMetaAfterCall1.unreadReplyCount, "stale T1 response must NEVER resurrect deleted unread count")
        assertNull(delMetaAfterCall1.firstUnreadReplyMessageId)
        assertTrue(
            delMetaAfterCall1.inlineReplies == null || delMetaAfterCall1.inlineReplies.replies.isEmpty(),
            "stale T1 response must NEVER resurrect deleted replies in SyncCore",
        )
        assertTrue(
            RaftThreadReplyWindowCache(storage, this).loadParents(page, listOf("p-del")).isEmpty(),
            "stale T1 response must NEVER resurrect deleted window on disk",
        )

        val liveMetaAfterCall1 = assertNotNull(store.state.value.replyMetadataByParentId["p-live"])
        assertEquals(2, liveMetaAfterCall1.replyCount, "stale omitted T1 response must NEVER zero newer live replyCount")
        assertEquals(1, liveMetaAfterCall1.unreadReplyCount, "stale omitted T1 response must NEVER clobber live unreadReplyCount")
        assertEquals("r-live-2", liveMetaAfterCall1.firstUnreadReplyMessageId, "stale omitted T1 response must NEVER clobber live firstUnread")
        assertEquals(listOf("live-new-reply"), liveMetaAfterCall1.inlineReplies?.replies?.map { it.content })

        // Release Call 2 returning post-T2 authoritative snapshot: backfills older-r1 underneath live-new-reply!
        call2Release.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, callCount, "must converge after Call 2 without looping")
        assertEquals(
            listOf("older-r1", "live-new-reply"),
            store.state.value.replyMetadataByParentId["p-live"]?.inlineReplies?.replies?.map { it.content },
        )
        assertEquals(0, store.state.value.replyMetadataByParentId["p-del"]?.replyCount)
        store.clear()
        scope.cancel()
    }

    @Test
    fun singleFlightChunkingDrainsSequentiallyWithoutCancellingInFlightBatch() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val firstBatchStarted = CompletableDeferred<Unit>()
        val firstBatchRelease = CompletableDeferred<Unit>()
        var concurrentFlights = 0
        var maxConcurrentFlights = 0
        val requestedChunks = mutableListOf<List<String>>()
        val initialMessages =
            (1..65).map { idx ->
                domainMessage("p-$idx", seq = idx.toLong(), replyCount = 1, threadChannelId = "t-$idx")
            }
        val repo =
            FakeConversationRepository(
                threadResult = DataResult.Content(threadSnapshotOf(initialMessages)),
            ).apply {
                threadReplySummariesProvider = { _, ids ->
                    val rawIds = ids.map { it.value }
                    requestedChunks += rawIds
                    concurrentFlights += 1
                    if (concurrentFlights > maxConcurrentFlights) maxConcurrentFlights = concurrentFlights
                    try {
                        if (requestedChunks.size == 1) {
                            firstBatchStarted.complete(Unit)
                            firstBatchRelease.await()
                        }
                        DataResult.Content(
                            ThreadReplySummariesSnapshot(
                                threads =
                                    rawIds.map { id ->
                                        summaryItem(id, "t-${id.removePrefix("p-")}", 1, listOf(reply(1, "reply-$id", id = "r-$id")))
                                    },
                                channelSummariesAuthoritative = true,
                                channelSummaryParentIds = rawIds.toSet(),
                            )
                        )
                    } finally {
                        concurrentFlights -= 1
                    }
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        runCurrent()
        firstBatchStarted.await()

        assertEquals(1, requestedChunks.size)
        assertEquals(50, requestedChunks[0].size, "chunk 1 must cap at DEFAULT_REPLY_HYDRATION_BATCH_SIZE=50")
        assertEquals((1..50).map { "p-$it" }, requestedChunks[0])

        // Trigger another state emission on the SAME page while batch 1 is in flight (must NOT cancel batch 1 or start overlapping call).
        store.accept(SharedThreadIntent.SetPagingAvailability(canLoadMoreBefore = true, canLoadMoreAfter = false))
        runCurrent()
        assertEquals(1, requestedChunks.size, "new state emission on same page must never overlap in-flight chunk")
        assertEquals(1, maxConcurrentFlights)

        firstBatchRelease.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, maxConcurrentFlights, "single-flight must never overlap chunks")
        assertEquals(2, requestedChunks.size)
        assertEquals((51..65).map { "p-$it" }, requestedChunks[1], "chunk 2 must drain remaining 15 missing parents")
        assertEquals("reply-p-65", store.state.value.replyMetadataByParentId["p-65"]?.inlineReplies?.replies?.single()?.content)
        store.clear()
        scope.cancel()
    }

    @Test
    fun antiLoopGuardrailsHandleSystemOnlyRetractedShortAndServerOmittedParents() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("p-sys", seq = 1L, replyCount = 3, threadChannelId = "t-sys"),
                                domainMessage("p-retract", seq = 2L, replyCount = 3, threadChannelId = "t-retract"),
                                domainMessage("p-omit-known", seq = 3L, replyCount = 2, threadChannelId = "t-omit"),
                                domainMessage("p-omit-unknown", seq = 4L, replyCount = 2, threadChannelId = null),
                            )
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, _ ->
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads =
                                listOf(
                                    summaryItem("p-sys", "t-sys", replyCount = 3, replies = emptyList()),
                                    summaryItem("p-retract", "t-retract", replyCount = 3, replies = listOf(reply(2, "visible-only"))),
                                ),
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = setOf("p-sys", "p-retract"),
                        )
                    )
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()
        store.accept(SharedThreadIntent.SetPagingAvailability(canLoadMoreBefore = true, canLoadMoreAfter = false))
        advanceTimeBy(120_000L)
        advanceUntilIdle()

        assertEquals(
            1,
            repo.getThreadReplySummariesRequests.size,
            "system-only, retracted/hiddenForMe short, and server-omitted parents must NEVER loop",
        )
        assertEquals(3, store.state.value.replyMetadataByParentId["p-sys"]?.replyCount)
        assertTrue(store.state.value.replyMetadataByParentId["p-sys"]?.inlineReplies?.replies?.isEmpty() == true)
        assertEquals(
            listOf("visible-only"),
            store.state.value.replyMetadataByParentId["p-retract"]?.inlineReplies?.replies?.map { it.content },
        )
        assertEquals(0, store.state.value.replyMetadataByParentId["p-omit-known"]?.replyCount)
        assertEquals(0, store.state.value.replyMetadataByParentId["p-omit-unknown"]?.replyCount)
        store.clear()
        scope.cancel()
    }

    @Test
    fun unreadJumpTargetPrioritizedIntoFirstChunkOnCoveredLocalJumpAndAutoClearsWhenAlreadyAuthoritative() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val islandEnvelopes =
            (1..60).map { idx ->
                envelope("p-$idx", seq = idx.toLong(), replyCount = 1, threadChannelId = "t-$idx")
            }
        val fullSegment =
            CanonicalMessageV2Segment(
                lowSeq = 1L,
                highSeq = 100L,
                reachesOldest = true,
                headAtVerify = true,
                verifiedAtMs = 1_000L,
                source = CanonicalMessageV2SegmentSource.Latest,
            )
        val islandPage =
            ThreadDurableTimelinePage(
                scope = channelScope,
                envelopes = islandEnvelopes,
                cursor = PersistedCursor(100L, 1L, 100L, hasLoadedOldest = true, epoch = "e1"),
                segments = listOf(fullSegment),
                hasOlderStored = false,
                hasNewerStored = true,
                reachesOldest = true,
                reachesHead = false,
                insideProvenSegment = true,
            )
        val reader =
            Step3DurableReader(
                replyWindowCache = cache,
                threadRepliesSyncStore = syncStore,
                timelineProvider = { anchor ->
                    if (anchor is ThreadDurableTimelineAnchor.AroundMessageId && anchor.messageId == "p-60") islandPage else null
                },
                segments = listOf(fullSegment),
            )
        val requestedBatches = mutableListOf<List<String>>()
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            (81..100).map { idx -> domainMessage("tail-$idx", seq = idx.toLong()) }
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, ids ->
                    val raw = ids.map { it.value }
                    requestedBatches += raw
                    val answered = raw.filterNot { it == "p-60" }
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads =
                                answered.map { id ->
                                    summaryItem(id, "t-${id.removePrefix("p-")}", 1, listOf(reply(1, "r-$id", id = "r-$id")))
                                },
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = answered.toSet(),
                        )
                    )
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                durableLastKnownReader = reader,
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isUnifiedMessageStoreEnabled = { true },
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()
        assertTrue(requestedBatches.isEmpty(), "tail has no reply parents")

        store.accept(
            SharedThreadIntent.JumpToMessage(
                messageId = "p-60",
                unreadThreadPill = true,
                prewarmThreadChannelId = "t-60",
            )
        )
        advanceUntilIdle()
        advanceTimeBy(60_000L)
        advanceUntilIdle()

        assertEquals(2, requestedBatches.size, "60 missing parents drain in 2 chunks (50 + 10) without looping")
        assertEquals(50, requestedBatches[0].size)
        assertEquals("p-60", requestedBatches[0].first(), "unread jump target p-60 must be prioritized FIRST into batch 1")
        assertEquals(10, requestedBatches[1].size)
        assertEquals(0, store.state.value.replyMetadataByParentId["p-60"]?.replyCount)

        // In-place unread jump on already-Authoritative parent p-1 must auto-clear unreadJumpTargetId
        // so a subsequent live delete-to-zero on p-1 does NOT trigger a spurious network refetch!
        val batchesBeforeInPlaceJump = requestedBatches.size
        store.accept(SharedThreadIntent.JumpToMessage(messageId = "p-1", unreadThreadPill = true))
        advanceUntilIdle()
        assertEquals(batchesBeforeInPlaceJump, requestedBatches.size, "already-Authoritative target needs 0 network calls")

        store.accept(SharedThreadIntent.ApplyRealtimeEvent(threadUpdated("p-1", "t-1", latestReply = null, replyCount = 0)))
        advanceUntilIdle()
        assertEquals(
            batchesBeforeInPlaceJump,
            requestedBatches.size,
            "auto-cleared unreadJumpTargetId must NOT re-trigger fetch when p-1 later deletes to 0",
        )
        store.clear()
        scope.cancel()
    }

    @Test
    fun boundedExponentialBackoffOnRetryableErrorAndNonAuthoritativeFallbackResetByReconnect() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val freshnessFlow = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 8)
        var attempt = 0
        val attemptTimes = mutableListOf<Long>()
        val requestedIdsPerAttempt = mutableListOf<List<String>>()
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(
                                domainMessage("plain-sibling", seq = 1L, replyCount = 0),
                                domainMessage("p-retry", seq = 2L, replyCount = 2, threadChannelId = "t-retry"),
                            )
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, ids ->
                    attempt += 1
                    attemptTimes += testScheduler.currentTime
                    requestedIdsPerAttempt += ids.map { it.value }
                    when (attempt) {
                        1 -> DataResult.Error(ScreenError(code = "network_timeout", retryable = true))
                        2 ->
                            DataResult.Content(
                                ThreadReplySummariesSnapshot(
                                    threads = listOf(summaryItem("p-retry", "t-retry", replyCount = 2, replies = emptyList(), followed = true)),
                                    followedThreadKeys = setOf("thread:p-retry"),
                                    channelSummariesAuthoritative = false,
                                    channelSummaryParentIds = emptySet(),
                                )
                            )
                        3 -> DataResult.Error(ScreenError(code = "http_503", retryable = true))
                        else ->
                            DataResult.Content(
                                ThreadReplySummariesSnapshot(
                                    threads = listOf(summaryItem("p-retry", "t-retry", replyCount = 2, replies = listOf(reply(1, "recovered-1"), reply(2, "recovered-2")))),
                                    channelSummariesAuthoritative = true,
                                    channelSummaryParentIds = setOf("p-retry"),
                                )
                            )
                    }
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                freshness = freshnessFlow,
                freshnessNowMillis = { testScheduler.currentTime },
            )
        store.setFreshnessObserver(serverId = "server-1", active = true)

        store.accept(SharedThreadIntent.Start(basePayload()))
        runCurrent()
        assertEquals(1, attempt, "attempt 1 runs immediately and fails -> 2_000ms backoff")

        advanceTimeBy(1_999L)
        runCurrent()
        assertEquals(1, attempt, "must not retry before 2_000ms backoff elapses")

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, attempt, "attempt 2 runs at +2_000ms -> non-authoritative fallback -> 4_000ms backoff")
        assertTrue(store.state.value.replyMetadataByParentId["p-retry"]?.isThreadFollowed == true)
        assertNull(
            store.state.value.replyMetadataByParentId["p-retry"]?.inlineReplies,
            "non-authoritative fallback must never commit Authoritative projection to SyncCore",
        )

        advanceTimeBy(3_999L)
        runCurrent()
        assertEquals(2, attempt, "must not retry before 4_000ms backoff elapses")

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(3, attempt, "attempt 3 runs at +4_000ms -> retryable error -> 8_000ms backoff")

        // NetworkRestored fires at t=6_500ms (well before 8_000ms backoff at t=14_000ms):
        // onReconnectOrResume() must immediately issue a targeted retry for ONLY ["p-retry"] (excluding plain-sibling).
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(3, attempt)
        freshnessFlow.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        advanceUntilIdle()

        assertTrue(attempt >= 4, "NetworkRestored must reset backoff immediately and hydrate")
        val firstAttemptAt = attemptTimes.first()
        assertEquals(listOf(0L, 2_000L, 6_000L, 6_500L), attemptTimes.take(4).map { it - firstAttemptAt })
        assertEquals(
            listOf("p-retry"),
            requestedIdsPerAttempt[3],
            "onReconnectOrResume() itself must fire targeted retry for ONLY ['p-retry'] at t=6_500ms",
        )
        assertEquals(
            listOf("recovered-1", "recovered-2"),
            store.state.value.replyMetadataByParentId["p-retry"]?.inlineReplies?.replies?.map { it.content },
        )
        store.clear()
        scope.cancel()
    }

    @Test
    fun offlineDurableLastKnownNoPermissionReplyThreadAndClearFences() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)

        // 1. Offline fence: 0 network calls while offline; hydrates cleanly once back online + reconnect.
        var online = false
        val freshnessFlow = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 8)
        val offlineRepo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(listOf(domainMessage("p-off", seq = 1L, replyCount = 1, threadChannelId = "t-off")))
                    ),
            ).apply {
                threadReplySummariesProvider = { _, _ ->
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads = listOf(summaryItem("p-off", "t-off", 1, listOf(reply(1, "after-online")))),
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = setOf("p-off"),
                        )
                    )
                }
            }
        val offlineDs =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = offlineRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val offlineStore =
            SharedThreadStore(
                dataSource = offlineDs,
                scope = scope,
                freshness = freshnessFlow,
                freshnessNowMillis = { testScheduler.currentTime },
                isNetworkAvailable = { online },
            )
        offlineStore.setFreshnessObserver(serverId = "server-1", active = true)
        offlineStore.accept(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()
        assertTrue(offlineRepo.getThreadReplySummariesRequests.isEmpty(), "offline fence must block network hydration")

        online = true
        freshnessFlow.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        advanceUntilIdle()
        assertEquals(
            listOf("after-online"),
            offlineStore.state.value.replyMetadataByParentId["p-off"]?.inlineReplies?.replies?.map { it.content },
        )
        offlineStore.clear()

        // 2. durableLastKnown fence (while opening refresh is in flight): 0 targeted network calls!
        val durableFrame =
            ThreadDurableLastKnownFrame(
                scope = channelScope,
                envelopes = listOf(envelope("p-dur", seq = 1L, replyCount = 2, threadChannelId = "t-dur")),
                cursor = PersistedCursor(1L, 1L, 1L, hasLoadedOldest = true, epoch = "e1"),
            )
        val openGate = CompletableDeferred<Unit>()
        val durableRepo = FakeConversationRepository().apply { releaseGetThread = openGate }
        val durableDs =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = durableRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore, frame = durableFrame),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val durableStore = SharedThreadStore(dataSource = durableDs, scope = scope, freshnessNowMillis = { testScheduler.currentTime })
        durableStore.dispatch(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()
        assertTrue(durableStore.state.value.payload.durableLastKnown)
        assertTrue(durableRepo.getThreadReplySummariesRequests.isEmpty(), "durableLastKnown must block targeted network hydration")
        durableStore.clear()
        openGate.complete(Unit)

        // 3. NoPermission latch: stops retrying permanently until start/reconnect!
        val deniedRepo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(listOf(domainMessage("p-denied", seq = 1L, replyCount = 1, threadChannelId = "t-denied")))
                    ),
            ).apply {
                threadReplySummariesProvider = { _, _ ->
                    DataResult.NoPermission(PermissionBlocker(code = "forbidden", serverCode = "channel_access_lost"))
                }
            }
        val deniedDs =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = deniedRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val deniedStore = SharedThreadStore(dataSource = deniedDs, scope = scope, freshnessNowMillis = { testScheduler.currentTime })
        deniedStore.accept(SharedThreadIntent.Start(basePayload()))
        advanceTimeBy(120_000L)
        advanceUntilIdle()
        assertEquals(1, deniedRepo.getThreadReplySummariesRequests.size, "NoPermission must stop retrying immediately")
        deniedStore.clear()

        // 4. ReplyThread surface fence.
        val replyRepo = FakeConversationRepository()
        val replyDs =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = replyRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val replyStore = SharedThreadStore(dataSource = replyDs, scope = scope, freshnessNowMillis = { testScheduler.currentTime })
        replyStore.accept(SharedThreadIntent.Start(replyPayload("p-root", "t-root")))
        advanceUntilIdle()
        assertTrue(replyRepo.getThreadReplySummariesRequests.isEmpty(), "ReplyThread surface must never run declarative hydration")
        replyStore.clear()

        // 5. clear() cancels armed backoff timer (0 late requests after clear).
        val clearRepo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(listOf(domainMessage("p-clear", seq = 1L, replyCount = 1, threadChannelId = "t-clear")))
                    ),
            ).apply {
                threadReplySummariesProvider = { _, _ ->
                    DataResult.Error(ScreenError(code = "temp_fail", retryable = true))
                }
            }
        val clearDs =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = clearRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val clearScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val clearStore = SharedThreadStore(dataSource = clearDs, scope = clearScope, freshnessNowMillis = { testScheduler.currentTime })
        clearStore.accept(SharedThreadIntent.Start(basePayload()))
        runCurrent()
        assertEquals(1, clearRepo.getThreadReplySummariesRequests.size)
        clearStore.clear()
        advanceTimeBy(60_000L)
        advanceUntilIdle()
        assertEquals(1, clearRepo.getThreadReplySummariesRequests.size, "clear() must cancel pending backoff wake timer")
        clearScope.cancel()
        scope.cancel()
    }

    @Test
    fun localOlderAndNewerPagingUseTargetedDeclarativeHydrationInsteadOfWholeScreenSecondary() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val fullSegment =
            CanonicalMessageV2Segment(
                lowSeq = 1L,
                highSeq = 30L,
                reachesOldest = true,
                headAtVerify = true,
                verifiedAtMs = 1_000L,
                source = CanonicalMessageV2SegmentSource.Latest,
            )
        val olderPage =
            ThreadDurableTimelinePage(
                scope = channelScope,
                envelopes =
                    listOf(
                        envelope("old-plain-1", seq = 1L),
                        envelope("old-missing", seq = 2L, replyCount = 2, threadChannelId = "t-old"),
                        envelope("old-plain-3", seq = 3L),
                    ),
                cursor = PersistedCursor(30L, 1L, 30L, hasLoadedOldest = true, epoch = "e1"),
                segments = listOf(fullSegment),
                hasOlderStored = false,
                hasNewerStored = true,
                reachesOldest = true,
                reachesHead = false,
                insideProvenSegment = true,
            )
        val newerPage =
            ThreadDurableTimelinePage(
                scope = channelScope,
                envelopes =
                    listOf(
                        envelope("new-plain-21", seq = 21L),
                        envelope("new-missing", seq = 22L, replyCount = 1, threadChannelId = "t-new"),
                    ),
                cursor = PersistedCursor(30L, 1L, 30L, hasLoadedOldest = true, epoch = "e1"),
                segments = listOf(fullSegment),
                hasOlderStored = true,
                hasNewerStored = false,
                reachesOldest = false,
                reachesHead = true,
                insideProvenSegment = true,
            )
        val reader =
            Step3DurableReader(
                replyWindowCache = cache,
                threadRepliesSyncStore = syncStore,
                timelineProvider = { anchor ->
                    when (anchor) {
                        is ThreadDurableTimelineAnchor.Before -> if (anchor.beforeSeq == 10L) olderPage else null
                        is ThreadDurableTimelineAnchor.After -> if (anchor.afterSeq == 12L) newerPage else null
                        else -> null
                    }
                },
                segments = listOf(fullSegment),
            )
        val savedRepo = CountingSavedStatusRepository()
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            messages =
                                listOf(
                                    domainMessage("mid-10", seq = 10L),
                                    domainMessage("mid-11", seq = 11L),
                                    domainMessage("mid-12", seq = 12L),
                                ),
                            canLoadMoreBefore = true,
                            canLoadMoreAfter = true,
                        )
                    ),
            ).apply {
                threadReplySummariesProvider = { _, ids ->
                    val raw = ids.map { it.value }
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads =
                                raw.map { id ->
                                    val tid = if (id == "old-missing") "t-old" else "t-new"
                                    val count = if (id == "old-missing") 2 else 1
                                    val previews =
                                        if (count == 2) listOf(reply(1, "old-r1", "r-o1"), reply(2, "old-r2", "r-o2"))
                                        else listOf(reply(1, "new-r1", "r-n1"))
                                    summaryItem(id, tid, count, previews)
                                },
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = raw.toSet(),
                        )
                    )
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                savedStatusRepository = savedRepo,
                durableLastKnownReader = reader,
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isUnifiedMessageStoreEnabled = { true },
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, freshnessNowMillis = { testScheduler.currentTime })

        store.accept(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()
        val savedRequestsAfterOpen = savedRepo.requests.size
        assertTrue(repo.getThreadReplySummariesRequests.isEmpty())

        // Admit a local-send row BEFORE local paging so local-send rows are present during batch planning!
        store.startLocalSendForCurrentOwner(
            dataSource,
            localPendingMessage("local-send-99", "sending...").copy(replyCount = 2),
        )
        advanceUntilIdle()
        assertTrue(repo.getThreadReplySummariesRequests.isEmpty(), "local-send row alone must trigger 0 summary requests")
        // admitLocalSend clears canLoadMoreAfter because sending snaps to tail; re-arm both paging edges
        // here so we exercise BOTH LoadOlder and LoadNewer while local-send-99 remains on screen.
        store.accept(SharedThreadIntent.SetPagingAvailability(canLoadMoreBefore = true, canLoadMoreAfter = true))

        // Local older page: must fetch ONLY ["old-missing"] (excluding local-send-99 & plain rows, 0 enrichSavedStatus!).
        store.accept(SharedThreadIntent.LoadOlder)
        advanceUntilIdle()
        assertEquals(listOf(listOf("old-missing")), repo.getThreadReplySummariesRequests.map { it.second.map(MessageId::value) })
        assertEquals(savedRequestsAfterOpen, savedRepo.requests.size, "local older declarative hydration must not trigger enrichSavedStatus")
        assertEquals(
            listOf("old-r1", "old-r2"),
            store.state.value.replyMetadataByParentId["old-missing"]?.inlineReplies?.replies?.map { it.content },
        )

        // Local newer page: must fetch ONLY ["new-missing"] (excluding local-send-99 & plain rows, 0 enrichSavedStatus!).
        store.accept(SharedThreadIntent.LoadNewer)
        advanceUntilIdle()
        assertEquals(
            listOf(listOf("old-missing"), listOf("new-missing")),
            repo.getThreadReplySummariesRequests.map { it.second.map(MessageId::value) },
        )
        assertEquals(savedRequestsAfterOpen, savedRepo.requests.size, "local newer declarative hydration must not trigger enrichSavedStatus")
        assertEquals(
            listOf("new-r1"),
            store.state.value.replyMetadataByParentId["new-missing"]?.inlineReplies?.replies?.map { it.content },
        )
        store.clear()
        scope.cancel()
    }

    @Test
    fun provenanceSwitchAndTaskSurfaceFencedCleanly() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)

        // 1. Task conversation surface: 0 targeted reply-summary calls.
        val taskRepo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(
                            listOf(domainMessage("task-msg-1", seq = 1L, replyCount = 2, threadChannelId = "t-task"))
                        ).let { snap ->
                            snap.copy(conversation = snap.conversation.copy(channelType = RaftTaskConversationChannelKind))
                        }
                    ),
            )
        val taskDs =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = taskRepo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val taskStore = SharedThreadStore(dataSource = taskDs, scope = scope, freshnessNowMillis = { testScheduler.currentTime })
        taskStore.accept(SharedThreadIntent.Start(basePayload().copy(channelKind = RaftTaskConversationChannelKind)))
        advanceUntilIdle()
        assertTrue(taskRepo.getThreadReplySummariesRequests.isEmpty(), "task surface must never run declarative hydration")
        taskStore.clear()

        // 2. Provenance switch while targeted fetch is in flight drops late response cleanly.
        val sessionStore = InMemoryRaftAuthSessionStore(sampleSession())
        val selectedServerStore = SelectedServerStore(RaftShellStoreScope.create("step3-prov-switch", "server-1"))
        val inFlightStarted = CompletableDeferred<Unit>()
        val inFlightRelease = CompletableDeferred<Unit>()
        val repo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshotOf(listOf(domainMessage("p-prov", seq = 1L, replyCount = 2, threadChannelId = "t-prov")))
                    ),
            ).apply {
                threadReplySummariesProvider = { _, ids ->
                    assertEquals(listOf(MessageId("p-prov")), ids)
                    inFlightStarted.complete(Unit)
                    inFlightRelease.await()
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads = listOf(summaryItem("p-prov", "t-prov", 2, listOf(reply(1, "stale-late-1"), reply(2, "stale-late-2")))),
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = setOf("p-prov"),
                        )
                    )
                }
            }
        val ds =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = sessionStore,
                selectedServerStore = selectedServerStore,
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repo,
                durableLastKnownReader = Step3DurableReader(cache, syncStore),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val store = SharedThreadStore(dataSource = ds, scope = scope, freshnessNowMillis = { testScheduler.currentTime })
        store.accept(SharedThreadIntent.Start(basePayload()))
        inFlightStarted.await()

        selectedServerStore.select("server-2", serverSlug = null)
        sessionStore.saveSession(sampleSession().copy(selectedServerId = "server-2"))
        val switchedContext = assertNotNull(ds.captureReplyCacheProducerContext())
        assertEquals("server-2", switchedContext.provenance.serverId)
        inFlightRelease.complete(Unit)
        advanceUntilIdle()

        assertTrue(
            syncStore.peekPageProjections(envId, page).isEmpty(),
            "late response after provenance switch must NEVER write into SyncCoreThreadRepliesStore",
        )
        assertNull(
            store.state.value.replyMetadataByParentId["p-prov"]?.inlineReplies,
            "late response after provenance switch must NEVER commit onto store state",
        )
        store.clear()
        scope.cancel()
    }
}
