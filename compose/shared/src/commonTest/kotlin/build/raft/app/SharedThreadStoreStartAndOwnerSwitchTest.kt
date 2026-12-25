package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.emptyMessagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.replyConversation
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.ConcurrentTestLogBuffer
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.cachePayloadForTest
import build.raft.app.SharedThreadStoreTestFixtures.contentPayload
import build.raft.app.SharedThreadStoreTestFixtures.contentPayloadForRoute
import build.raft.app.SharedThreadStoreTestFixtures.directMessagePayload
import build.raft.app.SharedThreadStoreTestFixtures.emptyHomeSnapshot
import build.raft.app.SharedThreadStoreTestFixtures.joinedHomeSnapshot
import build.raft.app.SharedThreadStoreTestFixtures.member
import build.raft.app.SharedThreadStoreTestFixtures.replyPayload
import build.raft.app.SharedThreadStoreTestFixtures.unresolvedReplyPayload
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedConversationIdentityAuthority
import build.raft.app.data.SharedConversationIdentityHub
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.data.ThreadSnapshot
import build.raft.app.data.toCanonicalConversationDirectoryProjection
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.RaftThreadSettingsAction
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadState
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadAccessResolution
import build.raft.app.thread.ThreadRouteLoadingPlaceholderTitle
import build.raft.app.thread.ThreadRouteMountPlan
import build.raft.app.thread.dispatch
import build.raft.app.thread.hasRenderableContentForComposer
import build.raft.app.thread.threadRouteMountPlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout

