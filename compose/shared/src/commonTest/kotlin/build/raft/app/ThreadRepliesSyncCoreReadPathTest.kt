package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFakes.FakeMemberRepository
import build.raft.app.SharedThreadStoreTestFixtures.localPendingMessage
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY
import build.raft.app.data.MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.RaftInMemoryThreadReplyWindowStorage
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ReplyScopeRefV2
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncCoreThreadRepliesStore
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesAuthoritativeSnapshot
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope
import build.raft.app.network.sync.ThreadRepliesSyncWindowProducer
import build.raft.app.network.sync.ThreadReplyProjectionAuthority
import build.raft.app.network.sync.ThreadReplyScopeProjection
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadPendingLocalDeletes
import build.raft.app.thread.ThreadReadStateProjection
import build.raft.app.thread.ThreadReplyMetadata
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.threadInlineReplyPresentation
import build.raft.app.thread.threadInlineReplySenderIds
import build.raft.app.thread.threadMessageMenuCapabilities
import build.raft.app.thread.threadMessageMenuShowsReplyInThread
import build.raft.app.thread.threadReplyMetadataFor
import build.raft.app.thread.threadRowInlineReplyParticipantsById
import build.raft.app.thread.toThreadReplyMetadata
import build.raft.app.thread.toThreadReplyMetadataMap
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.app.thread.withPendingLocalDeletes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * `#raft-architecture:#87` Step 2: normalized render-time join from session-scoped
 * [SyncCoreThreadRepliesStore] behind default-off `mobile_thread_replies_sync_core_v0`.
 */
@OptIn(RaftCoreInternalApi::class)
class ThreadRepliesSyncCoreReadPathTest {
    private val server = ServerId("server-1")
    private val envId = TestThreadEnvironmentId
    private val partition =
        DurablePartitionKey(
            environmentId = envId,
            serverId = "server-1",
            principalId = "u1",
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
        )
    private val page =
        ThreadRepliesPageIdentity(
            serverId = "server-1",
            principalId = "u1",
            parentScopeKind = "channel",
            parentScopeId = "channel-1",
        )

