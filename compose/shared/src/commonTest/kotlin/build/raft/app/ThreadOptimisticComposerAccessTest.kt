package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.cachePayloadForTest
import build.raft.app.SharedThreadStoreTestFixtures.contentPayload
import build.raft.app.SharedThreadStoreTestFixtures.contentPayloadForRoute
import build.raft.app.SharedThreadStoreTestFixtures.joinedHomeSnapshot
import build.raft.app.SharedThreadStoreTestFixtures.unjoinedHomeSnapshot
import build.raft.app.data.ChannelSnapshot
import build.raft.app.data.DataResult
import build.raft.app.data.HomeSnapshotLookup
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.TaskConversationChannelRef
import build.raft.app.data.authSessionFixture
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.thread.ConversationAccessCandidate
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ReplyParentAuthorityStatus
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadState
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadAccessResolution
import build.raft.app.thread.ThreadMessageDeliveryFailed
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.acceptsInitialConversationAccessCandidate
import build.raft.app.thread.allowsOptimisticSendWhileAccessLoading
import build.raft.app.thread.canAdmitLocalSend
import build.raft.app.thread.canDeferOptimisticSendWhileAccessLoading
import build.raft.app.thread.captureThreadLocalSendAuthority
import build.raft.app.thread.composerSendTargetChannelId
import build.raft.app.thread.dispatch
import build.raft.app.thread.ensureThreadComposerDraftStarted
import build.raft.app.thread.optimisticComposerChannelId
import build.raft.app.thread.resolveInitialReplyParentAccessSeed
import build.raft.app.thread.resolveKnownReplyParentAccess
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.threadComposerDraftKey
import build.raft.app.thread.threadComposerEditorReadyToMount
import build.raft.app.thread.threadShowsOptimisticComposer
import build.raft.app.thread.toRenderSlice
import build.raft.app.threadComposerDraftKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Verifies the 1.29.0 optimistic first-frame composer invariants (dm:@artin:#164):
 * - Immediate 0ms positive Home lookup does not block on an in-flight Home refresh
 *   (`homeRealtimeDirty` / `awaitSnapshotLookupFor`), while non-authoritative negative snapshots
 *   still fall through to authoritative resolution.
 * - Positive `ApplyParentDirectoryHint` during `Loading` unlocks ReplyThreads immediately instead
 *   of deferring behind `canonicalAccessResolved && initialHomeAccessLookupComplete`, without
 *   bypassing canonical `NoPermission` or letting a timed-out lookup clobber `Writable`.
 * - `threadShowsOptimisticComposer`, `optimisticComposerChannelId`, and synchronous
 *   `ensureThreadComposerDraftStarted` gates behave accurately across all surfaces.
 */
class ThreadOptimisticComposerAccessTest {
    @Test
    fun replyThreadWithRefreshingNonAuthoritativeHomeSnapshotResolvesPositiveParentImmediately() = runTest {
        // Reproduces artin's 52bdd7b9 scenario on slow VPN: homeRealtimeDirty=true leaves
        // awaitSnapshotLookupFor blocked on loadJob.join(), while snapshotLookupFor already has
        // a positive joined+canSend row for the parent channel.
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val route = replyThreadInitialAccessPayload()
        val positiveNonAuthoritativeHome =
            HomeSnapshotLookup(
                snapshot = replyThreadAccessHomeSnapshot(joined = true, canSend = true),
                authoritative = false,
            )
        val neverCompletingHomeAwait = CompletableDeferred<HomeSnapshotLookup?>()
        val releaseCanonicalReply = CompletableDeferred<Unit>()
        val channelRepository = FakeChannelRepository()
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = ReplyThreadAccessNetworkApi,
                sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository =
                    ReplyThreadAccessConversationRepositoryRecorder(
                        replyResult = DataResult.Content(replyThreadAccessSnapshot(body = "network reply")),
                        releaseReply = releaseCanonicalReply,
                    ),
                homeSnapshotLookupProvider = { neverCompletingHomeAwait.await() },
                immediateHomeSnapshotLookupProvider = { positiveNonAuthoritativeHome },
                channelRepository = channelRepository,
            )
        dataSource.cachePayloadForTest(
            contentPayloadForRoute(route, "cached reply", channelId = "thread-m1").copy(
                joined = false,
                canSend = false,
                composer = route.composer.copy(enabled = false),
            )
        )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.dispatch(SharedThreadIntent.Start(route))
        advanceTimeBy(100)
        runCurrent()

        val state = store.state.value
        assertEquals(ThreadAccessResolution.Resolved, state.accessResolution, "state=$state")
        assertEquals(ReplyParentAuthorityStatus.Writable, state.replyParentAuthority, "state=$state")
        assertTrue(state.writeActionsEnabled, "state=$state")
        assertTrue(state.payload.joined, "state=$state")
        assertTrue(state.payload.canSend, "state=$state")
        assertTrue(state.payload.composer.enabled, "state=$state")
        assertFalse(state.canonicalAccessResolved, "canonical reply fetch is still in flight; state=$state")
        assertEquals(0, channelRepository.channelsCalls, "must not hit GET /channels when immediate positive row exists")
        scope.cancel()
    }

    @Test
    fun replyThreadWithNonAuthoritativeNegativeImmediateSnapshotStillFallsThroughToAuthoritativeLookup() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val route = replyThreadInitialAccessPayload()
        val staleUnjoined =
            HomeSnapshotLookup(
                snapshot = replyThreadAccessHomeSnapshot(joined = false, canSend = false),
                authoritative = false,
            )
        val liveJoined = replyThreadAccessHomeSnapshot(joined = true, canSend = true)
        var channelLookupCount = 0
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = ReplyThreadAccessNetworkApi,
                sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository =
                    ReplyThreadAccessConversationRepositoryRecorder(
                        replyResult = DataResult.Content(replyThreadAccessSnapshot(body = "live reply")),
                    ),
                homeSnapshotLookupProvider = { staleUnjoined },
                immediateHomeSnapshotLookupProvider = { staleUnjoined },
                channelRepository =
                    FakeChannelRepository(
                        channelsResult = {
                            channelLookupCount += 1
                            DataResult.Content(
                                ChannelSnapshot(
                                    server = liveJoined.server,
                                    channels = liveJoined.channels,
                                )
                            )
                        },
                        homeResult = { DataResult.Content(liveJoined) },
                    ),
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)

        store.dispatch(SharedThreadIntent.Start(route))
        advanceTimeBy(1_500)
        runCurrent()

        val state = store.state.value
        assertEquals(1, channelLookupCount, "stale non-authoritative unjoined row must fall through; state=$state")
        assertEquals(ReplyParentAuthorityStatus.Writable, state.replyParentAuthority, "state=$state")
        assertTrue(state.payload.joined, "state=$state")
        assertTrue(state.payload.canSend, "state=$state")
        assertTrue(state.writeActionsEnabled, "state=$state")
        scope.cancel()
    }

    @Test
    fun channelAndTaskConversationResolvePositiveAccessImmediatelyWhileHomeRefreshIsInFlight() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val neverCompletingHomeAwait = CompletableDeferred<HomeSnapshotLookup?>()
        val positiveNonAuthoritativeHome =
            HomeSnapshotLookup(snapshot = joinedHomeSnapshot(), authoritative = false)

        // 1. Channel route with cached content resolves without awaiting the hung Home refresh.
        val channelRepo =
            FakeConversationRepository(
                threadResult = DataResult.Content(threadSnapshot(body = "network body", conversation = conversationSummary().copy(joined = true)))
            ).apply {
                getThreadStarted = CompletableDeferred()
                releaseGetThread = CompletableDeferred()
            }
        val channelDataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = channelRepo,
                homeSnapshotLookupProvider = { neverCompletingHomeAwait.await() },
                immediateHomeSnapshotLookupProvider = { positiveNonAuthoritativeHome },
            )
        channelDataSource.cachePayloadForTest(contentPayload("cached channel").copy(joined = true, canSend = true))
        val channelStore = SharedThreadStore(dataSource = channelDataSource, scope = scope)
        channelStore.dispatch(SharedThreadIntent.Start(basePayload()))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(ThreadAccessResolution.Resolved, channelStore.state.value.accessResolution)
        assertTrue(channelStore.state.value.writeActionsEnabled)
        assertFalse(channelStore.state.value.canonicalAccessResolved)

        // 2. Task conversation resolves via immediate parent row without blocking on Home loadJob.
        val taskConversationId = "task-conv-93a91131"
        val taskRoute =
            basePayload().copy(
                instanceId = "shared-shell-thread-$taskConversationId",
                sourceThreadId = taskConversationId,
                streamChannelId = taskConversationId,
                channelKind = RaftTaskConversationChannelKind,
            )
        val taskRepo =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = taskConversationId,
                            body = "network task",
                            conversation = conversationSummary(taskConversationId).copy(
                                kind = ConversationKind.Task,
                                channelType = RaftTaskConversationChannelKind,
                                joined = true,
                            ),
                        )
                    )
            ).apply {
                getThreadStarted = CompletableDeferred()
                releaseGetThread = CompletableDeferred()
                taskConversationRefs =
                    mapOf(
                        ChannelId(taskConversationId) to
                            TaskConversationChannelRef(
                                conversationChannelId = ChannelId(taskConversationId),
                                parentChannelId = ChannelId("channel-1"),
                                taskId = TaskId("task-93a9"),
                            )
                    )
            }
        val taskDataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(failChannelMessages = true),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = taskRepo,
                homeSnapshotLookupProvider = { neverCompletingHomeAwait.await() },
                immediateHomeSnapshotLookupProvider = { positiveNonAuthoritativeHome },
            )
        taskDataSource.cachePayloadForTest(contentPayloadForRoute(taskRoute, "durable task body"))
        val taskStore = SharedThreadStore(dataSource = taskDataSource, scope = scope)
        taskStore.dispatch(SharedThreadIntent.Start(taskRoute))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(ThreadAccessResolution.Resolved, taskStore.state.value.accessResolution)
        assertTrue(taskStore.state.value.writeActionsEnabled)
        assertTrue(taskStore.state.value.payload.composer.enabled)
        assertFalse(taskStore.state.value.canonicalAccessResolved)

        scope.cancel()
    }

    @Test
    fun positiveParentDirectoryHintDuringLoadingUnlocksReplyThreadImmediatelyAndRespectsCanonicalNoPermission() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val route = replyThreadInitialAccessPayload()
        val lookupDeadline = CompletableDeferred<Unit>()
        val neverCompleteChannels = CompletableDeferred<DataResult<ChannelSnapshot>>()
        val releaseCanonicalReply = CompletableDeferred<Unit>()
        val diagnostics = mutableListOf<String>()
        val conversationRepository =
            ReplyThreadAccessConversationRepositoryRecorder(
                replyResult = DataResult.NoPermission(PermissionBlocker(code = "thread_forbidden")),
                releaseReply = releaseCanonicalReply,
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = ReplyThreadAccessNetworkApi,
                sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = conversationRepository,
                channelRepository = FakeChannelRepository(channelsResult = { neverCompleteChannels.await() }),
            )
        dataSource.cachePayloadForTest(
            contentPayloadForRoute(route, "cached reply", channelId = "thread-m1").copy(
                joined = false,
                canSend = false,
                composer = route.composer.copy(enabled = false),
            )
        )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                diagnosticsLogger = { diagnostics.add(it) },
                initialAccessLookupDeadline = { lookupDeadline.await() },
            )

        store.dispatch(SharedThreadIntent.Start(route))
        advanceTimeBy(50)
        runCurrent()
        assertEquals(ThreadAccessResolution.Loading, store.state.value.accessResolution)
        assertFalse(store.state.value.writeActionsEnabled)

        // Dispatch a positive parent directory hint while still Loading (canonical & initial lookup
        // both unfinished). Must apply immediately instead of deferring!
        store.dispatch(
            SharedThreadIntent.ApplyParentDirectoryHint(
                parentChannelId = "channel-1",
                parentMessageId = "m1",
                present = true,
                joined = true,
                canSend = true,
                authoritative = false,
            )
        )
        runCurrent()

        val unlocked = store.state.value
        assertEquals(ThreadAccessResolution.Resolved, unlocked.accessResolution, "state=$unlocked")
        assertEquals(ReplyParentAuthorityStatus.Writable, unlocked.replyParentAuthority, "state=$unlocked")
        assertTrue(unlocked.writeActionsEnabled, "state=$unlocked")
        assertTrue(unlocked.payload.joined, "state=$unlocked")
        assertTrue(unlocked.payload.canSend, "state=$unlocked")
        assertTrue(unlocked.payload.composer.enabled, "state=$unlocked")
        assertFalse(unlocked.canonicalAccessResolved, "canonical refresh has not landed yet; state=$unlocked")
        assertFalse(
            diagnostics.any { it.startsWith("thread_parent_authority_hint_deferred") },
            "positive hint must not be deferred; diagnostics=$diagnostics",
        )

        // Even if the slow initial home lookup later times out (null), it must NOT clobber Writable.
        lookupDeadline.complete(Unit)
        runCurrent()
        assertEquals(ReplyParentAuthorityStatus.Writable, store.state.value.replyParentAuthority)
        assertTrue(store.state.value.writeActionsEnabled)

        // A later canonical NoPermission must still fail closed and revoke write access.
        releaseCanonicalReply.complete(Unit)
        advanceTimeBy(50)
        runCurrent()
        val revoked = store.state.value
        assertEquals(ThreadAccessResolution.NoPermission, revoked.accessResolution, "state=$revoked")
        assertFalse(revoked.writeActionsEnabled, "state=$revoked")
        assertFalse(revoked.payload.joined, "state=$revoked")
        assertFalse(revoked.payload.canSend, "state=$revoked")
        assertFalse(revoked.payload.composer.enabled, "state=$revoked")
        scope.cancel()
    }

    @Test
    fun threadShowsOptimisticComposerGateMatrixAndOptimisticChannelId() {
        // Positive cases: Channel, DM, TaskConversation, and ReplyThread while Loading.
        assertTrue(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
            )
        )
        assertTrue(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "loading",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
            )
        )
        assertTrue(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                joined = false,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
                replyParentAuthority = ReplyParentAuthorityStatus.Resolving,
            )
        )

        // Blockers: must suppress optimistic composer.
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Error,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
            )
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.NoPermission,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
            )
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "error",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
            )
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "loading",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = false,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
            ),
            "known unjoined channel must not flash optimistic composer",
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                joined = false,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
                replyParentAuthority = ReplyParentAuthorityStatus.Denied,
            ),
            "reply thread with Denied parent must not show optimistic composer",
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "tasks",
                composerLocked = false,
            )
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = true,
            )
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
                channelArchived = true,
            )
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
                externalFrozen = true,
            )
        )
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                joined = true,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
                loungeFooterActive = true,
            )
        )

        // Optimistic channel id resolution across cold surfaces.
        val coldChannel = RaftThreadScreenPayload(status = "loading", sourceThreadId = "c1", streamChannelId = "c1")
        assertEquals("c1", coldChannel.optimisticComposerChannelId())
        val coldReplyWithStream =
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "thread-m1",
                streamChannelId = "thread-m1",
                parentChannelId = "c1",
                parentMessageId = "m1",
            )
        assertEquals("thread-m1", coldReplyWithStream.optimisticComposerChannelId())
        val coldBrandNewReply =
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                parentChannelId = "c1",
                parentMessageId = "m1",
            )
        assertEquals("c1", coldBrandNewReply.optimisticComposerChannelId())
        assertNull(RaftThreadScreenPayload(status = "loading").optimisticComposerChannelId())
    }

    @Test
    fun ensureThreadComposerDraftStartedSeedsSynchronouslyAndPreservesTypedDraftOnRecomposition() {
        val persistence = SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
        val persistSlice = SharedThreadComposerDraftPersistSlice(persistence)
        val viewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
        val composer = RaftThreadComposerPayload(instanceId = "composer-c1")
        val draftKey = ThreadComposerSurface(channelId = "c1").threadComposerDraftKey()

        assertFalse(
            threadComposerEditorReadyToMount(
                composerInstanceId = composer.instanceId,
                expectedDraftKey = draftKey,
                draftState = viewModel.state.value,
            )
        )

        ensureThreadComposerDraftStarted(viewModel, composer, draftKey)
        assertTrue(
            threadComposerEditorReadyToMount(
                composerInstanceId = composer.instanceId,
                expectedDraftKey = draftKey,
                draftState = viewModel.state.value,
            ),
            "synchronous seed must make the editor ready on Frame 1",
        )

        // Typing updates the draft; repeated ensureThreadComposerDraftStarted for the same session
        // must be a no-op and never wipe typed text.
        viewModel.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "in progress"))
        ensureThreadComposerDraftStarted(viewModel, composer, draftKey)
        assertEquals("in progress", viewModel.state.value.seedText)
    }

    @Test
    fun optimisticSendWhileLoadingAdmitsKnownSendTargetAndDefersOnlyWhenStreamIdMissing() {
        val knownReplyPayload =
            replyThreadInitialAccessPayload().copy(
                status = "content",
                joined = false,
                canSend = false,
            )
        val loadingKnownReply =
            SharedThreadState(
                payload = knownReplyPayload,
                accessResolution = ThreadAccessResolution.Loading,
                replyParentAuthority = ReplyParentAuthorityStatus.Resolving,
                writeActionsEnabled = false,
            )
        assertTrue(loadingKnownReply.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1"))
        assertTrue(loadingKnownReply.canAdmitLocalSend())
        assertFalse(
            loadingKnownReply.allowsOptimisticSendWhileAccessLoading(sendChannelId = "channel-1"),
            "must refuse mismatched parent channel id for reply thread",
        )
        assertFalse(loadingKnownReply.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1", limitLocked = true))
        assertFalse(loadingKnownReply.canAdmitLocalSend(limitLocked = true))

        // Early positive parent hint while still Loading remains directly sendable.
        val writableHintReply = loadingKnownReply.copy(replyParentAuthority = ReplyParentAuthorityStatus.Writable)
        assertTrue(writableHintReply.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1"))
        assertTrue(writableHintReply.canAdmitLocalSend())

        // Brand-new reply thread with no server streamChannelId yet: cannot send directly (must not
        // post to parentChannelId), but CAN defer until the stream channel id resolves.
        val brandNewReply =
            SharedThreadState(
                payload = unresolvedReplyThreadAccessPayload().copy(status = "empty", joined = false, canSend = false),
                accessResolution = ThreadAccessResolution.Loading,
                replyParentAuthority = ReplyParentAuthorityStatus.Resolving,
                writeActionsEnabled = false,
            )
        assertFalse(brandNewReply.allowsOptimisticSendWhileAccessLoading(sendChannelId = null))
        assertFalse(brandNewReply.canAdmitLocalSend())
        assertTrue(brandNewReply.canDeferOptimisticSendWhileAccessLoading())

        // Known-denied / deleted / undetermined-after-lookup reply parent must neither send nor defer.
        for (blockedAuthority in listOf(
            ReplyParentAuthorityStatus.Denied,
            ReplyParentAuthorityStatus.ParentDeleted,
            ReplyParentAuthorityStatus.Unknown,
        )) {
            val blocked = loadingKnownReply.copy(replyParentAuthority = blockedAuthority)
            assertFalse(blocked.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1"), "authority=$blockedAuthority")
            assertFalse(blocked.canDeferOptimisticSendWhileAccessLoading(), "authority=$blockedAuthority")
            assertFalse(blocked.canAdmitLocalSend(), "authority=$blockedAuthority")
        }

        // Joined Channel / DM during Loading sends directly; known-unjoined Channel does not.
        val joinedChannelLoading =
            SharedThreadState(
                payload = basePayload().copy(status = "content", joined = true, canSend = true),
                accessResolution = ThreadAccessResolution.Loading,
                writeActionsEnabled = false,
            )
        assertTrue(joinedChannelLoading.allowsOptimisticSendWhileAccessLoading(sendChannelId = "channel-1"))
        assertTrue(joinedChannelLoading.canAdmitLocalSend())

        val unjoinedChannelLoading =
            joinedChannelLoading.copy(payload = joinedChannelLoading.payload.copy(joined = false, canSend = false))
        assertFalse(unjoinedChannelLoading.allowsOptimisticSendWhileAccessLoading(sendChannelId = "channel-1"))
        assertFalse(unjoinedChannelLoading.canDeferOptimisticSendWhileAccessLoading())
        assertFalse(unjoinedChannelLoading.canAdmitLocalSend())

        // Archived, error, NoPermission, Error, and Resolved read-only states remain fail-closed.
        val archivedLoading = joinedChannelLoading.copy(payload = joinedChannelLoading.payload.copy(channelArchived = true))
        assertFalse(archivedLoading.allowsOptimisticSendWhileAccessLoading(sendChannelId = "channel-1"))
        assertFalse(archivedLoading.canDeferOptimisticSendWhileAccessLoading())
        assertFalse(archivedLoading.canAdmitLocalSend())

        val noPermission = loadingKnownReply.copy(accessResolution = ThreadAccessResolution.NoPermission)
        assertFalse(noPermission.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1"))
        assertFalse(noPermission.canAdmitLocalSend())

        val errorAccess = loadingKnownReply.copy(accessResolution = ThreadAccessResolution.Error)
        assertFalse(errorAccess.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1"))
        assertFalse(errorAccess.canAdmitLocalSend())

        val resolvedReadOnly =
            loadingKnownReply.copy(
                accessResolution = ThreadAccessResolution.Resolved,
                replyParentAuthority = ReplyParentAuthorityStatus.Unknown,
                writeActionsEnabled = false,
            )
        assertFalse(resolvedReadOnly.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1"))
        assertFalse(resolvedReadOnly.canAdmitLocalSend())
    }

    @Test
    fun replyThreadAdmitsLocalSendDuringLoadingWhileHomeLookupIsSuspendedAndSurfacesServerFailure() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val route = replyThreadInitialAccessPayload().copy(joined = false, canSend = false)
        val homeStarted = CompletableDeferred<Unit>()
        val releaseHome = CompletableDeferred<Unit>()
        val lookupDeadline = CompletableDeferred<Unit>()
        val joinedHome = replyThreadAccessHomeSnapshot(joined = true, canSend = true)
        val repository =
            ReplyThreadAccessConversationRepositoryRecorder(
                replyResult = DataResult.Content(replyThreadAccessSnapshot(body = "existing reply")),
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = ReplyThreadAccessNetworkApi,
                sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = repository,
                channelRepository =
                    FakeChannelRepository(
                        channelsResult = {
                            homeStarted.complete(Unit)
                            releaseHome.await()
                            DataResult.Content(
                                ChannelSnapshot(
                                    server = joinedHome.server,
                                    channels = joinedHome.channels,
                                )
                            )
                        },
                        homeResult = {
                            homeStarted.complete(Unit)
                            releaseHome.await()
                            DataResult.Content(joinedHome)
                        },
                    ),
            )
        dataSource.cachePayloadForTest(
            contentPayloadForRoute(route, "cached reply", channelId = "thread-m1").copy(
                joined = false,
                canSend = false,
                composer = route.composer.copy(enabled = false),
            )
        )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                initialAccessLookupDeadline = { lookupDeadline.await() },
            )
        store.dispatch(SharedThreadIntent.Start(route))
        advanceTimeBy(50)
        runCurrent()

        val loadingState = store.state.value
        assertTrue(homeStarted.isCompleted, "Home lookup should still be suspended")
        assertEquals("content", loadingState.payload.status, "state=$loadingState")
        assertEquals(ThreadAccessResolution.Loading, loadingState.accessResolution, "state=$loadingState")
        assertFalse(loadingState.writeActionsEnabled, "state=$loadingState")
        assertFalse(loadingState.payload.canSend, "state=$loadingState")
        assertTrue(
            loadingState.allowsOptimisticSendWhileAccessLoading(sendChannelId = "thread-m1"),
            "state=$loadingState",
        )

        // Sending while Home lookup is still suspended must capture send authority and admit the
        // optimistic local message immediately instead of stalling in a client-side timeout.
        val mountedProvenance = requireNotNull(dataSource.currentReplyCacheProvenance())
        val authority =
            dataSource.captureThreadLocalSendAuthority(
                state = loadingState,
                mountedOwnerProvenance = mountedProvenance,
            )
        assertTrue(authority != null, "expected send authority while Loading with known streamChannelId; state=$loadingState")
        val localId = "${ThreadTransientLocalSendIdPrefix}loading-reply-1"
        val pendingMessage =
            RaftThreadMessageItem(
                id = localId,
                authorId = "u1",
                authorName = "Artin",
                isOwn = true,
                body = "sent while loading",
                threadChannelId = "thread-m1",
                deliveryState = ThreadMessageDeliverySending,
                pendingSendContext =
                    RaftThreadPendingSendContext(
                        channelId = "thread-m1",
                        body = "sent while loading",
                        asTask = false,
                        attachmentIds = emptyList(),
                        attachments = emptyList(),
                        mentionChannelId = "channel-1",
                        parentMessageId = "m1",
                        streamChannelId = "thread-m1",
                        memberScopedMentions = false,
                        randomId = "random-loading-reply-1",
                    ),
            )
        assertTrue(
            store.admitLocalSend(
                message = pendingMessage,
                expectedProvenance = authority.provenance,
                expectedRoute = authority.route,
            ),
            "admitLocalSend must succeed during Loading when concrete reply stream id is known",
        )
        assertTrue(
            store.state.value.payload.messages.any { it.id == localId && it.deliveryState == ThreadMessageDeliverySending },
            "optimistic local send must appear immediately on timeline; state=${store.state.value}",
        )

        // If the server responds 403 (user not joined / forbidden), failure surfaces cleanly on the
        // local row without losing text.
        store.accept(
            SharedThreadIntent.ApplyLocalSendFailure(
                messageId = localId,
                errorCode = "http_403",
                errorMessage = "Join this channel to send messages",
                expectedProvenance = authority.provenance,
                expectedRoute = authority.route,
                randomId = "random-loading-reply-1",
            )
        )
        val failedRow = store.state.value.payload.messages.first { it.id == localId }
        assertEquals(ThreadMessageDeliveryFailed, failedRow.deliveryState)
        assertEquals("http_403", failedRow.pendingSendErrorCode)
        assertEquals("Join this channel to send messages", failedRow.pendingSendErrorMessage)
        scope.cancel()
    }

    @Test
    fun composerSendTargetChannelIdNeverFallsBackToParentChannelForUnresolvedReplyThread() {
        val coldChannel = RaftThreadScreenPayload(status = "loading", sourceThreadId = "c1", streamChannelId = "c1")
        assertEquals("c1", coldChannel.composerSendTargetChannelId())

        val coldReplyWithStream =
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                sourceThreadId = "thread-m1",
                streamChannelId = "thread-m1",
                parentChannelId = "c1",
                parentMessageId = "m1",
            )
        assertEquals("thread-m1", coldReplyWithStream.composerSendTargetChannelId())

        val coldBrandNewReply =
            RaftThreadScreenPayload(
                status = "loading",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                parentChannelId = "c1",
                parentMessageId = "m1",
            )
        // Optimistic composer keeps the editor mounted under parentChannelId, but send/upload
        // target resolution must stay null until the server assigns a concrete reply stream id.
        assertEquals("c1", coldBrandNewReply.optimisticComposerChannelId())
        assertNull(coldBrandNewReply.composerSendTargetChannelId())
    }

    @Test
    fun draftStoreRefiningKeyOnSameComposerInstancePreservesTypedDraftWithoutSpuriousReplace() {
        val persistence = SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
        val persistSlice = SharedThreadComposerDraftPersistSlice(persistence)
        val viewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
        val composer = RaftThreadComposerPayload(instanceId = "composer-stable-1")

        // 1. Brand-new reply thread resolves `parentChannelId -> streamChannelId`.
        val pendingReplyKey =
            ThreadComposerSurface(
                kind = RaftThreadSurfaceKind.ReplyThread,
                channelId = "c1",
                parentChannelId = "c1",
                parentMessageId = "m1",
                mentionChannelId = "c1",
            ).threadComposerDraftKey()
        val canonicalReplyKey =
            ThreadComposerSurface(
                kind = RaftThreadSurfaceKind.ReplyThread,
                channelId = "thread-m1",
                streamChannelId = "thread-m1",
                parentChannelId = "c1",
                parentMessageId = "m1",
                mentionChannelId = "c1",
            ).threadComposerDraftKey()
        ensureThreadComposerDraftStarted(viewModel, composer, pendingReplyKey)
        viewModel.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "fast reply"))
        ensureThreadComposerDraftStarted(viewModel, composer, canonicalReplyKey)
        assertEquals(canonicalReplyKey, viewModel.state.value.draftKey)
        assertEquals("fast reply", viewModel.state.value.seedText)
        assertNull(viewModel.state.value.editorCommand, "matching live editor must not receive a spurious Replace")

        // 2. Reply thread opened by stream id only gains parent metadata (`isRootComposer: true -> false`).
        val streamOnlyComposer = RaftThreadComposerPayload(instanceId = "composer-stream-only")
        val streamOnlyKey =
            ThreadComposerSurface(
                kind = RaftThreadSurfaceKind.ReplyThread,
                channelId = "thread-m2",
                streamChannelId = "thread-m2",
                mentionChannelId = "thread-m2",
            ).threadComposerDraftKey()
        val enrichedReplyKey =
            ThreadComposerSurface(
                kind = RaftThreadSurfaceKind.ReplyThread,
                channelId = "thread-m2",
                streamChannelId = "thread-m2",
                parentChannelId = "c1",
                parentMessageId = "m2",
                mentionChannelId = "c1",
            ).threadComposerDraftKey()
        ensureThreadComposerDraftStarted(viewModel, streamOnlyComposer, streamOnlyKey)
        viewModel.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "from activity"))
        ensureThreadComposerDraftStarted(viewModel, streamOnlyComposer, enrichedReplyKey)
        assertEquals(enrichedReplyKey, viewModel.state.value.draftKey)
        assertEquals("from activity", viewModel.state.value.seedText)
        assertNull(viewModel.state.value.editorCommand)

        // 3. Joint channel resolves `jointChannelId: null -> joint-1`.
        val jointComposer = RaftThreadComposerPayload(instanceId = "composer-joint")
        val initialChannelKey =
            ThreadComposerSurface(
                kind = RaftThreadSurfaceKind.Channel,
                channelId = "c2",
                mentionChannelId = "c2",
            ).threadComposerDraftKey()
        val resolvedJointKey =
            ThreadComposerSurface(
                kind = RaftThreadSurfaceKind.Channel,
                channelId = "c2",
                mentionChannelId = "c2",
                jointChannelId = "joint-1",
            ).threadComposerDraftKey()
        ensureThreadComposerDraftStarted(viewModel, jointComposer, initialChannelKey)
        viewModel.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "joint msg"))
        ensureThreadComposerDraftStarted(viewModel, jointComposer, resolvedJointKey)
        assertEquals(resolvedJointKey, viewModel.state.value.draftKey)
        assertEquals("joint msg", viewModel.state.value.seedText)
        assertNull(viewModel.state.value.editorCommand)
    }

    @Test
    fun startWithInitialReplyParentDirectoryHintResolvesAccessOnFirstFrameAndStillRevokesOnNoPermission() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val route = replyThreadInitialAccessPayload()
        val session = authSessionFixture(userId = "u1")
        val neverCompleteChannels = CompletableDeferred<DataResult<ChannelSnapshot>>()
        var initialAccessLookupStarted = false
        val releaseCanonicalReply = CompletableDeferred<Unit>()
        val diagnostics = mutableListOf<String>()
        val conversationRepository =
            ReplyThreadAccessConversationRepositoryRecorder(
                replyResult = DataResult.NoPermission(PermissionBlocker(code = "thread_forbidden")),
                releaseReply = releaseCanonicalReply,
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = ReplyThreadAccessNetworkApi,
                sessionStore = InMemoryRaftAuthSessionStore(session),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository = conversationRepository,
                channelRepository = FakeChannelRepository(channelsResult = { neverCompleteChannels.await() }),
            )
        dataSource.cachePayloadForTest(
            contentPayloadForRoute(route, "cached reply", channelId = "thread-m1").copy(
                joined = false,
                canSend = false,
                composer = route.composer.copy(enabled = false),
            )
        )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = scope,
                diagnosticsLogger = { diagnostics.add(it) },
                initialAccessLookupDeadline = {
                    initialAccessLookupStarted = true
                },
            )
        val positiveHint =
            SharedThreadIntent.ApplyParentDirectoryHint(
                parentChannelId = "channel-1",
                parentMessageId = "m1",
                present = true,
                joined = true,
                canSend = true,
                authoritative = false,
            )

        store.dispatch(
            SharedThreadIntent.Start(
                payload = route,
                initialParentDirectoryHint = positiveHint,
                initialParentDirectoryHintServerId = session.currentServerId,
            )
        )
        runCurrent()

        val firstFrame = store.state.value
        assertEquals(ThreadAccessResolution.Resolved, firstFrame.accessResolution, "seeded on Frame 1: $firstFrame")
        assertEquals(ReplyParentAuthorityStatus.Writable, firstFrame.replyParentAuthority, "state=$firstFrame")
        assertTrue(firstFrame.writeActionsEnabled, "state=$firstFrame")
        assertTrue(firstFrame.payload.joined, "state=$firstFrame")
        assertTrue(firstFrame.payload.canSend, "state=$firstFrame")
        assertTrue(firstFrame.payload.composer.enabled, "state=$firstFrame")
        assertFalse(firstFrame.canonicalAccessResolved, "canonical refresh has not landed yet")

        // Follow-up identical parent directory hint on Frame 2 must be an exact no-op.
        val beforeFollowUp = store.state.value
        store.dispatch(positiveHint)
        runCurrent()
        assertEquals(beforeFollowUp, store.state.value, "identical follow-up hint must not mutate state")
        assertFalse(
            diagnostics.any { it.startsWith("thread_parent_authority_hint_applied") },
            "idempotent follow-up hint must early-return without re-applying; diagnostics=$diagnostics",
        )

        // Because Frame 1 already seeded Resolved + Writable, refresh() skips a redundant initial
        // home lookup while waiting for canonical reply verification.
        advanceTimeBy(50)
        runCurrent()
        assertFalse(initialAccessLookupStarted, "seeded ReplyThread must skip redundant initial home lookup")
        assertEquals(ReplyParentAuthorityStatus.Writable, store.state.value.replyParentAuthority)
        assertTrue(store.state.value.writeActionsEnabled)

        // Canonical NoPermission must still fail closed and revoke write access.
        releaseCanonicalReply.complete(Unit)
        advanceTimeBy(50)
        runCurrent()
        val revoked = store.state.value
        assertEquals(ThreadAccessResolution.NoPermission, revoked.accessResolution, "state=$revoked")
        assertFalse(revoked.writeActionsEnabled, "state=$revoked")
        assertFalse(revoked.payload.joined, "state=$revoked")
        assertFalse(revoked.payload.canSend, "state=$revoked")
        assertFalse(revoked.payload.composer.enabled, "state=$revoked")
        scope.cancel()
    }

    @Test
    fun resolveInitialReplyParentAccessSeedRejectsMismatchedServerArchivedLoadingAndNegativeHints() {
        val route = replyThreadInitialAccessPayload()
        val content = contentPayloadForRoute(route, "cached reply", channelId = "thread-m1")
        val identity = content.resolveThreadRouteIdentity()
        val positiveHint =
            SharedThreadIntent.ApplyParentDirectoryHint(
                parentChannelId = "channel-1",
                parentMessageId = "m1",
                present = true,
                joined = true,
                canSend = true,
                authoritative = true,
            )

        assertNull(
            resolveInitialReplyParentAccessSeed(content, identity, positiveHint, hintServerId = "srv-other", sessionServerId = "srv-1"),
            "mismatched server must be rejected",
        )
        assertNull(
            resolveInitialReplyParentAccessSeed(content.copy(channelArchived = true), identity, positiveHint, "srv-1", "srv-1"),
            "archived parent must be rejected",
        )
        assertNull(
            resolveInitialReplyParentAccessSeed(content.copy(status = "loading"), identity, positiveHint, "srv-1", "srv-1"),
            "loading status must not seed resolved access",
        )
        assertNull(
            resolveInitialReplyParentAccessSeed(content, identity, positiveHint.copy(joined = false), "srv-1", "srv-1"),
            "unjoined hint must not seed",
        )
        assertNull(
            resolveInitialReplyParentAccessSeed(content, identity, positiveHint.copy(parentChannelId = "channel-2"), "srv-1", "srv-1"),
            "mismatched parent channel must not seed",
        )
        val seeded = resolveInitialReplyParentAccessSeed(content, identity, positiveHint, "srv-1", "srv-1")
        assertTrue(seeded != null && seeded.writeActionsEnabled && seeded.payload.joined && seeded.payload.canSend)
    }

    @Test
    fun replyThreadOptimisticComposerAdmitsUndeterminedParentAuthorityAndCollapsesForKnownArchivedOrReadOnlyParent() {
        val replyPayload =
            replyThreadInitialAccessPayload().copy(
                status = "content",
                joined = false,
                canSend = false,
            )

        // Resolving and Writable mount the optimistic composer; Unknown yields to the explicit permissions notice
        // so an unjoined channel whose directory row never arrives never leaves a dead composer mounted.
        for (authority in listOf(
            ReplyParentAuthorityStatus.Resolving,
            ReplyParentAuthorityStatus.Writable,
        )) {
            assertTrue(
                threadShowsOptimisticComposer(
                    accessResolution = ThreadAccessResolution.Resolved,
                    payloadStatus = "content",
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    joined = false,
                    showComposer = true,
                    selectedTab = "chat",
                    composerLocked = false,
                    replyParentAuthority = authority,
                ),
                "authority=$authority should mount optimistic composer",
            )
        }
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Resolved,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                joined = false,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
                replyParentAuthority = ReplyParentAuthorityStatus.Unknown,
            ),
            "Unknown parent authority must show explicit permissions notice rather than optimistic composer",
        )

        // Deferred composer send decisions across Resolving -> Writable vs Resolving -> Unknown / Denied.
        val baseState =
            SharedThreadState(
                payload = replyPayload.copy(streamChannelId = "thread-m1"),
                accessResolution = ThreadAccessResolution.Resolved,
            )
        val resolvingSlice =
            baseState.toRenderSlice().copy(
                accessResolution = ThreadAccessResolution.Resolved,
                writeActionsEnabled = false,
                replyParentAuthority = ReplyParentAuthorityStatus.Resolving,
            )
        assertEquals(
            build.raft.app.thread.DeferredComposerSendDecision.KeepWaiting,
            build.raft.app.thread.resolveDeferredComposerSendDecision(
                currentThreadState = baseState,
                renderSlice = resolvingSlice,
                renderedThread = baseState.payload,
                sendTargetChannelId = "thread-m1",
                threadLimitLocked = false,
            ),
        )
        assertEquals(
            build.raft.app.thread.DeferredComposerSendDecision.Abort,
            build.raft.app.thread.resolveDeferredComposerSendDecision(
                currentThreadState = baseState,
                renderSlice = resolvingSlice.copy(replyParentAuthority = ReplyParentAuthorityStatus.Unknown),
                renderedThread = baseState.payload,
                sendTargetChannelId = "thread-m1",
                threadLimitLocked = false,
            ),
        )
        val writablePayload = baseState.payload.copy(joined = true, canSend = true)
        assertEquals(
            build.raft.app.thread.DeferredComposerSendDecision.FlushNow,
            build.raft.app.thread.resolveDeferredComposerSendDecision(
                currentThreadState = baseState.copy(payload = writablePayload, writeActionsEnabled = true),
                renderSlice = resolvingSlice.copy(
                    payload = writablePayload,
                    writeActionsEnabled = true,
                    replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                ),
                renderedThread = writablePayload,
                sendTargetChannelId = "thread-m1",
                threadLimitLocked = false,
            ),
        )

        // Denied, ParentDeleted, or knownParentWritable == false must collapse immediately.
        for (blockedAuthority in listOf(
            ReplyParentAuthorityStatus.Denied,
            ReplyParentAuthorityStatus.ParentDeleted,
        )) {
            assertFalse(
                threadShowsOptimisticComposer(
                    accessResolution = ThreadAccessResolution.Resolved,
                    payloadStatus = "content",
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    joined = false,
                    showComposer = true,
                    selectedTab = "chat",
                    composerLocked = false,
                    replyParentAuthority = blockedAuthority,
                    knownParentWritable = true,
                ),
                "settled blockedAuthority=$blockedAuthority must override optimistic hint",
            )
        }
        assertFalse(
            threadShowsOptimisticComposer(
                accessResolution = ThreadAccessResolution.Loading,
                payloadStatus = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                joined = false,
                showComposer = true,
                selectedTab = "chat",
                composerLocked = false,
                replyParentAuthority = ReplyParentAuthorityStatus.Resolving,
                knownParentWritable = false,
            ),
            "known read-only/unjoined parent must suppress optimistic composer on frame 0",
        )

        // resolveKnownReplyParentAccess from SharedHomeState (including durable identity cache).
        val session = sampleSession()
        val writableHome =
            SharedHomeState(
                content =
                    SharedHomeContentState.Content(
                        snapshot = replyThreadAccessHomeSnapshot(joined = true, canSend = true),
                        session = session,
                        isDurableIdentityCache = true,
                    )
            )
        val writableAccess =
            resolveKnownReplyParentAccess(
                payload = replyPayload,
                homeState = writableHome,
                expectedServerId = "server-1",
            )
        assertEquals(true, writableAccess.writable)
        assertFalse(writableAccess.archived)

        val readOnlyHome =
            SharedHomeState(
                content =
                    SharedHomeContentState.Content(
                        snapshot = replyThreadAccessHomeSnapshot(joined = true, canSend = false),
                        session = session,
                    )
            )
        val readOnlyAccess =
            resolveKnownReplyParentAccess(
                payload = replyPayload,
                homeState = readOnlyHome,
                expectedServerId = "server-1",
            )
        assertEquals(false, readOnlyAccess.writable)
        assertFalse(readOnlyAccess.archived)

        val archivedSnapshot =
            replyThreadAccessHomeSnapshot(joined = true, canSend = false).let { snap ->
                snap.copy(channels = snap.channels.map { it.copy(archived = true) })
            }
        val archivedHome =
            SharedHomeState(
                content = SharedHomeContentState.Content(snapshot = archivedSnapshot, session = session)
            )
        val archivedAccess =
            resolveKnownReplyParentAccess(
                payload = replyPayload,
                homeState = archivedHome,
                expectedServerId = "server-1",
            )
        assertEquals(false, archivedAccess.writable)
        assertTrue(archivedAccess.archived)

        // Cross-server Home snapshot must be ignored (returns unknown, never bleeds negative/positive facts).
        val crossServerAccess =
            resolveKnownReplyParentAccess(
                payload = replyPayload,
                homeState = archivedHome,
                expectedServerId = "server-other",
            )
        assertNull(crossServerAccess.writable)
        assertFalse(crossServerAccess.archived)

        // SharedConversationDirectory projection fallback: archived/read-only directory projection blocks,
        // while an unattested Activity title-only stub leaves writable = null (unknown).
        val archivedProjection =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "channel-1",
                aliases = setOf("channel-1"),
                conversationKind = ConversationKind.Channel,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "channel",
                title = "general",
                archived = true,
                permissions = ConversationPermissions(canRead = true, canSend = false),
            )
        val fromArchivedDirectory =
            resolveKnownReplyParentAccess(
                payload = replyPayload,
                expectedServerId = "server-1",
                parentProjections = mapOf("channel-1" to archivedProjection),
            )
        assertEquals(false, fromArchivedDirectory.writable)
        assertTrue(fromArchivedDirectory.archived)

        val activityStubProjection =
            SharedConversationDirectoryProjection(
                serverId = "server-1",
                canonicalChannelId = "channel-1",
                aliases = setOf("channel-1"),
                conversationKind = ConversationKind.Channel,
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "channel",
                title = "general",
                activityNotificationPreference = ChannelActivityNotificationPreference.Unsupported,
            )
        val fromActivityStub =
            resolveKnownReplyParentAccess(
                payload = replyPayload,
                expectedServerId = "server-1",
                parentProjections = mapOf("channel-1" to activityStubProjection),
            )
        assertNull(fromActivityStub.writable)
        assertFalse(fromActivityStub.archived)
    }

    @Test
    fun replyThreadWithChannelParentKindMatchesJointParentInImmediateHomeAndChannelListWithoutComposerUnmount() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        // Activity reply row for a host-side joint channel can open with parentChannelKind = "private"
        // (ConversationKind.Channel) while Home and GET /channels project the same parentId as Joint.
        val route =
            replyThreadInitialAccessPayload(
                parentKind = ConversationKind.Channel,
                parentChannelId = "ef5d13fb",
                parentMessageId = "m1",
                threadId = "thread-joint-1",
            ).copy(parentChannelKind = "private")
        val jointParentHome =
            replyThreadAccessHomeSnapshot(
                parentKind = ConversationKind.Joint,
                parentChannelId = "ef5d13fb",
                joined = true,
                canSend = true,
            )
        val releaseCanonicalReply = CompletableDeferred<Unit>()
        val channelRepository =
            FakeChannelRepository(
                channelsResult = {
                    DataResult.Content(
                        ChannelSnapshot(
                            server = jointParentHome.server,
                            channels = jointParentHome.channels,
                        )
                    )
                },
                homeResult = { DataResult.Content(jointParentHome) },
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = ReplyThreadAccessNetworkApi,
                sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository =
                    ReplyThreadAccessConversationRepositoryRecorder(
                        replyResult =
                            DataResult.Content(
                                replyThreadAccessSnapshot(
                                    body = "network joint reply",
                                    parentKind = ConversationKind.Joint,
                                    parentChannelIdValue = "ef5d13fb",
                                    parentMessageIdValue = "m1",
                                    streamChannelIdValue = "thread-joint-1",
                                )
                            ),
                        releaseReply = releaseCanonicalReply,
                    ),
                homeSnapshotLookupProvider = { HomeSnapshotLookup(snapshot = jointParentHome, authoritative = true) },
                immediateHomeSnapshotLookupProvider = { HomeSnapshotLookup(snapshot = jointParentHome, authoritative = false) },
                channelRepository = channelRepository,
            )
        dataSource.cachePayloadForTest(
            contentPayloadForRoute(route, "cached joint reply", channelId = "thread-joint-1").copy(
                joined = true,
                canSend = true,
                composer = route.composer.copy(enabled = true),
            )
        )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        val observedWriteActions = mutableListOf<Boolean>()

        store.dispatch(SharedThreadIntent.Start(route))
        advanceTimeBy(100)
        runCurrent()
        observedWriteActions += store.state.value.writeActionsEnabled

        val immediateState = store.state.value
        assertEquals(ThreadAccessResolution.Resolved, immediateState.accessResolution, "state=$immediateState")
        assertEquals(ReplyParentAuthorityStatus.Writable, immediateState.replyParentAuthority, "state=$immediateState")
        assertTrue(immediateState.writeActionsEnabled, "must stay writable on initial Home Joint match; state=$immediateState")
        assertTrue(immediateState.payload.joined, "state=$immediateState")
        assertTrue(immediateState.payload.canSend, "state=$immediateState")
        assertTrue(immediateState.payload.composer.enabled, "state=$immediateState")
        assertEquals(0, channelRepository.channelsCalls, "immediate Joint parent row must resolve without GET /channels")

        releaseCanonicalReply.complete(Unit)
        advanceTimeBy(100)
        runCurrent()
        observedWriteActions += store.state.value.writeActionsEnabled
        assertTrue(observedWriteActions.all { it }, "writeActionsEnabled must never dip to false: $observedWriteActions")

        // Also verify GET /channels fallback matches a Joint parent row when Home snapshot is absent.
        val coldChannelRepository =
            FakeChannelRepository(
                channelsResult = {
                    DataResult.Content(
                        ChannelSnapshot(
                            server = jointParentHome.server,
                            channels = jointParentHome.channels,
                        )
                    )
                },
            )
        val coldDataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = ReplyThreadAccessNetworkApi,
                sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                conversationRepository =
                    ReplyThreadAccessConversationRepositoryRecorder(
                        replyResult =
                            DataResult.Content(
                                replyThreadAccessSnapshot(
                                    body = "network joint reply",
                                    parentKind = ConversationKind.Joint,
                                    parentChannelIdValue = "ef5d13fb",
                                    parentMessageIdValue = "m1",
                                    streamChannelIdValue = "thread-joint-1",
                                )
                            ),
                    ),
                channelRepository = coldChannelRepository,
            )
        val coldStore = SharedThreadStore(dataSource = coldDataSource, scope = scope)
        coldStore.dispatch(SharedThreadIntent.Start(route))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, coldChannelRepository.channelsCalls)
        assertEquals(ThreadAccessResolution.Resolved, coldStore.state.value.accessResolution)
        assertEquals(ReplyParentAuthorityStatus.Writable, coldStore.state.value.replyParentAuthority)
        assertTrue(coldStore.state.value.writeActionsEnabled)
        assertTrue(coldStore.state.value.payload.composer.enabled)
        scope.cancel()
    }

    @Test
    fun acceptsInitialConversationAccessCandidateMatchesChannelAndJointWhileIsolatingDirectMessage() {
        val channelParentReply =
            replyThreadInitialAccessPayload(
                parentKind = ConversationKind.Channel,
                parentChannelId = "ef5d13fb",
                parentMessageId = "m1",
                threadId = "thread-1",
            ).copy(parentChannelKind = "private")
        val jointParentReply =
            replyThreadInitialAccessPayload(
                parentKind = ConversationKind.Joint,
                parentChannelId = "ef5d13fb",
                parentMessageId = "m1",
                threadId = "thread-1",
            )
        val dmParentReply =
            replyThreadInitialAccessPayload(
                parentKind = ConversationKind.DirectMessage,
                parentChannelId = "dm-1",
                parentMessageId = "m1",
                threadId = "thread-dm-1",
            )

        fun candidate(id: String, kind: ConversationKind, surface: String): ConversationAccessCandidate =
            ConversationAccessCandidate(
                ids = setOf(id),
                conversationKind = kind,
                surfaceKind = surface,
                joined = true,
                archived = false,
                permissions = ConversationPermissions(canRead = true, canSend = true),
            )

        val jointCandidate = candidate("ef5d13fb", ConversationKind.Joint, RaftThreadSurfaceKind.Channel)
        val channelCandidate = candidate("ef5d13fb", ConversationKind.Channel, RaftThreadSurfaceKind.Channel)
        val dmOnChannelIdCandidate = candidate("ef5d13fb", ConversationKind.DirectMessage, RaftThreadSurfaceKind.DirectMessage)
        val wrongIdJointCandidate = candidate("other-parent", ConversationKind.Joint, RaftThreadSurfaceKind.Channel)

        assertTrue(channelParentReply.acceptsInitialConversationAccessCandidate(jointCandidate))
        assertTrue(jointParentReply.acceptsInitialConversationAccessCandidate(channelCandidate))
        assertFalse(channelParentReply.acceptsInitialConversationAccessCandidate(dmOnChannelIdCandidate))
        assertFalse(jointParentReply.acceptsInitialConversationAccessCandidate(dmOnChannelIdCandidate))
        assertFalse(channelParentReply.acceptsInitialConversationAccessCandidate(wrongIdJointCandidate))

        assertTrue(dmParentReply.acceptsInitialConversationAccessCandidate(candidate("dm-1", ConversationKind.DirectMessage, RaftThreadSurfaceKind.DirectMessage)))
        assertFalse(dmParentReply.acceptsInitialConversationAccessCandidate(candidate("dm-1", ConversationKind.Channel, RaftThreadSurfaceKind.Channel)))
        assertFalse(dmParentReply.acceptsInitialConversationAccessCandidate(candidate("dm-1", ConversationKind.Joint, RaftThreadSurfaceKind.Channel)))
    }
}
