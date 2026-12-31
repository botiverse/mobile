package build.raft.app

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActionCardFormIssue
import build.raft.app.data.ActionCardFormIssueCode
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecChoiceField
import build.raft.app.data.ActionCardSpecChoiceOption
import build.raft.app.data.ActionCardSpecChoiceOther
import build.raft.app.data.ActionCardSpecForm
import build.raft.app.data.ActionCardSpecFormField
import build.raft.app.data.ActionCardSpecFormStep
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecMsgParam
import build.raft.app.thread.ACTION_CARD_CHOICE_OTHER_FOOTER_TAG
import build.raft.app.thread.ACTION_CARD_FORM_DISCARD_DIALOG_TAG
import build.raft.app.thread.ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS
import build.raft.app.thread.ACTION_CARD_FORM_UNDO_ANNOUNCEMENT_TAG
import build.raft.app.thread.ACTION_CARD_FORM_UNDO_ROW_TAG
import build.raft.app.thread.ACTION_CARD_FORM_UNDO_SETTLE_MS
import build.raft.app.thread.QUESTION_CHOICE_PICK_HIGHLIGHT_MS
import build.raft.app.thread.QUESTION_SUBMIT_UNDO_MS
import build.raft.app.thread.RaftActionCardFormSheet
import build.raft.app.thread.actionCardFormDraftKey
import build.raft.app.thread.forgetActionCardFormDrafts
import build.raft.app.thread.initialActionCardFormValues
import build.raft.app.thread.readActionCardFormDraft
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Web parity tests for `question:ask` modal sheets ([RaftActionCardFormSheet], `#wg-mobile-feedback:#301`):
 * single-choice 150 ms highlight + auto-advance, same-page multi-field focus, `Other` focus + Done,
 * multi-choice manual Next, Back answer preservation, 500 ms `justTurned` settle guard, 1.5 s
 * "Submitted · Undo" + close flush, lone single-choice commit hiding, local draft/page persistence,
 * and discard confirmation when no draft key is held.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActionCardQuestionModalUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @AfterTest
    fun clearDrafts() {
        forgetActionCardFormDrafts()
    }

    private val vectorQuestionForm by lazy { checkNotNull(ActionCardSpecFixtures.card("question_card").forms?.get("answers")) }

    private fun raw(text: String) =
        ActionCardSpecMsg("actionCard.text.raw", mapOf("en" to "{t}"), mapOf("t" to ActionCardSpecMsgParam.Text(text)))

    private fun singleChoice(
        name: String,
        label: String,
        options: List<Pair<String, String>>,
        other: Boolean = true,
        required: Boolean = true,
    ) = ActionCardSpecChoiceField(
        name = name,
        label = raw(label),
        required = required,
        multiple = false,
        options = options.map { (value, text) -> ActionCardSpecChoiceOption(value, raw(text)) },
        other = if (other) ActionCardSpecChoiceOther(ActionCardSpecMsg("actionCard.question.other", mapOf("en" to "Other…")), maxLength = 200) else null,
    )

    private fun questionForm(
        vararg fields: ActionCardSpecFormField,
        steps: List<ActionCardSpecFormStep>? = null,
        title: String = "Answer Questions",
        submitLabel: String = "Answer",
    ) = ActionCardSpecForm(
        title = raw(title),
        submitLabel = raw(submitLabel),
        steps = steps,
        fields = fields.toList(),
    )

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    @Test
    fun singleChoiceAutoAdvancesAcrossMultiPageModalAndSubmitsAfterUndoWait() = runRobolectricComposeUiTest {
        val form =
            questionForm(
                singleChoice("env", "Which environment?", listOf("staging" to "Staging", "prod" to "Production")),
                singleChoice("region", "Which region?", listOf("us" to "US East", "eu" to "EU West")),
                singleChoice("confirm", "Ready to deploy?", listOf("go" to "Ship it"), other = false),
                steps =
                    listOf(
                        ActionCardSpecFormStep(null, listOf("env")),
                        ActionCardSpecFormStep(null, listOf("region")),
                        ActionCardSpecFormStep(null, listOf("confirm")),
                    ),
            )
        val submitted = mutableListOf<Map<String, ActionCardFormValue>>()
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = { submitted += it },
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Page 1: tap Staging -> highlighted for 150 ms, then advances to Page 2.
        onNodeWithText("Question 1 of 3").assertExists()
        onNodeWithText("Staging").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS - 50)
        onNodeWithText("Question 1 of 3").assertExists()
        onNodeWithText("Staging").assertIsSelected()
        advance(100)
        onNodeWithText("Question 2 of 3").assertExists()

        // Wait past 500 ms page-turn settle guard, then tap EU West -> advances to Page 3.
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)
        onNodeWithText("EU West").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 3 of 3").assertExists()

        // Page 3 (confirm button): wait past settle, tap Ship it -> 150 ms -> enters 1.5 s Undo wait.
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)
        onNodeWithText("Ship it").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertExists()
        onNodeWithText("Submitted").assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ANNOUNCEMENT_TAG)
            .assertExists()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertContentDescriptionEquals("Submitted")
        onNodeWithText("Undo")
            .assertExists()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        assertEquals(emptyList(), submitted, "nothing sent while Undo wait runs")

        // Still waiting before 1500 ms; sent once after 1500 ms with all 3 pages' answers.
        advance(QUESTION_SUBMIT_UNDO_MS - 150)
        assertEquals(emptyList(), submitted)
        advance(200)
        assertEquals(
            listOf(
                mapOf<String, ActionCardFormValue>(
                    "env" to ActionCardFormValue.Choice(listOf("staging")),
                    "region" to ActionCardFormValue.Choice(listOf("eu")),
                    "confirm" to ActionCardFormValue.Choice(listOf("go")),
                ),
            ),
            submitted,
        )
    }

    @Test
    fun samePageMultipleFieldsAdvancesToNextFieldBeforeSubmitting() = runRobolectricComposeUiTest {
        val form =
            questionForm(
                singleChoice("q1", "First question?", listOf("a" to "Alpha", "b" to "Beta")),
                singleChoice("q2", "Second question?", listOf("x" to "Xray", "y" to "Yankee")),
            )
        val submitted = mutableListOf<Map<String, ActionCardFormValue>>()
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = { submitted += it },
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Tapping q1 does NOT submit because q2 is still on the same page.
        onNodeWithText("Alpha").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 300)
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertDoesNotExist()
        assertEquals(emptyList(), submitted)

        // Tapping q2 (last field on the page) starts the Undoable submit.
        onNodeWithText("Yankee").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertExists()
        advance(QUESTION_SUBMIT_UNDO_MS + 50)
        assertEquals(
            listOf(
                mapOf<String, ActionCardFormValue>(
                    "q1" to ActionCardFormValue.Choice(listOf("a")),
                    "q2" to ActionCardFormValue.Choice(listOf("y")),
                ),
            ),
            submitted,
        )
    }

    @Test
    fun otherDoesNotAutoAdvanceAndDoneAdvancesImmediately() = runRobolectricComposeUiTest {
        val submitted = mutableListOf<Map<String, ActionCardFormValue>>()
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(vectorQuestionForm)) }
                RaftActionCardFormSheet(
                    form = vectorQuestionForm,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = { submitted += it },
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Choosing Other does NOT auto-advance even well past 150 ms.
        onNodeWithText("Other").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS * 4)
        onNodeWithText("Question 1 of 3").assertExists()
        onNode(hasSetTextAction()).assertExists()

        // Pressing Done while empty shows "Write your answer first." and stays on Page 1.
        onNode(hasSetTextAction()).performImeAction()
        advance(50)
        onNodeWithText("Write your answer first.").assertExists()
        onNodeWithText("Question 1 of 3").assertExists()

        // Typing text and pressing Done advances immediately to Page 2 (no 150 ms wait).
        onNode(hasSetTextAction()).performTextInput("Friday morning")
        advance(50)
        onNode(hasSetTextAction()).performImeAction()
        advance(50)
        onNodeWithText("Question 2 of 3").assertExists()
        assertEquals(emptyList(), submitted)
    }

    @Test
    fun multiChoiceDoesNotAutoAdvanceAndNextAdvances() = runRobolectricComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(vectorQuestionForm)) }
                RaftActionCardFormSheet(
                    form = vectorQuestionForm,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Advance from Page 1 to Page 2 (multi-choice).
        onNodeWithText("周二 10:00").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 3").assertExists()
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)

        // Ticking checkboxes does NOT auto-advance.
        onNodeWithText("staging").performClick()
        onNodeWithText("canary（5%）").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS * 5)
        onNodeWithText("Question 2 of 3").assertExists()

        // Tapping Next advances to Page 3.
        onNodeWithText("Next").performClick()
        advance(50)
        onNodeWithText("Question 3 of 3").assertExists()
    }

    @Test
    fun backPreservesAnswersAcrossPagesAndSubmitsEditedEarlierAnswer() = runRobolectricComposeUiTest {
        val submitted = mutableListOf<Map<String, ActionCardFormValue>>()
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(vectorQuestionForm)) }
                RaftActionCardFormSheet(
                    form = vectorQuestionForm,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = { submitted += it },
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Page 1: pick 周二 10:00 -> auto-advance to Page 2.
        onNodeWithText("周二 10:00").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 3").assertExists()
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)

        // Page 2: tick staging, then go Back to Page 1.
        onNodeWithText("staging").performClick()
        advance(50)
        onNodeWithText("staging").assertIsOn()
        onNodeWithContentDescription("Back").performClick()
        advance(50)
        onNodeWithText("Question 1 of 3").assertExists()
        onNodeWithText("周二 10:00").assertIsSelected()

        // Wait past settle window, change Page 1 to 周三 15:00 -> auto-advances back to Page 2 with staging still checked!
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)
        onNodeWithText("周三 15:00").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 3").assertExists()
        onNodeWithText("staging").assertIsOn()
        onNodeWithText("canary（5%）").assertIsOff()

        // Proceed to Page 3 and submit -> payload carries the edited Page 1 + preserved Page 2 answers.
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)
        onNodeWithText("Next").performClick()
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS + 50)
        onNodeWithText("Question 3 of 3").assertExists()
        onNodeWithText("Answer").performClick()
        advance(QUESTION_SUBMIT_UNDO_MS + 50)
        assertEquals(1, submitted.size)
        assertEquals(ActionCardFormValue.Choice(listOf("wed_pm")), submitted.single()["window"])
        assertEquals(ActionCardFormValue.Choice(listOf("staging")), submitted.single()["envs"])
    }

    @Test
    fun justTurnedPreventsAccidentalDoubleTapAcrossPageTurn() = runRobolectricComposeUiTest {
        val form =
            questionForm(
                singleChoice("p1", "Page one?", listOf("a" to "Option A", "b" to "Option B")),
                singleChoice("p2", "Page two?", listOf("c" to "Option C", "d" to "Option D")),
                singleChoice("p3", "Page three?", listOf("e" to "Option E", "f" to "Option F")),
                steps =
                    listOf(
                        ActionCardSpecFormStep(null, listOf("p1")),
                        ActionCardSpecFormStep(null, listOf("p2")),
                        ActionCardSpecFormStep(null, listOf("p3")),
                    ),
            )
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Page 1 -> Page 2.
        onNodeWithText("Option A").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 3").assertExists()

        // Within 500 ms settle window: tapping Option C selects it, but does NOT advance to Page 3; tapping Next also does nothing.
        advance(100)
        onNodeWithText("Option C").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 3").assertExists()
        onNodeWithText("Option C").assertIsSelected()
        onNodeWithText("Next").performClick()
        advance(50)
        onNodeWithText("Question 2 of 3").assertExists()

        // Once >= 500 ms has elapsed since the turn, re-tapping Option C advances cleanly to Page 3.
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)
        onNodeWithText("Option C").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 3 of 3").assertExists()
    }

    @Test
    fun undoCancelsSubmitAndClosingWhileWaitingFlushesImmediately() = runRobolectricComposeUiTest {
        val form =
            questionForm(
                singleChoice("q", "Pick one?", listOf("a" to "Choice A", "b" to "Choice B")),
            )
        val submitted = mutableListOf<Map<String, ActionCardFormValue>>()
        var dismissed = false
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = { submitted += it },
                    onDismiss = { dismissed = true },
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Tap Choice A -> 150 ms -> Undo wait starts; choices disabled; nothing sent.
        onNodeWithText("Choice A").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertExists()
        onNodeWithText("Choice A").assertIsNotEnabled()
        onNodeWithText("Choice B").assertIsNotEnabled()
        assertEquals(emptyList(), submitted)

        // Let RaftDialogSheetSurfaceImpl's animateContentSize (200 ms) settle before tapping Undo
        // (still well inside the 1.5 s QUESTION_SUBMIT_UNDO_MS window).
        advance(250)

        // Tap Undo -> editing restored with choice kept, nothing sent even after waiting.
        onNodeWithText("Undo").performClick()
        advance(50)
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertDoesNotExist()
        onNodeWithText("Choice A").assertIsEnabled().assertIsSelected()
        onNodeWithText("Choice B").assertIsEnabled()
        advance(QUESTION_SUBMIT_UNDO_MS * 2)
        assertEquals(emptyList(), submitted, "undone answer is never sent")

        // Tap Choice B -> Undo wait starts -> tap Close during the 1.5 s window -> flushes immediately once.
        onNodeWithText("Choice B").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertExists()
        advance(250)
        onNodeWithContentDescription("Close").performClick()
        advance(50)
        assertEquals(listOf(mapOf<String, ActionCardFormValue>("q" to ActionCardFormValue.Choice(listOf("b")))), submitted)
        assertFalse(dismissed, "closing during Undo flushes submit rather than dismissing without sending")
        advance(QUESTION_SUBMIT_UNDO_MS * 2)
        assertEquals(1, submitted.size, "flushed answer is never sent twice")
    }

    @Test
    fun loneSingleChoiceHidesCommitButtonUntilOtherIsSelectedOrSubmitting() = runRobolectricComposeUiTest {
        val form =
            questionForm(
                singleChoice("q", "Pick one?", listOf("a" to "Choice A", "b" to "Choice B")),
                submitLabel = "Answer",
            )
        var submitting by mutableStateOf(false)
        var question by mutableStateOf(true)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = submitting,
                    onSubmit = {},
                    onDismiss = {},
                    question = question,
                )
            }
        }
        waitForIdle()

        // Lone single-choice question modal hides redundant primary commit button.
        onNodeWithText("Answer").assertDoesNotExist()

        // Choosing Other reveals the primary commit button.
        onNodeWithText("Other").performClick()
        waitForIdle()
        onNodeWithText("Answer").assertExists().assertIsEnabled()

        // Switching back to a regular option hides the primary commit button again (until submitting).
        // The clock holds still here: the tap answers the form after QUESTION_CHOICE_PICK_HIGHLIGHT_MS,
        // and the sheet's 200ms height change would otherwise run the clock past it.
        mainClock.autoAdvance = false
        onNodeWithText("Choice A").performClick()
        advance(16)
        onNodeWithText("Answer").assertDoesNotExist()

        // While submitting is true, the commit button appears to display the spinner.
        submitting = true
        advance(16)
        onNodeWithText("Answer").assertExists()
        // The pending tap answer finds the form sending and does nothing.
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Answer").assertExists()

        // Non-question forms always show their commit button.
        submitting = false
        question = false
        mainClock.autoAdvance = true
        waitForIdle()
        onNodeWithText("Answer").assertExists().assertIsEnabled()
    }

    @Test
    fun closingMidWayPersistsDraftAndPageReopenRestoresBothAndSubmitClearsDraft() = runRobolectricComposeUiTest {
        val draftKey = assertNotNull(actionCardFormDraftKey("user-1", "msg-draft-ui", "answers"))
        val submitted = mutableListOf<Map<String, ActionCardFormValue>>()
        var open by mutableStateOf(true)
        var values by mutableStateOf(initialActionCardFormValues(vectorQuestionForm))
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                if (open) {
                    RaftActionCardFormSheet(
                        form = vectorQuestionForm,
                        values = values,
                        onValuesChange = { values = it },
                        fieldErrors = emptyList(),
                        submitting = false,
                        onSubmit = {
                            submitted += it
                            open = false
                        },
                        onDismiss = { open = false },
                        draftKey = draftKey,
                        question = true,
                        nowMillis = { mainClock.currentTime },
                    )
                }
            }
        }
        advance(300)

        // Page 1 -> auto-advance to Page 2 -> tick staging -> close mid-way (no discard dialog).
        onNodeWithText("周二 10:00").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 3").assertExists()
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)
        onNodeWithText("staging").performClick()
        advance(50)
        // Return to Page 1 only to verify close? No: close via system-style reopen simulation on Page 2!
        // Verify draft was persisted for Page 2 with both answers.
        val persisted = assertNotNull(readActionCardFormDraft(draftKey))
        assertEquals(1, persisted.page)
        assertEquals(ActionCardFormValue.Choice(listOf("tue_am")), persisted.values["window"])
        assertEquals(ActionCardFormValue.Choice(listOf("staging")), persisted.values["envs"])

        // Simulate dismissing and reopening with fresh initial values (as ThreadActionCardSpecStore.Press does).
        open = false
        values = initialActionCardFormValues(vectorQuestionForm)
        advance(50)
        open = true
        advance(300)

        // Reopened directly on Page 2 with staging ticked and Page 1 answer intact!
        onNodeWithTag(ACTION_CARD_FORM_DISCARD_DIALOG_TAG).assertDoesNotExist()
        onNodeWithText("Question 2 of 3").assertExists()
        onNodeWithText("staging").assertIsOn()

        // Step forward to Page 3 and submit -> draft is cleared!
        onNodeWithText("Next").performClick()
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS + 50)
        onNodeWithText("Question 3 of 3").assertExists()
        onNodeWithText("Answer").performClick()
        advance(QUESTION_SUBMIT_UNDO_MS + 50)
        assertEquals(1, submitted.size)
        assertEquals(ActionCardFormValue.Choice(listOf("tue_am")), submitted.single()["window"])
        assertEquals(ActionCardFormValue.Choice(listOf("staging")), submitted.single()["envs"])
        assertNull(readActionCardFormDraft(draftKey), "successful submit clears draft")

        // Reopening after submit starts fresh on Page 1.
        values = initialActionCardFormValues(vectorQuestionForm)
        open = true
        advance(300)
        onNodeWithText("Question 1 of 3").assertExists()
    }

    @Test
    fun closingDirtyFormWithoutDraftKeyConfirmsDiscard() = runRobolectricComposeUiTest {
        val form =
            questionForm(
                singleChoice("q", "Pick one?", listOf("a" to "Choice A", "b" to "Choice B")),
            )
        var dismissed = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = { dismissed = true },
                    draftKey = null,
                    question = false,
                )
            }
        }
        waitForIdle()

        // Make form dirty, then tap Close -> Discard confirmation opens.
        onNodeWithText("Choice A").performClick()
        waitForIdle()
        onNodeWithContentDescription("Close").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_FORM_DISCARD_DIALOG_TAG).assertExists()
        onNodeWithText("Discard changes?").assertExists()
        assertFalse(dismissed)

        // Tap Keep editing -> stays open.
        onNodeWithText("Keep editing").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_FORM_DISCARD_DIALOG_TAG).assertDoesNotExist()
        onNodeWithText("Choice A").assertIsSelected()
        assertFalse(dismissed)

        // Tap Close again, then Discard -> dismisses.
        onNodeWithContentDescription("Close").performClick()
        waitForIdle()
        onNodeWithText("Discard").performClick()
        waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun closingDirtyFormWithDraftKeyClosesImmediatelyWithoutDiscardDialog() = runRobolectricComposeUiTest {
        val draftKey = assertNotNull(actionCardFormDraftKey("user-1", "msg-no-discard", "answers"))
        var dismissed = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(vectorQuestionForm)) }
                RaftActionCardFormSheet(
                    form = vectorQuestionForm,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = { dismissed = true },
                    draftKey = draftKey,
                    question = true,
                )
            }
        }
        waitForIdle()

        // Choose Other and type text -> dirty, then tap Close -> closes directly with no discard prompt and draft kept.
        onNodeWithText("Other").performClick()
        waitForIdle()
        onNode(hasSetTextAction()).performTextInput("Later today")
        waitForIdle()
        onNodeWithContentDescription("Close").performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_FORM_DISCARD_DIALOG_TAG).assertDoesNotExist()
        assertTrue(dismissed)
        assertEquals(
            ActionCardFormValue.Choice(emptyList(), "Later today"),
            assertNotNull(readActionCardFormDraft(draftKey)).values["window"],
        )
    }

    @Test
    fun reTappingAlreadySelectedOptionAfterGoingBackAdvances() = runRobolectricComposeUiTest {
        val form =
            questionForm(
                singleChoice("p1", "Page one?", listOf("a" to "Alpha", "b" to "Beta")),
                singleChoice("p2", "Page two?", listOf("c" to "Gamma", "d" to "Delta")),
                steps =
                    listOf(
                        ActionCardSpecFormStep(null, listOf("p1")),
                        ActionCardSpecFormStep(null, listOf("p2")),
                    ),
            )
        mainClock.autoAdvance = false
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Page 1 -> pick Alpha -> Page 2.
        onNodeWithText("Alpha").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 2").assertExists()

        // Go Back to Page 1 -> Alpha is still selected.
        onNodeWithContentDescription("Back").performClick()
        advance(50)
        onNodeWithText("Question 1 of 2").assertExists()
        onNodeWithText("Alpha").assertIsSelected()

        // Past settle guard, re-tapping the already-selected Alpha still triggers onItemClick -> advances to Page 2.
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)
        onNodeWithText("Alpha").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 2").assertExists()
    }

    @Test
    fun multiChoiceAutoSearchShowsOnlyAboveFiveItems() = runRobolectricComposeUiTest {
        fun multiField(count: Int) =
            ActionCardSpecChoiceField(
                name = "tags",
                label = raw("Select tags"),
                required = true,
                multiple = true,
                options = (1..count).map { ActionCardSpecChoiceOption("o$it", raw("Tag $it")) },
            )
        var itemCount by mutableStateOf(5)
        var latestValues by mutableStateOf<Map<String, ActionCardFormValue>>(emptyMap())
        setContent {
            val form = remember(itemCount) { questionForm(multiField(itemCount)) }
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember(form) { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = {
                        values = it
                        latestValues = it
                    },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = {},
                    question = true,
                )
            }
        }
        waitForIdle()

        // 5 options: no search box (`RaftChoiceListSearch.Auto`).
        onAllNodes(hasSetTextAction()).assertCountEquals(0)
        onNodeWithText("Tag 1").performClick()
        waitForIdle()
        assertEquals(ActionCardFormValue.Choice(listOf("o1")), latestValues["tags"])

        // 6 options: search box appears, filters rows, and ticking still works inside scrolling form (`lazy = false`).
        itemCount = 6
        waitForIdle()
        onAllNodes(hasSetTextAction()).assertCountEquals(1)
        onNode(hasSetTextAction()).performTextInput("6")
        waitForIdle()
        onNodeWithText("Tag 1").assertDoesNotExist()
        onNodeWithText("Tag 6").performClick()
        waitForIdle()
        assertEquals(ActionCardFormValue.Choice(listOf("o6")), latestValues["tags"])
    }

    @Test
    fun choiceDescriptionSitsBelowLabelAboveOptionsAndStaysVisibleWithError() = runRobolectricComposeUiTest {
        val field =
            ActionCardSpecChoiceField(
                name = "tz",
                label = raw("Which time zone?"),
                description = raw("All times are UTC."),
                required = true,
                multiple = false,
                options =
                    listOf(
                        ActionCardSpecChoiceOption("utc", raw("UTC")),
                        ActionCardSpecChoiceOption("local", raw("My time zone")),
                    ),
            )
        val form = questionForm(field)
        val issues =
            listOf(
                ActionCardFormIssue(
                    field = "tz",
                    code = ActionCardFormIssueCode.Required,
                    message = raw("Pick one option."),
                ),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = issues,
                    submitting = false,
                    onSubmit = {},
                    onDismiss = {},
                    question = true,
                )
            }
        }
        waitForIdle()

        val labelBounds = onNodeWithText("Which time zone?").getBoundsInRoot()
        val descriptionBounds = onNodeWithText("All times are UTC.").getBoundsInRoot()
        val optionBounds = onNodeWithText("UTC").getBoundsInRoot()
        val errorBounds = onNodeWithText("Pick one option.").getBoundsInRoot()

        assertTrue(descriptionBounds.top >= labelBounds.bottom, "description sits below question label")
        assertTrue(descriptionBounds.bottom <= optionBounds.top, "description sits above options card")
        assertTrue(errorBounds.top >= optionBounds.bottom, "validation error sits below options card while description stays visible")
    }

    @Test
    fun singleChoiceUpTo20OptionsShowsSearchAndStickyOtherFooterOutsideMatches() = runRobolectricComposeUiTest {
        val options20 = (1..20).map { "p$it" to "Plan $it" }
        val form = questionForm(singleChoice("plan", "Which plan?", options20, other = true))
        var latestValues by mutableStateOf<Map<String, ActionCardFormValue>>(emptyMap())
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = {
                        values = it
                        latestValues = it
                    },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = {},
                    question = true,
                )
            }
        }
        waitForIdle()

        // 20 options (>5): search box appears and Other sits in the sticky footer.
        onAllNodes(hasSetTextAction()).assertCountEquals(1)
        onNodeWithTag(ACTION_CARD_CHOICE_OTHER_FOOTER_TAG).assertExists()
        onNodeWithText("Other").assertExists()

        // Searching filters options while keeping sticky Other footer visible.
        onNode(hasSetTextAction()).performTextInput("12")
        waitForIdle()
        onNodeWithText("Plan 12").assertExists()
        onNodeWithText("Plan 1").assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_CHOICE_OTHER_FOOTER_TAG).assertExists()
        onNodeWithText("Other").assertExists()

        // Even with zero matches, "No matches" shows while sticky Other stays visible and selectable.
        onNode(hasSetTextAction()).performTextClearance()
        onNode(hasSetTextAction()).performTextInput("nothing matches this")
        waitForIdle()
        onNodeWithText("No matches").assertExists()
        onNodeWithTag(ACTION_CARD_CHOICE_OTHER_FOOTER_TAG).assertExists()
        onNodeWithText("Other").performClick()
        waitForIdle()

        // Selecting sticky Other opens its text input and reveals the commit button.
        onAllNodes(hasSetTextAction()).assertCountEquals(2)
        onNodeWithText("Answer").assertExists().assertIsEnabled()
        assertEquals(ActionCardFormValue.Choice(emptyList(), ""), latestValues["plan"])

        // Clearing search and picking a regular option clears Other and hides its input.
        onAllNodes(hasSetTextAction())[0].performTextClearance()
        waitForIdle()
        onNodeWithText("Plan 3").performClick()
        waitForIdle()
        assertEquals(ActionCardFormValue.Choice(listOf("p3")), latestValues["plan"])
        onAllNodes(hasSetTextAction()).assertCountEquals(1)
    }

    @Test
    fun singleChoiceFiveOptionsUsesStickyOtherFooterWithoutSearchWhileFourOptionsKeepsOtherInline() = runRobolectricComposeUiTest {
        var count by mutableStateOf(5)
        setContent {
            val form = remember(count) { questionForm(singleChoice("plan", "Which plan?", (1..count).map { "p$it" to "Plan $it" }, other = true)) }
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember(form) { mutableStateOf(initialActionCardFormValues(form)) }
                RaftActionCardFormSheet(
                    form = form,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = {},
                    onDismiss = {},
                    question = true,
                )
            }
        }
        waitForIdle()

        // 5 options (>4): sticky Other footer, NO search box because only 5 regular items are inside the list.
        onAllNodes(hasSetTextAction()).assertCountEquals(0)
        onNodeWithTag(ACTION_CARD_CHOICE_OTHER_FOOTER_TAG).assertExists()
        onNodeWithText("Plan 5").assertExists()
        onNodeWithText("Other").assertExists()

        // 4 options (<=4): Other is the list's own last item, no sticky footer.
        count = 4
        waitForIdle()
        onAllNodes(hasSetTextAction()).assertCountEquals(0)
        onNodeWithTag(ACTION_CARD_CHOICE_OTHER_FOOTER_TAG).assertDoesNotExist()
        onNodeWithText("Plan 4").assertExists()
        onNodeWithText("Other").assertExists()
    }

    @Test
    fun phoneSheetShowsUndoInHeaderAndGuardsAccidentalSubmitTapOnlyWhenUndoReplacesSubmit() = runRobolectricComposeUiTest {
        // Case 1: Lone single choice (no Submit button in header) -> Undo appears in phone sheet header and works immediately.
        val loneForm = questionForm(singleChoice("plan", "Which plan?", (1..6).map { "p$it" to "Plan $it" }, other = true), title = "Choose Plan")
        val loneSubmitted = mutableListOf<Map<String, ActionCardFormValue>>()
        var useMulti by mutableStateOf(false)
        val multiForm =
            questionForm(
                singleChoice("step1", "Step 1?", listOf("a" to "Alpha", "b" to "Beta"), other = false),
                singleChoice("plan", "Which plan?", (1..6).map { "p$it" to "Plan $it" }, other = false),
                steps =
                    listOf(
                        ActionCardSpecFormStep(null, listOf("step1")),
                        ActionCardSpecFormStep(null, listOf("plan")),
                    ),
                title = "Choose Plan",
                submitLabel = "Answer",
            )
        val multiSubmitted = mutableListOf<Map<String, ActionCardFormValue>>()
        mainClock.autoAdvance = false
        setContent {
            val activeForm = if (useMulti) multiForm else loneForm
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember(activeForm) { mutableStateOf(initialActionCardFormValues(activeForm)) }
                RaftActionCardFormSheet(
                    form = activeForm,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = { if (useMulti) multiSubmitted += it else loneSubmitted += it },
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // Before submitting, the phone sheet already keeps a non-zero polite live-region node
        // mounted without a description so Android TalkBack retains it in the accessibility tree.
        val announcementBefore =
            onNodeWithTag(ACTION_CARD_FORM_UNDO_ANNOUNCEMENT_TAG)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
                .fetchSemanticsNode()
        assertTrue(
            announcementBefore.size.width > 0 && announcementBefore.size.height > 0,
            "Phone live-region announcement node must have non-zero width and height",
        )

        onNodeWithText("Plan 2").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(1)
        // Phone sheet header draws only the Undo button (no visible "Submitted" text); the
        // always-mounted 1dp polite live-region node updates its description to "Submitted"
        // without altering the Undo button's spoken label.
        onNodeWithText("Submitted").assertDoesNotExist()
        val announcementWaiting =
            onNodeWithTag(ACTION_CARD_FORM_UNDO_ANNOUNCEMENT_TAG)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertContentDescriptionEquals("Submitted")
                .fetchSemanticsNode()
        assertTrue(
            announcementWaiting.size.width > 0 && announcementWaiting.size.height > 0,
            "Phone live-region announcement node must keep non-zero width and height while waiting",
        )
        onNodeWithText("Undo")
            .assertExists()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        val undoBounds = onNodeWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).getBoundsInRoot()
        val titleBounds = onNodeWithText("Choose Plan").getBoundsInRoot()
        val firstOptionBounds = onNodeWithText("Plan 1").getBoundsInRoot()
        assertTrue(undoBounds.bottom <= firstOptionBounds.top, "Undo row sits in the phone sheet's header above the options")
        assertTrue(kotlin.math.abs((undoBounds.top - titleBounds.top).value) < 24f, "Undo row aligns vertically with the phone sheet header title")

        // No Submit button was in the header: tapping Undo immediately (< 500 ms) undoes right away
        // and clears the live-region description while keeping the node mounted.
        onNodeWithText("Undo").performClick()
        advance(50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(0)
        onNodeWithTag(ACTION_CARD_FORM_UNDO_ANNOUNCEMENT_TAG)
            .assertExists()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        onNodeWithText("Plan 2").assertIsEnabled().assertIsSelected()
        assertEquals(emptyList(), loneSubmitted)

        // Case 2: Paged form where Submit ("Answer") was in the phone sheet's header -> Undo replaces Submit.
        useMulti = true
        advance(300)
        onNodeWithText("Alpha").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onNodeWithText("Question 2 of 2").assertExists()
        onNodeWithText("Answer").assertExists()
        advance(ACTION_CARD_FORM_PAGE_TURN_SETTLE_MS)

        onNodeWithText("Plan 2").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(1)
        onNodeWithText("Answer").assertDoesNotExist()

        // Tap within ACTION_CARD_FORM_UNDO_SETTLE_MS (500 ms): ignored so a finger aimed at Submit does not undo!
        advance(100)
        onNodeWithText("Undo").performClick()
        advance(50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(1)
        onNodeWithText("Answer").assertDoesNotExist()

        // Tap at >= 500 ms after Undo appeared: undoes and brings Submit ("Answer") back!
        advance(ACTION_CARD_FORM_UNDO_SETTLE_MS)
        onNodeWithText("Undo").performClick()
        advance(50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(0)
        onNodeWithText("Answer").assertExists().assertIsEnabled()
        assertEquals(emptyList(), multiSubmitted)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun loneSingleChoiceWithOtherGuardsUndoAndFocusReturnsToChosenOptionOrSubmitWithoutFocusingSearch() = runRobolectricComposeUiTest {
        val options20 = (1..20).map { "p$it" to "Plan $it" }
        val loneForm = questionForm(singleChoice("plan", "Which plan?", options20, other = true), title = "Choose Plan", submitLabel = "Answer")
        val twoFieldForm =
            questionForm(
                singleChoice("plan", "Which plan?", options20, other = true),
                singleChoice("env", "Which env?", listOf("prod" to "Prod", "stage" to "Staging"), other = false),
                title = "Deploy",
                submitLabel = "Answer",
            )
        val submitted = mutableListOf<Map<String, ActionCardFormValue>>()
        var useTwoFields by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent {
            val inputModes = LocalInputModeManager.current
            SideEffect { inputModes.requestInputMode(InputMode.Keyboard) }
            val activeForm = if (useTwoFields) twoFieldForm else loneForm
            RaftTheme(appearance = RaftAppearance.Light) {
                var values by remember(activeForm) { mutableStateOf(initialActionCardFormValues(activeForm)) }
                RaftActionCardFormSheet(
                    form = activeForm,
                    values = values,
                    onValuesChange = { values = it },
                    fieldErrors = emptyList(),
                    submitting = false,
                    onSubmit = { submitted += it },
                    onDismiss = {},
                    question = true,
                    nowMillis = { mainClock.currentTime },
                )
            }
        }
        advance(300)

        // 1. Lone 20-option single choice: scroll to Plan 20, choose Plan 20 -> Undo -> focus returns to Plan 20 (not Plan 1 or Search).
        mainClock.autoAdvance = true
        onNodeWithText("Plan 20").performScrollTo()
        waitForIdle()
        mainClock.autoAdvance = false
        onNodeWithText("Plan 20").performSemanticsAction(SemanticsActions.OnClick)
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + 50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(1)
        onNodeWithText("Undo").performSemanticsAction(SemanticsActions.OnClick)
        advance(50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(0)
        onNodeWithText("Plan 20").assertIsSelected().assertIsFocused()
        onNode(hasSetTextAction()).assertIsNotFocused()

        // 2. Lone single choice with Other chosen -> Submit ("Answer") appears in phone header ->
        //    Undo replaces Submit, so taps within 500 ms are ignored, and Undo >= 500 ms returns focus to Submit.
        onNodeWithText("Other").performSemanticsAction(SemanticsActions.OnClick)
        advance(50)
        onAllNodes(hasSetTextAction())[1].performTextInput("Custom plan")
        advance(50)
        onNodeWithText("Answer").assertExists().performSemanticsAction(SemanticsActions.OnClick)
        advance(50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(1)
        onNodeWithText("Answer").assertDoesNotExist()

        advance(100)
        onNodeWithText("Undo").performSemanticsAction(SemanticsActions.OnClick)
        advance(50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(1)

        advance(ACTION_CARD_FORM_UNDO_SETTLE_MS)
        onNodeWithText("Undo").performSemanticsAction(SemanticsActions.OnClick)
        advance(50)
        onAllNodesWithTag(ACTION_CARD_FORM_UNDO_ROW_TAG).assertCountEquals(0)
        onNodeWithText("Answer").assertExists().assertIsEnabled().assertIsFocused()
        assertEquals(emptyList(), submitted)

        // 3. Focusing an unanswered 20-option Choice field on validation focuses the radio options (Plan 1), never Search.
        useTwoFields = true
        advance(300)
        onNodeWithText("Answer").performSemanticsAction(SemanticsActions.OnClick)
        advance(50)
        onNodeWithText("Plan 1").assertIsFocused()
        onNode(hasSetTextAction()).assertIsNotFocused()
    }
}
