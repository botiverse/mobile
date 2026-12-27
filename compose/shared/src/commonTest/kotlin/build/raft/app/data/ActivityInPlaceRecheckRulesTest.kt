package build.raft.app.data

import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #raft-architecture:#67 (Tenny 8797581b, ba1ec0e9, c8f9177b; report-android §7.2/§7.3): how a re-check is judged
 * against the row shown and the read this device sent, and the read and counting fields an in-place check carries for
 * classifying it (consumer: AndyLok's #67 readiness count).
 */
class ActivityInPlaceRecheckRulesTest {
    private val channelRow = activityItem("channel-1").copy(latestActivitySeq = "10")

    private fun ActivityInPlaceCheck.fields(): Map<String, String> =
        outcomeDetail.split(';').associate { it.substringBefore('=') to it.substringAfter('=', "") }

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

        fun recheck(localUnread: Int, servedUnread: Int, servedReadSeq: String?, sentReadSeq: Long?, attempt: Int = 1) =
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
                recheckAttempt = attempt,
            )

        // This device sent a read through 12 (the row); the answer's read is at 11: behind, undetermined.
        val behind = recheck(localUnread = 0, servedUnread = 1, servedReadSeq = "11", sentReadSeq = 12L)
        assertEquals(ActivityInPlaceCheckOutcome.Noop to "not_judged", behind.outcome to behind.result)
        assertEquals(ActivityAuditNotJudgedCause.ReadModelBehind, behind.notJudgedCause)
        assertEquals(listOf("12", "11"), listOf(behind.fields()["sent_read_seq"], behind.fields()["served_read_seq"]))
        assertTrue(behind.isFollowupCheck())
        // Tenny c8f9177b: the last re-check still behind says so apart.
        val exhausted = recheck(localUnread = 0, servedUnread = 1, servedReadSeq = "11", sentReadSeq = 12L, attempt = ActivityRecheckBehindMax)
        assertEquals("not_judged" to ActivityAuditNotJudgedCause.BehindExhausted, exhausted.result to exhausted.notJudgedCause)
        assertEquals("1", exhausted.fields()["behind_exhausted"])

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

    /** #raft-architecture:#67 (Tenny 8797581b, c8f9177b): the read-ack audit re-check takes the same rule. */
    @Test
    fun aReadAckAuditRecheckBehindTheSentReadIsReadAgainThenBehindExhausted() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 1_000L })
        val shown = channelRow.copy(latestActivitySeq = "12", unreadCount = 0)
        val served = shown.copy(unreadCount = 1, readStateMaxReadSeq = "11")
        val recheck = ActivityRowAudit(moved = false, followup = ActivityAuditFollowupOrigin.ReadAck, recheckAttempt = 1)
        fun judge(sent: Long?) =
            check.checkRow(shown, served, InboxRefreshTrigger.PositionAudit, null, recheck, served, "", sentReadSeq = sent, servedReadSeq = "11").first!!

        // Behind before the last re-check: nothing sent, one more re-check asked for (the audit stays one check).
        val (sent, ask) = check.checkRow(shown, served, InboxRefreshTrigger.PositionAudit, null, recheck, served, "", sentReadSeq = 12L, servedReadSeq = "11")
        assertNull(sent)
        assertEquals(ActivityAuditFollowupOrigin.ReadAck, ask?.origin)
        val exhausted =
            check.checkRow(
                shown, served, InboxRefreshTrigger.PositionAudit, null, recheck.copy(recheckAttempt = ActivityRecheckBehindMax), served, "",
                sentReadSeq = 12L, servedReadSeq = "11",
            ).first!!
        assertEquals("not_judged" to ActivityAuditNotJudgedCause.BehindExhausted, exhausted.result to exhausted.notJudgedCause)
        assertEquals(
            listOf("read_ack", "$ActivityRecheckBehindMax", "1", "12", "11"),
            listOf("followup", "recheck_attempt", "behind_exhausted", "sent_read_seq", "served_read_seq").map { exhausted.fields()[it] },
        )
        val noReadSent = judge(sent = null)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict to "unread", noReadSent.outcome to noReadSent.result)
    }

    /**
     * Report-android §7.2/§7.3: a check says the read predicted, acked and seen since the patch; a newer patch keeps the
     * read state that came before it (and its seq) and starts the read prediction and ack afresh.
     */
    @Test
    fun aCheckSaysTheReadsAroundThePatchAndANewerPatchKeepsTheReadState() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 1_000L })
        val row = channelRow.copy(latestActivitySeq = "12", unreadCount = 1)
        fun judged(): ActivityInPlaceCheck = check.check(local = listOf(row), served = listOf(row.copy(unreadCount = 3))).single()

        check.notePatched(row, InboxRefreshTrigger.MessageNew)
        check.noteReadState("channel-1", maxReadSeq = 11L)
        check.notePredictedRead("channel-1", target = "11", rowPosition = "12")
        check.noteReadAck("channel-1", maxReadSeq = 11L)
        val first = judged().fields()
        assertEquals(listOf("1", "11/12", "11", "11"), listOf("read_state", "pred_read", "ack", "read_state_seq").map { first[it] })

        check.notePatched(row, InboxRefreshTrigger.MessageNew)
        check.noteReadState("channel-1", maxReadSeq = 12L)
        check.notePatched(row, InboxRefreshTrigger.MessageNew)
        val carried = judged().fields()
        assertEquals("1" to "12", carried["read_state"] to carried["read_state_seq"], "the read state before the newest patch")
        assertNull(carried["pred_read"])
        assertNull(carried["ack"])
    }

    /** Report-android §7.3: a live message's counting inputs and the rule's verdict, as the check's cause says them. */
    @Test
    fun theCauseSaysWhatTheRuleTookFromTheMessageAndWhatItDecided() {
        val line = message("m-1", channelId = "channel-1", seq = 1L).copy(messageType = MessageType.System)
        val provenance =
            MessageSystemProvenance(
                systemSubtype = "worker.ended",
                causalActorType = "agent",
                causalActorId = "agent-1",
                countsUnread = false,
                agentOnly = true,
                quietForPeople = false,
            )
        assertEquals(
            ";subtype=worker.ended;counts_unread=0;agent_only=1;quiet=0;counts=0",
            activityLiveMessageRuleDetail(line, provenance, ActivityUnreadVerdict(counts = false, mention = false)),
        )
        assertEquals(
            ";subtype=-;counts_unread=-;agent_only=-;quiet=-;counts=-",
            activityLiveMessageRuleDetail(message("m-2", channelId = "channel-1", seq = 2L), null, ActivityUnreadVerdict(counts = null, mention = false)),
        )
    }

    @Test
    fun pendingReplayTagAppearsAcrossRowFollowupAndListChecksOnlyWhenPendingReplayIsTrue() {
        val shown = channelRow.copy(latestActivitySeq = "12", unreadCount = 0)
        val served = shown.copy(unreadCount = 1, readStateMaxReadSeq = "11")

        // 1. checkRow carries ;pending_replay=1 when pendingReplay=true and omits it when false.
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { 1_000L })
        val audit = ActivityRowAudit(moved = false, followup = ActivityAuditFollowupOrigin.ReadAck, recheckAttempt = ActivityRecheckBehindMax)
        val rowReplay =
            driftCheck.checkRow(
                shown, served, InboxRefreshTrigger.PositionAudit, null, audit, served, "",
                sentReadSeq = 12L, servedReadSeq = "11", pendingReplay = true,
            ).first!!
        assertEquals("1", rowReplay.fields()["pending_replay"], rowReplay.outcomeDetail)
        val rowNoReplay =
            driftCheck.checkRow(
                shown, served, InboxRefreshTrigger.PositionAudit, null, audit, served, "",
                sentReadSeq = 12L, servedReadSeq = "11", pendingReplay = false,
            ).first!!
        assertNull(rowNoReplay.fields()["pending_replay"], rowNoReplay.outcomeDetail)

        // 2. buildSelectedReadFollowupCheck carries ;pending_replay=1 when pendingReplay=true.
        val followupReplay =
            buildSelectedReadFollowupCheck(
                entityId = "channel:channel-1",
                trigger = InboxRefreshTrigger.ThreadReply,
                reread = ActivityInPlaceRereadPosition,
                initialScope = ActivityInPlaceScopeSyncRow,
                initialPosition = "12",
                initialServedUnread = 1,
                served = served,
                localUnreadNow = 0,
                backend = "risingwave",
                readStateArrived = false,
                ageMillis = 30_000L,
                nowMillis = 40_000L,
                localMentionNow = false,
                localPositionNow = "12",
                sentReadSeq = 12L,
                pendingReplay = true,
                recheckAttempt = 1,
            )
        assertEquals("1", followupReplay.fields()["pending_replay"], followupReplay.outcomeDetail)
        assertEquals("12", followupReplay.fields()["sent_read_seq"])
        assertEquals("11", followupReplay.fields()["served_read_seq"])

        // 3. list check() appends readSeqsFor when provided.
        driftCheck.notePatched(shown, InboxRefreshTrigger.MessageNew)
        val listCheck =
            driftCheck.check(
                local = listOf(shown),
                served = listOf(served),
                readSeqsFor = { _, servedReadSeq -> activityReadSeqDetail(12L, servedReadSeq, pendingReplay = true) },
            ).single()
        assertEquals("1", listCheck.fields()["pending_replay"], listCheck.outcomeDetail)
        assertEquals("12", listCheck.fields()["sent_read_seq"])
    }

    @Test
    fun noteReadAckCoveringExpectedSeqClearsArrivalReadDroppedTag() {
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { 1_000L })
        val row = channelRow.copy(latestActivitySeq = "14", unreadCount = 0)

        driftCheck.notePatched(row, InboxRefreshTrigger.MessageNew)
        driftCheck.noteArrivalReadDropped("channel-1", ActivityArrivalReadDroppedMissedMessages)
        // Lower ack (seq 10) does NOT clear arrivalReadDropped for seq 14.
        driftCheck.noteReadAck("channel-1", maxReadSeq = 10L)
        val stillTagged = driftCheck.checkSyncRow("channel-1", row, row.copy(unreadCount = 2))!!
        assertEquals(ActivityArrivalReadDroppedMissedMessages, stillTagged.fields()["arrival_read_dropped"])

        // Ack covering seq 14 clears arrivalReadDropped so a later clean match is not mis-tagged.
        driftCheck.notePatched(row, InboxRefreshTrigger.MessageNew)
        driftCheck.noteArrivalReadDropped("channel-1", ActivityArrivalReadDroppedMissedMessages)
        driftCheck.noteReadAck("channel-1", maxReadSeq = 14L)
        val cleared = driftCheck.checkSyncRow("channel-1", row, row.copy(unreadCount = 2))!!
        assertNull(cleared.fields()["arrival_read_dropped"], cleared.outcomeDetail)
    }

    @Test
    fun checkSyncRowWithDeferralRespectsTenSecondCapAndEmitsCountableTelemetry() {
        var now = 1_000L
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { now })
        val local = channelRow.copy(latestActivitySeq = "14", unreadCount = 0)
        val servedUnread = local.copy(unreadCount = 1, readStateMaxReadSeq = "10")
        val servedMatched = local.copy(unreadCount = 0, readStateMaxReadSeq = "14")

        // 1. Defers within 10s when readOnArrival=true and pendingArrivalReadSeq covers targetSeq.
        driftCheck.notePatched(local, InboxRefreshTrigger.MessageNew, readOnArrival = true)
        now = 1_300L
        val deferred =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local,
                servedRow = servedUnread,
                pendingArrivalReadSeq = 14L,
            )
        assertTrue(deferred is ActivitySyncRowCheckOutcome.Deferred, "expected deferral: $deferred")
        assertEquals(11_000L, (deferred as ActivitySyncRowCheckOutcome.Deferred).deadlineMillis)
        assertEquals(1, deferred.deferredCount)

        // When a subsequent sync row agrees within 10s, emits match at sampleRate=1 with countable deferral telemetry.
        now = 3_500L
        val settled =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local,
                servedRow = servedMatched,
                pendingArrivalReadSeq = null,
            )
        assertTrue(settled is ActivitySyncRowCheckOutcome.Emit)
        val matchCheck = (settled as ActivitySyncRowCheckOutcome.Emit).check
        assertEquals(ActivityInPlaceCheckOutcome.Noop, matchCheck.outcome)
        assertEquals("match", matchCheck.result)
        assertEquals(1, matchCheck.sampleRate)
        assertEquals(true, matchCheck.arrivalReadPending)
        assertEquals("true", matchCheck.stateTransitionTraceAttrs()["inbox.inplace.arrival_read_pending"].toString().trim('"'))
        assertEquals("1", matchCheck.fields()["arrival_read_pending"])
        assertEquals("1", matchCheck.fields()["arrival_read_deferred"])
        assertEquals("2200", matchCheck.fields()["arrival_read_defer_ms"])
        assertEquals(ActivityArrivalReadDeferMatched, matchCheck.fields()["arrival_read_defer_outcome"])
        assertEquals("14", matchCheck.fields()["held_read_seq"])

        // 2. Continuous live messages on the same open conversation MUST NOT extend the 10s hard cap.
        now = 20_000L
        driftCheck.notePatched(local, InboxRefreshTrigger.MessageNew, readOnArrival = true)
        now = 20_500L
        val firstDefer =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local,
                servedRow = servedUnread,
                pendingArrivalReadSeq = 14L,
            ) as ActivitySyncRowCheckOutcome.Deferred
        assertEquals(30_000L, firstDefer.deadlineMillis)

        // Newer message seq 15 arrives at t=26s: deadline remains 30_000L, NOT 36_000L.
        now = 26_000L
        val local15 = local.copy(latestActivitySeq = "15")
        driftCheck.notePatched(local15, InboxRefreshTrigger.MessageNew, readOnArrival = true)
        now = 30_000L
        val timedOut =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local15,
                servedRow = local15.copy(unreadCount = 2, readStateMaxReadSeq = "10"),
                readSeqs = activityReadSeqDetail(15L, "10", pendingReplay = true),
                pendingArrivalReadSeq = 15L,
            ) as ActivitySyncRowCheckOutcome.Emit
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, timedOut.check.outcome)
        assertEquals(1, timedOut.check.sampleRate)
        assertEquals(true, timedOut.check.arrivalReadPending)
        assertEquals(ActivityArrivalReadDeferTimeout, timedOut.check.fields()["arrival_read_defer_outcome"])
        assertEquals("1", timedOut.check.fields()["pending_replay"])
    }

    @Test
    fun partialReadTagsAgeAndOnlySettlesWhenHigherLocalCountAdoptsServerTruth() {
        var now = 10_000L
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { now })
        val local3 = channelRow.copy(latestActivitySeq = "20", unreadCount = 3)
        val served2 = local3.copy(unreadCount = 2, readStateMaxReadSeq = "18")

        // Partial read to seq 18 (< 20) leaves local at 3.
        driftCheck.notePatched(local3, InboxRefreshTrigger.MessageNew)
        driftCheck.notePartialReadPending("channel-1", readSeq = 18L)

        // Intermediate answer still behind partial read (maxReadSeq=10, unread=3) keeps partialReadPending & original startedAtMillis.
        now = 15_000L
        val preSettle =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local3,
                servedRow = local3.copy(readStateMaxReadSeq = "10"),
                adoptedRow = local3,
                servedReadSeq = "10",
            )!!
        assertEquals("match", preSettle.result)
        assertEquals(1, preSettle.sampleRate)
        assertEquals("5000", preSettle.fields()["partial_read_age_ms"])

        // 25s after partial read started, server delivers reduced count (2) and mobile adopts 2 -> partial_read_settled (Noop, sampleRate=1).
        now = 35_000L
        driftCheck.notePatched(local3, InboxRefreshTrigger.MessageNew)
        val settled =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local3,
                servedRow = served2,
                adoptedRow = served2,
                servedReadSeq = "18",
            )!!
        assertEquals(ActivityInPlaceCheckOutcome.Noop, settled.outcome)
        assertEquals(ActivityPartialReadSettledResult, settled.result)
        assertEquals(1, settled.sampleRate)
        assertEquals(true, settled.converged)
        assertEquals("3/2", settled.fields()["unread"])
        assertEquals("1", settled.fields()["partial_read_pending"])
        assertEquals("25000", settled.fields()["partial_read_age_ms"])
        assertEquals("1", settled.fields()["partial_read_converged"])

        // Tag cleared once settled: next check has no partial_read_pending.
        driftCheck.notePatched(served2, InboxRefreshTrigger.MessageNew)
        val afterClear = driftCheck.checkSyncRow("channel-1", served2, served2.copy(unreadCount = 4))!!
        assertNull(afterClear.fields()["partial_read_pending"])

        // Post-adoption still mismatched (adopted stays 3 vs served 2) -> Conflict with partial_read_converged=0!
        now = 50_000L
        driftCheck.notePatched(local3, InboxRefreshTrigger.MessageNew)
        driftCheck.notePartialReadPending("channel-1", readSeq = 18L)
        now = 58_000L
        val stillMismatched =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local3,
                servedRow = served2,
                adoptedRow = local3,
                servedReadSeq = "18",
            )!!
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, stillMismatched.outcome)
        assertEquals("unread", stillMismatched.result)
        assertEquals(1, stillMismatched.sampleRate)
        assertEquals(false, stillMismatched.converged)
        assertEquals("1", stillMismatched.fields()["partial_read_pending"])
        assertEquals("8000", stillMismatched.fields()["partial_read_age_ms"])
        assertEquals("0", stillMismatched.fields()["partial_read_converged"])
        assertEquals("3", stillMismatched.fields()["adopted_unread"])

        // Mobile under-counting (local=1 < served=3) is NEVER settled by partial_read_pending -> Conflict!
        // Reset independent sub-scenario cleanly after verifying unadopted mismatch kept the original startedAtMillis.
        driftCheck.clearPartialReadPending("channel-1")
        now = 70_000L
        val local1 = local3.copy(unreadCount = 1)
        val served3 = local3.copy(unreadCount = 3, readStateMaxReadSeq = "18")
        driftCheck.notePatched(local1, InboxRefreshTrigger.MessageNew)
        driftCheck.notePartialReadPending("channel-1", readSeq = 18L)
        now = 74_000L
        val underCounted =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local1,
                servedRow = served3,
                adoptedRow = served3,
                servedReadSeq = "18",
            )!!
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, underCounted.outcome)
        assertEquals("unread", underCounted.result)
        assertEquals("1", underCounted.fields()["partial_read_pending"])
        assertEquals("4000", underCounted.fields()["partial_read_age_ms"])

        // checkRow also tags and settles partial reads cleanly.
        now = 90_000L
        driftCheck.notePartialReadPending("channel-1", readSeq = 18L)
        now = 96_000L
        val (rowCheck, _) =
            driftCheck.checkRow(
                local = local3,
                served = served2,
                trigger = InboxRefreshTrigger.PositionAudit,
                backend = "postgres",
                audit = ActivityRowAudit(moved = false, followup = null),
                merged = served2,
                mergeNote = "",
                servedReadSeq = "18",
            )
        assertEquals(ActivityInPlaceCheckOutcome.Noop, rowCheck!!.outcome)
        assertEquals(ActivityPartialReadSettledResult, rowCheck.result)
        assertEquals(true, rowCheck.converged)
        assertEquals("6000", rowCheck.fields()["partial_read_age_ms"])
        assertEquals("1", rowCheck.fields()["partial_read_converged"])
    }

    @Test
    fun partialReadFailsClosedWithoutAdoptedRowAndPrunesOnSettledServeOrTtlExpiry() {
        var now = 1_000L
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { now })
        val local3 = channelRow.copy(latestActivitySeq = "20", unreadCount = 3)
        val served2 = local3.copy(unreadCount = 2, readStateMaxReadSeq = "18")

        // 1. Fail-closed: adoptedRow == null treats row as unadopted (localRow) -> Conflict, never false noop.
        driftCheck.notePatched(local3, InboxRefreshTrigger.MessageNew)
        driftCheck.notePartialReadPending("channel-1", readSeq = 18L)
        now = 5_000L
        val missingAdopted =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local3,
                servedRow = served2,
                adoptedRow = null,
                servedReadSeq = "18",
            )!!
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, missingAdopted.outcome)
        assertEquals(false, missingAdopted.converged)
        assertEquals("0", missingAdopted.fields()["partial_read_converged"])

        // 2. reconcilePartialReadSettled clears pending partial read even with no pending expectation,
        //    so a later unrelated local > served bug stays a real Conflict.
        driftCheck.reconcilePartialReadSettled("channel-1", servedUnreadCount = 2, servedHasMention = false, servedReadSeq = "18")
        now = 20_000L
        driftCheck.notePatched(local3, InboxRefreshTrigger.MessageNew)
        val realConflict =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local3,
                servedRow = served2,
                adoptedRow = served2,
                servedReadSeq = "18",
            )!!
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, realConflict.outcome)
        assertEquals(null, realConflict.fields()["partial_read_pending"])

        // 3. TTL expiry (> ActivityPartialReadMaxAgeMillis) prevents stale partial read from ever settling a later conflict.
        now = 30_000L
        driftCheck.notePartialReadPending("channel-1", readSeq = 18L)
        now = 30_000L + ActivityPartialReadMaxAgeMillis + 1L
        driftCheck.notePatched(local3, InboxRefreshTrigger.MessageNew)
        val expiredTagConflict =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local3,
                servedRow = served2,
                adoptedRow = served2,
                servedReadSeq = "18",
            )!!
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, expiredTagConflict.outcome)
        assertEquals(null, expiredTagConflict.fields()["partial_read_pending"])

        // 4. noteReadAck covering rowLatestSeq clears pending partial read even with no pending expectation.
        now = 500_000L
        driftCheck.notePartialReadPending("channel-1", readSeq = 18L)
        driftCheck.noteReadAck("channel-1", maxReadSeq = 20L, rowLatestSeq = 20L)
        driftCheck.notePatched(local3, InboxRefreshTrigger.MessageNew)
        val afterFullAck =
            driftCheck.checkSyncRow(
                scopeId = "channel-1",
                localRow = local3,
                servedRow = served2,
                adoptedRow = served2,
                servedReadSeq = "20",
            )!!
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, afterFullAck.outcome)
        assertEquals(null, afterFullAck.fields()["partial_read_pending"])
    }

    @Test
    fun genuineNeverEnqueuedMissIsNeverDeferredAndForcedTimeoutSurvivesExpiredTtl() {
        var now = 1_000L
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { now })
        val local0 = channelRow.copy(latestActivitySeq = "11", unreadCount = 0)
        val served1 = local0.copy(unreadCount = 1, readStateMaxReadSeq = "10")

        // 1. Genuine never-enqueued miss: readOnArrival=true, pendingArrivalReadSeq=null -> immediate Conflict.
        driftCheck.notePatched(local0, InboxRefreshTrigger.MessageNew, readOnArrival = true)
        now = 1_500L
        val immediate =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local0,
                servedRow = served1,
                adoptedRow = served1,
                servedReadSeq = "10",
                pendingArrivalReadSeq = null,
            )
        assertIs<ActivitySyncRowCheckOutcome.Emit>(immediate)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, immediate.check.outcome)
        assertEquals(null, immediate.check.arrivalReadPending)
        assertEquals(null, immediate.check.fields()["arrival_read_defer_outcome"])

        // 2. Forced timeout past the 90s expectation TTL (e.g. device sleep) MUST still emit timeout Conflict, not expired Noop.
        now = 10_000L
        driftCheck.notePatched(local0, InboxRefreshTrigger.MessageNew, readOnArrival = true)
        now = 10_500L
        val deferred =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local0,
                servedRow = served1,
                adoptedRow = local0,
                servedReadSeq = "10",
                pendingArrivalReadSeq = 11L,
            )
        assertIs<ActivitySyncRowCheckOutcome.Deferred>(deferred)
        now = 200_000L // past 90s TTL
        val forced =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local0,
                servedRow = served1,
                adoptedRow = local0,
                servedReadSeq = "10",
                pendingArrivalReadSeq = 11L,
                allowDeferral = false,
                deferOutcomeOverride = ActivityArrivalReadDeferTimeout,
            )
        assertIs<ActivitySyncRowCheckOutcome.Emit>(forced)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, forced.check.outcome)
        assertEquals("unread", forced.check.result)
        assertEquals(true, forced.check.arrivalReadPending)
        assertEquals(ActivityArrivalReadDeferTimeout, forced.check.fields()["arrival_read_defer_outcome"])
    }

    @Test
    fun listCheckDefersWithinTenSecondCapAndEmitsTimeoutPastCap() {
        var now = 1_000L
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { now })
        val local0 = channelRow.copy(latestActivitySeq = "11", unreadCount = 0)
        val served1 = local0.copy(unreadCount = 1, readStateMaxReadSeq = "10")

        driftCheck.notePatched(local0, InboxRefreshTrigger.MessageNew, readOnArrival = true)
        now = 1_500L
        assertIs<ActivitySyncRowCheckOutcome.Deferred>(
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = local0,
                servedRow = served1,
                adoptedRow = local0,
                servedReadSeq = "10",
                pendingArrivalReadSeq = 11L,
            )
        )

        // List refresh within 10s cap while arrival read is still pending keeps waiting.
        now = 5_000L
        val earlyList =
            driftCheck.check(
                local = listOf(local0),
                served = listOf(served1),
                adopted = listOf(local0),
                deferredPendingArrival = { _, _, _ -> 11L },
            )
        assertEquals(emptyList(), earlyList)

        // List refresh past 10s cap while arrival read is still pending emits Conflict with outcome=timeout.
        now = 11_500L
        val lateList =
            driftCheck.check(
                local = listOf(local0),
                served = listOf(served1),
                adopted = listOf(local0),
                deferredPendingArrival = { _, _, _ -> 11L },
            )
        assertEquals(1, lateList.size)
        assertEquals(ActivityInPlaceCheckOutcome.Conflict, lateList.single().outcome)
        assertEquals(true, lateList.single().arrivalReadPending)
        assertEquals(ActivityArrivalReadDeferTimeout, lateList.single().fields()["arrival_read_defer_outcome"])
    }

    @Test
    fun noteInsertedWithReadOnArrivalDefersSyncRowCheck() {
        var now = 1_000L
        val driftCheck = ActivityInPlaceDriftCheck(nowMillis = { now })
        val insertedRow = channelRow.copy(latestActivitySeq = "15", unreadCount = 0)
        val servedUnread = insertedRow.copy(unreadCount = 1, readStateMaxReadSeq = "10")

        driftCheck.noteInserted(insertedRow, InboxRefreshTrigger.ThreadReply, readOnArrival = true)
        now = 1_400L
        val deferred =
            driftCheck.checkSyncRowWithDeferral(
                scopeId = "channel-1",
                localRow = insertedRow,
                servedRow = servedUnread,
                adoptedRow = insertedRow,
                servedReadSeq = "10",
                pendingArrivalReadSeq = 15L,
            )
        assertIs<ActivitySyncRowCheckOutcome.Deferred>(deferred)
        assertEquals(15L, deferred.targetSeq)
        assertEquals(11_000L, deferred.deadlineMillis)
    }
}
