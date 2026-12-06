package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Web `rack/rackUsageLines.ts` (botiverse/slock #14650, #14662, read at 9d710a10a). */
class RaftRackUsageLinesMemoryTest {
    @Test
    fun eachLineRemembersItsOwnShapeOnThisDevice() {
        val prefs = SyncTestPreferences()
        val memory = RaftRackUsageLinesMemory(prefs)
        assertFalse(memory.twoLines("server-1", "m1", RuntimeAccountUsageProvider.Claude), "never seen: one line")

        memory.remember("server-1", "m1", RuntimeAccountUsageProvider.Claude, twoLines = true)
        memory.remember("server-1", "m1", RuntimeAccountUsageProvider.Codex, twoLines = false)

        assertTrue(memory.twoLines("server-1", "m1", RuntimeAccountUsageProvider.Claude))
        assertFalse(memory.twoLines("server-1", "m1", RuntimeAccountUsageProvider.Codex))
        assertFalse(memory.twoLines("server-2", "m1", RuntimeAccountUsageProvider.Claude), "another server's computer")
        assertEquals("2", prefs.values["computers:rackUsageLines:server-1:m1:claude"])
        // A new answer with no model line shrinks it again; a new tab or app start reads the same.
        memory.remember("server-1", "m1", RuntimeAccountUsageProvider.Claude, twoLines = false)
        assertFalse(RaftRackUsageLinesMemory(prefs).twoLines("server-1", "m1", RuntimeAccountUsageProvider.Claude))
    }

    @Test
    fun cachedReadsAndUnchangedWritesAvoidRedundantStoreIo() {
        var reads = 0
        var writes = 0
        val delegate = SyncTestPreferences()
        val countingStore =
            object : SharedPreferenceStore by delegate {
                override fun getString(key: String): String? {
                    reads += 1
                    return delegate.getString(key)
                }

                override fun putString(key: String, value: String?) {
                    writes += 1
                    delegate.putString(key, value)
                }
            }
        val memory = RaftRackUsageLinesMemory(countingStore)
        memory.remember("server-1", "m1", RuntimeAccountUsageProvider.Claude, twoLines = true)
        assertEquals(1, reads)
        assertEquals(1, writes)

        // Repeated reads and unchanged remembers hit the in-memory cache with zero store I/O.
        assertTrue(memory.twoLines("server-1", "m1", RuntimeAccountUsageProvider.Claude))
        assertTrue(memory.twoLines("server-1", "m1", RuntimeAccountUsageProvider.Claude))
        memory.remember("server-1", "m1", RuntimeAccountUsageProvider.Claude, twoLines = true)
        assertEquals(1, reads)
        assertEquals(1, writes)
    }
}
