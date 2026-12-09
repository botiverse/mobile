package build.raft.app.shell

import build.raft.app.nav.RaftStackRootPushOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * #proj-mobile:#603: Home's selection of a conversation it pushes over the shell lands once the push
 * settled; a conversation opened beside Home (wide layout) is selected at once; an undone push, a
 * server switch or a cancel drops it.
 */
class AppShellPushSelectionHoldTest {
    @Test
    fun aPushedOpenIsSelectedOnlyOnceThePushSettled() = runTest {
        val settled = CompletableDeferred<RaftStackRootPushOutcome>()
        val hold = AppShellPushSelectionHold(backgroundScope, { settled.await() })
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true, conversationId = "c1") { applied += "shell:c1" }
        // The Home row then reports the same open.
        assertTrue(hold.holdWithPush { applied += "home:c1" })
        runCurrent()
        assertEquals(emptyList(), applied, "nothing lands while the push slides in")
        assertTrue(hold.holding)
        assertEquals("c1", hold.heldConversationId)

        settled.complete(RaftStackRootPushOutcome.Settled)
        runCurrent()
        assertEquals(listOf("shell:c1", "home:c1"), applied)
        assertFalse(hold.holding)
        assertNull(hold.heldConversationId)
        assertFalse(hold.holdWithPush { applied += "late" }, "nothing is held after the settle")
    }

    @Test
    fun anUndonePushDropsTheSelectionAndReturnsToTheShell() = runTest {
        val outcome = CompletableDeferred<RaftStackRootPushOutcome>()
        var returned = 0
        val hold = AppShellPushSelectionHold(backgroundScope, { outcome.await() }, onPushUndone = { returned++ })
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true, conversationId = "c1") { applied += "shell:c1" }
        assertTrue(hold.holdWithPush { applied += "home:c1" })
        outcome.complete(RaftStackRootPushOutcome.Undone)
        runCurrent()

        assertEquals(emptyList(), applied, "an undone push selects nothing")
        assertEquals(1, returned, "the shell's return selection runs instead")
        assertFalse(hold.holding)
        assertNull(hold.heldConversationId)
    }

    @Test
    fun aCancelDropsTheHeldSelection() = runTest {
        val outcome = CompletableDeferred<RaftStackRootPushOutcome>()
        var returned = 0
        val hold = AppShellPushSelectionHold(backgroundScope, { outcome.await() }, onPushUndone = { returned++ })
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true, conversationId = "c1", serverId = "a") { applied += "c1" }
        runCurrent()
        hold.cancel("server_switch")
        outcome.complete(RaftStackRootPushOutcome.Settled)
        runCurrent()

        assertEquals(emptyList(), applied)
        assertEquals(0, returned)
        assertFalse(hold.holding)
        assertNull(hold.heldConversationId)
    }

    @Test
    fun aServerChangedDuringThePushDropsTheSelection() = runTest {
        val outcome = CompletableDeferred<RaftStackRootPushOutcome>()
        var server = "a"
        val hold = AppShellPushSelectionHold(backgroundScope, { outcome.await() }, currentServerId = { server })
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true, conversationId = "c1", serverId = "a") { applied += "c1" }
        runCurrent()
        server = "b"
        outcome.complete(RaftStackRootPushOutcome.Settled)
        runCurrent()

        assertEquals(emptyList(), applied, "server a's conversation is not selected on server b")
    }

    @Test
    fun anOpenBesideHomeIsSelectedAtOnceEvenOnAPageStack() = runTest {
        val neverSettles = CompletableDeferred<RaftStackRootPushOutcome>()
        val hold = AppShellPushSelectionHold(backgroundScope, { neverSettles.await() })
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = false) { applied += "shell:c1" }
        assertFalse(hold.holdWithPush { applied += "home:c1" }, "the wide layout's row selection is not held")
        assertEquals(listOf("shell:c1"), applied)
    }

    @Test
    fun withoutAPageStackEverySelectionIsImmediate() = runTest {
        val hold = AppShellPushSelectionHold(backgroundScope, awaitPushSettled = null)
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true, conversationId = "c1") { applied += "shell:c1" }
        assertFalse(hold.holdWithPush { applied += "home:c1" })
        assertEquals(listOf("shell:c1"), applied)
        assertNull(hold.heldConversationId)
    }

    @Test
    fun aSecondOpenAppliesTheFirstHeldSelectionFirst() = runTest {
        val first = CompletableDeferred<RaftStackRootPushOutcome>()
        val second = CompletableDeferred<RaftStackRootPushOutcome>()
        val waits = ArrayDeque(listOf(first, second))
        val hold = AppShellPushSelectionHold(backgroundScope, { waits.removeFirst().await() })
        val applied = mutableListOf<String>()

        hold.select(opensWithPush = true) { applied += "c1" }
        runCurrent()
        hold.select(opensWithPush = false) { applied += "c2" }
        assertEquals(listOf("c1", "c2"), applied, "selections keep their order")

        first.complete(RaftStackRootPushOutcome.Settled)
        runCurrent()
        assertEquals(listOf("c1", "c2"), applied, "the first open's wait ended without applying it twice")
    }
}
