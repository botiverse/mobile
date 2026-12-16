package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(RaftCoreInternalApi::class)
class SyncCoreThreadRepliesStoreTest {

    private fun page(
        serverId: String = "server-1",
        principalId: String = "u-1",
        parentScopeKind: String = "channel",
        parentScopeId: String = "ch-1",
    ): ThreadRepliesPageIdentity =
        ThreadRepliesPageIdentity(
            serverId = serverId,
            principalId = principalId,
            parentScopeKind = parentScopeKind,
            parentScopeId = parentScopeId,
        )

    private fun reply(
        seq: Long,
        content: String = "reply-$seq",
        createdAt: String = "2026-12-16T10:00:00Z",
        updatedAt: String? = null,
    ): ReplyPreview =
        ReplyPreview(
            messageId = "r-$seq",
            seq = seq,
            content = content,
            senderId = "u-$seq",
            senderType = "human",
            senderName = "User $seq",
            senderAvatarUrl = null,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )

    private fun snapshot(
        page: ThreadRepliesPageIdentity,
        parentMessageId: String,
        threadChannelId: String,
        replySeqs: List<Long>,
        replyCount: Int,
    ): ThreadRepliesAuthoritativeSnapshot =
        ThreadRepliesAuthoritativeSnapshot(
            identity = ThreadRepliesScopeIdentity(page, parentMessageId, threadChannelId),
            replies = replySeqs.map { reply(it) },
            replyCount = replyCount,
        )

    private fun threadUpdated(
        page: ThreadRepliesPageIdentity,
        parentMessageId: String,
        threadChannelId: String,
        latestReply: ReplyPreview,
        replyCount: Int,
    ): ThreadUpdated =
        ThreadUpdated(
            parentMessageId = MessageId(parentMessageId),
            threadChannelId = ChannelId(threadChannelId),
            replyCount = replyCount,
            lastReplyAt = latestReply.createdAt,
            participantIds = listOf(MemberId(latestReply.senderId)),
            latestReply = latestReply,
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

    @Test
    fun sessionPersistencePerKeyReferenceStabilityAndNoOpEmissionIsolation() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val store = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val p = page()

        val emissions = mutableListOf<Map<String, ThreadReplyScopeProjection>>()
        val collector =
            launch(UnconfinedTestDispatcher(testScheduler)) {
                store.observePageProjections("https://api.example/", p).collect { emissions += it }
            }

        store.ingestAuthoritativeSummaries(
            environmentId = "https://api.example",
            page = p,
            snapshots =
                listOf(
                    snapshot(p, "parent-1", "thread-1", listOf(1, 2), replyCount = 2),
                    snapshot(p, "parent-2", "thread-2", listOf(10), replyCount = 1),
                ),
        )
        assertEquals(2, emissions.size, "initial empty + first authoritative ingest")
        val initialParent2 = assertNotNull(emissions.last()["parent-2"])

        // Updating parent-1 must preserve exact reference identity for untouched parent-2.
        store.ingestLiveThreadUpdated(
            environmentId = "https://api.example",
            page = p,
            event = threadUpdated(p, "parent-1", "thread-1", reply(3), replyCount = 3),
        )
        assertEquals(3, emissions.size)
        assertSame(initialParent2, emissions.last()["parent-2"], "untouched parent must keep exact reference")
        assertEquals(listOf(1L, 2L, 3L), emissions.last().getValue("parent-1").model.replies.map { it.seq })
        assertEquals(3, emissions.last().getValue("parent-1").authoritativeConfirmedReplyCount)

        // Late LocalCache and stale Authoritative writes must emit ZERO new StateFlow values.
        store.seedLocalCacheWindows(
            environmentId = "https://api.example",
            page = p,
            windows =
                mapOf(
                    "parent-1" to
                        RaftCachedThreadReplyWindow(
                            threadChannelId = "thread-1",
                            model = initialThreadRepliesReadModel(listOf(reply(1)), replyCount = 1, limit = 3),
                        ),
                ),
        )
        store.ingestAuthoritativeSummaries(
            environmentId = "https://api.example",
            page = p,
            snapshots = listOf(snapshot(p, "parent-1", "thread-1", listOf(1, 2), replyCount = 2)),
        )
        assertEquals(3, emissions.size, "no-op merges must not emit into observePageProjections")

        // Detaching observer does NOT drop session projections (unlike page-private hosts).
        collector.cancel()
        val reattached = store.observePageProjections("https://api.example", p).value
        assertEquals(setOf("parent-1", "parent-2"), reattached.keys)
        assertEquals(3, reattached.getValue("parent-1").model.replyCount)

        advanceUntilIdle()
        val coldDisk = RaftThreadReplyWindowCache(storage, this).loadParents(p, listOf("parent-1", "parent-2"))
        assertEquals(listOf("r-1", "r-2", "r-3"), coldDisk.getValue("parent-1").model.replies.map { it.messageId })
        assertEquals(listOf("r-10"), coldDisk.getValue("parent-2").model.replies.map { it.messageId })
    }

