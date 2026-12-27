package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The row's read seq ([ActivityRowState.readSeq], slock `activityRowPosition.ts`) outside what the
 * contract cases (`answer_before_read_lands*`) pin: a late older read ack, Mark as Unread, an answer
 * with no position, and the ledger keeping it apart from the row's position state.
 */
class ActivityRowReadSeqTest {
    private fun answer(unreadCount: Int, position: String?) = ActivityRowAnswer(unreadCount, hasMention = false, position = position, mentionOnly = false)

    private fun ActivityRowState.then(event: ActivityRowEvent) = reduceActivityRow(this, event).row

    @Test
    fun aReadRaisesTheReadSeqAndAnOlderReadAckDoesNotLowerIt() {
        val row =
            activityRowFromAnswer(answer(2, "101"))
                .then(ActivityRowEvent.Read("101"))
                .then(ActivityRowEvent.Read("99"))
        assertEquals("101", row.readSeq)
        assertEquals(0, row.then(ActivityRowEvent.Answer(answer(2, "101"))).unreadCount)
    }

    @Test
    fun markUnreadClearsTheReadSeqSoTheNextAnswerCounts() {
        val row =
            activityRowFromAnswer(answer(1, "101"))
                .then(ActivityRowEvent.Read("101"))
                .then(ActivityRowEvent.MarkUnread)
        assertNull(row.readSeq)
        assertEquals(1, row.then(ActivityRowEvent.Answer(answer(1, "101"))).unreadCount)
    }

    @Test
    fun afterMarkUnreadAReadAtOrBelowTheCeilingDoesNotRaiseTheReadSeqAndOneAboveLiftsIt() {
        var row =
            activityRowFromAnswer(answer(1, "101"))
                .then(ActivityRowEvent.Read("101"))
                .then(ActivityRowEvent.MarkUnread)
        assertEquals(null to "101", row.readSeq to row.readSeqCeiling)
        row = row.then(ActivityRowEvent.Read("100"))
        assertNull(row.readSeq)
        row = row.then(ActivityRowEvent.Read("102"))
        assertEquals("102" to null, row.readSeq to row.readSeqCeiling)
        assertEquals(0, row.then(ActivityRowEvent.Answer(answer(1, "102"))).unreadCount)
        // A second mark keeps the higher ceiling.
        val twice = row.then(ActivityRowEvent.MarkUnread).then(ActivityRowEvent.MarkUnread)
        assertEquals("102", twice.readSeqCeiling)
    }

    @Test
    fun theReadSeqSurvivesAnAnswerWithNoPosition() {
        val row = activityRowFromAnswer(answer(1, "101")).then(ActivityRowEvent.Read("101")).then(ActivityRowEvent.Answer(answer(1, null)))
        assertEquals("101" to 1, row.readSeq to row.unreadCount)
    }

    private fun ledgerRead(maxReadSeq: Long, version: Long) = ActivityLedgerReadState(maxReadSeq = maxReadSeq, readStateVersion = version)

