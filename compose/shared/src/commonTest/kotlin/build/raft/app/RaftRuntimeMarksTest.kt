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
        assertEquals("pi", RaftRuntimeMarks.markId("PI-SDK"))
        assertNull(RaftRuntimeMarks.markId("unknown-runtime"))
        assertNull(RaftRuntimeMarks.vector("unknown-runtime"))
    }

    @Test
    fun markGroupKeyCollapsesSameBrandAndPreservesDistinctUnknownRuntimes() {
        assertEquals("pi", RaftRuntimeMarks.markGroupKey("pi"))
        assertEquals("pi", RaftRuntimeMarks.markGroupKey("pi-sdk"))
        assertEquals("pi", RaftRuntimeMarks.markGroupKey("builtin"))
        assertEquals("kimi", RaftRuntimeMarks.markGroupKey("kimi"))
        assertEquals("kimi", RaftRuntimeMarks.markGroupKey("kimi-sdk"))
        assertEquals("custom-alpha", RaftRuntimeMarks.markGroupKey(" custom-alpha "))
        assertEquals("custom-beta", RaftRuntimeMarks.markGroupKey("Custom-Beta"))
    }
}