    @Test
    fun peekPageProjectionsCombinesInMemoryWithWarmCacheWithoutOverwritingAuthoritative() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val p = page()
        // Pre-warm disk & cache memory with parent-1 (older count=2) and parent-2 (count=4).
        cache.record(
            listOf(
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(p, "parent-1", "thread-1"),
                    model = initialThreadRepliesReadModel(listOf(reply(1), reply(2)), replyCount = 2, limit = 3),
                    revision = 1L,
                ),
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(p, "parent-2", "thread-2"),
                    model = initialThreadRepliesReadModel(listOf(reply(2), reply(3), reply(4)), replyCount = 4, limit = 3),
                    revision = 1L,
                ),
            ),
        )
        advanceUntilIdle()

        val store = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        // Only parent-1 has an Authoritative in-memory projection (count=3).
        store.ingestAuthoritativeSummaries(
            environmentId = "env-1",
            page = p,
            snapshots = listOf(snapshot(p, "parent-1", "thread-1", listOf(1, 2, 3), replyCount = 3)),
        )

        val peeked = store.peekPageProjections("env-1", p)
        assertEquals(setOf("parent-1", "parent-2"), peeked.keys)
        assertEquals(ThreadReplyProjectionAuthority.Authoritative, peeked.getValue("parent-1").authority)
        assertEquals(3, peeked.getValue("parent-1").model.replyCount)
        assertEquals(ThreadReplyProjectionAuthority.LocalCache, peeked.getValue("parent-2").authority)
        assertEquals(4, peeked.getValue("parent-2").model.replyCount)
        assertNull(peeked.getValue("parent-2").authoritativeConfirmedReplyCount)
    }

    @Test
    fun rebaselineGenerationReplaysParkedLiveFramesRejectsStaleAndSupportsAbort() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val store = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val p = page()

        store.ingestAuthoritativeSummaries(
            environmentId = "env-1",
            page = p,
            snapshots = listOf(snapshot(p, "parent-1", "thread-1", listOf(1, 2, 3), replyCount = 3)),
        )

        val gen1 = assertNotNull(store.beginAuthoritativeRebaseline("env-1", p))
        val gen2 = assertNotNull(store.beginAuthoritativeRebaseline("env-1", p))
        assertTrue(gen2 > gen1, "store-owned generations must strictly increase")

        // Stale gen1 commit is rejected.
        assertNull(
            store.commitAuthoritativeRebaseline(
                environmentId = "env-1",
                page = p,
                generation = gen1,
                snapshots = listOf(snapshot(p, "parent-1", "thread-1", listOf(1), replyCount = 1)),
            ),
        )

        // While gen2 is in flight, reply 4 arrives live and is parked on gen2.
        store.ingestLiveThreadUpdated(
            environmentId = "env-1",
            page = p,
            event = threadUpdated(p, "parent-1", "thread-1", reply(4), replyCount = 4),
        )
        // Server rebaseline reports reply 3 was deleted (snapshot [1, 2], count=2), then parked reply 4 replays!
        val committed =
            assertNotNull(
                store.commitAuthoritativeRebaseline(
                    environmentId = "env-1",
                    page = p,
                    generation = gen2,
                    snapshots = listOf(snapshot(p, "parent-1", "thread-1", listOf(1, 2), replyCount = 2)),
                ),
            )
        val proj = committed.getValue("parent-1")
        assertEquals(listOf(1L, 2L, 4L), proj.model.replies.map { it.seq })
        assertEquals(4, proj.model.replyCount)

        // Aborted rebaseline rejects commit.
        val gen3 = assertNotNull(store.beginAuthoritativeRebaseline("env-1", p))
        store.abortAuthoritativeRebaseline("env-1", p, gen3)
        assertNull(
            store.commitAuthoritativeRebaseline(
                environmentId = "env-1",
                page = p,
                generation = gen3,
                snapshots = listOf(snapshot(p, "parent-1", "thread-1", listOf(1), replyCount = 1)),
            ),
        )
        assertEquals(listOf(1L, 2L, 4L), store.observePageProjections("env-1", p).value.getValue("parent-1").model.replies.map { it.seq })
    }

    @Test
    fun offPageLiveThreadUpdatedAndEditPreserveExistingMultiReplyDiskWindow() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val p = page()
        // Previous process stored 3 replies on disk.
        RaftThreadReplyWindowCache(storage, this).record(
            listOf(
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(p, "parent-1", "thread-1"),
                    model = initialThreadRepliesReadModel(listOf(reply(1), reply(2), reply(3)), replyCount = 3, limit = 3),
                    revision = 1L,
                ),
            ),
        )
        advanceUntilIdle()

        // Fresh process: SyncCore memory is empty; off-page live reply 4 + edit on reply 3 arrive.
        val coldCache = RaftThreadReplyWindowCache(storage, this)
        val coldStore = SyncCoreThreadRepliesStore(replyWindowCache = coldCache)
        coldStore.ingestLiveThreadUpdated(
            environmentId = "env-1",
            page = p,
            event = threadUpdated(p, "parent-1", "thread-1", reply(4), replyCount = 4),
            writeThrough = true,
        )
        coldStore.ingestLiveThreadReplyUpdated(
            environmentId = "env-1",
            page = p,
            event =
                ThreadReplyUpdated(
                    parentMessageId = MessageId("parent-1"),
                    parentChannelId = ChannelId("ch-1"),
                    parentChannelType = "channel",
                    threadChannelId = ChannelId("thread-1"),
                    messageId = MessageId("r-3"),
                    seq = 3L,
                    content = "reply-3-edited",
                    updatedAt = "2026-12-16T10:15:00Z",
                ),
            writeThrough = true,
        )
        advanceUntilIdle()

        // Next cold start must see [r-2, r-3(edited), r-4] — NOT a clobbered lone [r-4]!
        val reopened = RaftThreadReplyWindowCache(storage, this).loadParents(p, listOf("parent-1")).getValue("parent-1")
        assertEquals(listOf("r-2", "r-3", "r-4"), reopened.model.replies.map { it.messageId })
        assertEquals("reply-3-edited", reopened.model.replies[1].content)
        assertEquals(4, reopened.model.replyCount)
    }

    @Test
    fun confirmedLocalReplyPreservesExistingAuthoritativeAndFoldsOnColdPage() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val store = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val p = page()

        store.ingestAuthoritativeSummaries(
            environmentId = "env-1",
            page = p,
            snapshots = listOf(snapshot(p, "parent-1", "thread-1", listOf(1, 2), replyCount = 2)),
        )
        val updated =
            assertNotNull(
                store.ingestConfirmedLocalReply(
                    environmentId = "env-1",
                    page = p,
                    parentMessageId = "parent-1",
                    threadChannelId = "thread-1",
                    reply = reply(3, content = "my reply"),
                    replyCountAtLeast = 3,
                ),
            )
        assertEquals(ThreadReplyProjectionAuthority.Authoritative, updated.authority)
        assertEquals(3, updated.authoritativeConfirmedReplyCount)
        assertEquals(listOf(1L, 2L, 3L), updated.model.replies.map { it.seq })

        // Cold parent with no prior memory gets LocalCache authority so a full summary can still backfill.
        val coldSent =
            assertNotNull(
                store.ingestConfirmedLocalReply(
                    environmentId = "env-1",
                    page = p,
                    parentMessageId = "parent-9",
                    threadChannelId = "thread-9",
                    reply = reply(5, content = "sent on cold parent"),
                    replyCountAtLeast = 5,
                ),
            )
        assertEquals(ThreadReplyProjectionAuthority.LocalCache, coldSent.authority)
        assertNull(coldSent.authoritativeConfirmedReplyCount)
    }

    @Test
    fun isolationByEnvironmentServerPrincipalAndLifecycleDropServerClearMemory() = runTest {
        val store = SyncCoreThreadRepliesStore()
        val pageS1U1 = page(serverId = "s1", principalId = "u1")
        val pageS2U1 = page(serverId = "s2", principalId = "u1")
        val pageS1U2 = page(serverId = "s1", principalId = "u2")

        store.ingestAuthoritativeSummaries("https://staging.example", pageS1U1, listOf(snapshot(pageS1U1, "p1", "t1", listOf(1), 1)))
        store.ingestAuthoritativeSummaries("https://prod.example", pageS1U1, listOf(snapshot(pageS1U1, "p1", "t1", listOf(1, 2), 2)))
        store.ingestAuthoritativeSummaries("https://staging.example", pageS2U1, listOf(snapshot(pageS2U1, "p2", "t2", listOf(5), 1)))
        store.ingestAuthoritativeSummaries("https://staging.example", pageS1U2, listOf(snapshot(pageS1U2, "p3", "t3", listOf(7), 1)))

        // Strict environment isolation.
        assertEquals(1, store.observePageProjections("https://staging.example", pageS1U1).value.getValue("p1").model.replyCount)
        assertEquals(2, store.observePageProjections("https://prod.example", pageS1U1).value.getValue("p1").model.replyCount)

        // dropServer(s1, u1) drops s1/u1 across environments & aborts its pending rebaseline, leaving s2/u1 and s1/u2 intact.
        val pendingS1 = assertNotNull(store.beginAuthoritativeRebaseline("https://staging.example", pageS1U1))
        val observedS1U1 = store.observePageProjections("https://staging.example", pageS1U1)
        store.dropServer(serverId = "s1", principalId = "u1")

        assertTrue(observedS1U1.value.isEmpty(), "active flow for dropped server must reset synchronously to empty")
        assertTrue(store.observePageProjections("https://prod.example", pageS1U1).value.isEmpty())
        assertNull(store.commitAuthoritativeRebaseline("https://staging.example", pageS1U1, pendingS1, emptyList()))
        assertEquals(1, store.observePageProjections("https://staging.example", pageS2U1).value.size)
        assertEquals(1, store.observePageProjections("https://staging.example", pageS1U2).value.size)

        // clearMemory wipes everything and aborts remaining pending rebaselines.
        val pendingS2 = assertNotNull(store.beginAuthoritativeRebaseline("https://staging.example", pageS2U1))
        store.clearMemory()
        assertTrue(store.observePageProjections("https://staging.example", pageS2U1).value.isEmpty())
        assertTrue(store.observePageProjections("https://staging.example", pageS1U2).value.isEmpty())
        assertNull(store.commitAuthoritativeRebaseline("https://staging.example", pageS2U1, pendingS2, emptyList()))
    }

    @Test
    fun seedLocalCacheAndChildSynthesizedRespectAuthorityAndNeverWriteBackToDisk() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        val store = SyncCoreThreadRepliesStore(replyWindowCache = cache)
        val p = page()

        store.seedLocalChildSynthesized(
            environmentId = "env-1",
            page = p,
            parentMessageId = "parent-1",
            threadChannelId = "thread-1",
            model = initialThreadRepliesReadModel(listOf(reply(1)), replyCount = 1, limit = 3),
        )
        advanceUntilIdle()
        assertTrue(storage.values.isEmpty(), "local child synthesis seed must never write back to disk")
        assertEquals(
            ThreadReplyProjectionAuthority.LocalChildSynthesized,
            store.observePageProjections("env-1", p).value.getValue("parent-1").authority,
        )

        // LocalCache supersedes LocalChildSynthesized without writing back to disk.
        store.seedLocalCacheWindows(
            environmentId = "env-1",
            page = p,
            windows =
                mapOf(
                    "parent-1" to
                        RaftCachedThreadReplyWindow(
                            threadChannelId = "thread-1",
                            model = initialThreadRepliesReadModel(listOf(reply(1), reply(2)), replyCount = 2, limit = 3),
                        ),
                ),
        )
        advanceUntilIdle()
        assertTrue(storage.values.isEmpty(), "local cache seed must never write back to disk")
        assertEquals(
            ThreadReplyProjectionAuthority.LocalCache,
            store.observePageProjections("env-1", p).value.getValue("parent-1").authority,
        )
    }

    @Test
    fun planMissingReplyHydrationRespectsInFlightCooldownBatchCapAndBackoffSchedule() {
        val p = page()
        val confirmedSystemOnly =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(p, "sys-only", "t-sys"),
                model = initialThreadRepliesReadModel(emptyList(), replyCount = 4, limit = 3),
                authority = ThreadReplyProjectionAuthority.Authoritative,
                authoritativeConfirmedReplyCount = 4,
            )
        val confirmedShortRetracted =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(p, "retracted", "t-ret"),
                model = initialThreadRepliesReadModel(listOf(reply(5)), replyCount = 5, limit = 3),
                authority = ThreadReplyProjectionAuthority.Authoritative,
                authoritativeConfirmedReplyCount = 5,
            )
        val completeLocalCache =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(p, "cached-ok", "t-cok"),
                model = initialThreadRepliesReadModel(listOf(reply(1), reply(2)), replyCount = 2, limit = 3),
                authority = ThreadReplyProjectionAuthority.LocalCache,
                authoritativeConfirmedReplyCount = null,
            )
        val behindLocalCache =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(p, "cached-behind", "t-cb"),
                model = initialThreadRepliesReadModel(listOf(reply(1)), replyCount = 1, limit = 3),
                authority = ThreadReplyProjectionAuthority.LocalCache,
                authoritativeConfirmedReplyCount = null,
            )
        val synthWithUnread =
            ThreadReplyScopeProjection(
                identity = ThreadRepliesScopeIdentity(p, "synth-unread", "t-su"),
                model = initialThreadRepliesReadModel(listOf(reply(1), reply(2)), replyCount = 2, limit = 3),
                authority = ThreadReplyProjectionAuthority.LocalChildSynthesized,
                authoritativeConfirmedReplyCount = null,
            )

        val expectations =
            listOf(
                ThreadReplyHydrationExpectation("no-replies", expectedReplyCount = 0),
                ThreadReplyHydrationExpectation("local-send", expectedReplyCount = 2, hasLocalSendState = true),
                ThreadReplyHydrationExpectation("sys-only", expectedReplyCount = 4),
                ThreadReplyHydrationExpectation("retracted", expectedReplyCount = 5),
                ThreadReplyHydrationExpectation("cached-ok", expectedReplyCount = 2),
                ThreadReplyHydrationExpectation("in-flight", expectedReplyCount = 2),
                ThreadReplyHydrationExpectation("cooled-down", expectedReplyCount = 2),
                ThreadReplyHydrationExpectation("cached-behind", expectedReplyCount = 3),
                ThreadReplyHydrationExpectation("cached-behind", expectedReplyCount = 3), // duplicate parent ID
                ThreadReplyHydrationExpectation("synth-unread", expectedReplyCount = 2, unreadReplyCount = 1),
                ThreadReplyHydrationExpectation("missing-a", expectedReplyCount = 1),
                ThreadReplyHydrationExpectation("missing-b", expectedReplyCount = 1),
            )
        val projections =
            mapOf(
                "sys-only" to confirmedSystemOnly,
                "retracted" to confirmedShortRetracted,
                "cached-ok" to completeLocalCache,
                "cached-behind" to behindLocalCache,
                "synth-unread" to synthWithUnread,
            )

        val fullPlan =
            planMissingReplyHydration(
                parents = expectations,
                projections = projections,
                inFlightParentIds = setOf("in-flight"),
                cooldownParentIds = setOf("cooled-down"),
                maxBatchSize = 10,
            )
        assertEquals(listOf("cached-behind", "synth-unread", "missing-a", "missing-b"), fullPlan)

        val cappedPlan =
            planMissingReplyHydration(
                parents = expectations,
                projections = projections,
                inFlightParentIds = setOf("in-flight"),
                cooldownParentIds = setOf("cooled-down"),
                maxBatchSize = 2,
            )
        assertEquals(listOf("cached-behind", "synth-unread"), cappedPlan)

        // Unread jump target requires authoritative confirmation even when LocalCache looks full.
        val jumpPlan =
            planMissingReplyHydration(
                parents = listOf(ThreadReplyHydrationExpectation("cached-ok", expectedReplyCount = 2, isUnreadJumpTarget = true)),
                projections = projections,
            )
        assertEquals(listOf("cached-ok"), jumpPlan)

        // Backoff schedule is bounded and monotonic.
        assertEquals(2_000L, nextReplyHydrationBackoffMillis(1))
        assertEquals(4_000L, nextReplyHydrationBackoffMillis(2))
        assertEquals(8_000L, nextReplyHydrationBackoffMillis(3))
        assertEquals(16_000L, nextReplyHydrationBackoffMillis(4))
        assertEquals(30_000L, nextReplyHydrationBackoffMillis(5))
        assertEquals(30_000L, nextReplyHydrationBackoffMillis(99))
    }

    @Test
    fun confirmedLocalReplyUpgradesLocalChildSynthesizedSoDelayedLocalCacheCannotEraseIt() = runTest {
        val store = SyncCoreThreadRepliesStore()
        val p = page()

        store.seedLocalChildSynthesized(
            environmentId = "env-1",
            page = p,
            parentMessageId = "parent-1",
            threadChannelId = "thread-1",
            model = initialThreadRepliesReadModel(listOf(reply(1)), replyCount = 1, limit = 3),
        )
        val afterSend =
            assertNotNull(
                store.ingestConfirmedLocalReply(
                    environmentId = "env-1",
                    page = p,
                    parentMessageId = "parent-1",
                    threadChannelId = "thread-1",
                    reply = reply(2, content = "viewer sent reply"),
                    replyCountAtLeast = 2,
                ),
            )
        assertEquals(ThreadReplyProjectionAuthority.LocalCache, afterSend.authority)
        assertEquals(listOf(1L, 2L), afterSend.model.replies.map { it.seq })

        // A delayed stale LocalCache read carrying only [r-1] must NOT erase the viewer's confirmed reply.
        store.seedLocalCacheWindows(
            environmentId = "env-1",
            page = p,
            windows =
                mapOf(
                    "parent-1" to
                        RaftCachedThreadReplyWindow(
                            threadChannelId = "thread-1",
                            model = initialThreadRepliesReadModel(listOf(reply(1)), replyCount = 1, limit = 3),
                        ),
                ),
        )
        val held = store.observePageProjections("env-1", p).value.getValue("parent-1")
        assertEquals(listOf(1L, 2L), held.model.replies.map { it.seq })
        assertEquals(2, held.model.replyCount)
    }

    @Test
    fun localChildSynthesizedThreeRowWindowNeverClobbersFresherDiskWindowOnLiveReply() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val p = page()
        // Previous process persisted fresher replies [4, 5, 6] to disk.
        RaftThreadReplyWindowCache(storage, this).record(
            listOf(
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(p, "parent-1", "thread-1"),
                    model = initialThreadRepliesReadModel(listOf(reply(4), reply(5), reply(6)), replyCount = 6, limit = 3),
                    revision = 1L,
                ),
            ),
        )
        advanceUntilIdle()

        // Fresh process: LocalChildSynthesized holds stale 3 rows [1, 2, 3], disk is not yet loaded in cache memory.
        val coldCache = RaftThreadReplyWindowCache(storage, this)
        val coldStore = SyncCoreThreadRepliesStore(replyWindowCache = coldCache)
        coldStore.seedLocalChildSynthesized(
            environmentId = "env-1",
            page = p,
            parentMessageId = "parent-1",
            threadChannelId = "thread-1",
            model = initialThreadRepliesReadModel(listOf(reply(1), reply(2), reply(3)), replyCount = 3, limit = 3),
        )
        // Live reply 7 arrives: must fold onto disk [4, 5, 6] -> [5, 6, 7], NOT record [2, 3, 7]!
        coldStore.ingestLiveThreadUpdated(
            environmentId = "env-1",
            page = p,
            event = threadUpdated(p, "parent-1", "thread-1", reply(7), replyCount = 7),
            writeThrough = true,
        )
        advanceUntilIdle()

        val diskWindow = RaftThreadReplyWindowCache(storage, this).loadParents(p, listOf("parent-1")).getValue("parent-1")
        assertEquals(listOf(5L, 6L, 7L), diskWindow.model.replies.map { it.seq })
        assertEquals(7, diskWindow.model.replyCount)
    }

    @Test
    fun perPageParentCapEvictsOldestParentDeterministically() = runTest {
        val store = SyncCoreThreadRepliesStore(maxParentsPerPage = 2)
        val p = page()
        store.ingestAuthoritativeSummaries(
            environmentId = "env-1",
            page = p,
            snapshots =
                listOf(
                    snapshot(p, "parent-1", "thread-1", listOf(1), 1),
                    snapshot(p, "parent-2", "thread-2", listOf(2), 1),
                    snapshot(p, "parent-3", "thread-3", listOf(3), 1),
                ),
        )
        assertEquals(setOf("parent-2", "parent-3"), store.observePageProjections("env-1", p).value.keys)
    }
}
