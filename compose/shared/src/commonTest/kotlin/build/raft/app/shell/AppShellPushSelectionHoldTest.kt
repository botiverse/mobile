package build.raft.app.shell

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * #proj-mobile:#603: Home's selection of a conversation it pushes over the shell lands once the push
 * settled; a conversation opened beside Home (wide layout) is selected at once.
 */
class AppShellPushSelectionHoldTest {
    @Test
    fun aPushedOpenIsSelectedOnlyOnceThePushSettled() = runTest {
        val settled = CompletableDeferred<Unit>()
        val hold = AppShellPushSelectionHold(backgroundScope) { settled.await() }
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true) { applied += "shell:c1" }
        // The Home row then reports the same open.
        assertTrue(hold.holdWithPush { applied += "home:c1" })
        runCurrent()
        assertEquals(emptyList(), applied, "nothing lands while the push slides in")
        assertTrue(hold.holding)

        settled.complete(Unit)
        runCurrent()
        assertEquals(listOf("shell:c1", "home:c1"), applied)
        assertFalse(hold.holding)
        assertFalse(hold.holdWithPush { applied += "late" }, "nothing is held after the settle")
    }

    @Test
    fun anOpenBesideHomeIsSelectedAtOnceEvenOnAPageStack() = runTest {
        val neverSettles = CompletableDeferred<Unit>()
        val hold = AppShellPushSelectionHold(backgroundScope) { neverSettles.await() }
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = false) { applied += "shell:c1" }
        assertFalse(hold.holdWithPush { applied += "home:c1" }, "the wide layout's row selection is not held")
        assertEquals(listOf("shell:c1"), applied)
    }

    @Test
    fun withoutAPageStackEverySelectionIsImmediate() = runTest {
        val hold = AppShellPushSelectionHold(backgroundScope, awaitPushSettled = null)
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true) { applied += "shell:c1" }
        assertFalse(hold.holdWithPush { applied += "home:c1" })
        assertEquals(listOf("shell:c1"), applied)
    }

    @Test
    fun aSecondOpenAppliesTheFirstHeldSelectionFirst() = runTest {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val waits = ArrayDeque(listOf(first, second))
        val hold = AppShellPushSelectionHold(backgroundScope) { waits.removeFirst().await() }
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true) { applied += "c1" }
        runCurrent()
        hold.select(opensWithPush = false) { applied += "c2" }
        assertEquals(listOf("c1", "c2"), applied, "selections keep their order")

        first.complete(Unit)
        runCurrent()
        assertEquals(listOf("c1", "c2"), applied, "the first open's wait ended without applying it twice")
    }
}
