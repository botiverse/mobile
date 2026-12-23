package build.raft.app

import build.raft.app.SharedThreadStoreMarkThreadUnreadTest.RecordingReadReceiptRepository
import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.replyPayload
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RaftPrefetchRequestContext
import build.raft.app.data.RaftPrefetchTier
import build.raft.app.data.RaftRateLimitNote
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.ReadReceiptCoordinator
import build.raft.app.data.ReadReceiptOwner
import build.raft.app.data.ReadReceiptResult
import build.raft.app.data.SelectedServerStore
import build.raft.app.data.SyncCoreBackgroundPrefetchQueue
import build.raft.app.data.SyncCorePrefetchDeviceState
import build.raft.app.data.SyncCorePrefetchNetwork
import build.raft.app.data.SyncCorePrefetchOutcomeTraceName
import build.raft.app.thread.SharedThreadPrefetchSource
import build.raft.app.thread.SharedThreadPrewarmJoinOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import build.raft.app.data.SyncCorePrefetchKind
import build.raft.app.data.SyncCorePrefetchResult
import build.raft.app.data.SyncCorePrefetchTarget
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadConversation
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * #proj-mobile:#604 (Tenny's point 1): a Sync Core P1 prefetch of a reply thread reads the thread's
 * stream with one GET, never POSTs `channels/:parent/threads`, never marks anything read, and leaves
 * the page where the open takes it without another request.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ThreadSyncCorePrefetchLoaderTest {
    @Test
    fun aReplyThreadPrefetchReadsTheStreamWithoutWritesAndTheOpenConsumesIt() = runTest {
        val rig = prefetchRig()
        val readScope = rig.readScope
        val readReceipts = rig.readReceipts
        val networkApi = rig.networkApi
        val repository = rig.repository
        val dataSource = rig.dataSource
        val target = rig.target
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)

        val owner = assertNotNull(dataSource.syncCorePrefetchOwnerKey())
        val outcome = withContext(request) { dataSource.syncCorePrefetchFetcher.fetch(target, owner) }

        assertEquals(SyncCorePrefetchResult.Fetched, outcome.result, "outcome=$outcome")
        assertEquals(listOf(ThreadId("thread-m1")), repository.getThreadRequests, "one read of the stream")
        assertEquals(emptyList(), repository.getReplyThreadRequests, "no reply-by-parent (POST channels/:parent/threads)")
        assertEquals(emptyList(), repository.createOrOpenRequests, "no createOrOpenThread")
        assertTrue(dataSource.syncCorePrefetchFetcher.isFresh(target), "the memory cache now holds it")

        val opened =
            assertIs<DataResult.Content<RaftThreadScreenPayload>>(
                dataSource.fetchThreadPayload(
                    basePayload = replyPayload(parentMessageId = "m1", threadId = "thread-m1"),
                    reusePrewarm = true,
                )
            )
        assertEquals(listOf("reply-1", "reply-2"), opened.data.messages.map { it.id })
        assertEquals(1, repository.getThreadRequests.size, "the open took the prefetched page without a request")
        assertFalse(dataSource.syncCorePrefetchFetcher.isFresh(target), "consumed: another open would fetch for itself")

        // Zero "seen" side effects: nothing marked read, no read cursor or unread change was sent.
        testScheduler.advanceUntilIdle()
        assertEquals(emptyList(), readReceipts.calls)
        assertEquals(emptyList(), networkApi.readAllChannels)
        assertEquals(emptyList(), networkApi.readSeqRequests)
        assertEquals(0, request.refusedWrites, "the prefetch did not even try a write")
        readScope.cancel()
    }

    @Test
    fun onlyAMessageContext429OfAPrefetchHoldsTheAccountsEarlyLoads() = runTest {
        // #proj-mobile:#743: the server may refuse prefetch traffic alone; the queue's own backoff covers that.
        listOf("messages/channel/thread-m1" to false, "messages/context/m1" to true).forEach { (path, held) ->
            val rig = prefetchRig()
            val fetcher = rig.dataSource.syncCorePrefetchFetcher
            rig.repository.onGetThread = { currentCoroutineContext()[RaftRateLimitNote]?.noteAnswer(path, 429, 30_000L) }
            val owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey())
            assertEquals(0L, fetcher.pausedForMillis())

            withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { fetcher.fetch(rig.target, owner) }

            assertEquals(held, fetcher.pausedForMillis() > 0L, path)
            rig.payloadStore.prewarmRateLimitPause.clear()
            assertEquals(0L, fetcher.pausedForMillis())
            rig.readScope.cancel()
        }
    }

    @Test
    fun aTargetOnAnotherServerIsNotFetched() = runTest {
        val repository = FakeConversationRepository()
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = FakeThreadApi(),
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                selectedServerStore = SelectedServerStore(RaftShellStoreScope.create("sync-core-prefetch-other", "server-1")),
                conversationRepository = repository,
            )
        val outcome =
            dataSource.syncCorePrefetchFetcher.fetch(
                SyncCorePrefetchTarget(serverId = "server-2", kind = SyncCorePrefetchKind.TaskConversation, channelId = "task-1"),
                submittedOwner = assertNotNull(dataSource.syncCorePrefetchOwnerKey()),
            )
        assertEquals(SyncCorePrefetchResult.Error, outcome.result)
        assertEquals("prefetch_server_changed", outcome.errorCode)
        assertEquals(emptyList(), repository.getThreadRequests)
    }

    @Test
    fun aPrefetchOlderThanTheOpensReadyWindowIsNoLongerFresh() = runTest {
        // Review of #6663: the open takes a prefetch as its answer only within the 120 s ready window, but
        // isFresh said true for as long as the cache entry lived, so the target was never prefetched again.
        val readyClock = TestTimeSource()
        val rig = prefetchRig(readyClock)
        val owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey())
        val outcome =
            withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, owner) }
        assertEquals(SyncCorePrefetchResult.Fetched, outcome.result, "outcome=$outcome")
        readyClock += 119.seconds
        assertTrue(rig.dataSource.syncCorePrefetchFetcher.isFresh(rig.target), "inside the ready window")
        readyClock += 2.seconds
        assertFalse(rig.dataSource.syncCorePrefetchFetcher.isFresh(rig.target), "past it the open would fetch for itself")
        rig.readScope.cancel()
    }

    @Test
    fun aTargetQueuedUnderAnotherOwnerIsDroppedAtFetchTime() = runTest {
        // Review of #6663: the loader read the owner at fetch time and never compared it with the owner the
        // target was queued under (sign-out / account / auth generation change in between).
        val rig = prefetchRig()
        val outcome =
            withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) {
                rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, submittedOwner = "another-namespace\u001f0")
            }
        assertEquals(SyncCorePrefetchResult.Error, outcome.result)
        assertEquals("prefetch_owner_changed", outcome.errorCode)
        assertEquals(emptyList(), rig.repository.getThreadRequests, "nothing was read for the old owner")
        rig.readScope.cancel()
    }

    @Test
    fun aReadyPrefetchPastTheOpensWindowIsReallyFetchedAgain() = runTest {
        // Review 2 of #6663: isFresh said "not fresh" past the 120 s window, so the queue spent a token, but the
        // fetch went through prewarm(), which answered the old ready payload: no request, readyAt unchanged.
        val readyClock = TestTimeSource()
        val rig = prefetchRig(readyClock)
        val owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey())
        val first = withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, owner) }
        assertEquals(SyncCorePrefetchResult.Fetched, first.result)
        assertEquals(1, rig.repository.getThreadRequests.size)
        readyClock += 121.seconds
        assertFalse(rig.dataSource.syncCorePrefetchFetcher.isFresh(rig.target))

        val again = withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, owner) }

        assertEquals(SyncCorePrefetchResult.Fetched, again.result, "again=$again")
        assertEquals(2, rig.repository.getThreadRequests.size, "the stale slot was fetched again")
        assertTrue(rig.dataSource.syncCorePrefetchFetcher.isFresh(rig.target), "its ready time moved")
        readyClock += 119.seconds
        assertTrue(rig.dataSource.syncCorePrefetchFetcher.isFresh(rig.target), "a full window from the new fetch")
        rig.readScope.cancel()
    }

    @Test
    fun aFreshReadyPrefetchIsSkippedNotCountedAsFetched() = runTest {
        val rig = prefetchRig()
        val owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey())
        withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, owner) }
        val again = withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) { rig.dataSource.syncCorePrefetchFetcher.fetch(rig.target, owner) }
        assertEquals(SyncCorePrefetchResult.Skipped, again.result)
        assertEquals("fresh", again.errorCode)
        assertEquals(1, rig.repository.getThreadRequests.size)
        rig.readScope.cancel()
    }

    @Test
    fun anOpenThatJoinsThePrefetchInFlightCountsAsAHit() = runTest {
        // Review 2 of #6663: the open's reuse (ThreadPayloadFetch -> notePrewarmReuse -> onOpenReuse) arrived while
        // the prefetch was still in flight, before the queue tracked it, and was dropped: counted as wasted.
        val rig = prefetchRig()
        val emitted = mutableListOf<Pair<String, JsonObject>>()
        val queue =
            SyncCoreBackgroundPrefetchQueue(
                scope = backgroundScope,
                foregroundLoadGate = rig.payloadStore.foregroundLoadGate,
                enabled = { true },
                deviceConditions = { SyncCorePrefetchDeviceState(SyncCorePrefetchNetwork.Unmetered) },
                appForeground = MutableStateFlow(true),
                telemetry = { _, name, attrs -> emitted += name to attrs },
                nowMillis = { testScheduler.currentTime },
            )
        rig.payloadStore.syncCorePrefetchQueue = queue
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        rig.repository.getThreadStarted = started
        rig.repository.releaseGetThread = release
        // The fake repository stands for the network client: the prefetch's read is on the wire (a prefetch an
        // open took over before any read of its own is skipped, not a hit).
        rig.repository.onGetThread = { currentCoroutineContext()[RaftPrefetchRequestContext]?.beginRequest()?.markSent() }
        queue.submitViewport(
            surfaceKey = "surface",
            owner = assertNotNull(rig.dataSource.syncCorePrefetchOwnerKey()),
            targets = listOf(rig.target),
            fetcher = rig.dataSource.syncCorePrefetchFetcher,
        )
        advanceTimeBy(300)
        runCurrent()
        started.await()
        assertEquals(1, queue.inFlightCount)

        val open =
            async {
                rig.dataSource.fetchThreadPayload(
                    basePayload = replyPayload(parentMessageId = "m1", threadId = "thread-m1"),
                    reusePrewarm = true,
                )
            }
        runCurrent()
        release.complete(Unit)
        val opened = assertIs<DataResult.Content<RaftThreadScreenPayload>>(open.await())
        runCurrent()

        assertEquals(listOf("reply-1", "reply-2"), opened.data.messages.map { it.id })
        assertEquals(1, rig.repository.getThreadRequests.size, "the open joined the prefetch's request")
        val outcome = emitted.filter { it.first == SyncCorePrefetchOutcomeTraceName }.map { it.second }.single()
        assertEquals(JsonPrimitive(true), outcome["hit"])
        assertEquals(JsonPrimitive(true), outcome["served_from_prefetch"])
        rig.payloadStore.syncCorePrefetchQueue = null
        rig.readScope.cancel()
    }

    @Test
    fun anOpenNeverWaitsOnAPrefetchWhoseReadIsUnsent() = runTest {
        // Review 2 of #6663: promoteQueuedPrewarm gave up once the prefetch's fetch had started, though its
        // Background GET was still held by the scheduler; the open then joined it for up to 5 s.
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                runCatching {
                    store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                        request.beginRequest() // queued behind the burst cap: not sent
                        held.await()
                        DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                    }
                }
            }
        runCurrent()
        assertEquals(1, request.unsentRequests)

        assertTrue(store.promoteQueuedPrewarm("server-1", "thread-1", "owner-1"), "detached: the open fetches itself")
        runCurrent()
        assertTrue(prefetch.isCompleted, "the unsent prefetch was cancelled")
        assertEquals(null, store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1").result, "nothing to wait on")
    }

    @Test
    fun anOpenJoinsAPrefetchWhoseReadsAreOnTheWire() = runTest {
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    request.beginRequest()?.markSent()
                    held.await()
                    DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                }
            }
        runCurrent()

        assertFalse(store.promoteQueuedPrewarm("server-1", "thread-1", "owner-1"), "joined, not detached")
        // Review 5 of #6663: the promote only looks; the join takes the one hold of this open (and gives it back).
        assertFalse(request.takenOverByOpen, "the promote takes no hold")
        val join = async { store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1") }
        runCurrent()
        assertTrue(request.takenOverByOpen, "its later reads go out as the open's")
        assertEquals(1, request.openTakeoverHolds, "one hold per open")
        held.complete(Unit)
        assertIs<DataResult.Content<RaftThreadScreenPayload>>(join.await().result)
        assertEquals(SharedThreadPrefetchSource.Fetched, prefetch.await().source)
    }

    @Test
    fun anOpenWhosePromoteMissedThePrefetchDoesNotJoinItWhileItsReadIsUnsent() = runTest {
        // Review 3 of #6663: the open's promote found nothing, the queue then created its flight, and the open's
        // join awaited it without taking it over (its read Background-capped, up to the 5 s join timeout).
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        assertFalse(store.promoteQueuedPrewarm("server-1", "thread-1", "owner-1"), "nothing yet")
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    val ticket = request.beginRequest() // queued behind the burst cap: not sent
                    held.await()
                    ticket?.close()
                    DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                }
            }
        runCurrent()

        val join = store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1")

        assertEquals(SharedThreadPrewarmJoinOutcome.PrefetchHeld, join.outcome, "the open fetches itself at once")
        assertEquals(null, join.result)
        assertFalse(request.takenOverByOpen)
        assertEquals(SharedThreadPrewarmJoinOutcome.None, store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1").outcome, "detached")
        held.complete(Unit)
        prefetch.await()
        assertFalse(store.hasFreshReadyPrewarm("server-1", "thread-1", "owner-1"), "the detached flight did not commit")
    }

    @Test
    fun anOpenThatJoinsAfterThePromoteTakesThePrefetchOver() = runTest {
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    request.beginRequest()?.markSent()
                    held.await()
                    DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                }
            }
        runCurrent()

        val join = async { store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1") }
        runCurrent()
        assertTrue(request.takenOverByOpen, "the join took it over: its later reads go out as the open's")
        held.complete(Unit)
        assertEquals(SharedThreadPrewarmJoinOutcome.JoinedInFlight, join.await().outcome)
        prefetch.await()
    }

    @Test
    fun anOpenJoiningAPrewarmThatAnotherOpenPromotedAwayFetchesItself() = runTest {
        // Review 3 of #6663: open B awaited a queued prewarm; open A's promote detached and cancelled it, and the
        // flight's CancellationException ended B's load silently while B was still active.
        val store = SharedThreadPayloadStore(backgroundScope, maxConcurrentPrewarms = 1, prewarmStartIntervalMillis = 0L)
        val hold = CompletableDeferred<Unit>()
        val blocker =
            async {
                store.prewarm("server-1", "thread-0", "owner-1") {
                    hold.await()
                    DataResult.Content(replyPayload(parentMessageId = "m0", threadId = "thread-0"))
                }
            }
        runCurrent()
        val queued =
            async {
                runCatching {
                    store.prewarm("server-1", "thread-1", "owner-1") {
                        DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                    }
                }
            }
        runCurrent()
        val joinB = async { store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1") }
        runCurrent()
        assertFalse(joinB.isCompleted, "B waits on the queued prewarm")

        assertTrue(store.promoteQueuedPrewarm("server-1", "thread-1", "owner-1"), "A detaches and cancels it")
        runCurrent()

        val joined = joinB.await()
        assertEquals(null, joined.result, "B fetches itself")
        assertEquals(SharedThreadPrewarmJoinOutcome.JoinCancelled, joined.outcome, "not reported as a timeout")
        queued.await()
        hold.complete(Unit)
        blocker.await()
    }

    @Test
    fun aJoinerCancelledItselfIsNotTurnedIntoAnOwnFetch() = runTest {
        val store = SharedThreadPayloadStore(backgroundScope, maxConcurrentPrewarms = 1, prewarmStartIntervalMillis = 0L)
        val hold = CompletableDeferred<Unit>()
        val prewarm =
            async {
                store.prewarm("server-1", "thread-1", "owner-1") {
                    hold.await()
                    DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                }
            }
        runCurrent()
        val join = async { store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1") }
        runCurrent()
        join.cancel()
        runCurrent()
        assertTrue(join.isCancelled, "its own cancellation goes on")
        hold.complete(Unit)
        prewarm.await()
    }

    @Test
    fun aSlotMadeReadyByAFailedPrewarmTakeoverAgesOutOfTheReadyWindow() = runTest {
        // Review 3 of #6663: the takeover path marked the slot ready without a ready time, and no ready time counted
        // as inside the 120 s window, so the prefetch treated it as fresh forever.
        val readyClock = TestTimeSource()
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L, prewarmReadyTimeSource = readyClock)
        store.takeOverFailedPrewarm("server-1", "thread-1", "owner-1") {
            DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
        }
        assertTrue(store.hasFreshReadyPrewarm("server-1", "thread-1", "owner-1"))
        readyClock += 121.seconds
        assertFalse(store.hasFreshReadyPrewarm("server-1", "thread-1", "owner-1"), "past the window: prefetched again")
    }

    @Test
    fun aPrefetchDoesNotHoldThePrewarmPool() = runTest {
        // Review 2 of #6663: the prefetch went through prewarm(), taking the shared prewarm pool and start rate,
        // so the Activity / unread-pill prewarms waited behind it.
        val store = SharedThreadPayloadStore(backgroundScope, maxConcurrentPrewarms = 1, prewarmStartIntervalMillis = 0L)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", RaftPrefetchRequestContext(RaftPrefetchTier.P1)) {
                    held.await()
                    DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                }
            }
        runCurrent()
        val prewarmStarted = CompletableDeferred<Unit>()
        val prewarm =
            async {
                store.prewarm("server-1", "thread-2", "owner-1") {
                    prewarmStarted.complete(Unit)
                    DataResult.Content(replyPayload(parentMessageId = "m2", threadId = "thread-2"))
                }
            }
        runCurrent()
        assertTrue(prewarmStarted.isCompleted, "the Activity prewarm did not wait for the prefetch")
        prewarm.await()
        held.complete(Unit)
        prefetch.await()
    }

    private class PrefetchRig(
        val payloadStore: SharedThreadPayloadStore,
        val readScope: CoroutineScope,
        val readReceipts: RecordingReadReceiptRepository,
        val networkApi: FakeThreadApi,
        val repository: FakeConversationRepository,
        val dataSource: build.raft.app.thread.SharedThreadDataSource,
        val target: SyncCorePrefetchTarget,
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun TestScope.prefetchRig(
        readyClock: TestTimeSource = TestTimeSource(),
        maxConcurrentPrewarms: Int = 4,
    ): PrefetchRig {
        val readScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val readReceipts = RecordingReadReceiptRepository(DataResult.Content(ReadReceiptResult()))
        val networkApi = FakeThreadApi()
        val repository =
            FakeConversationRepository(
                threadResult =
                    DataResult.Content(
                        threadSnapshot(
                            threadId = "thread-m1",
                            messages =
                                listOf(
                                    message(threadId = "thread-m1", id = "reply-1", seq = 2, body = "reply one"),
                                    message(threadId = "thread-m1", id = "reply-2", seq = 3, body = "reply two"),
                                ),
                            parentMessage = message(threadId = "channel-1", id = "m1", seq = 1, body = "parent"),
                            conversation =
                                conversationSummary("thread-m1").copy(
                                    kind = ConversationKind.Thread,
                                    channelId = ChannelId("thread-m1"),
                                    thread =
                                        ThreadConversation(
                                            parentChannelId = ChannelId("channel-1"),
                                            parentMessageId = MessageId("m1"),
                                            streamChannelId = ChannelId("thread-m1"),
                                        ),
                                ),
                        )
                    )
            )
        val payloadStore =
            SharedThreadPayloadStore(
                backgroundScope,
                maxConcurrentPrewarms = maxConcurrentPrewarms,
                prewarmStartIntervalMillis = 0L,
                prewarmReadyTimeSource = readyClock,
            )
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = networkApi,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                selectedServerStore = SelectedServerStore(RaftShellStoreScope.create("sync-core-prefetch", "server-1")),
                conversationRepository = repository,
                payloadStore = payloadStore,
                readReceiptCoordinator = ReadReceiptCoordinator(scope = readScope, repository = readReceipts),
                readReceiptOwnerFactory = { serverId, accountId -> ReadReceiptOwner("production", accountId, serverId) },
            )
        val target =
            SyncCorePrefetchTarget(
                serverId = "server-1",
                kind = SyncCorePrefetchKind.ReplyThread,
                channelId = "thread-m1",
                parentChannelId = "channel-1",
                parentMessageId = "m1",
                replyCount = 2,
                unread = true,
            )
        return PrefetchRig(payloadStore, readScope, readReceipts, networkApi, repository, dataSource, target)
    }

    @Test
    fun aFailedPrewarmTakeoverDoesNotJoinAPrefetchFlightWhoseReadIsUnsent() = runTest {
        // Review 4 of #6663: takeOverFailedPrewarm joined any in-flight prewarm, a prefetch's included, without taking
        // it over and without a timeout: the open waited behind the background lane / burst cap.
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    val ticket = request.beginRequest() // queued behind the burst cap: not sent
                    held.await()
                    ticket?.close()
                    DataResult.Content(replyPayload(parentMessageId = "m-prefetch", threadId = "thread-1"))
                }
            }
        runCurrent()
        var ownFetches = 0

        val open =
            async {
                store.takeOverFailedPrewarm("server-1", "thread-1", "owner-1") {
                    ownFetches += 1
                    DataResult.Content(replyPayload(parentMessageId = "m-open", threadId = "thread-1"))
                }
            }
        runCurrent()

        assertTrue(open.isCompleted, "the open fetched itself without waiting for the prefetch")
        assertEquals(1, ownFetches)
        assertFalse(request.takenOverByOpen)
        held.complete(Unit)
        prefetch.await()
    }

    @Test
    fun aFailedPrewarmTakeoverTakesOverAPrefetchFlightWithNothingUnsent() = runTest {
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    request.beginRequest()?.markSent()
                    held.await()
                    DataResult.Content(replyPayload(parentMessageId = "m-prefetch", threadId = "thread-1"))
                }
            }
        runCurrent()
        var ownFetches = 0

        val open =
            async {
                store.takeOverFailedPrewarm("server-1", "thread-1", "owner-1") {
                    ownFetches += 1
                    DataResult.Content(replyPayload(parentMessageId = "m-open", threadId = "thread-1"))
                }
            }
        runCurrent()
        assertTrue(request.takenOverByOpen, "joined and taken over: its later reads go out as the open's")
        held.complete(Unit)

        assertIs<DataResult.Content<RaftThreadScreenPayload>>(open.await())
        assertEquals(0, ownFetches)
        prefetch.await()
    }

    @Test
    fun aFailedPrewarmTakeoverWhoseJoinedFlightIsCancelledFetchesItself() = runTest {
        // Review 4 of #6663: another open's promote cancelled the flight the takeover awaited, and the
        // CancellationException escaped the still-active open, which silently got no data.
        val store = SharedThreadPayloadStore(backgroundScope, maxConcurrentPrewarms = 1, prewarmStartIntervalMillis = 0L)
        val hold = CompletableDeferred<Unit>()
        val blocker =
            async {
                store.prewarm("server-1", "thread-0", "owner-1") {
                    hold.await()
                    DataResult.Content(replyPayload(parentMessageId = "m0", threadId = "thread-0"))
                }
            }
        runCurrent()
        val queued =
            async {
                runCatching {
                    store.prewarm("server-1", "thread-1", "owner-1") {
                        DataResult.Content(replyPayload(parentMessageId = "m-queued", threadId = "thread-1"))
                    }
                }
            }
        runCurrent()
        var ownFetches = 0
        val open =
            async {
                store.takeOverFailedPrewarm("server-1", "thread-1", "owner-1") {
                    ownFetches += 1
                    DataResult.Content(replyPayload(parentMessageId = "m-open", threadId = "thread-1"))
                }
            }
        runCurrent()
        assertFalse(open.isCompleted, "it waits on the queued prewarm")

        assertTrue(store.promoteQueuedPrewarm("server-1", "thread-1", "owner-1"), "another open cancels it")
        runCurrent()

        assertIs<DataResult.Content<RaftThreadScreenPayload>>(open.await())
        assertEquals(1, ownFetches)
        queued.await()
        hold.complete(Unit)
        blocker.await()
    }

    @Test
    fun aJoinIsRefusedWhenThePrefetchWasAborted() = runTest {
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    request.beginRequest()?.markSent() // on the wire: nothing unsent
                    held.await()
                    DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                }
            }
        runCurrent()
        request.abort() // the app went to the background, the flag turned off

        val join = store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1")

        assertEquals(SharedThreadPrewarmJoinOutcome.PrefetchHeld, join.outcome, "its next read would fail: the open fetches itself")
        assertEquals(null, join.result)
        assertFalse(request.takenOverByOpen)
        held.complete(Unit)
        prefetch.await()
    }

    @Test
    fun aJoinThatTookThePrefetchOverAndTimedOutGivesItBackToTheQueue() = runTest {
        // Review 4 of #6663: after the timeout the detached flight kept sending at the open's priority, and neither an
        // abort nor the kill switch could stop it.
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L, prewarmJoinTimeoutMillis = 1_000L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val held = CompletableDeferred<Unit>()
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    request.beginRequest()?.markSent()
                    held.await()
                    DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                }
            }
        runCurrent()
        val join = async { store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1") }
        runCurrent()
        assertTrue(request.takenOverByOpen)

        advanceTimeBy(1_001)
        runCurrent()

        assertEquals(SharedThreadPrewarmJoinOutcome.JoinTimedOut, join.await().outcome)
        assertFalse(request.takenOverByOpen, "background work again")
        request.abort()
        assertTrue(request.aborted, "an abort or the kill switch stops its later reads")
        held.complete(Unit)
        prefetch.await()
    }
}
