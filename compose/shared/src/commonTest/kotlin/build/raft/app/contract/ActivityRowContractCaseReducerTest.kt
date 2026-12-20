package build.raft.app.contract

import build.raft.app.data.ActivityRowAnswer
import build.raft.app.data.ActivityRowEvent
import build.raft.app.data.ActivityRowRereadReason
import build.raft.app.data.activityRowFromAnswer
import build.raft.app.data.compareActivityRowSeq
import build.raft.app.data.reduceActivityRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every vendored Activity row contract case (#triage:#244) through the app's pure port of the shared
 * rule ([runActivityRowCaseOnReducer]): a plain commonTest, so it runs on Android and iOS alike. The
 * cases come from [ActivityRowVendoredCases], generated at build time from the vendored copy in
 * `src/commonTest/resources/contract-cases/activity-row/` (`:shared:generateActivityRowContractCases`).
 *
 * The reducer has no known gaps: every agreed case must hold. The `sync_inbox_pull` / `sync_inbox_stream_only`
 * cases run through [reduceInboxRowsPullReference], the test-only port of slock's session reducer
 * ([runActivityRowSessionCaseOnReference]); their `knownGaps: app` (no app driver until the stage-3 consumer) are
 * counted and reported, not failed. Only a pending product decision (no agreed expectation) is skipped. A case this
 * loader cannot read FAILS the suite unless its rule is on [ActivityRowUnreadableAllowList] (slock README
 * "Versioning": a re-sync brought something the loader has to learn).
 */
class ActivityRowContractCaseReducerTest {
    @Test
    fun everyAgreedCaseHoldsForTheReducer() {
        val files = ActivityRowVendoredCases.files
        assertTrue(files.isNotEmpty(), "no vendored activity-row contract cases")
        val failures = mutableListOf<String>()
        var ran = 0
        var sessionRan = 0
        var sessionPassed = 0
        var sessionAppGap = 0
        files.forEach { (fileId, text) ->
            val case =
                when (val decoded = decodeActivityRowContractCase(fileId, text)) {
                    is ActivityRowCaseDecoding.Unreadable -> {
                        val allowed = activityRowUnreadableAllowance(text)
                        if (allowed == null) {
                            report(fileId, "FAILED: unreadable: ${decoded.reason}")
                            failures += "$fileId: unreadable and its rule is not on ActivityRowUnreadableAllowList: ${decoded.reason}"
                        } else {
                            report(fileId, "skipped: unreadable (allowed: $allowed): ${decoded.reason}")
                        }
                        return@forEach
                    }
                    is ActivityRowCaseDecoding.Decoded -> decoded.case
                }
            if (case.id != fileId) failures += "$fileId: id '${case.id}' must be the file name"
            if (case.status != "agreed") {
                report(fileId, "skipped: ${case.status}: ${case.decision?.question}")
                return@forEach
            }
            if (case.rule == "joint_live") {
                report(fileId, "skipped: joint_live is the store's live keep, not the position reducer (driven by ActivityRowContractCasesTest)")
                return@forEach
            }
            if (case.rule == "read_state_fold") {
                report(fileId, "skipped: read_state_fold is each client's fold (driven by ActivityRowContractCasesTest)")
                return@forEach
            }
            ran++
            val session = case.rule in ActivityRowSessionRules
            val driver = if (session) "reference reducer" else "reducer"
            val mismatches = runActivityRowCaseOnReducer(case)
            if (session) {
                sessionRan++
                if (mismatches.isEmpty()) sessionPassed++
                if (case.knownGaps.any { it.client == "app" }) sessionAppGap++
            }
            val appGap = if (session && case.knownGaps.any { it.client == "app" }) "; app: known gap, no app driver" else ""
            report(fileId, (if (mismatches.isEmpty()) "ran ($driver)" else "FAILED ($driver)") + appGap)
            if (mismatches.isNotEmpty()) failures += "${case.id} (${case.title}):\n    " + mismatches.joinToString("\n    ")
        }
        println("ACTIVITY_ROW_REDUCER_CONTRACT ${ActivityRowVendoredCases.SOURCE_SHA}: ran $ran of ${files.size}, ${failures.size} failed")
        println(
            "ACTIVITY_ROW_SESSION_CONTRACT ${ActivityRowVendoredCases.SOURCE_SHA}: $sessionRan sync_inbox_pull/sync_inbox_stream_only cases ran " +
                "through the reference reducer, $sessionPassed passed, $sessionAppGap app known-gap (no app driver)"
        )
        if (failures.isNotEmpty()) fail("activity-row cases the reducer does not hold:\n  " + failures.joinToString("\n  "))
        assertTrue(ran > 0, "no agreed case ran")
        assertTrue(sessionRan > 0, "no sync_inbox_pull / sync_inbox_stream_only case ran through the reference reducer")
    }

    @Test
    fun nonCanonicalSeqsFailClosed() {
        // Not in the cases (their schema rejects such seqs); web: activityRowFromAnswer / compareActivityRowSeq.
        assertNull(activityRowFromAnswer(ActivityRowAnswer(1, false, "0101", false)).position, "a non-canonical position is no position")
        assertFailsWith<IllegalArgumentException> { compareActivityRowSeq("1", "-1") }
        val row = activityRowFromAnswer(ActivityRowAnswer(0, false, "99", false))
        val live = reduceActivityRow(row, ActivityRowEvent.Live("1e3", counts = true, mentionsViewer = false))
        assertEquals(ActivityRowRereadReason.Unjudged, live.rereadReason)
        assertEquals(row, live.row, "an unjudged live seq changes nothing")
        val answer = reduceActivityRow(row, ActivityRowEvent.Answer(ActivityRowAnswer(2, false, "x", false)))
        assertNull(answer.row.position, "an answer without a canonical position takes no live patches")
        assertEquals(2, answer.row.unreadCount)
    }

    private fun report(fileId: String, result: String) {
        println("ACTIVITY_ROW_REDUCER_CONTRACT_CASE $fileId: $result")
    }
}
