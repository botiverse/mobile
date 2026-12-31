package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toThreadActionCard
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.actionCardSpecToRender
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp")
class ActionCardPreparedRequestUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val json = Json { ignoreUnknownKeys = true }
    private var previousLocale = StringDesc.localeType

    private val deciderId = "8C1D3E5F-0A2B-4C6D-8E9F-0123456789AB"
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

    private fun preparedRequestCard(
        state: String = "prepared",
        addresseeUserId: String = deciderId,
        addresseeHandle: String? = "ada_handle",
        withDeclinedResult: Boolean = false,
        wireResultJson: String? = null,
        specResultText: String? = null,
        expiresAt: String? = null,
    ): ThreadActionCard {
        val handleField = addresseeHandle?.let { """, "handle": "$it"""" }.orEmpty()
        val expiresAtField = expiresAt?.let { """, "expiresAt": "$it"""" }.orEmpty()
        val wireResultField = wireResultJson?.let { """, "result": $it""" }.orEmpty()
        val resolvedResultText = specResultText ?: if (withDeclinedResult) "Declined" else null
        val resultBlock =
            if (resolvedResultText != null) {
                """
                ,"result": {
                  "root": "resRoot",
                  "elements": {
                    "resRoot": {
                      "type": "Text",
                      "props": {
                        "text": { "key": "actionCard.result.assistantOwnerAction.declined", "text": { "en": "$resolvedResultText" } }
                      }
                    }
                  }
                }
                """.trimIndent()
            } else {
                ""
            }
        val payload =
            """
            {
              "kind": "action-card",
              "state": "$state"$expiresAtField$wireResultField,
              "requesterAgentId": "agent-1",
              "sourceServerId": "srv-1",
              "action": {
                "type": "request:prepare",
                "addressee": { "kind": "user", "userId": "$addresseeUserId"$handleField }
              },
              "presentation": {
                "card": {
                  "catalog": "action-card.v1",
                  "icon": "shield",
                  "title": { "key": "actionCard.preparedRequest.startAgent.title", "text": { "en": "Start @builder" } },
                  "spec": {
                    "root": "root",
                    "elements": {
                      "root": { "type": "Stack", "props": { "direction": "column" }, "children": ["properties", "actions"] },
                      "properties": { "type": "Stack", "props": { "direction": "column" }, "children": ["field0"] },
                      "field0": {
                        "type": "Field",
                        "props": {
                          "label": { "key": "actionCard.field.agent", "text": { "en": "Agent" } },
                          "value": "@builder"
                        }
                      },
                      "actions": { "type": "Stack", "props": { "direction": "row", "role": "actions" }, "children": ["decide"] },
                      "decide": {
                        "type": "Button",
                        "props": {
                          "label": { "key": "actionCard.preparedRequest.startAgent.verb", "text": { "en": "Start agent" } },
                          "action": { "kind": "open_form", "form": "prepared_request_v1" }
                        }
                      }
                    }
                  },
                  "forms": {
                    "prepared_request_v1": {
                      "title": { "key": "actionCard.assistantOwnerAction.form.title", "text": { "en": "Decide request" } },
                      "submitLabel": { "key": "actionCard.assistantOwnerAction.form.submit", "text": { "en": "Submit" } },
                      "fields": [
                        {
                          "type": "Select",
                          "name": "decision",
                          "label": { "key": "actionCard.assistantOwnerAction.form.decision", "text": { "en": "Decision" } },
                          "required": true,
                          "options": [
                            { "value": "confirm", "label": { "key": "actionCard.preparedRequest.startAgent.verb", "text": { "en": "Start agent" } } },
                            { "value": "decline", "label": { "key": "actionCard.assistantOwnerAction.form.decline", "text": { "en": "Decline" } } }
                          ]
                        }
                      ]
                    }
                  }$resultBlock
                }
              }
            }
            """.trimIndent()
        return assertNotNull(json.decodeFromString(WireActionCardMetadata.serializer(), payload).toThreadActionCard())
    }

    @Test
    fun namedDeciderSeesNativeActionButtonAndCanTapIt() =
        runRobolectricComposeUiTest {
            val card = preparedRequestCard()
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            var tappedElement: String? = null
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = deciderId.lowercase()),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-1",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = { tappedElement = it },
                        )
                    }
                }
            }
            onNodeWithText("Start @builder", useUnmergedTree = true).assertExists()
            onNodeWithText("Start agent", useUnmergedTree = true).assertExists().performClick()
            assertEquals("decide", tappedElement)
            onAllNodesWithText("Open in web", useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("Waiting\u00A0on Ada Lovelace to\u00A0answer", useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("Waiting for Ada Lovelace to confirm.", useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun otherViewerSeesWaitingOnNamedPersonStaysOpenAndStripsActionButton() =
        runRobolectricComposeUiTest {
            val card = preparedRequestCard()
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = otherViewerId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-2",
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
            // "Waiting" in the header, "Waiting on Ada Lovelace to answer" where Decide was (design B, #proj-raft-ui:#337);
            // the card stays open by default, no duplicate subtitle, Decide stripped (#17527).
            onNodeWithText("Waiting", useUnmergedTree = true).assertExists()
            onNodeWithText("Waiting\u00A0on Ada Lovelace to\u00A0answer", useUnmergedTree = true).assertExists()
            onAllNodesWithText("View only", useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("Waiting for Ada Lovelace to confirm.", useUnmergedTree = true).assertCountEquals(0)
            onNodeWithText("@builder", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)
            // Collapse toggle collapses and re-expands the waiting card.
            onNodeWithContentDescription("Show or hide details", useUnmergedTree = true).performClick()
            waitForIdle()
            onAllNodesWithText("@builder", useUnmergedTree = true).assertCountEquals(0)
            onNodeWithContentDescription("Show or hide details", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("@builder", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun otherViewerFallsBackToHandleWhenMemberNotInDirectory() =
        runRobolectricComposeUiTest {
            val card = preparedRequestCard(addresseeUserId = "99999999-2222-4333-8444-555555555555", addresseeHandle = "@carol")
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides ThreadActionCardNameLookup.None,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = otherViewerId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-3",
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
            onNodeWithText("Waiting\u00A0on carol to\u00A0answer", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Waiting for carol to confirm.", useUnmergedTree = true).assertCountEquals(0)
            onNodeWithText("@builder", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun otherViewerFallsBackToSomeoneWhenAddresseeUnknown() =
        runRobolectricComposeUiTest {
            val card = preparedRequestCard(addresseeUserId = "99999999-2222-4333-8444-555555555555", addresseeHandle = null)
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides ThreadActionCardNameLookup.None,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = otherViewerId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-3b",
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
            onNodeWithText("Waiting\u00A0on Someone to\u00A0answer", useUnmergedTree = true).assertExists()
            onNodeWithText("@builder", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun otherViewerBlockedByHigherPriorityReasonFoldsAsViewOnly() =
        runRobolectricComposeUiTest {
            val card = preparedRequestCard()
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides
                            ThreadActionCardSpecHost(
                                viewerUserId = otherViewerId,
                                evaluateCardAccess = { ThreadActionCardBlockedReason.NotMember("general") },
                            ),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-3c",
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
            onNodeWithText("View only", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Waiting\u00A0on Ada Lovelace to\u00A0answer", useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("@builder", useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun declinedCardServedAsExpiredShowsDeclinedResultWhenExpandedWithNoButton() =
        runRobolectricComposeUiTest {
            val card = preparedRequestCard(state = "expired", withDeclinedResult = true)
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = deciderId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-4",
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
            onNodeWithText("Expired", useUnmergedTree = true).assertExists()
            onNodeWithContentDescription("Show or hide details", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Declined", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun unrunnablePreparedRequestShowsClosedStatusAndReasonWithoutExpiredCopy() =
        runRobolectricComposeUiTest {
            val reason = "builder is already archived. Nothing was done."
            val card =
                preparedRequestCard(
                    state = "expired",
                    expiresAt = "2027-01-30T00:00:00.000Z",
                    wireResultJson = """{"kind":"prepared-request","outcome":"changed_since_prepared","note":"agent_archived"}""",
                    specResultText = reason,
                )
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = deciderId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-5",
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
            onNodeWithText("Closed", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Expired", substring = true, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("Closed by", substring = true, useUnmergedTree = true).assertCountEquals(0)
            onNodeWithText(reason, useUnmergedTree = true).assertExists()
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)

            onNodeWithContentDescription("Show or hide details", useUnmergedTree = true).performClick()
            waitForIdle()
            onAllNodesWithText(reason, useUnmergedTree = true).assertCountEquals(1)
            onAllNodesWithText("Expired", substring = true, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("Closed by", substring = true, useUnmergedTree = true).assertCountEquals(0)
            onAllNodesWithText("Start agent", useUnmergedTree = true).assertCountEquals(0)
        }

    @Test
    fun changedSincePreparedWithoutNoteKeepsExpiredStatus() =
        runRobolectricComposeUiTest {
            val card =
                preparedRequestCard(
                    state = "expired",
                    wireResultJson = """{"kind":"prepared-request","outcome":"changed_since_prepared"}""",
                    specResultText = "This changed since it was prepared.",
                )
            val spec = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
            setContent {
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadViewerServerId provides "srv-1",
                        LocalThreadActionCardNames provides names,
                        LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = deciderId),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "msg-6",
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
            onNodeWithText("Expired", useUnmergedTree = true).assertExists()
            onAllNodesWithText("Closed", useUnmergedTree = true).assertCountEquals(0)
        }
}