    private class FakeFlagsApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = response
    }

    private class DurableSyncCoreTestReader(
        override val replyWindowCache: RaftThreadReplyWindowCache,
        override val threadRepliesSyncStore: SyncCoreThreadRepliesStore,
        private val frame: ThreadDurableLastKnownFrame? = null,
    ) : ThreadDurableLastKnownReader {
        override suspend fun read(partition: DurablePartitionKey, channelId: SyncScopeId): ThreadDurableLastKnownFrame? =
            frame
    }

    private fun ok(body: String) = HomeNetworkResponse(code = 200, bodyText = body)

    private fun reply(
        seq: Long,
        content: String = "reply-$seq",
        senderId: String = "u-reply-$seq",
        senderName: String = "Replier $seq",
        senderAvatarUrl: String? = "https://cdn.example/$senderId.png",
        createdAt: String = "2026-12-16T10:00:0${seq.coerceAtMost(9)}Z",
        updatedAt: String? = null,
    ): ReplyPreview =
        ReplyPreview(
            messageId = "r-$seq",
            seq = seq,
            content = content,
            senderId = senderId,
            senderType = "human",
            senderName = senderName,
            senderAvatarUrl = senderAvatarUrl,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )

    private fun parentItem(
        id: String,
        seq: Long = 10L,
        replyCount: Int = 1,
        threadChannelId: String? = "thread-$id",
        inlineReplies: build.raft.app.network.sync.ThreadRepliesReadModel? = null,
        unreadReplyCount: Int = 0,
    ): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "u-parent",
            authorName = "Parent",
            seq = seq,
            timestampLabel = "2026-12-16T09:00:00Z",
            body = "body-$id",
            threadChannelId = threadChannelId,
            replyCount = replyCount,
            unreadReplyCount = unreadReplyCount,
            inlineReplies = inlineReplies,
        )

    private fun threadUpdated(
        parentMessageId: String,
        threadChannelId: String,
        latestReply: ReplyPreview?,
        replyCount: Int,
        includeEnvelope: Boolean = true,
    ): ThreadUpdated =
        ThreadUpdated(
            parentMessageId = MessageId(parentMessageId),
            threadChannelId = ChannelId(threadChannelId),
            replyCount = replyCount,
            lastReplyAt = latestReply?.createdAt,
            participantIds = latestReply?.let { listOf(MemberId(it.senderId)) }.orEmpty(),
            latestReply = latestReply,
            syncCoreReplyWindow =
                if (includeEnvelope) {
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
                    )
                } else {
                    null
                },
        )

    @Test
    fun featureFlagIsRegisteredDefaultsOffAndDecoupledFromMergeFlag() = runTest {
        assertEquals("mobile_thread_replies_sync_core_v0", MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)

        val missing =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY","enabled":false,"reason":"missing_flag"}]}""",
                    ),
                ),
            )
        assertFalse(missing.isThreadRepliesSyncCoreEnabled(server), "unresolved must default OFF")
        assertFalse(missing.isThreadRepliesSyncCoreEnabled(null), "null server must default OFF")
        missing.prefetch(server)
        assertFalse(missing.isThreadRepliesSyncCoreEnabled(server), "missing_flag must stay OFF")

        val mergeOnly =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_THREAD_MERGE_SYNC_CORE_V0_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                    ),
                ),
            )
        mergeOnly.prefetch(server)
        assertTrue(mergeOnly.isThreadMergeSyncCoreEnabled(server))
        assertFalse(mergeOnly.isThreadRepliesSyncCoreEnabled(server))

        val repliesOnly =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                    ),
                ),
            )
        repliesOnly.prefetch(server)
        assertTrue(repliesOnly.isThreadRepliesSyncCoreEnabled(server))
        assertFalse(repliesOnly.isThreadMergeSyncCoreEnabled(server))

        val killed =
            SharedServerFeatureFlags(
                FakeFlagsApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_THREAD_REPLIES_SYNC_CORE_V0_FEATURE_FLAG_KEY","enabled":false,"reason":"kill_switch"}]}""",
                    ),
                ),
            )
        killed.prefetch(server)
        assertFalse(killed.isThreadRepliesSyncCoreEnabled(server))
    }

    @Test
    fun flagOffPreservesLegacyEmbeddedTimelineAndIgnoresSyncCoreStore() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, backgroundScope)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val embeddedModel = initialThreadRepliesReadModel(listOf(reply(1, "embedded-legacy")), 1, InlineThreadReplyPreviewLimit)
        syncStore.ingestAuthoritativeSummaries(
            envId,
            page,
            listOf(
                ThreadRepliesAuthoritativeSnapshot(
                    identity = ThreadRepliesScopeIdentity(page, "parent-1", "thread-parent-1"),
                    replies = listOf(reply(1, "sync-core-override"), reply(2, "sync-core-2")),
                    replyCount = 2,
                ),
            ),
        )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                durableLastKnownReader = DurableSyncCoreTestReader(cache, syncStore),
                isThreadRepliesSyncCoreEnabled = { false },
            )
        assertNotNull(dataSource.captureReplyCacheProducerContext())
        val initialPayload =
            basePayload().copy(
                status = "content",
                messages = listOf(parentItem("parent-1", replyCount = 1, inlineReplies = embeddedModel)),
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, initialPayload = initialPayload)

        val stateBefore = store.state.value
        assertEquals(embeddedModel, stateBefore.timelineSlice.messages.single().inlineReplies)
        assertNull(stateBefore.replyMetadataByParentId["parent-1"]?.inlineReplies)
        assertEquals(1, stateBefore.replyMetadataByParentId["parent-1"]?.replyCount)

        syncStore.ingestLiveThreadUpdated(
            envId,
            page,
            threadUpdated("parent-1", "thread-parent-1", reply(3, "ignored-when-off"), replyCount = 3),
        )
        advanceUntilIdle()
        assertSame(stateBefore, store.state.value)
        scope.cancel()
    }

    @Test
    fun coldStartFrameZeroIsZeroRttFromInMemorySyncCoreAndWarmDiskCache() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val warmCache = RaftThreadReplyWindowCache(storage, backgroundScope)
        val syncStoreMemory = SyncCoreThreadRepliesStore(replyWindowCache = warmCache)
        val identityA = ThreadRepliesScopeIdentity(page, "parent-mem", "thread-mem")
        syncStoreMemory.ingestAuthoritativeSummaries(
            envId,
            page,
            listOf(
                ThreadRepliesAuthoritativeSnapshot(
                    identity = identityA,
                    replies = listOf(reply(1, "zero-rtt-memory-1"), reply(2, "zero-rtt-memory-2")),
                    replyCount = 2,
                ),
            ),
        )

        val dataSourceA =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                durableLastKnownReader = DurableSyncCoreTestReader(warmCache, syncStoreMemory),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        assertNotNull(dataSourceA.captureReplyCacheProducerContext())

        val payloadA =
            basePayload().copy(
                status = "content",
                messages = listOf(parentItem("parent-mem", replyCount = 2, threadChannelId = null, inlineReplies = null)),
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val storeA = SharedThreadStore(dataSource = dataSourceA, scope = scope, initialPayload = payloadA)

        val metaA = storeA.state.value.replyMetadataByParentId["parent-mem"]
        assertNotNull(metaA)
        assertEquals("thread-mem", metaA.threadChannelId)
        assertEquals(2, metaA.replyCount)
        assertEquals(listOf("zero-rtt-memory-1", "zero-rtt-memory-2"), metaA.inlineReplies?.replies?.map { it.content })
        assertNull(storeA.state.value.timelineSlice.messages.single().inlineReplies)

        // Case B: brand-new cold SyncCoreThreadRepliesStore backed ONLY by warm RaftThreadReplyWindowCache.peekLoaded.
        val coldCache = RaftThreadReplyWindowCache(storage, backgroundScope)
        val identityB = ThreadRepliesScopeIdentity(page, "parent-disk", "thread-disk")
        coldCache.record(
            listOf(
                ThreadRepliesAcceptedProjection(
                    identity = identityB,
                    model = initialThreadRepliesReadModel(listOf(reply(1, "zero-rtt-disk-warm")), 1, InlineThreadReplyPreviewLimit),
                    revision = 1L,
                    fromLocalCache = false,
                ),
            ),
        )
        val coldSyncStore = SyncCoreThreadRepliesStore(replyWindowCache = coldCache)
        assertTrue(coldSyncStore.observePageProjections(envId, page).value.isEmpty(), "in-memory bucket must start empty")

        val dataSourceB =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                durableLastKnownReader = DurableSyncCoreTestReader(coldCache, coldSyncStore),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        assertNotNull(dataSourceB.captureReplyCacheProducerContext())
        val payloadB =
            basePayload().copy(
                status = "content",
                messages = listOf(parentItem("parent-disk", replyCount = 1, threadChannelId = null, inlineReplies = null)),
            )
        val storeB = SharedThreadStore(dataSource = dataSourceB, scope = scope, initialPayload = payloadB)

        val metaB = storeB.state.value.replyMetadataByParentId["parent-disk"]
        assertNotNull(metaB)
        assertEquals("thread-disk", metaB.threadChannelId)
        assertEquals(listOf("zero-rtt-disk-warm"), metaB.inlineReplies?.replies?.map { it.content })
        assertNull(storeB.state.value.timelineSlice.messages.single().inlineReplies)
        scope.cancel()
    }

    @Test
    fun durableLocalReadDecoupledFromEmbeddedInlineRepliesAndSeedsAuthorProfiles() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, backgroundScope)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val replyAuthor = reply(1, "author-seeded-reply", senderId = "u-alice", senderName = "Alice Reply")
        syncStore.ingestAuthoritativeSummaries(
            envId,
            page,
            listOf(
                ThreadRepliesAuthoritativeSnapshot(
                    identity = ThreadRepliesScopeIdentity(page, "parent-durable", "thread-durable"),
                    replies = listOf(replyAuthor),
                    replyCount = 1,
                ),
            ),
        )
        val durableFrame =
            ThreadDurableLastKnownFrame(
                scope = SyncScopeKey(partition = partition, scopeId = "channel-1", scopeKind = "channel"),
                envelopes =
                    listOf(
                        CanonicalMessageEnvelopeV2(
                            fact =
                                CanonicalMessageNodeV2(
                                    id = "parent-durable",
                                    seq = 10L,
                                    senderType = "user",
                                    senderId = "u-owner",
                                    content = "durable body without inlineReplies",
                                    messageType = "chat",
                                    createdAt = "2026-12-16T09:00:00Z",
                                    senderName = "Owner",
                                    replyCount = 1,
                                ),
                            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                            childReplyScope = null,
                        ),
                    ),
                cursor = PersistedCursor(10L, 1L, 10L, hasLoadedOldest = true, epoch = "e1"),
            )
        val networkGate = CompletableDeferred<Unit>()
        val repository = FakeConversationRepository().apply { releaseGetThread = networkGate }
        val membersStore = testServerMembersStore(FakeMemberRepository(), backgroundScope)
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repository,
                serverMembersStore = membersStore,
                durableLastKnownReader = DurableSyncCoreTestReader(cache, syncStore, frame = durableFrame),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.dispatch(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()

        val state = store.state.value
        assertTrue(state.payload.durableLastKnown)
        val durableMsg = state.timelineSlice.messages.single { it.id == "parent-durable" }
        assertNull(durableMsg.inlineReplies, "timelineSlice must strip inlineReplies when flag ON")
        val meta = state.replyMetadataByParentId["parent-durable"]
        assertNotNull(meta)
        assertEquals("thread-durable", meta.threadChannelId)
        assertEquals(1, meta.replyCount)
        assertEquals(listOf("author-seeded-reply"), meta.inlineReplies?.replies?.map { it.content })
        assertEquals(
            "Alice Reply",
            membersStore.memberProfile(server, "u-alice")?.displayName,
            "SyncCore reply author profiles must be seeded into SharedServerMembersStore",
        )

        store.clear()
        networkGate.complete(Unit)
        scope.cancel()
    }

    @Test
    fun liveSyncCoreUpdateKeepsTimelineSliceUntouchedParentsDiskWindowAndClearIsolation() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, backgroundScope)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        syncStore.ingestAuthoritativeSummaries(
            envId,
            page,
            listOf(
                ThreadRepliesAuthoritativeSnapshot(
                    identity = ThreadRepliesScopeIdentity(page, "parent-A", "thread-A"),
                    replies = listOf(reply(1, "A-reply-1"), reply(2, "A-reply-2")),
                    replyCount = 2,
                ),
                ThreadRepliesAuthoritativeSnapshot(
                    identity = ThreadRepliesScopeIdentity(page, "parent-B", "thread-B"),
                    replies = listOf(reply(1, "B-reply-1")),
                    replyCount = 1,
                ),
            ),
        )
        advanceUntilIdle()
        val durableFrame =
            ThreadDurableLastKnownFrame(
                scope = SyncScopeKey(partition = partition, scopeId = "channel-1", scopeKind = "channel"),
                envelopes =
                    listOf(
                        CanonicalMessageEnvelopeV2(
                            fact =
                                CanonicalMessageNodeV2(
                                    id = "parent-A",
                                    seq = 10L,
                                    senderType = "user",
                                    senderId = "u-owner",
                                    content = "body A",
                                    messageType = "chat",
                                    createdAt = "2026-12-16T09:00:00Z",
                                    senderName = "Owner",
                                    replyCount = 2,
                                ),
                            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                            childReplyScope = ReplyScopeRefV2("server-1", "thread-A"),
                        ),
                        CanonicalMessageEnvelopeV2(
                            fact =
                                CanonicalMessageNodeV2(
                                    id = "parent-B",
                                    seq = 11L,
                                    senderType = "user",
                                    senderId = "u-owner",
                                    content = "body B",
                                    messageType = "chat",
                                    createdAt = "2026-12-16T09:01:00Z",
                                    senderName = "Owner",
                                    replyCount = 1,
                                ),
                            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                            childReplyScope = ReplyScopeRefV2("server-1", "thread-B"),
                        ),
                    ),
                cursor = PersistedCursor(11L, 10L, 11L, hasLoadedOldest = true, epoch = "e1"),
            )
        val networkGate = CompletableDeferred<Unit>()
        val repository = FakeConversationRepository().apply { releaseGetThread = networkGate }
        val membersStore = testServerMembersStore(FakeMemberRepository(), backgroundScope)
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                conversationRepository = repository,
                serverMembersStore = membersStore,
                durableLastKnownReader = DurableSyncCoreTestReader(cache, syncStore, frame = durableFrame),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.dispatch(SharedThreadIntent.Start(basePayload()))
        advanceUntilIdle()

        val stateBefore = store.state.value
        val sliceBefore = stateBefore.timelineSlice
        val mapBefore = stateBefore.replyMetadataByParentId
        val metaBBefore = assertNotNull(mapBefore["parent-B"])
        val inlineBBefore = assertNotNull(metaBBefore.inlineReplies)

        // 1. Update an off-screen parent-Z: complete no-op on state and map references.
        syncStore.ingestLiveThreadUpdated(
            envId,
            page,
            threadUpdated("parent-Z", "thread-Z", reply(1, "offscreen-Z"), replyCount = 1),
        )
        advanceUntilIdle()
        assertSame(sliceBefore, store.state.value.timelineSlice)
        assertSame(mapBefore, store.state.value.replyMetadataByParentId)

        // 2. Live ThreadUpdated via ApplyRealtimeEvent on durable frame (message.inlineReplies == null):
        //    must fold [r1, r2, r3] WITHOUT clobbering RaftThreadReplyWindowCache down to [r3],
        //    while keeping timelineSlice & parent-B reference-identical!
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                threadUpdated(
                    "parent-A",
                    "thread-A",
                    reply(3, "A-reply-3", senderId = "u-bob", senderName = "Bob Live"),
                    replyCount = 3,
                ),
            ),
        )
        advanceUntilIdle()

        val stateAfterA = store.state.value
        assertSame(sliceBefore, stateAfterA.timelineSlice, "timelineSlice must stay === when only replies update")
        assertSame(sliceBefore.messages, stateAfterA.timelineSlice.messages)
        assertSame(metaBBefore, stateAfterA.replyMetadataByParentId["parent-B"], "untouched parent-B metadata must stay ===")
        assertSame(inlineBBefore, stateAfterA.replyMetadataByParentId["parent-B"]?.inlineReplies)
        val metaAAfter = assertNotNull(stateAfterA.replyMetadataByParentId["parent-A"])
        assertEquals(3, metaAAfter.replyCount)
        assertEquals(listOf("A-reply-1", "A-reply-2", "A-reply-3"), metaAAfter.inlineReplies?.replies?.map { it.content })
        assertEquals("Bob Live", membersStore.memberProfile(server, "u-bob")?.displayName)
        val persistedDiskWindow =
            RaftThreadReplyWindowCache(storage, backgroundScope).loadParents(page, listOf("parent-A")).getValue("parent-A")
        assertEquals(
            listOf("A-reply-1", "A-reply-2", "A-reply-3"),
            persistedDiskWindow.model.replies.map { it.content },
            "live ThreadUpdated under flag ON must never clobber disk cache to a 1-reply window",
        )

        // 3. Live ThreadReplyUpdated edit on parent-A via ApplyRealtimeEvent (message.inlineReplies == null):
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                ThreadReplyUpdated(
                    parentMessageId = MessageId("parent-A"),
                    parentChannelId = ChannelId("channel-1"),
                    parentChannelType = "channel",
                    threadChannelId = ChannelId("thread-A"),
                    messageId = MessageId("r-3"),
                    seq = 3L,
                    content = "A-reply-3-edited",
                    updatedAt = "2026-12-16T10:05:00Z",
                ),
            ),
        )
        advanceUntilIdle()
        assertSame(sliceBefore, store.state.value.timelineSlice)
        assertSame(metaBBefore, store.state.value.replyMetadataByParentId["parent-B"])
        assertEquals(
            listOf("A-reply-1", "A-reply-2", "A-reply-3-edited"),
            store.state.value.replyMetadataByParentId["parent-A"]?.inlineReplies?.replies?.map { it.content },
        )

        // 4. Live delete-to-zero (ThreadUpdated with replyCount = 0, latestReply = null):
        //    must clear SyncCore projection AND disk cache instead of resurrecting deleted replies!
        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                threadUpdated("parent-A", "thread-A", latestReply = null, replyCount = 0),
            ),
        )
        advanceUntilIdle()
        assertSame(sliceBefore, store.state.value.timelineSlice)
        assertSame(metaBBefore, store.state.value.replyMetadataByParentId["parent-B"])
        val metaACleared = assertNotNull(store.state.value.replyMetadataByParentId["parent-A"])
        assertEquals(0, metaACleared.replyCount)
        assertTrue(metaACleared.inlineReplies?.replies?.isEmpty() == true)
        assertNull(threadInlineReplyPresentation(metaACleared.inlineReplies, metaACleared, hasDraft = false))
        assertTrue(
            RaftThreadReplyWindowCache(storage, backgroundScope).loadParents(page, listOf("parent-A")).isEmpty(),
            "live delete-to-zero must remove the parent window from RaftThreadReplyWindowCache",
        )

        // 5. dropServer (replyWindowCache before syncStore, mirroring AccountLocalData) clears
        //    remaining visible SyncCore previews reactively without touching timelineSlice or
        //    resurrecting legacy payload.messages.inlineReplies.
        cache.dropServer("server-1", "u1")
        syncStore.dropServer("server-1", "u1")
        advanceUntilIdle()
        assertSame(sliceBefore, store.state.value.timelineSlice)
        assertNull(store.state.value.replyMetadataByParentId["parent-B"]?.inlineReplies)

        // 6. store.clear() permanently cancels SyncCore observer (must NOT resurrect during clear's state reset).
        store.clear()
        val clearedState = store.state.value
        syncStore.ingestLiveThreadUpdated(
            envId,
            page,
            threadUpdated("parent-B", "thread-B", reply(2, "after-clear"), replyCount = 2),
        )
        advanceUntilIdle()
        assertSame(clearedState, store.state.value)
        networkGate.complete(Unit)
        scope.cancel()
    }

    @Test
    fun liveThreadUpdatedOnColdHostWithNullEmbeddedRepliesPreservesFullDiskWindow() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, backgroundScope)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        syncStore.ingestAuthoritativeSummaries(
            envId,
            page,
            listOf(
                ThreadRepliesAuthoritativeSnapshot(
                    identity = ThreadRepliesScopeIdentity(page, "parent-cold", "thread-cold"),
                    replies = listOf(reply(1, "cold-1"), reply(2, "cold-2")),
                    replyCount = 2,
                ),
            ),
        )
        advanceUntilIdle()
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { envId },
                durableLastKnownReader = DurableSyncCoreTestReader(cache, syncStore),
                isThreadRepliesSyncCoreEnabled = { true },
            )
        assertNotNull(dataSource.captureReplyCacheProducerContext())
        // Construct store directly with initialPayload where message.inlineReplies == null and
        // per-store legacy threadRepliesSyncHost is completely cold (never hydrated).
        val initialPayload =
            basePayload().copy(
                status = "content",
                messages = listOf(parentItem("parent-cold", replyCount = 2, threadChannelId = "thread-cold", inlineReplies = null)),
            )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, initialPayload = initialPayload)
        assertNull(store.state.value.payload.messages.single().inlineReplies)

        store.accept(
            SharedThreadIntent.ApplyRealtimeEvent(
                threadUpdated("parent-cold", "thread-cold", reply(3, "cold-3"), replyCount = 3),
            ),
        )
        advanceUntilIdle()

        assertEquals(
            listOf("cold-1", "cold-2", "cold-3"),
            store.state.value.replyMetadataByParentId["parent-cold"]?.inlineReplies?.replies?.map { it.content },
        )
        val diskWindow =
            RaftThreadReplyWindowCache(storage, backgroundScope).loadParents(page, listOf("parent-cold")).getValue("parent-cold")
        assertEquals(
            listOf("cold-1", "cold-2", "cold-3"),
            diskWindow.model.replies.map { it.content },
            "cold legacy threadRepliesSyncHost must never clobber [cold-1, cold-2] on disk to [cold-3]",
        )
        scope.cancel()
    }

    @Test
    fun authorityAntiResurrectionAuthoritativeZeroDurableOverrideLocalSendAndSurfaceBoundaries() {
        val localCacheProj =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(page, "parent-zero", "thread-zero"),
                model = initialThreadRepliesReadModel(listOf(reply(1, "stale-deleted")), 2, InlineThreadReplyPreviewLimit),
                authority = ThreadReplyProjectionAuthority.LocalCache,
                authoritativeConfirmedReplyCount = null,
            )
        // Non-authoritative LocalCache MUST NOT resurrect replies when message.replyCount == 0.
        val zeroParent = parentItem("parent-zero", replyCount = 0, threadChannelId = null, inlineReplies = null)
        val zeroMeta = zeroParent.toThreadReplyMetadata(localCacheProj, useSyncCoreReplies = true)
        assertEquals(0, zeroMeta.replyCount)
        assertNull(zeroMeta.inlineReplies)

        // No SyncCore projection + replyCount == 0 MUST NOT leak stale embedded inlineReplies.
        val staleEmbedded = initialThreadRepliesReadModel(listOf(reply(1, "stale")), 1, InlineThreadReplyPreviewLimit)
        val zeroWithStaleEmbedded = parentItem("parent-zero-emb", replyCount = 0, inlineReplies = staleEmbedded)
        assertNull(zeroWithStaleEmbedded.toThreadReplyMetadata(null, useSyncCoreReplies = true).inlineReplies)

        // Authoritative zero overrides stale durable message.replyCount = 2, while fresh canonical message.replyCount = 3 wins.
        val authZeroProj =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(page, "parent-del", "thread-del"),
                model = initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit),
                authority = ThreadReplyProjectionAuthority.Authoritative,
                authoritativeConfirmedReplyCount = 0,
            )
        val staleDurableParent = parentItem("parent-del", replyCount = 2, inlineReplies = null)
        val durableZeroMeta =
            staleDurableParent.toThreadReplyMetadata(authZeroProj, useSyncCoreReplies = true, durableLastKnown = true)
        assertEquals(0, durableZeroMeta.replyCount)
        assertTrue(durableZeroMeta.inlineReplies?.replies?.isEmpty() == true)
        val freshCanonicalParent = parentItem("parent-del", replyCount = 3, inlineReplies = null)
        assertEquals(
            3,
            freshCanonicalParent.toThreadReplyMetadata(authZeroProj, useSyncCoreReplies = true, durableLastKnown = false).replyCount,
        )

        // Authoritative empty (system-only thread) overrides stale embedded message.inlineReplies.
        val authEmptyProj =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(page, "parent-sys", "thread-sys"),
                model = initialThreadRepliesReadModel(emptyList(), 2, InlineThreadReplyPreviewLimit),
                authority = ThreadReplyProjectionAuthority.Authoritative,
                authoritativeConfirmedReplyCount = 2,
            )
        val sysParent = parentItem("parent-sys", replyCount = 2, inlineReplies = staleEmbedded)
        val sysMeta = sysParent.toThreadReplyMetadata(authEmptyProj, useSyncCoreReplies = true)
        assertEquals(2, sysMeta.replyCount)
        assertTrue(sysMeta.inlineReplies?.replies?.isEmpty() == true)
        assertNull(threadInlineReplyPresentation(sysMeta.inlineReplies, sysMeta, hasDraft = false))

        // Local pending send row skips SyncCore projection completely.
        val pendingRow = localPendingMessage("${ThreadTransientLocalSendIdPrefix}local-1", "sending", randomId = "r-local")
        val pendingMeta = pendingRow.toThreadReplyMetadata(authEmptyProj, useSyncCoreReplies = true)
        assertEquals(0, pendingMeta.replyCount)
        assertNull(pendingMeta.inlineReplies)

        // ReplyThread and task surfaces never join child SyncCore projections.
        val replyThreadPayload =
            basePayload().copy(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                parentChannelId = "channel-1",
                parentMessageId = "parent-1",
                messages = listOf(parentItem("child-1", replyCount = 1, inlineReplies = null)),
            )
        val childProj =
            mapOf(
                "child-1" to
                    ThreadReplyScopeProjection(
                        identity = ThreadRepliesScopeIdentity(page, "child-1", "thread-child"),
                        model = initialThreadRepliesReadModel(listOf(reply(1, "forbidden-nested")), 1, InlineThreadReplyPreviewLimit),
                        authority = ThreadReplyProjectionAuthority.Authoritative,
                        authoritativeConfirmedReplyCount = 1,
                    ),
            )
        assertNull(
            replyThreadPayload.toThreadReplyMetadataMap(syncCoreProjections = childProj, useSyncCoreReplies = true)["child-1"]?.inlineReplies,
        )
        val taskPayload =
            basePayload().copy(
                channelKind = RaftTaskConversationChannelKind,
                messages = listOf(parentItem("child-1", replyCount = 1, inlineReplies = null)),
            )
        assertNull(
            taskPayload.toThreadReplyMetadataMap(syncCoreProjections = childProj, useSyncCoreReplies = true)["child-1"]?.inlineReplies,
        )
    }

    @Test
    fun uiReadSitesHiddenForMePlaceholderAndReadStateProjectionHonorNormalizedMetadata() {
        val modelA =
            initialThreadRepliesReadModel(
                replies = listOf(reply(5, "hello from normalized", senderId = "u-replier-a")),
                replyCount = 1,
                limit = InlineThreadReplyPreviewLimit,
            )
        val modelB =
            initialThreadRepliesReadModel(
                replies = listOf(reply(2, "b reply", senderId = "u-replier-b")),
                replyCount = 1,
                limit = InlineThreadReplyPreviewLimit,
            )
        val parentA = parentItem("parent-A", replyCount = 1, threadChannelId = null, inlineReplies = null)
        val parentB = parentItem("parent-B", replyCount = 1, threadChannelId = "thread-B", inlineReplies = null)
        val payload =
            basePayload().copy(
                status = "content",
                messages = listOf(parentA, parentB),
            )
        val slice = payload.toThreadTimelineSlice(stripInlineReplies = true)
        val metaById =
            mapOf(
                "parent-A" to
                    ThreadReplyMetadata(
                        parentMessageId = "parent-A",
                        threadChannelId = "thread-A",
                        replyCount = 1,
                        unreadReplyCount = 0,
                        firstUnreadReplyMessageId = null,
                        isThreadFollowed = false,
                        inlineReplies = modelA,
                    ),
                "parent-B" to
                    ThreadReplyMetadata(
                        parentMessageId = "parent-B",
                        threadChannelId = "thread-B",
                        replyCount = 1,
                        unreadReplyCount = 0,
                        firstUnreadReplyMessageId = null,
                        isThreadFollowed = false,
                        inlineReplies = modelB,
                    ),
            )

        // 1. Menu Reply-in-Thread hides when replyMetadata.inlineReplies already renders the thread.
        val capabilities =
            threadMessageMenuCapabilities(
                message = slice.messages[0],
                replyMetadata = metaById.threadReplyMetadataFor(slice.messages[0]),
                slice = slice,
                writeActionsEnabled = true,
            )
        assertFalse(
            threadMessageMenuShowsReplyInThread(
                capabilities = capabilities,
                message = slice.messages[0],
                replyMetadata = metaById.threadReplyMetadataFor(slice.messages[0]),
                slice = slice,
                hasReplyDraft = false,
            ),
        )

        // 2. threadInlineReplySenderIds reads replyMetadataByParentId when timelineSlice.messages has null inlineReplies.
        assertEquals(
            setOf("u-replier-a", "u-replier-b"),
            threadInlineReplySenderIds(slice.messages, slice.originMessage, metaById),
        )

        // 3. Per-row participants helper isolates parent-B when a brand-new sender joins parent-A.
        val memberA = RaftThreadMemberItem(id = "u-replier-a", displayName = "A")
        val memberB = RaftThreadMemberItem(id = "u-replier-b", displayName = "B")
        val memberNew = RaftThreadMemberItem(id = "u-replier-new", displayName = "New")
        val rowBParticipantsBefore =
            threadRowInlineReplyParticipantsById(modelB, mapOf("u-replier-a" to memberA, "u-replier-b" to memberB))
        val rowBParticipantsAfter =
            threadRowInlineReplyParticipantsById(
                modelB,
                mapOf("u-replier-a" to memberA, "u-replier-b" to memberB, "u-replier-new" to memberNew),
            )
        assertEquals(mapOf("u-replier-b" to memberB), rowBParticipantsBefore)
        assertEquals(rowBParticipantsBefore, rowBParticipantsAfter)
        assertTrue(threadRowInlineReplyParticipantsById(null, mapOf("u-replier-new" to memberNew)).isEmpty())

        // 4. withPendingLocalDeletes preserves hidden-for-me thread-root placeholder on stripped timelineSlice!
        val withHiddenA =
            slice.withPendingLocalDeletes(
                pending = ThreadPendingLocalDeletes(hiddenForMe = setOf("parent-A")),
                replyMetadataByParentId = metaById,
            )
        val hiddenPlaceholder = withHiddenA.messages.firstOrNull { it.id == "parent-A" }
        assertNotNull(hiddenPlaceholder, "stripped thread root must keep hidden-for-me placeholder via replyMetadataByParentId")
        assertTrue(hiddenPlaceholder.hiddenForMe)

        // 5. ThreadReadStateProjection.observe + project clamp unread even when message.threadChannelId == null!
        val readStateProjection = ThreadReadStateProjection()
        val unreadParentA = parentA.copy(unreadReplyCount = 1, threadChannelId = null)
        val unreadPayload = payload.copy(messages = listOf(unreadParentA))
        readStateProjection.observe(
            payload = unreadPayload,
            ownerScopeId = "owner-1",
            scopes = listOf(PerReceiverReadStateScope(ChannelId("thread-A"), maxReadSeq = 5L, readStateVersion = 1L, unreadCount = 0)),
            replyMetadataByParentId = metaById,
        )
        assertEquals(
            0,
            readStateProjection.project(unreadPayload, "owner-1").messages.single().unreadReplyCount,
            "project() must clamp unread via recorded threadChannelIdByParentId even when message.threadChannelId == null",
        )
        // Duplicate content event at seq=5 (already seen via replyMetadataByParentId) must NOT undo the read.
        readStateProjection.contentChanged("thread-A", latestReplySeq = 5L)
        assertEquals(0, readStateProjection.project(unreadPayload, "owner-1").messages.single().unreadReplyCount)
        // Strictly newer reply at seq=6 MUST clear the read clamp.
        readStateProjection.contentChanged("thread-A", latestReplySeq = 6L)
        assertEquals(1, readStateProjection.project(unreadPayload, "owner-1").messages.single().unreadReplyCount)
    }
}
