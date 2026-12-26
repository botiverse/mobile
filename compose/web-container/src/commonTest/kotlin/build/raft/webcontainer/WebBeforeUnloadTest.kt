package build.raft.webcontainer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebBeforeUnloadTest {
    @Test
    fun decodeWebBeforeUnloadResultHandlesEngineFormatsAndFailsOpen() {
        assertTrue(decodeWebBeforeUnloadResult("1"))
        assertTrue(decodeWebBeforeUnloadResult("\"1\""))
        assertTrue(decodeWebBeforeUnloadResult("  \"1\" \n"))

        assertFalse(decodeWebBeforeUnloadResult("0"))
        assertFalse(decodeWebBeforeUnloadResult("\"0\""))
        assertFalse(decodeWebBeforeUnloadResult(null))
        assertFalse(decodeWebBeforeUnloadResult(""))
        assertFalse(decodeWebBeforeUnloadResult("null"))
        assertFalse(decodeWebBeforeUnloadResult("undefined"))
        assertFalse(decodeWebBeforeUnloadResult("true"))
        assertFalse(decodeWebBeforeUnloadResult("error"))
    }

    @Test
    fun checkTokenSettlesStrictlyOnce() {
        val outcomes = mutableListOf<Boolean>()
        val check = WebBeforeUnloadCheck { outcomes += it }

        assertFalse(check.isSettled)
        assertTrue(check.settle(true))
        assertTrue(check.isSettled)
        assertFalse(check.settle(false))
        assertFalse(check.settle(true))
        assertEquals(listOf(true), outcomes)
    }

    @Test
    fun controllerNeverQueuesCheckBeforeUnloadWhenUnboundAndDispatchesOnceWhenBound() {
        val controller = WebContainerController()
        val unboundOutcomes = mutableListOf<Boolean>()
        val unboundCheck = WebBeforeUnloadCheck { unboundOutcomes += it }

        // Unbound controller rejects check without queuing for later bind (no ABA replay).
        assertFalse(controller.checkBeforeUnload(unboundCheck))
        assertFalse(unboundCheck.isSettled)

        val dispatched = mutableListOf<WebContainerCommand>()
        val owner = Any()
        controller.bindDispatcher(owner) { dispatched += it }
        assertTrue(dispatched.isEmpty())

        val boundOutcomes = mutableListOf<Boolean>()
        val boundCheck = WebBeforeUnloadCheck { boundOutcomes += it }
        assertTrue(controller.checkBeforeUnload(boundCheck))
        assertEquals(1, dispatched.size)
        val cmd = dispatched.single() as WebContainerCommand.CheckBeforeUnload
        cmd.check.settle(true)
        assertEquals(listOf(true), boundOutcomes)
    }

    @Test
    fun scriptUsesStandardBeforeUnloadEventWithoutRaftProprietaryApi() {
        assertTrue(WEB_BEFORE_UNLOAD_CHECK_SCRIPT.contains("BeforeUnloadEvent"))
        assertTrue(WEB_BEFORE_UNLOAD_CHECK_SCRIPT.contains("beforeunload"))
        assertTrue(WEB_BEFORE_UNLOAD_CHECK_SCRIPT.contains("defaultPrevented"))
        assertTrue(WEB_BEFORE_UNLOAD_CHECK_SCRIPT.contains("returnValue"))
        assertFalse(WEB_BEFORE_UNLOAD_CHECK_SCRIPT.contains("RaftHost"))
        assertFalse(WEB_BEFORE_UNLOAD_CHECK_SCRIPT.contains("raftBridge"))
    }
}
