package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.ConcurrentTestLogBuffer
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.contentPayload
import build.raft.app.data.DataResult
import build.raft.app.data.InboxItem
import build.raft.app.data.InMemoryCanonicalMessageV2Store
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.RawMessagePage
import build.raft.app.data.RawMessagePageWitness
import build.raft.app.data.SharedConversationIdentityAuthority
import build.raft.app.data.SharedConversationIdentityHub
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.data.ThreadReplySummariesSnapshot
import build.raft.app.data.canPublishCanonicalConversationIdentity
import build.raft.app.data.publishCanonicalConversationIdentityToHub
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2SnapshotFrame
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.MessageSyncScopeChangeReason
import build.raft.app.network.sync.MessageSyncScopeInvalidationBus
import build.raft.app.network.sync.MessageSyncScopeObserver
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.RaftInMemoryThreadReplyWindowStorage
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncCoreThreadRepliesStore
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadDurableOlderPage
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.UnifiedScopeProjection
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.dispatch
import build.raft.app.thread.resolveThreadRouteIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Hands a693db83 regressions: transparent same-binding token rotation (`auth_refresh_successor_commit`,
 * `identityChanged=false`) across durable first-frame enrichment, entered-page write-through, unified
 * scope observation, secondary hydration, visible read receipts, canonical detail admission, and
 * `bindingGeneration == 0L` fail-closed isolation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedThreadTokenRotationRegressionTest {
    @Test
    fun zeroBindingTokenRotationFailsClosedOnRepositoryFetch() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L)
        val ownerSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-1",
                refreshToken = "refresh-1",
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerSession,
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 0L,
            )
        val canonicalDetail = conversationSummary("channel-1").copy(membershipKnown = true)
        val focusedSnapshot =
            threadSnapshot(
                threadId = "channel-1",
                id = "m-anchor",
                body = "zero-binding body",
                conversation = canonicalDetail,
            ).copy(canonicalConversationDetail = canonicalDetail)
        val repository =
            FakeConversationRepository(
                messageContextResultsById = mapOf(MessageId("m-anchor") to DataResult.Content(focusedSnapshot)),
                threadResult = DataResult.Content(threadSnapshot(threadId = "channel-1", body = "fallback")),
            )
        val contextStarted = CompletableDeferred<Unit>()
        val releaseContext = CompletableDeferred<Unit>()
        repository.messageContextStartedById[MessageId("m-anchor")] = contextStarted
        repository.releaseMessageContextById[MessageId("m-anchor")] = releaseContext
        var canonicalPublished = 0
        val diagnostics = ConcurrentTestLogBuffer()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { "https://prod.example.test" },
                replyCacheIdentityAuthority = { identity },
                payloadStore = payloadStore,
                canonicalConversationIdentityPublisher = { _, _ ->
                    canonicalPublished += 1
                    true
                },
                diagnosticsLogger = diagnostics::add,
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, diagnosticsLogger = diagnostics::add)
        val route = basePayload().copy(focusedMessageId = "m-anchor", focusedMessageRequestNonce = 1)

        try {
            store.dispatch(SharedThreadIntent.Start(route))
            withTimeout(5_000) { contextStarted.await() }
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-2", refreshToken = "refresh-2"),
                    authGeneration = 2L,
                    bindingGeneration = 0L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            releaseContext.complete(Unit)

            withTimeout(5_000) {
                while (!diagnostics.any { it.contains("reason=owner_changed") }) {
                    delay(5)
                }
            }
            assertEquals("loading", store.state.value.payload.status)
            assertTrue(store.state.value.payload.messages.isEmpty())
            assertTrue(repository.getThreadRequests.isEmpty())
            assertEquals(0, canonicalPublished)
            assertTrue(diagnostics.any { it.contains("reason=stale_producer") })
        } finally {
            releaseContext.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun durableFirstFrameEnrichmentSurvivesTransparentTokenRotationAndStillRefreshes() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val ownerSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-127",
                refreshToken = "refresh-127",
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerSession,
                environmentId = TestThreadEnvironmentId,
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 127L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val durableReader =
            object : ThreadDurableLastKnownReader {
                override suspend fun read(
                    partition: DurablePartitionKey,
                    channelId: SyncScopeId,
                ): ThreadDurableLastKnownFrame? =
                    if (channelId == "channel-1") durableFrame(partition, "durable first-frame body") else null
            }
        val prewarmStarted = CompletableDeferred<Unit>()
        val releasePrewarm = CompletableDeferred<Unit>()
        val repository =
            FakeConversationRepository(
                threadResult = DataResult.Content(threadSnapshot(threadId = "channel-1", body = "fresh network body")),
            )
        repository.getThreadStarted = CompletableDeferred()
        repository.releaseGetThread = CompletableDeferred()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L),
                durableLastKnownReader = durableReader,
                prewarmDurableMessageCards = { _, _ ->
                    prewarmStarted.complete(Unit)
                    releasePrewarm.await()
                },
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) { prewarmStarted.await() }

            // Transparent token rotation lands inside startRoute's enrichDurableSliceConcurrently.
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-128", refreshToken = "refresh-128"),
                    authGeneration = 128L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            releasePrewarm.complete(Unit)

            // Wait for refresh() to reach the network and prove the durable first frame actually rendered first.
            withTimeout(5_000) { repository.getThreadStarted!!.await() }
            assertEquals("content", store.state.value.payload.status)
            assertTrue(store.state.value.payload.durableLastKnown)
            assertEquals("durable first-frame body", store.state.value.payload.messages.single().body)

            repository.releaseGetThread!!.complete(Unit)
            withTimeout(5_000) {
                while (store.state.value.payload.messages.singleOrNull()?.body != "fresh network body") {
                    delay(10)
                }
            }
            assertEquals("content", store.state.value.payload.status)
            assertFalse(store.state.value.payload.durableLastKnown)
            assertEquals("fresh network body", store.state.value.payload.messages.single().body)
            assertEquals(1, repository.getThreadRequests.size, "startRoute must proceed to refresh()")
        } finally {
            releasePrewarm.complete(Unit)
            repository.releaseGetThread?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun poisonedConversationDoesNotRenderDurableFrameAfterTransparentTokenRotation() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L)
        val ownerSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-127",
                refreshToken = "refresh-127",
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerSession,
                environmentId = TestThreadEnvironmentId,
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 127L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        var durableReads = 0
        val durableReader =
            object : ThreadDurableLastKnownReader {
                override suspend fun read(
                    partition: DurablePartitionKey,
                    channelId: SyncScopeId,
                ): ThreadDurableLastKnownFrame? {
                    durableReads += 1
                    return if (channelId == "channel-1") durableFrame(partition, "poisoned durable body") else null
                }
            }
        val repository =
            FakeConversationRepository(
                threadResult = DataResult.Content(threadSnapshot(threadId = "channel-1", body = "clean network body")),
            )
        repository.getThreadStarted = CompletableDeferred()
        repository.releaseGetThread = CompletableDeferred()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = payloadStore,
                durableLastKnownReader = durableReader,
            )
        val initialContext = requireNotNull(dataSource.captureReplyCacheProducerContext())
        payloadStore.markConversationStale(
            serverId = "server-1",
            threadId = "channel-1",
            ownerScopeId = initialContext.provenance.threadPayloadOwnerScopeId.orEmpty(),
            cause = "test_poisoned",
        )

        // Transparent token rotation: staleConversationCauseIfCurrent must NOT fail open to null.
        identity =
            identity.copy(
                session = ownerSession.copy(accessToken = "access-128", refreshToken = "refresh-128"),
                authGeneration = 128L,
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        assertEquals(
            "test_poisoned",
            dataSource.staleConversationCauseIfCurrent("channel-1", initialContext.provenance),
            "poisoned flag must remain visible across a transparent token rotation",
        )

        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) { repository.getThreadStarted!!.await() }
            assertEquals("loading", store.state.value.payload.status)
            assertTrue(store.state.value.payload.messages.isEmpty())
            assertEquals(0, durableReads, "poisoned conversation must not read or display durable SQLite stand-in")

            repository.releaseGetThread!!.complete(Unit)
            withTimeout(5_000) {
                while (store.state.value.payload.status != "content") {
                    delay(10)
                }
            }
            assertEquals("clean network body", store.state.value.payload.messages.single().body)
        } finally {
            repository.releaseGetThread?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun declarativeReplyHydratorSurvivesTransparentTokenRotationForLocalAndNetworkPaths() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val ownerSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-1",
                refreshToken = "refresh-1",
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerSession,
                environmentId = TestThreadEnvironmentId,
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val page =
            ThreadRepliesPageIdentity(
                serverId = "server-1",
                principalId = "u-a",
                parentScopeKind = "channel",
                parentScopeId = "channel-1",
            )
        // Seed disk window for p-disk (Step A local disk path); leave p-net absent (Step B targeted network path).
        val writerCache = RaftThreadReplyWindowCache(storage, this)
        writerCache.record(
            listOf(
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(page, parentMessageId = "p-disk", threadChannelId = "t-disk"),
                    model =
                        initialThreadRepliesReadModel(
                            replies =
                                listOf(
                                    ReplyPreview(
                                        messageId = "r-disk-1",
                                        seq = 1L,
                                        content = "disk reply",
                                        senderId = "u-peer",
                                        senderType = "user",
                                        senderName = "Peer",
                                        createdAt = "2026-12-25T10:00:00Z",
                                    )
                                ),
                            replyCount = 1,
                            limit = InlineThreadReplyPreviewLimit,
                        ),
                    revision = 1L,
                    fromLocalCache = false,
                )
            )
        )
        advanceUntilIdle()

        val replyCache = RaftThreadReplyWindowCache(storage, scope)
        assertTrue(replyCache.peekLoaded(page).isEmpty(), "cold cache must start without p-disk in memory")
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = replyCache)
        val durableReader =
            object : ThreadDurableLastKnownReader {
                override val replyWindowCache: RaftThreadReplyWindowCache = replyCache
                override val threadRepliesSyncStore: SyncCoreThreadRepliesStore = syncStore
                override suspend fun read(
                    partition: DurablePartitionKey,
                    channelId: SyncScopeId,
                ): ThreadDurableLastKnownFrame? = null
            }
        val netReply =
            ReplyPreview(
                messageId = "r-net-1",
                seq = 2L,
                content = "network reply",
                senderId = "u-peer",
                senderType = "user",
                senderName = "Peer",
                createdAt = "2026-12-25T10:01:00Z",
            )
        val summariesStarted = CompletableDeferred<Unit>()
        val releaseSummaries = CompletableDeferred<Unit>()
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = "channel-1",
                            messages =
                                listOf(
                                    message(threadId = "channel-1", id = "p-disk", seq = 10L, body = "disk parent")
                                        .copy(replyCount = 1, threadChannelId = ChannelId("t-disk")),
                                    message(threadId = "channel-1", id = "p-net", seq = 11L, body = "net parent")
                                        .copy(replyCount = 1, threadChannelId = ChannelId("t-net")),
                                ),
                        )
                    ),
            ).apply {
                getThreadStarted = CompletableDeferred()
                releaseGetThread = CompletableDeferred()
                threadReplySummariesProvider = { _, parentIds ->
                    summariesStarted.complete(Unit)
                    releaseSummaries.await()
                    DataResult.Content(
                        ThreadReplySummariesSnapshot(
                            threads =
                                parentIds.map { parentId ->
                                    InboxItem(
                                        key = "thread:${parentId.value}",
                                        kind = InboxItemKind.Thread,
                                        channelId = ChannelId("t-${parentId.value}"),
                                        channelName = "reply-thread",
                                        threadChannelId = ChannelId(if (parentId.value == "p-net") "t-net" else "t-disk"),
                                        parentChannelId = ChannelId("channel-1"),
                                        parentMessageId = parentId,
                                        replyCount = 1,
                                        latestReplies = listOf(netReply),
                                    )
                                },
                            channelSummariesAuthoritative = true,
                            channelSummaryParentIds = parentIds.mapTo(mutableSetOf()) { it.value },
                        )
                    )
                }
            }
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L),
                durableLastKnownReader = durableReader,
                isThreadRepliesSyncCoreEnabled = { true },
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                freshnessNowMillis = { testScheduler.currentTime },
            )

        try {
            // Hydrator binds to authGeneration=1L at Start.
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) { repository.getThreadStarted!!.await() }

            // Transparent token rotation #1 before initial network snapshot arrives and triggers hydrator Step A + B.
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-2", refreshToken = "refresh-2"),
                    authGeneration = 2L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            repository.releaseGetThread!!.complete(Unit)

            // Wait for Step A (cold disk) to populate p-disk and Step B (targeted network) to suspend on p-net.
            withTimeout(5_000) { summariesStarted.await() }
            withTimeout(5_000) {
                while (store.state.value.replyMetadataByParentId["p-disk"]?.inlineReplies?.replies?.firstOrNull()?.content != "disk reply") {
                    delay(10)
                }
            }
            assertEquals(
                listOf(listOf(MessageId("p-net"))),
                repository.getThreadReplySummariesRequests.map { it.second },
                "Step A must satisfy p-disk from cold disk so Step B only requests p-net",
            )

            // Transparent token rotation #2 + store state change while Step B is STILL in flight:
            // hydrator and SyncCore observer must preserve the active binding instead of cancelling Step B.
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-3", refreshToken = "refresh-3"),
                    authGeneration = 3L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            store.dispatch(SharedThreadIntent.FocusMessage("p-net"))
            advanceUntilIdle()
            assertEquals(
                1,
                repository.getThreadReplySummariesRequests.size,
                "mid-flight transparent rotation + onStateChanged must not cancel and re-issue Step B",
            )
            releaseSummaries.complete(Unit)

            withTimeout(5_000) {
                while (
                    store.state.value.replyMetadataByParentId["p-disk"]?.inlineReplies?.replies?.firstOrNull()?.content != "disk reply" ||
                    store.state.value.replyMetadataByParentId["p-net"]?.inlineReplies?.replies?.firstOrNull()?.content != "network reply"
                ) {
                    delay(10)
                }
            }
            val metadata = store.state.value.replyMetadataByParentId
            assertEquals("disk reply", metadata["p-disk"]?.inlineReplies?.replies?.single()?.content)
            assertEquals("network reply", metadata["p-net"]?.inlineReplies?.replies?.single()?.content)
            val syncCoreProjections = syncStore.peekPageProjections(TestThreadEnvironmentId, page)
            assertEquals("disk reply", syncCoreProjections["p-disk"]?.model?.replies?.single()?.content)
            assertEquals("network reply", syncCoreProjections["p-net"]?.model?.replies?.single()?.content)
            assertEquals(
                1,
                repository.getThreadReplySummariesRequests.size,
                "in-flight Step B response must commit cleanly under authGeneration=3L with zero refetches",
            )
        } finally {
            repository.releaseGetThread?.complete(Unit)
            releaseSummaries.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun durableOlderPagingSurvivesTransparentTokenRotation() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val ownerSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-1",
                refreshToken = "refresh-1",
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerSession,
                environmentId = TestThreadEnvironmentId,
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val olderStarted = CompletableDeferred<Unit>()
        val releaseOlder = CompletableDeferred<Unit>()
        val durableReader =
            object : ThreadDurableLastKnownReader {
                override suspend fun read(
                    partition: DurablePartitionKey,
                    channelId: SyncScopeId,
                ): ThreadDurableLastKnownFrame? =
                    if (channelId == "channel-1") durableFrameWithRange(partition, 1..60, hasLoadedOldest = true) else null

                override suspend fun readBefore(
                    partition: DurablePartitionKey,
                    channelId: SyncScopeId,
                    beforeSeq: Long,
                    limit: Int,
                ): ThreadDurableOlderPage? {
                    if (channelId != "channel-1") return null
                    olderStarted.complete(Unit)
                    releaseOlder.await()
                    return super.readBefore(partition, channelId, beforeSeq, limit)
                }
            }
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L),
                durableLastKnownReader = durableReader,
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) {
                while (!store.state.value.payload.durableLastKnown || store.state.value.payload.messages.size != 30) {
                    delay(10)
                }
            }
            assertTrue(store.state.value.payload.canLoadMoreBefore)

            store.dispatch(SharedThreadIntent.LoadOlder)
            withTimeout(5_000) { olderStarted.await() }

            // Transparent token rotation while durable older page read is suspended.
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-2", refreshToken = "refresh-2"),
                    authGeneration = 2L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            releaseOlder.complete(Unit)

            withTimeout(5_000) {
                while (store.state.value.payload.messages.size != 60) {
                    delay(10)
                }
            }
            assertEquals("body-1", store.state.value.payload.messages.first().body)
            assertEquals("body-60", store.state.value.payload.messages.last().body)
            assertEquals("idle", store.state.value.payload.olderMessagesStatus)
        } finally {
            releaseOlder.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun stalePreRotationAgentLoungeDetailDoesNotOverwriteNewerLoungeRow() {
        val hub = SharedConversationIdentityHub()
        val serverId = "server-lounge-rotation-test"
        val channelId = "lounge-channel-1"
        val freshProvenance =
            ReplyCacheProvenance(
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = serverId,
                generation = 2L,
                authGeneration = 128L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val staleProvenance = freshProvenance.copy(generation = 1L, authGeneration = 127L)
        val freshDetail =
            conversationSummary(channelId).copy(
                name = "lounge-fresh",
                channelType = "channel",
                loungeAgentId = "agent-lounge-1",
                joined = true,
                membershipKnown = true,
            )
        val staleDetail = freshDetail.copy(name = "lounge-stale", joined = false)

        try {
            assertTrue(publishCanonicalConversationIdentityToHub(hub, freshProvenance, freshDetail))
            assertEquals("lounge-fresh", hub.resolveProjection(ServerId(serverId), channelId)?.title)
            assertEquals("lounge-fresh", RaftAgentLounges.lounge(serverId, channelId)?.channelName)
            assertEquals(true, RaftAgentLounges.lounge(serverId, channelId)?.joined)

            assertFalse(
                publishCanonicalConversationIdentityToHub(hub, staleProvenance, staleDetail),
                "slower pre-rotation detail must be rejected by hub ordering",
            )
            assertEquals("lounge-fresh", hub.resolveProjection(ServerId(serverId), channelId)?.title)
            assertEquals(
                "lounge-fresh",
                RaftAgentLounges.lounge(serverId, channelId)?.channelName,
                "rejected pre-rotation detail must not overwrite RaftAgentLounges",
            )
            assertEquals(true, RaftAgentLounges.lounge(serverId, channelId)?.joined)
        } finally {
            RaftAgentLounges.clear()
        }
    }

    @Test
    fun durableEnteredPageAndUnifiedScopeObserverSurviveTransparentTokenRotation() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val ownerSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-1",
                refreshToken = "refresh-1",
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerSession,
                environmentId = TestThreadEnvironmentId,
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val partition =
            DurablePartitionKey(
                serverId = "server-1",
                principalId = "u-a",
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
                environmentId = TestThreadEnvironmentId,
            )
        val v2Store = InMemoryCanonicalMessageV2Store()
        val scopeKey = SyncScopeKey(partition = partition, scopeId = "channel-1", scopeKind = "channel")
        v2Store.applySnapshot(
            CanonicalMessageV2SnapshotFrame(
                scope = scopeKey,
                envelopes = durableFrame(partition, "stored body").envelopes,
                cursor = PersistedCursor(5, 5, 5, hasLoadedOldest = true, epoch = "e1"),
            )
        )
        val invalidationBus = MessageSyncScopeInvalidationBus()
        val scopeObserver = MessageSyncScopeObserver(store = v2Store, invalidationBus = invalidationBus)
        val durableReader =
            object : ThreadDurableLastKnownReader {
                override val scopeObserver: MessageSyncScopeObserver = scopeObserver
                override suspend fun read(
                    partition: DurablePartitionKey,
                    channelId: SyncScopeId,
                ): ThreadDurableLastKnownFrame? = null
            }
        val enteredLoader = SharedThreadStoreEnteredScopeTest.FakeLoader()
        val rawPage =
            RawMessagePage(
                messages = Json.parseToJsonElement("""[{"id":"m1","seq":10,"content":"entered body"}]""") as JsonArray,
                requestedLimit = 30,
            )
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(threadId = "channel-1", body = "entered body").copy(
                            rawMessagePage = RawMessagePageWitness(rawPage),
                        )
                    ),
            )
        repository.getThreadStarted = CompletableDeferred()
        repository.releaseGetThread = CompletableDeferred()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                durableDbDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L),
                durableLastKnownReader = durableReader,
                enteredScopeSnapshotLoader = enteredLoader,
                isUnifiedMessageStoreEnabled = { true },
            )
        val initialContext = requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        try {
            // 1. Entered-page durable write-through survives a mid-fetch token rotation.
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) { repository.getThreadStarted!!.await() }
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-2", refreshToken = "refresh-2"),
                    authGeneration = 2L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            repository.releaseGetThread!!.complete(Unit)

            withTimeout(5_000) {
                while (enteredLoader.stillCurrentAtCall.isEmpty()) {
                    delay(10)
                }
            }
            assertEquals(listOf(true), enteredLoader.stillCurrentAtCall)

            // 2. Unified scope observer stays alive across a subsequent token rotation and dies on re-login binding change.
            val route = basePayload()
            val projectionsFlow =
                assertNotNull(
                    dataSource.observeUnifiedScopeProjectionIfCurrent(
                        routePayload = route,
                        routeIdentity = route.resolveThreadRouteIdentity(),
                        context = initialContext,
                    )
                )
            val received = Channel<UnifiedScopeProjection>(Channel.UNLIMITED)
            val observerFinished = CompletableDeferred<Unit>()
            val collectJob =
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        projectionsFlow.collect { projection -> received.trySend(projection) }
                    } finally {
                        observerFinished.complete(Unit)
                    }
                }
            repeat(3) { yield() }

            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-3", refreshToken = "refresh-3"),
                    authGeneration = 3L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())

            invalidationBus.emit(
                partition = partition,
                scopeKind = "channel",
                scopeId = "channel-1",
                reason = MessageSyncScopeChangeReason.CanonicalWrite,
                touchedMessageIds = setOf("v2-1"),
            )
            val afterRotation = withTimeout(5_000) { received.receive() }
            assertEquals("channel-1", afterRotation.scope.scopeId)
            assertEquals(MessageSyncScopeChangeReason.CanonicalWrite, afterRotation.lastChangeReason)
            assertFalse(observerFinished.isCompleted, "observer must stay alive across transparent token rotation")

            // Binding change (logout + re-login) must terminate the observer on the next invalidation.
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-relogin", refreshToken = "refresh-relogin"),
                    authGeneration = 4L,
                    bindingGeneration = 2L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            invalidationBus.emit(
                partition = partition,
                scopeKind = "channel",
                scopeId = "channel-1",
                reason = MessageSyncScopeChangeReason.CanonicalWrite,
                touchedMessageIds = setOf("v2-1"),
            )
            withTimeout(5_000) { observerFinished.await() }
            assertNull(received.tryReceive().getOrNull())
            collectJob.cancel()
        } finally {
            repository.releaseGetThread?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun secondaryHydrationCacheInvalidationAndVisibleReadSurviveTransparentTokenRotation() = runTest {
        val ownerSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-1",
                refreshToken = "refresh-1",
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerSession,
                environmentId = TestThreadEnvironmentId,
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val repository = FakeConversationRepository()
        val api = FakeThreadApi()
        val payloadStore = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = payloadStore,
            )
        val initialContext = requireNotNull(dataSource.captureReplyCacheProducerContext())
        val payload = contentPayload("cached body")
        assertTrue(
            dataSource.cachePayload(
                payload = payload,
                serverId = "server-1",
                ownerScopeId = initialContext.provenance.threadPayloadOwnerScopeId.orEmpty(),
                expectedProvenance = initialContext.provenance,
            )
        )

        // Transparent token rotation: authGeneration 1 -> 2, same bindingGeneration = 1L.
        identity =
            identity.copy(
                session = ownerSession.copy(accessToken = "access-2", refreshToken = "refresh-2"),
                authGeneration = 2L,
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())

        assertIs<DataResult.Content<*>>(dataSource.fetchFollowedThreadPayloadForContext(payload, initialContext))
        assertIs<DataResult.Content<*>>(dataSource.enrichSavedStatus(payload, initialContext))
        assertNotNull(dataSource.applyReplyCountFacts("channel-1", initialContext.provenance, payload))
        assertIs<DataResult.Content<*>>(
            dataSource.markVisibleChannelRead("channel-1", latestSeq = 10L, expectedProvenance = initialContext.provenance)
        )
        assertTrue(dataSource.invalidateCachedPayload(payload, initialContext.provenance))

        // Binding change (logout + re-login): every gate must fail closed.
        identity =
            identity.copy(
                session = ownerSession.copy(accessToken = "access-relogin", refreshToken = "refresh-relogin"),
                authGeneration = 3L,
                bindingGeneration = 2L,
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())

        val staleFollowed = assertIs<DataResult.Error>(dataSource.fetchFollowedThreadPayloadForContext(payload, initialContext))
        assertEquals(ReplyCacheProvenanceStaleCode, staleFollowed.error.code)
        val staleSaved = assertIs<DataResult.Error>(dataSource.enrichSavedStatus(payload, initialContext))
        assertEquals(ReplyCacheProvenanceStaleCode, staleSaved.error.code)
        assertNull(dataSource.applyReplyCountFacts("channel-1", initialContext.provenance, payload))
        val staleRead =
            assertIs<DataResult.Error>(
                dataSource.markVisibleChannelRead("channel-1", latestSeq = 10L, expectedProvenance = initialContext.provenance)
            )
        assertEquals(ReplyCacheProvenanceStaleCode, staleRead.error.code)
        assertFalse(dataSource.invalidateCachedPayload(payload, initialContext.provenance))
    }

    @Test
    fun canPublishCanonicalConversationIdentityAllowsSameBindingRotationAndFailsClosedOtherwise() {
        val baseSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                selectedServerId = "server-1",
            )
        val requestProvenance =
            ReplyCacheProvenance(
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                generation = 10L,
                authGeneration = 127L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val baseCurrent =
            ThreadReplyCacheIdentitySnapshot(
                session = baseSession,
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 127L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )

        assertTrue(canPublishCanonicalConversationIdentity(baseCurrent, requestProvenance))
        assertTrue(canPublishCanonicalConversationIdentity(baseCurrent.copy(authGeneration = 128L), requestProvenance))

        // Fail-closed boundaries:
        assertFalse(canPublishCanonicalConversationIdentity(baseCurrent.copy(authGeneration = 126L), requestProvenance))
        assertFalse(canPublishCanonicalConversationIdentity(baseCurrent.copy(bindingGeneration = 2L), requestProvenance))
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(authGeneration = 128L, bindingGeneration = 2L),
                requestProvenance,
            )
        )
        assertFalse(canPublishCanonicalConversationIdentity(baseCurrent.copy(principalId = "u-b"), requestProvenance))
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(serverId = "server-2", selectionGeneration = 2L),
                requestProvenance,
            )
        )
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(environmentId = "https://staging.example.test"),
                requestProvenance,
            )
        )
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(authGeneration = 128L, bindingGeneration = 0L),
                requestProvenance.copy(bindingGeneration = 0L),
            )
        )
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(authGeneration = 0L),
                requestProvenance.copy(authGeneration = 0L),
            )
        )
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(environmentId = ""),
                requestProvenance.copy(environmentId = ""),
            )
        )
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(principalId = ""),
                requestProvenance.copy(principalId = ""),
            )
        )
        assertFalse(
            canPublishCanonicalConversationIdentity(
                baseCurrent.copy(serverId = ""),
                requestProvenance.copy(serverId = ""),
            )
        )
    }

    private fun durableFrame(partition: DurablePartitionKey, body: String): ThreadDurableLastKnownFrame =
        ThreadDurableLastKnownFrame(
            scope = SyncScopeKey(partition, "channel-1", "channel"),
            envelopes =
                listOf(
                    CanonicalMessageEnvelopeV2(
                        fact =
                            CanonicalMessageNodeV2(
                                id = "v2-1",
                                seq = 5,
                                senderType = "user",
                                senderId = "u-a",
                                content = body,
                                messageType = "chat",
                                createdAt = "2026-05-19T16:00:00Z",
                                senderName = "Owner A",
                                replyCount = 0,
                            ),
                        context =
                            CanonicalConversationContextV2.TopLevel(
                                TopLevelScopeRefV2.Channel("server-1", "channel-1")
                            ),
                    )
                ),
            cursor = PersistedCursor(5, 5, 5, hasLoadedOldest = true, epoch = "epoch-v2"),
        )

    private fun durableFrameWithRange(
        partition: DurablePartitionKey,
        seqs: IntRange,
        hasLoadedOldest: Boolean,
    ): ThreadDurableLastKnownFrame =
        ThreadDurableLastKnownFrame(
            scope = SyncScopeKey(partition, "channel-1", "channel"),
            envelopes =
                seqs.map { seq ->
                    CanonicalMessageEnvelopeV2(
                        fact =
                            CanonicalMessageNodeV2(
                                id = "m-$seq",
                                seq = seq.toLong(),
                                senderType = "user",
                                senderId = "u-a",
                                content = "body-$seq",
                                messageType = "chat",
                                createdAt = "2026-05-19T16:00:00Z",
                                senderName = "Owner A",
                                replyCount = 0,
                            ),
                        context =
                            CanonicalConversationContextV2.TopLevel(
                                TopLevelScopeRefV2.Channel("server-1", "channel-1")
                            ),
                    )
                },
            cursor =
                PersistedCursor(
                    oldestLoadedSeq = seqs.first.toLong(),
                    newestLoadedSeq = seqs.last.toLong(),
                    latestSeq = seqs.last.toLong(),
                    hasLoadedOldest = hasLoadedOldest,
                    epoch = "epoch-v2",
                ),
        )
}
