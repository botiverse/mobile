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
 * is reported as skipped (JUnit assumption) with its reason: pending decision, or app gap
 * ([AppActivityRowKnownGaps] or the case's own `knownGaps`; a `sync_inbox_pull` / `sync_inbox_stream_only` case
 * is reported as "no app driver": the App has no inbox_row.v2 consumer yet, and
 * ActivityRowContractCaseReducerTest runs those cases through the reference reducer). A case this loader cannot read
 * fails, unless its rule is on [ActivityRowUnreadableAllowList]. Nothing passes unchecked.
 *
 * The copy lives in `src/commonTest/resources/contract-cases/activity-row/` with its `SOURCE_SHA`;
 * it is listed from the JVM classpath here because commonTest has no portable resource reader.
 * Re-vendor with `scripts/sync_slock_contract_cases.py --set activity-row`.
 */
@RunWith(Parameterized::class)
class ActivityRowContractCasesTest(private val fileId: String) {
    @Test
    fun case() {
        val text = caseFile(fileId).readText()
        val decoding = decodeActivityRowContractCase(fileId, text)
        val case =
            when (decoding) {
                is ActivityRowCaseDecoding.Unreadable -> {
                    // Never a quiet skip: only a rule on the allow-list (with its reason and follow-up) may be unreadable.
                    val allowed = activityRowUnreadableAllowance(text) ?: run {
                        report("unreadable: ${decoding.reason}", false)
                        fail("$fileId is unreadable and its rule is not on ActivityRowUnreadableAllowList: ${decoding.reason}")
                    }
                    skip("unreadable (allowed: $allowed): ${decoding.reason}")
                }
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
        val unreadable = mutableListOf<String>()
        val unplanned =
            ids.mapNotNull { id ->
                val text = ActivityRowContractCasesTest.caseFile(id).readText()
                when (val decoded = decodeActivityRowContractCase(id, text)) {
                    is ActivityRowCaseDecoding.Unreadable -> {
                        if (activityRowUnreadableAllowance(text) == null) unreadable += "$id: ${decoded.reason}"
                        null
                    }
                    is ActivityRowCaseDecoding.Decoded ->
                        id.takeIf {
                            decoded.case.status == "agreed" &&
                                !decoded.case.hasNoAppDriverYet() &&
                                ActivityRowCaseDrivers.none { driver -> driver.decline(decoded.case) == null }
                        }
                }
            }
        assertEquals(emptyList(), unreadable, "unreadable cases whose rule is not on ActivityRowUnreadableAllowList")
        assertEquals(emptyList(), unplanned, "agreed cases no app driver can run")
    }

    /** Every allow-list entry names a rule the vendored copy still has, with a reason (start empty; each entry justified). */
    @Test
    fun theUnreadableAllowListIsJustified() {
        val rules =
            ActivityRowContractCasesTest.cases().mapNotNull { activityRowCaseRawRule(ActivityRowContractCasesTest.caseFile(it).readText()) }.toSet()
        ActivityRowUnreadableAllowList.forEach { (rule, reason) ->
            assertTrue(rule in rules, "allow-listed rule '$rule' has no vendored case: drop it")
            assertTrue(reason.isNotBlank(), "allow-listed rule '$rule' needs a reason and a follow-up")
        }
    }
}

/**
 * #raft-architecture:#67: pins the read-hold and joint-row contract cases as direct pass/fail assertions.
 */
class ActivityRowReadHoldCasesTest {
    @Test
    fun theReadHoldAndJointKeepCasesPassInTheStore() {
        val ids =
            listOf(
                "local_read_hold_answer_past_shown_keeps_read_until_past_ack",
                "local_read_hold_quiet_line_recount_keeps_read",
                "joint_row_live_not_counted_keeps_message_takes_served_count",
                "joint_row_read_elsewhere_by_seq_rereads",
            )
        val failures =
            ids.flatMap { id ->
                val decoded = decodeActivityRowContractCase(id, ActivityRowContractCasesTest.caseFile(id).readText())
                val case = (decoded as? ActivityRowCaseDecoding.Decoded)?.case ?: return@flatMap listOf("$id: $decoded")
                val driver =
                    ActivityRowCaseDrivers.firstOrNull { it.decline(case) == null } ?: return@flatMap listOf("$id: no driver")
                var found: List<String> = emptyList()
                runTest { found = with(driver) { run(case) } }
                found.map { "$id: $it" }
            }
        assertEquals(emptyList(), failures)
    }
}
