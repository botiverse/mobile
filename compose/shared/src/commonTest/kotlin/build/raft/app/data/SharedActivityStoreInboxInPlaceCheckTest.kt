package build.raft.app.data

import build.raft.app.data.realtime.PerReceiverReadStateCheckpoint
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `mobile_inbox_inplace_v0` drift telemetry (web `checkInPlaceDrift`, slock
 * packages/web/src/store/inboxInPlaceUnread.ts): each reset answer of the All list is checked
 * against the rows a live message patched in place, and one `activity:inplace_check` per judged
 * row goes to the sink (every conflict, one noop in 20). Flag off, nothing is sent. The web rules
 * (#triage:#244) hold whatever `inbox_row_position_v1` says: `served_ahead`-only is a match, a note
 * nobody judged expires, an answer behind the accepted read or one a read changed under judges
 * nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreInboxInPlaceCheckTest {
    private class Sent(val serverId: String, val check: ActivityInPlaceCheck)

    private class Fixture(val store: SharedActivityStore, val inbox: FakeInboxRepository, val sent: MutableList<Sent>)

    private val readStates = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore())
    private val appForeground = MutableStateFlow(true)

    /** Accepts a read of channel-1 up to seq 9 (version [version]), as a read ack or a `read_state:updated` would. */
    private fun acceptChannelRead(version: Long) {
        readStates.writeReadStateCheckpoint(
            ServerId("server-1"),
            MemberId("user-1"),
            ChannelId("channel-1"),
            PerReceiverReadStateCheckpoint(version = version, maxReadSeq = 9L)
        )
    }

    /** `k=v` fields of an `outcomeDetail` (`trigger=…;existed=…;…`). */
    private fun ActivityInPlaceCheck.fields(): Map<String, String> =
        outcomeDetail.split(';').associate { it.substringBefore('=') to it.substringAfter('=', "") }

    /** [answers]: the first is the initial load, then one per later read; [beforeLoad] runs while read N is on the network. */
    private fun TestScope.loadedStore(
        answers: List<List<InboxItem>>,
        inPlace: Boolean = true,
        beforeLoad: (callNumber: Int) -> Unit = {}
    ): Fixture {
        val inbox = FakeInboxRepository(initialSnapshots = answers.map(::snapshot), beforeInitialLoad = { beforeLoad(it) })
        val sent = mutableListOf<Sent>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = readStates,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                appForeground = appForeground,
                inboxInPlaceEnabled = { inPlace },
                inPlaceCheckSink = { serverId, check -> sent += Sent(serverId, check) }
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, inbox.initialLoadCount)
        return Fixture(store, inbox, sent)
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

    /** Lets the in-place reconcile read run (`inplace_reconcile`). */
    private fun TestScope.untilReconcile() {
        advanceTimeBy(ActivityInPlaceReconcileIntervalMillis + 1L)
        runCurrent()
    }

    @Test
    fun anAnswerThatAgreesWithThePatchedRowSendsASampledNoop() = runTest {
        val patched = channelRow.copy(latestActivitySeq = "11", unreadCount = 1, hasMention = true)
        val f = loadedStore(listOf(listOf(otherRow, channelRow), listOf(patched, otherRow)))

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L, mentionsMe = true))
        untilReconcile()

        assertEquals(2, f.inbox.initialLoadCount, "the inplace_reconcile read answered")
        val sent = f.sent.single()
        assertEquals("server-1", sent.serverId)
        with(sent.check) {
            assertEquals("channel:channel-1", entityId)
            assertEquals(InboxRefreshTrigger.MessageNew, trigger)
            assertEquals(true, rowExisted)
            assertEquals("match", result)
            assertEquals(ActivityInPlaceCheckOutcome.Noop, outcome)
            assertEquals(ActivityInPlaceNoopSample, sampleRate)
        }
    }

    @Test
    fun unreadMentionAndOrderDriftAreConflictsSentEveryTime() = runTest {
        // The served channel row has the patched seq but another unread, no mention and a lower place.
        val served = channelRow.copy(latestActivitySeq = "11", unreadCount = 2, hasMention = false)
        val f = loadedStore(listOf(listOf(otherRow, channelRow), listOf(otherRow, served)))

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L, mentionsMe = true))
        untilReconcile()

        val check = f.sent.single().check
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, check.outcome)
        assertEquals("unread+mention+order", check.result)
        assertEquals(1, check.sampleRate)
        val fields = check.fields()
        assertEquals(
            listOf("1/2", "1/0", "0/1", "0"),
            listOf(fields["unread"], fields["mention"], fields["order"], fields["ahead"])
        )
        assertEquals("list", check.scope, "scope is sent with inbox_row_position_v1 off too (web)")
    }

    @Test
    fun aThreadReplyPatchIsCheckedWithTheThreadReplyTrigger() = runTest {
        val served = threadRow.copy(latestActivitySeq = "21", replyCount = 3, unreadCount = 1)
        val f = loadedStore(listOf(listOf(otherRow, threadRow), listOf(served, otherRow)))

        f.store.dispatch(reply("r-21", seq = 21L, replyCount = 3))
        untilReconcile()

        val check = f.sent.single().check
        assertEquals("thread:thread-1", check.entityId)
        assertEquals(InboxRefreshTrigger.ThreadReply, check.trigger)
        assertEquals("match", check.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, check.outcome)
    }

    @Test
    fun aNeighbourBumpedAheadOfItsServedCopyDoesNotMoveTheJudgedRow() = runTest {
        // slock #14247 aheadOfServed: the thread row was bumped by a reply the answer does not have
        // yet, so the answer still sorts it last; left out of the order comparison, the channel row
        // the answer has caught up on keeps its place (it was a false `order` conflict before).
        val servedChannel = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val f = loadedStore(listOf(listOf(otherRow, channelRow, threadRow), listOf(servedChannel, otherRow, threadRow)))

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        f.store.dispatch(reply("r-21", seq = 21L, replyCount = 3))
        assertEquals(listOf(threadRow.key, channelRow.key, otherRow.key), f.store.state.value.items.map { it.key })
        untilReconcile()

        assertEquals(2, f.inbox.initialLoadCount, "the inplace_reconcile read answered")
        with(f.sent.single().check) {
            assertEquals("channel:channel-1", entityId)
            assertEquals("match", result)
            assertEquals(ActivityInPlaceCheckOutcome.Noop, outcome)
            assertEquals("0/0" to "1", fields()["order"] to fields()["ahead"])
        }
        // The thread row's answer is still behind its reply: it judges nothing yet.
        assertTrue(f.sent.none { it.check.entityId == threadRow.key })
    }

    @Test
    fun rowsAheadOfTheAnswerAreLeftOutOfTheOrderComparisonOnly() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        val channel = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val bumpedThread = threadRow.copy(latestActivitySeq = "21")
        val local = listOf(bumpedThread, channel, otherRow)

        check.notePatched(channel, InboxRefreshTrigger.MessageNew)
        val lagging = check.check(local = local, served = listOf(channel, otherRow, threadRow)).single()
        assertEquals("match", lagging.result)
        assertEquals("0/0" to "1", lagging.fields()["order"] to lagging.fields()["ahead"])

        // An answer that has the thread's reply and still sorts it below is a real order drift.
        check.notePatched(channel, InboxRefreshTrigger.MessageNew)
        val caughtUp = check.check(local = local, served = listOf(channel, otherRow, bumpedThread)).single()
        assertEquals("order", caughtUp.result)
        assertEquals("1/0" to "0", caughtUp.fields()["order"] to caughtUp.fields()["ahead"])
    }

    /**
     * slock #18963 `behindServed`, the mirror of `aheadOfServed`: a neighbour the answer has at a
     * newer message than the list here (one this phone has not received yet) is sorted at its new
     * place there and its old one here, so it is left out of the order comparison and counted as
     * `behind=N` (anywhere in the list, not only above the judged row). The judged row itself is never
     * left out this way: its own lag is `served_ahead`, `behind=0`.
     */
    @Test
    fun neighboursTheAnswerHasNewerAreLeftOutOfTheOrderComparisonAndCountedBehind() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        val channel = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val local = listOf(channel, otherRow, threadRow)

        check.notePatched(channel, InboxRefreshTrigger.MessageNew)
        val lagging =
            check.check(
                local = local,
                served = listOf(otherRow.copy(latestActivitySeq = "6"), channel, threadRow.copy(latestActivitySeq = "21")),
            ).single()
        assertEquals("match", lagging.result, lagging.outcomeDetail)
        assertEquals(listOf("0/0", "0", "2"), listOf(lagging.fields()["order"], lagging.fields()["ahead"], lagging.fields()["behind"]))

        check.notePatched(channel, InboxRefreshTrigger.MessageNew)
        val ownLag = check.check(local = listOf(otherRow, channel), served = listOf(channel.copy(latestActivitySeq = "12", unreadCount = 2), otherRow)).single()
        assertEquals("served_ahead", ownLag.result, ownLag.outcomeDetail)
        assertEquals("1/0" to "0", ownLag.fields()["order"] to ownLag.fields()["behind"])
    }

    @Test
    fun aThreadSystemMessageCountsInPlaceOnlyAsTheServerCountsIt() = runTest {
        val f = loadedStore(listOf(listOf(otherRow, threadRow)))

        fun system(id: String, seq: Long, provenance: MessageSystemProvenance?) =
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message(id, channelId = "thread-1", authorId = "system", seq = seq).copy(messageType = MessageType.System),
                    systemProvenance = provenance
                )
            )

        fun unread() = f.store.state.value.items.single { it.key == threadRow.key }.unreadCount

        // Caused by someone else, a counted subtype: one more unread, as the server counts it.
        f.store.dispatch(system("s-21", 21L, MessageSystemProvenance("task.lifecycle_thread", "agent", "agent-1")))
        assertEquals(1, unread())
        // Caused by the reader: born read.
        f.store.dispatch(system("s-22", 22L, MessageSystemProvenance("task.lifecycle_thread", "user", "user-1")))
        assertEquals(1, unread())
        // The followed-thread rule's uncounted and agents-only subtypes (slock #16677 / #16678).
        f.store.dispatch(system("s-23", 23L, MessageSystemProvenance("channel.self_unfollow_thread", "agent", "agent-1")))
        f.store.dispatch(system("s-24", 24L, MessageSystemProvenance("task.deleted_summary", null, null)))
        f.store.dispatch(system("s-24b", 25L, MessageSystemProvenance("agent.server_role_hint", "user", "user-2", countsUnread = true, agentOnly = true)))
        assertEquals(1, unread())
        // No provenance on the frame (like a thread:updated reply): it cannot be judged, so it does not count.
        f.store.dispatch(system("s-25", 26L, provenance = null))
        assertEquals(1, unread())
        // A null subtype with no actor still counts.
        f.store.dispatch(system("s-26", 27L, MessageSystemProvenance(null, null, null)))
        assertEquals(2, unread())
        assertEquals("27", f.store.state.value.items.first().latestActivitySeq, "every line still moves the row")

        // An uncounted line that @-mentions the reader adds no unread but still lights the @ (web liveUnreadFields).
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("s-27", channelId = "thread-1", authorId = "system", seq = 28L).copy(
                        messageType = MessageType.System,
                        mentions = listOf(MessageMention(type = "user", id = "user-1"))
                    ),
                    systemProvenance = MessageSystemProvenance("task.deleted_summary", "agent", "agent-1")
                )
            )
        )
        val mentioned = f.store.state.value.items.single { it.key == threadRow.key }
        assertEquals(2, mentioned.unreadCount)
        assertEquals(true to MessageId("s-27"), mentioned.hasMention to mentioned.firstMentionMessageId)

        // slock #16667: history-only notice (countsUnread=false) does not bump unread, while a
        // personal mention still lights `@` on channel and thread rows alike.
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("s-28", channelId = "thread-1", authorId = "system", seq = 29L).copy(
                        messageType = MessageType.System,
                        countsUnread = false,
                    ),
                    systemProvenance = MessageSystemProvenance("channel.agent_membership", "user", "user-2", countsUnread = false)
                )
            )
        )
        assertEquals(2, unread())

        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("s-29", channelId = "thread-1", authorId = "system", seq = 30L).copy(
                        messageType = MessageType.System,
                        countsUnread = true,
                    ),
                    systemProvenance = MessageSystemProvenance("channel.agent_membership", "user", "user-2", countsUnread = true)
                )
            )
        )
        assertEquals(3, unread())
    }

    @Test
    fun aChannelHistoryOnlySystemMessageAddsNoUnreadWhileMentionStillLightsAt() = runTest {
        val f = loadedStore(listOf(listOf(otherRow, channelRow)))

        // countsUnread=false without mention: moves row preview/seq, leaves unread at 0 and hasMention false.
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("c-11", channelId = "channel-1", authorId = "system", seq = 11L).copy(
                        messageType = MessageType.System,
                        countsUnread = false,
                    ),
                    systemProvenance = MessageSystemProvenance("channel.agent_membership", "user", "user-2", countsUnread = false)
                )
            )
        )
        val afterNotice = f.store.state.value.items.single { it.key == channelRow.key }
        assertEquals(0, afterNotice.unreadCount)
        assertEquals(false, afterNotice.hasMention)

        // countsUnread=false with a personal mention of user-1: still 0 unread, but lights `@`.
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                MessageNew(
                    message("c-12", channelId = "channel-1", authorId = "system", seq = 12L).copy(
                        messageType = MessageType.System,
                        countsUnread = false,
                        mentions = listOf(MessageMention(type = "user", id = "user-1")),
                    ),
                    systemProvenance = MessageSystemProvenance("channel.agent_membership", "user", "user-2", countsUnread = false)
                )
            )
        )
        val afterMention = f.store.state.value.items.single { it.key == channelRow.key }
        assertEquals(0, afterMention.unreadCount)
        assertEquals(true, afterMention.hasMention)
        assertEquals(MessageId("c-12"), afterMention.firstMentionMessageId)
    }

    @Test
    fun aThreadRowHeldOverALaggingAnswerGivesWayPastTheStaleListBound() = runTest {
        // Web preserveNewerThreadActivity `until` (slock #14247): not gated by mobile_inbox_inplace_v0.
        val f = loadedStore(listOf(listOf(otherRow, threadRow), listOf(otherRow, threadRow)))

        f.store.dispatch(reply("r-21", seq = 21L, replyCount = 3))
        untilReconcile()
        assertEquals(2, f.inbox.initialLoadCount, "the inplace_reconcile read answered, still behind")
        val held = f.store.state.value.items.single { it.key == threadRow.key }
        // The held row keeps the patched reply (its served seq stays, withRealtimeActivityProjection).
        assertEquals(MessageId("r-21") to 3, held.latestActivityMessageId to held.replyCount, "inside 90 s the patch holds")
        assertTrue(threadRow.key in f.store.realtimeHighWaterKeysForTest())

        advanceTimeBy(ActivityLocalMutationHoldMillis)
        f.store.dispatch(SharedActivityIntent.PullRefresh)
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(3, f.inbox.initialLoadCount)
        val served = f.store.state.value.items.single { it.key == threadRow.key }
        assertEquals("20" to MessageId("latest-thread"), served.latestActivitySeq to served.latestActivityMessageId, "the served row wins")
        assertEquals(2, served.replyCount)
        assertTrue(threadRow.key !in f.store.realtimeHighWaterKeysForTest(), "the high-water entry is gone")
    }

    @Test
    fun anAnswerStillBehindThePatchJudgesNothingUntilOneReachesIt() = runTest {
        val behind = channelRow.copy(unreadCount = 0)
        val reached = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val f = loadedStore(listOf(listOf(otherRow, channelRow), listOf(behind, otherRow), listOf(reached, otherRow)))

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        untilReconcile()
        assertEquals(2, f.inbox.initialLoadCount)
        assertTrue(f.sent.isEmpty(), "the lagging answer judges nothing")

        f.store.dispatch(SharedActivityIntent.PullRefresh)
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(3, f.inbox.initialLoadCount)
        assertEquals(listOf("match"), f.sent.map { it.check.result })
    }

    @Test
    fun aRowTheListLackedIsCheckedWhenTheRealtimeFallbackReadBringsIt() = runTest {
        val arrived = activityItem("channel-9", unreadCount = 1).copy(latestActivitySeq = "1")
        val f = loadedStore(listOf(listOf(channelRow), listOf(arrived, channelRow)))

        f.store.dispatch(live("m-1", channelId = "channel-9", seq = 1L))
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()

        assertEquals(2, f.inbox.initialLoadCount, "the realtime_fallback read answered")
        with(f.sent.single().check) {
            assertEquals("channel:channel-9", entityId)
            assertEquals(false, rowExisted)
            assertEquals("appeared", result)
            assertEquals(ActivityInPlaceCheckOutcome.Noop, outcome)
            assertEquals("1", fields()["served_unread"])
            assertEquals("realtime_fallback" to "0", fields()["fetch_reason"] to fields()["resumed"])
        }
    }

    @Test
    fun flagOffSendsNothing() = runTest {
        val served = channelRow.copy(latestActivitySeq = "11", unreadCount = 3)
        val f = loadedStore(listOf(listOf(otherRow, channelRow), listOf(otherRow, served)), inPlace = false)

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L, mentionsMe = true))
        f.store.dispatch(live("m-1", channelId = "channel-9", seq = 1L))
        advanceTimeBy(2 * ActivityInPlaceReconcileIntervalMillis)
        runCurrent()

        assertEquals(2, f.inbox.initialLoadCount, "the realtime_fallback read answered")
        assertTrue(f.sent.isEmpty())
    }

    @Test
    fun oneAgreementInTwentyIsSentAndEveryConflict() {
        var now = 0L
        val check = ActivityInPlaceDriftCheck(nowMillis = { now })
        val row = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val sent = mutableListOf<ActivityInPlaceCheck>()
        repeat(21) {
            check.notePatched(row, InboxRefreshTrigger.MessageNew)
            sent += check.check(local = listOf(row), served = listOf(row))
        }
        check.notePatched(row, InboxRefreshTrigger.MessageNew)
        sent += check.check(local = listOf(row), served = listOf(row.copy(unreadCount = 4)))
        assertEquals(listOf("match", "match", "unread"), sent.map { it.result }, "the 1st and 21st agreement, then the conflict")
        assertEquals(listOf(20, 20, 1), sent.map { it.sampleRate })

        // A note past the stale-list bound is not judged: it is sent as expired (web emitExpired), whatever the flag.
        check.notePatched(row, InboxRefreshTrigger.MessageNew)
        now += ActivityInPlaceCheckTtlMillis + 1L
        val expired = check.check(local = listOf(row), served = listOf(row.copy(unreadCount = 4))).single()
        assertEquals("expired", expired.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop to 1, expired.outcome to expired.sampleRate)
        assertEquals("${ActivityInPlaceCheckTtlMillis + 1L}" to "0", expired.fields()["age_ms"] to expired.fields()["read_behind"])
        assertTrue(check.isEmpty)
    }

    @Test
    fun theTraceAttributesAreTheWebStateTransitionShape() {
        val attrs =
            ActivityInPlaceCheck(
                entityId = "thread:thread-1",
                trigger = InboxRefreshTrigger.ThreadReply,
                rowExisted = true,
                result = "unread",
                outcome = ActivityInPlaceCheckOutcome.Conflict,
                sampleRate = 1,
                outcomeDetail = "trigger=thread_reply;existed=1;result=unread",
                timestampMillis = 1_700L
            ).stateTransitionTraceAttrs()

        val key = attrs.getValue("key").jsonObject
        assertEquals("inbox", key.getValue("domain").jsonPrimitive.content)
        assertEquals("activity:inplace_check", key.getValue("event").jsonPrimitive.content)
        assertEquals("conflict", key.getValue("outcome").jsonPrimitive.content)
        assertEquals("thread:thread-1", key.getValue("entityId").jsonPrimitive.content)
        val meta = attrs.getValue("meta").jsonObject
        assertEquals("trigger=thread_reply;existed=1;result=unread", meta.getValue("outcomeDetail").jsonPrimitive.content)
        assertEquals(1L, meta.getValue("touched").jsonPrimitive.long)
        assertEquals(1_700L, meta.getValue("timestamp").jsonPrimitive.long)
        assertEquals("thread_reply", attrs.getValue("inbox.inplace.trigger").jsonPrimitive.content)
        assertEquals("true", attrs.getValue("inbox.inplace.row_existed").jsonPrimitive.content)
        assertEquals("unread", attrs.getValue("inbox.inplace.result").jsonPrimitive.content)
        assertEquals("1", attrs.getValue("inbox.inplace.sample_rate").jsonPrimitive.content)
        assertNull(attrs["inbox.inplace.fetch_reason"], "not sent when not set (row checks)")
        assertNull(attrs["inbox.inplace.resumed"])
    }

    @Test
    fun servedReadBehindScopesAreTheRowsReadOlderAndLowerThanTheAcceptedRead() {
        // Served: read v2 up to 8, activity up to 11.
        val served = channelRow.copy(readStateVersion = 2L, readStateMaxReadSeq = "8", readStateLatestActivitySeq = "11")
        // ledger -> behind?
        val cases =
            listOf(
                ActivityLedgerReadState(maxReadSeq = 9L, readStateVersion = 3L) to true,
                null to false,
                ActivityLedgerReadState(maxReadSeq = 9L, readStateVersion = 2L) to false,
                ActivityLedgerReadState(maxReadSeq = 8L, readStateVersion = 3L) to false,
                ActivityLedgerReadState(maxReadSeq = 11L, readStateVersion = 3L) to false,
            )
        cases.forEach { (ledger, behind) ->
            val expected = if (behind) setOf("channel-1") else emptySet()
            assertEquals(expected, servedReadBehindScopes(listOf(served)) { ledger }, "ledger=$ledger")
        }
        val noFrontier = channelRow.copy(readStateVersion = null)
        assertTrue(servedReadBehindScopes(listOf(noFrontier)) { cases.first().first }.isEmpty(), "a row served without its read frontier")
        // #raft-architecture:#67 (Tenny 78c9b8a8): joint rows carry no anchor in ActivityLedgerReadState
        // and are never judged read-behind by seq.
        val jointServed = served.copy(channelKind = ConversationKind.Joint, channelType = "joint")
        assertTrue(servedReadBehindScopes(listOf(jointServed)) { cases.first().first }.isEmpty(), "a joint row is not judged read-behind by seq")
    }

    private enum class SecondAnswer { Reached, Ahead, ReadChangedUnderIt, BehindTheRead }

    @Test
    fun theSecondAnswerJudgesOrWaitsAsWebDoesWithRowPositionOff() = runTest {
        val reached = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        SecondAnswer.entries.forEach { case ->
            val second =
                when (case) {
                    SecondAnswer.Reached, SecondAnswer.ReadChangedUnderIt -> reached
                    SecondAnswer.Ahead -> reached.copy(latestActivitySeq = "12")
                    // Its count is not what is judged here (the skip is): the same as the patched row's.
                    SecondAnswer.BehindTheRead ->
                        reached.copy(readStateVersion = 2L, readStateMaxReadSeq = "8", readStateLatestActivitySeq = "11")
                }
            val third = reached.copy(readStateVersion = 3L, readStateMaxReadSeq = "9", readStateLatestActivitySeq = "11")
            if (case == SecondAnswer.BehindTheRead) acceptChannelRead(version = 3L)
            val f =
                loadedStore(listOf(listOf(otherRow, channelRow), listOf(second, otherRow), listOf(third, otherRow))) { call ->
                    if (call == 2 && case == SecondAnswer.ReadChangedUnderIt) acceptChannelRead(version = 5L)
                }

            val patchedAt = testScheduler.currentTime
            f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
            untilReconcile()
            assertEquals(2, f.inbox.initialLoadCount, "$case: the inplace_reconcile read answered")
            val judgedAtOnce = case == SecondAnswer.Reached || case == SecondAnswer.Ahead
            assertEquals(if (judgedAtOnce) 1 else 0, f.sent.size, "$case: judged by the second answer")
            if (!judgedAtOnce) {
                f.store.dispatch(SharedActivityIntent.PullRefresh)
                advanceTimeBy(1_000L)
                runCurrent()
                assertEquals(3, f.inbox.initialLoadCount, "$case: the pull answered")
            }
            val check = f.sent.single().check
            val fields = check.fields()
            assertEquals("match", check.result, "$case")
            assertEquals(if (case == SecondAnswer.Ahead) "1" else null, fields["served_ahead"], "$case")
            assertEquals(if (case == SecondAnswer.BehindTheRead) "1" else null, fields["read_behind"], "$case")
            val reason = if (judgedAtOnce) "inplace_reconcile" else "manual"
            assertEquals(reason to "0", fields["fetch_reason"] to fields["resumed"], "$case")
            assertEquals(reason to false, check.fetchReason to check.resumed, "$case: attributes")
            assertTrue(check.timestampMillis > patchedAt, "$case")
            assertEquals((check.timestampMillis - patchedAt).toString(), fields["age_ms"], "$case: since the row was patched")
        }
    }

    @Test
    fun theFirstReadAfterAReturnToTheForegroundSaysResumed() = runTest {
        val reached = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        listOf(false, true).forEach { backgrounded ->
            // The third answer has the second message with another count: a conflict, always sent.
            val conflicting = reached.copy(latestActivitySeq = "12", unreadCount = 5)
            val f = loadedStore(listOf(listOf(otherRow, channelRow), listOf(reached, otherRow), listOf(conflicting, otherRow)))

            f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
            if (backgrounded) {
                appForeground.value = false
                runCurrent()
                appForeground.value = true
                runCurrent()
            }
            untilReconcile()
            assertEquals(2, f.inbox.initialLoadCount, "backgrounded=$backgrounded: one read answered")
            val first = f.sent.single().check
            assertEquals(backgrounded, first.resumed, "backgrounded=$backgrounded")
            assertEquals(if (backgrounded) "1" else "0", first.fields()["resumed"])

            // The next read is not the return's.
            f.store.dispatch(live("m-12", channelId = "channel-1", seq = 12L, mentionsMe = true))
            f.store.dispatch(SharedActivityIntent.PullRefresh)
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(3, f.inbox.initialLoadCount)
            assertEquals(listOf(backgrounded, false), f.sent.map { it.check.resumed }, "backgrounded=$backgrounded: the second read is not")
        }
    }

    // --- #triage:#245: ~30s convergence follow-up after selected=1 unread=0/N conflicts ---

    private data class RecordedRowRead(
        val serverId: ServerId,
        val rowIds: List<String>,
        val reason: InboxFetchReason?,
        val trigger: InboxRefreshTriggerCount?,
    )

    private class RowCapableInbox(
        listAnswers: List<List<InboxItem>>,
        private val rowAnswers: List<DataResult<InboxSnapshot>> = emptyList(),
    ) : InboxRepository by FakeInboxRepository(initialSnapshots = listAnswers.map(::snapshot)) {
        val rowReads = mutableListOf<RecordedRowRead>()
        private var rowAnswerIndex = 0

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            val context = currentCoroutineContext()[InboxFetchReasonContext]
            rowReads += RecordedRowRead(serverId, rowIds, context?.reason, context?.trigger)
            return if (rowAnswers.isEmpty()) {
                DataResult.Empty(EmptyReason.NoInboxItems)
            } else {
                rowAnswers.getOrElse(rowAnswerIndex++) { rowAnswers.last() }
            }
        }
    }

    private class SelectedFollowupFixture(
        val store: SharedActivityStore,
        val inbox: RowCapableInbox,
        val sent: MutableList<Sent>,
    )

    private fun TestScope.loadedStoreWithRows(
        listAnswers: List<List<InboxItem>>,
        rowAnswers: List<DataResult<InboxSnapshot>>,
        readingOnSight: () -> Set<String>?,
        rowPosition: Boolean = false,
        foreground: MutableStateFlow<Boolean> = MutableStateFlow(true),
    ): SelectedFollowupFixture {
        val inbox = RowCapableInbox(listAnswers = listAnswers, rowAnswers = rowAnswers)
        val sent = mutableListOf<Sent>()
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                perReceiverStateVersionStore = PerReceiverStateVersionStore(InMemoryRaftKeyValueStore()),
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                appForeground = foreground,
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { rowPosition },
                conversationsReadOnSight = readingOnSight,
                inPlaceCheckSink = { serverId, check -> sent += Sent(serverId, check) },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return SelectedFollowupFixture(store, inbox, sent)
    }

    private fun liveSelected(id: String, channelId: String, seq: Long, activeConversationId: String? = channelId) =
        SharedActivityIntent.ApplyRealtimeEvent(
            event = MessageNew(message(id, channelId = channelId, seq = seq)),
            activeConversationId = activeConversationId,
        )

    @Test
    fun selectedUnreadZeroConflictSchedulesThirtySecondFollowupAndConfirmsServerConvergence() = runTest {
        val initialOther = otherRow
        val matchingOther = otherRow.copy(latestActivitySeq = "6", unreadCount = 1)
        val servedUnread = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val converged = channelRow.copy(latestActivitySeq = "11", unreadCount = 0)
        val f =
            loadedStoreWithRows(
                listAnswers = listOf(
                    listOf(initialOther, channelRow),
                    listOf(matchingOther, channelRow),
                    listOf(servedUnread, matchingOther),
                ),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(converged)).copy(inboxBackend = "risingwave"))),
                readingOnSight = { setOf("channel-1") },
            )

        // Consume the 1st sampled noop on channel-2 so the next ordinary noop would be sampled out (1-in-20),
        // proving the selected follow-up always emits with sampleRate = 1.
        f.store.dispatch(live("m-6", channelId = "channel-2", seq = 6L))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(listOf("match"), f.sent.map { it.check.result })

        // Live message arrives in selected channel-1 (read on sight -> local unread=0), server still reports unread=1.
        f.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(2, f.sent.size)
        val initialConflict = f.sent.last().check
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, initialConflict.outcome)
        assertEquals("unread", initialConflict.result)
        assertEquals(true, initialConflict.selected)
        assertEquals("0/1", initialConflict.fields()["unread"])

        // Read state event arrives while the 30s follow-up timer is waiting.
        advanceTimeBy(5_000L)
        f.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(PerReceiverReadStateScope(ChannelId("channel-1"), maxReadSeq = 11L, readStateVersion = 2L)),
                )
            )
        )
        runCurrent()

        // Not yet due just before 30s.
        advanceTimeBy(ActivitySelectedReadFollowupDelayMillis - 5_001L)
        runCurrent()
        assertTrue(f.inbox.rowReads.isEmpty(), "must wait full 30s before re-checking")

        // At +30s, a single-row read runs and confirms server convergence (unread=0/0).
        advanceTimeBy(1L)
        runCurrent()
        val rowRead = f.inbox.rowReads.single()
        assertEquals(ServerId("server-1"), rowRead.serverId)
        assertEquals(listOf("channel-1"), rowRead.rowIds)
        assertEquals(InboxFetchReason.PositionReread, rowRead.reason)
        assertEquals(InboxRefreshTriggerCount(InboxRefreshTrigger.MessageNew), rowRead.trigger)

        assertEquals(3, f.sent.size)
        val followup = f.sent.last().check
        assertEquals("channel:channel-1", followup.entityId)
        assertEquals(InboxRefreshTrigger.MessageNew, followup.trigger)
        assertEquals("match", followup.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, followup.outcome)
        assertEquals(1, followup.sampleRate, "selected follow-ups are never sampled out")
        assertEquals("row", followup.scope)
        assertEquals("risingwave", followup.backend)
        assertEquals(true, followup.selected)
        assertNull(followup.notJudgedCause)
        val fields = followup.fields()
        assertEquals("0/0", fields["unread"])
        assertEquals("0/0", fields["mention"])
        assertEquals("11/11", fields["position"])
        assertEquals("list", fields["initial_scope"])
        assertEquals("1", fields["initial_served_unread"])
        assertEquals("1", fields["selected_followup"])
        assertEquals(ActivitySelectedReadFollowupReason, fields["followup_reason"])
        assertEquals(ActivitySelectedReadFollowupDelayMillis.toString(), fields["age_ms"])
        assertEquals("1", fields["read_state"])

        // Privacy: no conversation id in outcomeDetail or flat inbox.inplace.* attributes.
        assertFalse(followup.outcomeDetail.contains("channel-1"), followup.outcomeDetail)
        val attrs = followup.stateTransitionTraceAttrs()
        attrs.entries
            .filter { (k, _) -> k.startsWith("inbox.inplace.") }
            .forEach { (k, v) -> assertFalse(v.toString().contains("channel-1"), "$k=$v") }
    }

    @Test
    fun selectedUnreadZeroFollowupStillUnreadEmitsConflictAndDoesNotLoopInfinitely() = runTest {
        val servedUnread = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val f =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(otherRow, channelRow), listOf(servedUnread, otherRow)),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(servedUnread)))),
                readingOnSight = { setOf("channel-1") },
            )

        f.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, f.sent.size)
        // Even if the client holds a local read overlay on the row (90s hold), the follow-up must check
        // the raw server unread count rather than masking a lingering server unread=1 down to 0.
        f.store.dispatch(SharedActivityIntent.MarkRead(f.store.state.value.items.first { it.key == channelRow.key }))
        runCurrent()

        advanceTimeBy(ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertEquals(1, f.inbox.rowReads.size)
        assertEquals(2, f.sent.size)
        val followup = f.sent.last().check
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, followup.outcome)
        assertEquals("unread", followup.result)
        assertEquals(1, followup.sampleRate)
        assertEquals(true, followup.selected)
        val fields = followup.fields()
        assertEquals("0/1", fields["unread"])
        assertEquals("1", fields["selected_followup"])
        assertEquals(ActivitySelectedReadFollowupReason, fields["followup_reason"])
        assertEquals("0", fields["read_state"])

        // Must never schedule a follow-up of a follow-up.
        advanceTimeBy(10 * ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertEquals(1, f.inbox.rowReads.size, "no follow-up loop")
        assertEquals(2, f.sent.size, "no extra check emitted")
    }

    /**
     * #raft-architecture:#67 (Tenny ba1ec0e9): every unread/@ conflict is re-checked, selected or not, whatever the
     * local count, and the re-check reports the row shown at re-check time, not a hard-coded 0.
     */
    @Test
    fun anyUnreadConflictSchedulesTheRecheckWhichReportsTheRowShownThen() = runTest {
        // Case 1: selected=0 + unread=0/1 (user left conversation before the list check ran).
        var reading = setOf("channel-1")
        val servedUnread = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val unselected =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(otherRow, channelRow), listOf(servedUnread, otherRow)),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(channelRow.copy(latestActivitySeq = "11", unreadCount = 0))))),
                readingOnSight = { reading },
            )
        unselected.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        reading = emptySet()
        unselected.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(false, unselected.sent.single().check.selected)
        assertEquals("0/1", unselected.sent.single().check.fields()["unread"])

        advanceTimeBy(2 * ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertEquals(1, unselected.inbox.rowReads.size, "selected=0 is re-checked too")
        val unselectedShown = unselected.store.state.value.items.first { it.key == channelRow.key }.unreadCount
        val unselectedRecheck = unselected.sent.last().check.fields()
        assertEquals("$unselectedShown/0", unselectedRecheck["unread"])
        assertEquals(ActivityConflictRecheckReason, unselectedRecheck["followup_reason"])

        // Case 2: selected=1 + unread=1/2 (local unread > 0).
        var readingTwo = emptySet<String>()
        val servedTwo = channelRow.copy(latestActivitySeq = "11", unreadCount = 2)
        val nonZeroLocal =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(otherRow, channelRow), listOf(servedTwo, otherRow)),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(servedTwo)))),
                readingOnSight = { readingTwo },
            )
        nonZeroLocal.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        readingTwo = setOf("channel-1")
        nonZeroLocal.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(true, nonZeroLocal.sent.single().check.selected)
        assertEquals("1/2", nonZeroLocal.sent.single().check.fields()["unread"])

        advanceTimeBy(2 * ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertEquals(1, nonZeroLocal.inbox.rowReads.size, "local unread > 0 is re-checked too")
        val shown = nonZeroLocal.store.state.value.items.first { it.key == channelRow.key }.unreadCount
        assertTrue(shown != 0, "the row shows unread")
        val recheck = nonZeroLocal.sent.last().check
        assertEquals("$shown/2", recheck.fields()["unread"], "the row shown at re-check time, not 0")
        assertEquals(if (shown == 2) "match" else "unread", recheck.result)
        assertEquals(ActivitySelectedReadFollowupReason, recheck.fields()["followup_reason"])
    }

    @Test
    fun serverSwitchClearAndBackgroundCancelOrSkipPendingSelectedFollowup() = runTest {
        val servedUnread = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val converged = channelRow.copy(latestActivitySeq = "11", unreadCount = 0)

        // Server switch cancels pending follow-up.
        val switched =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(otherRow, channelRow), listOf(servedUnread, otherRow), listOf(otherRow)),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(converged)))),
                readingOnSight = { setOf("channel-1") },
            )
        switched.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        switched.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, switched.sent.size)
        advanceTimeBy(10_000L)
        switched.store.dispatch(SharedActivityIntent.ServerSelected("server-2"))
        advanceTimeBy(2 * ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertTrue(switched.inbox.rowReads.isEmpty(), "server switch must cancel pending selected follow-up")
        assertEquals(1, switched.sent.size)

        // Store clear() cancels pending follow-up.
        val cleared =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(otherRow, channelRow), listOf(servedUnread, otherRow)),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(converged)))),
                readingOnSight = { setOf("channel-1") },
            )
        cleared.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        cleared.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        advanceTimeBy(10_000L)
        cleared.store.clear()
        advanceTimeBy(2 * ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertTrue(cleared.inbox.rowReads.isEmpty(), "clear() must cancel pending selected follow-up")
        assertEquals(1, cleared.sent.size)

        // Backgrounding skips the follow-up without firing a network request.
        val foreground = MutableStateFlow(true)
        val backgrounded =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(otherRow, channelRow), listOf(servedUnread, otherRow)),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(converged)))),
                readingOnSight = { setOf("channel-1") },
                foreground = foreground,
            )
        backgrounded.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        backgrounded.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        advanceTimeBy(10_000L)
        foreground.value = false
        runCurrent()
        advanceTimeBy(2 * ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertTrue(backgrounded.inbox.rowReads.isEmpty(), "backgrounded store must skip selected follow-up")
        assertEquals(1, backgrounded.sent.size)
    }

    @Test
    fun selectedFollowupPreservesPositionAuditAccountingDeduplicatesAndWorksOnSyncRow() = runTest {
        // 1. #raft-architecture:#67 (Tenny 590bd425): a position audit of a message read on arrival whose read cannot be
        //    seen acked (no read coordinator here) sends no `selected=1 unread=0/1` conflict and so no selected follow-up:
        //    its ~30s re-check is the audit's one check, still trigger position_audit (`audits scheduled == checks with
        //    trigger position_audit`).
        val baseRow = channelRow.copy(readStateLatestActivitySeq = "10")
        val auditServedUnread = baseRow.copy(latestActivitySeq = "15", readStateLatestActivitySeq = "15", unreadCount = 1)
        val convergedAt15 = baseRow.copy(latestActivitySeq = "15", readStateLatestActivitySeq = "15", unreadCount = 0)
        val auditFixture =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(baseRow)),
                rowAnswers = listOf(
                    DataResult.Content(snapshot(listOf(auditServedUnread))),
                    DataResult.Content(snapshot(listOf(convergedAt15))),
                ),
                readingOnSight = { setOf("channel-1") },
                rowPosition = true,
            )
        repeat(ActivityPositionAuditEvery) { idx ->
            auditFixture.store.dispatch(liveSelected("m-${11 + idx}", channelId = "channel-1", seq = 11L + idx))
        }
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(1, auditFixture.inbox.rowReads.size)
        assertTrue(auditFixture.sent.isEmpty(), "an answer that may predate the page's read is no verdict")

        advanceTimeBy(ActivityAuditReadAckFollowupDelayMillis + ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(2, auditFixture.inbox.rowReads.size)
        val auditRecheck = auditFixture.sent.single().check
        assertEquals(InboxRefreshTrigger.PositionAudit, auditRecheck.trigger)
        assertEquals("match", auditRecheck.result)
        assertEquals("0/0", auditRecheck.fields()["unread"])
        assertEquals("read_ack", auditRecheck.fields()["followup"])
        advanceTimeBy(ActivitySelectedReadFollowupDelayMillis + ActivityRowRereadDelayMillis + 1L)
        runCurrent()
        assertEquals(1, auditFixture.sent.size, "no selected follow-up after it")

        // 2. Deduplication per scope: two selected=1 unread=0/1 conflicts before 30s issue only one follow-up read.
        val served11 =
            baseRow.copy(
                latestActivitySeq = "11",
                readStateLatestActivitySeq = "11",
                lastMessageId = MessageId("m-11"),
                latestActivityMessageId = MessageId("m-11"),
                unreadCount = 1,
            )
        val served12 =
            baseRow.copy(
                latestActivitySeq = "12",
                readStateLatestActivitySeq = "12",
                lastMessageId = MessageId("m-12"),
                latestActivityMessageId = MessageId("m-12"),
                unreadCount = 1,
            )
        val converged12 = served12.copy(unreadCount = 0)
        val dedupe =
            loadedStoreWithRows(
                listAnswers = listOf(
                    listOf(otherRow, baseRow),
                    listOf(served11, otherRow),
                    listOf(served12, otherRow),
                ),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(converged12)))),
                readingOnSight = { setOf("channel-1") },
            )
        dedupe.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        dedupe.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(1, dedupe.sent.size)
        advanceTimeBy(5_000L)
        // Clear local unread back to 0 via read state, then land another live message + conflict while first follow-up waits.
        dedupe.store.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(PerReceiverReadStateScope(ChannelId("channel-1"), maxReadSeq = 11L, readStateVersion = 2L)),
                )
            )
        )
        runCurrent()
        dedupe.store.dispatch(liveSelected("m-12", channelId = "channel-1", seq = 12L))
        dedupe.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(2, dedupe.sent.size)

        advanceTimeBy(ActivitySelectedReadFollowupDelayMillis + 10_000L)
        runCurrent()
        assertEquals(1, dedupe.inbox.rowReads.size, "pending follow-up for same scope is deduplicated")
        assertEquals(3, dedupe.sent.size)
        assertEquals("match", dedupe.sent.last().check.result)

        // 3. sync_inbox_rows conflict (scope=sync_row) also triggers a 30s follow-up.
        val syncFixture =
            loadedStoreWithRows(
                listAnswers = listOf(listOf(baseRow)),
                rowAnswers = listOf(DataResult.Content(snapshot(listOf(baseRow.copy(latestActivitySeq = "11", unreadCount = 0))))),
                readingOnSight = { setOf("channel-1") },
                rowPosition = true,
            )
        syncFixture.store.dispatch(liveSelected("m-11", channelId = "channel-1", seq = 11L))
        runCurrent()
        val syncChanges =
            parseSyncChangesPage(
                syncChangesBody("c1.1.1", changes = listOf(syncInboxRowUpsert(1, "channel-1", syncInboxChannelRow("channel-1", "11", unread = 1))))
            )!!.changes.filterIsInstance<RaftSyncInboxRowChange>()
        syncFixture.store.applySyncInboxRows("server-1", syncChanges)
        runCurrent()
        assertEquals(1, syncFixture.sent.size)
        assertEquals(ActivityInPlaceScopeSyncRow, syncFixture.sent.single().check.scope)
        assertEquals("0/1", syncFixture.sent.single().check.fields()["unread"])

        advanceTimeBy(ActivitySelectedReadFollowupDelayMillis)
        runCurrent()
        assertEquals(1, syncFixture.inbox.rowReads.size)
        val syncFollowup = syncFixture.sent.last().check
        assertEquals("match", syncFollowup.result)
        assertEquals("0/0", syncFollowup.fields()["unread"])
        assertEquals(ActivityInPlaceScopeSyncRow, syncFollowup.fields()["initial_scope"])
        assertEquals("1", syncFollowup.fields()["selected_followup"])
    }

    /**
     * #raft-architecture:#67 (Tenny ba1ec0e9, 8797581b; Scout's edge case as web): a re-check compares the row shown
     * then with the answer. Different is a conflict unless a read this device sent covers the row and the answer's
     * read seq is below it (read model behind: not judged). No follow-up chains another.
     */
    @Test
    fun aRecheckIsUndeterminedOnlyWhenTheAnswerIsBehindAReadThisDeviceSent() {
        val auditFollowupConflict =
            ActivityInPlaceCheck(
                entityId = "channel:channel-1",
                trigger = InboxRefreshTrigger.PositionAudit,
                rowExisted = true,
                result = "unread",
                outcome = ActivityInPlaceCheckOutcome.Conflict,
                sampleRate = 1,
                outcomeDetail = "trigger=position_audit;existed=1;result=unread;unread=0/1;mention=0/0;position=11/11;followup=1;reread=position;age_ms=0;read_state=0",
                timestampMillis = 1_000L,
                scope = ActivityInPlaceScopeRow,
                selected = true,
            )
        assertNull(auditFollowupConflict.conflictRecheckServedUnreadOrNull(), "a follow-up never chains a re-check")
        val unselectedNonZero =
            auditFollowupConflict.copy(
                selected = false,
                outcomeDetail = "trigger=message_new;existed=1;result=unread;unread=1/2;mention=0/0",
            )
        assertEquals(2, unselectedNonZero.conflictRecheckServedUnreadOrNull(), "any unread conflict is re-checked")

        fun recheck(localUnread: Int, servedUnread: Int, servedReadSeq: String?, sentReadSeq: Long?) =
            buildSelectedReadFollowupCheck(
                entityId = "channel:channel-1",
                trigger = InboxRefreshTrigger.ThreadReply,
                reread = ActivityInPlaceRereadPosition,
                initialScope = ActivityInPlaceScopeRow,
                initialPosition = "12",
                initialServedUnread = 1,
                served = channelRow.copy(latestActivitySeq = "12", unreadCount = servedUnread, readStateMaxReadSeq = servedReadSeq),
                localUnreadNow = localUnread,
                backend = "risingwave",
                readStateArrived = false,
                ageMillis = 30_000L,
                nowMillis = 40_000L,
                localMentionNow = false,
                localPositionNow = "12",
                sentReadSeq = sentReadSeq,
            )

        // This device sent a read through 12 (the row); the answer's read is at 11: behind, undetermined.
        val behind = recheck(localUnread = 0, servedUnread = 1, servedReadSeq = "11", sentReadSeq = 12L)
        assertEquals(ActivityInPlaceCheckOutcome.Noop to "not_judged", behind.outcome to behind.result)
        assertEquals(ActivityAuditNotJudgedCause.ReadModelBehind, behind.notJudgedCause)
        assertEquals(listOf("12", "11"), listOf(behind.fields()["sent_read_seq"], behind.fields()["served_read_seq"]))
        assertTrue(behind.isFollowupCheck())

        // Caught up (the answer has the read) and still different: a conflict.
        val stuck = recheck(localUnread = 0, servedUnread = 1, servedReadSeq = "12", sentReadSeq = 12L)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict to "unread", stuck.outcome to stuck.result)
        assertEquals(ActivityInPlaceDriftField.Unread, stuck.field)

        // Caught up and equal: a match, the actual local count reported.
        val converged = recheck(localUnread = 2, servedUnread = 2, servedReadSeq = "12", sentReadSeq = 12L)
        assertEquals(ActivityInPlaceCheckOutcome.Noop to "match", converged.outcome to converged.result)
        assertEquals("2/2", converged.fields()["unread"])

        // The row shows read but this device sent no read (or one below the row): not behind, a conflict.
        val noReadSent = recheck(localUnread = 0, servedUnread = 1, servedReadSeq = "11", sentReadSeq = null)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict to "unread", noReadSent.outcome to noReadSent.result)
        val readBelowRow = recheck(localUnread = 0, servedUnread = 1, servedReadSeq = "10", sentReadSeq = 11L)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, readBelowRow.outcome)
    }

    /** #raft-architecture:#67 (Tenny 8797581b): the read-ack audit re-check takes the same rule. */
    @Test
    fun aReadAckAuditRecheckBehindTheSentReadIsNotJudged() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 1_000L })
        val shown = channelRow.copy(latestActivitySeq = "12", unreadCount = 0)
        val served = shown.copy(unreadCount = 1, readStateMaxReadSeq = "11")
        val recheck = ActivityRowAudit(moved = false, followup = ActivityAuditFollowupOrigin.ReadAck)
        fun judge(sent: Long?) =
            check.checkRow(shown, served, InboxRefreshTrigger.PositionAudit, null, recheck, served, "", sentReadSeq = sent, servedReadSeq = "11").first!!

        val behind = judge(sent = 12L)
        assertEquals("not_judged" to ActivityAuditNotJudgedCause.ReadModelBehind, behind.result to behind.notJudgedCause)
        assertEquals(listOf("12", "11"), listOf(behind.fields()["sent_read_seq"], behind.fields()["served_read_seq"]))
        val noReadSent = judge(sent = null)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict to "unread", noReadSent.outcome to noReadSent.result)
    }

    // --- #raft-architecture:#67 Stage 2 Rules 2 & 3: served_ahead follow-up + field split ---

    @Test
    fun servedAheadSeparatesFromConflictsAndSettlesOnNextCoveringPull() {
        var now = 1_000L
        var seqId = 0
        val drift = ActivityInPlaceDriftCheck(nowMillis = { now }, nextCheckId = { "chk-${++seqId}" })
        val local = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val aheadServed = channelRow.copy(latestActivitySeq = "12", unreadCount = 2)

        // 1. First served_ahead with unread drift -> noop, result=served_ahead, field=unread, check_id=chk-1.
        drift.notePatched(local, InboxRefreshTrigger.MessageNew)
        val initial = drift.check(local = listOf(local, otherRow), served = listOf(aheadServed, otherRow)).single()
        assertEquals("served_ahead", initial.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, initial.outcome)
        assertEquals(ActivityInPlaceDriftField.Unread, initial.field)
        assertEquals("chk-1", initial.checkId)
        assertEquals(1, initial.sampleRate)
        assertNull(initial.converged)

        val initialAttrs = initial.stateTransitionTraceAttrs()
        assertEquals("unread", initialAttrs.getValue("inbox.inplace.field").jsonPrimitive.content)
        assertEquals("chk-1", initialAttrs.getValue("inbox.inplace.check_id").jsonPrimitive.content)
        assertNull(initialAttrs["inbox.inplace.converged"])

        // 2. Next covering pull matches -> served_ahead_followup, converged=true, noop, same check_id & sample_rate.
        now += 5_000L
        val converged =
            drift.check(local = listOf(aheadServed, otherRow), served = listOf(aheadServed, otherRow)).single()
        assertEquals("served_ahead_followup", converged.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, converged.outcome)
        assertEquals("chk-1", converged.checkId)
        assertEquals(true, converged.converged)
        assertEquals(ActivityInPlaceDriftField.Unread, converged.field)
        assertEquals(initial.sampleRate, converged.sampleRate)

        val convergedAttrs = converged.stateTransitionTraceAttrs()
        assertEquals("true", convergedAttrs.getValue("inbox.inplace.converged").jsonPrimitive.content)
        assertEquals("chk-1", convergedAttrs.getValue("inbox.inplace.check_id").jsonPrimitive.content)
        assertEquals("unread", convergedAttrs.getValue("inbox.inplace.field").jsonPrimitive.content)

        // 3. Another served_ahead (unread + order -> both) where next pull still disagrees -> conflict + converged=false.
        now += 1_000L
        drift.notePatched(local, InboxRefreshTrigger.MessageNew)
        val initialBoth =
            drift.check(local = listOf(otherRow, local), served = listOf(aheadServed, otherRow)).single()
        assertEquals("served_ahead", initialBoth.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, initialBoth.outcome)
        assertEquals(ActivityInPlaceDriftField.Both, initialBoth.field)
        assertEquals("chk-2", initialBoth.checkId)

        now += 5_000L
        val notConverged =
            drift.check(
                local = listOf(otherRow, aheadServed.copy(unreadCount = 1)),
                served = listOf(aheadServed, otherRow),
            ).single()
        assertEquals("served_ahead_followup", notConverged.result)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, notConverged.outcome)
        assertEquals("chk-2", notConverged.checkId)
        assertEquals(false, notConverged.converged)
        assertEquals(ActivityInPlaceDriftField.Both, notConverged.field)
        assertEquals(initialBoth.sampleRate, notConverged.sampleRate)
        assertEquals("false", notConverged.stateTransitionTraceAttrs().getValue("inbox.inplace.converged").jsonPrimitive.content)

        // 4. sync_row path: served_ahead followed by settleServedAheadFollowupForRow (converged=true) and delete.
        now += 1_000L
        drift.notePatched(local, InboxRefreshTrigger.MessageNew)
        val syncInitial = drift.checkSyncRow("channel-1", local, aheadServed)!!
        assertEquals("served_ahead", syncInitial.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, syncInitial.outcome)
        assertEquals(ActivityInPlaceDriftField.Unread, syncInitial.field)
        assertEquals("chk-3", syncInitial.checkId)

        now += 2_000L
        val syncFollowup = drift.settleServedAheadFollowupForRow("channel-1", aheadServed, aheadServed)!!
        assertEquals("served_ahead_followup", syncFollowup.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, syncFollowup.outcome)
        assertEquals("chk-3", syncFollowup.checkId)
        assertEquals(true, syncFollowup.converged)
        assertEquals(syncInitial.sampleRate, syncFollowup.sampleRate)

        // 5. row path (position_audit): served_ahead (unread + position -> both) followed by delete settlement.
        now += 1_000L
        val (rowInitial, rowFollowupFlag) =
            drift.checkRow(
                local = local,
                served = aheadServed,
                trigger = InboxRefreshTrigger.PositionAudit,
                backend = "risingwave",
                audit = ActivityRowAudit(moved = false, followup = null),
                merged = aheadServed,
                mergeNote = "",
            )
        assertNull(rowFollowupFlag)
        assertEquals("served_ahead", rowInitial!!.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, rowInitial.outcome)
        assertEquals(ActivityInPlaceDriftField.Both, rowInitial.field)
        assertEquals("chk-4", rowInitial.checkId)

        now += 2_000L
        val deleteFollowup = drift.settleServedAheadFollowupDeleted("channel-1")!!
        assertEquals("served_ahead_followup", deleteFollowup.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, deleteFollowup.outcome)
        assertEquals("chk-4", deleteFollowup.checkId)
        assertEquals(true, deleteFollowup.converged)
        assertEquals(rowInitial.sampleRate, deleteFollowup.sampleRate)
    }

    /**
     * slock #18963 on the list `served_ahead` follow-up: a neighbour the covering answer has newer
     * than the list here does not make the converged row an order conflict; the follow-up says the
     * positions it compared and the neighbours left out (`;position=12/12;ahead=0;behind=1`).
     */
    @Test
    fun aServedAheadListFollowupLeavesOutNeighboursTheAnswerHasNewer() {
        val drift = ActivityInPlaceDriftCheck(nowMillis = { 1_000L }, nextCheckId = { "chk" })
        val local = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val served12 = channelRow.copy(latestActivitySeq = "12", unreadCount = 2)

        drift.notePatched(local, InboxRefreshTrigger.MessageNew)
        assertEquals("served_ahead", drift.check(local = listOf(local, otherRow), served = listOf(served12, otherRow)).single().result)
        val followup =
            drift.check(local = listOf(served12, otherRow), served = listOf(otherRow.copy(latestActivitySeq = "6"), served12)).single()
        assertEquals("served_ahead_followup" to true, followup.result to followup.converged, followup.outcomeDetail)
        assertEquals(
            listOf("0/0", "12/12", "0", "1"),
            listOf("order", "position", "ahead", "behind").map { followup.fields()[it] },
        )
    }

    /**
     * #raft-architecture:#67 (follow-up rule 2, web and mobile): a `served_ahead` follow-up whose row
     * moved past the covering answer here (a live message that answer does not have) cannot tell
     * whether the row converged. It waits for an answer that has the row's message instead of
     * recording a position conflict, on the list and the row path alike; one that never gets it
     * expires `cause=local_ahead`, not `followup_missing`. Both say `followup_rule=2`.
     */
    @Test
    fun aServedAheadFollowupWaitsWhileTheRowIsAheadOfTheAnswer() {
        var now = 1_000L
        val drift = ActivityInPlaceDriftCheck(nowMillis = { now }, nextCheckId = { "chk" })
        val local = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)
        val served12 = channelRow.copy(latestActivitySeq = "12", unreadCount = 2)
        val local13 = channelRow.copy(latestActivitySeq = "13", unreadCount = 3)

        drift.notePatched(local, InboxRefreshTrigger.MessageNew)
        assertEquals("served_ahead", drift.check(local = listOf(local, otherRow), served = listOf(served12, otherRow)).single().result)
        assertEquals(emptyList<ActivityInPlaceCheck>(), drift.check(local = listOf(local13, otherRow), served = listOf(served12, otherRow)))
        val followup = drift.check(local = listOf(local13, otherRow), served = listOf(local13, otherRow)).single()
        assertEquals("served_ahead_followup" to true, followup.result to followup.converged, followup.outcomeDetail)
        assertEquals("2", followup.fields()["followup_rule"])

        drift.notePatched(local, InboxRefreshTrigger.MessageNew)
        assertEquals("served_ahead", drift.checkSyncRow("channel-1", local, served12)!!.result)
        assertNull(drift.settleServedAheadFollowupForRow("channel-1", local13, served12), "the row is past this answer")
        now += ActivityServedAheadFollowupTtlMillis + 1L
        val expired = drift.expireServedAheadFollowups(forceAll = false).single()
        assertEquals("served_ahead_expired", expired.result)
        assertEquals(ActivityAuditNotJudgedCause.LocalAhead, expired.notJudgedCause)
        assertEquals("local_ahead" to "2", expired.fields()["cause"] to expired.fields()["followup_rule"])
    }

    @Test
    fun servedAheadExpiresAfterFiveMinutesOrSurfaceHideWithFollowupMissing() = runTest {
        val aheadServed = channelRow.copy(latestActivitySeq = "12", unreadCount = 3)

        // Case A: expires after 5 minutes (ActivityServedAheadFollowupTtlMillis) with no subsequent pull.
        val fTimeout = loadedStore(listOf(listOf(otherRow, channelRow), listOf(aheadServed, otherRow)))
        fTimeout.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        untilReconcile()
        val first = fTimeout.sent.single().check
        assertEquals("served_ahead", first.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, first.outcome)
        assertEquals(ActivityInPlaceDriftField.Unread, first.field)

        advanceTimeBy(ActivityServedAheadFollowupTtlMillis + 5L)
        runCurrent()
        assertEquals(2, fTimeout.sent.size)
        val expiredTimeout = fTimeout.sent.last().check
        assertEquals("served_ahead_expired", expiredTimeout.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, expiredTimeout.outcome)
        assertEquals(ActivityAuditNotJudgedCause.FollowupMissing, expiredTimeout.notJudgedCause)
        assertEquals(first.checkId, expiredTimeout.checkId)
        assertEquals(first.field, expiredTimeout.field)
        assertEquals(first.sampleRate, expiredTimeout.sampleRate)
        assertEquals(
            "followup_missing",
            expiredTimeout.stateTransitionTraceAttrs().getValue("inbox.inplace.not_judged_cause").jsonPrimitive.content
        )

        // Case B: expires immediately when Activity hides.
        val fHidden = loadedStore(listOf(listOf(otherRow, channelRow), listOf(aheadServed, otherRow)))
        fHidden.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        untilReconcile()
        val firstHidden = fHidden.sent.single().check
        assertEquals("served_ahead", firstHidden.result)

        fHidden.store.dispatch(SharedActivityIntent.SurfaceHidden)
        runCurrent()
        assertEquals(2, fHidden.sent.size)
        val expiredHidden = fHidden.sent.last().check
        assertEquals("served_ahead_expired", expiredHidden.result)
        assertEquals(ActivityAuditNotJudgedCause.FollowupMissing, expiredHidden.notJudgedCause)
        assertEquals(firstHidden.checkId, expiredHidden.checkId)
        assertEquals(firstHidden.sampleRate, expiredHidden.sampleRate)
    }

    @Test
    fun ordinaryConflictsCarryFieldAttributeForPositionUnreadAndBoth() {
        var now = 0L
        val drift = ActivityInPlaceDriftCheck(nowMillis = { now })
        val row = channelRow.copy(latestActivitySeq = "11", unreadCount = 1)

        // Unread-only conflict.
        drift.notePatched(row, InboxRefreshTrigger.MessageNew)
        val unread = drift.check(local = listOf(row, otherRow), served = listOf(row.copy(unreadCount = 3), otherRow)).single()
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, unread.outcome)
        assertEquals(ActivityInPlaceDriftField.Unread, unread.field)
        assertEquals("unread", unread.stateTransitionTraceAttrs().getValue("inbox.inplace.field").jsonPrimitive.content)

        // Order-only conflict -> position.
        drift.notePatched(row, InboxRefreshTrigger.MessageNew)
        val order = drift.check(local = listOf(otherRow, row), served = listOf(row, otherRow)).single()
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, order.outcome)
        assertEquals(ActivityInPlaceDriftField.Position, order.field)
        assertEquals("position", order.stateTransitionTraceAttrs().getValue("inbox.inplace.field").jsonPrimitive.content)

        // Both unread and order -> both.
        drift.notePatched(row, InboxRefreshTrigger.MessageNew)
        val both = drift.check(local = listOf(otherRow, row), served = listOf(row.copy(unreadCount = 4), otherRow)).single()
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, both.outcome)
        assertEquals(ActivityInPlaceDriftField.Both, both.field)
        assertEquals("both", both.stateTransitionTraceAttrs().getValue("inbox.inplace.field").jsonPrimitive.content)
    }

    @Test
    fun aLiveMessageAnotherDevicesReadAlreadyCoversAddsNoUnreadOrMention() = runTest {
        // #raft-architecture:#67 (slock live_at_or_below_read_seq_read_first / _equal): the read through 11
        // lands (read_state:updated) before message:new of 11.
        val f = loadedStore(listOf(listOf(otherRow, channelRow)))
        readStates.writeReadStateCheckpoint(
            ServerId("server-1"),
            MemberId("user-1"),
            ChannelId("channel-1"),
            PerReceiverReadStateCheckpoint(version = 5L, maxReadSeq = 11L)
        )

        f.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L, mentionsMe = true))
        val read = f.store.state.value.items.single { it.key == channelRow.key }
        assertEquals("11", read.latestActivitySeq, "the row still moves")
        assertEquals(0, read.unreadCount)
        assertFalse(read.hasMention)

        // A message past the read counts as usual.
        f.store.dispatch(live("m-12", channelId = "channel-1", seq = 12L))
        assertEquals(1, f.store.state.value.items.single { it.key == channelRow.key }.unreadCount)
    }

    @Test
    fun aPatchOfAMessageAlreadyReadCarriesReadBefore() {
        val drift = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        val row = channelRow.copy(latestActivitySeq = "11")

        drift.notePatched(row, InboxRefreshTrigger.MessageNew, readBefore = true)
        val readBefore = drift.check(local = listOf(row, otherRow), served = listOf(row.copy(unreadCount = 1), otherRow)).single()
        assertEquals("1", readBefore.fields()["read_before"])

        drift.notePatched(row, InboxRefreshTrigger.MessageNew)
        val unread = drift.check(local = listOf(row, otherRow), served = listOf(row.copy(unreadCount = 1), otherRow)).single()
        assertNull(unread.fields()["read_before"], "absent when the message was not read at the patch")
    }

    @Test
    fun servedJointNoAnchorScopesMatchesOnlyJointRowsBehindAcceptedRead() {
        val served = channelRow.copy(readStateVersion = 2L, readStateMaxReadSeq = "8", readStateLatestActivitySeq = "11")
        val jointServed = served.copy(channelKind = ConversationKind.Joint, channelType = "joint")
        val jointThreadServed =
            threadRow.copy(
                parentChannelKind = ConversationKind.Joint,
                parentChannelType = "joint",
                readStateVersion = 2L,
                readStateMaxReadSeq = "8",
                readStateLatestActivitySeq = "20",
            )
        val mentionActionRow =
            jointServed.copy(
                key = "mention:channel-1",
                kind = InboxItemKind.MentionAction,
            )
        val newerRead = ActivityLedgerReadState(maxReadSeq = 9L, readStateVersion = 3L)

        // Joint channel & joint thread rows with newer real read -> tagged joint_no_anchor (never read-behind).
        assertEquals(setOf("channel-1"), servedJointNoAnchorScopes(listOf(jointServed)) { newerRead })
        assertTrue(servedReadBehindScopes(listOf(jointServed)) { newerRead }.isEmpty())
        assertEquals(setOf("thread-1"), servedJointNoAnchorScopes(listOf(jointThreadServed)) { newerRead })
        assertTrue(servedReadBehindScopes(listOf(jointThreadServed)) { newerRead }.isEmpty())

        // Non-joint conversation and non-conversation rows -> never joint_no_anchor.
        assertTrue(servedJointNoAnchorScopes(listOf(served)) { newerRead }.isEmpty())
        assertTrue(servedJointNoAnchorScopes(listOf(mentionActionRow)) { newerRead }.isEmpty())

        // Zero/rewound-to-0 cursor (maxReadSeq == 0), older/equal version, null ledger, or missing frontier -> not tagged.
        assertTrue(servedJointNoAnchorScopes(listOf(jointServed)) { ActivityLedgerReadState(maxReadSeq = 0L, readStateVersion = 3L) }.isEmpty())
        assertTrue(servedJointNoAnchorScopes(listOf(jointServed)) { ActivityLedgerReadState(maxReadSeq = 9L, readStateVersion = 2L) }.isEmpty())
        assertTrue(servedJointNoAnchorScopes(listOf(jointServed)) { null }.isEmpty())
        assertTrue(servedJointNoAnchorScopes(listOf(jointServed.copy(readStateVersion = null))) { newerRead }.isEmpty())
        assertTrue(servedJointNoAnchorScopes(listOf(jointServed.copy(readStateLatestActivitySeq = null))) { newerRead }.isEmpty())
    }

    @Test
    fun jointNoAnchorTagsListRowSyncRowServedAheadExpiryAndSettlingFollowup() {
        var now = 0L
        val drift = ActivityInPlaceDriftCheck(nowMillis = { now }, nextCheckId = { "chk-joint" })
        val joint = channelRow.copy(channelKind = ConversationKind.Joint, channelType = "joint", latestActivitySeq = "11", unreadCount = 0)
        val jointServedUnread = joint.copy(unreadCount = 1)
        val jointAhead = joint.copy(latestActivitySeq = "12", unreadCount = 1)

        // 1. List check tagged vs untagged.
        drift.notePatched(joint, InboxRefreshTrigger.MessageNew)
        val listTagged =
            drift.check(
                local = listOf(joint, otherRow),
                served = listOf(jointServedUnread, otherRow),
                jointNoAnchor = setOf("channel-1"),
            ).single()
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listTagged.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listTagged.fields()["read_anchor"])
        assertEquals(
            ActivityInPlaceReadAnchorJointNoAnchor,
            listTagged.stateTransitionTraceAttrs().getValue("inbox.inplace.read_anchor").jsonPrimitive.content,
        )

        drift.notePatched(joint, InboxRefreshTrigger.MessageNew)
        val listUntagged =
            drift.check(
                local = listOf(joint, otherRow),
                served = listOf(jointServedUnread, otherRow),
            ).single()
        assertNull(listUntagged.readAnchor)
        assertNull(listUntagged.fields()["read_anchor"])
        assertNull(listUntagged.stateTransitionTraceAttrs()["inbox.inplace.read_anchor"])

        // 2. List served_ahead + expiry preserve read_anchor from the served_ahead answer.
        drift.notePatched(joint, InboxRefreshTrigger.MessageNew)
        val listServedAhead =
            drift.check(
                local = listOf(joint, otherRow),
                served = listOf(jointAhead, otherRow),
                jointNoAnchor = setOf("channel-1"),
            ).single()
        assertEquals("served_ahead", listServedAhead.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listServedAhead.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listServedAhead.fields()["read_anchor"])
        now += ActivityServedAheadFollowupTtlMillis + 1L
        val listExpired = drift.expireServedAheadFollowups().single()
        assertEquals("served_ahead_expired", listExpired.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listExpired.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listExpired.fields()["read_anchor"])

        // 3. Follow-up is tagged by the settling answer, not the original served_ahead answer (including servedRow == null after Done holds).
        drift.notePatched(joint, InboxRefreshTrigger.MessageNew)
        val saTagged =
            drift.check(
                local = listOf(joint, otherRow),
                served = listOf(jointAhead, otherRow),
                jointNoAnchor = setOf("channel-1"),
            ).single()
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, saTagged.readAnchor)
        val settledUntagged =
            drift.check(
                local = listOf(jointAhead, otherRow),
                served = listOf(jointAhead, otherRow),
                jointNoAnchor = emptySet(),
            ).single()
        assertEquals("served_ahead_followup", settledUntagged.result)
        assertNull(settledUntagged.readAnchor)
        assertNull(settledUntagged.fields()["read_anchor"])

        drift.notePatched(joint, InboxRefreshTrigger.MessageNew)
        val saUntagged =
            drift.check(
                local = listOf(joint, otherRow),
                served = listOf(jointAhead, otherRow),
                jointNoAnchor = emptySet(),
            ).single()
        assertNull(saUntagged.readAnchor)
        val settledTagged =
            drift.check(
                local = listOf(jointAhead, otherRow),
                served = listOf(jointAhead, otherRow),
                jointNoAnchor = setOf("channel-1"),
            ).single()
        assertEquals("served_ahead_followup", settledTagged.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, settledTagged.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, settledTagged.fields()["read_anchor"])

        // servedRow == null after Done hold removes the row from `served` while unheld `answered` was in jointNoAnchor.
        drift.notePatched(joint, InboxRefreshTrigger.MessageNew)
        val saBeforeDone =
            drift.check(
                local = listOf(joint, otherRow),
                served = listOf(jointAhead, otherRow),
                jointNoAnchor = emptySet(),
            ).single()
        assertEquals("served_ahead", saBeforeDone.result)
        val settledAbsentTagged =
            drift.check(
                local = listOf(otherRow),
                served = listOf(otherRow),
                jointNoAnchor = setOf("channel-1"),
            ).single()
        assertEquals("served_ahead_followup", settledAbsentTagged.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, settledAbsentTagged.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, settledAbsentTagged.fields()["read_anchor"])

        // 4. Row check & sync_row check + settleServedAheadFollowupForRow + selectedReadFollowup.
        val (rowCheck, _) =
            drift.checkRow(
                local = joint,
                served = jointServedUnread,
                trigger = InboxRefreshTrigger.MessageNew,
                backend = "risingwave",
                audit = null,
                merged = null,
                mergeNote = "",
                jointNoAnchor = true,
            )
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, rowCheck?.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, rowCheck?.fields()?.get("read_anchor"))
        assertNull(drift.notJudged(joint, ActivityAuditNotJudgedCause.Moved).readAnchor)

        drift.notePatched(joint, InboxRefreshTrigger.MessageNew)
        val syncSa = drift.checkSyncRow("channel-1", joint, jointAhead, readBehind = false, jointNoAnchor = true)
        assertEquals("served_ahead", syncSa?.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, syncSa?.readAnchor)
        val syncSettled =
            drift.settleServedAheadFollowupForRow(
                scopeId = "channel-1",
                localRow = jointAhead,
                servedRow = jointAhead,
                jointNoAnchor = true,
            )
        assertEquals("served_ahead_followup", syncSettled?.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, syncSettled?.readAnchor)

        val selectedFollowup =
            buildSelectedReadFollowupCheck(
                entityId = joint.key,
                trigger = InboxRefreshTrigger.MessageNew,
                reread = null,
                initialScope = ActivityInPlaceScopeList,
                initialPosition = "11",
                initialServedUnread = 1,
                served = jointServedUnread,
                localUnreadNow = 0,
                selectedNow = true,
                backend = "risingwave",
                readStateArrived = false,
                ageMillis = 30_000L,
                nowMillis = now,
                jointNoAnchor = true,
            )
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, selectedFollowup.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, selectedFollowup.fields()["read_anchor"])
    }

    @Test
    fun jointRowListChecksEndToEndCarryJointNoAnchorIncludingServedAheadAndExpiry() = runTest {
        val jointInitial =
            channelRow.copy(
                channelKind = ConversationKind.Joint,
                channelType = "joint",
                latestActivitySeq = "10",
                lastMessageAt = "2026-07-13T02:00:00Z",
                unreadCount = 0,
            )
        val jointServedBehind =
            jointInitial.copy(
                latestActivitySeq = "11",
                lastMessageAt = "2026-07-13T03:00:00Z",
                unreadCount = 2,
                readStateVersion = 2L,
                readStateMaxReadSeq = "8",
                readStateLatestActivitySeq = "11",
            )
        val jointServedAhead =
            jointServedBehind.copy(
                latestActivitySeq = "12",
                readStateLatestActivitySeq = "12",
            )
        // Accepted read at v3 > served v2, with no per-device message anchor on mobile.
        acceptChannelRead(version = 3L)

        // Ordinary list conflict check carries inbox.inplace.read_anchor=joint_no_anchor.
        val fList = loadedStore(listOf(listOf(otherRow, jointInitial), listOf(jointServedBehind, otherRow)))
        fList.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        untilReconcile()
        val listCheck = fList.sent.single().check
        assertEquals(ActivityInPlaceScopeList, listCheck.scope)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listCheck.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, listCheck.fields()["read_anchor"])
        assertEquals(
            ActivityInPlaceReadAnchorJointNoAnchor,
            listCheck.stateTransitionTraceAttrs().getValue("inbox.inplace.read_anchor").jsonPrimitive.content,
        )

        // served_ahead and its expiry on SurfaceHidden both carry inbox.inplace.read_anchor=joint_no_anchor.
        val fServedAhead = loadedStore(listOf(listOf(otherRow, jointInitial), listOf(jointServedAhead, otherRow)))
        fServedAhead.store.dispatch(live("m-11", channelId = "channel-1", seq = 11L))
        untilReconcile()
        val saCheck = fServedAhead.sent.single().check
        assertEquals("served_ahead", saCheck.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, saCheck.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, saCheck.fields()["read_anchor"])

        fServedAhead.store.dispatch(SharedActivityIntent.SurfaceHidden)
        runCurrent()
        assertEquals(2, fServedAhead.sent.size)
        val expiredCheck = fServedAhead.sent.last().check
        assertEquals("served_ahead_expired", expiredCheck.result)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, expiredCheck.readAnchor)
        assertEquals(ActivityInPlaceReadAnchorJointNoAnchor, expiredCheck.fields()["read_anchor"])
        assertEquals(
            ActivityInPlaceReadAnchorJointNoAnchor,
            expiredCheck.stateTransitionTraceAttrs().getValue("inbox.inplace.read_anchor").jsonPrimitive.content,
        )
    }
}
