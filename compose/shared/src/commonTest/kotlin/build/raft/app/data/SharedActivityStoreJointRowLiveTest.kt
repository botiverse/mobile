package build.raft.app.data

import build.raft.app.ActivitySwipeDoneDecision
import build.raft.app.SharedThreadFreshnessLedger
import build.raft.app.activitySwipeDoneHasNewerActivity
import build.raft.app.evaluateActivitySwipeDone
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * #raft-architecture:#67 (Tenny 52bcc443): a joint row's served `latestActivitySeq` (storage) and a socket message's
 * seq are two sequences and are never compared. A live message's +1 on a joint row stays until a served row carries
 * that message by id (the 90 s stale-list bound stays the fallback), and a read here holds against an answer at that
 * message or an older one, ending only when an answer shows it read or has a newer message by the server's createdAt
 * (slock #18851, shared rule `joint_live`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreJointRowLiveTest {
    /** The first list read answers at once; each later one waits for [listAnswer] (a read in flight). */
    private class GatedInbox(private val initial: InboxSnapshot) : InboxRepository by FakeInboxRepository(listOf(initial)) {
        var listReads = 0
        var listAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            if (listReads++ == 0) return DataResult.Content(initial)
            val answer = CompletableDeferred<DataResult<InboxSnapshot>>()
            listAnswer = answer
            return answer.await()
        }
    }

    private fun TestScope.gatedStore(initial: InboxItem): Pair<SharedActivityStore, GatedInbox> {
        val inbox = GatedInbox(snapshot(listOf(initial)))
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return store to inbox
    }

    /** Served at storage seq 10; the socket's seqs for its messages are another sequence (11 here). */
    private val jointChannel =
        activityItem("joint-1").copy(
            channelKind = ConversationKind.Joint,
            channelType = "joint",
            latestActivitySeq = "10",
            readStateLatestActivitySeq = "10",
            lastMessageAt = SERVED_AT,
        )
    private val jointThread =
        threadItem("thread-1").copy(
            parentChannelType = "joint",
            replyCount = 2,
            latestActivitySeq = "20",
            readStateLatestActivitySeq = "20",
            latestActivityAt = SERVED_AT,
        )

    private fun liveChannel() = SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("m-11", channelId = "joint-1", seq = 11L)))

    private fun liveReply() = SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("r-21", channelId = "thread-1", seq = 21L)))

    private fun SharedActivityStore.row(key: String): InboxItem = state.value.items.first { it.key == key }

    private fun TestScope.answer(store: SharedActivityStore, inbox: GatedInbox, row: InboxItem) {
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        inbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(row))))
        runCurrent()
    }

    @Test
    fun aJointChannelAnswerWithAHigherSeqButNotTheLiveMessageKeepsTheUnread() = runTest {
        val (store, inbox) = gatedStore(jointChannel)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        store.dispatch(liveChannel())
        runCurrent()
        assertEquals(1, store.row(jointChannel.key).unreadCount)
        // In flight before the patch: storage seq 50 (numerically past the socket's 11), without m-11.
        inbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(jointChannel.copy(latestActivitySeq = "50", readStateLatestActivitySeq = "50")))))
        runCurrent()
        assertEquals(1 to MessageId("m-11"), store.row(jointChannel.key).let { it.unreadCount to it.lastMessageId })

        // An answer that carries m-11 has caught up: it is taken as served.
        answer(store, inbox, jointChannel.copy(latestActivitySeq = "51", readStateLatestActivitySeq = "51", lastMessageId = MessageId("m-11"), unreadCount = 1))
        assertEquals("51" to 1, store.row(jointChannel.key).let { it.latestActivitySeq to it.unreadCount })
    }

    @Test
    fun aJointThreadAnswerWithAHigherSeqButNotTheLiveReplyKeepsTheUnread() = runTest {
        val (store, inbox) = gatedStore(jointThread)
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        store.dispatch(liveReply())
        runCurrent()
        assertEquals(1, store.row(jointThread.key).unreadCount)
        inbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(jointThread.copy(latestActivitySeq = "50", readStateLatestActivitySeq = "50")))))
        runCurrent()
        assertEquals(1 to MessageId("r-21"), store.row(jointThread.key).let { it.unreadCount to it.latestActivityMessageId })

        answer(
            store,
            inbox,
            jointThread.copy(latestActivitySeq = "51", readStateLatestActivitySeq = "51", latestActivityMessageId = MessageId("r-21"), replyCount = 3, unreadCount = 1)
        )
        assertEquals("51" to 1, store.row(jointThread.key).let { it.latestActivitySeq to it.unreadCount })
    }

    private fun TestScope.readHere(store: SharedActivityStore) {
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(
                ReadReceiptPrediction(ReadReceiptOwner("production", "user-1", "server-1"), ChannelId("joint-1"), 1L, ReadReceiptTarget.All)
            )
        )
        runCurrent()
    }

    @Test
    fun aReadOfAPatchedJointRowIsHeldByMessageIdAndTimeNeverBySeq() = runTest {
        // AndyLok (#67 ac9589e7): in_place_patch 0→1, local_read 1→0, then an answer 0→1 within a second.
        // Shared joint_live rule 3 (slock #18851, web applyJointOpenReadHolds).
        val (store, inbox) = gatedStore(jointChannel)
        store.dispatch(liveChannel())
        runCurrent()
        readHere(store)
        assertEquals(0, store.row(jointChannel.key).unreadCount)

        // An older message's answer (m-10 is the served latest before the live m-11), counting from before the read.
        answer(store, inbox, jointChannel.copy(unreadCount = 1))
        assertEquals(0, store.row(jointChannel.key).unreadCount, "older message")
        // At the message read (by id), the read not in it yet, at a storage seq numerically past the socket's.
        val atRead = jointChannel.copy(latestActivitySeq = "50", readStateLatestActivitySeq = "50", lastMessageId = MessageId("m-11"), lastMessageAt = LIVE_AT)
        answer(store, inbox, atRead.copy(unreadCount = 1))
        assertEquals(0, store.row(jointChannel.key).unreadCount, "at the message read")
        // Another message whose time is unknown, at a higher seq: not newer, held.
        answer(store, inbox, atRead.copy(latestActivitySeq = "52", lastMessageId = MessageId("m-12"), lastMessageAt = null, unreadCount = 1))
        assertEquals(0, store.row(jointChannel.key).unreadCount, "time unknown")
        // Served read at the message read: the server has the read, the hold ends.
        answer(store, inbox, atRead.copy(unreadCount = 0))
        answer(store, inbox, atRead.copy(unreadCount = 1))
        assertEquals(1, store.row(jointChannel.key).unreadCount, "hold ended on the served read")
    }

    @Test
    fun aJointReadHoldEndsOnANewerMessageByTimeNotBySeq() = runTest {
        // A served unread row read here (no live patch, so no live keep in play).
        val (store, inbox) = gatedStore(jointChannel.copy(unreadCount = 1))
        readHere(store)
        assertEquals(0, store.row(jointChannel.key).unreadCount)
        // Another message at a storage seq far past the one read, created before it: not newer, held.
        answer(
            store,
            inbox,
            jointChannel.copy(latestActivitySeq = "90", readStateLatestActivitySeq = "90", lastMessageId = MessageId("m-9"), lastMessageAt = "2026-07-13T01:00:00Z", unreadCount = 2)
        )
        assertEquals(0, store.row(jointChannel.key).unreadCount, "older by time, higher seq")
        // At a lower storage seq, created after the message read: newer, the answer is taken.
        answer(
            store,
            inbox,
            jointChannel.copy(latestActivitySeq = "9", readStateLatestActivitySeq = "9", lastMessageId = MessageId("m-13"), lastMessageAt = "2026-07-13T04:00:00Z", unreadCount = 1)
        )
        assertEquals(1 to MessageId("m-13"), store.row(jointChannel.key).let { it.unreadCount to it.lastMessageId }, "newer by time")
    }

    @Test
    fun aJointRowsLiveMessageIsKeptByIdWhenItDidNotCount() = runTest {
        // In-place counting off: the patch moves the message, not the count. Kept by id all the same (web
        // preserveNewerChannelActivity / jointAnswerCaughtUp), never by the served seq against the socket's.
        val inbox = GatedInbox(snapshot(listOf(jointChannel)))
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { false },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        store.dispatch(liveChannel())
        runCurrent()
        assertEquals(MessageId("m-11"), store.row(jointChannel.key).lastMessageId)
        inbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(jointChannel.copy(latestActivitySeq = "50", readStateLatestActivitySeq = "50", unreadCount = 1)))))
        runCurrent()
        assertEquals(MessageId("m-11") to 1, store.row(jointChannel.key).let { it.lastMessageId to it.unreadCount }, "kept, the answer's count")
        answer(store, inbox, jointChannel.copy(latestActivitySeq = "51", readStateLatestActivitySeq = "51", lastMessageId = MessageId("m-11"), lastMessageAt = LIVE_AT, unreadCount = 1))
        assertEquals("51", store.row(jointChannel.key).latestActivitySeq, "caught up by id")
    }

    @Test
    fun aJointRowsGateJudgesALiveMessageByIdAndCreatedTimeNeverBySeq() = runTest {
        // Tenny 9959d843 ("B with guard"). The served seq (100) is numerically past the socket's (11 / 21): ignored.
        fun TestScope.after(row: InboxItem, live: SharedActivityIntent): Triple<Int, String?, Int> {
            val (store, inbox) = gatedStore(row)
            store.dispatch(live)
            advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
            runCurrent()
            return store.row(row.key).let { Triple(it.unreadCount, it.latestActivitySeq, inbox.listReads) }
        }
        val channel = jointChannel.copy(latestActivitySeq = "100", readStateLatestActivitySeq = "100")
        val thread = jointThread.copy(latestActivitySeq = "100", readStateLatestActivitySeq = "100")
        // Another message created after the row's latest as served: +1 (the list is re-read as for any joint patch).
        assertEquals(1 to "11", after(channel, liveChannel()).let { it.first to it.second }, "channel, newer")
        assertEquals(1 to "21", after(thread, liveReply()).let { it.first to it.second }, "thread, newer")
        // Created at the same time as the served latest, or before it, or no served time: no +1, the answer decides.
        for ((label, row, live) in listOf(
            Triple("channel, same time", channel.copy(lastMessageAt = LIVE_AT), liveChannel()),
            Triple("channel, older", channel.copy(lastMessageAt = "2026-07-13T04:00:00Z"), liveChannel()),
            Triple("channel, no served time", channel.copy(lastMessageAt = null), liveChannel()),
            Triple("thread, same time", thread.copy(latestActivityAt = LIVE_AT), liveReply()),
            Triple("thread, no served time", thread.copy(latestActivityAt = null), liveReply()),
        )) {
            assertEquals(Triple(0, "100", 2), after(row, live), label)
        }
        // The row's own latest message again: a duplicate, nothing read.
        assertEquals(Triple(0, "100", 1), after(channel.copy(lastMessageId = MessageId("m-11")), liveChannel()), "channel duplicate")
        assertEquals(Triple(0, "100", 1), after(thread.copy(latestActivityMessageId = MessageId("r-21")), liveReply()), "thread duplicate")
    }

    @Test
    fun aJointRowsReadMarkerStaysOnTheServedSequenceAndKnowsTheLiveMessageById() {
        val patched = jointChannel.copy(lastMessageId = MessageId("m-11"), lastMessageAt = LIVE_AT, unreadCount = 1)
        val held = patched.activityOverlayMarker()
        assertEquals(Triple("10", MessageId("m-11"), true), Triple(held.seq, held.anchor, held.joint))
        // Strictly older message (SERVED_AT < LIVE_AT) stays covered even with a HIGHER seq (50 > 10).
        assertEquals(false, jointChannel.copy(latestActivitySeq = "50", readStateLatestActivitySeq = "50").activityOverlayMarker().isNewerThan(held))
        // Same message id stays covered even with a higher seq.
        assertEquals(false, patched.copy(readStateLatestActivitySeq = "50").activityOverlayMarker().isNewerThan(held))
        // Newer message (04:00Z > LIVE_AT) is newer even with a LOWER seq (9 < 10).
        assertEquals(
            true,
            jointChannel.copy(
                latestActivitySeq = "9",
                readStateLatestActivitySeq = "9",
                lastMessageId = MessageId("m-13"),
                lastMessageAt = "2026-07-13T04:00:00Z",
            ).activityOverlayMarker().isNewerThan(held),
        )
        // Same millisecond with a different message id counts as newer (never hides silently, slock#19240).
        assertEquals(
            true,
            patched.copy(latestActivitySeq = "9", readStateLatestActivitySeq = "9", lastMessageId = MessageId("m-11b")).activityOverlayMarker().isNewerThan(held),
        )
        // Missing timestamp (unknown order) with a different id counts as newer.
        assertEquals(
            true,
            patched.copy(latestActivitySeq = "9", readStateLatestActivitySeq = "9", lastMessageId = MessageId("m-11c"), lastMessageAt = null).activityOverlayMarker().isNewerThan(held),
        )
        // Anchorless joint row (no message id, matching web slock#19240 `jointRowMoved`):
        // equal or missing timestamp is `cannot_tell` and reopens (`true`), while strictly older stays covered (`false`).
        val anchorless = jointChannel.copy(lastMessageId = null, latestActivityMessageId = null, lastMessageAt = LIVE_AT)
        val anchorlessHeld = anchorless.activityOverlayMarker()
        assertEquals(true, anchorless.activityOverlayMarker().isNewerThan(anchorlessHeld), "anchorless equal time reopens like web jointRowMoved")
        assertEquals(true, anchorless.copy(lastMessageAt = null).activityOverlayMarker().isNewerThan(anchorlessHeld), "anchorless missing time reopens")
        assertEquals(false, anchorless.copy(lastMessageAt = SERVED_AT, readStateLatestActivitySeq = "99").activityOverlayMarker().isNewerThan(anchorlessHeld), "anchorless strictly older stays covered")
    }

    @Test
    fun jointDoneHoldAndReadHoldCoverageDecideByMessageIdAndTimeNeverBySeq() {
        val owner = ActivityOverlayOwner(serverId = "server-1", userId = "user-1")
        val doneOverlay = ActivityLocalMutationOverlay(nowMillis = { 1_000L })
        val hidden =
            jointChannel.copy(
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                lastMessageId = MessageId("m-10"),
                lastMessageAt = LIVE_AT,
            )
        val doneGen = doneOverlay.remember(owner, hidden)!!
        doneOverlay.confirm(owner, hidden.key, doneGen)

        // Older message with HIGHER seq (200 > 100) stays Held under the Done hold.
        val olderHigherSeq = hidden.copy(latestActivitySeq = "200", readStateLatestActivitySeq = "200", lastMessageId = MessageId("m-9"), lastMessageAt = SERVED_AT)
        assertEquals(ActivityDoneHoldOutcome.Held, doneOverlay.evaluateDoneHold(owner, olderHigherSeq))

        // Same message with unchanged, older, or missing readStateLatestActivitySeq stays Held even if latestActivitySeq moved.
        assertEquals(ActivityDoneHoldOutcome.Held, doneOverlay.evaluateDoneHold(owner, hidden.copy(latestActivitySeq = "250", readStateLatestActivitySeq = "100")))
        assertEquals(ActivityDoneHoldOutcome.Held, doneOverlay.evaluateDoneHold(owner, hidden.copy(latestActivitySeq = "250", readStateLatestActivitySeq = "40")))
        assertEquals(ActivityDoneHoldOutcome.Held, doneOverlay.evaluateDoneHold(owner, hidden.copy(latestActivitySeq = "250", readStateLatestActivitySeq = null)))

        // Newer message with LOWER seq (9 < 100) lifts the Done hold.
        val newerLowerSeq = hidden.copy(latestActivitySeq = "9", readStateLatestActivitySeq = "9", lastMessageId = MessageId("m-11"), lastMessageAt = "2026-07-13T04:00:00Z")
        assertEquals(ActivityDoneHoldOutcome.LiftedMarkerNewer(meta = null, newerActivity = false), doneOverlay.evaluateDoneHold(owner, newerLowerSeq))

        // Same message with forward readStateLatestActivitySeq (250 > 100) lifts the Done hold (web slock#19240 `jointDoneHoldShows`).
        val sameMsgForwardGen = doneOverlay.remember(owner, hidden)!!
        doneOverlay.confirm(owner, hidden.key, sameMsgForwardGen)
        assertEquals(
            ActivityDoneHoldOutcome.LiftedMarkerNewer(meta = null, newerActivity = false),
            doneOverlay.evaluateDoneHold(owner, hidden.copy(latestActivitySeq = "250", readStateLatestActivitySeq = "250")),
        )

        // Anchorless joint row under Done hold reopens on equal timestamp (matches web slock#19240 `jointRowMoved`).
        val anchorlessDone = hidden.copy(lastMessageId = null, latestActivityMessageId = null)
        val anchorlessGen = doneOverlay.remember(owner, anchorlessDone)!!
        doneOverlay.confirm(owner, anchorlessDone.key, anchorlessGen)
        assertEquals(ActivityDoneHoldOutcome.LiftedMarkerNewer(meta = null, newerActivity = false), doneOverlay.evaluateDoneHold(owner, anchorlessDone))

        // Read hold live-reply coverage (`replyPassesReadHold`) on joint rows: never compares seq.
        val readOverlay = ActivityLocalMutationOverlay(nowMillis = { 1_000L })
        val readRow = hidden.copy(unreadCount = 1)
        val readGen = readOverlay.remember(owner, readRow)!!
        readOverlay.confirm(owner, readRow.key, readGen)

        assertEquals(false, readOverlay.replyPassesReadHold(owner, readRow.key, message("m-10", channelId = "joint-1", timestamp = LIVE_AT, seq = 999L)), "same id stays covered")
        assertEquals(false, readOverlay.replyPassesReadHold(owner, readRow.key, message("m-9", channelId = "joint-1", timestamp = SERVED_AT, seq = 999L)), "older reply stays covered despite higher seq")
        assertEquals(true, readOverlay.replyPassesReadHold(owner, readRow.key, message("m-11", channelId = "joint-1", timestamp = "2026-07-13T04:00:00Z", seq = 9L)), "newer reply passes hold despite lower seq")
        assertEquals(true, readOverlay.replyPassesReadHold(owner, readRow.key, message("m-10b", channelId = "joint-1", timestamp = LIVE_AT, seq = 9L)), "same-ms different id passes hold")
        assertEquals(true, readOverlay.replyPassesReadHold(owner, readRow.key, message("m-10c", channelId = "joint-1", timestamp = "", seq = 9L)), "unknown time passes hold")

        // Anchorless joint read hold: equal/unknown time passes hold (reopens), strictly older stays covered.
        val anchorlessReadOverlay = ActivityLocalMutationOverlay(nowMillis = { 1_000L })
        val anchorlessReadRow = readRow.copy(lastMessageId = null, latestActivityMessageId = null)
        val arGen = anchorlessReadOverlay.remember(owner, anchorlessReadRow)!!
        anchorlessReadOverlay.confirm(owner, anchorlessReadRow.key, arGen)
        assertEquals(false, anchorlessReadOverlay.replyPassesReadHold(owner, anchorlessReadRow.key, message("m-9", channelId = "joint-1", timestamp = SERVED_AT, seq = 999L)))
        assertEquals(true, anchorlessReadOverlay.replyPassesReadHold(owner, anchorlessReadRow.key, message("m-10", channelId = "joint-1", timestamp = LIVE_AT, seq = 9L)))
        // Served-answer side of anchorless joint read hold (`holds()`): equal time releases hold (matches web).
        assertEquals(false, anchorlessReadOverlay.holds(owner, anchorlessReadRow), "anchorless joint read hold releases on equal time")
    }

    @Test
    fun aJointReadHoldEndsByIdAndTimeOnly() {
        val read = jointChannel.copy(lastMessageId = MessageId("m-11"), lastMessageAt = LIVE_AT, unreadCount = 1).activityOverlayMarker()
        assertEquals(parseRaftTimestampEpochMillisOrNull(LIVE_AT), read.at)
        fun ends(served: InboxItem) = jointReadHoldEnds(served, read)
        val atRead = jointChannel.copy(lastMessageId = MessageId("m-11"), lastMessageAt = LIVE_AT, readStateLatestActivitySeq = "50")
        assertEquals(false, ends(atRead.copy(unreadCount = 1)), "at the message read, still unread")
        assertEquals(false, ends(atRead.copy(unreadCount = 0, hasMention = true)), "at the message read, an @ still on")
        assertEquals(true, ends(atRead.copy(unreadCount = 0)), "served read at the message read")
        assertEquals(false, ends(jointChannel.copy(unreadCount = 1, readStateLatestActivitySeq = "99")), "older message, higher seq")
        assertEquals(false, ends(atRead.copy(lastMessageId = MessageId("m-12"), lastMessageAt = LIVE_AT, unreadCount = 1)), "same time")
        assertEquals(false, ends(atRead.copy(lastMessageId = MessageId("m-12"), lastMessageAt = null, unreadCount = 1)), "time unknown")
        assertEquals(true, ends(atRead.copy(lastMessageId = MessageId("m-12"), lastMessageAt = "2026-07-13T04:00:00Z", readStateLatestActivitySeq = "1")), "newer by time")
    }

    @Test
    fun applyRemoteDoneOnJointRowReturnsCannotTellNeverComparesSeq() = runTest {
        val (store, _) = gatedStore(jointChannel.copy(unreadCount = 1))
        store.dispatch(liveChannel())
        runCurrent()
        // Frontier numerically above both served (10) and live (11) seqs must NOT remove the joint row by seq.
        assertEquals(ActivityRemoteDoneOutcome.CannotTell, store.applyRemoteDone("joint-1", doneFrontierSeq = "50"))
        assertEquals(MessageId("m-11"), store.row(jointChannel.key).lastMessageId)
        // Frontier below served/live seqs also returns CannotTell rather than KeptNewerActivity by seq.
        assertEquals(ActivityRemoteDoneOutcome.CannotTell, store.applyRemoteDone("joint-1", doneFrontierSeq = "5"))
    }

    @Test
    fun partialToSeqReadNeverClearsMentionOnJointRowBySeq() = runTest {
        val mentioned = jointChannel.copy(unreadCount = 1, hasMention = true, firstMentionMessageId = MessageId("m-10"))
        val (store, _) = gatedStore(mentioned)
        // Partial ToSeq read with seq far past the joint row's display seq must keep @ conservatively.
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(
                ReadReceiptPrediction(ReadReceiptOwner("production", "user-1", "server-1"), ChannelId("joint-1"), 1L, ReadReceiptTarget.ToSeq(999L))
            )
        )
        runCurrent()
        assertEquals(true, store.row(jointChannel.key).hasMention, "ToSeq must not clear joint @ by seq")
        // Whole-conversation ReadReceiptTarget.All still clears the @ immediately.
        store.dispatch(
            SharedActivityIntent.ApplyReadReceiptPrediction(
                ReadReceiptPrediction(ReadReceiptOwner("production", "user-1", "server-1"), ChannelId("joint-1"), 2L, ReadReceiptTarget.All)
            )
        )
        runCurrent()
        assertEquals(false, store.row(jointChannel.key).hasMention, "ReadReceiptTarget.All clears joint @")
        assertEquals(0, store.row(jointChannel.key).unreadCount)

        // Remote read carries only maxReadSeq (no message id or time): on a joint row it must NOT clear
        // unreadCount or @ by seq; instead it leaves the row untouched and schedules a background reconcile.
        val (remoteStore, remoteInbox) = gatedStore(mentioned)
        remoteStore.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(PerReceiverReadStateScope(ChannelId("joint-1"), maxReadSeq = 999L, readStateVersion = 2L))
                )
            )
        )
        runCurrent()
        assertEquals(1 to true, remoteStore.row(jointChannel.key).let { it.unreadCount to it.hasMention }, "remote seq read never clears joint row")
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()
        assertEquals(2, remoteInbox.listReads, "remote read on joint row schedules reconcile")
        remoteInbox.listAnswer!!.complete(DataResult.Content(snapshot(listOf(mentioned.copy(unreadCount = 0, hasMention = false)))))
        runCurrent()
        assertEquals(0 to false, remoteStore.row(jointChannel.key).let { it.unreadCount to it.hasMention }, "reconcile settles unread and @")
    }

    @Test
    fun swipeDoneOnJointRowJudgesNewerActivityByMessageIdAndTimeNeverBySeq() {
        val swiped = jointChannel.copy(lastMessageId = MessageId("m-10"), lastMessageAt = SERVED_AT, latestActivitySeq = "100", readStateLatestActivitySeq = "100")
        // Newer live message with numerically LOWER seq still calls off as CalloffNewerActivity.
        val liveNewer = swiped.copy(lastMessageId = MessageId("m-11"), lastMessageAt = LIVE_AT, latestActivitySeq = "11")
        assertEquals(true, activitySwipeDoneHasNewerActivity(swiped, liveNewer))
        val liveDecision = evaluateActivitySwipeDone(swiped, liveNewer)
        assertEquals(ActivitySwipeDoneDecision.CallOff(ActivityReappearCause.CalloffNewerActivity, ActivitySeqChange.Latest), liveDecision)

        // Same message caught up at a higher served seq is NOT newer activity.
        val sameMessageHigherSeq = swiped.copy(latestActivitySeq = "150", readStateLatestActivitySeq = "150")
        assertEquals(false, activitySwipeDoneHasNewerActivity(swiped, sameMessageHigherSeq))

        // Different older message at a higher served seq is NOT newer activity.
        val olderHigherSeq = swiped.copy(lastMessageId = MessageId("m-9"), lastMessageAt = "2026-07-13T01:00:00Z", latestActivitySeq = "200")
        assertEquals(false, activitySwipeDoneHasNewerActivity(swiped, olderHigherSeq))

        // Different message in the exact same millisecond calls off Done so nothing hides silently (slock#19239).
        val sameMsDifferent = swiped.copy(lastMessageId = MessageId("m-10b"), lastMessageAt = SERVED_AT, latestActivitySeq = "9")
        assertEquals(true, activitySwipeDoneHasNewerActivity(swiped, sameMsDifferent))

        // Anchorless unchanged joint row stays reflexive (not newer than itself).
        val anchorless = swiped.copy(lastMessageId = null, latestActivityMessageId = null)
        assertEquals(false, activitySwipeDoneHasNewerActivity(anchorless, anchorless))
    }

    @Test
    fun optimisticSendAndConfirmOnJointRowReconcileByTimeNeverBySeq() = runTest {
        val initial = jointChannel.copy(latestActivitySeq = "100", readStateLatestActivitySeq = "100", lastMessageAt = SERVED_AT)
        val (store, inbox) = gatedStore(initial)
        val owner = SyncCoreLocalWriteOwner("production", "server-1", "user-1")
        val selfAuthor = MemberProfile(id = MemberId("user-1"), displayName = "Me", handle = "me", kind = MemberKind.Human, presence = Presence.Active)

        // Stage optimistic send with a client clock 1 hour BEHIND the server (01:00Z < SERVED_AT 02:00Z).
        store.dispatch(
            SharedActivityIntent.ApplyLocalMessageWrite(
                SyncCoreLocalMessageWrite.OptimisticSendStaged(
                    owner = owner,
                    streamChannelId = ChannelId("joint-1"),
                    localMessageId = "local-1",
                    randomId = "rand-1",
                    body = "sending behind clock",
                    timestampLabel = "2026-07-13T01:00:00Z",
                    author = selfAuthor,
                )
            )
        )
        runCurrent()
        assertEquals(MessageId("local-1"), store.row(jointChannel.key).lastMessageId)

        // Stale refresh returning the exact pre-send baseline row (even with higher seq 200 > 100 and
        // server timestamp 02:00Z > skewed client clock 01:00Z) must NOT clobber the optimistic send.
        answer(store, inbox, initial.copy(latestActivitySeq = "200", readStateLatestActivitySeq = "200"))
        assertEquals(MessageId("local-1"), store.row(jointChannel.key).lastMessageId, "baseline row must not clobber optimistic send when client clock lags")

        // Stage optimistic send with a client clock 5 hours AHEAD of the server (07:00Z) on a fresh store.
        val (aheadStore, aheadInbox) = gatedStore(initial)
        aheadStore.dispatch(
            SharedActivityIntent.ApplyLocalMessageWrite(
                SyncCoreLocalMessageWrite.OptimisticSendStaged(
                    owner = owner,
                    streamChannelId = ChannelId("joint-1"),
                    localMessageId = "local-ahead",
                    randomId = "rand-ahead",
                    body = "sending ahead clock",
                    timestampLabel = "2026-07-13T07:00:00Z",
                    author = selfAuthor,
                )
            )
        )
        runCurrent()
        // Genuinely newer server message (03:00Z > baseline 02:00Z, even though < skewed client clock 07:00Z and lower seq 9 < 100) releases hold.
        answer(
            aheadStore,
            aheadInbox,
            initial.copy(latestActivitySeq = "9", readStateLatestActivitySeq = "9", lastMessageId = MessageId("m-13"), lastMessageAt = LIVE_AT)
        )
        assertEquals(MessageId("m-13"), aheadStore.row(jointChannel.key).lastMessageId, "newer server row releases optimistic send even when client clock is ahead")

        // Joint thread optimistic send also compares against server baseline, never seq or client clock.
        val initialThread = jointThread.copy(latestActivitySeq = "100", readStateLatestActivitySeq = "100", latestActivityAt = SERVED_AT)
        val (threadStore, threadInbox) = gatedStore(initialThread)
        threadStore.dispatch(
            SharedActivityIntent.ApplyLocalMessageWrite(
                SyncCoreLocalMessageWrite.OptimisticSendStaged(
                    owner = owner,
                    streamChannelId = ChannelId("thread-1"),
                    localMessageId = "local-t1",
                    randomId = "rand-t1",
                    body = "thread reply",
                    timestampLabel = "2026-07-13T01:00:00Z",
                    author = selfAuthor,
                )
            )
        )
        runCurrent()
        answer(threadStore, threadInbox, initialThread.copy(latestActivitySeq = "250", readStateLatestActivitySeq = "250"))
        assertEquals(MessageId("local-t1"), threadStore.row(jointThread.key).latestActivityMessageId, "baseline thread row keeps optimistic")
        answer(
            threadStore,
            threadInbox,
            initialThread.copy(latestActivitySeq = "8", readStateLatestActivitySeq = "8", latestActivityMessageId = MessageId("r-22"), latestActivityAt = LIVE_AT, replyCount = 3)
        )
        assertEquals(MessageId("r-22"), threadStore.row(jointThread.key).latestActivityMessageId, "newer joint thread row releases optimistic despite lower seq")

        // Non-optimistic SendConfirmed: strictly older timestamp is rejected, while same-ms or newer with lower seq updates the joint row.
        val (store2, _) = gatedStore(initial)
        store2.dispatch(
            SharedActivityIntent.ApplyLocalMessageWrite(
                SyncCoreLocalMessageWrite.SendConfirmed(
                    owner = owner,
                    streamChannelId = ChannelId("joint-1"),
                    message = message("m-old", channelId = "joint-1", timestamp = "2026-07-13T01:00:00Z", seq = 999L),
                )
            )
        )
        runCurrent()
        assertEquals(initial.lastMessageId, store2.row(jointChannel.key).lastMessageId, "older non-optimistic SendConfirmed rejected even with higher seq")
        store2.dispatch(
            SharedActivityIntent.ApplyLocalMessageWrite(
                SyncCoreLocalMessageWrite.SendConfirmed(
                    owner = owner,
                    streamChannelId = ChannelId("joint-1"),
                    message = message("m-same-ms", channelId = "joint-1", timestamp = SERVED_AT, seq = 11L),
                )
            )
        )
        runCurrent()
        assertEquals(MessageId("m-same-ms"), store2.row(jointChannel.key).lastMessageId, "same-ms new SendConfirmed passes through")
    }

    @Test
    fun reviveRetainedReadRowAndCatchUpOnJointRowNeverCompareSeq() = runTest {
        val served =
            jointChannel.copy(
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                lastMessageId = MessageId("m-10"),
                lastMessageAt = SERVED_AT,
                unreadCount = 1,
            )
        val lagging = served.copy(latestActivitySeq = "150", readStateLatestActivitySeq = "150", unreadCount = 0)
        val caughtUp =
            served.copy(
                latestActivitySeq = "12",
                readStateLatestActivitySeq = "12",
                lastMessageId = MessageId("m-11"),
                lastMessageAt = LIVE_AT,
                unreadCount = 1,
            )
        val inbox = FakeInboxRepository(listOf(snapshot(listOf(served)), snapshot(listOf(lagging)), snapshot(listOf(caughtUp))))
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                realtimeBackgroundRefreshIntervalMillis = 2_500L,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.SetFilter(InboxFilter.Unread))
        runCurrent()
        val row = store.row(jointChannel.key)
        store.dispatch(SharedActivityIntent.MarkRead(row))
        store.dispatch(SharedActivityIntent.RowOpened(row))
        runCurrent()
        assertEquals(setOf(jointChannel.key), store.state.value.retainedReadRowKeys)

        // Newer live message with numerically LOWER seq (11 < 100) must revive the retained read joint row.
        store.dispatch(liveChannel())
        runCurrent()
        assertEquals(1 to MessageId("m-11"), store.row(jointChannel.key).let { it.unreadCount to it.lastMessageId }, "joint row revives by id+time despite lower seq")

        // First reconcile returns lagging row with HIGHER seq (150 > 11) still at m-10: catch-up must keep retrying.
        advanceTimeBy(2_501L)
        runCurrent()
        assertEquals(2, inbox.initialLoadCount, "first reconcile ran")

        // Retry fires and gets caughtUp row carrying m-11 at LOWER seq (12): catch-up must stop.
        advanceTimeBy(ActivityRealtimeCatchUpRetryDelaysMillis.first() + 2_501L)
        runCurrent()
        assertEquals(3, inbox.initialLoadCount, "catch-up retry ran despite lagging higher seq")

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(3, inbox.initialLoadCount, "catch-up ended once served row carried m-11 despite lower seq")
    }

    @Test
    fun replyThreadSummaryFactOmitsSeqOnJointRowSoFreshnessAdvancesByTime() = runTest {
        val ledger = SharedThreadFreshnessLedger()
        val initial =
            jointChannel.copy(
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                lastMessageId = MessageId("m-10"),
                lastMessageAt = SERVED_AT,
            )
        val inbox = GatedInbox(snapshot(listOf(initial)))
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                replyThreadFreshnessLedger = ledger,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { true },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val before = ledger.captureContent("server-1", "joint-1")

        // Live message with numerically LOWER seq (11 < 100) and newer timestamp must advance content generation.
        store.dispatch(liveChannel())
        runCurrent()
        val after = ledger.captureContent("server-1", "joint-1")
        assertNotEquals(before, after, "joint row freshness advances by timestamp when live seq is lower than served seq")
    }

    @Test
    fun followedTaskUnreadStoreNeverComparesSeqOnJointTaskRow() = runTest {
        val jointTaskItem =
            jointThread.copy(
                threadChannelId = ChannelId("joint-task-conv-1"),
                latestActivitySeq = "100",
                readStateLatestActivitySeq = "100",
                latestActivityMessageId = MessageId("m-10"),
                latestActivityAt = SERVED_AT,
                replyCount = 2,
                unreadCount = 1,
                taskConversation = InboxTaskConversation(taskId = TaskId("task-j1"), taskTitle = "Joint task"),
            )
        val extracted = extractUnreadFollowedTaskEntries(listOf(jointTaskItem))
        val entry = extracted.single()
        assertEquals(true, entry.isJoint)
        assertEquals(null, entry.latestActivitySeq, "joint followed-task entry omits seq")

        var currentEntries = extracted
        val store =
            SharedFollowedTaskUnreadStore(
                dataSource =
                    object : FollowedTaskUnreadDataSource {
                        override suspend fun readUnreadTaskConversationIds(serverId: ServerId, fetchReason: InboxFetchReason): Set<String> =
                            currentEntries.mapTo(linkedSetOf()) { it.conversationId }

                        override suspend fun readUnreadTaskEntries(serverId: ServerId, fetchReason: InboxFetchReason): Set<FollowedTaskUnreadEntry> =
                            currentEntries
                    },
                scope = this,
                appForeground = MutableStateFlow(true),
                realtimeThrottleMillis = 0L,
            )
        store.load("srv-1")
        advanceUntilIdle()
        assertEquals(true, store.state.value.hasUnreadFor("srv-1"))

        // Marking read with a high explicit maxReadSeq ("999") must NOT block a newer reply with lower seq (11).
        store.markConversationRead("srv-1", ChannelId("joint-task-conv-1"), TaskId("task-j1"), maxReadSeq = "999")
        assertEquals(false, store.state.value.hasUnreadFor("srv-1"))

        // Lagging refetch with the same message stays suppressed.
        store.refresh("srv-1", InboxFetchReason.Visibility)
        advanceUntilIdle()
        assertEquals(false, store.state.value.hasUnreadFor("srv-1"))

        // Live message with lower seq (11 < 999) and newer timestamp clears watermark and allows unread to relight.
        currentEntries =
            extractUnreadFollowedTaskEntries(
                listOf(jointTaskItem.copy(latestActivitySeq = "11", latestActivityMessageId = MessageId("m-11"), latestActivityAt = LIVE_AT, replyCount = 3))
            )
        store.applyRealtimeEvent(
            eventServerId = "srv-1",
            event =
                MessageNew(
                    message(
                        id = "m-11",
                        channelId = "joint-task-conv-1",
                        timestamp = LIVE_AT,
                        seq = 11L,
                        conversationContext = MessageConversationContext(channelKind = ConversationKind.Task, taskId = TaskId("task-j1")),
                    )
                ),
            currentUserId = "user-1",
        )
        advanceUntilIdle()
        assertEquals(true, store.state.value.hasUnreadFor("srv-1"), "joint followed task relights by id+time despite lower seq")
    }

    private companion object {
        /** The served time of the row's latest message; live messages here are created at [LIVE_AT] (message()'s default). */
        const val SERVED_AT = "2026-07-13T02:00:00Z"
        const val LIVE_AT = "2026-07-13T03:00:00Z"
    }
}
