package build.raft.app

import build.raft.app.data.ConversationReadOnSight
import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.HomeSnapshotLookup
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.PreReadMaxReadSeqWitness
import build.raft.app.data.ReadReceiptFrontier
import build.raft.app.data.SharedThreadNetworkApi
import build.raft.app.data.ThreadSnapshot
import build.raft.app.data.authSessionFixture
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageType
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.resources.Res
import build.raft.app.resources.desc
import build.raft.app.resources.format
import build.raft.app.resources.thread_jump_unread_messages_many
import build.raft.app.resources.thread_jump_unread_messages_one
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadEntryUnreadJumpAction
import build.raft.app.thread.ThreadEntryUnreadJumpDecision
import build.raft.app.thread.ThreadEntryUnreadJumpPillModel
import build.raft.app.thread.ThreadEntryUnreadLatch
import build.raft.app.thread.ThreadLandingUnreadWitness
import build.raft.app.thread.ThreadPreReadUnreadSeed
import build.raft.app.thread.ThreadUnreadJumpMessageCandidate
import build.raft.app.thread.computePreReadLandingUnreadWitness
import build.raft.app.thread.formatThreadUnreadJumpCount
import build.raft.app.thread.mergeThreadEntryUnreadLatchWithLandingWitness
import build.raft.app.thread.projectThreadEntryUnreadJump
import build.raft.app.thread.resolveInitialThreadEntryUnreadLatch
import build.raft.app.thread.shouldAnimateThreadUnreadJump
import build.raft.app.thread.threadEntryUnreadJumpLabelDesc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Behavioral tests for `#proj-mobile:#646` (WeChat-style floating `"↑ N unread"` jump-to-first-unread
 * pill when opening a conversation at the latest message).
 */
class ThreadEntryUnreadJumpPillTest {
    private fun candidate(
        id: String,
        seq: Long,
        countable: Boolean = true,
    ) = ThreadUnreadJumpMessageCandidate(messageId = id, seq = seq, unreadCountable = countable)

    private fun serverMessage(
        id: String,
        seq: Long,
        authorId: String = "other-user",
        authorKind: MemberKind = MemberKind.Human,
        messageType: MessageType = MessageType.Chat,
        deletedAt: String? = null,
    ) = Message(
        id = MessageId(id),
        threadId = ThreadId(ChannelA),
        channelId = ChannelId(ChannelA),
        author =
            MemberProfile(
                id = MemberId(authorId),
                displayName = authorId,
                handle = authorId,
                kind = authorKind,
                presence = Presence.Active,
            ),
        seq = seq,
        timestampLabel = "2026-12-13T10:00:00Z",
        body = id,
        messageType = messageType,
        deletedAt = deletedAt,
    )

    @Test
    fun anchoredOpensNeverLatchEntryUnreadPill() {
        val (_, latch) =
            resolveInitialThreadEntryUnreadLatch(
                visitGeneration = 1L,
                openedAtLatest = false,
                homeSeed = ThreadPreReadUnreadSeed(unreadCount = 12, firstUnreadMessageId = "m10", serverMaxReadSeq = 9L),
                activitySeed = ThreadPreReadUnreadSeed(unreadCount = 12, firstUnreadMessageId = "m10"),
            )
        assertNull(latch)

        val afterRefresh =
            mergeThreadEntryUnreadLatchWithLandingWitness(
                visitGeneration = 1L,
                openedAtLatest = false,
                seed = ThreadPreReadUnreadSeed(unreadCount = 12, firstUnreadMessageId = "m10", serverMaxReadSeq = 9L),
                currentLatch = null,
                witness =
                    ThreadLandingUnreadWitness(
                        unreadCount = 12,
                        serverMaxReadSeq = 9L,
                        truncatedWindow = false,
                        firstUnreadMessageId = "m10",
                    ),
                landingEmpty = false,
                markVisibleReadDispatched = false,
            )
        assertNull(afterRefresh)
    }

