package build.raft.app.data

import androidx.compose.runtime.snapshots.Snapshot
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaftDisplayPreferenceRuntimeTest {
    private class MemoryStore : SharedPreferenceStore {
        val values = mutableMapOf<String, String?>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String?) {
            values[key] = value
        }
    }

    @AfterTest
    fun reset() {
        RaftDisplayPreferenceRuntime.resetForTest(null)
    }

    @Test
    fun defaultsFollowTheWebForModelAndTheAppForEmptySections() {
        RaftDisplayPreferenceRuntime.resetForTest(MemoryStore())
        assertTrue(RaftDisplayPreferenceRuntime.showAgentModelName)
        assertEquals(RaftSidebarHideEmptySectionsDefault, RaftDisplayPreferenceRuntime.hideEmptySidebarSections)
        assertEquals(RaftCodeBlockWrapDefault, RaftDisplayPreferenceRuntime.codeBlockWrap)
        assertFalse(RaftDisplayPreferenceRuntime.codeBlockWrap)
    }

    @Test
    fun choicesAreSavedOnTheDeviceUnderTheWebKeys() {
        val store = MemoryStore()
        RaftDisplayPreferenceRuntime.resetForTest(store)
        RaftDisplayPreferenceRuntime.setShowAgentModelName(false)
        RaftDisplayPreferenceRuntime.setHideEmptySidebarSections(false)
        RaftDisplayPreferenceRuntime.setCodeBlockWrap(true)
        assertEquals("false", store.values["slock_show_agent_model_name"])
        assertEquals("false", store.values["slock:sidebarHideEmptySections"])
        assertEquals("wrap", store.values["raft_code_block_wrap"])

        // A new process reads them back.
        RaftDisplayPreferenceRuntime.resetForTest(store)
        assertFalse(RaftDisplayPreferenceRuntime.showAgentModelName)
        assertFalse(RaftDisplayPreferenceRuntime.hideEmptySidebarSections)
        assertTrue(RaftDisplayPreferenceRuntime.codeBlockWrap)

        // Switching back to scroll persists "scroll" (web codeBlockWrapPreference.ts).
        RaftDisplayPreferenceRuntime.setCodeBlockWrap(false)
        assertEquals("scroll", store.values["raft_code_block_wrap"])
        RaftDisplayPreferenceRuntime.resetForTest(store)
        assertFalse(RaftDisplayPreferenceRuntime.codeBlockWrap)
    }

    @Test
    fun parseCodeBlockWrapDefaultsToScrollForUnknownValues() {
        assertTrue(parseRaftCodeBlockWrap("wrap"))
        assertFalse(parseRaftCodeBlockWrap("scroll"))
        assertFalse(parseRaftCodeBlockWrap(null))
        assertFalse(parseRaftCodeBlockWrap(""))
        assertFalse(parseRaftCodeBlockWrap("true"))
        assertFalse(parseRaftCodeBlockWrap("WRAP"))
    }

    @Test
    fun readingDisplayPreferenceStoreCreatedAfterMutableSnapshotWasTakenNeverThrows() {
        val snapshot = Snapshot.takeMutableSnapshot()
        try {
            // Simulates cold-start off-main-thread first initialization while Recomposer holds an
            // open MutableSnapshot: backed by MutableStateFlow, reads never hit SnapshotKt.readError.
            val prefStore = RaftDisplayPreferenceStore(defaultStoreProvider = { MemoryStore() })
            prefStore.setShowAgentModelName(false)
            prefStore.setCodeBlockWrap(true)
            snapshot.enter {
                assertTrue(prefStore.showLiveAgentActivity)
                assertFalse(prefStore.showAgentModelName)
                assertTrue(prefStore.showSenderDescription)
                assertEquals(RaftSidebarHideEmptySectionsDefault, prefStore.hideEmptySidebarSections)
                assertTrue(prefStore.codeBlockWrap)
            }
        } finally {
            snapshot.dispose()
        }
    }
}
