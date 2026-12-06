package build.raft.designsystem

import build.raft.designsystem.motion.RaftForegroundGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The reduced-motion observer is registered only while a screen is started (mobile #6502). */
class RaftForegroundGateTest {
    private val events = mutableListOf<String>()
    private val gate = RaftForegroundGate(onForeground = { events += "fg" }, onBackground = { events += "bg" })

    @Test
    fun startsInBackgroundWithoutCallbacks() {
        assertFalse(gate.isForeground)
        assertEquals(emptyList(), events)
    }

    @Test
    fun foregroundOnFirstStartBackgroundOnLastStop() {
        val a = Any()
        val b = Any()
        gate.onStarted(a)
        gate.onStarted(b)
        gate.onStopped(a, isChangingConfigurations = false)
        assertTrue(gate.isForeground)
        gate.onStopped(b, isChangingConfigurations = false)
        assertFalse(gate.isForeground)
        assertEquals(listOf("fg", "bg"), events)
    }

    @Test
    fun returningToForegroundFiresAgain() {
        val a = Any()
        gate.onStarted(a)
        gate.onStopped(a, isChangingConfigurations = false)
        gate.onStarted(a)
        assertEquals(listOf("fg", "bg", "fg"), events)
    }

    @Test
    fun duplicateStartAndUnknownStopAreIgnored() {
        val a = Any()
        gate.onStarted(a)
        gate.onStarted(a)
        gate.onStopped(Any(), isChangingConfigurations = false)
        assertTrue(gate.isForeground)
        gate.onStopped(a, isChangingConfigurations = false)
        assertEquals(listOf("fg", "bg"), events)
    }

    @Test
    fun configurationChangeStaysInForeground() {
        val old = Any()
        val recreated = Any()
        gate.onStarted(old)
        gate.onStopped(old, isChangingConfigurations = true)
        assertTrue(gate.isForeground)
        gate.onStarted(recreated)
        gate.onStopped(recreated, isChangingConfigurations = false)
        assertEquals(listOf("fg", "bg"), events)
    }
}
