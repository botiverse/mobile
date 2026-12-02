package build.raft.dictation.core

import java.io.File
import kotlin.test.assertEquals
import org.junit.Test

/**
 * The vectors embedded for every target (HoltDictationVectors.kt) are the vendored resource files byte
 * for byte, at the same holt-live commit; regenerate with scripts/vendor_holt_dictation_vectors.py.
 */
class HoltDictationVectorCopyTest {
    private val dir: File =
        File(
            checkNotNull(javaClass.getResource("/holt-vectors/dictation/SOURCE_SHA")) {
                "holt-vectors/dictation/SOURCE_SHA is not on the test classpath (src/commonTest/resources)"
            }.toURI(),
        ).parentFile

    @Test
    fun theEmbeddedVectorsAreTheVendoredFiles() {
        assertEquals(File(dir, "SOURCE_SHA").readText().trim(), HOLT_DICTATION_VECTORS_SHA)
        val vendored = dir.listFiles().orEmpty().filter { it.name.endsWith(".vectors.json") }.map { it.name }.sorted()
        assertEquals(vendored, HOLT_DICTATION_VECTOR_FILES.keys.sorted())
        for (name in vendored) {
            assertEquals(File(dir, name).readText(), HOLT_DICTATION_VECTOR_FILES.getValue(name), name)
        }
    }
}