    @Test
    fun aLedgerCursorMovedBackWithoutTheFlagIsAMarkAsUnread() {
        // slock #15307: a counted Mark as Unread on another device only moves the cursor back (no flag).
        val ledger = ActivityRowPositionLedger()
        ledger.foldLedgerRead("channel-1", ledgerRead(10L, 2L), markedUnread = false)
        assertEquals("10" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
        // The same version again folds nothing.
        ledger.foldLedgerRead("channel-1", ledgerRead(10L, 2L), markedUnread = false)
        assertEquals("10", ledger.readSeqForTest("channel-1"))
        ledger.foldLedgerRead("channel-1", ledgerRead(9L, 3L), markedUnread = false)
        assertEquals(null to "10", ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
        // A late ack of the read before the mark does not raise the read seq again.
        ledger.noteRead("channel-1", "10")
        assertNull(ledger.readSeqForTest("channel-1"))
        // A newer read past the old one reads it again.
        ledger.foldLedgerRead("channel-1", ledgerRead(12L, 4L), markedUnread = false)
        assertEquals("12" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
    }

    @Test
    fun aLedgerStateOlderThanThisDevicesReadAckIsNotAMarkAsUnread() {
        // #raft-architecture:#81: the ack (10, version 3) is not in the checkpoint; an earlier read's state (9, version 2) is.
        val ledger = ActivityRowPositionLedger()
        ledger.noteReadAck("channel-1", 10L, readStateVersion = 3L)
        ledger.foldLedgerRead("channel-1", ledgerRead(9L, 2L), markedUnread = false)
        assertEquals("10" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
        ledger.foldLedgerRead("channel-1", ledgerRead(10L, 3L), markedUnread = false)
        assertEquals("10" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
        // Newer than the ack: a cursor moved back is a Mark as Unread, as before.
        ledger.foldLedgerRead("channel-1", ledgerRead(9L, 4L), markedUnread = false)
        assertEquals(null to "10", ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))

        // The server's read state gone: its versions begin again, so a new v1 is folded.
        ledger.noteReadAck("channel-2", 4L, readStateVersion = 9L)
        ledger.forgetReadAck("channel-2")
        ledger.foldLedgerRead("channel-2", ledgerRead(6L, 1L), markedUnread = false)
        assertEquals("6", ledger.readSeqForTest("channel-2"))
    }

    @Test
    fun aMarkedLedgerStateIsAMarkAsUnreadWithNoRead() {
        val ledger = ActivityRowPositionLedger()
        ledger.foldLedgerRead("channel-1", ledgerRead(10L, 2L), markedUnread = false)
        ledger.foldLedgerRead("channel-1", ledgerRead(10L, 3L), markedUnread = true)
        assertEquals(null to "10", ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
    }

    @Test
    fun aLedgerStateGoneOrBegunAgainFromV1DropsTheReadSeq() {
        // slock #15307: access lost deletes the cursor row; the read state starts again from v1.
        val ledger = ActivityRowPositionLedger()
        ledger.foldLedgerRead("channel-1", ledgerRead(10L, 5L), markedUnread = false)
        ledger.foldLedgerRead("channel-1", null, markedUnread = false)
        assertEquals(null to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
        // The new v1 is not judged against v5.
        ledger.foldLedgerRead("channel-1", ledgerRead(3L, 1L), markedUnread = false)
        assertEquals("3", ledger.readSeqForTest("channel-1"))

        // An older version than the one folded, with no absent state seen between: the same.
        ledger.foldLedgerRead("channel-2", ledgerRead(10L, 5L), markedUnread = false)
        ledger.forgetRead("channel-2")
        ledger.foldLedgerRead("channel-2", ledgerRead(3L, 1L), markedUnread = false)
        assertEquals(null to null, ledger.readSeqForTest("channel-2") to ledger.readSeqCeilingForTest("channel-2"))
        ledger.foldLedgerRead("channel-2", ledgerRead(3L, 1L), markedUnread = false)
        assertEquals("3", ledger.readSeqForTest("channel-2"))
        // No state ever folded and none held: nothing to forget.
        ledger.noteRead("channel-3", "4")
        ledger.foldLedgerRead("channel-3", null, markedUnread = false)
        assertEquals("4", ledger.readSeqForTest("channel-3"))
    }

    @Test
    fun aFoldedReadReadsTheAppliedSeqsAtOrBelowItsCursorOnly() {
        val ledger = ActivityRowPositionLedger()
        val row = activityItem("channel-1").copy(latestActivitySeq = "10")
        var state = ledger.stateOf(row)
        for (seq in listOf("11", "12", "13")) state = state.then(ActivityRowEvent.Live(seq, counts = true, mentionsViewer = false, moves = true))
        ledger.keep("channel-1", state)
        ledger.foldLedgerRead("channel-1", ledgerRead(12L, 2L), markedUnread = false)
        assertEquals(listOf(false, false, true), ledger.keptForTest("channel-1")?.applied?.map { it.counts })
        // A rewind reads only what is at or below the new cursor (here nothing more).
        ledger.foldLedgerRead("channel-1", ledgerRead(11L, 3L), markedUnread = false)
        assertEquals(listOf(false, false, true), ledger.keptForTest("channel-1")?.applied?.map { it.counts })
        // A marked state reads nothing.
        ledger.foldLedgerRead("channel-1", ledgerRead(13L, 4L), markedUnread = true)
        assertEquals(true, ledger.keptForTest("channel-1")?.applied?.last()?.counts)
    }

    @Test
    fun noteReadAndNoteReadAckMarkAppliedSeqsReadAndRespectCeiling() {
        val ledger = ActivityRowPositionLedger()
        val row = activityItem("channel-1").copy(latestActivitySeq = "10")
        var state = ledger.stateOf(row)
        for (seq in listOf("11", "12")) {
            state = state.then(ActivityRowEvent.Live(seq, counts = true, mentionsViewer = true, moves = true))
        }
        ledger.keep("channel-1", state)

        // noteReadAck clears applied seqs <= cursor so a stale answer below them does not resurrect unread.
        ledger.noteReadAck("channel-1", 11L, readStateVersion = 2L)
        assertEquals(listOf(false, true), ledger.keptForTest("channel-1")?.applied?.map { it.counts })
        assertEquals(listOf(false, true), ledger.keptForTest("channel-1")?.applied?.map { it.mention })

        // Mark as Unread sets ceiling at 11; a late unversioned read at 11 must not clear applied seqs or raise readSeq.
        ledger.forgetRead("channel-1")
        ledger.noteRead("channel-1", "11")
        assertNull(ledger.readSeqForTest("channel-1"))
        assertEquals(listOf(false, true), ledger.keptForTest("channel-1")?.applied?.map { it.counts })

        // A read past the ceiling lifts it and clears applied seqs up to the new cursor.
        ledger.noteRead("channel-1", "12")
        assertEquals("12" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
        assertEquals(listOf(false, false), ledger.keptForTest("channel-1")?.applied?.map { it.counts })
    }

    @Test
    fun mergeAnswerDoesNotResurrectAboveEntriesAtOrBelowReadSeq() {
        // Live 101 applied above 100; answer carries readSeq=101 (or row already had readSeq=101).
        val base =
            activityRowFromAnswer(answer(0, "100"))
                .then(ActivityRowEvent.Live("101", counts = true, mentionsViewer = true))
                .then(ActivityRowEvent.Live("102", counts = true, mentionsViewer = false))
        val mergedWithAnswerReadSeq =
            base.then(
                ActivityRowEvent.Answer(
                    ActivityRowAnswer(unreadCount = 0, hasMention = false, position = "100", mentionOnly = false, readSeq = "101")
                )
            )
        assertEquals(1, mergedWithAnswerReadSeq.unreadCount, "only 102 (> readSeq 101) stays unread")
        assertEquals(false, mergedWithAnswerReadSeq.hasMention, "101's mention is covered by readSeq 101")

        // Even if readSeq was raised directly on the state without clearing applied flags, mergeAnswer enforces it.
        val withRawReadSeq = base.copy(readSeq = "101")
        val merged = withRawReadSeq.then(ActivityRowEvent.Answer(answer(0, "100")))
        assertEquals(1, merged.unreadCount)
        assertEquals(false, merged.hasMention)
    }

    @Test
    fun pendingLocalReadDefersUnflaggedRewindUntilAckResolvesVersionOrder() {
        val ledger = ActivityRowPositionLedger()
        ledger.noteRead("channel-1", "100")

        // Pre-ack: an older checkpoint (95, v1) must not false-rewind while a local read is in flight.
        val deferred = ledger.foldLedgerRead("channel-1", ledgerRead(95L, 1L), markedUnread = false, deferRewindForPendingLocalRead = true)
        assertEquals(ActivityLedgerFoldOutcome.Events(emptyList()), deferred)
        assertEquals("100" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))

        // Ack lands at (100, v3): folding the older v1 now sees v1 < v3 and ignores it.
        ledger.noteReadAck("channel-1", 100L, readStateVersion = 3L)
        val afterAckOlder = ledger.foldLedgerRead("channel-1", ledgerRead(95L, 1L), markedUnread = false)
        assertEquals(ActivityLedgerFoldOutcome.Events(emptyList()), afterAckOlder)
        assertEquals("100" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))

        // A genuinely newer remote Mark as Unread (95, v4) deferred while another read is in flight still folds once settled.
        val deferredMark = ledger.foldLedgerRead("channel-1", ledgerRead(95L, 4L), markedUnread = false, deferRewindForPendingLocalRead = true)
        assertEquals(ActivityLedgerFoldOutcome.Events(emptyList()), deferredMark)
        val settledMark = ledger.foldLedgerRead("channel-1", ledgerRead(95L, 4L), markedUnread = false, deferRewindForPendingLocalRead = false)
        assertEquals(
            ActivityLedgerFoldOutcome.Events(listOf(ActivityLedgerFoldEvent.MarkUnread, ActivityLedgerFoldEvent.Read)),
            settledMark,
        )
        assertEquals(null to "100", ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))

        // Re-reading the same message (100) at a strictly newer version (v5 > v4) lifts the v4 ceiling.
        ledger.noteReadAck("channel-1", 100L, readStateVersion = 5L)
        assertEquals("100" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
    }

    @Test
    fun noVersionReadAckConsumesPreExistingOlderCheckpointWithoutBlockingLaterRewind() {
        val ledger = ActivityRowPositionLedger()
        val olderCheckpoint = ledgerRead(95L, 1L)
        ledger.noteReadAck("channel-1", 100L, readStateVersion = null, priorLedger = olderCheckpoint)
        assertEquals("100" to null, ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))

        // Re-folding the pre-existing v1 checkpoint is a no-op (not a false rewind).
        assertEquals(
            ActivityLedgerFoldOutcome.Events(emptyList()),
            ledger.foldLedgerRead("channel-1", olderCheckpoint, markedUnread = false),
        )
        assertEquals("100", ledger.readSeqForTest("channel-1"))

        // A genuinely newer remote Mark as Unread (v2) arriving after the ack still rewinds.
        assertEquals(
            ActivityLedgerFoldOutcome.Events(listOf(ActivityLedgerFoldEvent.MarkUnread, ActivityLedgerFoldEvent.Read)),
            ledger.foldLedgerRead("channel-1", ledgerRead(90L, 2L), markedUnread = false),
        )
        assertEquals(null to "100", ledger.readSeqForTest("channel-1") to ledger.readSeqCeilingForTest("channel-1"))
    }
}
