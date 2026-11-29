package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RaftRuntimeMarksTest {
    @Test
    fun piSdkResolvesToThePlainPiBrandMark() {
        assertEquals("pi", RaftRuntimeMarks.markId("pi-sdk"))
        assertEquals("pi", RaftRuntimeMarks.markId(" pi-sdk "))
        assertEquals("pi", RaftRuntimeMarks.markId("pi"))
        assertEquals("pi", RaftRuntimeMarks.markId("builtin"))

        val piSpec = assertNotNull(RaftRuntimeMarks.spec("pi"))
        assertEquals(piSpec, RaftRuntimeMarks.spec("pi-sdk"))
        assertNotNull(RaftRuntimeMarks.vector("pi-sdk"))

        assertEquals("kimi", RaftRuntimeMarks.markId("kimi-sdk"))
        assertEquals("kimi", RaftRuntimeMarks.markId("kimi"))
        assertNull(RaftRuntimeMarks.markId("unknown-runtime"))
        assertNull(RaftRuntimeMarks.vector("unknown-runtime"))
    }
}
