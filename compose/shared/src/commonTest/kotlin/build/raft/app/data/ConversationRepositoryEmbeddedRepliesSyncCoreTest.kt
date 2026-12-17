package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.SharedThreadStoreTest
import build.raft.app.TestThreadEnvironmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.MultipartFile
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.RaftInMemoryThreadReplyWindowStorage
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SyncCoreThreadRepliesStore
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope
import build.raft.app.network.sync.ThreadRepliesSyncWindowProducer
import build.raft.app.network.sync.ThreadReplyProjectionAuthority
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.foldProcessWideThreadReplyUpdatedIntoReplyCache
import build.raft.app.thread.foldProcessWideThreadUpdatedIntoReplyCaches
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(RaftCoreInternalApi::class)
class ConversationRepositoryEmbeddedRepliesSyncCoreTest {

    @Test
    fun getThreadReplySummariesPropagatesNoPermissionAndEmbeddedFollowedFlag() = runBlocking {
        val deniedNetwork =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    if (path.trim('/') == "channels/channel-1/threads") {
                        HomeNetworkResponse(
                            code = 403,
                            bodyText = null,
                            errorBodyText = """{"error":"You do not have access to this channel","code":"channel_access_lost"}""",
                        )
                    } else {
                        HomeNetworkResponse(code = 200, bodyText = """{"threads":[]}""")
                    }

                override suspend fun uploadAttachments(
                    priority: DataRequestPriority,
                    channelId: ChannelId,
                    files: List<MultipartFile>,
                ): HomeNetworkResponse = HomeNetworkResponse(code = 200, bodyText = """{"attachments":[]}""")
            }
        val deniedRepo =
            RealConversationRepository(
                sessionStore = conversationRepositoryTestSessionStore(),
                networkClient = deniedNetwork,
            )
        val deniedResult =
            deniedRepo.getThreadReplySummaries(
                threadId = ThreadId("channel-1"),
                parentMessageIds = listOf(MessageId("parent-1")),
            )
        assertIs<DataResult.NoPermission>(
            deniedResult,
            "403 on GET /channels/:id/threads must propagate DataResult.NoPermission so declarative hydration stops retrying",
        )

