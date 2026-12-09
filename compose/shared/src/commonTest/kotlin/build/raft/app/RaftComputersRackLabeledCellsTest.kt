package build.raft.app

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Computers list's named runtime cells and attention summary (artin, dm #213). */
class RaftComputersRackLabeledCellsTest {
    @Test
    fun namedCellsFitAsManyNinetySixDpCellsAsTheLineHolds() {
        assertEquals(3, raftRackLabeledCellColumns(358.dp))
        assertEquals(3, raftRackLabeledCellColumns(328.dp))
        assertEquals(2, raftRackLabeledCellColumns(300.dp))
        assertEquals(1, raftRackLabeledCellColumns(40.dp))
        // A 1000dp window (936dp inside its edges): nine a line, so a computer's six runtimes sit in one row.
        assertEquals(9, raftRackLabeledCellColumns(936.dp))
    }

    @Test
    fun aLargerSystemFontWidensTheNamedCells() {
        // A 390dp phone at the default size keeps three a line; "Antigravity" and "Fable · 40%" at 1.3× and up need two.
        assertEquals(3, raftRackLabeledCellColumns(358.dp, fontScale = 1f))
        assertEquals(2, raftRackLabeledCellColumns(358.dp, fontScale = 1.3f))
        assertEquals(2, raftRackLabeledCellColumns(358.dp, fontScale = 1.5f))
        assertEquals(1, raftRackLabeledCellColumns(358.dp, fontScale = 2f))
        // A smaller font never packs more than the 96dp cells hold.
        assertEquals(3, raftRackLabeledCellColumns(358.dp, fontScale = 0.85f))
        // A wide window at 2× still fits several.
        assertEquals(4, raftRackLabeledCellColumns(936.dp, fontScale = 2f))
    }

    @Test
    fun besideThePhoneCountsTheSummaryDropsItsComputersNeedAttentionLine() {
        val many = RaftComputersAttentionSummaryModel(RaftComputersAttentionHeadline.MultipleComputers(21), waitingAgents = 0, waitingReset = null)
        assertNull(raftComputersAttentionSummaryBesideCounts(many))
        val manyAndWaiting = many.copy(waitingAgents = 2)
        assertEquals(manyAndWaiting.copy(headline = null), raftComputersAttentionSummaryBesideCounts(manyAndWaiting))
        val items = RaftComputersAttentionSummaryModel(RaftComputersAttentionHeadline.Items(emptyList()), waitingAgents = 0, waitingReset = null)
        assertEquals(items, raftComputersAttentionSummaryBesideCounts(items))
    }
}