class SharedThreadStoreStartAndOwnerSwitchTest {
    @Test
    fun unresolvedReplyStartDoesNotRenderPreviousResolvedReplyTimeline() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(failChannelMessages = true)
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId }
            )
        val resolvedRoute = replyPayload(parentMessageId = "m1", threadId = "thread-m1")
        dataSource.cachePayloadForTest(
            contentPayloadForRoute(
                base = resolvedRoute,
                body = "old resolved reply body",
                id = "reply-old",
                channelId = "thread-m1"
            )
        )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.accept(SharedThreadIntent.Start(resolvedRoute))
        assertEquals("old resolved reply body", store.state.value.payload.messages.single().body)

        store.accept(SharedThreadIntent.Start(unresolvedReplyPayload(parentMessageId = "m1")))

        val payload = store.state.value.payload
        assertEquals(RaftThreadSurfaceKind.ReplyThread, payload.surfaceKind)
        assertEquals("channel-1", payload.parentChannelId)
        assertEquals("m1", payload.parentMessageId)
        assertTrue(payload.messages.isEmpty())
        scope.cancel()
    }
    @Test
    fun cachedThreadPayloadSurvivesVisibleFetchFailure() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(failChannelMessages = true)
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId }
            )
        dataSource.cachePayloadForTest(contentPayload("cached body"))
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.accept(SharedThreadIntent.Start(basePayload()))

        val payload = store.state.value.payload
        assertEquals("content", payload.status)
        assertEquals("cached body", payload.messages.single().body)
        assertEquals(1, api.channelMessageCalls)
        scope.cancel()
    }
    @Test
    fun sameServerAccountSwitchShowsLoadingShellInsteadOfPreviousOwnersCachedTimeline() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L)
        val ownerASession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-a",
                refreshToken = "refresh-a"
            )
        val ownerBSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-b", email = "b@example.test", displayName = "Owner B"),
                accessToken = "access-b",
                refreshToken = "refresh-b"
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerASession,
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L
            )
        val loadingStateApplied = CompletableDeferred<RaftThreadScreenPayload>()
        val releaseLoadingState = CompletableDeferred<Unit>()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(ownerASession),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = payloadStore
            )
        assertNotNull(dataSource.readSession())
        assertTrue(dataSource.cachePayload(contentPayload("owner-a cached body"), serverId = "server-1"))
        identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerBSession,
                environmentId = "https://prod.example.test",
                principalId = "u-b",
                serverId = "server-1",
                authGeneration = 2L,
                selectionGeneration = 1L
            )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                afterRefreshLoadingStateApplied = { payload ->
                    loadingStateApplied.complete(payload)
                    releaseLoadingState.await()
                }
            )

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            val loadingPayload = loadingStateApplied.await()
            val firstState = store.state.value

            assertEquals("loading", loadingPayload.status)
            assertTrue(loadingPayload.messages.isEmpty())
            assertEquals(ThreadAccessResolution.Loading, firstState.accessResolution)
            assertEquals("loading", firstState.timelineSlice.status)
            assertTrue(firstState.timelineSlice.messages.isEmpty())
            assertEquals(
                ThreadRouteMountPlan.LoadingShell,
                firstState.payload.threadRouteMountPlan(
                    timelineSlice = firstState.timelineSlice,
                    accessResolution = firstState.accessResolution
                )
            )
            assertFalse(
                firstState.payload.hasRenderableContentForComposer(
                    timelineSlice = firstState.timelineSlice,
                    accessResolution = firstState.accessResolution
                )
            )
        } finally {
            releaseLoadingState.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }
    @Test
    fun authGenerationAdvanceDuringFetchStillDeliversContent() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L)
        val ownerASession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-a",
                refreshToken = "refresh-a"
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerASession,
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L
            )
        val api = FakeThreadApi()
        api.channelMessagesStarted = CompletableDeferred()
        api.releaseChannelMessages = CompletableDeferred()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(ownerASession),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = payloadStore
            )
        val ownerA = requireNotNull(dataSource.captureReplyCacheProducerContext()).provenance
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) { api.channelMessagesStarted!!.await() }
            // Same principal/server, only the token rotated -> authGeneration advanced.
            identity =
                ThreadReplyCacheIdentitySnapshot(
                    session =
                        ownerASession.copy(
                            accessToken = "access-a2",
                            refreshToken = "refresh-a2"
                        ),
                    environmentId = "https://prod.example.test",
                    principalId = "u-a",
                    serverId = "server-1",
                    authGeneration = 2L,
                    selectionGeneration = 1L,
                    bindingGeneration = 1L
                )
            val ownerARotated =
                requireNotNull(dataSource.captureReplyCacheProducerContext()).provenance
            api.releaseChannelMessages!!.complete(Unit)

            withTimeout(5_000) {
                while (store.state.value.payload.status != "content") {
                    delay(10)
                }
            }
            assertEquals(
                "network body",
                store.state.value.payload.messages.single().body
            )
            // Data-layer plan step 2: a token rotation keeps the same timeline-cache key.
            assertEquals(ownerA.threadPayloadOwnerScopeId, ownerARotated.threadPayloadOwnerScopeId)
            val cached =
                payloadStore.get(
                    "server-1",
                    "channel-1",
                    environmentId = ownerARotated.environmentId,
                    principalId = ownerARotated.principalId,
                    ownerScopeId = ownerARotated.threadPayloadOwnerScopeId.orEmpty()
                )
            assertEquals("network body", cached?.messages?.single()?.body)
        } finally {
            api.releaseChannelMessages?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }
    @Test
    fun ownerSwitchDuringFetchDropsResult() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
        val payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L)
        val ownerASession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                accessToken = "access-a",
                refreshToken = "refresh-a"
            )
        val ownerBSession =
            sampleSession().copy(
                user = StoredAuthUser(id = "u-b", email = "b@example.test", displayName = "Owner B"),
                accessToken = "access-b",
                refreshToken = "refresh-b"
            )
        var identity =
            ThreadReplyCacheIdentitySnapshot(
                session = ownerASession,
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L
            )
        val api = FakeThreadApi()
        api.channelMessagesStarted = CompletableDeferred()
        api.releaseChannelMessages = CompletableDeferred()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(ownerASession),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                replyCacheIdentityAuthority = { identity },
                payloadStore = payloadStore
            )
        val ownerA = requireNotNull(dataSource.captureReplyCacheProducerContext()).provenance
        val diagnostics = ConcurrentTestLogBuffer()
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                diagnosticsLogger = diagnostics::add
            )

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) { api.channelMessagesStarted!!.await() }
            identity =
                ThreadReplyCacheIdentitySnapshot(
                    session = ownerBSession,
                    environmentId = "https://prod.example.test",
                    principalId = "u-b",
                    serverId = "server-1",
                    authGeneration = 2L,
                    selectionGeneration = 1L,
                    bindingGeneration = 2L
                )
            val ownerB = requireNotNull(dataSource.captureReplyCacheProducerContext()).provenance
            api.releaseChannelMessages!!.complete(Unit)

            // The fetch result must be dropped post-transport: payload stays on the
            // loading shell and nothing is persisted for either owner scope.
            // Deterministic completion signal: dropForOwnerChange emits the
            // `reason=owner_changed` diagnostic synchronously inside the refresh
            // coroutine, so observing that line proves adjudication has run.
            withTimeout(5_000) {
                while (!diagnostics.any { it.contains("reason=owner_changed") }) {
                    delay(5)
                }
            }
            assertEquals("loading", store.state.value.payload.status)
            assertTrue(store.state.value.payload.messages.isEmpty())
            assertNull(
                payloadStore.get(
                    "server-1",
                    "channel-1",
                    environmentId = ownerA.environmentId,
                    principalId = ownerA.principalId,
                    ownerScopeId = ownerA.threadPayloadOwnerScopeId.orEmpty()
                )
            )
            assertNull(
                payloadStore.get(
                    "server-1",
                    "channel-1",
                    environmentId = ownerB.environmentId,
                    principalId = ownerB.principalId,
                    ownerScopeId = ownerB.threadPayloadOwnerScopeId.orEmpty()
                )
            )
        } finally {
            api.releaseChannelMessages?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }
    @Test
    fun startDoesNotRenderOrCacheContentFromRoutePayload() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = messagesResponse("network body"))
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId }
            )
        val routePayload =
            contentPayload("stale route body").copy(
                status = "content",
                members = listOf(RaftThreadMemberItem(id = "route-member", displayName = "Route member")),
                settingsActions = listOf(RaftThreadSettingsAction(id = "route-action"))
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        val observedPayloads = mutableListOf<RaftThreadScreenPayload>()
        val observer = scope.launch {
            store.state.collect { state -> observedPayloads += state.payload }
        }

        store.accept(SharedThreadIntent.Start(routePayload))

        val payload = store.state.value.payload
        assertFalse(observedPayloads.any { state -> state.messages.any { it.body == "stale route body" } })
        assertFalse(observedPayloads.any { state -> state.members.any { it.id == "route-member" } })
        assertFalse(observedPayloads.any { state -> state.settingsActions.any { it.id == "route-action" } })
        assertEquals("network body", payload.messages.single().body)
        api.failChannelMessages = true
        store.accept(SharedThreadIntent.Start(basePayload()))
        assertEquals("network body", store.state.value.payload.messages.single().body)
        observer.cancel()
        scope.cancel()
    }
    @Test
    fun repeatedActivityReplyOpenUpdatesFocusedMessageForSameThread() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api =
            FakeThreadApi(
                bodyText = messagesResponse("reply body", id = "reply-2", channelId = "thread-m1")
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId }
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        val firstRoute = replyPayload(parentMessageId = "m1", threadId = "thread-m1").copy(focusedMessageId = "reply-1")
        val secondRoute = firstRoute.copy(focusedMessageId = "reply-2")

        store.accept(SharedThreadIntent.Start(firstRoute))
        store.accept(SharedThreadIntent.Start(secondRoute))

        assertEquals("reply-2", store.state.value.payload.focusedMessageId)
        assertEquals(listOf("thread-m1", "thread-m1"), api.channelIds)
        scope.cancel()
    }
    @Test
    fun emptyDirectMessageFetchRendersEmptyStateInsteadOfError() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val api = FakeThreadApi(bodyText = emptyMessagesResponse())
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = api,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId }
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.accept(SharedThreadIntent.Start(directMessagePayload()))

        val payload = store.state.value.payload
        assertEquals("empty", payload.status)
        assertEquals(null, payload.errorCode)
        assertEquals(emptyList(), payload.messages)
        assertEquals("No messages yet", payload.emptyTitle)
        assertEquals("This conversation has no messages yet.", payload.emptyDetail)
        assertEquals("dm-1", payload.sourceThreadId)
        assertEquals("dm-1", payload.streamChannelId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.surfaceKind)
        assertEquals(ThreadAccessResolution.Resolved, store.state.value.accessResolution)
        assertTrue(store.state.value.canonicalAccessResolved)
        assertEquals(1, api.channelMessageCalls)
        scope.cancel()
    }
    @Test
    fun emptyChannelFromLaunchPlaceholderShowsNoMessagesNotLoading() = runTest {
        // task #326: a channel that resolves to Content with zero messages (in the
        // joined home directory) must not keep the route placeholder's "Loading..."
        // as its empty-state title — otherwise the empty channel shows 「加载中」 forever.
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository =
                    FakeConversationRepository(
                        threadResult =
                            DataResult.Content(
                                threadSnapshot(messages = emptyList(), conversation = conversationSummary())
                            )
                    ),
                channelRepository = FakeChannelRepository { DataResult.Content(joinedHomeSnapshot()) }
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.dispatch(
            SharedThreadIntent.Start(
                basePayload().copy(
                    status = "loading",
                    emptyTitle = ThreadRouteLoadingPlaceholderTitle,
                    emptyDetail = ""
                )
            )
        )
        withTimeout(10_000) {
            while (store.state.value.payload.status == "loading") {
                delay(10)
            }
        }

        val resolved = store.state.value.payload
        assertEquals("empty", resolved.status)
        assertEquals("No messages yet", resolved.emptyTitle)
        assertEquals("This conversation has no messages yet.", resolved.emptyDetail)
        scope.cancel()
    }
    @Test
    fun noPermissionAndErrorRemainFailClosedForDirectMessageAccess() = runTest {
        suspend fun resolve(result: DataResult<ThreadSnapshot>): SharedThreadState {
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            val dataSource =
                testSharedThreadDataSource(
                    storeScope = backgroundScope,
                    networkApi = FakeThreadApi(failChannelMessages = true),
                    sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                    cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    conversationRepository = FakeConversationRepository(threadResult = result),
                    channelRepository = FakeChannelRepository { DataResult.Content(emptyHomeSnapshot()) }
                )
            val store = SharedThreadStore(dataSource = dataSource, scope = scope)
            store.dispatch(SharedThreadIntent.Start(directMessagePayload()))
            withTimeout(10_000) {
                while (
                    store.state.value.accessResolution != ThreadAccessResolution.NoPermission &&
                    store.state.value.accessResolution != ThreadAccessResolution.Error
                ) {
                    delay(10)
                }
            }
            return store.state.value.also { scope.cancel() }
        }

        val noPermission =
            resolve(DataResult.NoPermission(PermissionBlocker(code = "thread_forbidden")))
        assertEquals(ThreadAccessResolution.NoPermission, noPermission.accessResolution)
        assertFalse(noPermission.canonicalAccessResolved)
        assertEquals("no_permission", noPermission.payload.status)
        assertEquals(null, noPermission.payload.errorServerMessage)
        assertFalse(noPermission.writeActionsEnabled)
        assertFalse(noPermission.payload.joined)
        assertFalse(noPermission.payload.canSend)
        assertFalse(noPermission.payload.composer.enabled)

        val edgeBlocked =
            resolve(
                DataResult.NoPermission(
                    PermissionBlocker(code = "thread_forbidden", serverMessage = "edge_blocked")
                )
            )
        assertEquals(ThreadAccessResolution.NoPermission, edgeBlocked.accessResolution)
        assertEquals("no_permission", edgeBlocked.payload.status)
        assertEquals("edge_blocked", edgeBlocked.payload.errorServerMessage)
        assertFalse(edgeBlocked.writeActionsEnabled)

        val error = resolve(DataResult.Error(ScreenError(code = "offline", retryable = true)))
        assertEquals(ThreadAccessResolution.Error, error.accessResolution)
        assertFalse(error.canonicalAccessResolved)
        assertEquals("error", error.payload.status)
        assertFalse(error.writeActionsEnabled)
        assertFalse(error.payload.joined)
        assertFalse(error.payload.canSend)
        assertFalse(error.payload.composer.enabled)
    }

    @Test
    fun repositoryFocusedOpenSurvivesTransparentTokenRotationWithoutStaleDropOrFallback() = runTest {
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
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 127L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val canonicalDetail =
            conversationSummary("task-conv-1").copy(
                kind = ConversationKind.Task,
                channelType = RaftTaskConversationChannelKind,
                name = "Task #392",
                membershipKnown = true,
            )
        val focusedSnapshot =
            threadSnapshot(
                threadId = "task-conv-1",
                id = "m-anchor",
                body = "notification anchor message",
                conversation = canonicalDetail,
            ).copy(
                canonicalConversationDetail = canonicalDetail,
                highlightedMessageId = MessageId("m-anchor"),
            )
        val repository =
            FakeConversationRepository(
                messageContextResultsById = mapOf(MessageId("m-anchor") to DataResult.Content(focusedSnapshot)),
                threadResult = DataResult.Content(threadSnapshot(threadId = "task-conv-1", body = "fallback body")),
            )
        val contextStarted = CompletableDeferred<Unit>()
        val releaseContext = CompletableDeferred<Unit>()
        repository.messageContextStartedById[MessageId("m-anchor")] = contextStarted
        repository.releaseMessageContextById[MessageId("m-anchor")] = releaseContext

        val publishedDetails = mutableListOf<Pair<ReplyCacheProvenance, ConversationSummary>>()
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
                canonicalConversationIdentityPublisher = { provenance, detail ->
                    publishedDetails += provenance to detail
                    true
                },
                diagnosticsLogger = diagnostics::add,
            )
        val ownerBefore = requireNotNull(dataSource.captureReplyCacheProducerContext()).provenance
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                diagnosticsLogger = diagnostics::add,
            )
        val route =
            basePayload().copy(
                instanceId = "shared-shell-thread-task-conv-1",
                sourceThreadId = "task-conv-1",
                streamChannelId = "task-conv-1",
                channelKind = RaftTaskConversationChannelKind,
                focusedMessageId = "m-anchor",
                focusedMessageRequestNonce = 1,
            )

        try {
            store.dispatch(SharedThreadIntent.Start(route))
            withTimeout(5_000) { contextStarted.await() }

            // Same account/server/binding: mirrors `auth_refresh_successor_commit` (`identityChanged=false`).
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-128", refreshToken = "refresh-128"),
                    authGeneration = 128L,
                )
            val ownerAfter = requireNotNull(dataSource.captureReplyCacheProducerContext()).provenance
            releaseContext.complete(Unit)

            withTimeout(5_000) {
                while (store.state.value.payload.status != "content") {
                    delay(10)
                }
            }

            assertEquals("notification anchor message", store.state.value.payload.messages.single().body)
            assertTrue(repository.getThreadRequests.isEmpty(), "focused context succeeded; no channel fallback")
            assertEquals(1, publishedDetails.size)
            assertEquals(
                127L,
                publishedDetails.single().first.authGeneration,
                "must preserve true request authGeneration so hub ordering rejects slower stale details",
            )
            assertEquals("task-conv-1", publishedDetails.single().second.channelId?.value)
            assertFalse(diagnostics.any { it.contains("conversation_directory_canonical_publish_failed") })
            assertFalse(diagnostics.any { it.contains("reason=stale_producer") })
            assertFalse(diagnostics.any { it.contains("reason=owner_changed") })
            assertEquals(ownerBefore.threadPayloadOwnerScopeId, ownerAfter.threadPayloadOwnerScopeId)
            val cached =
                payloadStore.get(
                    "server-1",
                    "task-conv-1",
                    environmentId = ownerAfter.environmentId,
                    principalId = ownerAfter.principalId,
                    ownerScopeId = ownerAfter.threadPayloadOwnerScopeId.orEmpty(),
                )
            assertEquals("notification anchor message", cached?.messages?.single()?.body)
        } finally {
            releaseContext.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun preRotationCanonicalDetailDoesNotOverwriteNewerPostRotationDetailInHub() = runTest {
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
                environmentId = "https://prod.example.test",
                principalId = "u-a",
                serverId = "server-1",
                authGeneration = 127L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val staleDetail = conversationSummary("channel-1").copy(name = "before-rename", membershipKnown = true)
        val freshDetail = conversationSummary("channel-1").copy(name = "after-rename", membershipKnown = true)
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = "channel-1",
                            body = "pre-rotation message",
                            conversation = staleDetail,
                        ).copy(canonicalConversationDetail = staleDetail)
                    )
            )
        repository.getThreadStarted = CompletableDeferred()
        repository.releaseGetThread = CompletableDeferred()
        val hub = SharedConversationIdentityHub()
        val publishedGenerations = mutableListOf<Long>()
        val dataSource =
            SharedThreadDataSource(
                threadParseDispatcher = backgroundScope.testDispatcher(),
                messageStore = SharedThreadMessageStore(scope = backgroundScope),
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(ownerSession),
                conversationRepository = repository,
                cacheEnvironmentIdProvider = { "https://prod.example.test" },
                replyCacheIdentityAuthority = { identity },
                payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L),
                canonicalConversationIdentityPublisher = { provenance, detail ->
                    publishedGenerations += provenance.authGeneration
                    val projection =
                        requireNotNull(detail.toCanonicalConversationDirectoryProjection(ServerId(provenance.serverId)))
                    hub.publishCanonical(
                        authority =
                            SharedConversationIdentityAuthority(
                                environmentId = provenance.environmentId,
                                accountId = provenance.principalId,
                                serverId = provenance.serverId,
                                authGeneration = provenance.authGeneration,
                                selectionGeneration = provenance.selectionGeneration,
                            ),
                        projection = projection,
                    )
                },
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            withTimeout(5_000) { repository.getThreadStarted!!.await() }

            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-128", refreshToken = "refresh-128"),
                    authGeneration = 128L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            // A newer post-rotation detail lands in the hub before the slower 127 response returns.
            assertTrue(
                hub.publishCanonical(
                    authority =
                        SharedConversationIdentityAuthority(
                            environmentId = "https://prod.example.test",
                            accountId = "u-a",
                            serverId = "server-1",
                            authGeneration = 128L,
                            selectionGeneration = 1L,
                        ),
                    projection = requireNotNull(freshDetail.toCanonicalConversationDirectoryProjection(ServerId("server-1"))),
                )
            )
            repository.releaseGetThread!!.complete(Unit)

            withTimeout(5_000) {
                while (store.state.value.payload.status != "content") {
                    delay(10)
                }
            }
            assertEquals("pre-rotation message", store.state.value.payload.messages.single().body)
            assertEquals(listOf(127L), publishedGenerations)
            assertEquals(
                "after-rename",
                hub.resolveProjection(ServerId("server-1"), "channel-1")?.title,
                "slower pre-rotation detail (127) must not overwrite newer post-rotation detail (128)",
            )
        } finally {
            repository.releaseGetThread?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun repositoryLatestOpenSurvivesTransparentTokenRotation() = runTest {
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
                bindingGeneration = 1L,
            )
        val canonicalDetail = conversationSummary("channel-1").copy(membershipKnown = true)
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = "channel-1",
                            body = "latest repo body",
                            conversation = canonicalDetail,
                        ).copy(canonicalConversationDetail = canonicalDetail)
                    )
            )
        repository.getThreadStarted = CompletableDeferred()
        repository.releaseGetThread = CompletableDeferred()
        val hub = SharedConversationIdentityHub()
        val publishedDetails = mutableListOf<ReplyCacheProvenance>()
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
                canonicalConversationIdentityPublisher = { provenance, detail ->
                    publishedDetails += provenance
                    val projection =
                        requireNotNull(detail.toCanonicalConversationDirectoryProjection(ServerId(provenance.serverId)))
                    hub.publishCanonical(
                        authority =
                            SharedConversationIdentityAuthority(
                                environmentId = provenance.environmentId,
                                accountId = provenance.principalId,
                                serverId = provenance.serverId,
                                authGeneration = provenance.authGeneration,
                                selectionGeneration = provenance.selectionGeneration,
                            ),
                        projection = projection,
                    )
                },
                diagnosticsLogger = diagnostics::add,
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope, diagnosticsLogger = diagnostics::add)

        try {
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
                while (store.state.value.payload.status != "content") {
                    delay(10)
                }
            }
            assertEquals("latest repo body", store.state.value.payload.messages.single().body)
            assertEquals(listOf(1L), publishedDetails.map { it.authGeneration })
            assertEquals("general", hub.resolveProjection(ServerId("server-1"), "channel-1")?.title)
            assertFalse(diagnostics.any { it.contains("reason=stale_producer") })
            assertFalse(diagnostics.any { it.contains("reason=owner_changed") })
        } finally {
            repository.releaseGetThread?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun repositoryUnresolvedReplyOpenSurvivesTransparentTokenRotation() = runTest {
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
                bindingGeneration = 1L,
            )
        val parentMsg = message(threadId = "channel-1", id = "m1", seq = 1, body = "parent body")
        val replyMsg = message(threadId = "thread-m1", id = "reply-1", seq = 2, body = "reply body")
        val parentContextStarted = CompletableDeferred<Unit>()
        val releaseParentContext = CompletableDeferred<Unit>()
        val repository =
            FakeConversationRepository(
                threadResultsById =
                    mapOf(
                        ThreadId("thread-m1") to
                            DataResult.Content(
                                threadSnapshot(
                                    threadId = "thread-m1",
                                    messages = listOf(replyMsg),
                                    // Leave parentMessage null so resolveReplyParentMessageFromStore must hydrate across rotation.
                                    parentMessage = null,
                                    conversation = replyConversation(),
                                )
                            )
                    ),
                messageContextResultsById =
                    mapOf(
                        MessageId("m1") to
                            DataResult.Content(
                                threadSnapshot(
                                    threadId = "channel-1",
                                    messages = listOf(parentMsg),
                                    parentMessage = parentMsg,
                                )
                            )
                    ),
            )
        repository.getReplyThreadStarted = CompletableDeferred()
        repository.releaseGetReplyThread = CompletableDeferred()
        repository.messageContextStartedById[MessageId("m1")] = parentContextStarted
        repository.releaseMessageContextById[MessageId("m1")] = releaseParentContext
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
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        try {
            store.dispatch(SharedThreadIntent.Start(unresolvedReplyPayload(parentMessageId = "m1")))
            withTimeout(5_000) {
                repository.getReplyThreadStarted!!.await()
                parentContextStarted.await()
            }

            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-2", refreshToken = "refresh-2"),
                    authGeneration = 2L,
                )
            requireNotNull(dataSource.captureReplyCacheProducerContext())
            repository.releaseGetReplyThread!!.complete(Unit)
            releaseParentContext.complete(Unit)

            withTimeout(5_000) {
                while (
                    store.state.value.payload.status != "content" ||
                    store.state.value.payload.originMessage?.body != "parent body"
                ) {
                    delay(10)
                }
            }
            assertEquals("reply body", store.state.value.payload.messages.single().body)
            assertEquals("parent body", store.state.value.payload.originMessage?.body)
            assertEquals("thread-m1", store.state.value.payload.streamChannelId)
            assertTrue(MessageId("m1") in repository.getMessageContextRequests)
        } finally {
            repository.releaseGetReplyThread?.complete(Unit)
            releaseParentContext.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun repositoryUnresolvedReplyZeroBindingAccessTokenChangeFailsClosed() = runTest {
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
        val replyMsg = message(threadId = "thread-m1", id = "reply-1", seq = 2, body = "reply body")
        val repository =
            FakeConversationRepository(
                threadResultsById =
                    mapOf(
                        ThreadId("thread-m1") to
                            DataResult.Content(
                                threadSnapshot(
                                    threadId = "thread-m1",
                                    messages = listOf(replyMsg),
                                    conversation = replyConversation(),
                                )
                            )
                    ),
            )
        repository.getReplyThreadStarted = CompletableDeferred()
        repository.releaseGetReplyThread = CompletableDeferred()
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
            )
        requireNotNull(dataSource.captureReplyCacheProducerContext())
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        try {
            store.dispatch(SharedThreadIntent.Start(unresolvedReplyPayload(parentMessageId = "m1")))
            withTimeout(5_000) { repository.getReplyThreadStarted!!.await() }

            // Same authGeneration, bindingGeneration=0L, different accessToken: must fail closed on authBinding mismatch.
            identity =
                identity.copy(
                    session = ownerSession.copy(accessToken = "access-2", refreshToken = "refresh-2"),
                )
            repository.releaseGetReplyThread!!.complete(Unit)

            withTimeout(5_000) {
                while (store.state.value.payload.status != "error") {
                    delay(10)
                }
            }
            assertEquals("thread_reply_access_authority_changed", store.state.value.payload.errorCode)
            assertTrue(store.state.value.payload.messages.isEmpty())
        } finally {
            repository.releaseGetReplyThread?.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun repositoryFocusedOpenOwnerOrServerSwitchFailsClosedAndSkipsChannelFallback() = runTest {
        val cases =
            listOf(
                "account_and_binding_switch" to
                    ThreadReplyCacheIdentitySnapshot(
                        session =
                            sampleSession().copy(
                                user = StoredAuthUser(id = "u-b", email = "b@example.test", displayName = "Owner B"),
                                accessToken = "access-b",
                                refreshToken = "refresh-b",
                            ),
                        environmentId = "https://prod.example.test",
                        principalId = "u-b",
                        serverId = "server-1",
                        authGeneration = 2L,
                        selectionGeneration = 1L,
                        bindingGeneration = 2L,
                    ),
                "server_selection_switch" to
                    ThreadReplyCacheIdentitySnapshot(
                        session =
                            sampleSession().copy(
                                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                                accessToken = "access-a",
                                refreshToken = "refresh-a",
                                selectedServerId = "server-2",
                            ),
                        environmentId = "https://prod.example.test",
                        principalId = "u-a",
                        serverId = "server-2",
                        authGeneration = 1L,
                        selectionGeneration = 2L,
                        bindingGeneration = 1L,
                    ),
                "same_account_relogin_binding_change" to
                    ThreadReplyCacheIdentitySnapshot(
                        session =
                            sampleSession().copy(
                                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                                accessToken = "access-relogin",
                                refreshToken = "refresh-relogin",
                            ),
                        environmentId = "https://prod.example.test",
                        principalId = "u-a",
                        serverId = "server-1",
                        authGeneration = 2L,
                        selectionGeneration = 1L,
                        bindingGeneration = 2L,
                    ),
                "environment_switch" to
                    ThreadReplyCacheIdentitySnapshot(
                        session =
                            sampleSession().copy(
                                user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                                accessToken = "access-staging",
                                refreshToken = "refresh-staging",
                            ),
                        environmentId = "https://staging.example.test",
                        principalId = "u-a",
                        serverId = "server-1",
                        authGeneration = 2L,
                        selectionGeneration = 1L,
                        bindingGeneration = 1L,
                    ),
            )
        cases.forEach { (label, switchedIdentity) ->
            val scopeJob = SupervisorJob()
            val scope = CoroutineScope(scopeJob + StandardTestDispatcher(testScheduler))
            val payloadStore = SharedThreadPayloadStore(scope, prewarmStartIntervalMillis = 0L)
            val ownerASession =
                sampleSession().copy(
                    user = StoredAuthUser(id = "u-a", email = "a@example.test", displayName = "Owner A"),
                    accessToken = "access-a",
                    refreshToken = "refresh-a",
                )
            var identity =
                ThreadReplyCacheIdentitySnapshot(
                    session = ownerASession,
                    environmentId = "https://prod.example.test",
                    principalId = "u-a",
                    serverId = "server-1",
                    authGeneration = 1L,
                    selectionGeneration = 1L,
                    bindingGeneration = 1L,
                )
            val canonicalDetail = conversationSummary("channel-1").copy(membershipKnown = true)
            val focusedSnapshot =
                threadSnapshot(
                    threadId = "channel-1",
                    id = "m-anchor",
                    body = "owner-a anchor body",
                    conversation = canonicalDetail,
                ).copy(canonicalConversationDetail = canonicalDetail)
            val repository =
                FakeConversationRepository(
                    messageContextResultsById = mapOf(MessageId("m-anchor") to DataResult.Content(focusedSnapshot)),
                    threadResult = DataResult.Content(threadSnapshot(threadId = "channel-1", body = "fallback body")),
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
                    sessionStore = InMemoryRaftAuthSessionStore(ownerASession),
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
                identity = switchedIdentity
                val switchedProvenance = requireNotNull(dataSource.captureReplyCacheProducerContext()).provenance
                releaseContext.complete(Unit)

                withTimeout(5_000) {
                    while (!diagnostics.any { it.contains("reason=owner_changed") }) {
                        delay(5)
                    }
                }
                assertEquals("loading", store.state.value.payload.status, label)
                assertTrue(store.state.value.payload.messages.isEmpty(), label)
                assertTrue(
                    repository.getThreadRequests.isEmpty(),
                    "$label: stale focused context must short-circuit without issuing channel fallback",
                )
                assertEquals(0, canonicalPublished, label)
                assertTrue(diagnostics.any { it.contains("reason=stale_producer") }, label)
                assertNull(
                    payloadStore.get(
                        switchedProvenance.serverId,
                        "channel-1",
                        environmentId = switchedProvenance.environmentId,
                        principalId = switchedProvenance.principalId,
                        ownerScopeId = switchedProvenance.threadPayloadOwnerScopeId.orEmpty(),
                    ),
                    label,
                )
            } finally {
                releaseContext.complete(Unit)
                scopeJob.cancelAndJoin()
            }
        }
    }
}
