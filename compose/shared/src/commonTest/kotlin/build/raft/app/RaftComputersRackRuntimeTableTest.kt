package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.app.data.RuntimeAccountUsageProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Computers list's runtime header and attention summary on a phone (artin, dm #213). */
class RaftComputersRackRuntimeTableTest {
    private fun columns(vararg providers: RuntimeAccountUsageProvider, other: Boolean = false) =
        RaftRackRuntimeColumns(providers.map { RaftRackUsageColumn(it, it.wire) }, if (other) listOf("opencode") else emptyList())

    @Test
    fun theHeaderStaysOnlyWhereEveryUsageColumnGetsItsFullWidth() {
        val five = columns(*RuntimeAccountUsageProvider.entries.toTypedArray(), other = true)
        // A 390dp phone (358dp inside its edges): five columns and Other would be cut to 46dp each.
        assertFalse(raftRackRuntimeTableFits(358.dp, five))
        // A tablet: 5 × 96 + 5 × 8 + 40 = 560dp.
        assertTrue(raftRackRuntimeTableFits(560.dp, five))
        assertFalse(raftRackRuntimeTableFits(559.dp, five))
        // Two runtimes fit a phone as web's table.
        assertTrue(raftRackRuntimeTableFits(358.dp, columns(RuntimeAccountUsageProvider.Claude, RuntimeAccountUsageProvider.Codex, other = true)))
        // Only Other: its marks need no header to read.
        assertTrue(raftRackRuntimeTableFits(100.dp, columns(other = true)))
    }

    @Test
    fun namedCellsFitAsManyNinetySixDpCellsAsTheLineHolds() {
        assertEquals(3, raftRackLabeledCellColumns(358.dp))
        assertEquals(3, raftRackLabeledCellColumns(328.dp))
        assertEquals(2, raftRackLabeledCellColumns(300.dp))
        assertEquals(1, raftRackLabeledCellColumns(40.dp))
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
        // A tablet-wide line at 2× still fits several.
        assertEquals(3, raftRackLabeledCellColumns(600.dp, fontScale = 2f))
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
