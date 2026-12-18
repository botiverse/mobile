package build.raft.app.data

import build.raft.app.data.realtime.PerReceiverReadStateCheckpoint
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import build.raft.app.network.sync.ReadStateV1Fact
import build.raft.app.network.sync.ReadStateV1ProductionCanary
import build.raft.app.network.sync.ReadStateV1ProductionOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SharedHomeReadStateRealtimeOrderingTest {
    @Test
    fun selectedRealtimeCommitsBeforeProjectionWithoutWritingLegacyCheckpoint() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val commitStarted = CompletableDeferred<Unit>()
        val releaseCommit = CompletableDeferred<Unit>()
        val durable = TestReadStateV1Store(beforeCommit = { fact ->
            if (fact.readStateVersion == 2L && fact.maxReadSeq == 5L) {
                commitStarted.complete(Unit)
                releaseCommit.await()
            }
        })
        val versionStore = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        versionStore.writeReadStateCheckpoint(
            ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1"),
            PerReceiverReadStateCheckpoint(99, 99),
        )
        lateinit var store: SharedHomeStore
        var project = false
        val canary = ReadStateV1ProductionCanary(
            isEnabledForServer = { true },
            store = durable,
            onProjection = { owner, _, fact -> if (project) store.applyReadStateV1Projection(owner, fact) },
            onRebaseline = { _, _, _ -> },
            diagnostics = ReadStateV1DiagnosticOverrideController { 1_000L },
        )
        val api = ReconcileBlockingHomeApi()
        val session = sampleSession()
        store = SharedHomeStore(
            authStore = InMemoryRaftAuthSessionStore(session),
            dataSource = SharedHomeDataSource(
                sessionStore = InMemoryRaftAuthSessionStore(session),
                api = api,
                parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId)) },
                parseDispatcher = Dispatchers.Unconfined,
            ),
            scope = scope,
            perReceiverStateVersionStore = versionStore,
            readReceiptOwnerFactory = { serverId, accountId ->
                ReadReceiptOwner("production", accountId, serverId)
            },
            readStateV1Canary = canary,
        )
        store.accept(SharedHomeIntent.Start)
        store.applyReadStateV1Projection(
            ReadStateV1ProductionOwner("staging", "user-1", "server-1"),
            ReadStateV1Fact("channel-1", 50, 50),
        )
        assertEquals(99, store.projectedMaxReadSeq())
        canary.applyHydrate(
            ReadStateV1ProductionOwner("production", "user-1", "server-1"),
            "channel-1",
            1,
            10,
        )
        project = true

        val reconcile = api.blockNextChannels()
        val realtime = async {
            store.accept(
                SharedHomeIntent.ApplyRealtimeEvent(
                    "server-1",
                    PerReceiverReadStateChanged(
                        ServerId("server-1"),
                        listOf(PerReceiverReadStateScope(ChannelId("channel-1"), 5, 2)),
                    ),
                )
            )
        }
        withTimeout(1_000) { commitStarted.await() }
        assertFalse(realtime.isCompleted)
        releaseCommit.complete(Unit)
        realtime.await()
        withTimeout(1_000) { reconcile.started.await() }

        assertEquals(5, store.projectedMaxReadSeq())
        assertEquals(
            PerReceiverReadStateCheckpoint(99, 99),
            versionStore.readReadStateCheckpoint(ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1")),
        )
        scope.cancel()
    }

    @Test
    fun perReceiverReadStateImmediatelyUpdatesUnreadAndPreservesMarkedUnread() {
        val base = sampleHome(ServerId("server-1"), unreadCount = 5, lastMessageSeq = 10L)

        // Authoritative server unreadCount = 0 clears count and mention immediately.
        val cleared =
            base.withPerReceiverReadState(
                PerReceiverReadStateUpdate(
                    serverId = ServerId("server-1"),
                    memberId = MemberId("user-1"),
                    channelId = ChannelId("channel-1"),
                    version = 2L,
                    maxReadSeq = 10L,
                    unreadCount = 0,
                    markedUnread = false,
                )
            )
        assertEquals(0, cleared.channels.single().unreadCount)
        assertEquals(0, cleared.unreadTotal)
        assertFalse(cleared.isConversationMarkedUnread("channel-1"))

        // Count-0 "marked unread" preserves the dot instead of letting withConversationUnread(..., 0) clear it.
        val marked =
            base.withPerReceiverReadState(
                PerReceiverReadStateUpdate(
                    serverId = ServerId("server-1"),
                    memberId = MemberId("user-1"),
                    channelId = ChannelId("channel-1"),
                    version = 3L,
                    maxReadSeq = 10L,
                    unreadCount = 0,
                    markedUnread = true,
                )
            )
        assertEquals(0, marked.channels.single().unreadCount)
        assertTrue(marked.isConversationMarkedUnread("channel-1"))

        // When unreadCount is omitted (ReadStateV1 projection), maxReadSeq >= lastMessageSeq clears unread immediately.
        val clampedToZero =
            base.withPerReceiverReadState(
                PerReceiverReadStateUpdate(
                    serverId = ServerId("server-1"),
                    memberId = MemberId("user-1"),
                    channelId = ChannelId("channel-1"),
                    version = 4L,
                    maxReadSeq = 10L,
                    unreadCount = null,
                    markedUnread = false,
                )
            )
        assertEquals(0, clampedToZero.channels.single().unreadCount)
        assertEquals(0, clampedToZero.unreadTotal)

        // Partial read clamps unread to messages above maxReadSeq.
        val clampedPartial =
            base.withPerReceiverReadState(
                PerReceiverReadStateUpdate(
                    serverId = ServerId("server-1"),
                    memberId = MemberId("user-1"),
                    channelId = ChannelId("channel-1"),
                    version = 4L,
                    maxReadSeq = 8L,
                    unreadCount = null,
                    markedUnread = false,
                )
            )
        assertEquals(2, clampedPartial.channels.single().unreadCount)
        assertEquals(2, clampedPartial.unreadTotal)
    }

    @Test
    fun currentSharedCheckpointStillClearsStaleHomeUnreadCount() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val versionStore = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
        // Activity/Thread already recorded the read checkpoint before Home saw the realtime frame.
        versionStore.writeReadStateCheckpoint(
            ServerId("server-1"), MemberId("user-1"), ChannelId("channel-1"),
            PerReceiverReadStateCheckpoint(version = 4L, maxReadSeq = 10L),
        )
        val api = ReconcileBlockingHomeApi()
        val session = sampleSession()
        val store = SharedHomeStore(
            authStore = InMemoryRaftAuthSessionStore(session),
            dataSource = SharedHomeDataSource(
                sessionStore = InMemoryRaftAuthSessionStore(session),
                api = api,
                parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId, unreadCount = 3, lastMessageSeq = 10L)) },
                parseDispatcher = Dispatchers.Unconfined,
            ),
            scope = scope,
            perReceiverStateVersionStore = versionStore,
        )
        store.accept(SharedHomeIntent.Start)
        assertEquals(3, store.projectedUnreadCount())

        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                "server-1",
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(
                        PerReceiverReadStateScope(
                            scopeId = ChannelId("channel-1"),
                            maxReadSeq = 10L,
                            readStateVersion = 4L,
                            unreadCount = 0,
                        )
                    ),
                ),
            )
        )
        assertEquals(0, store.projectedUnreadCount())
        scope.cancel()
    }

    @Test
    fun selectedReadStateV1ProjectsServerUnreadCountAndMarkedUnreadImmediately() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val durable = TestReadStateV1Store()
        lateinit var store: SharedHomeStore
        val canary = ReadStateV1ProductionCanary(
            isEnabledForServer = { true },
            store = durable,
            onProjection = { owner, _, fact -> store.applyReadStateV1Projection(owner, fact) },
            onRebaseline = { _, _, _ -> },
            diagnostics = ReadStateV1DiagnosticOverrideController { 1_000L },
        )
        val api = ReconcileBlockingHomeApi()
        val session = sampleSession()
        store = SharedHomeStore(
            authStore = InMemoryRaftAuthSessionStore(session),
            dataSource = SharedHomeDataSource(
                sessionStore = InMemoryRaftAuthSessionStore(session),
                api = api,
                parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId, unreadCount = 4, lastMessageSeq = 12L)) },
                parseDispatcher = Dispatchers.Unconfined,
            ),
            scope = scope,
            readReceiptOwnerFactory = { serverId, accountId ->
                ReadReceiptOwner("production", accountId, serverId)
            },
            readStateV1Canary = canary,
        )
        store.accept(SharedHomeIntent.Start)
        canary.applyHydrate(
            ReadStateV1ProductionOwner("production", "user-1", "server-1"),
            "channel-1",
            1,
            8,
        )
        assertEquals(4, store.projectedUnreadCount())

        // Even while reconcile HTTP is blocked, ReadStateV1 realtime clears unreadCount immediately.
        val reconcile = api.blockNextChannels()
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                "server-1",
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(
                        PerReceiverReadStateScope(
                            scopeId = ChannelId("channel-1"),
                            maxReadSeq = 12L,
                            readStateVersion = 2L,
                            unreadCount = 0,
                            markedUnread = true,
                        )
                    ),
                ),
            )
        )
        assertEquals(0, store.projectedUnreadCount())
        assertTrue((store.state.value.content as SharedHomeContentState.Content).snapshot.isConversationMarkedUnread("channel-1"))
        reconcile.release.complete(Unit)
        scope.cancel()
    }

    @Test
    fun hiddenRealtimeEventSupersedesOlderInFlightLoadWhenHomeBecomesVisible() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val api = ReconcileBlockingHomeApi()
        val session = sampleSession()
        var homeLoads = 0
        val store = SharedHomeStore(
            authStore = InMemoryRaftAuthSessionStore(session),
            dataSource = SharedHomeDataSource(
                sessionStore = InMemoryRaftAuthSessionStore(session),
                api = api,
                parseHome = { payload, _ ->
                    homeLoads += 1
                    DataResult.Content(sampleHome(payload.serverId, unreadCount = homeLoads, lastMessageSeq = 10L + homeLoads))
                },
                parseDispatcher = Dispatchers.Unconfined,
            ),
            scope = scope,
        )
        store.accept(SharedHomeIntent.Start)
        assertEquals(1, homeLoads)

        // Hide Home, launch an in-flight load, then receive a hidden realtime message AFTER that load started.
        store.accept(SharedHomeIntent.SetSurfaceVisible(false))
        val staleLoad = api.blockNextChannels()
        store.dispatch(SharedHomeIntent.ForegroundRefresh)
        withTimeout(1_000) { staleLoad.started.await() }

        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                "server-1",
                MessageNew(
                    Message(
                        id = MessageId("m-hidden-1"),
                        threadId = ThreadId("channel-1"),
                        channelId = ChannelId("channel-1"),
                        author = MemberProfile(
                            id = MemberId("user-2"),
                            displayName = "Other",
                            handle = "other",
                            kind = MemberKind.Human,
                            presence = Presence.Active,
                        ),
                        body = "new while hidden",
                        timestampLabel = "2026-12-06T07:45:00Z",
                        seq = 20L,
                    )
                ),
            )
        )

        // Returning to Home must supersede the stale in-flight load rather than coalescing into it.
        val freshLoad = api.blockNextChannels()
        val returnJob = async { store.accept(SharedHomeIntent.SetSurfaceVisible(true)) }
        withTimeout(1_000) { freshLoad.started.await() }
        freshLoad.release.complete(Unit)
        staleLoad.release.complete(Unit)
        returnJob.await()

        assertEquals(2, homeLoads)
        scope.cancel()
    }

    private fun SharedHomeStore.projectedMaxReadSeq(): Long? =
        (state.value.content as SharedHomeContentState.Content).snapshot.channels.single().readStateMaxReadSeq

    private fun SharedHomeStore.projectedUnreadCount(): Int =
        (state.value.content as SharedHomeContentState.Content).snapshot.channels.single().unreadCount

    private fun sampleSession() = StoredAuthSession(
        user = StoredAuthUser(id = "user-1", email = "artin@slock.ai"),
        accessToken = "token-a",
        refreshToken = "token-r",
        selectedServerId = "server-1",
        servers = listOf(StoredAuthServer(id = "server-1", name = "Slock", slug = "slock")),
    )

    private fun sampleHome(
        serverId: ServerId,
        unreadCount: Int = 0,
        lastMessageSeq: Long? = null,
    ) = HomeSnapshot(
        server = ServerSummary(serverId, "Slock", unreadCount = unreadCount),
        currentMember = MemberProfile(
            id = MemberId("user-1"),
            displayName = "Artin",
            handle = "artin@slock.ai",
            kind = MemberKind.Human,
            presence = Presence.Active,
        ),
        channels = listOf(
            HomeChannelRow(
                threadId = ThreadId("channel-1"),
                channelId = ChannelId("channel-1"),
                name = "general",
                unreadCount = unreadCount,
                unreadCountKnown = true,
                lastMessageSeq = lastMessageSeq,
            )
        ),
        directMessages = emptyList(),
        unreadTotal = unreadCount,
    )

    private class ReconcileBlockingHomeApi : RaftHomeApi {
        private var nextChannels: CallGate? = null
        fun blockNextChannels() = CallGate().also { nextChannels = it }

        override suspend fun channels(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse {
            nextChannels?.also { gate ->
                nextChannels = null
                gate.started.complete(Unit)
                gate.release.await()
            }
            return HomeNetworkResponse(code = 200, bodyText = "[]")
        }

        override suspend fun directMessages(serverId: ServerId, priority: DataRequestPriority) =
            HomeNetworkResponse(code = 200, bodyText = "[]")

        override suspend fun channelUnreadCounts(serverId: ServerId, priority: DataRequestPriority) =
            HomeNetworkResponse(code = 200, bodyText = EMPTY_CHANNEL_UNREAD_SUMMARY_BODY)

        override suspend fun serverUnreadSummary(serverId: ServerId, priority: DataRequestPriority) =
            HomeNetworkResponse(code = 200, bodyText = "[]")
        override suspend fun channels(priority: DataRequestPriority): HomeNetworkResponse = error("unused")
        override suspend fun directMessages(priority: DataRequestPriority): HomeNetworkResponse = error("unused")
        override suspend fun channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse = error("unused")
        override suspend fun serverUnreadSummary(priority: DataRequestPriority): HomeNetworkResponse = error("unused")
    }

    private class CallGate {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }
}
