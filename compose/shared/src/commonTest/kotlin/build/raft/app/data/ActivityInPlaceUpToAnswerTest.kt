package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #raft-architecture:#81 (Tenny option A, fd900748; the mark, 8e6dea96): a row re-read's answer
 * behind the row judges the merged row whatever its trigger (`_up_to_answer`, `;answer_behind=1`,
 * always sent; only an audit reads its row once more). The row's next full judgment, by a row
 * re-read, a list answer or a sync row, is always sent with `;after_up_to_answer=1`, then the mark,
 * kept in memory only, is cleared. Contract: slock `inplace_check` cases (ActivityRowContractCasesTest).
 */
class ActivityInPlaceUpToAnswerTest {
    /** The row as a live 101 left it (1 unread above the served 100). */
    private val shown = activityItem("channel-1", unreadCount = 1).copy(latestActivitySeq = "101", readStateLatestActivitySeq = "101")

    /** A re-read's answer at 100: behind the row. */
    private fun behind(unread: Int) = shown.copy(unreadCount = unread, latestActivitySeq = "100", readStateLatestActivitySeq = "100")

    /** The answer taken: its count plus the live 101. */
    private fun merged(unread: Int) = shown.copy(unreadCount = unread + 1)

    private fun ActivityInPlaceDriftCheck.rowAnswer(
        served: InboxItem,
        merged: InboxItem? = null,
        trigger: InboxRefreshTrigger = InboxRefreshTrigger.RowUnjudged,
        audit: ActivityRowAudit? = null,
    ): Pair<ActivityInPlaceCheck?, ActivityAuditFollowupAsk?> = checkRow(shown, served, trigger, backend = null, audit = audit, merged = merged, mergeNote = "")

    /** Spends the store's one-in-20 slot, so the next plain agreement is sampled out. */
    private fun ActivityInPlaceDriftCheck.spendSampleSlot() {
        assertNotNull(rowAnswer(shown).first, "the first plain match of a session is sent")
    }

    @Test
    fun aRereadAnswerBehindTheRowJudgesTheMergedRowWhateverItsTrigger() {
        for (trigger in listOf(InboxRefreshTrigger.RowUnjudged, InboxRefreshTrigger.AmbiguousSeq)) {
            val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
            check.spendSampleSlot()
            // App 1.39.1 samples B/C/F: the raw answer (0 at 100) is not a drift once taken (1 at 101).
            val (agrees, followup) = check.rowAnswer(behind(0), merged(0), trigger)
            assertNotNull(agrees, "an _up_to_answer agreement is never sampled out")
            assertEquals("match_up_to_answer", agrees.result)
            assertEquals(ActivityInPlaceCheckOutcome.Noop, agrees.outcome)
            assertEquals(1, agrees.sampleRate)
            assertTrue(agrees.outcomeDetail.contains(";position=101/100;answer_behind=1;merged=1/101"), agrees.outcomeDetail)
            assertNull(followup, "a re-read that is not an audit reads its row no more")
        }
        // The row did miss a counted message: a drift, still only up to the answer.
        val (drift, _) = ActivityInPlaceDriftCheck(nowMillis = { 0L }).rowAnswer(behind(1), merged(1))
        assertEquals("unread_up_to_answer", drift!!.result)
        assertEquals(ActivityInPlaceCheckOutcome.Noop, drift.outcome, "never a conflict: read by its result")
        assertTrue(drift.outcomeDetail.contains(";answer_behind=1;merged=2/101"), drift.outcomeDetail)
    }

    @Test
    fun anAuditAnswerBehindTheRowStillReadsItsRowOnceMore() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        val (partial, followup) =
            check.rowAnswer(behind(0), merged(0), InboxRefreshTrigger.PositionAudit, ActivityRowAudit(moved = false, followup = null))
        assertEquals("match_up_to_answer", partial!!.result)
        assertEquals(ActivityAuditFollowupOrigin.Behind, followup!!.origin)

