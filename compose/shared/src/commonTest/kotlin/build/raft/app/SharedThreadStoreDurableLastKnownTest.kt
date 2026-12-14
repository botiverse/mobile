package build.raft.app

import build.raft.app.data.ConversationRepository
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.RaftFreshnessEvent
import build.raft.app.data.RaftFreshnessTrigger
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.ThreadMessagesPage
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.data.WireMessage
import build.raft.app.data.buildSharedThreadPayloadFromMessagesPage
import build.raft.app.network.sync.CanonicalActionMetadataV2
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.app.network.sync.MessagePreviewSource
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.ReplyScopeRefV2
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadDurableLastKnownFrame
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageUpdated
import build.raft.app.model.ThreadId
import build.raft.app.thread.OfflineStandInRecoveryAction
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadAccessResolution
import build.raft.app.thread.dispatch
import build.raft.app.thread.offlineStandInRecoveryAction
import build.raft.app.thread.shouldRenderThreadAccessRetry
import build.raft.app.thread.shouldRenderThreadLoadingShell
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task #1123: the thread store's offline first frame from the durable V2 partition. The reader is
 * faked here (the real one is exercised on SQLite in `CanonicalMessageV2DurableLastKnownReaderTest`);
 * these tests pin what the store does around it: which partition it asks for, when it asks at all,
 * and how the frame yields to the network answer.
 */
