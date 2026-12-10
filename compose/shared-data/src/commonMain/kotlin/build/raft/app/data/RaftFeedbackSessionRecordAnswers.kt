package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.FeedbackReportSessionRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the agent's Computer answered about each report's session record
 * (`feedback_report:session_record`, web ReportIssueDialog + feedback/transcriptRequestState.ts),
 * by report id: true attached, false sent without one. The realtime owner publishes every accepted
 * answer; the report receipt reads the one for its report.
 *
 * Kept by report id rather than delivered as a one-shot signal, because the answer can arrive
 * before the report screen has its receipt (the server answers the request 202 and pushes the
 * answer while the ticket is still being filed). Only the last [MaxReports] reports are kept: a
 * receipt is open for one report at a time. An answer is final (web `nextTranscriptRequestState`).
 */
@RaftCoreInternalApi object RaftFeedbackSessionRecordAnswers {
    const val MaxReports = 16

    private val mutableAnswers = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    val answers: StateFlow<Map<String, Boolean>> = mutableAnswers.asStateFlow()

    /** Test-only: forget every answer so tests do not see each other's reports. */
    fun resetForTest() {
        mutableAnswers.value = emptyMap()
    }

    /** Keeps the newest [MaxReports] by relying on map insertion order (LinkedHashMap): oldest first. */
    fun publish(event: FeedbackReportSessionRecord) {
        mutableAnswers.update { current ->
            if (current[event.feedbackReportId] != null) {
                current
            } else {
                (current + (event.feedbackReportId to event.attached)).entries.toList().takeLast(MaxReports).associate { it.key to it.value }
            }
        }
    }
}

/**
 * The state the report receipt shows: the Computer's answer for [reportId] when one came (it is
 * final), else what our own request learned ([requestState]).
 */
@RaftCoreInternalApi fun agentIssueTranscriptShownState(
    requestState: AgentIssueTranscriptRequestState?,
    answers: Map<String, Boolean>,
    reportId: String,
): AgentIssueTranscriptRequestState? =
    when (answers[reportId]) {
        true -> AgentIssueTranscriptRequestState.Attached
        false -> AgentIssueTranscriptRequestState.NotAttached
        null -> requestState
    }
