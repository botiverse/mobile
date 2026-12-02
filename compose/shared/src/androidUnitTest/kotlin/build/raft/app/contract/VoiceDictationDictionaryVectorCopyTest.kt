package build.raft.app.contract

import java.io.File
import kotlin.test.assertEquals
import org.junit.Test

/**
 * The vectors embedded for every target ([VOICE_DICTATION_DICTIONARY_VECTORS_JSON]) are the vendored
 * resource file byte for byte, at the same slock commit.
 */
class VoiceDictationDictionaryVectorCopyTest {
    private fun resource(name: String): String {
        val url =
            checkNotNull(javaClass.getResource("/contract-cases/voice-dictation-dictionary/$name")) {
                "contract-cases/voice-dictation-dictionary/$name is not on the test classpath (src/commonTest/resources)"
            }
        return File(url.toURI()).readText()
    }

    @Test
    fun theEmbeddedVectorsAreTheVendoredFile() {
        assertEquals(resource("voiceDictationDictionaryDiff.vectors.json"), VOICE_DICTATION_DICTIONARY_VECTORS_JSON)
        assertEquals(resource("SOURCE_SHA").trim(), VOICE_DICTATION_DICTIONARY_VECTORS_SHA)
    }
}
