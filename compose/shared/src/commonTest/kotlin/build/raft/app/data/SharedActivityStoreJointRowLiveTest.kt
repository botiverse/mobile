package build.raft.app.data

import build.raft.app.ActivitySwipeDoneDecision
import build.raft.app.activitySwipeDoneHasNewerActivity
import build.raft.app.evaluateActivitySwipeDone
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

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
        val patched = jointChannel.copy(lastMessageId = MessageId("m-11"), unreadCount = 1)
        val held = patched.activityOverlayMarker()
        assertEquals(Triple("10", MessageId("m-11"), true), Triple(held.seq, held.anchor, held.joint))
        assertEquals(false, jointChannel.copy(latestActivitySeq = "9", readStateLatestActivitySeq = "9").activityOverlayMarker().isNewerThan(held))
        assertEquals(false, patched.copy(readStateLatestActivitySeq = "50").activityOverlayMarker().isNewerThan(held))
        assertEquals(true, jointChannel.copy(readStateLatestActivitySeq = "52", lastMessageId = MessageId("m-13")).activityOverlayMarker().isNewerThan(held))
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
    }

    @Test
    fun optimisticSendAndConfirmOnJointRowReconcileByTimeNeverBySeq() = runTest {
        val initial = jointChannel.copy(latestActivitySeq = "100", readStateLatestActivitySeq = "100", lastMessageAt = SERVED_AT)
        val (store, inbox) = gatedStore(initial)
        val owner = SyncCoreLocalWriteOwner("production", "server-1", "user-1")
        val selfAuthor = MemberProfile(id = MemberId("user-1"), displayName = "Me", handle = "me", kind = MemberKind.Human, presence = Presence.Online)

        // Stage optimistic send at LIVE_AT.
        store.dispatch(
            SharedActivityIntent.ApplyLocalMessageWrite(
                SyncCoreLocalMessageWrite.OptimisticSendStaged(
                    owner = owner,
                    streamChannelId = ChannelId("joint-1"),
                    localMessageId = "local-1",
                    randomId = "rand-1",
                    body = "sending",
                    timestampLabel = LIVE_AT,
                    author = selfAuthor,
                )
            )
        )
        runCurrent()
        assertEquals(MessageId("local-1"), store.row(jointChannel.key).lastMessageId)

        // Older message at a numerically higher seq (200 > 100) must NOT release the optimistic hold.
        answer(
            store,
            inbox,
            initial.copy(latestActivitySeq = "200", readStateLatestActivitySeq = "200", lastMessageId = MessageId("m-9"), lastMessageAt = "2026-07-13T01:00:00Z")
        )
        assertEquals(MessageId("local-1"), store.row(jointChannel.key).lastMessageId, "older by time, higher seq keeps optimistic")

        // Newer message at a numerically lower seq (9 < 100) releases the optimistic hold.
        answer(
            store,
            inbox,
            initial.copy(latestActivitySeq = "9", readStateLatestActivitySeq = "9", lastMessageId = MessageId("m-13"), lastMessageAt = "2026-07-13T04:00:00Z")
        )
        assertEquals(MessageId("m-13"), store.row(jointChannel.key).lastMessageId, "newer by time, lower seq wins")

        // Non-optimistic SendConfirmed with lower seq (11 < 100) and newer timestamp updates the joint row.
        val (store2, _) = gatedStore(initial)
        store2.dispatch(
            SharedActivityIntent.ApplyLocalMessageWrite(
                SyncCoreLocalMessageWrite.SendConfirmed(
                    owner = owner,
                    streamChannelId = ChannelId("joint-1"),
                    message = message("m-11", channelId = "joint-1", seq = 11L),
                )
            )
        )
        runCurrent()
        assertEquals(MessageId("m-11"), store2.row(jointChannel.key).lastMessageId, "non-optimistic SendConfirmed on joint row decides by time")
    }

    private companion object {
        /** The served time of the row's latest message; live messages here are created at [LIVE_AT] (message()'s default). */
        const val SERVED_AT = "2026-07-13T02:00:00Z"
        const val LIVE_AT = "2026-07-13T03:00:00Z"
    }
}
