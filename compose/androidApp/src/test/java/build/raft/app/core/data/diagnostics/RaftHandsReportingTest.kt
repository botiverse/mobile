package build.raft.app.core.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RaftHandsReportingTest {
    private val legacy = "b4".repeat(32)
    private val rotated = "5f".repeat(32)
    private val official = "$legacy, ${rotated.uppercase()}"

    private fun reason(baseUrl: String = "https://hands.example", signers: String = official, installed: () -> Set<String>) =
        handsReportingBlockedReason(baseUrl, signers, installed)

    @Test
    fun buildWithoutAnAddressDoesNotReport() {
        assertEquals("no_hands_address", reason(baseUrl = "") { setOf(legacy) })
    }

    @Test
    fun everyOfficialSignerReports() {
        assertNull(reason { setOf(legacy) })
        assertNull(reason { setOf(rotated) })
    }

    @Test
    fun repackagedApkDoesNotReport() {
        assertEquals("unofficial_signer", reason { setOf("00".repeat(32)) })
    }

    @Test
    fun buildWithoutASignerListIsNotChecked() {
        assertNull(reason(signers = "") { error("must not be read") })
    }

    @Test
    fun unreadableSignerStillReports() {
        assertNull(reason { error("package manager died") })
        assertNull(reason { emptySet() })
    }
}
