package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Web `stuckCommandComputerHint.test.ts` (botiverse/slock #19739): who gets the old-Computer stuck hint. */
class AgentToolStuckComputerHintTest {
    @Test
    fun floorIs1770() {
        assertEquals("1.77.0", STOP_HUNG_COMMAND_MIN_COMPUTER_VERSION)
    }

    @Test
    fun computerBelowFloorGetsTheHint() {
        assertTrue(stuckStopNeedsNewerComputer(true, "1.76.1"))
        assertTrue(stuckStopNeedsNewerComputer(true, "1.76.1-rc.2"))
        assertTrue(stuckStopNeedsNewerComputer(true, "1.0.54"))
        assertTrue(stuckStopNeedsNewerComputer(true, " 1.76.9 "))
    }

    @Test
    fun atOrAboveFloorGetsNoHint() {
        assertFalse(stuckStopNeedsNewerComputer(true, "1.77.0"))
        assertFalse(stuckStopNeedsNewerComputer(true, "1.77.0-rc.1"), "every 1.77.0-* build has both fixes")
        assertFalse(stuckStopNeedsNewerComputer(true, "1.77.1"))
        assertFalse(stuckStopNeedsNewerComputer(true, "1.78.0"))
        assertFalse(stuckStopNeedsNewerComputer(true, "2.0.0"))
    }

    @Test
    fun unknownVersionOrNotAComputerGetsNoHint() {
        assertFalse(stuckStopNeedsNewerComputer(true, null))
        assertFalse(stuckStopNeedsNewerComputer(true, ""))
        assertFalse(stuckStopNeedsNewerComputer(true, "  "))
        assertFalse(stuckStopNeedsNewerComputer(true, "not-a-version"))
        assertFalse(stuckStopNeedsNewerComputer(false, "1.76.1"), "a raw daemon")
        assertFalse(stuckStopNeedsNewerComputer(null, "1.76.1"), "no machine row")
    }

    @Test
    fun shownVersionIsTrimmedWithoutBuildMetadata() {
        assertEquals("1.76.1", stuckHintComputerVersion(" 1.76.1+build.5 "))
        assertEquals("1.76.1-rc.2", stuckHintComputerVersion("1.76.1-rc.2"))
        assertEquals("", stuckHintComputerVersion(null))
    }

    @Test
    fun upgradeButtonIsNeverOfferedTwice() {
        assertTrue(stuckHintUpgradeButtonAllowed(null))
        assertTrue(stuckHintUpgradeButtonAllowed(ComputerFeatureUpgradeResolution.OpenComputer))
        assertTrue(stuckHintUpgradeButtonAllowed(ComputerFeatureUpgradeResolution.NoControl("Ada")))
        assertFalse(stuckHintUpgradeButtonAllowed(ComputerFeatureUpgradeResolution.OneClick("1.77.0")))
        assertFalse(stuckHintUpgradeButtonAllowed(ComputerFeatureUpgradeResolution.Upgrading("1.77.0")))
    }
}
