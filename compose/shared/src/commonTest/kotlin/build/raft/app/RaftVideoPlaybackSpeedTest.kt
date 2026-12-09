package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
}
