package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.thread.ACTION_CARD_QUESTION_ANSWERED_AT_TAG
import build.raft.app.thread.ACTION_CARD_QUESTION_ANSWERS_TAG
import build.raft.app.thread.ACTION_CARD_QUESTION_ANSWER_LABEL_TAG
import build.raft.app.thread.ACTION_CARD_QUESTION_REASON_TAG
import build.raft.app.thread.ACTION_CARD_QUESTION_RECORD_LINE_TAG
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.actionCardSpecToRender
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Shape B question card frame behavior (botiverse/slock #17489, #17710, raft-design questions.md +
 * cards-in-messages.md): title is the question, description replaces the For row, reason renders
 * as a plain muted note (no quote bar and no "Reason" label), answered cards with server `summary`
 * fold by default with no ✓ or arrow and time kept visible, and expanding shows the answers
 * followed by `Answered · <time>` without duplicating `summary`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadActionCardQuestionFrameUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val meiId = "11111111-1111-4111-8111-111111111111"
    private val adaId = "22222222-2222-4222-8222-222222222222"
    private val scoutId = "33333333-3333-4333-8333-333333333333"
    private val nowMillis = 1_794_218_580_000L
    private val expiresAt = "2026-11-16T10:03:00.000Z"

    private val names =
        ThreadActionCardNameLookup { kind, id ->
            when {
                kind == ThreadActionCardEntityKind.Human && id == meiId -> "Mei Lin"
                kind == ThreadActionCardEntityKind.Human && id == adaId -> "Ada"
                kind == ThreadActionCardEntityKind.Agent && id == scoutId -> "Scout"
                else -> null
            }
        }

    private fun raw(text: String) = """{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"$text"}}"""

    private val windowDescription = "All times are UTC; the deploy takes about forty minutes and pauses writes for five."

    /** [description]: slock #17686's answered card keeps it as the body's first row (`d_window`), under the title. */
    private fun singleAnsweredJson(answer: String = "Tue 10:00", reason: String? = "Before I schedule it.", description: String? = null): String {
        val reasonElements =
            if (reason != null) {
                ""","reason":{"type":"Stack","props":{"role":"reason"},"children":["reasonLabel","reasonText"]},
                   "reasonLabel":{"type":"Text","props":{"text":{"key":"actionCard.reason","text":{"en":"Reason"}},"tone":"muted"}},
                   "reasonText":{"type":"Text","props":{"text":"$reason"}}"""
            } else {
                ""
            }
        val first = if (description != null) "\"d_window\"," else ""
        val rootChildren = if (reason != null) """[$first"properties","reason"]""" else """[$first"properties"]"""
        val descriptionElement = if (description != null) """"d_window":{"type":"Text","props":{"text":"$description","tone":"muted","mono":false}},""" else ""
        return """
        {"catalog":"action-card.v1","icon":"message",
         "title":${raw("Which window?")},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":$rootChildren},
           $descriptionElement"properties":{"type":"Stack","props":{},"children":["for"]},
           "for":{"type":"Field","props":{"label":{"key":"actionCard.question.for","text":{"en":"For"}},"value":[{"kind":"user","id":"$meiId","fallback":"mei"}]}}$reasonElements}},
         "result":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["summary"]},
           "summary":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredLine","text":{"en":"{user} answered {answer}"},"params":{"user":{"kind":"user","id":"$meiId","fallback":"mei"},"answer":"$answer"}}}}}}}
        """.trimIndent()
    }

    /** [description]: slock #17686's answered card keeps it in its question's Stack (`d_window`), between the question and its answer. */
    private fun manyAnsweredJson(description: String? = null): String =
        """
        {"catalog":"action-card.v1","icon":"message",
         "title":{"key":"actionCard.question.titleMany.other","text":{"en":"{agent} has {count} questions"},"params":{"agent":{"kind":"agent","id":"$scoutId","fallback":"scout"},"count":2}},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["properties","reason"]},
           "properties":{"type":"Stack","props":{},"children":["for"]},
           "for":{"type":"Field","props":{"label":{"key":"actionCard.question.for","text":{"en":"For"}},"value":[{"kind":"user","id":"$meiId","fallback":"mei"}]}},
           "reason":{"type":"Stack","props":{"role":"reason"},"children":["reasonLabel","reasonText"]},
           "reasonLabel":{"type":"Text","props":{"text":{"key":"actionCard.reason","text":{"en":"Reason"}},"tone":"muted"}},
           "reasonText":{"type":"Text","props":{"text":"Before I schedule it."}}}},
         "result":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["summary","a_window","a_notes"]},
           "summary":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredMore","text":{"en":"{user} answered {answer} +{count}"},"params":{"user":{"kind":"user","id":"$meiId","fallback":"mei"},"answer":"Tue 10:00","count":1}}}},
           "a_window":{"type":"Stack","props":{},"children":["q_window",${if (description != null) "\"d_window\"," else ""}"a_window-0"]},
           ${if (description != null) """"d_window":{"type":"Text","props":{"text":"$description","tone":"muted","mono":false}},""" else ""}
           "q_window":{"type":"Text","props":{"text":"Which window?"}},
           "a_window-0":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredLine","text":{"en":"{user} answered {answer}"},"params":{"user":{"kind":"user","id":"$meiId","fallback":"mei"},"answer":"Tue 10:00"}}}},
           "a_notes":{"type":"Stack","props":{},"children":["q_notes","a_notes-0"]},
           "q_notes":{"type":"Text","props":{"text":"Anything else?"}},
           "a_notes-0":{"type":"Text","props":{"text":{"key":"actionCard.question.wroteLine","text":{"en":"{user} wrote: {text}"},"params":{"user":{"kind":"user","id":"$meiId","fallback":"mei"},"text":"Use the company card."}}}}}}}
        """.trimIndent()

    private fun waitingSlimWithReasonJson(): String =
        """
        {"catalog":"action-card.v1","icon":"message",
         "title":${raw("Which window?")},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["properties","reason","actions"]},
           "properties":{"type":"Stack","props":{},"children":["for"]},
           "for":{"type":"Field","props":{"label":{"key":"actionCard.question.for","text":{"en":"For"}},"value":[{"kind":"user","id":"$meiId","fallback":"mei"}]}},
           "reason":{"type":"Stack","props":{"role":"reason"},"children":["reasonLabel","reasonText"]},
           "reasonLabel":{"type":"Text","props":{"text":{"key":"actionCard.reason","text":{"en":"Reason"}},"tone":"muted"}},
           "reasonText":{"type":"Text","props":{"text":"Before I schedule it."}},
           "actions":{"type":"Stack","props":{"direction":"row","wrap":true,"role":"actions"},"children":["answer"]},
           "answer":{"type":"Button","props":{"label":{"key":"actionCard.question.answer.one","text":{"en":"Answer Question"}},"emphasis":"primary","action":{"kind":"open_form","form":"answers"}}}}},
         "forms":{"answers":{"title":{"key":"actionCard.question.form.title.one","text":{"en":"Answer Question"}},
           "submitLabel":{"key":"actionCard.question.form.submit","text":{"en":"Answer"}},"placement":"inline",
           "description":{"key":"actionCard.question.form.visibility","text":{"en":"{agent} sees your answers."},"params":{"agent":{"kind":"agent","id":"$scoutId","fallback":"scout"}}},
           "fields":[{"type":"Choice","name":"window","label":${raw("Which window?")},"required":true,"multiple":true,
             "options":[{"value":"tue","label":${raw("Tue 10:00")}},{"value":"wed","label":${raw("Wed 15:00")}}]}]}}}
        """.trimIndent()

    private fun ComposeUiTest.renderQuestionCard(
        card: ThreadActionCard,
        viewerId: String = adaId,
        executedTimeLabel: String? = "09:44",
        blockedReason: ThreadActionCardBlockedReason? = null,
        width: Dp = 390.dp,
    ) {
        val spec = assertNotNull(card.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES))
        val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = raftEpochDayForDate(2026, 11, 9), nowEpochMillis = nowMillis)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalThreadActionCardSpecHost provides
                        ThreadActionCardSpecHost(
                            viewerUserId = viewerId,
                            evaluateCardAccess = { blockedReason },
                        ),
                    LocalThreadActionCardNames provides names,
                    LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                ) {
                    Box(Modifier.width(width)) {
                        ThreadActionCardSpecView(
                            messageId = "m-q-frame",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = executedTimeLabel,
                            askerName = "Scout",
                            onAction = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun waitingSlimCardShowsQuestionTitleDescriptionAndPlainReasonWithoutForOrReasonLabel() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                presentationCardJson = waitingSlimWithReasonJson(),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
            )
        renderQuestionCard(card, viewerId = meiId, executedTimeLabel = null)

        onNodeWithText("Which window?").assertExists()
        onNodeWithText("Scout is asking you · 7 days left").assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_REASON_TAG).assertTextContains("Before I schedule it.")
        onNodeWithText("For").assertDoesNotExist()
        onNodeWithText("Reason").assertDoesNotExist()
    }

    @Test
    fun waitingSlimCardForSomeoneElseShowsWaitingOnHeaderStaysOpenAndShowsOnlyTimeLeft() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                presentationCardJson = waitingSlimWithReasonJson(),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = null)

        // Header shows the neutral "Waiting"; "Waiting on Mei Lin to answer" is the last row, where the buttons
        // were (design B, #proj-raft-ui:#337); no redundant "Waiting for Mei Lin" under the title (#17527).
        onNodeWithText("Waiting").assertExists()
        onNodeWithText("Waiting\u00A0on Mei Lin to\u00A0answer").assertExists()
        onAllNodesWithText("View only").assertCountEquals(0)
        onNodeWithText("7 days left").assertExists()
        onAllNodesWithText("Waiting for Mei Lin", substring = true).assertCountEquals(0)
        // Stays open by default with disabled options and no action button.
        onNodeWithTag(ACTION_CARD_QUESTION_REASON_TAG).assertTextContains("Before I schedule it.")
        onNodeWithText("Tue 10:00").assertExists().assertIsNotEnabled()
        onAllNodesWithText("Answer Question").assertCountEquals(0)
        // Collapse toggle collapses and re-expands the open waiting card.
        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_REASON_TAG).assertDoesNotExist()
        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_REASON_TAG).assertTextContains("Before I schedule it.")
    }

    @Test
    fun waitingSlimCardBlockedByNotMemberFoldsAsViewOnly() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                presentationCardJson = waitingSlimWithReasonJson(),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
            )
        renderQuestionCard(
            card,
            viewerId = adaId,
            executedTimeLabel = null,
            blockedReason = ThreadActionCardBlockedReason.NotMember("general"),
        )

        onNodeWithText("View only").assertExists()
        onAllNodesWithText("Waiting\u00A0on Mei Lin to\u00A0answer").assertCountEquals(0)
        onNodeWithTag(ACTION_CARD_QUESTION_REASON_TAG).assertDoesNotExist()
        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_REASON_TAG).assertTextContains("Before I schedule it.")
    }

    @Test
    fun blockedButtonRowQuestionCardFallsBackToSlimFrameWithoutShowingForRow() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "prepared",
                presentationCardJson = ActionCardSpecFixtures.questionCardJson(),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("single", 3)),
            )
        renderQuestionCard(
            card,
            viewerId = adaId,
            executedTimeLabel = null,
            blockedReason = ThreadActionCardBlockedReason.Guest,
        )

        onNodeWithText("How should I go about them?").assertExists()
        onNodeWithText("For").assertDoesNotExist()
    }

    @Test
    fun singleQuestionAnsweredCardFoldsToRecordLineAndExpandsWithoutDuplicatingSummary() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredJson(),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
                executedByUserName = "Mei Lin",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44")

        // Folded by default: Done tag, server record line + time in header, body hidden.
        onNodeWithText("Which window?").assertExists()
        onNodeWithText("Done").assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG)
            .assertTextContains("Mei Lin answered Tue 10:00", substring = true)
            .assertTextContains("09:44", substring = true)
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERS_TAG).assertDoesNotExist()
        onNodeWithText("For").assertDoesNotExist()

        // Expand: record line leaves header (no bare time under title); body shows reason, answer once, then "Answered · 09:44" after answers.
        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG).assertDoesNotExist()
        onNodeWithText("09:44").assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_REASON_TAG).assertTextContains("Before I schedule it.")
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERS_TAG).assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERED_AT_TAG).assertTextContains("Answered · 09:44")
        val answersBounds = onNodeWithTag(ACTION_CARD_QUESTION_ANSWERS_TAG).fetchSemanticsNode().boundsInRoot
        val answeredAtBounds = onNodeWithTag(ACTION_CARD_QUESTION_ANSWERED_AT_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(answersBounds.bottom <= answeredAtBounds.top, "Answered time line follows the answers")
        onAllNodesWithText("Mei Lin answered Tue 10:00").assertCountEquals(1)
        onNodeWithText("For").assertDoesNotExist()
        onNodeWithText("Reason").assertDoesNotExist()
    }

    @Test
    fun singleQuestionAnsweredCardWithoutTimeOmitsAnsweredAtLineWhenOpen() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredJson(),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
                executedByUserName = "Mei Lin",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = null)

        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG).assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERS_TAG).assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERED_AT_TAG).assertDoesNotExist()
    }

    @Test
    fun multiQuestionAnsweredCardFoldsToSummaryAndExpandsToQuestionAnswerPairsWithoutDuplicateSummary() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = manyAnsweredJson(),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("single", 2), ThreadActionCardQuestion("text", 0)),
                executedByUserName = "Mei Lin",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44")

        // Folded: title from server ("Scout has 2 questions"), summary with "+1" + time.
        onNodeWithText("Scout has 2 questions").assertExists()
        onNodeWithText("Done").assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG)
            .assertTextContains("Mei Lin answered Tue 10:00 +1", substring = true)
            .assertTextContains("09:44", substring = true)
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERS_TAG).assertDoesNotExist()

        // Expanded: summary ("+1") is dropped, each question label pairs with its answer.
        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG).assertDoesNotExist()
        onNodeWithText("Mei Lin answered Tue 10:00 +1", substring = true).assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERS_TAG).assertExists()
        onNodeWithText("09:44").assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERED_AT_TAG).assertTextContains("Answered · 09:44")
        val answersBounds = onNodeWithTag(ACTION_CARD_QUESTION_ANSWERS_TAG).fetchSemanticsNode().boundsInRoot
        val answeredAtBounds = onNodeWithTag(ACTION_CARD_QUESTION_ANSWERED_AT_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(answersBounds.bottom <= answeredAtBounds.top, "Answered time line follows the answers")
        onAllNodesWithTag(ACTION_CARD_QUESTION_ANSWER_LABEL_TAG).assertCountEquals(2)
        onNodeWithText("Which window?").assertExists()
        onNodeWithText("Mei Lin answered Tue 10:00").assertExists()
        onNodeWithText("Anything else?").assertExists()
        onNodeWithText("Mei Lin wrote: Use the company card.").assertExists()
        onAllNodesWithText("Which window?").assertCountEquals(1)
        onNodeWithText("For").assertDoesNotExist()
    }

    /** raft-design #1549: answered, one question's description stays under the title (in the body), out of the folded record line. */
    @Test
    fun singleQuestionAnsweredCardKeepsItsDescriptionAboveTheAnswerOnceOpen() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredJson(description = windowDescription),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
                executedByUserName = "Mei Lin",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44")
        // Folded: the record line alone.
        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG).assertTextContains("Mei Lin answered Tue 10:00", substring = true)
        onNodeWithText(windowDescription, useUnmergedTree = true).assertDoesNotExist()

        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onAllNodesWithText(windowDescription, useUnmergedTree = true).assertCountEquals(1)
        val description = onNodeWithText(windowDescription, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val answer = onNodeWithText("Mei Lin answered Tue 10:00", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(description.bottom <= answer.top, "the description is above the answer")
    }

    /** raft-design #1549: answered, each question's description stays under its question, over what was answered. */
    @Test
    fun multiQuestionAnsweredCardKeepsEachDescriptionBetweenItsQuestionAndAnswer() = runRobolectricComposeUiTest {
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = manyAnsweredJson(description = windowDescription),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("single", 2), ThreadActionCardQuestion("text", 0)),
                executedByUserName = "Mei Lin",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44")
        onNodeWithText(windowDescription, useUnmergedTree = true).assertDoesNotExist()

        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onAllNodesWithText(windowDescription, useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithTag(ACTION_CARD_QUESTION_ANSWER_LABEL_TAG).assertCountEquals(2)
        val question = onNodeWithText("Which window?", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val description = onNodeWithText(windowDescription, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val answer = onNodeWithText("Mei Lin answered Tue 10:00", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(question.bottom <= description.top, "the description is under its question")
        assertTrue(description.bottom <= answer.top, "the description is above the answer")
    }

    @Test
    fun longRecordLineClampsToTwoLinesWhileKeepingTimeVisible() = runRobolectricComposeUiTest {
        val longAnswer = "SGD 289.98/month with quarterly billing and annual rollover credit across all teams"
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredJson(answer = longAnswer, reason = null),
                expiresAt = expiresAt,
                questionAddresseeUserId = meiId,
                questionAddresseeHandle = "mei",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
                executedByUserName = "Mei Lin",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44", width = 320.dp)

        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG)
            .assertTextContains("09:44", substring = true)
    }

    private fun AnnotatedString.semiboldRuns(): List<String> =
        spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { text.substring(it.start, it.end) }

    private fun singleAnsweredFromServerJson(
        remiId: String = "44444444-4444-4444-8444-444444444444",
        summaryMsgJson: String,
    ): String =
        """
        {"catalog":"action-card.v1","icon":"message",
         "title":${raw("Which window?")},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["properties"]},
           "properties":{"type":"Stack","props":{},"children":["for"]},
           "for":{"type":"Field","props":{"label":{"key":"actionCard.question.for","text":{"en":"For"}},"value":[{"kind":"user","id":"$remiId","fallback":"remi"}]}}}},
         "result":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["summary"]},
           "summary":{"type":"Text","props":{"text":$summaryMsgJson}}}}}
        """.trimIndent()

    /** slock #19400 / #triage:#906: single-question card answered from another server shows "<name> · from <server>" with only the option bold. */
    @Test
    fun singleQuestionAnsweredFromAnotherServerShowsServerNamePlainAndOnlyOptionBold() = runRobolectricComposeUiTest {
        val remiId = "44444444-4444-4444-8444-444444444444"
        val summaryMsg =
            """{"key":"actionCard.question.answeredLineFrom","text":{"en":"{user} · from {server} answered {answer}"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"server":"Lumen Labs","answer":"Tue 10:00"}}"""
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredFromServerJson(remiId = remiId, summaryMsgJson = summaryMsg),
                expiresAt = expiresAt,
                questionAddresseeUserId = remiId,
                questionAddresseeHandle = "remi",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
                executedByUserId = remiId,
                executedByUserName = "Rémi",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44")

        val recordText =
            assertNotNull(
                onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.singleOrNull(),
            )
        assertTrue(recordText.text.startsWith("remi · from Lumen Labs answered Tue 10:00"), recordText.text)
        assertTrue("09:44" in recordText.text, recordText.text)
        assertEquals(listOf("Tue 10:00"), recordText.semiboldRuns(), "only the option is semibold; user and server stay plain")

        // Open card shows the record line once, followed by Answered · 09:44.
        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG).assertDoesNotExist()
        onAllNodesWithText("remi · from Lumen Labs answered Tue 10:00").assertCountEquals(1)
        val openAnswer =
            assertNotNull(
                onNodeWithText("remi · from Lumen Labs answered Tue 10:00")
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.singleOrNull(),
            )
        assertEquals(listOf("Tue 10:00"), openAnswer.semiboldRuns())
        onNodeWithTag(ACTION_CARD_QUESTION_ANSWERED_AT_TAG).assertTextContains("Answered · 09:44")
    }

    /** slock #19400 / #triage:#906: multi-question card shows answeredMoreFrom on folded record line and plain lines when open. */
    @Test
    fun multiQuestionAnsweredFromAnotherServerShowsFromServerOnlyOnRecordLine() = runRobolectricComposeUiTest {
        val remiId = "44444444-4444-4444-8444-444444444444"
        val json =
            """
            {"catalog":"action-card.v1","icon":"message",
             "title":{"key":"actionCard.question.titleMany.other","text":{"en":"{agent} has {count} questions"},"params":{"agent":{"kind":"agent","id":"$scoutId","fallback":"scout"},"count":2}},
             "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}},
             "result":{"root":"root","elements":{
               "root":{"type":"Stack","props":{},"children":["summary","a_window","a_notes"]},
               "summary":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredMoreFrom","text":{"en":"{user} · from {server} answered {answer} +{count}"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"server":"Lumen Labs","answer":"Tue 10:00","count":1}}}},
               "a_window":{"type":"Stack","props":{},"children":["q_window","a_window-0"]},
               "q_window":{"type":"Text","props":{"text":"Which window?"}},
               "a_window-0":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredLine","text":{"en":"{user} answered {answer}"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"answer":"Tue 10:00"}}}},
               "a_notes":{"type":"Stack","props":{},"children":["q_notes","a_notes-0"]},
               "q_notes":{"type":"Text","props":{"text":"Anything else?"}},
               "a_notes-0":{"type":"Text","props":{"text":{"key":"actionCard.question.wroteLine","text":{"en":"{user} wrote: {text}"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"text":"Use the company card."}}}}}}}
            """.trimIndent()
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = json,
                expiresAt = expiresAt,
                questionAddresseeUserId = remiId,
                questionAddresseeHandle = "remi",
                questions = listOf(ThreadActionCardQuestion("single", 2), ThreadActionCardQuestion("text", 0)),
                executedByUserId = remiId,
                executedByUserName = "Rémi",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44")

        val recordText =
            assertNotNull(
                onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.singleOrNull(),
            )
        assertTrue(recordText.text.startsWith("remi · from Lumen Labs answered Tue 10:00 +1"), recordText.text)
        assertEquals(listOf("Tue 10:00"), recordText.semiboldRuns())

        onNodeWithContentDescription("Show or hide details").performClick()
        waitForIdle()
        onNodeWithText("remi · from Lumen Labs", substring = true).assertDoesNotExist()
        onNodeWithText("remi answered Tue 10:00").assertExists()
        onNodeWithText("remi wrote: Use the company card.").assertExists()
    }

    /** slock #19400: wroteLineFrom and skippedLineFrom render all-plain with no bold spans. */
    @Test
    fun wroteLineFromAndSkippedLineFromRenderAllPlainOnRecordLine() = runRobolectricComposeUiTest {
        val remiId = "44444444-4444-4444-8444-444444444444"
        val wroteMsg =
            """{"key":"actionCard.question.wroteLineFrom","text":{"en":"{user} · from {server} wrote: {text}"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"server":"Lumen Labs","text":"Fri"}}"""
        val wroteCard =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredFromServerJson(remiId = remiId, summaryMsgJson = wroteMsg),
                expiresAt = expiresAt,
                questionAddresseeUserId = remiId,
                questionAddresseeHandle = "remi",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
                executedByUserId = remiId,
                executedByUserName = "Rémi",
            )
        renderQuestionCard(wroteCard, viewerId = adaId, executedTimeLabel = "09:44")
        val wroteText =
            assertNotNull(
                onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.singleOrNull(),
            )
        assertTrue(wroteText.text.startsWith("remi · from Lumen Labs wrote: Fri"), wroteText.text)
        assertTrue(wroteText.semiboldRuns().isEmpty(), "wroteLineFrom has no semibold spans")
    }

    @Test
    fun skippedLineFromRendersAllPlainOnRecordLine() = runRobolectricComposeUiTest {
        val remiId = "44444444-4444-4444-8444-444444444444"
        val skippedMsg =
            """{"key":"actionCard.question.skippedLineFrom","text":{"en":"{user} · from {server} didn't answer"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"server":"Lumen Labs"}}"""
        val skippedCard =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredFromServerJson(remiId = remiId, summaryMsgJson = skippedMsg),
                expiresAt = expiresAt,
                questionAddresseeUserId = remiId,
                questionAddresseeHandle = "remi",
                questions = listOf(ThreadActionCardQuestion("multiple", 2)),
                executedByUserId = remiId,
                executedByUserName = "Rémi",
            )
        renderQuestionCard(skippedCard, viewerId = adaId, executedTimeLabel = "09:44")
        val skippedText =
            assertNotNull(
                onNodeWithTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.singleOrNull(),
            )
        assertTrue(skippedText.text.startsWith("remi · from Lumen Labs didn't answer"), skippedText.text)
        assertTrue(skippedText.semiboldRuns().isEmpty(), "skippedLineFrom has no semibold spans")
    }

    /** slock #19400: Shape C (ButtonRow) answered from another server renders the server record line with only the option bold. */
    @Test
    fun buttonRowAnsweredFromAnotherServerShowsServerNamePlainAndOnlyOptionBold() = runRobolectricComposeUiTest {
        val remiId = "44444444-4444-4444-8444-444444444444"
        val summaryMsg =
            """{"key":"actionCard.question.answeredLineFrom","text":{"en":"{user} · from {server} answered {answer}"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"server":"Lumen Labs","answer":"Tue 10:00"}}"""
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredFromServerJson(remiId = remiId, summaryMsgJson = summaryMsg),
                expiresAt = expiresAt,
                questionAddresseeUserId = remiId,
                questionAddresseeHandle = "remi",
                questions = listOf(ThreadActionCardQuestion("single", 2, widestOptionColumns = 10)),
                executedByUserId = remiId,
                executedByUserName = "Rémi",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = "09:44")

        val statusText =
            assertNotNull(
                onNodeWithText("remi · from Lumen Labs answered Tue 10:00")
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.singleOrNull(),
            )
        assertEquals("remi · from Lumen Labs answered Tue 10:00", statusText.text)
        assertEquals(listOf("Tue 10:00"), statusText.semiboldRuns())
    }

    /** slock #19400: a >80-code-point {server} param clips to 79 code points + "…" in rendered UI. */
    @Test
    fun longServerNameClipsTo80CodePointsOnAnsweredQuestionLine() = runRobolectricComposeUiTest {
        val remiId = "44444444-4444-4444-8444-444444444444"
        val longServer = "s".repeat(120)
        val summaryMsg =
            """{"key":"actionCard.question.answeredLineFrom","text":{"en":"{user} · from {server} answered {answer}"},"params":{"user":{"kind":"user","id":"$remiId","fallback":"remi"},"server":"$longServer","answer":"Tue 10:00"}}"""
        val card =
            ThreadActionCard(
                type = "question:ask",
                state = "executed",
                presentationCardJson = singleAnsweredFromServerJson(remiId = remiId, summaryMsgJson = summaryMsg),
                expiresAt = expiresAt,
                questionAddresseeUserId = remiId,
                questionAddresseeHandle = "remi",
                questions = listOf(ThreadActionCardQuestion("single", 2, widestOptionColumns = 10)),
                executedByUserId = remiId,
                executedByUserName = "Rémi",
            )
        renderQuestionCard(card, viewerId = adaId, executedTimeLabel = null)

        val expected = "remi · from ${"s".repeat(79)}… answered Tue 10:00"
        val statusText =
            assertNotNull(
                onNodeWithText(expected)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.singleOrNull(),
            )
        assertEquals(expected, statusText.text)
        assertEquals(listOf("Tue 10:00"), statusText.semiboldRuns())
    }
}
