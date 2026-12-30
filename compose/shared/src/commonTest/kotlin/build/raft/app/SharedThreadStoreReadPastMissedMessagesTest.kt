package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.pageRangeResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFixtures.member
import build.raft.app.data.ActivityReadOnArrivalMaxWaitMillis
import build.raft.app.data.ActivityReadOnArrivalQuietMillis
import build.raft.app.data.ActivityUnreadStateFlipped
import build.raft.app.data.ChannelUnreadSnapshot
import build.raft.app.data.ConversationReadOnSight
import build.raft.app.data.DataResult
import build.raft.app.data.FakeInboxRepository
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.ReadReceiptCoordinator
import build.raft.app.data.ReadReceiptOwner
import build.raft.app.data.ReadReceiptRepository
import build.raft.app.data.ReadReceiptResult
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.SharedActivityStore
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.activityItem
import build.raft.app.data.activityStore
import build.raft.app.data.snapshot
import build.raft.app.model.ChannelId
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.thread.RESUME_CATCH_UP_MAX_RETRIES
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.dispatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * #wg-mobile-sync:#582 (parity slock#19645, slock#19649, slock#19688): the open conversation shows m10, m11-m13
 * never arrive, and m14 does. Until the page has filled that hole, no read goes past m10: neither the page's
 * visible read nor the one Activity sends for a message read on arrival. A read of m14 told the server that
 * three messages the person never saw were read.
 *
 * The page and Activity run together here, wired as the app wires them: one read-on-sight registry, one read
 * coordinator.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedThreadStoreReadPastMissedMessagesTest {
    @Test
    fun noReadPassesTheHoleWhileItsFillIsRunning() = runTest {
        val h = harness()
        h.api.releaseCatchUp = CompletableDeferred()
        h.api.catchUpBodyTexts.addLast(pageRangeResponse(10L..15L))

        h.arrives(14L)
        h.arrives(15L) // folded into the list while the fill runs, above the hole
        h.pageShowsItsTail()
        wait(ActivityReadOnArrivalMaxWaitMillis)
        h.pageShowsItsTail()
        wait(ActivityReadOnArrivalMaxWaitMillis)
        assertEquals(listOf("read@10"), h.reads, "m11-m13 are not here yet")
        assertEquals(0, h.unread, "the row shows them read from their arrival")

        h.api.releaseCatchUp?.complete(Unit)
        wait(1)
        assertEquals((10L..15L).toList(), h.shownSeqs)
        h.pageShowsItsTail()
        wait(ActivityReadOnArrivalMaxWaitMillis)
        assertEquals(15L, h.lastReadSeq, "filled: read as usual")
        assertEquals(1, h.api.catchUpCalls)
        h.close()
    }

    @Test
    fun stayingAtTailDuringGapFillDoesNotFalselyDropHeldArrivalReadOrFlipUnread() = runTest {
        // #raft-architecture:#81: a live message with server-global seq > currentMaxSeq + 1
        // sets missedAfterSeq while /messages/sync fills, triggering MarkVisibleRead on the next
        // frame. Staying at the tail must NOT transiently hide readOnSight, fire leftListeners,
        // drop the held arrival read as missed_messages, or flip the row to unread.
        val h = harness(serverUnread = 2)
        val leftChannels = mutableListOf<String>()
        val removeLeftListener = h.registry.addLeftListener { leftChannels += it }
        try {
            h.api.releaseCatchUp = CompletableDeferred()
            h.api.catchUpBodyTexts.addLast(pageRangeResponse(10L..14L))

            h.arrives(14L)
            assertEquals(10L, h.page.state.value.payload.missedAfterSeq)
            assertEquals(0, h.unread, "suppressed on arrival while reading at tail")

            // Next Compose frame reacts to missedAfterSeq changing null -> 10.
            h.pageShowsItsTail()
            wait(ActivityReadOnArrivalQuietMillis)

            assertEquals(emptyList(), leftChannels, "staying at tail must not fire spurious left")
            assertEquals(0, h.unread, "must not falsely retract arrival read or flip unread while fill runs")
            assertEquals(emptyList(), h.flips, "no spurious unread flip while fill runs")
            assertEquals(listOf("read@10"), h.reads, "still waits for the hole to fill before sending read@14")

            // Gap fill completes cleanly within the unfilled wait window.
            h.api.releaseCatchUp?.complete(Unit)
            wait(1)
            assertEquals((10L..14L).toList(), h.shownSeqs)
            assertEquals(null, h.page.state.value.payload.missedAfterSeq)
            h.pageShowsItsTail()
            wait(ActivityReadOnArrivalMaxWaitMillis)

            assertEquals(14L, h.lastReadSeq, "once filled, read advances to 14")
            assertEquals(0, h.unread)
            assertEquals(emptyList(), h.flips, "zero unread flips across the whole live arrival + gap fill")
        } finally {
            removeLeftListener()
            h.close()
        }
    }

    @Test
    fun aFailedFillIsAskedAgainAndThenEverythingIsRead() = runTest {
        val h = harness()
        h.failFills(1)
        h.api.catchUpBodyTexts.addLast(pageRangeResponse(10L..14L))

        h.arrives(14L)
        h.pageShowsItsTail()
        wait(1_000)
        assertEquals(1, h.api.catchUpCalls)
        assertEquals(listOf("read@10"), h.reads, "the fill failed: the hole is still there")

        // Nothing else happens in the conversation: no message, no reconnect.
        wait(1_000)
        assertEquals(2, h.api.catchUpCalls, "asked again by itself")
        assertEquals((10L..14L).toList(), h.shownSeqs)
        h.pageShowsItsTail()
        wait(ActivityReadOnArrivalMaxWaitMillis)
        assertEquals(14L, h.lastReadSeq)
        h.close()
    }

    @Test
    fun aFillThatKeepsFailingStopsAskingAndNothingPastTheHoleIsRead() = runTest {
        val h = harness(serverUnread = 5)
        h.api.releaseCatchUp = CompletableDeferred()
        h.failFills(1 + RESUME_CATCH_UP_MAX_RETRIES)

        h.arrives(14L)
        h.arrives(15L)
        h.api.releaseCatchUp?.complete(Unit)
        repeat(30) {
            wait(1_000)
            h.pageShowsItsTail()
        }

        assertEquals(1 + RESUME_CATCH_UP_MAX_RETRIES, h.api.catchUpCalls, "bounded")
        assertEquals(listOf("read@10"), h.reads)
        assertEquals(5, h.unread, "and Activity counts what the server counts")
        h.close()
    }

    /** m16 comes right after m15, which is listed above the hole: no gap of its own, but m11-m13 are still missing. */
    @Test
    fun aMessageRightAfterOneShownAboveTheHoleAsksForTheMissedOnesAgain() = runTest {
        val h = harness()
        h.api.releaseCatchUp = CompletableDeferred()
        h.failFills(1 + RESUME_CATCH_UP_MAX_RETRIES)
        h.arrives(14L)
        h.arrives(15L) // folded into the list while the fill runs
        h.api.releaseCatchUp?.complete(Unit)
        wait(30_000)
        assertEquals(listOf(10L, 15L), h.shownSeqs)
        assertEquals(1 + RESUME_CATCH_UP_MAX_RETRIES, h.api.catchUpCalls, "the retries are used up")

        h.api.catchUpBodyTexts.addLast(pageRangeResponse(10L..16L))
        h.arrives(16L)
        wait(1)
        assertEquals((10L..16L).toList(), h.shownSeqs)
        assertEquals(2 + RESUME_CATCH_UP_MAX_RETRIES, h.api.catchUpCalls, "asked once more, for the new message")
        h.pageShowsItsTail()
        wait(ActivityReadOnArrivalMaxWaitMillis)
        assertEquals(16L, h.lastReadSeq)

        h.arrives(17L)
        wait(1)
        assertEquals((10L..17L).toList(), h.shownSeqs)
        assertEquals(2 + RESUME_CATCH_UP_MAX_RETRIES, h.api.catchUpCalls, "nothing is missing any more")
        h.close()
    }

    @Test
    fun aLaterFillStartsFromBelowTheHoleNotFromTheMessageAboveIt() = runTest {
        val h = harness()
        h.api.releaseCatchUp = CompletableDeferred()
        h.failFills(1 + RESUME_CATCH_UP_MAX_RETRIES)
        h.arrives(14L)
        h.arrives(500L) // shown above the hole
        h.api.releaseCatchUp?.complete(Unit)
        wait(30_000)

        // The newest page holds m500 but nothing down to m10: the hole is wider than a page.
        h.api.catchUpBodyTexts.addLast(pageRangeResponse(490L..510L))
        h.api.catchUpBodyTexts.addLast(pageRangeResponse(400L..510L))
        h.arrives(510L)
        wait(1)

        assertEquals((400L..510L).toList(), h.shownSeqs, "the newest page, not m10 joined to m400 as if nothing were missing")
        h.close()
    }

    @Test
    fun leavingWhileTheFillIsRunningReadsNothingPastTheHole() = runTest {
        val h = harness(serverUnread = 4)
        h.api.releaseCatchUp = CompletableDeferred()
        h.arrives(14L)
        wait(ActivityReadOnArrivalQuietMillis / 2)

        h.page.dispatch(SharedThreadIntent.VisibleReadHidden)
        h.page.clear()
        h.close()
        wait(30_000)

        assertEquals(listOf("read@10"), h.reads)
        assertEquals(4, h.unread, "m11-m14, as the server counts them")
    }

    @Test
    fun goingToTheBackgroundWhileTheFillIsRunningReadsNothingPastTheHole() = runTest {
        val h = harness()
        h.api.releaseCatchUp = CompletableDeferred()
        h.arrives(14L)
        wait(ActivityReadOnArrivalQuietMillis / 2)

        h.foreground.value = false
        wait(ActivityReadOnArrivalMaxWaitMillis)

        assertEquals(listOf("read@10"), h.reads)
        h.close()
    }

    @Test
    fun aWindowDetachedFromTheNewestMessageIsNotReadOnSight() = runTest {
        val h = harness()
        assertTrue(h.registry.isReading("channel-1"))
        // Scrolled up, and the missed span is wider than a page: the view stays, newer messages are not loaded.
        h.page.setViewportFollowsLatest(false)
        h.api.catchUpBodyTexts.addLast(pageRangeResponse(490L..510L))
        h.api.catchUpBodyTexts.addLast(pageRangeResponse(400L..510L))
        h.arrives(510L)
        wait(1)
        assertTrue(h.page.state.value.payload.canLoadMoreAfter)

        // Down at the end of what is loaded, which is not the end of the conversation.
        h.page.setViewportFollowsLatest(true)
        h.pageShowsItsTail()
        assertFalse(h.registry.isReading("channel-1"))
        h.arrives(511L)
        wait(ActivityReadOnArrivalMaxWaitMillis)

        assertEquals(listOf("read@10"), h.reads)
        h.close()
    }

    private class Harness(
        val page: SharedThreadStore,
        private val pageScope: CoroutineScope,
        val api: FakeThreadApi,
        private val activity: SharedActivityStore,
        val registry: ConversationReadOnSight,
        val foreground: MutableStateFlow<Boolean>,
        val reads: List<String>,
        val flips: MutableList<ActivityUnreadStateFlipped>,
    ) {
        val lastReadSeq: Long? get() = reads.lastOrNull()?.substringAfter('@')?.toLong()
        val shownSeqs: List<Long> get() = page.state.value.payload.messages.mapNotNull { it.seq }
        val unread: Int get() = activity.state.value.items.first().unreadCount

        /** The next [count] catch-up requests fail with a 500 (a retryable failure). */
        fun failFills(count: Int) =
            repeat(count) {
                api.catchUpResponseCodes.addLast(500)
                api.catchUpBodyTexts.addLast("{}")
            }

        /** A live message reaches the page and Activity, as the realtime sink hands it to both. */
        suspend fun arrives(seq: Long) {
            val event =
                MessageNew(
                    Message(
                        id = MessageId("m$seq"),
                        threadId = ThreadId("channel-1"),
                        channelId = ChannelId("channel-1"),
                        seq = seq,
                        author = member("u2", "Stdrc"),
                        timestampLabel = "2026-12-20T10:00:00Z",
                        body = "body-$seq",
                    )
                )
            page.accept(SharedThreadIntent.ApplyRealtimeEvent(event))
            activity.dispatch(SharedActivityIntent.ApplyRealtimeEvent(event))
        }

        /** What the page dispatches when what it shows at its end changes. */
        suspend fun pageShowsItsTail() = page.accept(SharedThreadIntent.MarkVisibleRead())

        fun close() = pageScope.cancel()
    }

    private fun TestScope.wait(millis: Long) {
        testScheduler.advanceTimeBy(millis)
        testScheduler.runCurrent()
    }

    /** The page shows m10 at its live tail and has read it. [serverUnread]: what the server counts later. */
    private suspend fun TestScope.harness(serverUnread: Int = 0): Harness {
        val pageScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val reads = mutableListOf<String>()
        val coordinator = ReadReceiptCoordinator(scope = backgroundScope, repository = RecordingReads(reads))
        val session = sampleSession().copy(servers = listOf(StoredAuthServer(id = "server-1", name = "Slock")))
        val owner = { serverId: String, accountId: String -> ReadReceiptOwner("production", accountId, serverId) }
        val api = FakeThreadApi(bodyText = messagesResponse("current body", id = "m10", seq = 10, historyLimited = false))
        val registry = ConversationReadOnSight()
        val page =
            SharedThreadStore(
                dataSource =
                    testSharedThreadDataSource(
                        storeScope = backgroundScope,
                        networkApi = api,
                        sessionStore = InMemoryRaftAuthSessionStore(session),
                        cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                        readReceiptCoordinator = coordinator,
                        readReceiptOwnerFactory = owner,
                    ),
                scope = pageScope,
                readCoalesceTimeSource = testScheduler.timeSource,
                readOnSight = registry,
            )
        val foreground = MutableStateFlow(true)
        val flips = mutableListOf<ActivityUnreadStateFlipped>()
        val row = activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")
        val later = row.copy(unreadCount = serverUnread, latestActivitySeq = "15", readStateLatestActivitySeq = "15")
        val activity =
            activityStore(
                scope = backgroundScope,
                authStore = InMemoryRaftAuthSessionStore(session),
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(row)), snapshot(listOf(later)))),
                readReceiptOwnerFactory = owner,
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
                conversationsReadOnSight = registry::readingChannels,
                subscribeReadOnSightLeft = registry::addLeftListener,
                readOnSightThrough = registry::readThrough,
                appForeground = foreground,
                unreadFlipSink = { _, event -> flips += event },
            )
        activity.updateRuntimeIntegrations(readReceiptCoordinator = coordinator)
        activity.dispatch(SharedActivityIntent.LoadInitial)
        page.accept(SharedThreadIntent.Start(basePayload().copy(canLoadMoreAfter = false)))
        page.accept(SharedThreadIntent.MarkVisibleRead())
        wait(5_000)
        assertEquals(listOf("read@10"), reads, "the page shows m10 and has read it")
        assertEquals(1, activity.state.value.items.size, "Activity lists the conversation: ${activity.state.value.errorCode}")
        flips.clear()
        return Harness(page, pageScope, api, activity, registry, foreground, reads, flips)
    }

    private class RecordingReads(private val reads: MutableList<String>) : ReadReceiptRepository {
        override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
            reads += "read@$seq"
            return DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
        }

        override suspend fun markChannelReadAll(channelId: ChannelId): DataResult<ReadReceiptResult> {
            reads += "read@all"
            return DataResult.Content(ReadReceiptResult(channelId = channelId))
        }

        override suspend fun getUnreadCounts(serverId: ServerId): DataResult<ChannelUnreadSnapshot> =
            throw UnsupportedOperationException("not used")

        override suspend fun markChannelUnread(channelId: ChannelId): DataResult<ReadReceiptResult> =
            throw UnsupportedOperationException("not used")

        override suspend fun markInboxReadAll(serverId: ServerId): DataResult<ReadReceiptResult> =
            throw UnsupportedOperationException("not used")
    }
}
