package build.raft.app.data

import build.raft.app.model.ActivityDoneRowKind
import build.raft.app.model.ActivityDoneUpdated
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageType
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import build.raft.app.network.sync.SyncCoreViewerStateWriteCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * #wg-mobile-sync:#619 (web parity: slock #20039 / #20046 / #20058 / #20069 / #20071):
 * - #20039: a thread or task row marked Done comes back via catch-up re-reads when a real reply
 *   arrives; an unmentioned system line does not arm reopen catch-up while a mentioning system line
 *   does.
 * - #20046: an unrelated list read while the Done catch-up's last (10 s) re-read waits does not
 *   cancel that waiting re-read.
 * - #20058: a stale, overloaded, 429, or failed read during Done reopen catch-up pauses (giving
 *   one attempt back for recovery) or retries on the reopen schedule instead of ending the chase.
 * - #20069: an unlisted `activity_done:updated` past this device's Done hold advances the local
 *   Done hold to `position` (non-joint only) so lagging answers stay hidden.
 * - #20071: an `asPressed` Done writes the pressed frontier and defers unread clearing until
 *   `activity_done:updated` confirms a stored `position` reaching every seq known for the scope.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreDoneReliabilityTest {

    private fun threadRow(
        id: String = "thread-1",
        seq: String = "10",
        preview: String = "first reply",
        unread: Int = 1,
        replyCount: Int = 1,
        senderKind: MemberKind = MemberKind.Human,
    ): InboxItem =
        threadItem(id, unreadCount = unread).copy(
            latestActivityMessageId = MessageId("msg-$seq"),
            latestActivityPreview = preview,
            latestActivityAt = "2026-12-25T10:00:00Z",
            latestActivitySenderKind = senderKind,
            latestActivitySeq = seq,
            readStateLatestActivitySeq = seq,
            doneFrontierSeq = seq,
            doneFrontierSeqPresent = true,
            replyCount = replyCount,
            isFollowing = true,
        )

    private fun channelRow(
        id: String = "channel-1",
        seq: String = "10",
        preview: String = "hello",
        unread: Int = 1,
        senderKind: MemberKind = MemberKind.Human,
        joint: Boolean = false,
    ): InboxItem =
        activityItem(id, unreadCount = unread).copy(
            channelKind = if (joint) ConversationKind.Joint else ConversationKind.Channel,
            channelType = if (joint) "joint" else "channel",
            lastMessageId = MessageId("msg-$seq"),
            latestActivityMessageId = MessageId("msg-$seq"),
            lastMessagePreview = preview,
            lastMessageAt = "2026-12-25T10:00:00Z",
            latestActivityAt = "2026-12-25T10:00:00Z",
            lastMessageSenderKind = senderKind,
            latestActivitySeq = seq,
            readStateLatestActivitySeq = seq,
            doneFrontierSeq = seq,
            doneFrontierSeqPresent = true,
        )

    private fun otherRow(): InboxItem =
        channelRow(id = "channel-other", seq = "5", preview = "other", unread = 0)

    private fun threadReplyUpdated(
        threadId: String = "thread-1",
        seq: Long = 11L,
        senderId: String = "user-2",
        senderType: String = "user",
        messageType: MessageType = MessageType.Chat,
        mentions: List<MessageMention> = emptyList(),
        channelType: String? = "thread",
    ): SharedActivityIntent.ApplyRealtimeEvent =
        SharedActivityIntent.ApplyRealtimeEvent(
            event =
                ThreadUpdated(
                    parentMessageId = MessageId("parent-$threadId"),
                    threadChannelId = ChannelId(threadId),
                    replyCount = 2,
                    lastReplyAt = "2026-12-25T10:01:00Z",
                    participantIds = emptyList(),
                    latestReply =
                        ReplyPreview(
                            messageId = "msg-$seq",
                            content = "reply $seq",
                            senderName = if (senderType == "system") "system" else "bob",
                            senderId = senderId,
                            senderType = senderType,
                            createdAt = "2026-12-25T10:01:00Z",
                            seq = seq,
                        ),
                    latestReplyMessageType = messageType,
                    latestReplyMentions = mentions,
                    parentChannelId = ChannelId("channel-parent"),
                    latestReplyChannelType = channelType,
                ),
            allowLocalPatch = true,
        )

    @Test
    fun doneThreadComesBackWhenRepliedWithoutManualRefresh() = runTest {
        val initial = threadRow(seq = "10")
        val reopened = threadRow(seq = "11", preview = "reply 11", unread = 1, replyCount = 2)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(initial, otherRow())),
                        // Background refresh right after Done succeeds.
                        snapshot(listOf(otherRow())),
                        // First live re-read lags and still omits the thread.
                        snapshot(listOf(otherRow())),
                        // 1.5 s catch-up re-read returns the reopened thread.
                        snapshot(listOf(reopened, otherRow())),
                    ),
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(initial))
        runCurrent()
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key))
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()
        val readsBeforeReply = inbox.initialLoadCount

        store.dispatch(threadReplyUpdated(seq = 11L))
        runCurrent()
        assertEquals(readsBeforeReply + 1, inbox.initialLoadCount, "event triggers first re-read")
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key), "lagging answer still omits thread")

        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(readsBeforeReply + 2, inbox.initialLoadCount, "1.5 s catch-up re-read runs")
        assertEquals(
            listOf("thread:thread-1", "channel:channel-other"),
            store.state.value.items.map(InboxItem::key),
            "reopened thread comes back automatically",
        )
        assertEquals("reply 11", store.state.value.items.first().latestActivityPreview)

        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(readsBeforeReply + 2, inbox.initialLoadCount, "no further catch-up reads once row returns")
    }

    @Test
    fun unmentionedSystemLineLeavesDoneThreadAloneWhileMentioningSystemLineChasesIt() = runTest {
        val initial = threadRow(seq = "10")
        val reopened = threadRow(seq = "12", preview = "reply 12", unread = 1, replyCount = 2, senderKind = MemberKind.System)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(initial, otherRow())),
                        snapshot(listOf(otherRow())),
                        // Re-read after unmentioned system line (no catch-up retries should follow).
                        snapshot(listOf(otherRow())),
                        // Re-read after mentioning system line lags once, then serves the row.
                        snapshot(listOf(otherRow())),
                        snapshot(listOf(reopened, otherRow())),
                    ),
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(initial))
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()
        val afterDoneReads = inbox.initialLoadCount

        // Unmentioned system line: triggers the one live reconcile, NEVER schedules reopen catch-up retries.
        store.dispatch(
            threadReplyUpdated(
                seq = 11L,
                senderId = "system",
                senderType = "system",
                messageType = MessageType.System,
                mentions = emptyList(),
            ),
        )
        runCurrent()
        assertEquals(afterDoneReads + 1, inbox.initialLoadCount)
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(afterDoneReads + 1, inbox.initialLoadCount, "unmentioned system line does not arm reopen catch-up")

        // Mentioning system line (e.g. task assigned to viewer user-1): DOES arm reopen catch-up.
        store.dispatch(
            threadReplyUpdated(
                seq = 12L,
                senderId = "system",
                senderType = "system",
                messageType = MessageType.System,
                mentions = listOf(MessageMention(type = "user", id = "user-1")),
                channelType = "task",
            ),
        )
        runCurrent()
        assertEquals(afterDoneReads + 2, inbox.initialLoadCount)
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(afterDoneReads + 3, inbox.initialLoadCount, "mentioning system line chases reopened row")
        assertEquals(listOf("thread:thread-1", "channel:channel-other"), store.state.value.items.map(InboxItem::key))
    }

    @Test
    fun unrelatedListReadDoesNotCancelWaitingTenSecondDoneCatchUpReRead() = runTest {
        val initial = threadRow(seq = "10")
        val reopened = threadRow(seq = "11", preview = "reply 11", unread = 1, replyCount = 2)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(initial, otherRow())),
                        snapshot(listOf(otherRow())), // post-Done refresh
                        snapshot(listOf(otherRow())), // event read (0 ms) -> schedules 1.5 s
                        snapshot(listOf(otherRow())), // 1.5 s read (lands at 2.5 s) -> schedules 3 s
                        snapshot(listOf(otherRow())), // 3 s read -> schedules 10 s (last attempt)
                        snapshot(listOf(otherRow())), // unrelated manual refresh during the 10 s wait!
                        snapshot(listOf(reopened, otherRow())), // 10 s read survives and brings row back
                    ),
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(initial))
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()
        val beforeReply = inbox.initialLoadCount

        store.dispatch(threadReplyUpdated(seq = 11L))
        runCurrent()
        assertEquals(beforeReply + 1, inbox.initialLoadCount)

        // Advance through the 1.5 s (throttled to 2.5 s) and 3 s retries so the 10 s last retry is armed.
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(beforeReply + 2, inbox.initialLoadCount)
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(beforeReply + 3, inbox.initialLoadCount)

        // Unrelated list read 2 s into the 10 s wait must NOT cancel the waiting 10 s re-read.
        advanceTimeBy(2_000L)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(beforeReply + 4, inbox.initialLoadCount)
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key))

        // Finish the remaining 8 s of the 10 s timer: the last re-read fires and restores the thread.
        advanceTimeBy(8_500L)
        runCurrent()
        assertEquals(beforeReply + 5, inbox.initialLoadCount, "last 10 s re-read was not cancelled")
        assertEquals(listOf("thread:thread-1", "channel:channel-other"), store.state.value.items.map(InboxItem::key))
    }

    @Test
    fun staleAndRateLimitedReadsPauseDoneCatchUpAndResumeAfterRecovery() = runTest {
        val threadJson =
            """{"kind":"thread","threadChannelId":"thread-1","channelId":"channel-parent","channelName":"general","parentChannelId":"channel-parent","parentChannelName":"general","parentMessageId":"parent-thread-1","parentMessagePreview":"parent","latestActivityMessageId":"msg-10","latestActivityPreview":"first","latestActivityAt":"2026-12-25T10:00:00Z","latestActivitySeq":"10","readState":{"kind":"present","readStateVersion":1,"maxReadSeq":"9","latestActivity":{"messageId":"msg-10","seq":"10"}},"doneFrontierSeq":"10","replyCount":1,"unreadCount":1,"isFollowing":true}"""
        val reopenedThreadJson =
            """{"kind":"thread","threadChannelId":"thread-1","channelId":"channel-parent","channelName":"general","parentChannelId":"channel-parent","parentChannelName":"general","parentMessageId":"parent-thread-1","parentMessagePreview":"parent","latestActivityMessageId":"msg-11","latestActivityPreview":"reply 11","latestActivityAt":"2026-12-25T10:01:00Z","latestActivitySeq":"11","readState":{"kind":"present","readStateVersion":2,"maxReadSeq":"10","latestActivity":{"messageId":"msg-11","seq":"11"}},"doneFrontierSeq":"11","replyCount":2,"unreadCount":1,"isFollowing":true}"""
        val otherJson =
            """{"kind":"channel","channelId":"channel-other","channelName":"other","lastMessageId":"msg-5","lastMessagePreview":"other","lastMessageAt":"2026-12-25T09:00:00Z","latestActivitySeq":"5","readState":{"kind":"present","readStateVersion":1,"maxReadSeq":"5","latestActivity":{"messageId":"msg-5","seq":"5"}},"doneFrontierSeq":"5","unreadCount":0}"""
        fun page(vararg items: String): HomeNetworkResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"items":[${items.joinToString(",")}],"totalCount":${items.size},"totalUnreadCount":${if (items.size > 1) 1 else 0},"hasMore":false}""",
            )
        val rateLimited =
            HomeNetworkResponse(
                code = 429,
                bodyText = null,
                errorBodyText = """{"error":"Too many requests"}""",
                responseHeaders = mapOf("Retry-After" to listOf("5")),
            )
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(
                    page(threadJson, otherJson), // LoadInitial
                    page(otherJson), // post-Done refresh
                    page(otherJson), // reply live read (lags) -> schedules 1.5 s
                    rwStaleInboxResponse(page(otherJson), reason = "rw_slow"), // 1.5 s read gets stale -> pauses for recovery (5 s)
                    rateLimited, // recovery gets 429 -> stays paused for Retry-After (5 s)
                    page(otherJson), // next recovery is clean, still lacks thread -> resumes catch-up!
                    page(reopenedThreadJson, otherJson), // resumed catch-up brings reopened thread back
                ),
            )
        val session = InMemoryRaftAuthSessionStore(sampleSession())
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = RealInboxRepository(session, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler)),
                authStore = session,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                staleRecoveryDelayMillis = { _, retryAfter -> retryAfter ?: 5_000L },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val row = store.state.value.items.first { it.key == "thread:thread-1" }
        store.dispatch(SharedActivityIntent.MarkDone(row))
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()
        val beforeReply = network.requestTimes.size

        store.dispatch(threadReplyUpdated(seq = 11L))
        runCurrent()
        assertEquals(beforeReply + 1, network.requestTimes.size)

        // 1.5 s retry (throttled to 2.5 s) hits stale -> pauses reopen wait, hands off to staleRecovery (5 s).
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(beforeReply + 2, network.requestTimes.size)
        assertTrue(store.state.value.stale)

        // 5 s recovery hits 429 (Retry-After: 5 s) -> still paused, hands off to next recovery.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(beforeReply + 3, network.requestTimes.size)
        assertTrue(store.state.value.stale)

        // Next 5 s recovery is clean, still lacks thread -> resumes catch-up (1.5 s -> throttled 2.5 s).
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(beforeReply + 4, network.requestTimes.size)
        assertFalse(store.state.value.stale)
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key))

        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(beforeReply + 5, network.requestTimes.size, "resumed catch-up re-read ran")
        assertEquals(
            listOf("thread:thread-1", "channel:channel-other"),
            store.state.value.items.map(InboxItem::key),
            "reopened thread returned after stale + 429 recovery",
        )
    }

    @Test
    fun nonStaleExceptionDuringDoneCatchUpDoesNotEndTheChase() = runTest {
        val initial = threadRow(seq = "10")
        val reopened = threadRow(seq = "11", preview = "reply 11", unread = 1, replyCount = 2)
        var calls = 0
        val repo =
            object : InboxRepository by FakeInboxRepository(emptyList()) {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    calls += 1
                    return when (calls) {
                        1 -> DataResult.Content(snapshot(listOf(initial, otherRow())))
                        2 -> DataResult.Content(snapshot(listOf(otherRow()))) // post-Done refresh
                        3 -> DataResult.Content(snapshot(listOf(otherRow()))) // reply read (lags) -> schedules 1.5 s
                        4 -> throw IllegalStateException("transient transport failure") // 1.5 s throws -> must NOT cancel reopen chase
                        else -> DataResult.Content(snapshot(listOf(reopened, otherRow()))) // 3 s retry succeeds
                    }
                }
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = repo,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(initial))
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()

        store.dispatch(threadReplyUpdated(seq = 11L))
        runCurrent()
        assertEquals(3, calls)

        // 1.5 s retry (throttled to 2.5 s) throws; catch-up schedules the 3 s retry instead of stopping.
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(4, calls)
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key))

        advanceTimeBy(3_500L)
        runCurrent()
        assertEquals(5, calls, "next reopen retry ran after exception")
        assertEquals(listOf("thread:thread-1", "channel:channel-other"), store.state.value.items.map(InboxItem::key))
    }

    @Test
    fun unlistedActivityDoneUpdatedAdvancesLocalDoneHoldOverExtendedSystemLines() = runTest {
        val pressed = channelRow(id = "ch-1", seq = "10", preview = "hello")
        val laggingAtSystemLine = channelRow(id = "ch-1", seq = "11", preview = "system note", senderKind = MemberKind.System)
        val genuinelyNewer = channelRow(id = "ch-1", seq = "12", preview = "real follow-up", senderKind = MemberKind.Human)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(pressed, otherRow())),
                        snapshot(listOf(otherRow())), // post-Done refresh
                        snapshot(listOf(laggingAtSystemLine, otherRow())), // lagging read at extended seq 11 -> must stay hidden
                        snapshot(listOf(genuinelyNewer, otherRow())), // newer seq 12 -> lifts hold
                    ),
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(pressed))
        runCurrent()
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key))

        // Server extended Done past system line at seq 11 and broadcast activity_done:updated while row is unlisted.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = ServerId("server-1"),
                    done = true,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-1",
                    position = "11",
                ),
            ),
        )
        runCurrent()

        // Lagging list answer serving seq 11 stays suppressed by the advanced Done hold.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(
            listOf("channel:channel-other"),
            store.state.value.items.map(InboxItem::key),
            "advanced Done hold suppresses lagging answer at extended position 11",
        )

        // Genuinely newer message at seq 12 lifts the hold.
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(
            listOf("channel:ch-1", "channel:channel-other"),
            store.state.value.items.map(InboxItem::key),
            "seq 12 past extended position 11 lifts the hold",
        )
    }

    @Test
    fun unlistedActivityDoneUpdatedDoesNotMoveJointDoneHold() {
        val overlay = ActivityLocalMutationOverlay(nowMillis = { 1_000L })
        val owner = ActivityOverlayOwner("server-1", "user-1")
        val jointRow = channelRow(id = "joint-1", seq = "10", joint = true)
        overlay.remember(owner, jointRow)?.let { gen -> overlay.confirm(owner, jointRow.key, gen) }

        assertFalse(
            overlay.advanceDoneHoldIfBehind(owner, jointRow.key, "15"),
            "joint Done holds do not compare seqs and must never advance by position",
        )

        val frontierHold = ActivityDoneFrontierHold(nowMillis = { 1_000L })
        val jointNoMarkerRow = jointRow.copy(readStateLatestActivitySeq = null)
        frontierHold.hold(owner, jointNoMarkerRow)
        assertFalse(
            frontierHold.releaseIfBehind(owner, jointNoMarkerRow.key, "15"),
            "joint no-marker Done frontier holds must never be released/promoted by position",
        )
        assertTrue(frontierHold.contains(owner, jointNoMarkerRow.key))
    }

    @Test
    fun asPressedDoneWritesPressedFrontierAndClearsUnreadOnlyWhenDonePositionCoversKnownSeqs() = runTest {
        val pressed = channelRow(id = "ch-1", seq = "10", preview = "hello", unread = 2)
        val withSystemLine = channelRow(id = "ch-1", seq = "11", preview = "system line", unread = 2, senderKind = MemberKind.System)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(withSystemLine, otherRow())),
                        snapshot(listOf(otherRow())), // post-Done refresh
                    ),
            )
        var unreadChangedCount = 0
        val publishedWrites = mutableListOf<SyncCoreViewerStateWrite>()
        val coordinator = SyncCoreViewerStateWriteCoordinator(onWrite = { publishedWrites += it })
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                onUnreadCountsChanged = { unreadChangedCount += 1 },
                readReceiptOwnerFactory = { serverId, userId -> ReadReceiptOwner("env", serverId, userId) },
                nowMillis = { testScheduler.currentTime },
            ).apply {
                updateRuntimeIntegrations(viewerStateWriteCoordinator = coordinator)
            }
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        // Mark Done as pressed (seq 10) while the store lists the row at seq 11 (unseen system line).
        store.dispatch(
            SharedActivityIntent.MarkDone(
                item = pressed,
                commitTrigger = ActivityDoneCommitTrigger.SystemLine,
                asPressed = true,
            ),
        )
        runCurrent()

        assertEquals<List<InboxDoneFrontier>>(listOf(InboxDoneFrontier.Storage("10")), inbox.doneFrontiers, "writes the pressed frontier, not 11")
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key), "removes the listed row optimistically")
        assertEquals(0, unreadChangedCount, "does not clear unread before activity_done:updated confirms coverage")
        assertTrue(publishedWrites.isEmpty(), "does not publish MarkedDone viewer write prematurely")

        // A live reply arrives on the conversation at seq 12 before activity_done:updated settles.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    Message(
                        id = MessageId("msg-12"),
                        threadId = ThreadId("ch-1"),
                        channelId = ChannelId("ch-1"),
                        seq = 12L,
                        author = MemberProfile(MemberId("user-2"), "Bob", "bob", MemberKind.Human),
                        timestampLabel = "2026-12-25T10:02:00Z",
                        body = "real reply",
                    ),
                ),
            ),
        )
        runCurrent()

        // Server stored the pressed Done at position 11 (< live seq 12): unread MUST stay uncleared.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = ServerId("server-1"),
                    done = true,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-1",
                    position = "11",
                ),
            ),
        )
        runCurrent()
        assertEquals(0, unreadChangedCount, "position 11 does not cover live message 12")
        assertTrue(publishedWrites.isEmpty())

        // A later Done covers through 12 -> now unread clears cleanly.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = ServerId("server-1"),
                    done = true,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-1",
                    position = "12",
                ),
            ),
        )
        runCurrent()
        assertEquals(1, unreadChangedCount, "covering position 12 clears unread once")
        assertEquals(1, publishedWrites.filterIsInstance<SyncCoreViewerStateWrite.MarkedDone>().size)
        assertEquals(ChannelId("ch-1"), publishedWrites.filterIsInstance<SyncCoreViewerStateWrite.MarkedDone>().single().channelId)
    }

    @Test
    fun failedAsPressedDoneForgetsAwaitingEntrySoStrayDoneEventDoesNotClearUnread() = runTest {
        val pressed = channelRow(id = "ch-1", seq = "10", preview = "hello", unread = 2)
        val withSystemLine = channelRow(id = "ch-1", seq = "11", preview = "system line", unread = 2, senderKind = MemberKind.System)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(withSystemLine, otherRow())),
                        snapshot(listOf(withSystemLine, otherRow())),
                    ),
                failDone = true,
            )
        var unreadChangedCount = 0
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                onUnreadCountsChanged = { unreadChangedCount += 1 },
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(
            SharedActivityIntent.MarkDone(
                item = pressed,
                commitTrigger = ActivityDoneCommitTrigger.SystemLine,
                asPressed = true,
            ),
        )
        runCurrent()

        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = ServerId("server-1"),
                    done = true,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-1",
                    position = "11",
                ),
            ),
        )
        runCurrent()
        assertEquals(0, unreadChangedCount, "failed asPressed write cleared awaiting entry")
    }

    @Test
    fun revivedUnreadRowHittingStaleReadPausesForRecoveryInsteadOfClearingCatchUp() = runTest {
        val threadJson10 =
            """{"kind":"thread","threadChannelId":"thread-1","channelId":"channel-parent","channelName":"general","parentChannelId":"channel-parent","parentChannelName":"general","parentMessageId":"parent-thread-1","parentMessagePreview":"parent","latestActivityMessageId":"msg-10","latestActivityPreview":"first","latestActivityAt":"2026-12-25T10:00:00Z","latestActivitySeq":"10","readState":{"kind":"present","readStateVersion":1,"maxReadSeq":"9","latestActivity":{"messageId":"msg-10","seq":"10"}},"doneFrontierSeq":"10","replyCount":1,"unreadCount":1,"isFollowing":true}"""
        val threadJson11 =
            """{"kind":"thread","threadChannelId":"thread-1","channelId":"channel-parent","channelName":"general","parentChannelId":"channel-parent","parentChannelName":"general","parentMessageId":"parent-thread-1","parentMessagePreview":"parent","latestActivityMessageId":"msg-11","latestActivityPreview":"reply 11","latestActivityAt":"2026-12-25T10:01:00Z","latestActivitySeq":"11","readState":{"kind":"present","readStateVersion":2,"maxReadSeq":"10","latestActivity":{"messageId":"msg-11","seq":"11"}},"doneFrontierSeq":"11","replyCount":2,"unreadCount":1,"isFollowing":true}"""
        val otherJson =
            """{"kind":"channel","channelId":"channel-other","channelName":"other","lastMessageId":"msg-5","lastMessagePreview":"other","lastMessageAt":"2026-12-25T09:00:00Z","latestActivitySeq":"5","readState":{"kind":"present","readStateVersion":1,"maxReadSeq":"4","latestActivity":{"messageId":"msg-5","seq":"5"}},"doneFrontierSeq":"5","unreadCount":1}"""
        fun page(vararg items: String): HomeNetworkResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"items":[${items.joinToString(",")}],"totalCount":${items.size},"totalUnreadCount":${items.size},"hasMore":false}""",
            )
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(
                    page(threadJson10, otherJson), // SetFilter(Unread) load
                    rwStaleInboxResponse(page(), reason = "rw_slow"), // live reply read hits empty stale (keptShownOverStale=true)
                    page(otherJson), // recovery read is clean, still lags behind seq 11
                    page(threadJson11, otherJson), // resumed catch-up recovers thread at seq 11
                ),
            )
        val session = InMemoryRaftAuthSessionStore(sampleSession())
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = RealInboxRepository(session, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler)),
                authStore = session,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                staleRecoveryDelayMillis = { _, retryAfter -> retryAfter ?: 5_000L },
            )
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        val row = store.state.value.items.first { it.key == "thread:thread-1" }
        store.dispatch(SharedActivityIntent.MarkRead(row))
        store.dispatch(SharedActivityIntent.RowOpened(row))
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()

        // Revive the retained read thread row in place, then hit empty X-Raft-Stale (keptShownOverStale=true).
        store.dispatch(threadReplyUpdated(seq = 11L))
        runCurrent()
        assertTrue(store.state.value.stale)
        assertEquals(2, network.requestTimes.size)

        // Recovery fires at 5 s with a clean answer still omitting thread-1 -> catch-up must resume (NOT cleared!).
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(3, network.requestTimes.size)
        assertFalse(store.state.value.stale)

        // Resumed catch-up fires and recovers thread-1 from the server.
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(4, network.requestTimes.size, "revived Unread catch-up resumed after stale read")
        assertEquals(listOf("thread:thread-1", "channel:channel-other"), store.state.value.items.map(InboxItem::key))
    }

    @Test
    fun thrownRecoveryReadReschedulesStaleRecoveryAndKeepsDoneCatchUpAlive() = runTest {
        val initial = threadRow(seq = "10")
        val reopened = threadRow(seq = "11", preview = "reply 11", unread = 1, replyCount = 2)
        var calls = 0
        val repo =
            object : InboxRepository by FakeInboxRepository(emptyList()) {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
                    calls += 1
                    return when (calls) {
                        1 -> DataResult.Content(snapshot(listOf(initial, otherRow())))
                        2 -> DataResult.Content(snapshot(listOf(otherRow()))) // post-Done refresh
                        3 -> DataResult.Content(snapshot(listOf(otherRow()))) // reply read (lags) -> schedules 1.5 s
                        4 -> DataResult.Content(snapshot(listOf(otherRow())).copy(staleReason = RaftStaleReason.RwSlow)) // 1.5 s hits stale -> arms 5 s recovery
                        5 -> throw IllegalStateException("recovery transport blew up") // recovery throws -> must reschedule recovery
                        6 -> DataResult.Content(snapshot(listOf(otherRow()))) // next recovery clean, still lags -> resumes catch-up
                        else -> DataResult.Content(snapshot(listOf(reopened, otherRow()))) // catch-up recovers row
                    }
                }
            }
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = repo,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                staleRecoveryDelayMillis = { _, _ -> 5_000L },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(initial))
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()

        store.dispatch(threadReplyUpdated(seq = 11L))
        runCurrent()
        assertEquals(3, calls)

        // 1.5 s retry hits stale -> pauses catch-up, schedules 5 s recovery.
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(4, calls)
        assertTrue(store.state.value.stale)

        // First recovery at 5 s throws -> must reschedule recovery instead of wedging!
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(5, calls)
        assertTrue(store.state.value.stale)

        // Rescheduled recovery fires at +5 s and returns clean answer (still omitting thread) -> catch-up resumes.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(6, calls)
        assertFalse(store.state.value.stale)

        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(7, calls, "resumed catch-up recovered thread after thrown recovery read")
        assertEquals(listOf("thread:thread-1", "channel:channel-other"), store.state.value.items.map(InboxItem::key))
    }

    @Test
    fun serverSelectedClearsPressedDoneAwaitingPositionAndLiveSeqs() = runTest {
        val pressed = channelRow(id = "ch-1", seq = "10", preview = "hello", unread = 2)
        val withSystemLine = channelRow(id = "ch-1", seq = "11", preview = "system line", unread = 2, senderKind = MemberKind.System)
        val server2Snapshot = snapshot(listOf(otherRow()), serverId = "server-2")
        val inbox =
            object : InboxRepository by FakeInboxRepository(emptyList()) {
                override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> =
                    if (serverId.value == "server-2") {
                        DataResult.Content(server2Snapshot)
                    } else {
                        DataResult.Content(snapshot(listOf(withSystemLine, otherRow()), serverId = "server-1"))
                    }
            }
        val sessionStore = InMemoryRaftAuthSessionStore(sampleSession(serverId = "server-1"))
        var unreadChangedCount = 0
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                authStore = sessionStore,
                onUnreadCountsChanged = { unreadChangedCount += 1 },
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        store.dispatch(
            SharedActivityIntent.MarkDone(
                item = pressed,
                commitTrigger = ActivityDoneCommitTrigger.SystemLine,
                asPressed = true,
            ),
        )
        runCurrent()
        assertEquals(0, unreadChangedCount)

        // Switch Server A -> Server B -> Server A via ServerSelected (matching web registerServerReset).
        sessionStore.saveSession(sampleSession(serverId = "server-2"))
        store.dispatch(SharedActivityIntent.ServerSelected("server-2"))
        runCurrent()
        sessionStore.saveSession(sampleSession(serverId = "server-1"))
        store.dispatch(SharedActivityIntent.ServerSelected("server-1"))
        runCurrent()

        // A later activity_done:updated on Server A must NOT settle the pre-switch awaiting entry.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = ServerId("server-1"),
                    done = true,
                    rowKind = ActivityDoneRowKind.Channel,
                    rowId = "ch-1",
                    position = "11",
                ),
            ),
        )
        runCurrent()
        assertEquals(0, unreadChangedCount, "ServerSelected cleared pre-switch pressedDoneAwaitingPosition")
    }

    @Test
    fun inPlaceEnabledChasesDoneReopenedThreadAndHiddenSummaryLiveReplyBlocksPrematureUnreadClear() = runTest {
        val initial = threadRow(id = "thread-1", seq = "10", unread = 2)
        val reopened = threadRow(id = "thread-1", seq = "11", preview = "reply 11", unread = 1, replyCount = 2)
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(initial, otherRow())),
                        snapshot(listOf(otherRow())), // post-Done refresh
                        snapshot(listOf(otherRow())), // Absent reply reconcile (lags)
                        snapshot(listOf(reopened, otherRow())), // 1.5 s catch-up returns reopened thread
                    ),
            )
        var unreadChangedCount = 0
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                onUnreadCountsChanged = { unreadChangedCount += 1 },
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                syncInboxRowsEnabled = { false },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(initial, asPressed = true, commitTrigger = ActivityDoneCommitTrigger.SystemLine))
        runCurrent()
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 500L)
        runCurrent()
        val beforeReply = inbox.initialLoadCount

        // Hidden-surface live ThreadUpdated at seq 12 records latestLiveActivitySeqByScope before activity_done:updated!
        val hiddenThreadEvent = threadReplyUpdated(threadId = "thread-1", seq = 12L).event as ThreadUpdated
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(
                event = hiddenThreadEvent,
                activeConversationId = null,
                activityMuted = false,
                primarySurfaceVisible = false,
            ),
        )
        runCurrent()

        // activity_done:updated at position 10 does NOT clear unread because hidden live reply is at seq 12.
        store.dispatch(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(
                event =
                    ActivityDoneUpdated(
                        serverId = ServerId("server-1"),
                        done = true,
                        rowKind = ActivityDoneRowKind.Thread,
                        rowId = "thread-1",
                        position = "10",
                    ),
                activeConversationId = null,
                activityMuted = false,
                primarySurfaceVisible = false,
            ),
        )
        runCurrent()
        assertEquals(0, unreadChangedCount, "hidden-surface live seq 12 blocks clearing unread for position 10")

        // Visible live reply under inboxInPlaceEnabled=true (Absent path) still arms Done-reopen catch-up.
        store.dispatch(threadReplyUpdated(threadId = "thread-1", seq = 11L))
        runCurrent()
        assertEquals(beforeReply + 1, inbox.initialLoadCount)
        advanceTimeBy(2_500L)
        runCurrent()
        assertEquals(beforeReply + 2, inbox.initialLoadCount, "inPlace Absent path ran reopen catch-up")
        assertEquals(listOf("thread:thread-1", "channel:channel-other"), store.state.value.items.map(InboxItem::key))
    }

    @Test
    fun unlistedActivityDoneUpdatedAdvancesNoMarkerFrontierHoldIntoMarkerHold() = runTest {
        val noMarkerRow =
            threadRow(id = "thread-nm", seq = "10").copy(
                readStateLatestActivitySeq = null,
            )
        val laggingAt11 = threadRow(id = "thread-nm", seq = "11", senderKind = MemberKind.System)
        val newerAt12 = threadRow(id = "thread-nm", seq = "12", preview = "new reply")
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        snapshot(listOf(noMarkerRow, otherRow())),
                        snapshot(listOf(otherRow())), // post-Done refresh
                        snapshot(listOf(laggingAt11, otherRow())), // lagging read at extended seq 11 -> held
                        snapshot(listOf(newerAt12, otherRow())), // seq 12 -> lifts hold
                    ),
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.MarkDone(noMarkerRow))
        runCurrent()

        store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                ActivityDoneUpdated(
                    serverId = ServerId("server-1"),
                    done = true,
                    rowKind = ActivityDoneRowKind.Thread,
                    rowId = "thread-nm",
                    position = "11",
                ),
            ),
        )
        runCurrent()

        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(listOf("channel:channel-other"), store.state.value.items.map(InboxItem::key))

        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(listOf("thread:thread-nm", "channel:channel-other"), store.state.value.items.map(InboxItem::key))
    }
}
