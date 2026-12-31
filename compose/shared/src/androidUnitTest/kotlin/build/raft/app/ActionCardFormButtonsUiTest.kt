package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.AppLocale
import build.raft.app.data.DataResult
import build.raft.app.data.ExecuteActionFormBody
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toThreadActionCard
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ACTION_CARD_FORM_BUTTONS_NOTE_TAG
import build.raft.app.thread.ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG
import build.raft.app.thread.ACTION_CARD_FORM_BUTTONS_UNDO_TAG
import build.raft.app.thread.ACTION_CARD_FORM_BUTTON_CONFIRM_BANNER_TAG
import build.raft.app.thread.ACTION_CARD_FORM_BUTTON_CONFIRM_DIALOG_TAG
import build.raft.app.thread.ACTION_CARD_FORM_BUTTON_CONFIRM_SUBMIT_TAG
import build.raft.app.thread.ActionCardFormButtonUndoRowMinHeight
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.QUESTION_SUBMIT_UNDO_MS
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.ThreadActionCardSpecFormButtonConfirmDialog
import build.raft.app.thread.actionCardFormButtonTag
import build.raft.app.thread.actionCardSpecToRender
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp")
class ActionCardFormButtonsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val json = Json { ignoreUnknownKeys = true }
    private var previousLocale = StringDesc.localeType

    private val deciderId = "8c1d3e5f-0a2b-4c6d-8e9f-0123456789ab"
    private val otherViewerId = "11111111-2222-4333-8444-555555555555"

    private val names =
        ThreadActionCardNameLookup { kind, id ->
            when {
                kind == ThreadActionCardEntityKind.Human && id.equals(deciderId, ignoreCase = true) -> "Ada Lovelace"
                else -> null
            }
        }

    @BeforeTest
    fun setEnglishLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    private fun cardWithInlineButtons(
        state: String = "prepared",
        buttonsJson: String =
            """[
              { "value": "decline", "quiet": true },
              { "value": "confirm" }
            ]""",
        buttonsNoteJson: String? =
            """{ "key": "actionCard.test.buttonsNote", "text": { "en": "You'll be its creator." } }""",
    ): ThreadActionCard {
        val noteField = buttonsNoteJson?.let { """, "buttonsNote": $it""" }.orEmpty()
        val payload =
            """
            {
              "kind": "action-card",
              "state": "$state",
              "requesterAgentId": "agent-1",
              "sourceServerId": "srv-1",
              "action": {
                "type": "request:prepare",
                "addressee": { "kind": "user", "userId": "$deciderId", "handle": "ada" }
              },
              "presentation": {
                "card": {
                  "catalog": "action-card.v1",
                  "icon": "bot",
                  "title": { "key": "actionCard.test.title", "text": { "en": "Create agent builder" } },
                  "spec": {
                    "root": "root",
                    "elements": {
                      "root": { "type": "Stack", "props": { "direction": "column" }, "children": ["agentField", "actions"] },
                      "agentField": {
                        "type": "Field",
                        "props": {
                          "label": { "key": "actionCard.test.agent", "text": { "en": "Agent" } },
                          "value": "builder"
                        }
                      },
                      "actions": { "type": "Stack", "props": { "direction": "row", "role": "actions" }, "children": ["decide"] },
                      "decide": {
                        "type": "Button",
                        "props": {
                          "label": { "key": "actionCard.test.decide", "text": { "en": "Decide" } },
                          "emphasis": "primary",
                          "action": { "kind": "open_form", "form": "prepared_request_v1" }
                        }
                      }
                    }
                  },
                  "forms": {
                    "prepared_request_v1": {
                      "title": { "key": "actionCard.test.formTitle", "text": { "en": "Decide request" } },
                      "submitLabel": { "key": "actionCard.test.submit", "text": { "en": "Submit" } },
                      "submitLabels": {
                        "field": "decision",
                        "labels": {
                          "confirm": { "key": "actionCard.test.createVerb", "text": { "en": "Create agent" } },
                          "decline": { "key": "actionCard.test.declineVerb", "text": { "en": "Decline" } }
                        }
                      },
                      "buttons": $buttonsJson$noteField,
                      "fields": [
                        {
                          "type": "Select",
                          "name": "decision",
                          "label": { "key": "actionCard.test.decision", "text": { "en": "Decision" } },
                          "required": true,
                          "options": [
                            { "value": "confirm", "label": { "key": "actionCard.test.confirmOpt", "text": { "en": "Confirm" } } },
                            { "value": "decline", "label": { "key": "actionCard.test.declineOpt", "text": { "en": "Decline" } } }
                          ]
                        }
                      ]
                    }
                  }
                }
              }
            }
            """.trimIndent()
        return assertNotNull(json.decodeFromString(WireActionCardMetadata.serializer(), payload).toThreadActionCard())
    }

    @Test
    fun addresseeSeesButtonsNoteAndInlineButtonsInOrderWithUndoAndHeightParityWhileOtherViewerSeesNeither() =
        runRobolectricComposeUiTest {
            val card = cardWithInlineButtons()
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            val intents = mutableListOf<ThreadActionCardSpecIntent>()

            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides
                            ThreadActionCardSpecHost(
                                viewerUserId = deciderId,
                                onIntent = { intents += it },
                            ),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "m-1",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = {},
                        )
                    }
                }
            }

            // Original sheet button "Decide" is replaced by Decline then Create agent, with buttonsNote above them.
            onAllNodesWithText("Decide", useUnmergedTree = true).assertCountEquals(0)
            onNodeWithTag(ACTION_CARD_FORM_BUTTONS_NOTE_TAG, useUnmergedTree = true).assertExists()
            onNodeWithText("You'll be its creator.", useUnmergedTree = true).assertExists()
            val declineBounds = onNodeWithTag(actionCardFormButtonTag("decline"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val confirmBounds = onNodeWithTag(actionCardFormButtonTag("confirm"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(declineBounds.left < confirmBounds.left, "Decline must sit left of the action button")

            // Tapping Create agent enters 1.5s Undo with at least 32dp row height; Undo cancels with nothing sent.
            onNodeWithTag(actionCardFormButtonTag("confirm"), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG, useUnmergedTree = true)
                .assertExists()
                .assertHeightIsAtLeast(ActionCardFormButtonUndoRowMinHeight)
            onNodeWithTag(ACTION_CARD_FORM_BUTTONS_NOTE_TAG, useUnmergedTree = true).assertExists()
            onNodeWithTag(ACTION_CARD_FORM_BUTTONS_UNDO_TAG, useUnmergedTree = true).performClick()
            waitForIdle()
            assertTrue(intents.none { it is ThreadActionCardSpecIntent.SubmitFormButton })
            onNodeWithTag(actionCardFormButtonTag("decline"), useUnmergedTree = true).assertExists()

            // Tapping Decline and letting the 1.5s Undo elapse dispatches SubmitFormButton.
            onNodeWithTag(actionCardFormButtonTag("decline"), useUnmergedTree = true).performClick()
            mainClock.advanceTimeBy(QUESTION_SUBMIT_UNDO_MS + 100L)
            waitForIdle()
            val submit = intents.filterIsInstance<ThreadActionCardSpecIntent.SubmitFormButton>().single()
            assertEquals("prepared_request_v1", submit.formId)
            assertEquals("decision", submit.fieldName)
            assertEquals("decline", submit.buttonValue)
        }

    @Test
    fun otherViewerAndReconfirmCardDoNotShowButtonsOrButtonsNote() =
        runRobolectricComposeUiTest {
            val card = cardWithInlineButtons()
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = otherViewerId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "m-other",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = {},
                        )
                    }
                }
            }
            onAllNodesWithTag(ACTION_CARD_FORM_BUTTONS_NOTE_TAG, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(actionCardFormButtonTag("decline"), useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(actionCardFormButtonTag("confirm"), useUnmergedTree = true).assertCountEquals(0)
            onNodeWithText("Waiting\u00A0on Ada Lovelace to\u00A0answer", useUnmergedTree = true).assertExists()
        }

    @Test
    fun reconfirmCardSuppressesInlineButtonsAndShowsSingleReconfirmButton() =
        runRobolectricComposeUiTest {
            val card = cardWithInlineButtons(state = "reconfirm_required")
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            var tapped: String? = null
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = deciderId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "m-reconfirm",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = { tapped = it },
                        )
                    }
                }
            }
            onAllNodesWithTag(ACTION_CARD_FORM_BUTTONS_NOTE_TAG, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(actionCardFormButtonTag("decline"), useUnmergedTree = true).assertCountEquals(0)
            onNodeWithTag("action-card-button-decide", useUnmergedTree = true).assertExists().performClick()
            assertEquals("decide", tapped)
        }

    @Test
    fun confirmButtonsOpenPlainBodyForNonDestructiveAndDangerBannerForDestructiveAndSubmitOnConfirm() =
        runRobolectricComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val submitted = mutableListOf<ExecuteActionFormBody?>()
                val store =
                    ThreadActionCardSpecStore(
                        scope = scope,
                        execute = { _, card, form ->
                            submitted += form
                            DataResult.Content(ActionCardExecuteOutcome.Executed(card.copy(state = "executed")))
                        },
                        applyCard = { _, _ -> },
                    )
                val nonDestructiveCard =
                    cardWithInlineButtons(
                        buttonsJson =
                            """[
                              { "value": "decline", "quiet": true },
                              {
                                "value": "confirm",
                                "confirm": {
                                  "title": { "key": "actionCard.test.stopTitle", "text": { "en": "Stop builder" } },
                                  "lines": [
                                    { "key": "actionCard.test.line1", "text": { "en": "Active turns will stop." } },
                                    { "key": "actionCard.test.line2", "text": { "en": "Pending tasks stay queued." } },
                                    { "key": "actionCard.test.line1Dup", "text": { "en": "Active turns will stop." } }
                                  ]
                                }
                              }
                            ]""",
                        buttonsNoteJson = null,
                    )
                val destructiveCard =
                    cardWithInlineButtons(
                        buttonsJson =
                            """[
                              { "value": "decline", "quiet": true },
                              {
                                "value": "confirm",
                                "confirm": {
                                  "title": { "key": "actionCard.test.archiveTitle", "text": { "en": "Archive builder" } },
                                  "lines": [
                                    { "key": "actionCard.test.archiveLine", "text": { "en": "It stops and cannot be restored. Its workspace stays." } }
                                  ],
                                  "destructive": true
                                }
                              }
                            ]""",
                        buttonsNoteJson = null,
                    )
                val nonDestructiveSpec = assertNotNull(nonDestructiveCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
                val destructiveSpec = assertNotNull(destructiveCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
                var activeCard = nonDestructiveCard
                var activeSpec = nonDestructiveSpec
                var useDestructive by mutableStateOf(false)

                setContent {
                    val state by store.state.collectAsState()
                    activeCard = if (useDestructive) destructiveCard else nonDestructiveCard
                    activeSpec = if (useDestructive) destructiveSpec else nonDestructiveSpec
                    RaftTheme(appearance = RaftAppearance.Light) {
                        CompositionLocalProvider(
                            LocalThreadViewerServerId provides "srv-1",
                            LocalThreadActionCardNames provides names,
                            LocalThreadActionCardSpecHost provides
                                ThreadActionCardSpecHost(
                                    viewerUserId = deciderId,
                                    state = store.state,
                                    onIntent = store::dispatch,
                                ),
                        ) {
                            ThreadActionCardSpecView(
                                messageId = if (useDestructive) "m-red" else "m-orange",
                                card = activeCard,
                                spec = activeSpec,
                                commitEnabled = true,
                                typedPending = false,
                                executedTimeLabel = null,
                                onAction = {},
                            )
                            state.formButtonConfirm?.let { dialogState ->
                                ThreadActionCardSpecFormButtonConfirmDialog(
                                    state = dialogState,
                                    onIntent = store::dispatch,
                                )
                            }
                        }
                    }
                }

                // Orange (non-destructive) confirm: deduplicated plain bulleted consequences, NO danger banner.
                onNodeWithTag(actionCardFormButtonTag("confirm"), useUnmergedTree = true).performClick()
                waitForIdle()
                onNodeWithTag(ACTION_CARD_FORM_BUTTON_CONFIRM_DIALOG_TAG, useUnmergedTree = true).assertExists()
                onNodeWithText("Stop builder", useUnmergedTree = true).assertExists()
                onAllNodesWithText("Active turns will stop.", useUnmergedTree = true).assertCountEquals(1)
                onNodeWithText("Pending tasks stay queued.", useUnmergedTree = true).assertExists()
                onAllNodesWithTag(ACTION_CARD_FORM_BUTTON_CONFIRM_BANNER_TAG, useUnmergedTree = true).assertCountEquals(0)
                onNodeWithText("Cancel", useUnmergedTree = true).performClick()
                waitForIdle()
                assertTrue(submitted.isEmpty())

                // Red (destructive) confirm: consequences inside Destructive banner, confirms and submits form value.
                useDestructive = true
                waitForIdle()
                onNodeWithTag(actionCardFormButtonTag("confirm"), useUnmergedTree = true).performClick()
                waitForIdle()
                onNodeWithTag(ACTION_CARD_FORM_BUTTON_CONFIRM_DIALOG_TAG, useUnmergedTree = true).assertExists()
                onNodeWithText("Archive builder", useUnmergedTree = true).assertExists()
                onNodeWithTag(ACTION_CARD_FORM_BUTTON_CONFIRM_BANNER_TAG, useUnmergedTree = true).assertExists()
                onNodeWithTag(ACTION_CARD_FORM_BUTTON_CONFIRM_SUBMIT_TAG, useUnmergedTree = true).performClick()
                waitForIdle()
                assertEquals(
                    listOf<ExecuteActionFormBody?>(
                        ExecuteActionFormBody("prepared_request_v1", mapOf("decision" to ActionCardFormValue.Text("confirm"))),
                    ),
                    submitted,
                )
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun invalidButtonsOrBadButtonsNoteFallsBackToFormSheetButtonWithoutDroppingCard() =
        runRobolectricComposeUiTest {
            val card = cardWithInlineButtons(buttonsNoteJson = "\"plain string not a Msg\"")
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            var tapped: String? = null
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = deciderId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "m-fallback",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = { tapped = it },
                        )
                    }
                }
            }
            onAllNodesWithTag(ACTION_CARD_FORM_BUTTONS_NOTE_TAG, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithTag(actionCardFormButtonTag("decline"), useUnmergedTree = true).assertCountEquals(0)
            onNodeWithTag("action-card-button-decide", useUnmergedTree = true).assertExists().performClick()
            assertEquals("decide", tapped)
        }

    @Test
    fun sameFrameUnmountDuringUndoWhenReadOnlyOrReconfirmRequiredDoesNotFlushSubmit() =
        runRobolectricComposeUiTest {
            val preparedCard = cardWithInlineButtons(state = "prepared")
            val reconfirmCard = cardWithInlineButtons(state = "reconfirm_required")
            val preparedSpec = assertNotNull(preparedCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            val reconfirmSpec = assertNotNull(reconfirmCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            val intents = mutableListOf<ThreadActionCardSpecIntent>()
            var commitEnabled by mutableStateOf(true)
            var activeCard by mutableStateOf(preparedCard)
            var activeSpec by mutableStateOf(preparedSpec)

            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides
                            ThreadActionCardSpecHost(
                                viewerUserId = deciderId,
                                onIntent = { intents += it },
                            ),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "m-unmount",
                            card = activeCard,
                            spec = activeSpec,
                            commitEnabled = commitEnabled,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = {},
                        )
                    }
                }
            }

            // Enter 1.5s Undo, then flip commitEnabled -> false in the same frame: unmounts row without flushing.
            onNodeWithTag(actionCardFormButtonTag("decline"), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG, useUnmergedTree = true).assertExists()
            commitEnabled = false
            waitForIdle()
            onAllNodesWithTag(ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG, useUnmergedTree = true).assertCountEquals(0)
            assertTrue(intents.none { it is ThreadActionCardSpecIntent.SubmitFormButton })

            // Re-enable, enter Undo again, then transition card to reconfirm_required: unmounts row without flushing.
            commitEnabled = true
            waitForIdle()
            onNodeWithTag(actionCardFormButtonTag("confirm"), useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG, useUnmergedTree = true).assertExists()
            activeCard = reconfirmCard
            activeSpec = reconfirmSpec
            waitForIdle()
            onAllNodesWithTag(ACTION_CARD_FORM_BUTTONS_UNDO_ROW_TAG, useUnmergedTree = true).assertCountEquals(0)
            onNodeWithTag("action-card-button-decide", useUnmergedTree = true).assertExists()
            assertTrue(intents.none { it is ThreadActionCardSpecIntent.SubmitFormButton })
        }
}
