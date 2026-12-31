package build.raft.app

import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.ActionCardFormIssueCode
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecFormButton
import build.raft.app.data.ActionCardSpecFormButtonConfirm
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.DataResult
import build.raft.app.data.ExecuteActionFormBody
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.actionCardFormIssue
import build.raft.app.thread.ThreadActionCardSpecEffect
import build.raft.app.thread.ThreadActionCardSpecError
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.actionCardFormButtonBusyKey
import build.raft.app.thread.actionCardFormButtonBusyValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ActionCardFormButtonsStoreTest {
    private fun requestCard(state: String = "prepared") =
        ThreadActionCard(
            state = state,
            type = "request:prepare",
            sourceServerId = "srv-1",
            confirmationVersion = 1,
        )

    private fun msg(key: String, en: String) = ActionCardSpecMsg(key = key, text = mapOf("en" to en))

    private fun confirmButton(destructive: Boolean? = null) =
        ActionCardSpecFormButton(
            value = "confirm",
            confirm =
                ActionCardSpecFormButtonConfirm(
                    title = msg("actionCard.test.archiveTitle", "Archive builder"),
                    lines = listOf(msg("actionCard.test.archiveLine", "It stops and cannot be restored.")),
                    destructive = destructive,
                ),
        )

    @Test
    fun submitFormButtonSendsSelectValueSetsScopedBusyKeyAndLatchesUntilTerminalCardUpdate() =
        runTest {
            val gate = CompletableDeferred<DataResult<ActionCardExecuteOutcome>>()
            val submitted = mutableListOf<ExecuteActionFormBody?>()
            val applied = mutableListOf<ThreadActionCard>()
            val store =
                ThreadActionCardSpecStore(
                    scope = this,
                    execute = { _, _, form ->
                        submitted += form
                        gate.await()
                    },
                    applyCard = { _, card -> applied += card },
                )

            val prepared = requestCard()
            store.dispatch(
                ThreadActionCardSpecIntent.SubmitFormButton(
                    messageId = "m-1",
                    card = prepared,
                    formId = "prepared_request_v1",
                    elementId = "decide",
                    fieldName = "decision",
                    buttonValue = "decline",
                ),
            )
            runCurrent()

            assertEquals(actionCardFormButtonBusyKey("decide", "decline"), store.state.value.slice("m-1").busy)
            assertEquals("decline", actionCardFormButtonBusyValue(store.state.value.slice("m-1").busy, "decide"))
            assertEquals(
                listOf<ExecuteActionFormBody?>(
                    ExecuteActionFormBody("prepared_request_v1", mapOf("decision" to ActionCardFormValue.Text("decline"))),
                ),
                submitted,
            )

            val declined = requestCard(state = "declined")
            gate.complete(DataResult.Content(ActionCardExecuteOutcome.Executed(declined)))
            runCurrent()

            assertEquals(listOf(declined), applied)
            // Busy stays latched until CardUpdated delivers the terminal card to the view.
            assertEquals(actionCardFormButtonBusyKey("decide", "decline"), store.state.value.slice("m-1").busy)

            store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-1", declined))
            assertNull(store.state.value.slice("m-1").busy)
            assertNull(store.state.value.slice("m-1").error)
        }

    @Test
    fun submitFormButtonSurfacesFormInvalidAndFrozenCardChangedErrorsOnCard() =
        runTest {
            val issue = actionCardFormIssue("decision", ActionCardFormIssueCode.InvalidOption)
            val store =
                ThreadActionCardSpecStore(
                    scope = this,
                    execute = { _, _, _ ->
                        DataResult.Content(
                            ActionCardExecuteOutcome.FormInvalid(
                                issues = listOf(issue),
                                serverMessage = "Invalid option",
                                traceId = "trace-1",
                            ),
                        )
                    },
                    applyCard = { _, _ -> },
                )

            store.dispatch(
                ThreadActionCardSpecIntent.SubmitFormButton(
                    messageId = "m-invalid",
                    card = requestCard(),
                    formId = "prepared_request_v1",
                    elementId = "decide",
                    fieldName = "decision",
                    buttonValue = "confirm",
                ),
            )
            runCurrent()

            val err = assertIs<ThreadActionCardSpecError.FormInvalid>(store.state.value.slice("m-invalid").error)
            assertEquals(listOf(issue), err.issues)
            assertEquals("trace-1", err.traceId)
            assertNull(store.state.value.slice("m-invalid").busy)

            // Frozen card refuses locally without sending and reports CardChanged.
            store.dispatch(
                ThreadActionCardSpecIntent.SubmitFormButton(
                    messageId = "m-frozen",
                    card = requestCard(state = "frozen"),
                    formId = "prepared_request_v1",
                    elementId = "decide",
                    fieldName = "decision",
                    buttonValue = "decline",
                ),
            )
            runCurrent()
            assertEquals(ThreadActionCardSpecError.CardChanged, store.state.value.slice("m-frozen").error)
        }

    @Test
    fun formButtonConfirmDialogSubmitsOnConfirmKeepsErrorInsideDialogAndClosesOnSuccessOrRealtimeEnd() =
        runTest {
            var nextResult: DataResult<ActionCardExecuteOutcome> =
                DataResult.Error(ScreenError(code = "server_error", serverMessage = "Try again"))
            val submitted = mutableListOf<ExecuteActionFormBody?>()
            val applied = mutableListOf<ThreadActionCard>()
            val store =
                ThreadActionCardSpecStore(
                    scope = this,
                    execute = { _, _, form ->
                        submitted += form
                        nextResult
                    },
                    applyCard = { _, card -> applied += card },
                )

            val prepared = requestCard()
            val btn = confirmButton(destructive = true)
            val label = msg("actionCard.test.archiveVerb", "Archive agent")
            store.dispatch(
                ThreadActionCardSpecIntent.OpenFormButtonConfirm(
                    messageId = "m-c",
                    elementId = "decide",
                    card = prepared,
                    formId = "prepared_request_v1",
                    fieldName = "decision",
                    button = btn,
                    confirmLabel = label,
                ),
            )
            assertNotNull(store.state.value.formButtonConfirm)

            // First confirm fails: dialog stays open with error inside it, card error remains empty.
            store.dispatch(ThreadActionCardSpecIntent.ConfirmFormButton)
            runCurrent()
            val failedDialog = assertNotNull(store.state.value.formButtonConfirm)
            assertEquals(false, failedDialog.submitting)
            assertEquals(ThreadActionCardSpecError.Failed("Try again"), failedDialog.error)
            assertNull(store.state.value.slice("m-c").error)
            assertEquals(
                listOf<ExecuteActionFormBody?>(
                    ExecuteActionFormBody("prepared_request_v1", mapOf("decision" to ActionCardFormValue.Text("confirm"))),
                ),
                submitted,
            )

            // Retry succeeds: dialog closes and executed card is applied.
            val done = requestCard(state = "executed")
            nextResult = DataResult.Content(ActionCardExecuteOutcome.Executed(done))
            store.dispatch(ThreadActionCardSpecIntent.ConfirmFormButton)
            runCurrent()
            assertNull(store.state.value.formButtonConfirm)
            assertEquals(listOf(done), applied)

            // Opening again and receiving a realtime Executed update closes the dialog with AlreadyExecuted effect.
            store.dispatch(
                ThreadActionCardSpecIntent.OpenFormButtonConfirm(
                    messageId = "m-rt",
                    elementId = "decide",
                    card = prepared,
                    formId = "prepared_request_v1",
                    fieldName = "decision",
                    button = confirmButton(destructive = null),
                    confirmLabel = label,
                ),
            )
            assertNotNull(store.state.value.formButtonConfirm)
            store.dispatch(
                ThreadActionCardSpecIntent.CardUpdated(
                    "m-rt",
                    requestCard(state = "executed").copy(executedByUserName = "Ada"),
                ),
            )
            assertNull(store.state.value.formButtonConfirm)
            assertEquals(ThreadActionCardSpecEffect.AlreadyExecuted("Ada", frozen = false), store.effects.first())
        }
}
