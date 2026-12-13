package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Inbox refresh step 4 (`mobile_inbox_inplace_v0`, #triage 6db2bd32): a live message for a row the
 * Activity list shows patches it in place (unread and mention included) and reads nothing; a row it
 * lacks asks for one throttled read; a hidden list reads nothing until it shows (`visibility`);
 * patched rows are re-read at most once a minute (`inplace_reconcile`). Flag off, today's reads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreInboxInPlaceTest {
    private data class Read(val atMillis: Long, val reason: InboxFetchReason?, val trigger: InboxRefreshTriggerCount?)

    private class RecordingInbox(private val inner: FakeInboxRepository) : InboxRepository by inner {
        var now: () -> Long = { 0L }
        val reads = mutableListOf<Read>()

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            val context = currentCoroutineContext()[InboxFetchReasonContext]
            reads += Read(now(), context?.reason, context?.trigger)
            return inner.loadInitial(serverId, filter, limit)
        }
    }

    private class Fixture(
        val store: SharedActivityStore,
        val inbox: RecordingInbox,
        val syncPullHints: MutableList<Pair<String, String>>
    )

    private fun TestScope.loadedStore(
        rows: List<InboxItem>,
        inPlace: Boolean,
        conversationsReadOnSight: () -> Set<String>? = { null },
        rowPosition: Boolean = false,
    ): Fixture {
        val inbox = RecordingInbox(FakeInboxRepository(initialSnapshots = listOf(snapshot(rows))))
        inbox.now = { testScheduler.currentTime }
        val syncPullHints = mutableListOf<Pair<String, String>>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { inPlace },
                conversationsReadOnSight = conversationsReadOnSight,
                inboxRowPositionEnabled = { rowPosition },
                onSyncPullHint = { serverId, reason -> syncPullHints += serverId to reason }
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(listOf<InboxFetchReason?>(InboxFetchReason.Initial), inbox.reads.map { it.reason })
        return Fixture(store, inbox, syncPullHints)
    }

    private val channelRow = activityItem("channel-1").copy(latestActivitySeq = "10")
    private val otherRow = activityItem("channel-2").copy(latestActivitySeq = "5")
    private val threadRow = threadItem("thread-1").copy(replyCount = 2, latestActivitySeq = "20")

    private fun live(id: String, channelId: String, seq: Long, mentionsMe: Boolean = false) =
        SharedActivityIntent.ApplyRealtimeEvent(
            MessageNew(
                message(id, channelId = channelId, seq = seq).copy(
                    mentions = if (mentionsMe) listOf(MessageMention(type = "user", id = "user-1")) else emptyList()
                )
            )
        )

    private fun reply(id: String, seq: Long, replyCount: Int) =
        SharedActivityIntent.ApplyRealtimeEvent(
            ThreadUpdated(
                parentMessageId = MessageId("parent-message"),
                threadChannelId = ChannelId("thread-1"),
                replyCount = replyCount,
                lastReplyAt = "2026-11-11T10:00:00Z",
                participantIds = emptyList(),
                latestReply =
                    ReplyPreview(
                        messageId = id,
                        seq = seq,
                        content = "reply $id",
                        senderId = "user-2",
                        senderType = "user",
                        senderName = "user-2",
                        createdAt = "2026-11-11T10:00:00Z"
                    )
            )
        )

    @Test
    fun messageNewOnAShownChannelRowPatchesPreviewUnreadAndMentionInPlaceWithoutARead() = runTest {
        val f = loadedStore(listOf(otherRow, channelRow), inPlace = true)

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L, mentionsMe = true))
        advanceTimeBy(30_000L)
        runCurrent()

        val row = f.store.state.value.items.first()
        assertEquals(channelRow.key, row.key, "the patched row moves to the top")
        assertEquals("message m-11", row.lastMessagePreview)
        assertEquals(1 to MessageId("m-11"), row.unreadCount to row.firstUnreadMessageId)
        assertEquals(true to MessageId("m-11"), row.hasMention to row.firstMentionMessageId)
        assertEquals(1, f.store.state.value.totalUnreadCount)
        assertEquals(1, f.inbox.reads.size, "no read for a row the list shows")

        // The reader's own message and a repeat delivery move no unread and read nothing.
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-12", channelId = "channel-1", authorId = "user-1", seq = 12L)))
        )
        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals("message m-12", f.store.state.value.items.first().lastMessagePreview)
        assertEquals(1, f.store.state.value.items.first().unreadCount)
        assertEquals(1, f.inbox.reads.size)
    }

    @Test
    fun threadUpdatedAndMessageNewOfTheSameReplyCountItOnceInPlace() = runTest {
        val f = loadedStore(listOf(otherRow, threadRow), inPlace = true)

        f.store.dispatch(reply("r-21", seq = 21L, replyCount = 3))
        // The same reply's `message:new` (the thread room) comes second: seq-guarded, no change.
        f.store.dispatch(live("r-21", channelId = "thread-1", seq = 21L))
        advanceTimeBy(30_000L)
        runCurrent()

        val row = f.store.state.value.items.first()
        assertEquals(threadRow.key, row.key)
        assertEquals(MessageId("r-21") to "21", row.latestActivityMessageId to row.latestActivitySeq)
        assertEquals(3, row.replyCount)
        assertEquals(1 to MessageId("r-21"), row.unreadCount to row.firstUnreadMessageId)
        assertEquals(1, f.store.state.value.totalUnreadCount)
        assertEquals(1, f.inbox.reads.size, "no read for a row the list shows")
    }

    /**
     * #raft-architecture:#81 (thread E, `thread_reply` `unread=2/3`, no `reread=position`): a
     * `thread:updated` whose reply count is more than one past the row's carries replies this client
     * never saw. The in-place patch counts the one reply it carries; the list is then read
     * (throttled, trigger `reply_gap`), as the position path re-reads the row (`row_reply_gap`). Before, nothing read it
     * and the row stayed one or more short until a later read. One reply past the row (no gap) still
     * reads nothing.
     */
    @Test
    fun aThreadUpdatedPastTheRowsReplyCountByMoreThanOneReadsTheList() = runTest {
        val f = loadedStore(listOf(otherRow, threadRow), inPlace = true)

        f.store.dispatch(reply("r-21", seq = 21L, replyCount = 3))
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()
        assertEquals(1, f.inbox.reads.size, "one reply past the row: in place, no read")
        assertEquals(1, f.store.state.value.items.first { it.key == threadRow.key }.unreadCount)

        // Replies 4 and 5 never reached this client: the frame for reply 6 says so by its count.
        f.store.dispatch(reply("r-26", seq = 26L, replyCount = 6))
        runCurrent()
        val row = f.store.state.value.items.first { it.key == threadRow.key }
        assertEquals(MessageId("r-26") to 6, row.latestActivityMessageId to row.replyCount, "the frame's reply still patches the row")
        assertEquals(2, row.unreadCount, "the frame's own reply counts; the missed ones wait for the read")
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()
        assertEquals(2, f.inbox.reads.size, "the gap reads the list")
        assertEquals(InboxRefreshTriggerCount(InboxRefreshTrigger.ReplyGap), f.inbox.reads.last().trigger)
    }

    /**
     * `activity:inplace_check` thread_reply `unread=0/1;mention=0/1`: the shell still had the thread
     * selected, but no page was reading it (covered by a page opened from it, scrolled up, held
     * unread), so the server counted the reply that the in-place patch had shown as read. A live
     * message is read on arrival only while a page reads its conversation on sight; the selection
     * may name it by stream channel, by its row key, or (#raft-architecture:#67) as
     * `parentChannelId:parentMessageId`, the form a reply thread opened from an Activity row or a push
     * is selected as: that one matched no id of the row, so the reply counted here while the server
     * read it. Without the registry the selection alone decides, in any of those forms. Both the
     * old patch path and the per-row position rule.
     */
    @Test
    fun aSelectedThreadReadsLiveRepliesOnArrivalOnlyWhileAPageReadsItOnSight() = runTest {
        data class Case(val selected: String, val readingOnSight: Set<String>?, val readOnArrival: Boolean, val rowPosition: Boolean)
        val pushForm = "parent-channel:parent-message"
        val cases =
            listOf(false, true).flatMap { rowPosition ->
                listOf(
                    Case(selected = "thread-1", readingOnSight = setOf("thread-1"), readOnArrival = true, rowPosition),
                    Case(selected = threadRow.key, readingOnSight = setOf("thread-1"), readOnArrival = true, rowPosition),
                    Case(selected = pushForm, readingOnSight = setOf("thread-1"), readOnArrival = true, rowPosition),
                    Case(selected = pushForm, readingOnSight = null, readOnArrival = true, rowPosition),
                    Case(selected = "thread-1", readingOnSight = emptySet(), readOnArrival = false, rowPosition),
                    Case(selected = pushForm, readingOnSight = emptySet(), readOnArrival = false, rowPosition),
                    Case(selected = "thread-1", readingOnSight = setOf("channel-2"), readOnArrival = false, rowPosition),
                )
            }
        for (case in cases) {
            val f =
                loadedStore(
                    listOf(otherRow, threadRow.copy(readStateLatestActivitySeq = "20")),
                    inPlace = true,
                    conversationsReadOnSight = { case.readingOnSight },
                    rowPosition = case.rowPosition,
                )

            f.store.dispatch(
                SharedActivityIntent.ApplyRealtimeEvent(
                    MessageNew(
                        message("r-21", channelId = "thread-1", seq = 21L).copy(
                            mentions = listOf(MessageMention(type = "user", id = "user-1"))
                        )
                    ),
                    activeConversationId = case.selected
                )
            )
            runCurrent()

            val row = f.store.state.value.items.first { it.key == threadRow.key }
            assertEquals(MessageId("r-21"), row.latestActivityMessageId, "$case: the reply patches the row in place")
            assertEquals(
                if (case.readOnArrival) 0 to false else 1 to true,
                row.unreadCount to row.hasMention,
                "$case: unread and @ follow the server unless a page reads the thread"
            )
        }
    }

    /**
     * #raft-architecture:#67: with thread-1 open from its Activity row (selected as
     * `parentChannelId:parentMessageId`, read on sight), a reply in another thread still counts.
     */
    @Test
    fun aReplyInAnotherThreadCountsWhileAThreadIsOpenFromActivity() = runTest {
        val secondThread =
            threadItem("thread-2").copy(parentMessageId = MessageId("parent-message-2"), latestActivitySeq = "30", readStateLatestActivitySeq = "30")
        for (rowPosition in listOf(false, true)) {
            val f =
                loadedStore(
                    listOf(otherRow, threadRow.copy(readStateLatestActivitySeq = "20"), secondThread),
                    inPlace = true,
                    conversationsReadOnSight = { setOf("thread-1") },
                    rowPosition = rowPosition,
                )

            f.store.dispatch(
                SharedActivityIntent.ApplyRealtimeEvent(
                    MessageNew(message("r-31", channelId = "thread-2", seq = 31L)),
                    activeConversationId = "parent-channel:parent-message"
                )
            )
            runCurrent()

            val row = f.store.state.value.items.first { it.key == secondThread.key }
            assertEquals(MessageId("r-31") to 1, row.latestActivityMessageId to row.unreadCount, "rowPosition=$rowPosition")
        }
    }

    @Test
    fun aRowTheListLacksAsksForOneCoalescedRead() = runTest {
        val f = loadedStore(listOf(channelRow), inPlace = true)

        f.store.dispatch(live("m-1", channelId = "channel-9", seq = 1L))
        f.store.dispatch(live("m-2", channelId = "channel-9", seq = 2L))
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()

        assertEquals(2, f.inbox.reads.size)
        val read = f.inbox.reads.last()
        assertEquals(InboxFetchReason.RealtimeFallback, read.reason)
        assertEquals(InboxRefreshTriggerCount(InboxRefreshTrigger.MessageNew, coalesced = 2), read.trigger)
        assertEquals(ActivityRealtimeBackgroundRefreshIntervalMillis, read.atMillis, "the throttle's trailing edge")
    }

    @Test
    fun aRowTheListLacksAndARetractAskForTheSyncPullAShownRowDoesNot() = runTest {
        val f = loadedStore(listOf(otherRow, channelRow, threadRow), inPlace = true)

        // Shown rows patch in place: the list has them, nothing to pull.
        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L, mentionsMe = true))
        f.store.dispatch(reply("r-21", seq = 21L, replyCount = 3))
        runCurrent()
        assertEquals(emptyList<Pair<String, String>>(), f.syncPullHints)

        // A mention for a row the list lacks: the re-read may not have it yet, so the pull is asked too.
        f.store.dispatch(live("m-1", channelId = "channel-9", seq = 1L, mentionsMe = true))
        runCurrent()
        assertEquals(listOf("server-1" to "message_absent"), f.syncPullHints)

        // Done or read in another session: only the retract comes, visible list or not.
        f.store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(retract("server-1")))
        f.store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(retract("server-2")))
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(retract("server-1"), activeConversationId = null, primarySurfaceVisible = false)
        )
        runCurrent()
        assertEquals(
            listOf("server-1" to "message_absent", "server-1" to "notification_retract", "server-1" to "notification_retract"),
            f.syncPullHints
        )
    }

    private fun retract(serverId: String) =
        NotificationRetracted(ServerId(serverId), groupKey = "channel:channel-1", conversationId = "channel-1", throughSeq = 10L)

    @Test
    fun flagOffKeepsTodaysReadsAndLeavesUnreadToTheServer() = runTest {
        val f = loadedStore(listOf(otherRow, channelRow), inPlace = false)

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L, mentionsMe = true))
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()

        assertEquals(
            listOf<InboxFetchReason?>(InboxFetchReason.Initial, InboxFetchReason.RealtimeFallback),
            f.inbox.reads.map { it.reason },
            "a shown row still asks for the throttled read"
        )
        assertEquals(InboxRefreshTriggerCount(InboxRefreshTrigger.MessageNew), f.inbox.reads.last().trigger)
        val row = f.store.state.value.items.first { it.key == channelRow.key }
        assertEquals(0 to false, row.unreadCount to row.hasMention, "unread stays the server's")

        // Hidden (no hidden window configured): the read still runs.
        f.store.dispatch(SharedActivityIntent.SurfaceHidden)
        advanceTimeBy(10_000L)
        f.store.dispatch(live("m-1", channelId = "channel-9", seq = 1L))
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(3, f.inbox.reads.size)
        assertEquals(0, f.inbox.reads.count { it.reason == InboxFetchReason.InPlaceReconcile })
    }
}