class SharedThreadStoreDurableLastKnownTest {
    @Test
    fun startRendersDurableFrameOnMemoryMissAndNetworkContentReplacesIt() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val reader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body")))
        val loadingStateApplied = CompletableDeferred<RaftThreadScreenPayload>()
        val releaseLoadingState = CompletableDeferred<Unit>()
        val dataSource = dataSource(storeScope = backgroundScope, reader = reader, identity = { ownerA })
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                afterRefreshLoadingStateApplied = { payload ->
                    loadingStateApplied.complete(payload)
                    releaseLoadingState.await()
                },
            )

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            val firstFrame = loadingStateApplied.await()

            assertEquals(listOf(partition(ownerA) to "channel-1"), reader.reads)
            assertEquals("content", firstFrame.status)
            assertTrue(firstFrame.durableLastKnown)
            assertTrue(firstFrame.backgroundRefreshing)
            assertEquals(listOf("durable body"), firstFrame.messages.map { it.body })
            assertEquals("v2-1", firstFrame.messages.single().id)
            assertTrue(firstFrame.messages.single().isOwn)
            assertFalse(firstFrame.canLoadMoreBefore)
            assertFalse(firstFrame.canLoadMoreAfter)
            assertNull(firstFrame.errorCode)
            assertEquals("content", store.state.value.timelineSlice.status)

            releaseLoadingState.complete(Unit)
            val settled = withTimeout(5_000L) {
                store.state.first { !it.payload.backgroundRefreshing }.payload
            }
            assertEquals("content", settled.status)
            assertFalse(settled.durableLastKnown)
            assertFalse(settled.backgroundRefreshing)
            assertEquals(listOf("network body"), settled.messages.map { it.body })
        } finally {
            releaseLoadingState.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun durableFrameSurvivesTransientFetchFailureButYieldsToCanonicalEmpty() = runTest {
        val failingScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val failingApi = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true)
        val failingStore =
            SharedThreadStore(
                dataSource = dataSource(
                    storeScope = backgroundScope,
                    api = failingApi,
                    reader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body"))),
                    identity = { ownerA },
                ),
                scope = failingScope,
            )
        failingStore.accept(SharedThreadIntent.Start(basePayload()))
        val afterFailureState = failingStore.state.value
        val afterFailure = afterFailureState.payload
        assertEquals(1, failingApi.channelMessageCalls)
        assertEquals("content", afterFailure.status)
        assertTrue(afterFailure.durableLastKnown)
        assertFalse(afterFailure.backgroundRefreshing)
        assertEquals(listOf("durable body"), afterFailure.messages.map { it.body })
        assertTrue(afterFailure.mainLoadFailed, "a failed main load is flagged for recovery")
        assertNotEquals(ThreadAccessResolution.Error, afterFailureState.accessResolution)
        assertFalse(afterFailureState.accessResolution.shouldRenderThreadAccessRetry())
        assertFalse(afterFailure.shouldRenderThreadLoadingShell(afterFailureState.timelineSlice, afterFailureState.accessResolution))
        failingScope.cancel()

        val emptyScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val emptyStore =
            SharedThreadStore(
                dataSource = dataSource(
                    storeScope = backgroundScope,
                    api = SharedThreadStoreTest.FakeThreadApi(bodyText = """{"historyLimited": false, "messages": []}"""),
                    reader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body"))),
                    identity = { ownerA },
                ),
                scope = emptyScope,
            )
        emptyStore.accept(SharedThreadIntent.Start(basePayload()))
        val afterEmpty = emptyStore.state.value.payload
        assertEquals("empty", afterEmpty.status)
        assertFalse(afterEmpty.durableLastKnown)
        assertFalse(afterEmpty.mainLoadFailed, "a canonical answer clears the failure")
        assertTrue(afterEmpty.messages.isEmpty())
        emptyScope.cancel()
    }

    @Test
    fun accountSwitchAsksForTheCurrentOwnersPartitionAndNeverRendersThePreviousOne() = runTest {
        // Positive control: owner A's frame renders for owner A.
        val controlScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val controlReader = FakeReader(frames = mapOf(partition(ownerA) to frame("owner-a durable body")))
        val controlStore =
            SharedThreadStore(
                dataSource = dataSource(
                    storeScope = backgroundScope,
                    api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                    reader = controlReader,
                    identity = { ownerA },
                ),
                scope = controlScope,
            )
        controlStore.accept(SharedThreadIntent.Start(basePayload()))
        assertEquals(listOf("owner-a durable body"), controlStore.state.value.payload.messages.map { it.body })
        controlScope.cancel()

        // Same server, same device, owner B is now current: only B's partition is consulted, and
        // since B has no baseline the ordinary loading shell is shown — never A's frame.
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val reader = FakeReader(frames = mapOf(partition(ownerA) to frame("owner-a durable body")))
        val loadingStateApplied = CompletableDeferred<RaftThreadScreenPayload>()
        val releaseLoadingState = CompletableDeferred<Unit>()
        val store =
            SharedThreadStore(
                dataSource = dataSource(storeScope = backgroundScope, reader = reader, identity = { ownerB }),
                scope = scope,
                afterRefreshLoadingStateApplied = { payload ->
                    loadingStateApplied.complete(payload)
                    releaseLoadingState.await()
                },
            )
        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            val loadingPayload = loadingStateApplied.await()
            // Phase 2b: one read — there is no separate entry load to wait for.
            assertEquals(listOf(partition(ownerB) to "channel-1"), reader.reads)
            assertEquals("loading", loadingPayload.status)
            assertFalse(loadingPayload.durableLastKnown)
            assertTrue(loadingPayload.messages.isEmpty())
            assertEquals(ThreadAccessResolution.Loading, store.state.value.accessResolution)
        } finally {
            releaseLoadingState.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @Test
    fun noOwnerMemoryCacheAndReplyRoutesNeverConsultTheDurableReader() = runTest {
        // Auth generation 0 is the registry's "no session" sentinel: no owner ⇒ no partition ⇒ no read.
        val noOwnerScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val noOwnerReader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body")))
        val noOwnerStore =
            SharedThreadStore(
                dataSource = dataSource(storeScope = backgroundScope, reader = noOwnerReader, identity = { ownerA.copy(authGeneration = 0L) }),
                scope = noOwnerScope,
            )
        noOwnerStore.accept(SharedThreadIntent.Start(basePayload()))
        assertTrue(noOwnerReader.reads.isEmpty(), noOwnerReader.reads.toString())
        assertFalse(noOwnerStore.state.value.payload.durableLastKnown)
        noOwnerScope.cancel()

        // A memory-cached payload for the same owner wins; disk is never asked.
        val cachedScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val cachedReader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body")))
        val cachedDataSource = dataSource(
            storeScope = backgroundScope,
            api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
            reader = cachedReader,
            identity = { ownerA },
        )
        assertNotNull(cachedDataSource.readSession())
        assertTrue(cachedDataSource.cachePayload(contentPayload("memory cached body"), serverId = "server-1"))
        val cachedStore = SharedThreadStore(dataSource = cachedDataSource, scope = cachedScope)
        cachedStore.accept(SharedThreadIntent.Start(basePayload()))
        assertTrue(cachedReader.reads.isEmpty(), cachedReader.reads.toString())
        assertEquals(listOf("memory cached body"), cachedStore.state.value.payload.messages.map { it.body })
        assertFalse(cachedStore.state.value.payload.durableLastKnown)
        cachedScope.cancel()

        // A reply route never reads a top-level window (task #168 step 3: it reads its own thread
        // scope through `readReplyThread`, covered in SharedThreadStoreReplyThreadDurableTest).
        val replyScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val replyReader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body")))
        val replyStore =
            SharedThreadStore(
                dataSource = dataSource(storeScope = backgroundScope, reader = replyReader, identity = { ownerA }),
                scope = replyScope,
            )
        replyStore.accept(SharedThreadIntent.Start(replyRoute()))
        assertTrue(replyReader.reads.isEmpty(), replyReader.reads.toString())
        replyScope.cancel()
    }

    @Test
    fun standInShowsOnlyTheNewestPageOfALargeStoredScope() = runTest {
        // 45 stored facts, network first page = 30 (SharedThreadPaging.DefaultPageSize): the stand-in is
        // the newest 30 in timeline order, not the whole scope (artin, Hands 2d15915b).
        val logs = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val store =
            SharedThreadStore(
                dataSource = dataSource(
                    storeScope = backgroundScope,
                    api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                    reader = FakeReader(frames = mapOf(partition(ownerA) to largeFrame(count = 45))),
                    identity = { ownerA },
                    diagnosticsLogger = logs::add,
                ),
                scope = scope,
            )
        store.accept(SharedThreadIntent.Start(basePayload()))
        val payload = store.state.value.payload
        assertEquals("content", payload.status)
        assertTrue(payload.durableLastKnown)
        assertEquals((16..45).map { "body $it" }, payload.messages.map { it.body })
        assertTrue(
            logs.any { "outcome=frame" in it && "messages=30" in it && "stored=45" in it },
            logs.toString(),
        )
        scope.cancel()

        // Positive control: a scope within one page is shown whole.
        val smallScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val small =
            SharedThreadStore(
                dataSource = dataSource(
                    storeScope = backgroundScope,
                    api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                    reader = FakeReader(frames = mapOf(partition(ownerA) to largeFrame(count = 12))),
                    identity = { ownerA },
                ),
                scope = smallScope,
            )
        small.accept(SharedThreadIntent.Start(basePayload()))
        assertEquals((1..12).map { "body $it" }, small.state.value.payload.messages.map { it.body })
        smallScope.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun anchoredOpenWithCachedDurableMessagesStaysVisibleOnTransientDnsFailureAndRecoversOnNetworkRestored() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val repository =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Error(ScreenError(code = "network_dns_failed", retryable = true)),
                messageContextResult = DataResult.Error(ScreenError(code = "network_dns_failed", retryable = true)),
            )
        val store =
            SharedThreadStore(
                dataSource =
                    dataSource(
                        storeScope = backgroundScope,
                        api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                        reader = FakeReader(frames = mapOf(partition(ownerA) to largeFrame(count = 30))),
                        identity = { ownerA },
                        conversationRepository = repository,
                    ),
                scope = scope,
                freshness = freshness,
                freshnessNowMillis = { 1_000L },
                freshnessLiveConnectionToken = { null },
            )
        try {
            // Notification tap focused on a brand-new message not yet in the 30 cached durable messages.
            store.accept(SharedThreadIntent.Start(basePayload().copy(focusedMessageId = "m-push-31")))
            val failed = store.state.value
            assertEquals("content", failed.payload.status)
            assertEquals(30, failed.payload.messages.size)
            assertTrue(failed.payload.durableLastKnown)
            assertTrue(failed.payload.mainLoadFailed)
            assertEquals(ThreadAccessResolution.Loading, failed.accessResolution)
            assertFalse(failed.accessResolution.shouldRenderThreadAccessRetry())
            assertFalse(failed.payload.shouldRenderThreadLoadingShell(failed.timelineSlice, failed.accessResolution))
            assertEquals(OfflineStandInRecoveryAction.Refresh, offlineStandInRecoveryAction(failed.payload))

            // Network restores: store freshness observer retries the failed main load and resolves access.
            val recoveredSnapshot =
                SharedThreadStoreTest.threadSnapshot(body = "fresh push message", id = "m-push-31", seq = 31)
            repository.messageContextResult = DataResult.Content(recoveredSnapshot)
            repository.threadResult = DataResult.Content(recoveredSnapshot)
            store.setFreshnessObserver(serverId = "server-1", active = true)
            freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
            runCurrent()

            val recovered = store.state.value
            assertEquals("content", recovered.payload.status)
            assertFalse(recovered.payload.durableLastKnown)
            assertFalse(recovered.payload.mainLoadFailed)
            assertEquals(ThreadAccessResolution.Resolved, recovered.accessResolution)
            assertTrue(recovered.payload.messages.any { it.id == "m-push-31" && it.body == "fresh push message" })
        } finally {
            store.clear()
            scope.cancel()
        }
    }

    @Test
    fun coldOpenWithoutCachedMessagesStillSurfacesFullScreenErrorOnTransientFailure() = runTest {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val repository =
            SharedThreadStoreTestFakes.FakeConversationRepository(
                threadResult = DataResult.Error(ScreenError(code = "network_dns_failed", retryable = true)),
            )
        val store =
            SharedThreadStore(
                dataSource =
                    dataSource(
                        storeScope = backgroundScope,
                        api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                        reader = FakeReader(frames = emptyMap()),
                        identity = { ownerA },
                        conversationRepository = repository,
                    ),
                scope = scope,
            )
        store.accept(SharedThreadIntent.Start(basePayload()))
        val failed = store.state.value
        assertEquals("error", failed.payload.status)
        assertTrue(failed.payload.messages.isEmpty())
        assertEquals(ThreadAccessResolution.Error, failed.accessResolution)
        assertTrue(failed.accessResolution.shouldRenderThreadAccessRetry())
        scope.cancel()
    }

    @Test
    fun permanent404And403ErrorsStillFailClosedOverCachedDurableMessages() = runTest {
        // 404 / unavailable: clears durable stand-in and enters ThreadAccessResolution.Error.
        val notFoundScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val notFoundStore =
            SharedThreadStore(
                dataSource =
                    dataSource(
                        storeScope = backgroundScope,
                        api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                        reader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body"))),
                        identity = { ownerA },
                        conversationRepository =
                            SharedThreadStoreTestFakes.FakeConversationRepository(
                                threadResult = DataResult.Error(ScreenError(code = "http_404", retryable = false)),
                            ),
                    ),
                scope = notFoundScope,
            )
        notFoundStore.accept(SharedThreadIntent.Start(basePayload()))
        val notFound = notFoundStore.state.value
        assertEquals(ThreadAccessResolution.Error, notFound.accessResolution)
        assertTrue(notFound.accessResolution.shouldRenderThreadAccessRetry())
        assertFalse(notFound.payload.durableLastKnown)
        assertEquals(OfflineStandInRecoveryAction.None, offlineStandInRecoveryAction(notFound.payload))
        notFoundScope.cancel()

        // 403 / NoPermission: clears durable stand-in and enters ThreadAccessResolution.NoPermission.
        val forbiddenScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val forbiddenStore =
            SharedThreadStore(
                dataSource =
                    dataSource(
                        storeScope = backgroundScope,
                        api = SharedThreadStoreTest.FakeThreadApi(failChannelMessages = true),
                        reader = FakeReader(frames = mapOf(partition(ownerA) to frame("durable body"))),
                        identity = { ownerA },
                        conversationRepository =
                            SharedThreadStoreTestFakes.FakeConversationRepository(
                                threadResult = DataResult.NoPermission(PermissionBlocker(code = "thread_forbidden")),
                            ),
                    ),
                scope = forbiddenScope,
            )
        forbiddenStore.accept(SharedThreadIntent.Start(basePayload()))
        val forbidden = forbiddenStore.state.value
        assertEquals(ThreadAccessResolution.NoPermission, forbidden.accessResolution)
        assertEquals("no_permission", forbidden.payload.status)
        assertTrue(forbidden.payload.messages.isEmpty())
        assertFalse(forbidden.payload.durableLastKnown)
        forbiddenScope.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun durableFirstFrameEmitsImmediatelyBeforeAsyncCardAndInlineReplyEnrichmentAndPreservesRealtimeMutations() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val childThreadId = "thread-v2-1"
        val parentScope = SyncScopeKey(partition(ownerA), "channel-1", "channel")
        val offscreenChildThreadId = "thread-v2-1"
        val visibleChildThreadId = "thread-v2-20"
        val parentScope = SyncScopeKey(partition(ownerA), "channel-1", "channel")
        val offscreenChildScope = SyncScopeKey(partition(ownerA), offscreenChildThreadId, "thread")
        val visibleChildScope = SyncScopeKey(partition(ownerA), visibleChildThreadId, "thread")
        val durableEnvelopes =
            (20 downTo 1).map { index ->
                val childScopeRef =
                    when (index) {
                        1 -> ReplyScopeRefV2(serverId = "server-1", scopeId = offscreenChildThreadId)
                        20 -> ReplyScopeRefV2(serverId = "server-1", scopeId = visibleChildThreadId)
                        else -> null
                    }
                CanonicalMessageEnvelopeV2(
                    fact =
                        CanonicalMessageNodeV2(
                            id = "v2-$index",
                            seq = index.toLong(),
                            senderType = "user",
                            senderId = "u-a",
                            content = "durable body $index",
                            messageType = "chat",
                            createdAt = "2026-05-19T16:00:${index.toString().padStart(2, '0')}Z",
                            senderName = "Owner A",
                            replyCount = if (childScopeRef != null) 1 else 0,
                        ),
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                    childReplyScope = childScopeRef,
                )
            }
        val durableFrame =
            ThreadDurableLastKnownFrame(
                scope = parentScope,
                envelopes = durableEnvelopes,
                cursor = PersistedCursor(20, 1, 20, hasLoadedOldest = true, epoch = "epoch-v2"),
            )
        val offscreenReplyEnrichStarted = CompletableDeferred<Unit>()
        val releaseOffscreenReplyEnrich = CompletableDeferred<Unit>()
        val offscreenCardPrewarmStarted = CompletableDeferred<Unit>()
        val releaseOffscreenCardPrewarm = CompletableDeferred<Unit>()
        var visibleCardPrewarmCount = 0
        val firstFrameCommitted = CompletableDeferred<RaftThreadScreenPayload>()
        val releaseNetworkFetch = CompletableDeferred<Unit>()
        val reader =
            FakeReader(
                frames = mapOf(partition(ownerA) to durableFrame),
                previewsByScope =
                    mapOf(
                        offscreenChildScope to
                            listOf(
                                MessagePreviewRecord(
                                    id = "reply-preview-1",
                                    content = "durable offscreen child reply",
                                    senderId = "u-b",
                                    senderName = "Owner B",
                                    senderType = "user",
                                    createdAt = "2026-05-19T16:01:00Z",
                                    source = MessagePreviewSource.ChannelReplySummary,
                                    writtenAtMs = 10_000L,
                                )
                            ),
                        visibleChildScope to
                            listOf(
                                MessagePreviewRecord(
                                    id = "reply-preview-20",
                                    content = "durable visible child reply",
                                    senderId = "u-b",
                                    senderName = "Owner B",
                                    senderType = "user",
                                    createdAt = "2026-05-19T16:01:20Z",
                                    source = MessagePreviewSource.ChannelReplySummary,
                                    writtenAtMs = 10_020L,
                                )
                            ),
                    ),
                onReadPreviewsForScope = { previewScope ->
                    if (previewScope == offscreenChildScope) {
                        offscreenReplyEnrichStarted.complete(Unit)
                        releaseOffscreenReplyEnrich.await()
                    }
                },
            )
        val dataSource =
            dataSource(
                storeScope = backgroundScope,
                reader = reader,
                identity = { ownerA },
                unifiedMessageStoreEnabled = true,
                prewarmDurableMessageCards = { _, slice ->
                    if (slice.messages.any { it.id == "v2-20" }) {
                        visibleCardPrewarmCount += 1
                    }
                    if (slice.messages.any { it.id == "v2-1" }) {
                        offscreenCardPrewarmStarted.complete(Unit)
                        releaseOffscreenCardPrewarm.await()
                    }
                },
            )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                afterRefreshLoadingStateApplied = { payload ->
                    firstFrameCommitted.complete(payload)
                    releaseNetworkFetch.await()
                },
            )

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            val firstFrame = firstFrameCommitted.await()

            // Visible bottom-viewport rows (v2-5..v2-20) ALREADY carry prewarmed cards and inline replies on frame 0
            // (zero post-paint height jump), while older offscreen rows above the fold (v2-1..v2-4) enrich in the background.
            assertEquals("content", firstFrame.status)
            assertTrue(firstFrame.durableLastKnown)
            assertEquals(20, firstFrame.messages.size)
            assertEquals(1, visibleCardPrewarmCount)
            val visibleTailRow = firstFrame.messages.last()
            assertEquals("v2-20", visibleTailRow.id)
            assertEquals(
                listOf("durable visible child reply"),
                assertNotNull(visibleTailRow.inlineReplies).replies.map { it.content },
            )
            assertNull(firstFrame.messages.first { it.id == "v2-1" }.inlineReplies)
            assertTrue(offscreenCardPrewarmStarted.isCompleted)
            assertTrue(offscreenReplyEnrichStarted.isCompleted)
            assertFalse(releaseOffscreenCardPrewarm.isCompleted)
            assertFalse(releaseOffscreenReplyEnrich.isCompleted)

            // An intervening realtime edit on v2-1 and a new tail message arrive before offscreen enrichment completes.
            val author =
                MemberProfile(
                    id = MemberId("u-a"),
                    displayName = "Owner A",
                    handle = "owner-a",
                    kind = MemberKind.Human,
                )
            store.dispatch(
                SharedThreadIntent.ApplyRealtimeEvent(
                    MessageUpdated(
                        message =
                            Message(
                                id = MessageId("v2-1"),
                                threadId = ThreadId("channel-1"),
                                channelId = ChannelId("channel-1"),
                                threadChannelId = ChannelId(offscreenChildThreadId),
                                seq = 1L,
                                author = author,
                                timestampLabel = "2026-05-19T16:00:01Z",
                                body = "realtime edited parent body",
                                replyCount = 1,
                                updatedAtLabel = "2026-05-19T16:02:00Z",
                            )
                    )
                )
            )
            store.dispatch(
                SharedThreadIntent.ApplyRealtimeEvent(
                    MessageNew(
                        message =
                            Message(
                                id = MessageId("rt-new-21"),
                                threadId = ThreadId("channel-1"),
                                channelId = ChannelId("channel-1"),
                                seq = 21L,
                                author = author,
                                timestampLabel = "2026-05-19T16:02:30Z",
                                body = "realtime tail message",
                            )
                    )
                )
            )
            runCurrent()

            // Release async offscreen card prewarm + reply enrichment: inline replies patch in place without
            // clobbering the newer realtime body edit or appended message.
            releaseOffscreenCardPrewarm.complete(Unit)
            releaseOffscreenReplyEnrich.complete(Unit)
            runCurrent()

            val enrichedPayload = store.state.value.payload
            assertEquals("rt-new-21", enrichedPayload.messages.last().id)
            val parentRow = enrichedPayload.messages.first { it.id == "v2-1" }
            assertEquals("realtime edited parent body", parentRow.body)
            val inlineReplies = assertNotNull(parentRow.inlineReplies)
            assertEquals(listOf("durable offscreen child reply"), inlineReplies.replies.map { it.content })
        } finally {
            releaseOffscreenCardPrewarm.complete(Unit)
            releaseOffscreenReplyEnrich.complete(Unit)
            releaseNetworkFetch.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun routeSwitchCancelsAndFencesInFlightDurableFirstFrameEnrichment() = runTest {
        val scopeJob = SupervisorJob()
        val scope = CoroutineScope(scopeJob + UnconfinedTestDispatcher(testScheduler))
        val childThreadId = "thread-v2-1"
        val channel1Frame =
            ThreadDurableLastKnownFrame(
                scope = SyncScopeKey(partition(ownerA), "channel-1", "channel"),
                envelopes =
                    (20 downTo 1).map { index ->
                        CanonicalMessageEnvelopeV2(
                            fact =
                                CanonicalMessageNodeV2(
                                    id = if (index == 1) "shared-msg-id" else "ch1-$index",
                                    seq = index.toLong(),
                                    senderType = "user",
                                    senderId = "u-a",
                                    content = "channel-1 row $index",
                                    messageType = "chat",
                                    createdAt = "2026-05-19T16:00:${index.toString().padStart(2, '0')}Z",
                                    senderName = "Owner A",
                                    replyCount = if (index == 1) 1 else 0,
                                ),
                            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                            childReplyScope = if (index == 1) ReplyScopeRefV2(serverId = "server-1", scopeId = childThreadId) else null,
                        )
                    },
                cursor = PersistedCursor(20, 1, 20, hasLoadedOldest = true, epoch = "epoch-v2"),
            )
        val channel2Frame =
            ThreadDurableLastKnownFrame(
                scope = SyncScopeKey(partition(ownerA), "channel-2", "channel"),
                envelopes =
                    listOf(
                        CanonicalMessageEnvelopeV2(
                            fact =
                                CanonicalMessageNodeV2(
                                    id = "shared-msg-id",
                                    seq = 1,
                                    senderType = "user",
                                    senderId = "u-a",
                                    content = "channel-2 clean row",
                                    messageType = "chat",
                                    createdAt = "2026-05-19T16:05:00Z",
                                    senderName = "Owner A",
                                ),
                            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-2")),
                        )
                    ),
                cursor = PersistedCursor(1, 1, 1, hasLoadedOldest = true, epoch = "epoch-v2"),
            )
        val replyEnrichStarted = CompletableDeferred<Unit>()
        val releaseReplyEnrich = CompletableDeferred<Unit>()
        val releaseNetworkFetch = CompletableDeferred<Unit>()
        val reader =
            FakeReader(
                framesByChannel =
                    mapOf(
                        (partition(ownerA) to "channel-1") to channel1Frame,
                        (partition(ownerA) to "channel-2") to channel2Frame,
                    ),
                previewsByScope =
                    mapOf(
                        SyncScopeKey(partition(ownerA), childThreadId, "thread") to
                            listOf(
                                MessagePreviewRecord(
                                    id = "stale-reply-1",
                                    content = "channel-1 stale reply",
                                    senderId = "u-b",
                                    senderName = "Owner B",
                                    senderType = "user",
                                    createdAt = "2026-05-19T16:01:00Z",
                                    source = MessagePreviewSource.ChannelReplySummary,
                                    writtenAtMs = 10_000L,
                                )
                            )
                    ),
                onReadPreviews = {
                    replyEnrichStarted.complete(Unit)
                    releaseReplyEnrich.await()
                },
            )
        val store =
            SharedThreadStore(
                dataSource =
                    dataSource(
                        storeScope = backgroundScope,
                        reader = reader,
                        identity = { ownerA },
                        unifiedMessageStoreEnabled = true,
                    ),
                scope = scope,
                afterRefreshLoadingStateApplied = { releaseNetworkFetch.await() },
            )

        try {
            store.dispatch(SharedThreadIntent.Start(basePayload()))
            replyEnrichStarted.await()

            // Switch to channel-2 while channel-1's durable enrichment is still suspended.
            val channel2Route =
                basePayload().copy(
                    instanceId = "shared-shell-thread-channel-2",
                    title = "random",
                    sourceThreadId = "channel-2",
                )
            store.dispatch(SharedThreadIntent.Start(channel2Route))
            releaseReplyEnrich.complete(Unit)
            runCurrent()

            val currentPayload = store.state.value.payload
            assertEquals("channel-2", currentPayload.sourceThreadId)
            assertEquals(listOf("channel-2 clean row"), currentPayload.messages.map { it.body })
            assertNull(
                currentPayload.messages.single().inlineReplies,
                "stale channel-1 enrichment must never patch channel-2 messages",
            )
        } finally {
            releaseReplyEnrich.complete(Unit)
            releaseNetworkFetch.complete(Unit)
            scopeJob.cancelAndJoin()
        }
    }

    private class FakeReader(
        private val frames: Map<DurablePartitionKey, ThreadDurableLastKnownFrame> = emptyMap(),
        private val framesByChannel: Map<Pair<DurablePartitionKey, SyncScopeId>, ThreadDurableLastKnownFrame> = emptyMap(),
        private val previewsByScope: Map<SyncScopeKey, List<MessagePreviewRecord>> = emptyMap(),
        private val onReadPreviews: (suspend () -> Unit)? = null,
        private val onReadPreviewsForScope: (suspend (SyncScopeKey) -> Unit)? = null,
    ) : ThreadDurableLastKnownReader {
        val reads = mutableListOf<Pair<DurablePartitionKey, SyncScopeId>>()
        private var parkRead = false
        var readStarted = CompletableDeferred<Unit>()
            private set
        var releaseRead = CompletableDeferred<Unit>()
            private set

        override suspend fun read(partition: DurablePartitionKey, channelId: SyncScopeId): ThreadDurableLastKnownFrame? {
            reads += partition to channelId
            if (parkRead) {
                parkRead = false
                readStarted.complete(Unit)
                releaseRead.await()
            }
            framesByChannel[partition to channelId]?.let { return it }
            val frame = frames[partition] ?: return null
            return frame.takeIf { it.scope.scopeId == channelId }
        }

        override suspend fun readPreviews(
            scope: SyncScopeKey,
            unifiedMessageStoreEnabled: Boolean,
        ): List<MessagePreviewRecord> {
            if (!unifiedMessageStoreEnabled) return emptyList()
            onReadPreviews?.invoke()
            onReadPreviewsForScope?.invoke(scope)
            return previewsByScope[scope].orEmpty()
        }
    }

    private fun dataSource(
        storeScope: CoroutineScope,
        api: SharedThreadStoreTest.FakeThreadApi = SharedThreadStoreTest.FakeThreadApi(),
        reader: ThreadDurableLastKnownReader,
        identity: () -> ThreadReplyCacheIdentitySnapshot,
        diagnosticsLogger: (String) -> Unit = {},
        serverMembersStore: SharedServerMembersStore? = null,
        conversationRepository: ConversationRepository? = null,
        unifiedMessageStoreEnabled: Boolean = false,
        prewarmDurableMessageCards: (suspend (ReplyCacheProvenance, RaftThreadScreenPayload) -> Unit)? = null,
    ): SharedThreadDataSource =
        SharedThreadDataSource(
            threadParseDispatcher = storeScope.testDispatcher(),
            durableDbDispatcher = storeScope.testDispatcher(),
            messageStore = SharedThreadMessageStore(scope = storeScope),
            payloadStore = SharedThreadPayloadStore(scope = storeScope),
            networkApi = api,
            sessionStore = InMemoryRaftAuthSessionStore(identity().session),
            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            replyCacheIdentityAuthority = { identity() },
            durableLastKnownReader = reader,
            diagnosticsLogger = diagnosticsLogger,
            serverMembersStore = serverMembersStore,
            conversationRepository = conversationRepository,
            isUnifiedMessageStoreEnabled = { unifiedMessageStoreEnabled },
            prewarmDurableMessageCards = prewarmDurableMessageCards,
        )

    private fun partition(identity: ThreadReplyCacheIdentitySnapshot): DurablePartitionKey =
        DurablePartitionKey(
            serverId = identity.serverId,
            principalId = identity.principalId,
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            environmentId = identity.environmentId,
        )

    /** Facts seq 1..[count], stored newest-first so the stand-in must order and trim by seq itself. */
    private fun largeFrame(count: Int): ThreadDurableLastKnownFrame =
        ThreadDurableLastKnownFrame(
            scope = SyncScopeKey(partition(ownerA), "channel-1", "channel"),
            envelopes = (count downTo 1).map { index ->
                CanonicalMessageEnvelopeV2(
                    fact = CanonicalMessageNodeV2(
                        id = "v2-$index",
                        seq = index.toLong(),
                        senderType = "user",
                        senderId = "u-a",
                        content = "body $index",
                        messageType = "chat",
                        createdAt = "2026-05-19T16:${(index / 60).toString().padStart(2, '0')}:${(index % 60).toString().padStart(2, '0')}Z",
                        senderName = "Owner A",
                    ),
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                )
            },
            cursor = PersistedCursor(count.toLong(), 1, count.toLong(), hasLoadedOldest = true, epoch = "epoch-v2"),
        )

    private fun frame(
        body: String,
        scopeKind: String = "channel",
        actionMetadata: CanonicalActionMetadataV2? = null,
    ): ThreadDurableLastKnownFrame {
        val scope = SyncScopeKey(partition(ownerA), "channel-1", scopeKind)
        return ThreadDurableLastKnownFrame(
            scope = scope,
            envelopes = listOf(
                CanonicalMessageEnvelopeV2(
                    fact = CanonicalMessageNodeV2(
                        id = "v2-1",
                        seq = 5,
                        senderType = "user",
                        senderId = "u-a",
                        content = body,
                        messageType = "chat",
                        createdAt = "2026-05-19T16:00:00Z",
                        senderName = "Owner A",
                        actionMetadata = actionMetadata,
                    ),
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                ),
            ),
            cursor = PersistedCursor(5, 5, 5, hasLoadedOldest = true, epoch = "epoch-v2"),
        )
    }

    private val ownerA =
        ThreadReplyCacheIdentitySnapshot(
            session = session("u-a", "Owner A"),
            environmentId = TestThreadEnvironmentId,
            principalId = "u-a",
            serverId = "server-1",
            authGeneration = 1L,
            selectionGeneration = 1L,
        )

    private val ownerB =
        ThreadReplyCacheIdentitySnapshot(
            session = session("u-b", "Owner B"),
            environmentId = TestThreadEnvironmentId,
            principalId = "u-b",
            serverId = "server-1",
            authGeneration = 2L,
            selectionGeneration = 1L,
        )

    private fun session(userId: String, name: String): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = userId, email = "$userId@example.test", displayName = name),
            accessToken = "access-$userId",
            refreshToken = "refresh-$userId",
            selectedServerId = "server-1",
        )

    private fun basePayload(): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = "shared-shell-thread-channel-1",
            title = "general",
            sourceThreadId = "channel-1",
            status = "loading",
            canSend = true,
        )

    private fun replyRoute(): RaftThreadScreenPayload =
        basePayload().copy(
            surfaceKind = RaftThreadSurfaceKind.ReplyThread,
            sourceThreadId = "thread-parent-1",
            streamChannelId = "thread-parent-1",
            parentChannelId = "channel-1",
            parentMessageId = "parent-1",
            originParentMessageId = "parent-1",
            originStatus = "loading",
        )

    private fun contentPayload(body: String): RaftThreadScreenPayload =
        buildSharedThreadPayloadFromMessagesPage(
            basePayload = basePayload(),
            page = ThreadMessagesPage(
                messages = listOf(
                    WireMessage(
                        id = "m1",
                        channelId = "channel-1",
                        senderType = "user",
                        senderId = "u-a",
                        senderName = "Owner A",
                        messageType = "chat",
                        content = body,
                    ),
                ),
                canLoadMoreBefore = false,
                canLoadMoreAfter = null,
            ),
            session = ownerA.session,
        )
}