    @Test
    fun preReadLandingWitnessCapturesFirstUnreadMessageIdAndPreservesPreReadLatchAfterMarkVisibleRead() {
        val page =
            listOf(
                serverMessage("m10", seq = 10L),
                serverMessage("m11-own", seq = 11L, authorId = SelfUserId),
                serverMessage("m12-sys", seq = 12L, messageType = MessageType.System),
                serverMessage("m13-del", seq = 13L, deletedAt = "2026-12-13T10:01:00Z"),
                serverMessage("m14-first-unread", seq = 14L),
                serverMessage("m15-agent", seq = 15L, authorId = "agent-1", authorKind = MemberKind.Agent),
            )
        val witness =
            computePreReadLandingUnreadWitness(
                messages = page,
                currentUserId = SelfUserId,
                serverMaxReadSeq = 10L,
                canLoadMoreBefore = true,
                canLoadMoreAfter = false,
            )
        assertEquals(2, witness.unreadCount)
        assertEquals("m14-first-unread", witness.firstUnreadMessageId)
        assertFalse(witness.truncatedWindow)

        // Fresh cold network open (no Home seed yet, MarkVisibleRead not dispatched): witness populates latch.
        val coldLatch =
            mergeThreadEntryUnreadLatchWithLandingWitness(
                visitGeneration = 2L,
                openedAtLatest = true,
                seed = ThreadPreReadUnreadSeed(),
                currentLatch = null,
                witness = witness,
                landingEmpty = false,
                markVisibleReadDispatched = false,
            )
        assertEquals(
            ThreadEntryUnreadLatch(
                visitGeneration = 2L,
                unreadCount = 2,
                firstUnreadMessageId = "m14-first-unread",
                serverMaxReadSeq = 10L,
            ),
            coldLatch,
        )

        // Warm cached open where MarkVisibleRead already fired before GET /api/channels/:id returned 0 unread:
        // pre-read Home + Activity latch is preserved instead of overwritten by post-read 0 / advanced maxReadSeq.
        val (warmSeed, warmInitial) =
            resolveInitialThreadEntryUnreadLatch(
                visitGeneration = 3L,
                openedAtLatest = true,
                homeSeed = ThreadPreReadUnreadSeed(unreadCount = 8, serverMaxReadSeq = 20L),
                activitySeed = ThreadPreReadUnreadSeed(unreadCount = 8, firstUnreadMessageId = "m21"),
            )
        val postReadWitness =
            ThreadLandingUnreadWitness(
                unreadCount = 0,
                serverMaxReadSeq = 28L,
                truncatedWindow = false,
                firstUnreadMessageId = null,
            )
        val afterPostReadRefresh =
            mergeThreadEntryUnreadLatchWithLandingWitness(
                visitGeneration = 3L,
                openedAtLatest = true,
                seed = warmSeed,
                currentLatch = warmInitial,
                witness = postReadWitness,
                landingEmpty = false,
                markVisibleReadDispatched = true,
            )
        assertEquals(
            ThreadEntryUnreadLatch(
                visitGeneration = 3L,
                unreadCount = 8,
                firstUnreadMessageId = "m21",
                serverMaxReadSeq = 20L,
            ),
            afterPostReadRefresh,
        )
    }

    @Test
    fun pillHidesAndAutoDismissesWhenAllUnreadMessagesFitInInitialViewport() {
        val messages = (1..10).map { i -> candidate("m$i", seq = i.toLong()) }
        val latch = ThreadEntryUnreadLatch(visitGeneration = 1L, unreadCount = 2, firstUnreadMessageId = "m9", serverMaxReadSeq = 8L)

        // Pre-anchor layout frame: neither flashes the pill nor prematurely auto-dismisses.
        assertEquals(
            ThreadEntryUnreadJumpDecision(pill = null, shouldAutoDismiss = false),
            projectThreadEntryUnreadJump(
                latch = latch,
                dismissed = false,
                initialBottomAnchorReady = false,
                timelineSettled = true,
                messages = messages,
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 0..5,
            ),
        )

        // Settled bottom viewport shows m5..m10 (indexes 4..9), so m9 (index 8) is already on screen!
        assertEquals(
            ThreadEntryUnreadJumpDecision(pill = null, shouldAutoDismiss = true),
            projectThreadEntryUnreadJump(
                latch = latch,
                dismissed = false,
                initialBottomAnchorReady = true,
                timelineSettled = true,
                messages = messages,
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 4..9,
            ),
        )
    }

