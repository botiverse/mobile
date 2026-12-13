package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverPinnedChanged
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedHomeStoreMutationGenerationsAndRollbackTest {
    @Test
    fun concurrentTogglePinnedLateFirstResponseAndRealtimeEchoDoNotDropSecondPin() = runTest {
        val initial = SettingsServerSidebarOrderSnapshot(pinnedSortMode = "manual")
        val gateA = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val gateB = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val requests = mutableListOf<SettingsServerSidebarOrderUpdateRequest>()
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId, initial)) },
                    ),
                scope = backgroundScope,
                loadSidebarOrder = { DataResult.Content(initial) },
                updateSidebarOrder = { request ->
                    requests += request
                    if (requests.size == 1) gateA.await() else gateB.await()
                },
            )
        store.accept(SharedHomeIntent.Start)

        val pinA = launch { store.accept(SharedHomeIntent.TogglePinned("channel-1")) }
        runCurrent()
        assertEquals(listOf("channel-1"), store.sidebarOrder().pinnedChannelIds)

        val pinB = launch { store.accept(SharedHomeIntent.TogglePinned("channel-2")) }
        runCurrent()
        assertEquals(listOf("channel-1", "channel-2"), store.sidebarOrder().pinnedChannelIds)
        assertEquals(2, requests.size)

        // A stale realtime echo from A arriving while B is still in flight must not revert B.
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = "server-1",
                event =
                    PerReceiverPinnedChanged(
                        serverId = ServerId("server-1"),
                        pinned = listOf(SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1")),
                        pinnedVersion = 1L,
                    ),
            )
        )
        assertEquals(listOf("channel-1", "channel-2"), store.sidebarOrder().pinnedChannelIds)

        val bothPinned =
            initial.copy(
                pinned =
                    listOf(
                        SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1"),
                        SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-2"),
                    ),
                pinnedChannelIds = listOf("channel-1", "channel-2"),
                pinnedOrder = listOf("channel-1", "channel-2"),
            )
        val onlyAPinned =
            initial.copy(
                pinned = listOf(SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1")),
                pinnedChannelIds = listOf("channel-1"),
                pinnedOrder = listOf("channel-1"),
            )

        // B responds first, then A's outdated response arrives late.
        gateB.complete(DataResult.Content(bothPinned))
        pinB.join()
        assertEquals(listOf("channel-1", "channel-2"), store.sidebarOrder().pinnedChannelIds)

        gateA.complete(DataResult.Content(onlyAPinned))
        pinA.join()
        assertEquals(
            listOf("channel-1", "channel-2"),
            store.sidebarOrder().pinnedChannelIds,
            "late outdated response from A must not clobber B",
        )
    }

    @Test
    fun concurrentTogglePinnedFailureOfFirstRevertsOnlyFirstAndKeepsSecondPin() = runTest {
        val initial = SettingsServerSidebarOrderSnapshot(pinnedSortMode = "manual")
        val gateA = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val gateB = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val requests = mutableListOf<SettingsServerSidebarOrderUpdateRequest>()
        val failures = mutableListOf<String>()
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId, initial)) },
                    ),
                scope = backgroundScope,
                loadSidebarOrder = { DataResult.Content(initial) },
                updateSidebarOrder = { request ->
                    requests += request
                    if (requests.size == 1) gateA.await() else gateB.await()
                },
                pinUpdateFailureCallback = { failures += it },
            )
        store.accept(SharedHomeIntent.Start)

        val pinA = launch { store.accept(SharedHomeIntent.TogglePinned("channel-1")) }
        runCurrent()
        val pinB = launch { store.accept(SharedHomeIntent.TogglePinned("channel-2")) }
        runCurrent()
        assertEquals(listOf("channel-1", "channel-2"), store.sidebarOrder().pinnedChannelIds)

        gateA.complete(DataResult.Error(ScreenError(code = "pin_failed", retryable = true)))
        pinA.join()
        assertEquals(
            listOf("channel-2"),
            store.sidebarOrder().pinnedChannelIds,
            "failing A must revert only A's delta and keep B pinned",
        )
        assertEquals(listOf("Unable to update pinned channels"), failures)

        gateB.complete(
            DataResult.Content(
                initial.copy(
                    pinned = listOf(SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-2")),
                    pinnedChannelIds = listOf("channel-2"),
                    pinnedOrder = listOf("channel-2"),
                )
            )
        )
        pinB.join()
        assertEquals(listOf("channel-2"), store.sidebarOrder().pinnedChannelIds)
    }

    @Test
    fun closeDirectMessageAndReorderSidebarDuringInFlightHomeLoadAreNotRevertedWhenLoadFinishes() = runTest {
        val initial =
            SettingsServerSidebarOrderSnapshot(
                channelOrder = listOf("channel-1", "channel-2"),
                channelSortMode = "manual",
                hiddenDmIds = emptyList(),
            )
        var loadCount = 0
        val refreshHomeGate = CompletableDeferred<HomeSnapshot>()
        val refreshSidebarGate = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { payload, _ ->
                            loadCount += 1
                            if (loadCount == 1) {
                                DataResult.Content(sampleHome(payload.serverId, initial))
                            } else {
                                DataResult.Content(refreshHomeGate.await())
                            }
                        },
                    ),
                scope = backgroundScope,
                loadSidebarOrder = {
                    if (loadCount <= 1) DataResult.Content(initial) else refreshSidebarGate.await()
                },
                updateSidebarOrder = { request ->
                    val current = storeOrderSnapshot(initial, request)
                    DataResult.Content(current)
                },
            )
        store.accept(SharedHomeIntent.Start)
        assertEquals(listOf("channel-1", "channel-2"), store.sidebarOrder().channelOrder)
        assertEquals(emptyList(), store.sidebarOrder().hiddenDmIds)

        // Start a Home refresh that stays in flight with stale pre-mutation sidebarOrder.
        store.dispatch(SharedHomeIntent.Refresh)
        runCurrent()

        // User closes dm-1 and reorders channels while the older Home load is still in flight.
        store.accept(SharedHomeIntent.CloseDirectMessage("dm-1"))
        store.accept(SharedHomeIntent.ReorderSidebar(channelOrder = listOf("channel-2", "channel-1")))
        assertEquals(listOf("dm-1"), store.sidebarOrder().hiddenDmIds)
        assertEquals(listOf("channel-2", "channel-1"), store.sidebarOrder().channelOrder)

        // Older Home load finishes returning the pre-mutation sidebarOrder in both payloads.
        refreshSidebarGate.complete(DataResult.Content(initial))
        refreshHomeGate.complete(sampleHome(ServerId("server-1"), initial))
        store.awaitRealtimeSettled()
        runCurrent()

        assertEquals(
            listOf("dm-1"),
            store.sidebarOrder().hiddenDmIds,
            "older Home load must not reopen a DM closed while that load was in flight",
        )
        assertEquals(
            listOf("channel-2", "channel-1"),
            store.sidebarOrder().channelOrder,
            "older Home load must not revert a sidebar reorder performed while that load was in flight",
        )
    }

    @Test
    fun failedArchiveChannelAndCloseDirectMessagePreserveConcurrentUpdatesOnOtherConversations() = runTest {
        val initial = SettingsServerSidebarOrderSnapshot(pinnedSortMode = "manual")
        val archiveGate = CompletableDeferred<DataResult<ChannelArchiveResult>>()
        val closeGate = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        var patchCount = 0
        val failures = mutableListOf<String>()
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId, initial)) },
                    ),
                scope = backgroundScope,
                loadSidebarOrder = { DataResult.Content(initial) },
                updateSidebarOrder = { request ->
                    patchCount += 1
                    if (request.hiddenDmIds != null) {
                        closeGate.await()
                    } else {
                        DataResult.Content(storeOrderSnapshot(initial, request))
                    }
                },
                archiveChannel = { archiveGate.await() },
                pinUpdateFailureCallback = { failures += it },
            )
        store.accept(SharedHomeIntent.Start)
        store.accept(SharedHomeIntent.SelectConversation("channel-1"))

        val archiveJob = launch { store.accept(SharedHomeIntent.ArchiveChannel("channel-1")) }
        runCurrent()
        assertTrue(store.snapshot().channels.none { it.channelId == ChannelId("channel-1") })
        assertNull(store.state.value.selectedConversationId)

        // While ArchiveChannel("channel-1") is in flight, channel-2 receives a live message and gets pinned.
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = "server-1",
                event =
                    MessageNew(
                        Message(
                            id = MessageId("msg-live-2"),
                            threadId = ThreadId("channel-2"),
                            channelId = ChannelId("channel-2"),
                            seq = 42L,
                            author =
                                MemberProfile(
                                    id = MemberId("user-2"),
                                    displayName = "Peer",
                                    handle = "peer",
                                    kind = MemberKind.Human,
                                    presence = Presence.Active,
                                ),
                            timestampLabel = "2026-12-13T18:00:00Z",
                            body = "fresh concurrent update",
                        )
                    ),
            )
        )
        store.accept(SharedHomeIntent.TogglePinned("channel-2"))
        assertEquals(1, store.channel("channel-2").unreadCount)
        assertEquals("fresh concurrent update", store.channel("channel-2").lastMessagePreview)
        assertEquals(listOf("channel-2"), store.sidebarOrder().pinnedChannelIds)

        // ArchiveChannel("channel-1") fails: channel-1 returns, and channel-2's live message + pin stay intact.
        archiveGate.complete(DataResult.Error(ScreenError(code = "archive_failed", retryable = false)))
        archiveJob.join()

        assertTrue(store.snapshot().channels.any { it.channelId == ChannelId("channel-1") })
        assertEquals("channel-1", store.state.value.selectedConversationId)
        assertEquals(1, store.channel("channel-2").unreadCount)
        assertEquals("fresh concurrent update", store.channel("channel-2").lastMessagePreview)
        assertEquals(listOf("channel-2"), store.sidebarOrder().pinnedChannelIds)

        // Now start CloseDirectMessage("dm-1"), receive another live message on channel-2, then fail close.
        val closeJob = launch { store.accept(SharedHomeIntent.CloseDirectMessage("dm-1")) }
        runCurrent()
        assertEquals(listOf("dm-1"), store.sidebarOrder().hiddenDmIds)

        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = "server-1",
                event =
                    MessageNew(
                        Message(
                            id = MessageId("msg-live-3"),
                            threadId = ThreadId("channel-2"),
                            channelId = ChannelId("channel-2"),
                            seq = 43L,
                            author =
                                MemberProfile(
                                    id = MemberId("user-2"),
                                    displayName = "Peer",
                                    handle = "peer",
                                    kind = MemberKind.Human,
                                    presence = Presence.Active,
                                ),
                            timestampLabel = "2026-12-13T18:01:00Z",
                            body = "second concurrent update",
                        )
                    ),
            )
        )
        assertEquals(2, store.channel("channel-2").unreadCount)

        closeGate.complete(DataResult.Error(ScreenError(code = "close_dm_failed", retryable = true)))
        closeJob.join()

        assertEquals(emptyList(), store.sidebarOrder().hiddenDmIds)
        assertEquals(listOf("channel-2"), store.sidebarOrder().pinnedChannelIds)
        assertEquals(2, store.channel("channel-2").unreadCount)
        assertEquals("second concurrent update", store.channel("channel-2").lastMessagePreview)
        assertTrue(patchCount >= 2)
        assertEquals(listOf("Unable to archive channel", "Unable to close chat"), failures)
    }

    @Test
    fun failedMarkUnreadAndMarkReadPreserveConcurrentUnreadUpdatesOnOtherChannels() = runTest {
        val unreadGate = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val readGate = CompletableDeferred<DataResult<ReadReceiptResult>>()
        val failures = mutableListOf<String>()
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val initialHome =
            sampleHome(ServerId("server-1"), SettingsServerSidebarOrderSnapshot()).copy(
                channels =
                    listOf(
                        channelRow("channel-1", "general", unreadCount = 0),
                        channelRow("channel-2", "engineering", unreadCount = 3),
                    ),
                unreadTotal = 3,
                server = ServerSummary(ServerId("server-1"), "Slock", unreadCount = 3),
            )
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { _, _ -> DataResult.Content(initialHome) },
                    ),
                scope = backgroundScope,
                markChannelUnread = { unreadGate.await() },
                markChannelReadAll = { readGate.await() },
                pinUpdateFailureCallback = { failures += it },
            )
        store.accept(SharedHomeIntent.Start)

        // 1. MarkUnread("channel-1") optimistically bumps channel-1 to 1; meanwhile a live message arrives on channel-2.
        val markUnreadJob = launch { store.accept(SharedHomeIntent.MarkUnread("channel-1")) }
        runCurrent()
        assertEquals(1, store.channel("channel-1").unreadCount)

        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = "server-1",
                event =
                    MessageNew(
                        Message(
                            id = MessageId("msg-eng-1"),
                            threadId = ThreadId("channel-2"),
                            channelId = ChannelId("channel-2"),
                            seq = 10L,
                            author =
                                MemberProfile(
                                    id = MemberId("user-2"),
                                    displayName = "Peer",
                                    handle = "peer",
                                    kind = MemberKind.Human,
                                    presence = Presence.Active,
                                ),
                            timestampLabel = "2026-12-13T18:02:00Z",
                            body = "new in engineering",
                        )
                    ),
            )
        )
        assertEquals(4, store.channel("channel-2").unreadCount)

        unreadGate.complete(DataResult.Error(ScreenError(code = "mark_unread_failed", retryable = true)))
        markUnreadJob.join()

        assertEquals(0, store.channel("channel-1").unreadCount, "failed markUnread reverts channel-1 back to 0")
        assertEquals(4, store.channel("channel-2").unreadCount, "concurrent unread on channel-2 must be preserved")
        assertEquals(4, store.snapshot().unreadTotal)

        // 2. Non-coordinator MarkRead("channel-2") clears channel-2 optimistically; meanwhile channel-1 gets a live message.
        val markReadJob = launch { store.accept(SharedHomeIntent.MarkRead("channel-2")) }
        runCurrent()
        assertEquals(0, store.channel("channel-2").unreadCount)

        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = "server-1",
                event =
                    MessageNew(
                        Message(
                            id = MessageId("msg-gen-1"),
                            threadId = ThreadId("channel-1"),
                            channelId = ChannelId("channel-1"),
                            seq = 11L,
                            author =
                                MemberProfile(
                                    id = MemberId("user-2"),
                                    displayName = "Peer",
                                    handle = "peer",
                                    kind = MemberKind.Human,
                                    presence = Presence.Active,
                                ),
                            timestampLabel = "2026-12-13T18:03:00Z",
                            body = "new in general",
                        )
                    ),
            )
        )
        assertEquals(1, store.channel("channel-1").unreadCount)

        readGate.complete(DataResult.Error(ScreenError(code = "mark_read_failed", retryable = true)))
        markReadJob.join()

        assertEquals(1, store.channel("channel-1").unreadCount, "concurrent unread on channel-1 must be preserved")
        assertEquals(4, store.channel("channel-2").unreadCount, "failed markRead restores channel-2's cleared unread")
        assertEquals(5, store.snapshot().unreadTotal)
        assertFalse(failures.isEmpty())
    }

    @Test
    fun suppressedRealtimePinDuringReorderReplaysAfterWriteFinishesAndCrossServerWriteDoesNotSuppress() = runTest {
        val initial =
            SettingsServerSidebarOrderSnapshot(
                channelOrder = listOf("channel-1", "channel-2"),
                channelSortMode = "manual",
                pinnedSortMode = "manual",
            )
        val reorderGate = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId, initial)) },
                    ),
                scope = backgroundScope,
                loadSidebarOrder = { DataResult.Content(initial) },
                updateSidebarOrder = { reorderGate.await() },
            )
        store.accept(SharedHomeIntent.Start)

        // Start a channel reorder on server-1.
        val reorderJob = launch {
            store.accept(SharedHomeIntent.ReorderSidebar(channelOrder = listOf("channel-2", "channel-1")))
        }
        runCurrent()
        assertEquals(listOf("channel-2", "channel-1"), store.sidebarOrder().channelOrder)

        // While server-1's reorder is in flight, another device pins channel-2 on server-1.
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = "server-1",
                event =
                    PerReceiverPinnedChanged(
                        serverId = ServerId("server-1"),
                        pinned = listOf(SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-2")),
                        pinnedVersion = 5L,
                    ),
            )
        )
        assertEquals(emptyList(), store.sidebarOrder().pinnedChannelIds, "suppressed while local write is in flight")

        // Switch to server-2 while server-1's write is still in flight: server-2 realtime pin must NOT be suppressed.
        store.accept(SharedHomeIntent.SelectServer(ServerId("server-2")))
        store.accept(
            SharedHomeIntent.ApplyRealtimeEvent(
                serverId = "server-2",
                event =
                    PerReceiverPinnedChanged(
                        serverId = ServerId("server-2"),
                        pinned = listOf(SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1")),
                        pinnedVersion = 2L,
                    ),
            )
        )
        assertEquals(listOf("channel-1"), store.sidebarOrder().pinnedChannelIds)

        // Switch back to server-1 and finish the reorder with a server snapshot produced BEFORE channel-2's pin.
        store.accept(SharedHomeIntent.SelectServer(ServerId("server-1")))
        reorderGate.complete(
            DataResult.Content(
                initial.copy(
                    channelOrder = listOf("channel-2", "channel-1"),
                    pinned = emptyList(),
                    pinnedChannelIds = emptyList(),
                    pinnedOrder = emptyList(),
                )
            )
        )
        reorderJob.join()

        assertEquals(listOf("channel-2", "channel-1"), store.sidebarOrder().channelOrder)
        assertEquals(
            listOf("channel-2"),
            store.sidebarOrder().pinnedChannelIds,
            "queued realtime pin must replay once server-1's in-flight mutation finishes",
        )
    }

    @Test
    fun lateFailureAfterNewerPinOrCloseDirectMessageSucceededDoesNotUndoSavedItem() = runTest {
        val initial = SettingsServerSidebarOrderSnapshot(pinnedSortMode = "manual")
        val pinGateA = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val pinGateB = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val closeGateX = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val closeGateY = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        var pinCall = 0
        var closeCall = 0
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val homeWithTwoDms =
            sampleHome(ServerId("server-1"), initial).copy(
                directMessages =
                    listOf(
                        HomeDirectMessageRow(
                            threadId = ThreadId("dm-1"),
                            channelId = ChannelId("dm-1"),
                            name = "Peer 1",
                            directMessagePeerType = "human",
                            presenceMemberId = MemberId("user-2"),
                            unreadCountKnown = true,
                        ),
                        HomeDirectMessageRow(
                            threadId = ThreadId("dm-2"),
                            channelId = ChannelId("dm-2"),
                            name = "Peer 2",
                            directMessagePeerType = "human",
                            presenceMemberId = MemberId("user-3"),
                            unreadCountKnown = true,
                        ),
                    )
            )
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { _, _ -> DataResult.Content(homeWithTwoDms) },
                    ),
                scope = backgroundScope,
                loadSidebarOrder = { DataResult.Content(initial) },
                updateSidebarOrder = { request ->
                    if (request.hiddenDmIds != null) {
                        closeCall += 1
                        if (closeCall == 1) closeGateX.await() else closeGateY.await()
                    } else {
                        pinCall += 1
                        if (pinCall == 1) pinGateA.await() else pinGateB.await()
                    }
                },
            )
        store.accept(SharedHomeIntent.Start)

        // 1. Pin channel-1 (gen 1: [channel-1]), then pin channel-2 (gen 2: [channel-1, channel-2]).
        // Gen 2 succeeds first on the server, then Gen 1 fails late -> channel-1 must remain pinned!
        val pin1 = launch { store.accept(SharedHomeIntent.TogglePinned("channel-1")) }
        runCurrent()
        val pin2 = launch { store.accept(SharedHomeIntent.TogglePinned("channel-2")) }
        runCurrent()

        pinGateB.complete(
            DataResult.Content(
                initial.copy(
                    pinned =
                        listOf(
                            SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1"),
                            SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-2"),
                        ),
                    pinnedChannelIds = listOf("channel-1", "channel-2"),
                    pinnedOrder = listOf("channel-1", "channel-2"),
                )
            )
        )
        pin2.join()
        pinGateA.complete(DataResult.Error(ScreenError(code = "pin_timeout", retryable = true)))
        pin1.join()
        assertEquals(
            listOf("channel-1", "channel-2"),
            store.sidebarOrder().pinnedChannelIds,
            "failed earlier pin must not undo a pin already persisted by a later full-list write",
        )

        // 2. Close dm-1 (gen 3: [dm-1]), then close dm-2 (gen 4: [dm-1, dm-2]).
        // Gen 4 succeeds first, then Gen 3 fails late -> dm-1 must remain hidden!
        val close1 = launch { store.accept(SharedHomeIntent.CloseDirectMessage("dm-1")) }
        runCurrent()
        val close2 = launch { store.accept(SharedHomeIntent.CloseDirectMessage("dm-2")) }
        runCurrent()

        closeGateY.complete(
            DataResult.Content(
                store.sidebarOrder().copy(hiddenDmIds = listOf("dm-1", "dm-2"))
            )
        )
        close2.join()
        closeGateX.complete(DataResult.Error(ScreenError(code = "close_timeout", retryable = true)))
        close1.join()
        assertEquals(
            listOf("dm-1", "dm-2"),
            store.sidebarOrder().hiddenDmIds,
            "failed earlier DM close must not unhide a DM already persisted by a later full-list write",
        )
    }

    @Test
    fun conflict409ReloadAppliesAuthoritativeOrderAndDroppedPinResponsePreservesSectionsVersion() = runTest {
        val initial = SettingsServerSidebarOrderSnapshot(pinnedSortMode = "manual", sectionsVersion = 1L)
        val pinGateA = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val pinGateB = CompletableDeferred<DataResult<SettingsServerSidebarOrderSnapshot>>()
        val requests = mutableListOf<SettingsServerSidebarOrderUpdateRequest>()
        val conflictReloadedOrder =
            initial.copy(
                customSections = listOf(SettingsServerSidebarCustomSection(id = "sec-server", name = "From Server")),
                sectionOrder = listOf("sec-server"),
                sectionsVersion = 9L,
            )
        var loadCount = 0
        val sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture())
        val store =
            SharedHomeStore(
                authStore = sessionStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = sessionStore,
                        api = RootEmptyHomeApi,
                        parseHome = { payload, _ -> DataResult.Content(sampleHome(payload.serverId, initial)) },
                    ),
                scope = backgroundScope,
                loadSidebarOrder = {
                    loadCount += 1
                    DataResult.Content(if (loadCount == 1) initial else conflictReloadedOrder)
                },
                updateSidebarOrder = { request ->
                    requests += request
                    when (requests.size) {
                        1 -> pinGateA.await()
                        2 -> pinGateB.await()
                        3 ->
                            DataResult.Content(
                                storeOrderSnapshot(initial, request).copy(
                                    customSections = request.customSections ?: emptyList(),
                                    sectionOrder = request.sectionOrder ?: emptyList(),
                                    sectionsVersion = 6L,
                                )
                            )
                        else -> DataResult.Error(ScreenError(code = "http_409", retryable = false))
                    }
                },
            )
        store.accept(SharedHomeIntent.Start)

        // Pin A and Pin B concurrently; B finishes first at sectionsVersion=2, then dropped A returns sectionsVersion=5.
        val pinA = launch { store.accept(SharedHomeIntent.TogglePinned("channel-1")) }
        runCurrent()
        val pinB = launch { store.accept(SharedHomeIntent.TogglePinned("channel-2")) }
        runCurrent()

        pinGateB.complete(
            DataResult.Content(
                initial.copy(
                    pinned =
                        listOf(
                            SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1"),
                            SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-2"),
                        ),
                    pinnedChannelIds = listOf("channel-1", "channel-2"),
                    pinnedOrder = listOf("channel-1", "channel-2"),
                    sectionsVersion = 2L,
                )
            )
        )
        pinB.join()
        pinGateA.complete(
            DataResult.Content(
                initial.copy(
                    pinned = listOf(SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1")),
                    pinnedChannelIds = listOf("channel-1"),
                    pinnedOrder = listOf("channel-1"),
                    sectionsVersion = 5L,
                )
            )
        )
        pinA.join()
        assertEquals(5L, store.sidebarOrder().sectionsVersion, "dropped pin response must preserve higher sectionsVersion")

        // Next section edit must send sectionsVersion = 5L.
        store.accept(SharedHomeIntent.CreateSidebarSection(name = "Local Section", emoji = null))
        assertEquals(5L, requests[2].sectionsVersion)

        // A section edit hitting http_409 must reload and apply the authoritative server order (not drop the reload).
        store.accept(SharedHomeIntent.CreateSidebarSection(name = "Conflicting Section", emoji = null))
        assertEquals(9L, store.sidebarOrder().sectionsVersion)
        assertEquals(listOf("sec-server"), store.sidebarOrder().sectionOrder)
    }

    private fun storeOrderSnapshot(
        base: SettingsServerSidebarOrderSnapshot,
        request: SettingsServerSidebarOrderUpdateRequest,
    ): SettingsServerSidebarOrderSnapshot {
        val nextPinned = request.pinned ?: base.pinned
        return base.copy(
            channelOrder = request.channelOrder ?: base.channelOrder,
            channelSortMode = request.channelSortMode ?: base.channelSortMode,
            jointChannelSortMode = request.jointChannelSortMode ?: base.jointChannelSortMode,
            dmOrder = request.dmOrder ?: base.dmOrder,
            dmSortMode = request.dmSortMode ?: base.dmSortMode,
            pinned = nextPinned,
            pinnedChannelIds = nextPinned.filter { it.kind == "channel" }.map { it.id },
            pinnedAgentIds = nextPinned.filter { it.kind == "agent" }.map { it.id },
            pinnedOrder = nextPinned.map { it.id },
            pinnedSortMode = request.pinnedSortMode ?: base.pinnedSortMode,
            hiddenDmIds = request.hiddenDmIds ?: base.hiddenDmIds,
        )
    }

    private fun SharedHomeStore.snapshot(): HomeSnapshot =
        (state.value.content as SharedHomeContentState.Content).snapshot

    private fun SharedHomeStore.sidebarOrder(): SettingsServerSidebarOrderSnapshot =
        requireNotNull(snapshot().sidebarOrder)

    private fun SharedHomeStore.channel(id: String): HomeChannelRow =
        snapshot().channels.single { it.channelId == ChannelId(id) }

    private fun channelRow(id: String, name: String, unreadCount: Int = 0): HomeChannelRow =
        HomeChannelRow(
            threadId = ThreadId(id),
            channelId = ChannelId(id),
            channelType = "channel",
            kind = ConversationKind.Channel,
            name = name,
            unreadCount = unreadCount,
            unreadCountKnown = true,
        )

    private fun sampleHome(
        serverId: ServerId,
        sidebarOrder: SettingsServerSidebarOrderSnapshot,
    ): HomeSnapshot =
        HomeSnapshot(
            server = ServerSummary(serverId, "Slock"),
            currentMember =
                MemberProfile(
                    id = MemberId("user-1"),
                    displayName = "Artin",
                    handle = "artin@slock.ai",
                    kind = MemberKind.Human,
                    presence = Presence.Active,
                ),
            channels =
                listOf(
                    channelRow("channel-1", "general"),
                    channelRow("channel-2", "engineering"),
                ),
            directMessages =
                listOf(
                    HomeDirectMessageRow(
                        threadId = ThreadId("dm-1"),
                        channelId = ChannelId("dm-1"),
                        name = "Peer",
                        directMessagePeerType = "human",
                        presenceMemberId = MemberId("user-2"),
                        unreadCountKnown = true,
                    )
                ),
            sidebarOrder = sidebarOrder,
            unreadTotal = 0,
        )
}
