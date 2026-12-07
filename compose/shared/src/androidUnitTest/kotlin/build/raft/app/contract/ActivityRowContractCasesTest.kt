package build.raft.app.contract

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Runs botiverse/slock's Activity row contract cases (#triage:#244) against the app: one JUnit case
 * per vendored file, named `<id>`. A case either runs through a driver in [ActivityRowCaseDrivers]
 * (the real SharedActivityStore with `mobile_inbox_inplace_v0` and `inbox_row_position_v1` on) and
 * passes or fails on what it asserts, or
 * is reported as skipped (JUnit assumption) with its reason: pending decision, app gap
 * ([AppActivityRowKnownGaps] or the case's own `knownGaps`), or a case this loader cannot read.
 * Nothing passes unchecked.
 *
 * The copy lives in `src/commonTest/resources/contract-cases/activity-row/` with its `SOURCE_SHA`;
 * it is listed from the JVM classpath here because commonTest has no portable resource reader.
 * Re-vendor with `scripts/sync_slock_contract_cases.py --set activity-row`.
 */
@RunWith(Parameterized::class)
class ActivityRowContractCasesTest(private val fileId: String) {
    @Test
    fun case() {
        val decoding = decodeActivityRowContractCase(fileId, caseFile(fileId).readText())
        val case =
            when (decoding) {
                is ActivityRowCaseDecoding.Unreadable -> skip("unreadable: ${decoding.reason}")
                is ActivityRowCaseDecoding.Decoded -> decoding.case
            }
        assertEquals(fileId, case.id, "id must be the file name")
        when (val plan = planActivityRowCase(case)) {
            is ActivityRowCasePlan.Misconfigured -> fail(plan.reason)
            is ActivityRowCasePlan.Skip -> skip(plan.reason + gapCheck(case, plan.driver))
            is ActivityRowCasePlan.Run -> {
                var failures: List<String> = emptyList()
                runTest { failures = with(plan.driver) { run(case) } }
                report("ran (${plan.driver.name})", failures.isEmpty())
                if (failures.isNotEmpty()) fail("${case.id} (${case.title}):\n  " + failures.joinToString("\n  "))
            }
        }
    }

    /** For a gap the app could drive: whether it still differs, so a closed gap is noticed. */
    private fun gapCheck(case: ActivityRowContractCase, driver: ActivityRowCaseDriver?): String {
        if (driver == null) return ""
        var failures: List<String> = emptyList()
        runTest { failures = with(driver) { run(case) } }
        return if (failures.isEmpty()) {
            " [${driver.name} passes it now: the gap looks closed, drop it]"
        } else {
            " [${driver.name} confirms: ${failures.joinToString("; ")}]"
        }
    }

    private fun skip(reason: String): Nothing {
        report("skipped: $reason", true)
        assumeTrue("$fileId skipped: $reason", false)
        error("unreachable")
    }

    private fun report(result: String, ok: Boolean) {
        println("ACTIVITY_ROW_CONTRACT_CASE ${if (ok) "" else "FAILED "}$fileId: $result")
    }

    companion object {
        private val root: File by lazy {
            val url =
                checkNotNull(ActivityRowContractCasesTest::class.java.getResource("/contract-cases/activity-row/SOURCE_SHA")) {
                    "contract-cases/activity-row is not on the test classpath (src/commonTest/resources)"
                }
            File(url.toURI()).parentFile
        }

        internal fun caseFile(id: String) = File(root, "cases/$id.json")

        internal fun sourceSha(): String = File(root, "SOURCE_SHA").readText().trim()

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<String> {
            val ids = root.resolve("cases").listFiles { file -> file.extension == "json" }.orEmpty().map { it.nameWithoutExtension }
            assertTrue(ids.isNotEmpty(), "no vendored activity-row contract cases under $root")
            return ids.sorted()
        }
    }
}

/** The app-side gap list and the pin stay honest as the vendored copy moves. */
class ActivityRowContractCaseListsTest {
    @Test
    fun everyVendoredCaseIsReadableAndHasADriver() {
        val ids = ActivityRowContractCasesTest.cases()
        val unplanned =
            ids.mapNotNull { id ->
                when (val decoded = decodeActivityRowContractCase(id, ActivityRowContractCasesTest.caseFile(id).readText())) {
                    is ActivityRowCaseDecoding.Unreadable -> null // reported by the case itself
                    is ActivityRowCaseDecoding.Decoded ->
                        id.takeIf {
                            decoded.case.status == "agreed" &&
                                ActivityRowCaseDrivers.none { driver -> driver.decline(decoded.case) == null }
                        }
                }
            }
        assertEquals(emptyList(), unplanned, "agreed cases no app driver can run")
    }

    @Test
    fun foldReadAndAppliedLiveSeqsMatchesFoldReadsAppliedSeqsCandidate() {
        val fileId = "fold_read_and_applied_live_seqs"
        val decoded = decodeActivityRowContractCase(fileId, ActivityRowContractCasesTest.caseFile(fileId).readText())
        val case =
            when (decoded) {
                is ActivityRowCaseDecoding.Decoded -> decoded.case
                is ActivityRowCaseDecoding.Unreadable -> fail("$fileId unreadable: ${decoded.reason}")
            }
        assertEquals("read_state_fold", case.rule)
        val (checkpoints, expect) =
            if (case.status == "agreed") {
                case.checkpoints to checkNotNull(case.expect) { "$fileId agreed without expect" }
            } else {
                val candidate =
                    checkNotNull(case.decision?.candidates?.firstOrNull { it.id == "fold-reads-applied-seqs" }) {
                        "$fileId missing fold-reads-applied-seqs candidate"
                    }
                candidate.checkpoints to candidate.expect
            }
        var failures: List<String> = emptyList()
        runTest { failures = runReadStateFoldCase(case, checkpoints, expect) }
        assertEquals(
            emptyList(),
            failures,
            "$fileId against fold-reads-applied-seqs:\n  " + failures.joinToString("\n  "),
        )
    }
}
