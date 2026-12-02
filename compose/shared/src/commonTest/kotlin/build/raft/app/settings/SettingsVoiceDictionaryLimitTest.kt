package build.raft.app.settings

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A full personal dictionary refuses new terms locally but lets an existing one be re-added (casing update). */
class SettingsVoiceDictionaryLimitTest {
    private val full = listOf("ScopeDB", "Soniox")

    @Test
    fun aFullDictionaryRefusesOnlyANewTerm() {
        assertTrue(voiceDictionaryAddBlockedByLimit("Deepgram", full, maxEntries = 2))
        assertFalse(voiceDictionaryAddBlockedByLimit("scopedb", full, maxEntries = 2), "an existing term (normalized) updates its casing")
        assertFalse(voiceDictionaryAddBlockedByLimit("SONIOX", full, maxEntries = 2))
        assertFalse(voiceDictionaryAddBlockedByLimit("Deepgram", full, maxEntries = 3), "not full")
    }
}
