package build.raft.app.data

import java.io.File
import kotlin.test.assertEquals
import org.junit.Test

/**
 * Verifies the embedded golden vectors ([SAVED_MESSAGE_SYNC_VECTORS_JSON]) match the vendored
 * resource file byte for byte at the same slock commit (`SOURCE_SHA`).
 */
class SavedMessageSyncVectorCopyTest {
    private fun resource(name: String): String {
        val url =
            checkNotNull(javaClass.getResource("/contract-cases/saved-message-sync/$name")) {
                "contract-cases/saved-message-sync/$name is not on the test classpath (src/commonTest/resources)"
            }
        return File(url.toURI()).readText()
    }

    @Test
    fun embeddedVectorsMatchVendoredResourceFile() {
        assertEquals(resource("savedMessageSync.vectors.json"), SAVED_MESSAGE_SYNC_VECTORS_JSON)
        assertEquals(resource("SOURCE_SHA").trim(), SAVED_MESSAGE_SYNC_VECTORS_SHA)
    }
}
