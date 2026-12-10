package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftVideoPlaybackSpeedTest {
    @Test
    fun speedOptionsGoFrom0_5xTo3xWithLabels() {
        assertEquals(listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f), RaftVideoPlaybackSpeedOptions)
        assertEquals(
            listOf("0.5x", "1x", "1.25x", "1.5x", "2x", "3x"),
            RaftVideoPlaybackSpeedOptions.map { raftVideoSpeedLabel(it) },
        )
        assertEquals("1x", raftVideoSpeedLabel(Float.NaN))
        assertEquals("0.25x", raftVideoSpeedLabel(0.1f))
    }

    @Test
    fun longPressPlaysAtLeast2xAndNeverSlowsAFasterPick() {
        assertEquals(2.0f, raftVideoLongPressTargetRate(0.5f))
        assertEquals(2.0f, raftVideoLongPressTargetRate(1.0f))
        assertEquals(2.0f, raftVideoLongPressTargetRate(1.5f))
        assertEquals(2.0f, raftVideoLongPressTargetRate(2.0f))
        assertEquals(3.0f, raftVideoLongPressTargetRate(3.0f))
        assertEquals(2.0f, raftVideoLongPressTargetRate(Float.POSITIVE_INFINITY))
    }

    @Test
    fun slideStepsThroughTheSlideRatesFromTheHoldRate() {
        assertEquals(listOf(1.5f, 2.0f, 3.0f), RaftVideoLongPressSlideRates)
        // From 2x: a full step either way, clamped at the ends.
        assertEquals(2.0f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = 0f, stepPx = 100f))
        assertEquals(2.0f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = 99f, stepPx = 100f))
        assertEquals(2.0f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = -99f, stepPx = 100f))
        assertEquals(3.0f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = 100f, stepPx = 100f))
        assertEquals(3.0f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = 1_000f, stepPx = 100f))
        assertEquals(1.5f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = -100f, stepPx = 100f))
        assertEquals(1.5f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = -1_000f, stepPx = 100f))
        // A 3x pick holds at 3x and slides down from there.
        assertEquals(3.0f, raftVideoLongPressSlideRate(startRate = 3.0f, dragDeltaPx = 0f, stepPx = 100f))
        assertEquals(2.0f, raftVideoLongPressSlideRate(startRate = 3.0f, dragDeltaPx = -100f, stepPx = 100f))
        // Invalid travel keeps the start.
        assertEquals(2.0f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = Float.NaN, stepPx = 100f))
        assertEquals(2.0f, raftVideoLongPressSlideRate(startRate = 2.0f, dragDeltaPx = 500f, stepPx = 0f))
    }

    @Test
    fun speedMemoryKeepsThePickAcrossRecompositionAndWake() {
        val memory = RaftVideoSpeedMemory()
        // First player: the host's 1x applies once.
        assertEquals(1.0f, memory.rateForHost(1.0f))
        assertNull(memory.rateForHost(1.0f), "an unchanged host rate on recomposition must not undo a pick")

        memory.remember(2.0f)
        assertNull(memory.rateForHost(1.0f))
        assertEquals(2.0f, memory.pickedRate)

        // Dormant eviction, then wake: the fresh player gets the pick back, not the host's 1x.
        memory.resetHostRate()
        assertEquals(2.0f, memory.rateForHost(1.0f))
        assertNull(memory.rateForHost(1.0f))

        // A host that changes its rate wins over the pick.
        assertEquals(1.5f, memory.rateForHost(1.5f))
        assertNull(memory.pickedRate)
        memory.resetHostRate()
        assertEquals(1.5f, memory.rateForHost(1.5f))
    }

    @Test
    fun speedMemoryIgnoresInvalidPicks() {
        val memory = RaftVideoSpeedMemory()
        memory.remember(0f)
        memory.remember(Float.NaN)
        memory.remember(-1f)
        assertNull(memory.pickedRate)
        memory.remember(3.0f)
        assertEquals(3.0f, memory.pickedRate)
    }

    @Test
    fun badgeTextFallsBackToTheBareSpeedLabel() {
        val texts = mapOf(2.0f to "2x speed", 3.0f to "3x speed")
        assertEquals("2x speed", raftVideoSpeedBadgeText(texts, 2.0f))
        assertEquals("3x speed", raftVideoSpeedBadgeText(texts, 3.004f))
        assertEquals("1.5x", raftVideoSpeedBadgeText(texts, 1.5f))
    }

    @Test
    fun holdPlaysAt2xAndRestoresTheSessionSpeed() {
        val hold = RaftVideoHoldSpeed()
        assertNull(hold.end(), "no hold, nothing to restore")
        assertEquals(2.0f, hold.begin(1.25f))
        assertTrue(hold.holding)
        assertNull(hold.begin(1.25f), "a second begin while holding changes nothing")
        assertEquals(1.25f, hold.end())
        assertFalse(hold.holding)
        assertNull(hold.end())
        // A picked speed faster than 2x is kept while holding.
        assertEquals(3.0f, hold.begin(3.0f))
        assertEquals(3.0f, hold.end())
    }

    @Test
    fun speedPickedWhileHoldingEndsTheHoldAndWinsAfterRelease() {
        val hold = RaftVideoHoldSpeed()
        hold.begin(1.0f)
        assertTrue(hold.pick(1.5f), "a pick during a hold ends it (the 2x pill goes away)")
        assertFalse(hold.holding)
        assertEquals(1.5f, hold.baseRate)
        // The finger lifts afterwards: nothing to restore, the picked 1.5x keeps playing.
        assertNull(hold.end())
        assertEquals(1.5f, hold.baseRate)
        // A pick with no hold on reports no hold ended.
        assertFalse(hold.pick(2.0f))
        assertEquals(2.0f, hold.begin(2.0f))
        assertEquals(2.0f, hold.end())
    }
}
