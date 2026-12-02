package build.raft.designsystem

import build.raft.designsystem.components.raftSliderTicks
import build.raft.designsystem.haptics.RaftHaptics
import build.raft.designsystem.haptics.RaftStepTick
import build.raft.designsystem.haptics.RaftThresholdHaptic
import build.raft.designsystem.haptics.RaftToggleTick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

/** #467: the design system's haptics buzz only on the frame something takes effect, once per change. */
class RaftHapticGatesTest {
    private class FakeHaptics : RaftHaptics {
        val played = mutableListOf<String>()

        override fun longPress() {
            played += "longPress"
        }

        override fun threshold() {
            played += "threshold"
        }

        override fun tick() {
            played += "tick"
        }

        override fun result(success: Boolean) {
            played += "result($success)"
        }

        override fun prepare() {
            played += "prepare"
        }
    }

    @Test
    fun stepTickTicksOncePerNewStep() {
        val haptics = FakeHaptics()
        val time = TestTimeSource()
        val tick = RaftStepTick(haptics, minInterval = 25.milliseconds, timeSource = time)
        tick.sync(3)
        assertFalse(tick.step(3), "the value already shown")
        assertTrue(tick.step(4))
        time += 30.milliseconds
        assertFalse(tick.step(4), "the same step again (the caller has not caught up)")
        tick.sync(4)
        time += 30.milliseconds
        assertTrue(tick.step(5))
        assertEquals(listOf("tick", "tick"), haptics.played)
    }

    @Test
    fun stepTickNeverBuzzesFasterThanTheMinimumInterval() {
        val haptics = FakeHaptics()
        val time = TestTimeSource()
        val tick = RaftStepTick(haptics, minInterval = 25.milliseconds, timeSource = time)
        tick.sync(0)
        assertTrue(tick.step(1))
        time += 10.milliseconds
        assertFalse(tick.step(2), "a fast drag across steps does not blur into one long buzz")
        time += 20.milliseconds
        assertTrue(tick.step(3))
        assertEquals(2, haptics.played.size)
    }

    @Test
    fun stepTickIgnoresValuesTheCallerSets() {
        val haptics = FakeHaptics()
        val tick = RaftStepTick(haptics, timeSource = TestTimeSource())
        tick.sync(1)
        tick.sync(7)
        assertFalse(tick.step(7))
        assertTrue(haptics.played.isEmpty())
    }

    @Test
    fun thresholdBuzzesOnTheCrossingNotAgainUntilBackPastTheDeadZone() {
        val haptics = FakeHaptics()
        val gate = RaftThresholdHaptic(haptics, hysteresisPx = 10f)
        gate.start(0f, 100f)
        assertEquals(listOf("prepare"), haptics.played, "warmed at the start, no buzz")
        assertFalse(gate.update(60f, 100f))
        assertTrue(gate.update(101f, 100f), "the move that crosses buzzes")
        assertFalse(gate.update(150f, 100f))
        // Hovering at the threshold: back under it, but inside the dead zone, and out again.
        assertFalse(gate.update(95f, 100f))
        assertFalse(gate.update(100f, 100f))
        assertFalse(gate.update(92f, 100f))
        assertFalse(gate.update(104f, 100f))
        // Clearly back, then out again: a new crossing.
        assertFalse(gate.update(80f, 100f))
        assertTrue(gate.update(100f, 100f))
        assertEquals(listOf("prepare", "threshold", "threshold"), haptics.played)
    }

    @Test
    fun thresholdIsSilentForAGestureThatStartsPastIt() {
        val haptics = FakeHaptics()
        val gate = RaftThresholdHaptic(haptics, hysteresisPx = 10f)
        gate.start(120f, 100f)
        assertFalse(gate.update(130f, 100f))
        assertFalse(gate.update(0f, 0f), "not laid out yet")
        assertEquals(listOf("prepare"), haptics.played)
    }

    @Test
    fun toggleTicksWhenTheUserToggleShowsOnly() {
        val haptics = FakeHaptics()
        val toggle = RaftToggleTick(haptics)
        assertFalse(toggle.shown(false), "first composition")
        assertFalse(toggle.shown(true), "the caller set it")
        toggle.requested()
        assertFalse(toggle.shown(true), "the caller refused the toggle")
        assertFalse(toggle.shown(false), "a later change the caller made")
        toggle.requested()
        assertTrue(toggle.shown(true), "the knob starts to slide")
        assertEquals(listOf("tick"), haptics.played)
    }

    @Test
    fun onlySliderWithFewStepsTick() {
        assertTrue(raftSliderTicks(0, 10, 1))
        assertTrue(raftSliderTicks(0, 100, 5))
        assertFalse(raftSliderTicks(0, 100, 1), "a fine slider reads as continuous")
        assertFalse(raftSliderTicks(320, 1080, 10), "the share image width slider")
    }
}