    @Test
    fun pillShowsWhileFirstUnreadIsAboveViewportAndAutoDismissesOnceScrolledIntoView() {
        // 30 loaded messages (seq 1..30); read up to seq 15, so m16 (index 15) is the first unread (15 unreads).
        val messages = (1..30).map { i -> candidate("m$i", seq = i.toLong()) }
        val latch = ThreadEntryUnreadLatch(visitGeneration = 1L, unreadCount = 15, serverMaxReadSeq = 15L)

        // Stale yesterday cache (m1..m15, all seq <= 15) while background refresh is in flight: holds without dismissing.
        assertEquals(
            ThreadEntryUnreadJumpDecision(pill = null, shouldAutoDismiss = false),
            projectThreadEntryUnreadJump(
                latch = latch,
                dismissed = false,
                initialBottomAnchorReady = true,
                timelineSettled = false,
                messages = messages.take(15),
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 9..14,
            ),
        )

        // Fresh tail settled at bottom (m25..m30 visible, indexes 24..29): m16 (index 15) is off-screen above!
        val shown =
            projectThreadEntryUnreadJump(
                latch = latch,
                dismissed = false,
                initialBottomAnchorReady = true,
                timelineSettled = true,
                messages = messages,
                canLoadMoreBefore = true,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 24..29,
            )
        assertEquals(
            ThreadEntryUnreadJumpDecision(
                pill =
                    ThreadEntryUnreadJumpPillModel(
                        unreadCount = 15,
                        formattedCount = "15",
                        action = ThreadEntryUnreadJumpAction.ScrollToLoadedMessage(messageId = "m16", messageIndex = 15),
                    ),
                shouldAutoDismiss = false,
            ),
            shown,
        )

        // User scrolls up so m16 (index 15) enters visibleItemsInfo (indexes 15..20): auto-dismisses!
        assertEquals(
            ThreadEntryUnreadJumpDecision(pill = null, shouldAutoDismiss = true),
            projectThreadEntryUnreadJump(
                latch = latch,
                dismissed = false,
                initialBottomAnchorReady = true,
                timelineSettled = true,
                messages = messages,
                canLoadMoreBefore = true,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 15..20,
            ),
        )
    }

    @Test
    fun unloadedFirstUnreadFocusesTargetWhenIdKnownElseScrollsToOldestLoadedUnread() {
        // 80 unreads total (read up to seq 100); latest page loaded 50 messages (seq 131..180), canLoadMoreBefore = true.
        val tailWindow = (131..180).map { seq -> candidate("m$seq", seq = seq.toLong()) }

        // 1. firstUnreadMessageId ("m101") is known: tap focuses/loads context around "m101", count shows "80".
        val withKnownFirstId =
            projectThreadEntryUnreadJump(
                latch =
                    ThreadEntryUnreadLatch(
                        visitGeneration = 1L,
                        unreadCount = 80,
                        firstUnreadMessageId = "m101",
                        serverMaxReadSeq = 100L,
                    ),
                dismissed = false,
                initialBottomAnchorReady = true,
                timelineSettled = true,
                messages = tailWindow,
                canLoadMoreBefore = true,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 44..49,
            )
        assertEquals(
            ThreadEntryUnreadJumpAction.FocusUnloadedMessage("m101"),
            withKnownFirstId.pill?.action,
        )

        // 2. Only serverMaxReadSeq (100) + unreadCount (120 -> "99+") are known: tap scrolls to oldest loaded unread ("m131" at index 0).
        val withOnlyMaxReadSeq =
            projectThreadEntryUnreadJump(
                latch =
                    ThreadEntryUnreadLatch(
                        visitGeneration = 1L,
                        unreadCount = 120,
                        firstUnreadMessageId = null,
                        serverMaxReadSeq = 100L,
                    ),
                dismissed = false,
                initialBottomAnchorReady = true,
                timelineSettled = true,
                messages = tailWindow,
                canLoadMoreBefore = true,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 44..49,
            )
        assertEquals("99+", withOnlyMaxReadSeq.pill?.formattedCount)
        assertEquals(
            ThreadEntryUnreadJumpAction.ScrollToLoadedMessage(messageId = "m131", messageIndex = 0),
            withOnlyMaxReadSeq.pill?.action,
        )
        // Scrolling to index 0 while older unread pages remain unloaded does NOT prematurely auto-dismiss.
        val atLoadedTopWithMoreBefore =
            projectThreadEntryUnreadJump(
                latch =
                    ThreadEntryUnreadLatch(
                        visitGeneration = 1L,
                        unreadCount = 120,
                        firstUnreadMessageId = null,
                        serverMaxReadSeq = 100L,
                    ),
                dismissed = false,
                initialBottomAnchorReady = true,
                timelineSettled = true,
                messages = tailWindow,
                canLoadMoreBefore = true,
                canLoadMoreAfter = false,
                visibleMessageIndexes = 0..6,
            )
        assertFalse(atLoadedTopWithMoreBefore.shouldAutoDismiss)
        assertNotNull(atLoadedTopWithMoreBefore.pill)
    }

