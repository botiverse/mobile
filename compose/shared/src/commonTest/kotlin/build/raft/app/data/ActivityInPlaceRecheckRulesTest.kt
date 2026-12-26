package build.raft.app.data

import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
