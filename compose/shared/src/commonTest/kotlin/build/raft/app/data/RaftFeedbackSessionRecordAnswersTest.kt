package build.raft.app.data

import build.raft.app.model.FeedbackReportSessionRecord
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The report receipt says what the agent's Computer answered about the session record (web
 * ReportIssueDialog, feedback/transcriptRequestState.ts): the answer for its own report replaces
 * the request state, even when it came before the receipt opened, and it is final.
 */
class RaftFeedbackSessionRecordAnswersTest {
    @Test
    fun theComputersAnswerForThisReportReplacesTheRequestState() {
        val reportId = "answers-test-report-a"
        // Pushed before the receipt exists (the server answers the request 202 first).
        RaftFeedbackSessionRecordAnswers.publish(FeedbackReportSessionRecord(reportId, attached = false))
        RaftFeedbackSessionRecordAnswers.publish(FeedbackReportSessionRecord("answers-test-other", attached = true))
        val answers = RaftFeedbackSessionRecordAnswers.answers.value

        assertEquals(
            AgentIssueTranscriptRequestState.NotAttached,
            agentIssueTranscriptShownState(AgentIssueTranscriptRequestState.Requested, answers, reportId),
        )
        // Another report's answer says nothing about this one.
        assertEquals(
            AgentIssueTranscriptRequestState.RequestUnconfirmed,
            agentIssueTranscriptShownState(AgentIssueTranscriptRequestState.RequestUnconfirmed, answers, "answers-test-no-answer"),
        )
        // Final: a second push for the same report does not change it.
        RaftFeedbackSessionRecordAnswers.publish(FeedbackReportSessionRecord(reportId, attached = true))
        assertEquals(
            AgentIssueTranscriptRequestState.NotAttached,
            agentIssueTranscriptShownState(
                AgentIssueTranscriptRequestState.Requested,
                RaftFeedbackSessionRecordAnswers.answers.value,
                reportId,
            ),
        )
        assertEquals(
            AgentIssueTranscriptRequestState.Attached,
            agentIssueTranscriptShownState(null, RaftFeedbackSessionRecordAnswers.answers.value, "answers-test-other"),
        )
    }
}
