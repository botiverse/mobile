package build.raft.messagesync.core

import java.io.File
import kotlin.test.assertEquals
import org.junit.Test

/**
 * Verifies byte-for-byte parity between the language-agnostic JSON vector resource files in
 * `src/commonTest/resources/message-sync-vectors/` and the embedded copy in `MessageSyncVectors.kt`
 * that runs on both Android host JVM and iOS Simulator.
 */
class MessageSyncVectorCopyTest {
    private val dir: File =
        File(
            checkNotNull(javaClass.getResource("/message-sync-vectors/message-sync-phase1b.vectors.json")) {
                "message-sync-vectors/message-sync-phase1b.vectors.json is not on the test classpath"
            }.toURI(),
        ).parentFile

    @Test
    fun embeddedVectorsMatchResourceFilesByteForByte() {
        val resourceFiles = dir.listFiles().orEmpty().filter { it.name.endsWith(".vectors.json") }.map { it.name }.sorted()
        assertEquals(resourceFiles, MESSAGE_SYNC_VECTOR_FILES.keys.sorted())
        for (name in resourceFiles) {
            assertEquals(File(dir, name).readText(), MESSAGE_SYNC_VECTOR_FILES.getValue(name), name)
        }
    }
}
