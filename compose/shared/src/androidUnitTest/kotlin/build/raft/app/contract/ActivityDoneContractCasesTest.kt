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
 * Runs botiverse/slock's Activity Done contract cases (Sync Core 1A, #raft-architecture:#60) against
 * the app: one JUnit case per vendored file, named `<id>`. Each case runs through a driver in
 * [ActivityDoneCaseDrivers] against real mobile production code (`SharedActivityStore`,
 * `RealInboxRepository`, `RealConversationRepository`, `RaftSyncChangesStoreRouter`,
 * `ActivityDoneFrontierHold`), or is reported as skipped (JUnit assumption) with its reason: pending
 * decision, app gap, or a case this loader cannot read. Nothing passes unchecked.
 *
 * The copy lives in `src/commonTest/resources/contract-cases/activity-done/` with its `SOURCE_SHA`;
 * re-vendor with `scripts/sync_slock_contract_cases.py --set activity-done`.
 */
@RunWith(Parameterized::class)
class ActivityDoneContractCasesTest(private val fileId: String) {
    @Test
    fun case() {
        val decoding = decodeActivityDoneContractCase(fileId, caseFile(fileId).readText())
        val case =
            when (decoding) {
                is ActivityDoneCaseDecoding.Unreadable -> skip("unreadable: ${decoding.reason}")
                is ActivityDoneCaseDecoding.Decoded -> decoding.case
            }
        assertEquals(fileId, case.id, "id must be the file name")
        when (val plan = planActivityDoneCase(case)) {
            is ActivityDoneCasePlan.Misconfigured -> fail(plan.reason)
            is ActivityDoneCasePlan.Skip -> skip(plan.reason + gapCheck(case, plan.driver))
            is ActivityDoneCasePlan.Run -> {
                var failures: List<String> = emptyList()
                runTest { failures = with(plan.driver) { run(case) } }
                report("ran (${plan.driver.name})", failures.isEmpty())
                if (failures.isNotEmpty()) fail("${case.id} (${case.title}):\n  " + failures.joinToString("\n  "))
            }
        }
    }

    private fun gapCheck(case: ActivityDoneContractCase, driver: ActivityDoneCaseDriver?): String {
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
        println("ACTIVITY_DONE_CONTRACT_CASE ${if (ok) "" else "FAILED "}$fileId: $result")
    }

    companion object {
        private val root: File by lazy {
            val url =
                checkNotNull(ActivityDoneContractCasesTest::class.java.getResource("/contract-cases/activity-done/SOURCE_SHA")) {
                    "contract-cases/activity-done is not on the test classpath (src/commonTest/resources)"
                }
            File(url.toURI()).parentFile
        }

        internal fun caseFile(id: String) = File(root, "cases/$id.json")

        internal fun sourceSha(): String = File(root, "SOURCE_SHA").readText().trim()

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<String> {
            val ids = root.resolve("cases").listFiles { file -> file.extension == "json" }.orEmpty().map { it.nameWithoutExtension }
            assertTrue(ids.isNotEmpty(), "no vendored activity-done contract cases under $root")
            return ids.sorted()
        }
    }
}

/** Ensures every vendored agreed Activity Done case is readable and has an app driver. */
class ActivityDoneContractCaseListsTest {
    @Test
    fun everyVendoredCaseIsReadableAndHasADriver() {
        val ids = ActivityDoneContractCasesTest.cases()
        val unreadable = mutableListOf<String>()
        val unplanned = mutableListOf<String>()
        ids.forEach { id ->
            when (val decoded = decodeActivityDoneContractCase(id, ActivityDoneContractCasesTest.caseFile(id).readText())) {
                is ActivityDoneCaseDecoding.Unreadable -> unreadable += "$id: ${decoded.reason}"
                is ActivityDoneCaseDecoding.Decoded -> {
                    if (
                        decoded.case.status == "agreed" &&
                        ActivityDoneCaseDrivers.none { driver -> driver.decline(decoded.case) == null }
                    ) {
                        unplanned += id
                    }
                }
            }
        }
        assertEquals(emptyList(), unreadable, "vendored cases this loader could not decode")
        assertEquals(emptyList(), unplanned, "agreed cases no app driver can run")
    }
}

/**
 * #raft-architecture:#67: runs the joint remote_done case as a hard pass/fail assertion even while
 * the vendored slock JSON still carries an app knownGap until slock drops it.
 */
class ActivityDoneJointRowCasesTest {
    @Test
    fun remoteDoneJointRowCasePassesInTheStore() {
        val id = "remote_done_cannot_tell_joint_row"
        val decoded = decodeActivityDoneContractCase(id, ActivityDoneContractCasesTest.caseFile(id).readText())
        val case = (decoded as? ActivityDoneCaseDecoding.Decoded)?.case ?: fail("$id: $decoded")
        val driver = ActivityDoneCaseDrivers.firstOrNull { it.decline(case) == null } ?: fail("$id: no driver")
        var failures: List<String> = emptyList()
        runTest { failures = with(driver) { run(case) } }
        assertEquals(emptyList(), failures)
    }
}