    @Test
    fun countCapAnimationThresholdAndLocalizedResourceSelection() {
        assertEquals("1", formatThreadUnreadJumpCount(1))
        assertEquals("99", formatThreadUnreadJumpCount(99))
        assertEquals("99+", formatThreadUnreadJumpCount(100))
        assertEquals("99+", formatThreadUnreadJumpCount(500))

        assertTrue(shouldAnimateThreadUnreadJump(currentFirstVisibleItemIndex = 25, targetListItemIndex = 10))
        assertFalse(shouldAnimateThreadUnreadJump(currentFirstVisibleItemIndex = 26, targetListItemIndex = 10))

        assertEquals(Res.string.thread_jump_unread_messages_one.desc(), threadEntryUnreadJumpLabelDesc(1))
        assertEquals(Res.string.thread_jump_unread_messages_many.format("5"), threadEntryUnreadJumpLabelDesc(5))
        assertEquals(Res.string.thread_jump_unread_messages_many.format("99+"), threadEntryUnreadJumpLabelDesc(120))
    }

    @Test
    fun sharedThreadStoreLatchesPreReadUnreadSurvivesMarkVisibleReadAndResetsOnConversationSwitch() = runTest {
        val baseHome = replyThreadAccessHomeSnapshot(parentChannelId = ChannelA, serverId = ServerId(ServerIdValue))
        val channelARow =
            baseHome.channels.single().copy(
                unreadCount = 14,
                unreadCountKnown = true,
                firstUnreadMessageId = MessageId("m17"),
            )
        val channelBRow =
            channelARow.copy(
                threadId = ThreadId(ChannelB),
                channelId = ChannelId(ChannelB),
                name = "random",
                unreadCount = 0,
                unreadCountKnown = true,
                firstUnreadMessageId = null,
            )
        var liveHome =
            baseHome.copy(
                channels = listOf(channelARow, channelBRow),
                unreadReadFrontiers = mapOf(ChannelA to ReadReceiptFrontier(maxReadSeq = 16L, readStateVersion = 1L)),
            )
        val releaseNetwork = CompletableDeferred<Unit>()
        val recorder =
            ReplyThreadAccessConversationRepositoryRecorder(
                replyResult = DataResult.Content(replyThreadAccessSnapshot()),
                threadResult =
                    DataResult.Content(
                        ThreadSnapshot(
                            conversation =
                                ConversationSummary(
                                    threadId = ThreadId(ChannelA),
                                    channelId = ChannelId(ChannelA),
                                    kind = ConversationKind.Channel,
                                    name = "general",
                                    joined = true,
                                    permissions = ConversationPermissions(canRead = true, canSend = true),
                                ),
                            messages = (15..30).map { seq -> serverMessage("m$seq", seq = seq.toLong()) },
                            // Simulate server GET /channels/:id arriving AFTER MarkVisibleRead advanced maxReadSeq to 30!
                            preReadMaxReadSeq = PreReadMaxReadSeqWitness(30L),
                        )
                    ),
                releaseThread = releaseNetwork,
            )
        val markedReadSeqs = mutableListOf<Pair<String, Long>>()
        val readCapturingApi =
            object : SharedThreadNetworkApi by ReplyThreadAccessNetworkApi {
                override suspend fun markChannelReadToSeq(channelId: String, seq: Long): HomeNetworkResponse {
                    markedReadSeqs += channelId to seq
                    return HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"seq":$seq}""")
                }

                override suspend fun markChannelReadAll(channelId: String): HomeNetworkResponse {
                    markedReadSeqs += channelId to -1L
                    return HomeNetworkResponse(code = 200, bodyText = "{}")
                }
            }
        val dataSource =
            testSharedThreadDataSource(
                storeScope = backgroundScope,
                networkApi = readCapturingApi,
                sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = SelfUserId, selectedServerId = ServerIdValue)),
                conversationRepository = recorder,
                homeSnapshotLookupProvider = { HomeSnapshotLookup(snapshot = liveHome, authoritative = true) },
                immediateHomeSnapshotLookupProvider = { HomeSnapshotLookup(snapshot = liveHome, authoritative = true) },
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val initialChannelAPayload =
            RaftThreadScreenPayload(
                instanceId = "thread-$ChannelA",
                sourceThreadId = ChannelA,
                streamChannelId = ChannelA,
                status = "content",
                messages =
                    (15..30).map { seq ->
                        RaftThreadMessageItem(
                            id = "m$seq",
                            authorId = "other-user",
                            authorName = "Other",
                            seq = seq.toLong(),
                            body = "m$seq",
                        )
                    },
                joined = true,
                canSend = true,
            )
        dataSource.readSession()
        assertTrue(dataSource.cachePayload(initialChannelAPayload, serverId = ServerIdValue))
        val storeScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val store =
                SharedThreadStore(
                    dataSource = dataSource,
                    scope = storeScope,
                    initialPayload = initialChannelAPayload,
                    readCoalesceTimeSource = testScheduler.timeSource,
                    readOnSight = ConversationReadOnSight(),
                    freshness = emptyFlow(),
                )

            store.dispatch(SharedThreadIntent.Start(payload = initialChannelAPayload))
            recorder.threadStarted.await()
            runCurrent()

            val initialLatch = assertNotNull(store.state.value.entryUnreadLatch)
            assertEquals(14, initialLatch.unreadCount)
            assertEquals("m17", initialLatch.firstUnreadMessageId)
            assertEquals(16L, initialLatch.serverMaxReadSeq)

            // Simulate MarkVisibleRead running on the warm cached frame and clearing Home unread count BEFORE network refresh finishes.
            store.dispatch(SharedThreadIntent.MarkVisibleRead(visibleTailIndex = null))
            runCurrent()
            assertEquals(listOf(ChannelA to 30L), markedReadSeqs)
            liveHome = liveHome.copy(channels = listOf(channelARow.copy(unreadCount = 0, firstUnreadMessageId = null), channelBRow))
            releaseNetwork.complete(Unit)
            advanceUntilIdle()

            val postRefreshLatch = assertNotNull(store.state.value.entryUnreadLatch)
            assertEquals(initialLatch.visitGeneration, postRefreshLatch.visitGeneration)
            assertEquals(14, postRefreshLatch.unreadCount)
            assertEquals("m17", postRefreshLatch.firstUnreadMessageId)
            assertEquals(16L, postRefreshLatch.serverMaxReadSeq)

            // Switching to a read conversation (ChannelB) resets the latch cleanly; switching back gets a new visitGeneration.
            recorder.releaseThread = null
            recorder.threadResult =
                DataResult.Content(
                    ThreadSnapshot(
                        conversation =
                            ConversationSummary(
                                threadId = ThreadId(ChannelB),
                                channelId = ChannelId(ChannelB),
                                kind = ConversationKind.Channel,
                                name = "random",
                                joined = true,
                                permissions = ConversationPermissions(canRead = true, canSend = true),
                            ),
                        messages = listOf(serverMessage("b1", seq = 1L)),
                        preReadMaxReadSeq = PreReadMaxReadSeqWitness(1L),
                    )
                )
            store.dispatch(
                SharedThreadIntent.Start(
                    payload =
                        RaftThreadScreenPayload(
                            instanceId = "thread-$ChannelB",
                            sourceThreadId = ChannelB,
                            streamChannelId = ChannelB,
                        )
                )
            )
            advanceUntilIdle()
            assertNull(store.state.value.entryUnreadLatch)

            // Re-entering ChannelA with 3 new unreads creates a fresh visitGeneration.
            liveHome =
                liveHome.copy(
                    channels = listOf(channelARow.copy(unreadCount = 3, firstUnreadMessageId = MessageId("m31")), channelBRow),
                    unreadReadFrontiers = mapOf(ChannelA to ReadReceiptFrontier(maxReadSeq = 30L, readStateVersion = 2L)),
                )
            recorder.threadResult =
                DataResult.Content(
                    ThreadSnapshot(
                        conversation =
                            ConversationSummary(
                                threadId = ThreadId(ChannelA),
                                channelId = ChannelId(ChannelA),
                                kind = ConversationKind.Channel,
                                name = "general",
                                joined = true,
                                permissions = ConversationPermissions(canRead = true, canSend = true),
                            ),
                        messages = (30..33).map { seq -> serverMessage("m$seq", seq = seq.toLong()) },
                        preReadMaxReadSeq = PreReadMaxReadSeqWitness(30L),
                    )
                )
            store.dispatch(SharedThreadIntent.Start(payload = initialChannelAPayload.copy(messages = emptyList())))
            advanceUntilIdle()

            val secondVisitLatch = assertNotNull(store.state.value.entryUnreadLatch)
            assertNotEquals(initialLatch.visitGeneration, secondVisitLatch.visitGeneration)
            assertEquals(3, secondVisitLatch.unreadCount)
            assertEquals("m31", secondVisitLatch.firstUnreadMessageId)
            assertEquals(30L, secondVisitLatch.serverMaxReadSeq)
        } finally {
            storeScope.cancel()
        }
    }

    private companion object {
        const val ChannelA = "channel-a"
        const val ChannelB = "channel-b"
        const val SelfUserId = "u1"
        const val ServerIdValue = "server-1"
    }
}