        val (full, _) =
            check.rowAnswer(shown, trigger = InboxRefreshTrigger.PositionAudit, audit = ActivityRowAudit(moved = false, followup = ActivityAuditFollowupOrigin.Behind))
        assertEquals("match", full!!.result)
        assertTrue(full.outcomeDetail.endsWith(";followup=behind;reread=position;age_ms=0;read_state=0;after_up_to_answer=1"), full.outcomeDetail)
    }

    @Test
    fun theRowsNextFullJudgmentIsAlwaysSentWithAfterUpToAnswerThenSampledAgain() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        check.spendSampleSlot()
        assertNull(check.rowAnswer(shown).first, "control: a plain match is sampled out")

        val partial = check.rowAnswer(behind(0), merged(0)).first!!
        assertFalse(partial.outcomeDetail.contains("after_up_to_answer"), partial.outcomeDetail)

        val full = check.rowAnswer(shown).first
        assertNotNull(full, "the full judgment after an _up_to_answer check is never sampled out")
        assertEquals("match" to 1, full.result to full.sampleRate)
        assertTrue(full.outcomeDetail.endsWith(";after_up_to_answer=1"), full.outcomeDetail)

        assertNull(check.rowAnswer(shown).first, "the mark is cleared: the next plain match is sampled again")
    }

    @Test
    fun aSecondPartialCheckKeepsTheMarkAndAChecksThatJudgesNothingLeavesIt() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        check.spendSampleSlot()
        check.rowAnswer(behind(0), merged(0))
        val again = check.rowAnswer(behind(0), merged(0)).first!!
        assertEquals("match_up_to_answer", again.result)
        assertFalse(again.outcomeDetail.contains("after_up_to_answer"), "a partial check does not close the window")
        val notJudged = check.notJudged(shown, ActivityAuditNotJudgedCause.Moved)
        assertFalse(notJudged.outcomeDetail.contains("after_up_to_answer"))

        val full = check.rowAnswer(shown).first!!
        assertTrue(full.outcomeDetail.endsWith(";after_up_to_answer=1"), full.outcomeDetail)
    }

    @Test
    fun aListAnswerOrASyncRowIsTheFullJudgmentToo() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        check.spendSampleSlot()

        check.rowAnswer(behind(0), merged(0))
        check.notePatched(shown, InboxRefreshTrigger.MessageNew)
        val list = check.check(local = listOf(shown), served = listOf(shown)).single()
        assertEquals("match" to 1, list.result to list.sampleRate)
        assertTrue(list.outcomeDetail.endsWith(";after_up_to_answer=1"), list.outcomeDetail)

        check.rowAnswer(behind(0), merged(0))
        check.notePatched(shown, InboxRefreshTrigger.MessageNew)
        val syncRow = check.checkSyncRow(shown.inPlaceScopeId()!!, shown, shown)
        assertNotNull(syncRow, "never sampled out")
        assertEquals("match" to 1, syncRow.result to syncRow.sampleRate)
        assertTrue(syncRow.outcomeDetail.endsWith(";after_up_to_answer=1"), syncRow.outcomeDetail)

        check.notePatched(shown, InboxRefreshTrigger.MessageNew)
        assertEquals(emptyList(), check.check(local = listOf(shown), served = listOf(shown)), "cleared: sampled again")
    }

    /** Tenny 56812907, as web: `absent` / `appeared` say nothing about the row's values. */
    @Test
    fun anAbsentRowNeitherCarriesNorClearsTheMark() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        check.rowAnswer(behind(0), merged(0))
        check.notePatched(shown, InboxRefreshTrigger.MessageNew)
        val absent = check.check(local = listOf(shown), served = emptyList()).single()
        assertEquals("absent", absent.result)
        assertFalse(absent.outcomeDetail.contains("after_up_to_answer"), absent.outcomeDetail)

        val full = check.rowAnswer(shown).first!!
        assertTrue(full.outcomeDetail.endsWith(";after_up_to_answer=1"), full.outcomeDetail)
    }

    @Test
    fun theMarkLivesInMemoryOnly() {
        val check = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        check.spendSampleSlot()
        check.rowAnswer(behind(0), merged(0))
        check.clear()
        assertNull(check.rowAnswer(shown).first, "clear() (server switch, sign-out) drops the mark")

        // A new process starts with a new check: nothing of the mark is stored anywhere to bring back.
        check.rowAnswer(behind(0), merged(0))
        val restarted = ActivityInPlaceDriftCheck(nowMillis = { 0L })
        restarted.spendSampleSlot()
        assertNull(restarted.rowAnswer(shown).first)
    }
}