        val embeddedFollowedNetwork =
            FakeConversationNetworkClient(
                responses =
                    mapOf(
                        "GET channels/channel-1" to
                            """{"id":"channel-1","name":"general","type":"channel","description":"main"}""",
                        "GET messages/channel/channel-1" to
                            """
                            {
                              "messages": [
                                {
                                  "id": "parent-followed",
                                  "seq": 10,
                                  "channelId": "channel-1",
                                  "senderType": "user",
                                  "senderId": "user-1",
                                  "senderName": "Artin",
                                  "messageType": "chat",
                                  "content": "parent message",
                                  "createdAt": "2026-12-16T09:00:00.000Z"
                                }
                              ],
                              "threadSummariesByParentMessageId": {
                                "parent-followed": {
                                  "threadChannelId": "thread-followed",
                                  "replyCount": 2,
                                  "followed": true,
                                  "unreadCount": 1,
                                  "latestReplies": [
                                    {
                                      "messageId": "r-1",
                                      "seq": 1,
                                      "preview": "reply 1",
                                      "senderId": "u-2",
                                      "senderType": "user",
                                      "senderName": "Peer",
                                      "createdAt": "2026-12-16T09:05:00.000Z"
                                    }
                                  ]
                                }
                              },
                              "historyLimited": false
                            }
                            """.trimIndent(),
                    ),
            )
        val embeddedRepo =
            RealConversationRepository(
                sessionStore = conversationRepositoryTestSessionStore(),
                networkClient = embeddedFollowedNetwork,
            )
        val snapshot =
            assertIs<DataResult.Content<ThreadSnapshot>>(
                embeddedRepo.getThread(ThreadId("channel-1"), includeFollowedSummaries = false),
            ).data
        val parent = snapshot.messages.single { it.id == MessageId("parent-followed") }
        assertTrue(parent.isThreadFollowed, "embedded ThreadSummary followed=true must populate isThreadFollowed")
        assertEquals(1, parent.unreadReplyCount)
        assertEquals(2, parent.replyCount)
    }

    @Test
    fun followedFallbackVsAuthoritativeEmptySummariesAreDistinct() = runBlocking {
        val fallbackNetwork =
            FakeConversationNetworkClient(
                responses =
                    mapOf(
                        "GET channels/threads/followed" to
                            """
                            {
                              "threads": [
                                {
                                  "threadChannelId": "thread-1",
                                  "parentChannelId": "channel-1",
                                  "parentMessageId": "parent-1",
                                  "replyCount": 4,
                                  "unreadCount": 1,
                                  "lastActivityAt": "2026-12-16T09:50:00.000Z"
                                }
                              ]
                            }
                            """.trimIndent(),
                    ),
                failures = mapOf("GET channels/channel-1/threads" to "500 internal error"),
            )
        val fallbackRepo =
            RealConversationRepository(
                sessionStore = conversationRepositoryTestSessionStore(),
                networkClient = fallbackNetwork,
            )

        val fallbackSnapshot =
            assertIs<DataResult.Content<ThreadReplySummariesSnapshot>>(
                fallbackRepo.getThreadReplySummaries(
                    threadId = ThreadId("channel-1"),
                    parentMessageIds = listOf(MessageId("parent-1")),
                ),
            ).data

        assertEquals(1, fallbackSnapshot.threads.size, "followed fallback row keeps follow/unread metadata")
        assertFalse(fallbackSnapshot.channelSummariesAuthoritative)
        assertEquals(emptySet(), fallbackSnapshot.channelSummaryParentIds)
        val page = ThreadRepliesPageIdentity("server-1", "user-1", "channel", "channel-1")
        assertTrue(
            fallbackSnapshot.toAuthoritativeReplySnapshots(page).isEmpty(),
            "followed-only fallback rows omit latestReplies and must never be ingested as authoritative",
        )

        // Contrast: /channels/:id/threads succeeds with 0 threads -> authoritative empty (deletion-to-zero allowed).
        val authoritativeEmptyNetwork =
            FakeConversationNetworkClient(
                responses =
                    mapOf(
                        "GET channels/channel-1/threads" to """{}""",
                        "GET channels/threads/followed" to """{"threads":[]}""",
                    ),
            )
        val authoritativeEmptyRepo =
            RealConversationRepository(
                sessionStore = conversationRepositoryTestSessionStore(),
                networkClient = authoritativeEmptyNetwork,
            )
        val emptySnapshot =
            assertIs<DataResult.Content<ThreadReplySummariesSnapshot>>(
                authoritativeEmptyRepo.getThreadReplySummaries(
                    threadId = ThreadId("channel-1"),
                    parentMessageIds = listOf(MessageId("parent-1")),
                ),
            ).data
        assertTrue(emptySnapshot.channelSummariesAuthoritative)
        assertEquals(emptySet(), emptySnapshot.channelSummaryParentIds)
        val deletionSnapshots =
            emptySnapshot.toAuthoritativeReplySnapshots(
                page = page,
                zeroReplyParents = listOf("parent-1" to "thread-1"),
            )
        assertEquals(1, deletionSnapshots.size)
        assertEquals(0, deletionSnapshots.single().replyCount)
        assertTrue(deletionSnapshots.single().replies.isEmpty())
    }

    @Test
    fun sharedThreadDataSourceInitialOlderNewerAndContextIngestThroughSyncCoreToDisk() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        try {
            val cache = RaftThreadReplyWindowCache(storage, scope)
            val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
            val reader = SyncCoreTestReader(cache, syncStore)
            val sessionStore = conversationRepositoryTestSessionStore()
            val session = assertNotNull(sessionStore.readSession())
            val identitySnapshot =
                ThreadReplyCacheIdentitySnapshot(
                    session = session,
                    environmentId = TestThreadEnvironmentId,
                    principalId = session.user.id,
                    serverId = "server-1",
                    authGeneration = 1L,
                    selectionGeneration = 1L,
                )
            val dmPage = ThreadRepliesPageIdentity("server-1", session.user.id, "dm", "dm-1")
            val channelPage = ThreadRepliesPageIdentity("server-1", session.user.id, "channel", "channel-1")
            val network =
                FakeConversationNetworkClient(
                    responses =
                        mapOf(
                            "GET channels/channel-1" to
                                """{"id":"channel-1","name":"general","type":"channel","description":"main"}""",
                            "GET messages/context/parent-ctx" to
                                contextBody(
                                    channelId = "channel-1",
                                    targetId = "parent-ctx",
                                    threadChannelId = "thread-ctx",
                                    replyId = "reply-ctx-1",
                                    replySeq = 9L,
                                    replyCount = 9,
                                    preview = "context embedded preview",
                                ),
                        ),
                    responseForRequest = { req ->
                        val hasBefore = req.query.any { it.first == "before" }
                        val hasAfter = req.query.any { it.first == "after" }
                        when {
                            req.path == "messages/channel/dm-1" && hasBefore ->
                                pageBody(
                                    channelId = "dm-1",
                                    parentId = "parent-older",
                                    threadChannelId = "thread-older",
                                    replyId = "reply-older-1",
                                    replySeq = 11L,
                                    replyCount = 3,
                                    preview = "older page embedded preview",
                                    seq = 10L,
                                )
                            req.path == "messages/channel/dm-1" && hasAfter ->
                                pageBody(
                                    channelId = "dm-1",
                                    parentId = "parent-newer",
                                    threadChannelId = "thread-newer",
                                    replyId = "reply-newer-1",
                                    replySeq = 21L,
                                    replyCount = 2,
                                    preview = "newer page embedded preview",
                                    seq = 30L,
                                )
                            req.path == "messages/channel/dm-1" ->
                                pageBody(
                                    channelId = "dm-1",
                                    parentId = "parent-initial",
                                    threadChannelId = "thread-initial",
                                    replyId = "reply-initial-1",
                                    replySeq = 5L,
                                    replyCount = 5,
                                    preview = "initial page embedded preview",
                                    seq = 20L,
                                )
                            else -> null
                        }
                    },
                )
            val repository = RealConversationRepository(sessionStore = sessionStore, networkClient = network)
            val dataSource =
                SharedThreadDataSource(
                    networkApi = SharedThreadStoreTest.FakeThreadApi(),
                    sessionStore = sessionStore,
                    conversationRepository = repository,
                    messageStore = SharedThreadMessageStore(scope = scope),
                    payloadStore = SharedThreadPayloadStore(scope = scope),
                    cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    replyCacheIdentityAuthority = { identitySnapshot },
                    durableLastKnownReader = reader,
                    threadParseDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            val dmBasePayload =
                RaftThreadScreenPayload(
                    instanceId = "shared-shell-thread-dm-1",
                    title = "DM Peer",
                    sourceThreadId = "dm-1",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    channelKind = "dm",
                    status = "ready",
                    canSend = true,
                )
            val ctxPlaceholderPayload =
                RaftThreadScreenPayload(
                    instanceId = "shared-shell-thread-ctx",
                    title = "Context",
                    sourceThreadId = "channel-1",
                    status = "loading",
                    canSend = true,
                )

            assertIs<DataResult.Content<*>>(dataSource.fetchThreadPayload(dmBasePayload))
            assertIs<DataResult.Content<*>>(dataSource.fetchOlderThreadPayload(dmBasePayload, beforeSeq = 20L))
            assertIs<DataResult.Content<*>>(dataSource.fetchNewerThreadPayload(dmBasePayload, afterSeq = 20L))
            assertIs<DataResult.Content<*>>(dataSource.openMessageContext("parent-ctx", ctxPlaceholderPayload))
            advanceUntilIdle()

            // Stored under exact parentScopeKind="dm" (never guessed as "channel") in SyncCore and on disk.
            val dmProjections = syncStore.observePageProjections(TestThreadEnvironmentId, dmPage).value
            assertEquals(setOf("parent-initial", "parent-older", "parent-newer"), dmProjections.keys)
            assertEquals(ThreadReplyProjectionAuthority.Authoritative, dmProjections.getValue("parent-older").authority)
            assertEquals("initial page embedded preview", dmProjections.getValue("parent-initial").model.replies.single().content)
            assertEquals("older page embedded preview", dmProjections.getValue("parent-older").model.replies.single().content)
            assertEquals("newer page embedded preview", dmProjections.getValue("parent-newer").model.replies.single().content)

            val channelProjections = syncStore.observePageProjections(TestThreadEnvironmentId, channelPage).value
            assertEquals(setOf("parent-ctx"), channelProjections.keys)
            assertEquals("context embedded preview", channelProjections.getValue("parent-ctx").model.replies.single().content)

            // Cold-started process reads all persisted embedded summaries from disk with zero network calls.
            val coldDmDisk =
                RaftThreadReplyWindowCache(storage, scope)
                    .loadParents(dmPage, listOf("parent-initial", "parent-older", "parent-newer"))
            assertEquals(setOf("parent-initial", "parent-older", "parent-newer"), coldDmDisk.keys)
            val coldChannelDisk =
                RaftThreadReplyWindowCache(storage, scope).loadParents(channelPage, listOf("parent-ctx"))
            assertEquals("context embedded preview", coldChannelDisk.getValue("parent-ctx").model.replies.single().content)
        } finally {
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun inFlightFetchAfterSignOutNeverResurrectsIntoSyncCoreOrDisk() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        try {
            val cache = RaftThreadReplyWindowCache(storage, scope)
            val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
            val reader = SyncCoreTestReader(cache, syncStore)
            val sessionStore = conversationRepositoryTestSessionStore()
            val session = assertNotNull(sessionStore.readSession())
            var currentIdentity: ThreadReplyCacheIdentitySnapshot? =
                ThreadReplyCacheIdentitySnapshot(
                    session = session,
                    environmentId = TestThreadEnvironmentId,
                    principalId = session.user.id,
                    serverId = "server-1",
                    authGeneration = 1L,
                    selectionGeneration = 1L,
                )
            val requestStarted = CompletableDeferred<Unit>()
            val releaseRequest = CompletableDeferred<Unit>()
            val network =
                FakeConversationNetworkClient(
                    responses =
                        mapOf(
                            "GET channels/channel-1" to
                                """{"id":"channel-1","name":"general","type":"channel","description":"main"}""",
                            "GET messages/channel/channel-1" to
                                pageBody(
                                    channelId = "channel-1",
                                    parentId = "parent-stale",
                                    threadChannelId = "thread-stale",
                                    replyId = "reply-stale-1",
                                    replySeq = 1L,
                                    replyCount = 1,
                                    preview = "must never resurrect",
                                ),
                        ),
                    requestStarted = mapOf("GET messages/channel/channel-1" to requestStarted),
                    requestRelease = mapOf("GET messages/channel/channel-1" to releaseRequest),
                )
            val repository = RealConversationRepository(sessionStore = sessionStore, networkClient = network)
            val dataSource =
                SharedThreadDataSource(
                    networkApi = SharedThreadStoreTest.FakeThreadApi(),
                    sessionStore = sessionStore,
                    conversationRepository = repository,
                    messageStore = SharedThreadMessageStore(scope = scope),
                    payloadStore = SharedThreadPayloadStore(scope = scope),
                    cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    replyCacheIdentityAuthority = { currentIdentity },
                    durableLastKnownReader = reader,
                    threadParseDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            val basePayload =
                RaftThreadScreenPayload(
                    instanceId = "shared-shell-thread-channel-1",
                    title = "general",
                    sourceThreadId = "channel-1",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "channel",
                    status = "loading",
                    canSend = true,
                )

            val inFlight = async { dataSource.fetchThreadPayload(basePayload) }
            requestStarted.await()

            // Simulate sign-out / provenance invalidation while the HTTP request is still in flight.
            currentIdentity = null
            dataSource.captureReplyCacheProducerContext()
            syncStore.clearMemory()
            cache.clearMemory()

            releaseRequest.complete(Unit)
            inFlight.await()
            advanceUntilIdle()

            val page = ThreadRepliesPageIdentity("server-1", session.user.id, "channel", "channel-1")
            assertTrue(
                syncStore.observePageProjections(TestThreadEnvironmentId, page).value.isEmpty(),
                "signed-out in-flight response must not resurrect into SyncCore",
            )
            assertTrue(
                storage.values.isEmpty(),
                "signed-out in-flight response must not write through to disk",
            )
        } finally {
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun processWideRealtimeFoldsRouteThroughSyncCoreStoreAndWriteThrough() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val syncStore = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val envId = "https://api.example"
        val page = ThreadRepliesPageIdentity("server-1", "user-1", "channel", "channel-1")

        val liveReply =
            ReplyPreview(
                messageId = "r-1",
                seq = 1L,
                content = "initial live",
                senderId = "u-2",
                senderType = "human",
                senderName = "Peer",
                createdAt = "2026-12-16T10:00:00Z",
            )
        assertTrue(
            foldProcessWideThreadUpdatedIntoReplyCaches(
                event =
                    ThreadUpdated(
                        parentMessageId = MessageId("parent-1"),
                        threadChannelId = ChannelId("thread-1"),
                        replyCount = 1,
                        lastReplyAt = liveReply.createdAt,
                        participantIds = listOf(MemberId("u-2")),
                        latestReply = liveReply,
                        syncCoreReplyWindow =
                            ThreadRepliesSyncWindowEnvelope(
                                producer = ThreadRepliesSyncWindowProducer,
                                rootKind = "message",
                                rootServerId = "server-1",
                                rootMessageId = "parent-1",
                                relationKind = "replies",
                                parentScopeServerId = "server-1",
                                parentScopeKind = "channel",
                                parentScopeId = "channel-1",
                                backing = "sync-scope",
                                windowKind = "sync-scope-window",
                            ),
                    ),
                serverId = "server-1",
                principalId = "user-1",
                environmentId = envId,
                ownerScopeId = null,
                payloadCache = SharedThreadPayloadStore(),
                replyWindowCache = cache,
                threadRepliesSyncStore = syncStore,
            ),
        )
        assertTrue(
            foldProcessWideThreadReplyUpdatedIntoReplyCache(
                event =
                    ThreadReplyUpdated(
                        parentMessageId = MessageId("parent-1"),
                        parentChannelId = ChannelId("channel-1"),
                        parentChannelType = "channel",
                        threadChannelId = ChannelId("thread-1"),
                        messageId = MessageId("r-1"),
                        seq = 1L,
                        content = "edited live",
                        updatedAt = "2026-12-16T10:05:00Z",
                    ),
                serverId = "server-1",
                principalId = "user-1",
                replyWindowCache = cache,
                environmentId = envId,
                threadRepliesSyncStore = syncStore,
            ),
        )
        advanceUntilIdle()

        val inMemory = syncStore.observePageProjections(envId, page).value.getValue("parent-1")
        assertEquals("edited live", inMemory.model.replies.single().content)
        val coldDisk = RaftThreadReplyWindowCache(storage, this).loadParents(page, listOf("parent-1")).getValue("parent-1")
        assertEquals("edited live", coldDisk.model.replies.single().content)
    }

    private class SyncCoreTestReader(
        override val replyWindowCache: RaftThreadReplyWindowCache,
        override val threadRepliesSyncStore: SyncCoreThreadRepliesStore,
    ) : ThreadDurableLastKnownReader {
        override suspend fun read(partition: DurablePartitionKey, channelId: SyncScopeId): ThreadDurableLastKnownFrame? = null
    }

    private fun pageBody(
        channelId: String = "channel-1",
        parentId: String,
        threadChannelId: String,
        replyId: String,
        replySeq: Long,
        replyCount: Int,
        preview: String,
        seq: Long = 10L,
    ): String =
        """
        {
          "messages": [
            {
              "id": "$parentId",
              "seq": $seq,
              "channelId": "$channelId",
              "senderType": "user",
              "senderId": "user-1",
              "senderName": "Artin",
              "messageType": "chat",
              "content": "parent message",
              "createdAt": "2026-12-16T09:00:00.000Z"
            }
          ],
          "threadSummariesByParentMessageId": {
            "$parentId": {
              "threadChannelId": "$threadChannelId",
              "replyCount": $replyCount,
              "latestReplies": [
                {
                  "messageId": "$replyId",
                  "seq": $replySeq,
                  "preview": "$preview",
                  "senderId": "u-2",
                  "senderType": "user",
                  "senderName": "Peer",
                  "createdAt": "2026-12-16T09:05:00.000Z"
                }
              ]
            }
          },
          "historyLimited": false
        }
        """.trimIndent()

    private fun contextBody(
        channelId: String,
        targetId: String,
        threadChannelId: String,
        replyId: String,
        replySeq: Long,
        replyCount: Int,
        preview: String,
    ): String =
        """
        {
          "channelId": "$channelId",
          "targetMessageId": "$targetId",
          "hasOlder": false,
          "hasNewer": false,
          "messages": [
            {
              "id": "$targetId",
              "seq": 20,
              "channelId": "$channelId",
              "senderType": "user",
              "senderId": "user-1",
              "senderName": "Artin",
              "messageType": "chat",
              "content": "target parent",
              "createdAt": "2026-12-16T09:10:00.000Z"
            }
          ],
          "threadSummariesByParentMessageId": {
            "$targetId": {
              "threadChannelId": "$threadChannelId",
              "replyCount": $replyCount,
              "latestReplies": [
                {
                  "messageId": "$replyId",
                  "seq": $replySeq,
                  "preview": "$preview",
                  "senderId": "u-2",
                  "senderType": "user",
                  "senderName": "Peer",
                  "createdAt": "2026-12-16T09:12:00.000Z"
                }
              ]
            }
          },
          "historyLimited": false
        }
        """.trimIndent()
}
