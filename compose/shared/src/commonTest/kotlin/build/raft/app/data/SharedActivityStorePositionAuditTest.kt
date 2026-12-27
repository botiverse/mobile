package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadUpdated
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `inbox_row_position_v1` (#triage:#244, B3): web's sampled `position_audit` row check
 * (slock packages/web/src/store/inboxRowPosition.ts `auditLiveApplied` / `flushRowRereads` /
 * `applyRowAnswer`, inboxInPlaceUnread.ts `checkRowAnswerDrift` / `recordAuditNotJudged` /
 * `emitExpired`, inboxListRowLowered.ts) replaces the once-a-minute in-place reconcile. Flag off:
 * the minute reconcile, as before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStorePositionAuditTest {
    private data class Read(val reason: InboxFetchReason?, val trigger: InboxRefreshTriggerCount?, val rowIds: List<String>?)

    private class RecordingInbox(private val lists: List<InboxSnapshot>) : InboxRepository by FakeInboxRepository(lists) {
        val reads = mutableListOf<Read>()
        private var listAnswered = 0
        var rowAnswer: CompletableDeferred<DataResult<InboxSnapshot>>? = null

        override suspend fun loadInitial(serverId: ServerId, filter: InboxFilter, limit: Int): DataResult<InboxSnapshot> {
            val context = currentCoroutineContext()[InboxFetchReasonContext]
            reads += Read(context?.reason, context?.trigger, rowIds = null)
            return DataResult.Content(lists.getOrElse(listAnswered++) { lists.last() })
        }

        override suspend fun loadRows(serverId: ServerId, rowIds: List<String>): DataResult<InboxSnapshot> {
            val context = currentCoroutineContext()[InboxFetchReasonContext]
            reads += Read(context?.reason, context?.trigger, rowIds)
            val answer = CompletableDeferred<DataResult<InboxSnapshot>>()
            rowAnswer = answer
            return answer.await()
        }

        val rowReads: List<Read> get() = reads.filter { it.rowIds != null }
        val listReads: List<Read> get() = reads.filter { it.rowIds == null }
    }

    private class Fixture(
        val store: SharedActivityStore,
        val inbox: RecordingInbox,
        val checks: MutableList<Pair<String, ActivityInPlaceCheck>>,
        val lowered: MutableList<ActivityListRowLowered>,
        val foreground: MutableStateFlow<Boolean>,
        val reads: GatedReadReceiptRepository? = null,
        val coordinator: ReadReceiptCoordinator? = null,
    ) {
        fun row(key: String): InboxItem = store.state.value.items.first { it.key == key }
        val audits: List<ActivityInPlaceCheck> get() = checks.map { it.second }.filter { it.trigger == InboxRefreshTrigger.PositionAudit }
    }

    /** Read-to-seq waits for [release] (the page's read on its way); everything else as [FakeReadReceiptRepository]. */
    private class GatedReadReceiptRepository(
        private val base: FakeReadReceiptRepository = FakeReadReceiptRepository(),
    ) : ReadReceiptRepository by base {
        val release = CompletableDeferred<Unit>()

        override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
            release.await()
            return DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
        }
    }

    private val testOwnerFactory: (String, String) -> ReadReceiptOwner = { serverId, accountId -> ReadReceiptOwner("test-env", accountId, serverId) }

    /** [coordinated]: the page's reads go through a [ReadReceiptCoordinator] the store can see acked. */
    private fun TestScope.loadedStore(lists: List<InboxSnapshot>, rowPosition: Boolean = true, coordinated: Boolean = false): Fixture {
        val inbox = RecordingInbox(lists)
        val checks = mutableListOf<Pair<String, ActivityInPlaceCheck>>()
        val lowered = mutableListOf<ActivityListRowLowered>()
        val foreground = MutableStateFlow(true)
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = inbox,
                readReceiptOwnerFactory = testOwnerFactory.takeIf { coordinated },
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                nowMillis = { testScheduler.currentTime },
                appForeground = foreground,
                inboxInPlaceEnabled = { true },
                inboxRowPositionEnabled = { rowPosition },
                inPlaceCheckSink = { serverId, check -> checks += serverId to check },
                listRowLoweredSink = { _, row -> lowered += row }
            )
        val reads = if (coordinated) GatedReadReceiptRepository() else null
        val coordinator = reads?.let { ReadReceiptCoordinator(scope = backgroundScope, repository = it) }
        if (coordinator != null) store.updateRuntimeIntegrations(readReceiptCoordinator = coordinator)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return Fixture(store, inbox, checks, lowered, foreground, reads, coordinator)
    }

    private val channelRow =
        activityItem("channel-1").copy(latestActivitySeq = "10", readStateLatestActivitySeq = "10")

    private fun live(id: String, channelId: String, seq: Long, activeConversationId: String? = null) =
        SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message(id, channelId = channelId, seq = seq)), activeConversationId = activeConversationId)

    /**
     * [count] live messages on channel-1 after seq 10 (each applied in place: 11, 12, ...). [open]: channel-1 is the
     * conversation open on screen, so each is read on arrival.
     */
    private fun TestScope.applyLive(f: Fixture, count: Int, from: Long = 11L, open: Boolean = false) {
        repeat(count) { index ->
            f.store.dispatch(live("m-${from + index}", "channel-1", seq = from + index, activeConversationId = "channel-1".takeIf { open }))
        }
        runCurrent()
    }

    private fun ActivityInPlaceCheck.fields(): Map<String, String> =
        outcomeDetail.split(';').associate { it.substringBefore('=') to it.substringAfter('=', "") }

    private fun TestScope.untilRowRead() {
        advanceTimeBy(ActivityRowRereadDelayMillis + 1L)
        runCurrent()
    }

    /** The row as the server would serve it after the 5 live messages (11..15). */
    private val servedAt15 = channelRow.copy(unreadCount = 5, latestActivitySeq = "15", readStateLatestActivitySeq = "15")

    @Test
    fun everyAppliedLiveMessageAuditsItsRowAndCoalescesBurstsBeforeDispatch() = runTest {
        assertEquals(1, ActivityPositionAuditEvery, "1.47.0 full position audit (#raft-architecture:#67)")
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        // A burst of 5 messages arriving within the reread delay coalesces into 1 audit at seq 15 (no spurious moved).
        applyLive(f, 5)
        untilRowRead()
        assertEquals(
            listOf(Read(InboxFetchReason.PositionAudit, InboxRefreshTriggerCount(InboxRefreshTrigger.PositionAudit), listOf("channel-1"))),
            f.inbox.rowReads
        )
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt15)).copy(inboxBackend = "risingwave")))
        runCurrent()

        val (serverId, check) = f.checks.single()
        assertEquals("server-1", serverId)
        assertEquals(
            ActivityInPlaceCheck(
                entityId = "channel:channel-1",
                trigger = InboxRefreshTrigger.PositionAudit,
                rowExisted = true,
                result = "match",
                outcome = ActivityInPlaceCheckOutcome.Noop,
                sampleRate = 1,
                outcomeDetail =
                    "trigger=position_audit;existed=1;result=match;unread=5/5;mention=0/0;position=15/15" +
                        ";read_on_arrival=0;own=0;reread=position;age_ms=0;read_state=0",
                timestampMillis = check.timestampMillis,
                scope = "row",
                reread = "position",
                backend = "risingwave"
            ),
            check
        )

        // With 1-in-1 full auditing, the very next single live message after the prior audit completes audits again.
        applyLive(f, 1, from = 16L)
        untilRowRead()
        assertEquals(2, f.inbox.rowReads.size)
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt16))))
        runCurrent()
        assertEquals(2, f.audits.size)
        assertEquals("match", f.audits.last().result)
    }

    @Test
    fun theFlagOffKeepsTheMinuteReconcileAndTheFlagOnDropsIt() = runTest {
        val off = loadedStore(listOf(snapshot(listOf(channelRow))), rowPosition = false)
        applyLive(off, ActivityPositionAuditEvery)
        advanceTimeBy(ActivityInPlaceReconcileIntervalMillis + 1L)
        runCurrent()
        assertEquals(emptyList(), off.inbox.rowReads, "flag off: no audit")
        assertEquals(InboxFetchReason.InPlaceReconcile, off.inbox.listReads.last().reason, "flag off: the minute reconcile reads")
        assertEquals(emptyList(), off.checks)

        val on = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(on, ActivityPositionAuditEvery)
        advanceTimeBy(ActivityInPlaceReconcileIntervalMillis + 1L)
        runCurrent()
        assertEquals(listOf(InboxFetchReason.Initial), on.inbox.listReads.map { it.reason }, "flag on: no minute reconcile")
        assertEquals(listOf(InboxFetchReason.PositionAudit), on.inbox.rowReads.map { it.reason })
    }

    @Test
    fun anAuditThatDisagreesIsAConflict() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(f, 5)
        untilRowRead()
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt15.copy(unreadCount = 4)))))
        runCurrent()

        val check = f.audits.single()
        assertEquals(ActivityInPlaceCheckOutcome.Conflict to "unread", check.outcome to check.result)
        assertEquals(ActivityInPlaceDriftField.Unread, check.field)
        assertEquals(1, check.sampleRate)
        assertEquals(null, check.backend, "no X-Raft-Inbox-Backend: not sent")
        assertEquals(4, f.row(channelRow.key).unreadCount, "the answer is taken")
    }

    /** The row after a 6th live message (seq 16), as the server would serve it. */
    private val servedAt16 = channelRow.copy(unreadCount = 6, latestActivitySeq = "16", readStateLatestActivitySeq = "16")

    /** An audit (the 5th live message) whose row moves (seq 16) before its answer (at 15). */
    private fun TestScope.movedAudit(): Fixture {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(f, 5)
        untilRowRead()
        applyLive(f, 1, from = 16L)
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt15))))
        runCurrent()
        return f
    }

    @Test
    fun anAuditedRowThatMovesBeforeItsAnswerIsReadOnceMoreAndJudgedOnThat() = runTest {
        // #raft-architecture:#67 (web slock #18836): no check yet, a follow-up read instead.
        val f = movedAudit()
        assertEquals(emptyList(), f.audits)
        untilRowRead()
        assertEquals(1, f.inbox.rowReads.size, "the follow-up waits ActivityAuditFollowupDelayMillis")

        advanceTimeBy(ActivityAuditFollowupDelayMillis + 1L)
        untilRowRead()
        assertEquals(listOf(InboxFetchReason.PositionAudit, InboxFetchReason.PositionAudit), f.inbox.rowReads.map { it.reason })
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt16))))
        runCurrent()

        val check = f.audits.single()
        assertEquals("match", check.result)
        assertEquals(1, check.sampleRate)
        assertEquals(
            "trigger=position_audit;existed=1;result=match;unread=6/6;mention=0/0;position=16/16;followup=moved" +
                ";read_on_arrival=0;own=0;reread=position;age_ms=0;read_state=0",
            check.outcomeDetail
        )
        assertTrue(check.isFollowupCheck())
    }

    @Test
    fun aMovedAuditsFollowupThatMovesAgainIsNotJudgedMoved() = runTest {
        val f = movedAudit()
        advanceTimeBy(ActivityAuditFollowupDelayMillis + 1L)
        untilRowRead()
        applyLive(f, 1, from = 17L)
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt16))))
        runCurrent()

        val check = f.audits.single()
        assertEquals("not_judged" to ActivityAuditNotJudgedCause.Moved, check.result to check.notJudgedCause)
        assertEquals(
            "trigger=position_audit;existed=1;result=not_judged;cause=moved;unread=7/6;mention=0/0;position=17/16;followup=moved" +
                ";read_on_arrival=0;own=0;reread=position;age_ms=0;read_state=0",
            check.outcomeDetail
        )
        // One follow-up only: nothing more is read.
        advanceTimeBy(ActivityAuditFollowupDelayMillis + 1L)
        untilRowRead()
        assertEquals(2, f.inbox.rowReads.size)
        assertEquals(1, f.audits.size)
    }

    @Test
    fun aMovedAuditWhileTheRowsFollowupWaitsEndsNotJudgedAtOnce() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(f, 5)
        untilRowRead()
        // Behind: judged up to the answer, and a `behind` follow-up waits for the row.
        f.inbox.rowAnswer!!.complete(
            DataResult.Content(snapshot(listOf(servedAt15.copy(unreadCount = 4, latestActivitySeq = "14", readStateLatestActivitySeq = "14"))))
        )
        runCurrent()
        assertEquals("match_up_to_answer", f.audits.single().result)

        // The 10th live message audits again; the row moves (21) before that answer (20).
        applyLive(f, 5, from = 16L)
        untilRowRead()
        applyLive(f, 1, from = 21L)
        f.inbox.rowAnswer!!.complete(
            DataResult.Content(snapshot(listOf(channelRow.copy(unreadCount = 10, latestActivitySeq = "20", readStateLatestActivitySeq = "20"))))
        )
        runCurrent()

        val dropped = f.audits.last()
        assertEquals(2, f.audits.size, "every audit scheduled is still one check")
        assertEquals("not_judged" to ActivityAuditNotJudgedCause.Moved, dropped.result to dropped.notJudgedCause)
        assertEquals(
            "trigger=position_audit;existed=1;result=not_judged;cause=moved;unread=11/10;mention=0/0;position=21/20" +
                ";read_on_arrival=0;own=0;followup_dropped=1;reread=position;age_ms=0;read_state=0",
            dropped.outcomeDetail
        )
        assertFalse(dropped.isFollowupCheck())
    }

    @Test
    fun aRereadAskedWhileTheAuditWaitsSupersedesIt() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(f, 5)
        // At or below the row's position, never applied: ambiguous, the row is re-read.
        f.store.dispatch(live("m-5", "channel-1", seq = 5L))
        runCurrent()
        assertEquals(ActivityAuditNotJudgedCause.SupersededByReread, f.audits.single().notJudgedCause)

        untilRowRead()
        assertEquals(
            listOf(Read(InboxFetchReason.PositionReread, InboxRefreshTriggerCount(InboxRefreshTrigger.AmbiguousSeq), listOf("channel-1"))),
            f.inbox.rowReads
        )
    }

    @Test
    fun aFailedAuditReadIsNotJudgedAndReadsNoList() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(f, 5)
        untilRowRead()
        f.inbox.rowAnswer!!.complete(DataResult.Error(ScreenError(code = "network")))
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()

        assertEquals(ActivityAuditNotJudgedCause.RequestFailed, f.audits.single().notJudgedCause)
        assertEquals(1, f.inbox.listReads.size, "an audit's failure is not a re-read's")
    }

    @Test
    fun anAuditedRowTheAnswerLeavesOutIsNotJudgedAndRetriesBeforeRemovingWithoutListReread() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(f, 5)
        untilRowRead()
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(emptyList())))
        runCurrent()

        assertEquals(ActivityAuditNotJudgedCause.RowMissing, f.audits.single().notJudgedCause)
        // #raft-architecture:#66: a live-moved row omitted by a row read retries ActivityRowInsertMaxRetries
        // times (the view may lag) and is then removed without triggering a `row_missing` list re-read.
        assertEquals(listOf(channelRow.key), f.store.state.value.items.map { it.key })
        repeat(ActivityRowInsertMaxRetries) {
            untilRowRead()
            f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(emptyList())))
            runCurrent()
        }
        advanceTimeBy(ActivityRealtimeBackgroundRefreshIntervalMillis + 1L)
        runCurrent()

        assertEquals(emptyList(), f.store.state.value.items)
        assertEquals(1, f.inbox.listReads.size, "no row_missing list re-read for a live-moved row")
    }

    @Test
    fun anAuditAnswerBehindTheRowJudgesUpToItAndReadsTheRowOnceMore() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        applyLive(f, 5)
        untilRowRead()
        // The view a moment behind: the answer is at 29 with 19 unread.
        f.inbox.rowAnswer!!.complete(
            DataResult.Content(snapshot(listOf(servedAt15.copy(unreadCount = 4, latestActivitySeq = "14", readStateLatestActivitySeq = "14"))))
        )
        runCurrent()
        val first = f.audits.single()
        assertEquals("match_up_to_answer", first.result)
        assertTrue(first.outcomeDetail.contains(";position=15/14;read_on_arrival=0;own=0;answer_behind=1;merged=5/15;kept_state="), first.outcomeDetail)

        advanceTimeBy(ActivityAuditFollowupDelayMillis + 1L)
        untilRowRead()
        assertEquals(listOf(InboxFetchReason.PositionAudit, InboxFetchReason.PositionAudit), f.inbox.rowReads.map { it.reason })
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt15))))
        runCurrent()
        val followup = f.audits.last()
        assertEquals("match", followup.result)
        assertTrue(followup.outcomeDetail.contains(";position=15/15;followup=behind;"), followup.outcomeDetail)
        // #raft-architecture:#81: the row's first full judgment after the partial one.
        assertTrue(followup.outcomeDetail.endsWith(";after_up_to_answer=1"), followup.outcomeDetail)
    }

    /**
     * #raft-architecture:#81 (Tenny option A): a re-read that is not an audit, whose answer is behind
     * the row, judges the merged row too (it used to judge the raw answer: a false drift, App 1.39.1
     * row_unjudged samples B/C/F), and reads the row no more.
     */
    @Test
    fun aRereadAnswerBehindTheRowJudgesTheMergedRowAndReadsNoFollowup() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        // At or below the row's position, never applied: the row is re-read.
        f.store.dispatch(live("m-5", "channel-1", seq = 5L))
        runCurrent()
        // Applied before that answer: 1 unread at 11.
        applyLive(f, 1)
        untilRowRead()
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(channelRow))))
        runCurrent()

        val check = f.checks.map { it.second }.single()
        assertEquals(InboxRefreshTrigger.AmbiguousSeq, check.trigger)
        assertEquals("match_up_to_answer" to 1, check.result to check.sampleRate)
        assertTrue(check.outcomeDetail.contains(";unread=1/0;mention=0/0;position=11/10;answer_behind=1;merged=1/11"), check.outcomeDetail)
        assertEquals(1, f.row("channel:channel-1").unreadCount)

        advanceTimeBy(ActivityAuditFollowupDelayMillis + 1L)
        untilRowRead()
        assertEquals(1, f.inbox.rowReads.size, "no follow-up read for a re-read that is not an audit")
    }

    @Test
    fun aReplyGapRereadsTheThreadRowOnly() = runTest {
        val threadRow = threadItem("thread-1").copy(replyCount = 2, latestActivitySeq = "20", readStateLatestActivitySeq = "20")
        val f = loadedStore(listOf(snapshot(listOf(threadRow))))
        f.store.dispatch(reply("r-23", seq = 23L, replyCount = 5))
        untilRowRead()

        assertEquals(
            listOf(Read(InboxFetchReason.PositionReread, InboxRefreshTriggerCount(InboxRefreshTrigger.RowReplyGap), listOf("thread-1"))),
            f.inbox.rowReads
        )
        assertEquals(1, f.inbox.listReads.size, "not the list")
    }

    @Test
    fun aPatchedRowNoAnswerJudgedInTimeIsSentExpired() = runTest {
        fun TestScope.expiredAfter(rowPosition: Boolean): List<ActivityInPlaceCheck> {
            val f = loadedStore(listOf(snapshot(listOf(channelRow))), rowPosition)
            f.store.dispatch(live("m-11", "channel-1", seq = 11L))
            runCurrent()
            advanceTimeBy(ActivityInPlaceCheckTtlMillis + 1_000L)
            runCurrent()
            f.store.dispatch(SharedActivityIntent.Refresh)
            runCurrent()
            return f.checks.map { it.second }
        }
        // Web emitExpired (#triage:#244): sent with the flag off too; only the position rule's `reread` and cause differ.
        listOf(true, false).forEach { rowPosition ->
            val check = expiredAfter(rowPosition).single { it.result == "expired" }
            assertEquals(ActivityInPlaceCheckOutcome.Noop, check.outcome, "rowPosition=$rowPosition")
            assertEquals("list" to (if (rowPosition) "position" else null), check.scope to check.reread, "rowPosition=$rowPosition")
            assertEquals(1, check.sampleRate)
            val prefix =
                if (rowPosition) {
                    "trigger=message_new;existed=1;result=expired;reread=position;own=0;sender_type=user;message_type=chat" +
                        ";subtype=-;counts_unread=-;agent_only=-;quiet=-;counts="
                } else {
                    "trigger=message_new;existed=1;result=expired;age_ms="
                }
            assertTrue(check.outcomeDetail.startsWith(prefix), check.outcomeDetail)
            assertTrue(check.outcomeDetail.contains(";read_behind=0;"), check.outcomeDetail)
            assertEquals("visibility" to false, check.fetchReason to check.resumed, "rowPosition=$rowPosition: the Refresh that found it")
        }
    }

    @Test
    fun aListAnswerThatLowersARowSaysWhichStep() = runTest {
        // The answer serves 3 unread; the person read the row here (local read overlay): local_read lowers it.
        val served = channelRow.copy(unreadCount = 3)
        val f = loadedStore(listOf(snapshot(listOf(channelRow.copy(unreadCount = 1))), snapshot(listOf(served))))
        f.store.dispatch(SharedActivityIntent.MarkRead(f.row(channelRow.key)))
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        // slock #15197: a local_read lowering waits 5 s for this client's read ack (the read's own
        // answer came before the list answer: it settles nothing), then goes as a lowering.
        assertEquals(emptyList(), f.lowered)
        advanceTimeBy(ActivityLocalReadAckWindowMillis)
        runCurrent()

        val lowered = f.lowered.single()
        assertEquals(ActivityListRowStep.LocalRead to Triple(0, 3, 0), lowered.step to Triple(lowered.before, lowered.served, lowered.after))
        assertEquals("visibility" to "none", lowered.fetchReason to lowered.fetchTrigger)
        assertEquals(
            Json.parseToJsonElement(
                """{"key":{"domain":"inbox","event":"activity:list_row_lowered","outcome":"conflict","entityId":"list"},""" +
                    """"meta":{"outcomeDetail":"step=local_read;before=0;served=3;after=0","touched":1,"timestamp":${lowered.timestampMillis}},""" +
                    """"inbox.lowered.step":"local_read","inbox.lowered.before":"0","inbox.lowered.served":"3",""" +
                    """"inbox.lowered.after":"0","inbox.lowered.fetch_reason":"visibility","inbox.lowered.fetch_trigger":"none",""" +
                    """"inbox.lowered.row_position":"true","inbox.lowered.row_kind":"channel","inbox.lowered.scope_id":"channel-1",""" +
                    """"inbox.lowered.row_latest_seq":"10","inbox.lowered.served_read_version":"-","inbox.lowered.served_read_seq":"-",""" +
                    """"inbox.lowered.served_latest_activity_seq":"10","inbox.lowered.ledger_read_version":"-",""" +
                    """"inbox.lowered.ledger_read_seq":"-","inbox.lowered.ack_read_seq":"-","inbox.lowered.ack_delay_ms":"-",""" +
                    """"inbox.lowered.held_end":"window","inbox.lowered.class":"ack_pending","inbox.lowered.dedupe":"first",""" +
                    """"inbox.lowered.suppressed":"0","inbox.lowered.proj_unread":"-","inbox.lowered.proj_read_seq":"-",""" +
                    """"inbox.lowered.proj_through_seq":"-","inbox.lowered.proj_loaded_above_read":"-",""" +
                    """"inbox.lowered.proj_loaded_count":"-","inbox.lowered.proj_loaded_min_seq":"-","inbox.lowered.proj_coverage":"-"}"""
            ),
            lowered.stateTransitionTraceAttrs()
        )
    }

    @Test
    fun aListAnswerOlderThanAReadAcceptedHereIsACorrection() = runTest {
        // A read from elsewhere (version 2, read through 10) clears the row; the next list answer
        // still serves 3 unread. Served at version 1 it is stale (the ledger step, corrected); served
        // at version 2 the ledger holds nothing newer, so the local read hold lowers it (lowered).
        listOf(1L to ("activity:list_row_corrected" to ActivityListRowStep.Ledger), 2L to ("activity:list_row_lowered" to ActivityListRowStep.LocalRead))
            .forEach { (servedVersion, expected) ->
                val served = channelRow.copy(unreadCount = 3, readStateVersion = servedVersion, readStateMaxReadSeq = "5")
                val f = loadedStore(listOf(snapshot(listOf(channelRow.copy(unreadCount = 1))), snapshot(listOf(served))))
                f.store.dispatch(readState("channel-1", maxReadSeq = 10L))
                runCurrent()
                f.store.dispatch(SharedActivityIntent.Refresh)
                runCurrent()
                advanceTimeBy(ActivityLocalReadAckWindowMillis) // a held local_read row's window
                runCurrent()

                val lowered = f.lowered.single()
                assertEquals(expected, lowered.event to lowered.step, "served version $servedVersion")
                assertEquals(
                    listOf(servedVersion, "5", "10", 2L, "10"),
                    listOf(lowered.servedReadVersion, lowered.servedReadSeq, lowered.servedLatestActivitySeq, lowered.ledgerReadVersion, lowered.ledgerReadSeq),
                    "served version $servedVersion"
                )
            }
    }

    private val owner = ReadReceiptOwner("production", "user-1", "server-1")

    private fun readAck(channelId: String, maxReadSeq: Long?) =
        SharedActivityIntent.ApplyReadReceiptResult(ReadReceiptRequest.All(ChannelId(channelId), owner, revision = 1L), succeeded = true, maxReadSeq = maxReadSeq)

    /** The list answer serves channel-1 at 3 unread (latest 10) while this client's read of it is still in flight. */
    private fun TestScope.heldLocalRead(): Fixture {
        val f = loadedStore(listOf(snapshot(listOf(channelRow.copy(unreadCount = 1))), snapshot(listOf(channelRow.copy(unreadCount = 3)))))
        f.store.dispatch(SharedActivityIntent.MarkRead(f.row(channelRow.key)))
        runCurrent()
        f.store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(emptyList(), f.lowered, "the local_read lowering is held")
        return f
    }

    private fun ActivityListRowLowered.ackAttrs(): List<String> =
        stateTransitionTraceAttrs().let { attrs ->
            listOf("ack_read_seq", "ack_delay_ms", "held_end").map { attrs["inbox.lowered.$it"].toString().trim('"') }
        }

    @Test
    fun aLocalReadLoweringItsOwnReadAckCoversWithinFiveSecondsIsACorrection() = runTest {
        val f = heldLocalRead()
        advanceTimeBy(39L)
        f.store.dispatch(readAck("channel-1", maxReadSeq = 10L))
        runCurrent()
        val lowered = f.lowered.single()
        assertEquals("activity:list_row_corrected" to ActivityListRowStep.LocalRead, lowered.event to lowered.step)
        assertEquals(listOf("10", "39", "ack"), lowered.ackAttrs())
        advanceTimeBy(ActivityLocalReadAckWindowMillis)
        runCurrent()
        assertEquals(1, f.lowered.size, "one event per row")
    }

    @Test
    fun aLocalReadLoweringIsALoweringWhenItsAckIsLowerUnusableLateOrFromAnotherAccount() = runTest {
        // Lower.
        heldLocalRead().let { f ->
            f.store.dispatch(readAck("channel-1", maxReadSeq = 9L))
            runCurrent()
            assertEquals("activity:list_row_lowered" to listOf("9", "0", "ack"), f.lowered.single().let { it.event to it.ackAttrs() })
        }
        // No usable seq, another account's ack, then late: the window decides, the late ack adds nothing.
        heldLocalRead().let { f ->
            f.store.dispatch(readAck("channel-1", maxReadSeq = null))
            f.store.dispatch(
                SharedActivityIntent.ApplyReadReceiptResult(
                    ReadReceiptRequest.All(ChannelId("channel-1"), owner.copy(accountId = "user-2"), revision = 1L),
                    succeeded = true,
                    maxReadSeq = 10L
                )
            )
            runCurrent()
            assertEquals(emptyList(), f.lowered)
            advanceTimeBy(ActivityLocalReadAckWindowMillis)
            runCurrent()
            f.store.dispatch(readAck("channel-1", maxReadSeq = 10L))
            runCurrent()
            assertEquals("activity:list_row_lowered" to listOf("-", "-", "window"), f.lowered.single().let { it.event to it.ackAttrs() })
        }
    }

    @Test
    fun heldLocalReadLoweringsAreFlushedWhenTheAppGoesToTheBackground() = runTest {
        val f = heldLocalRead()
        advanceTimeBy(1_000L)
        f.foreground.value = false
        runCurrent()
        assertEquals("activity:list_row_lowered" to listOf("-", "-", "background"), f.lowered.single().let { it.event to it.ackAttrs() })
        f.store.dispatch(readAck("channel-1", maxReadSeq = 10L))
        advanceTimeBy(ActivityLocalReadAckWindowMillis)
        runCurrent()
        assertEquals(1, f.lowered.size, "flushed once; neither the ack nor the window sends it again")
    }

    @Test
    fun aNotJudgedAuditIsTheWebStateTransitionShape() {
        val check =
            ActivityInPlaceDriftCheck { 1_000L }.notJudged(
                channelRow,
                ActivityAuditNotJudgedCause.RowUnlisted,
                backend = "postgres",
                detail = activityAuditFollowupDetail(ActivityAuditFollowupOrigin.Behind)
            )
        assertEquals(
            Json.parseToJsonElement(
                """{"key":{"domain":"inbox","event":"activity:inplace_check","outcome":"noop","entityId":"channel:channel-1"},""" +
                    """"meta":{"outcomeDetail":"trigger=position_audit;existed=1;result=not_judged;cause=row_unlisted;followup=behind;reread=position;age_ms=0;read_state=0",""" +
                    """"touched":1,"timestamp":1000},""" +
                    """"inbox.inplace.trigger":"position_audit","inbox.inplace.row_existed":"true","inbox.inplace.result":"not_judged",""" +
                    """"inbox.inplace.sample_rate":"1","inbox.inplace.scope":"row","inbox.inplace.reread":"position",""" +
                    """"inbox.inplace.backend":"postgres","inbox.inplace.not_judged_cause":"row_unlisted"}"""
            ) as JsonObject,
            check.stateTransitionTraceAttrs()
        )
    }

    @Test
    fun hiddenAndBackgroundLivePatchesDoNotConsumeAuditBudgetOrEmitPageHidden() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))))
        // Hide Activity and send 25 live patches: none should sample or emit page_hidden.
        f.store.dispatch(SharedActivityIntent.SurfaceHidden)
        runCurrent()
        applyLive(f, 25, from = 11L)
        untilRowRead()
        assertEquals(emptyList(), f.inbox.rowReads, "hidden patches must not schedule audits")
        assertEquals(emptyList(), f.audits, "hidden patches must not emit page_hidden")

        // Show Activity again, then background the app and send 25 more live patches.
        f.store.dispatch(SharedActivityIntent.SurfaceActive(true))
        runCurrent()
        f.foreground.value = false
        runCurrent()
        applyLive(f, 25, from = 36L)
        untilRowRead()
        assertEquals(emptyList(), f.inbox.rowReads, "background patches must not schedule audits")
        assertEquals(emptyList(), f.audits, "background patches must not emit page_hidden")

        // Return to foreground with Activity visible: full 1-in-1 auditing resumes cleanly on the first visible patch.
        f.foreground.value = true
        runCurrent()
        applyLive(f, 1, from = 61L)
        untilRowRead()
        assertEquals(1, f.inbox.rowReads.size, "first visible patch schedules full position audit")
        assertEquals(InboxFetchReason.PositionAudit, f.inbox.rowReads.single().reason)
    }

    /**
     * #raft-architecture:#67 (Tenny 590bd425): the 5th live message lands in the conversation open on screen and is
     * read on arrival. The page coalesces its read ~2 s, past the audit's 1.5 s row read, so an answer read then
     * still counts the message (`unread 0/1`, a false conflict). The audit's row read waits for that read's ack.
     */
    @Test
    fun anAuditOfAMessageReadOnArrivalReadsItsRowOnlyOnceThePagesReadIsAcked() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))), coordinated = true)
        applyLive(f, 5, open = true)
        assertEquals(0, f.row(channelRow.key).unreadCount, "read on arrival")
        // The page's read through 15 goes out after its coalesce window and is not acked yet.
        advanceTimeBy(2_000L)
        f.coordinator!!.markReadToSeq(ReadReceiptOwner("test-env", "user-1", "server-1"), ChannelId("channel-1"), 15L)
        advanceTimeBy(ActivityAuditReadAckWaitMaxMillis - 3_000L)
        runCurrent()
        assertEquals(emptyList(), f.inbox.rowReads, "the audit waits for the page's read")

        f.reads!!.release.complete(Unit)
        runCurrent()
        untilRowRead()
        untilRowRead()
        assertEquals(listOf(InboxFetchReason.PositionAudit), f.inbox.rowReads.map { it.reason }, "read once the read is acked")
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt15.copy(unreadCount = 0)))))
        runCurrent()

        val check = f.audits.single()
        assertEquals(ActivityInPlaceCheckOutcome.Noop to "match", check.outcome to check.result)
        assertEquals("1" to "0", check.fields()["read_on_arrival"] to check.fields()["own"])
    }

    /**
     * #raft-architecture:#67 (Tenny 590bd425): where the page's read is not seen acked in time, the audit still reads,
     * but a drift it finds is not sent: the re-check ~30 s later is its verdict, sent as the audit's one check. A
     * re-check that agrees is no conflict; one that still disagrees is.
     */
    @Test
    fun anAuditWhoseReadOnArrivalIsNotSeenAckedIsJudgedByItsRecheck() = runTest {
        fun TestScope.recheckAfterUnackedRead(recheckUnread: Int): Fixture {
            val f = loadedStore(listOf(snapshot(listOf(channelRow))), coordinated = true)
            applyLive(f, 5, open = true)
            advanceTimeBy(ActivityAuditReadAckWaitMaxMillis)
            untilRowRead()
            assertEquals(1, f.inbox.rowReads.size, "read after the wait, its read never acked")
            f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt15.copy(unreadCount = 1)))))
            runCurrent()
            assertEquals(emptyList(), f.audits, "an answer that may predate the read is no verdict")

            advanceTimeBy(ActivityAuditReadAckFollowupDelayMillis)
            untilRowRead()
            assertEquals(listOf(InboxFetchReason.PositionAudit, InboxFetchReason.PositionAudit), f.inbox.rowReads.map { it.reason })
            f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(servedAt15.copy(unreadCount = recheckUnread)))))
            runCurrent()
            return f
        }

        val converged = recheckAfterUnackedRead(recheckUnread = 0).audits.single()
        assertEquals(ActivityInPlaceCheckOutcome.Noop to "match", converged.outcome to converged.result)
        assertEquals(listOf("read_ack", "1"), listOf(converged.fields()["followup"], converged.fields()["read_on_arrival"]))

        val stuck = recheckAfterUnackedRead(recheckUnread = 1).audits.single()
        assertEquals(ActivityInPlaceCheckOutcome.Conflict to "unread", stuck.outcome to stuck.result)
        assertEquals("read_ack", stuck.fields()["followup"])
    }

    /**
     * #raft-architecture:#67 (Tenny 8797581b, c8f9177b): the read-ack re-check of an audit whose answer stays behind the
     * read this device sent is read again, up to ActivityRecheckBehindMax re-checks, and the audit's one check then says
     * `behind_exhausted`.
     */
    @Test
    fun aReadAckRecheckBehindTheReadSentHereIsReadAgainAndEndsBehindExhausted() = runTest {
        val f = loadedStore(listOf(snapshot(listOf(channelRow))), coordinated = true)
        applyLive(f, 5, open = true)
        // The page's read through 15 is sent and never acked.
        f.coordinator!!.markReadToSeq(ReadReceiptOwner("test-env", "user-1", "server-1"), ChannelId("channel-1"), 15L)
        advanceTimeBy(ActivityAuditReadAckWaitMaxMillis)
        untilRowRead()
        val behind = servedAt15.copy(unreadCount = 1, readStateMaxReadSeq = "14")
        f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(behind))))
        runCurrent()
        repeat(ActivityRecheckBehindMax) {
            assertEquals(emptyList(), f.audits, "nothing sent before the last re-check")
            advanceTimeBy(ActivityAuditReadAckFollowupDelayMillis)
            untilRowRead()
            f.inbox.rowAnswer!!.complete(DataResult.Content(snapshot(listOf(behind))))
            runCurrent()
        }

        assertEquals(1 + ActivityRecheckBehindMax, f.inbox.rowReads.size)
        val exhausted = f.audits.single()
        assertEquals("not_judged" to ActivityAuditNotJudgedCause.BehindExhausted, exhausted.result to exhausted.notJudgedCause)
        assertEquals(
            listOf("$ActivityRecheckBehindMax", "1", "15", "14"),
            listOf("recheck_attempt", "behind_exhausted", "sent_read_seq", "served_read_seq").map { exhausted.fields()[it] },
        )
    }

    private fun readState(channelId: String, maxReadSeq: Long) =
        SharedActivityIntent.ApplyRealtimeEvent(
            PerReceiverReadStateChanged(
                serverId = ServerId("server-1"),
                scopes = listOf(PerReceiverReadStateScope(ChannelId(channelId), maxReadSeq = maxReadSeq, readStateVersion = 2L))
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
}
