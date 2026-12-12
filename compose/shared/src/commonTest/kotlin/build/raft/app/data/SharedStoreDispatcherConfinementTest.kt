package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.network.sync.ReadStateV1Fact
import build.raft.app.network.sync.ReadStateV1ProductionOwner
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import build.raft.app.network.sync.SyncCoreViewerWriteSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies that all production state-mutating entry points on [SharedHomeStore] and
 * [SharedActivityStore] confine their `_state` writes to [RaftStoreThreading.dispatcher] even when
 * invoked from the platform main thread or arbitrary `Dispatchers.Default` workers.
 */
@OptIn(RaftCoreInternalApi::class)
class SharedStoreDispatcherConfinementTest {
    @Test
    fun sharedHomeStoreConfinesRealtimeLocalWritesAndResetToStoreDispatcher() = runBlocking {
        val violationsLock = SynchronizedObject()
        val violations = mutableListOf<RaftStoreThreadingViolation>()
        val previousHandler = RaftStoreThreading.violationHandler
        RaftStoreThreading.installViolationHandler { violation ->
            synchronized(violationsLock) { violations += violation }
        }
        val storeScope = RaftStoreThreading.newScope()
        val simulatedMain = raftSimulatedMainThreadDispatcherForTest(Dispatchers.Default)
        val envId = "https://api.raft.build"
        val owner =
            SyncCoreLocalWriteOwner(
                environmentId = envId,
                serverId = "server-1",
                principalId = "user-1",
            )
        val viewer =
            MemberProfile(
                id = MemberId("user-1"),
                displayName = "Me",
                handle = "me",
                kind = MemberKind.Human,
                presence = Presence.Active,
            )
        val peer =
            MemberProfile(
                id = MemberId("user-2"),
                displayName = "Peer",
                handle = "peer",
                kind = MemberKind.Human,
                presence = Presence.Active,
            )
        val initialSnapshot =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "One", unreadCount = 2),
                currentMember = viewer,
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("channel-1"),
                            channelId = ChannelId("channel-1"),
                            name = "general",
                            unreadCount = 2,
                            unreadCountKnown = true,
                            lastMessageId = MessageId("m-10"),
                            lastMessageSeq = 10L,
                            lastMessagePreview = "initial",
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 2,
                serverUnreadCounts = mapOf("server-1" to 2),
            )
        val session = authSessionFixture()
        val store =
            SharedHomeStore(
                authStore = InMemoryRaftAuthSessionStore(session),
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = InMemoryRaftAuthSessionStore(session),
                        api = GatedChannelsHomeApi(gateFromCall = Int.MAX_VALUE),
                        parseHome = { _, _ -> DataResult.Content(initialSnapshot) },
                    ),
                scope = storeScope,
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(envId, accountId, serverId)
                },
            )
        try {
            withContext(simulatedMain) {
                assertFalse(RaftStoreThreading.isOnStoreDispatcher)
                store.accept(SharedHomeIntent.Start)
            }
            withTimeout(5_000L) {
                store.state.first { it.content is SharedHomeContentState.Content }
            }

            // 1. Live realtime MessageNew via accept() from simulated main thread.
            val liveMessage =
                Message(
                    id = MessageId("m-11"),
                    threadId = ThreadId("channel-1"),
                    channelId = ChannelId("channel-1"),
                    seq = 11L,
                    author = peer,
                    timestampLabel = "2026-12-08T10:14:34Z",
                    body = "live realtime hello",
                )
            withContext(simulatedMain) {
                store.accept(SharedHomeIntent.ApplyRealtimeEvent("server-1", MessageNew(liveMessage)))
            }
            val afterRealtime =
                withTimeout(5_000L) {
                    store.state.first { state ->
                        (state.content as? SharedHomeContentState.Content)
                            ?.snapshot
                            ?.channels
                            ?.singleOrNull()
                            ?.lastMessageId == MessageId("m-11")
                    }
                }
            assertEquals(
                "live realtime hello",
                (afterRealtime.content as SharedHomeContentState.Content).snapshot.channels.single().lastMessagePreview,
            )

            // 2. Optimistic local send from simulated main thread.
            withContext(simulatedMain) {
                store.applyLocalMessageWrite(
                    SyncCoreLocalMessageWrite.OptimisticSendStaged(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        localMessageId = "local-12",
                        randomId = "rand-12",
                        body = "optimistic from main",
                        timestampLabel = "2026-12-08T10:14:57Z",
                        author = viewer,
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { state ->
                    (state.content as? SharedHomeContentState.Content)
                        ?.snapshot
                        ?.channels
                        ?.singleOrNull()
                        ?.lastMessageId == MessageId("local-12")
                }
            }

            // 3. Confirmed local send from DefaultDispatcher worker.
            val confirmed =
                Message(
                    id = MessageId("m-12"),
                    threadId = ThreadId("channel-1"),
                    channelId = ChannelId("channel-1"),
                    seq = 12L,
                    author = viewer,
                    timestampLabel = "2026-12-08T10:14:58Z",
                    body = "optimistic from main",
                )
            withContext(Dispatchers.Default) {
                assertFalse(RaftStoreThreading.isOnStoreDispatcher)
                store.applyLocalMessageWrite(
                    SyncCoreLocalMessageWrite.SendConfirmed(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        localMessageId = "local-12",
                        randomId = "rand-12",
                        message = confirmed,
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { state ->
                    (state.content as? SharedHomeContentState.Content)
                        ?.snapshot
                        ?.channels
                        ?.singleOrNull()
                        ?.lastMessageId == MessageId("m-12")
                }
            }

            // 4. Local ViewerState write + ReadReceiptPrediction + ReadStateV1 projection from off-dispatcher threads.
            withContext(Dispatchers.Default) {
                store.applyLocalViewerStateWrite(
                    SyncCoreViewerStateWrite.MarkedUnread(
                        owner = owner,
                        channelId = ChannelId("channel-1"),
                        unreadCount = 2,
                        source = SyncCoreViewerWriteSource.Activity,
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { state ->
                    (state.content as? SharedHomeContentState.Content)
                        ?.snapshot
                        ?.channels
                        ?.singleOrNull()
                        ?.unreadCount == 2
                }
            }
            withContext(simulatedMain) {
                store.dispatch(
                    SharedHomeIntent.ApplyReadReceiptPrediction(
                        ReadReceiptPrediction(
                            owner = ReadReceiptOwner(envId, "user-1", "server-1"),
                            channelId = ChannelId("channel-1"),
                            revision = 1L,
                            target = ReadReceiptTarget.All,
                        )
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { state ->
                    (state.content as? SharedHomeContentState.Content)
                        ?.snapshot
                        ?.channels
                        ?.singleOrNull()
                        ?.unreadCount == 0
                }
            }
            withContext(Dispatchers.Default) {
                store.applyReadStateV1Projection(
                    owner = ReadStateV1ProductionOwner(envId, "user-1", "server-1"),
                    fact = ReadStateV1Fact(channelId = "channel-1", readStateVersion = 2L, maxReadSeq = 12L),
                )
            }

            // 5. Reset from simulated main thread.
            withContext(simulatedMain) {
                store.reset()
            }
            withTimeout(5_000L) {
                store.state.first { it == SharedHomeState() }
            }

            val observed = synchronized(violationsLock) { violations.toList() }
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.WriteOffStoreDispatcher },
                "Expected zero SharedHomeStore WriteOffStoreDispatcher violations, got: $observed",
            )
        } finally {
            store.clear()
            storeScope.cancel()
            RaftStoreThreading.installViolationHandler(previousHandler)
        }
    }

    @Test
    fun sharedActivityStoreConfinesDispatchRealtimeLocalWritesAndResetToStoreDispatcher() = runBlocking {
        val violationsLock = SynchronizedObject()
        val violations = mutableListOf<RaftStoreThreadingViolation>()
        val previousHandler = RaftStoreThreading.violationHandler
        RaftStoreThreading.installViolationHandler { violation ->
            synchronized(violationsLock) { violations += violation }
        }
        val storeScope = RaftStoreThreading.newScope()
        val simulatedMain = raftSimulatedMainThreadDispatcherForTest(Dispatchers.Default)
        val envId = "https://api.raft.build"
        val owner =
            SyncCoreLocalWriteOwner(
                environmentId = envId,
                serverId = "server-1",
                principalId = "user-1",
            )
        val viewer =
            MemberProfile(
                id = MemberId("user-1"),
                displayName = "Me",
                handle = "me",
                kind = MemberKind.Human,
                presence = Presence.Active,
            )
        val peer =
            MemberProfile(
                id = MemberId("user-2"),
                displayName = "Peer",
                handle = "peer",
                kind = MemberKind.Human,
                presence = Presence.Active,
            )
        val initialRow =
            InboxItem(
                key = "channel:channel-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("channel-1"),
                channelName = "general",
                unreadCount = 2,
                lastMessageId = MessageId("m-10"),
                lastMessagePreview = "initial",
                latestActivitySeq = "10",
            )
        val inboxReads = MutableStateFlow(0)
        val servedSnapshot =
            MutableStateFlow(
                InboxSnapshot(
                    server = ServerSummary(ServerId("server-1"), "One", unreadCount = 2),
                    items = listOf(initialRow),
                    totalUnreadCount = 2,
                    hasMore = false,
                )
            )
        val inbox =
            FakeInboxRepository(
                // Every read answers what the server holds at that moment ([servedSnapshot]).
                initialSnapshots =
                    object : AbstractList<InboxSnapshot>() {
                        override val size: Int get() = 1

                        override fun get(index: Int): InboxSnapshot = servedSnapshot.value
                    },
                beforeInitialLoad = { callNumber -> inboxReads.value = callNumber },
            )
        val store =
            activityStore(
                scope = storeScope,
                inboxRepository = inbox,
                authStore = InMemoryRaftAuthSessionStore(authSessionFixture()),
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(envId, accountId, serverId)
                },
            )
        try {
            // 1. LoadInitial dispatched from simulated main thread.
            withContext(simulatedMain) {
                assertFalse(RaftStoreThreading.isOnStoreDispatcher)
                store.dispatch(SharedActivityIntent.LoadInitial)
            }
            withTimeout(5_000L) {
                store.state.first { it.loaded && it.items.size == 1 }
            }

            // 2. Live realtime MessageNew via applyLiveRealtime from simulated main thread.
            val liveMessage =
                Message(
                    id = MessageId("m-11"),
                    threadId = ThreadId("channel-1"),
                    channelId = ChannelId("channel-1"),
                    seq = 11L,
                    author = peer,
                    timestampLabel = "2026-12-08T10:14:46Z",
                    body = "live activity message",
                )
            withContext(simulatedMain) {
                store.applyLiveRealtime(
                    SharedActivityIntent.ApplyRealtimeEvent(
                        event = MessageNew(liveMessage),
                        allowLocalPatch = true,
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { it.items.singleOrNull()?.lastMessageId == MessageId("m-11") }
            }

            // 3. Local optimistic send from simulated main thread.
            withContext(simulatedMain) {
                store.applyLocalMessageWrite(
                    SyncCoreLocalMessageWrite.OptimisticSendStaged(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        localMessageId = "local-12",
                        randomId = "rand-12",
                        body = "optimistic activity send",
                        timestampLabel = "2026-12-08T10:14:57Z",
                        author = viewer,
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { it.items.singleOrNull()?.lastMessageId == MessageId("local-12") }
            }

            // 4. Local confirmed send from DefaultDispatcher worker.
            val confirmed =
                Message(
                    id = MessageId("m-12"),
                    threadId = ThreadId("channel-1"),
                    channelId = ChannelId("channel-1"),
                    seq = 12L,
                    author = viewer,
                    timestampLabel = "2026-12-08T10:14:58Z",
                    body = "optimistic activity send",
                )
            withContext(Dispatchers.Default) {
                assertFalse(RaftStoreThreading.isOnStoreDispatcher)
                store.applyLocalMessageWrite(
                    SyncCoreLocalMessageWrite.SendConfirmed(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        localMessageId = "local-12",
                        randomId = "rand-12",
                        message = confirmed,
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { it.items.singleOrNull()?.lastMessageId == MessageId("m-12") }
            }

            // 5. Local ViewerState write + ReadReceiptPrediction + ReadStateV1 projection from off-dispatcher threads.
            withContext(Dispatchers.Default) {
                store.applyLocalViewerStateWrite(
                    SyncCoreViewerStateWrite.MarkedUnread(
                        owner = owner,
                        channelId = ChannelId("channel-1"),
                        unreadCount = 2,
                        source = SyncCoreViewerWriteSource.Home,
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { it.items.singleOrNull()?.unreadCount == 2 }
            }
            withContext(simulatedMain) {
                store.dispatch(
                    SharedActivityIntent.ApplyReadReceiptPrediction(
                        ReadReceiptPrediction(
                            owner = ReadReceiptOwner(envId, "user-1", "server-1"),
                            channelId = ChannelId("channel-1"),
                            revision = 1L,
                            target = ReadReceiptTarget.All,
                        )
                    )
                )
            }
            withTimeout(5_000L) {
                store.state.first { it.items.singleOrNull()?.unreadCount == 0 }
            }
            withContext(Dispatchers.Default) {
                store.applyReadStateV1Projection(
                    owner = ReadStateV1ProductionOwner(envId, "user-1", "server-1"),
                    fact = ReadStateV1Fact(channelId = "channel-1", readStateVersion = 2L, maxReadSeq = 12L),
                )
            }

            // 6. Filter change via dispatch() from simulated main thread, then applyRemoteDoneOnStore from worker.
            // From here the server answers the row as the writes above left it (confirmed send m-12, read):
            // a read must never serve a copy older than the row shown, which the Done hold reads as newer
            // activity and lets back in.
            servedSnapshot.value =
                InboxSnapshot(
                    server = ServerSummary(ServerId("server-1"), "One", unreadCount = 0),
                    items =
                        listOf(
                            initialRow.copy(
                                unreadCount = 0,
                                lastMessageId = MessageId("m-12"),
                                lastMessagePreview = "optimistic activity send",
                                latestActivitySeq = "12",
                            )
                        ),
                    totalUnreadCount = 0,
                    hasMore = false,
                )
            withContext(simulatedMain) {
                store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
            }
            withTimeout(5_000L) {
                store.state.first { it.selectedFilter == InboxFilter.Unread && it.loaded && !it.loading && !it.refreshing }
            }
            // SetFilter(All) shows the cached All page at once (loaded, not loading, not refreshing)
            // and its load only marks refreshing once it runs: wait for that load to reach the
            // repository before waiting for the settled state, so the remote Done below cannot land
            // ahead of the load's answer.
            val readsBeforeAll = inboxReads.value
            withContext(simulatedMain) {
                store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.All))
            }
            withTimeout(5_000L) {
                inboxReads.first { it > readsBeforeAll }
                store.state.first {
                    it.selectedFilter == InboxFilter.All && it.loaded && !it.loading && !it.refreshing && it.items.size == 1
                }
            }
            val remoteDoneOutcome =
                withContext(Dispatchers.Default) {
                    store.applyRemoteDoneOnStore("channel-1", "12")
                }
            assertEquals(ActivityRemoteDoneOutcome.Removed, remoteDoneOutcome)
            assertTrue(store.state.value.items.isEmpty())

            // 7. Reset from simulated main thread.
            withContext(simulatedMain) {
                store.reset()
            }
            withTimeout(5_000L) {
                store.state.first { it.snapshot == null && !it.loaded }
            }
            assertNull(store.state.value.ownerServerId)

            val observed = synchronized(violationsLock) { violations.toList() }
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.WriteOffStoreDispatcher },
                "Expected zero SharedActivityStore WriteOffStoreDispatcher violations, got: $observed",
            )
        } finally {
            store.clear()
            storeScope.cancel()
            RaftStoreThreading.installViolationHandler(previousHandler)
        }
    }
}
