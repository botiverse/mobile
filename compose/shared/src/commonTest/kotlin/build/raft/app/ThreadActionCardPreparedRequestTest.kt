package build.raft.app

import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecIcon
import build.raft.app.data.CardStack
import build.raft.app.data.PreparedRequestActionCardType
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.isPreparedRequestAction
import build.raft.app.data.isRegressingActionCardState
import build.raft.app.data.isTerminalState
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.thread.RaftActionCardStatus
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.actionCardExpiredLine
import build.raft.app.thread.actionCardSpecStatus
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.icon
import build.raft.app.thread.preparedRequestAddressedToViewer
import build.raft.app.thread.threadActionCardSpecPress
import build.raft.app.thread.withoutAddressedCardActionButtons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class ThreadActionCardPreparedRequestTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val deciderId = "8C1D3E5F-0A2B-4C6D-8E9F-0123456789AB"
    private val otherUserId = "11111111-2222-4333-8444-555555555555"

    private fun wireCard(
        state: String = "prepared",
        includeLinkButton: Boolean = false,
        resultJson: String? = null,
    ): ThreadActionCard {
        val actionsChildren = if (includeLinkButton) """["decide","inspect"]""" else """["decide"]"""
        val linkElement =
            if (includeLinkButton) {
                ""","inspect":{"type":"Button","props":{"label":{"key":"actionCard.openAgent","text":{"en":"Open agent"}},"action":{"kind":"navigate","target":{"kind":"agent","id":"22222222-3333-4444-8555-666666666666"}}}}"""
            } else {
                ""
            }
        val wireResultField = resultJson?.let { """, "result": $it""" }.orEmpty()
        val payload =
            """
            {
              "kind": "action-card",
              "state": "$state",
              "expiresAt": "2026-12-26T00:00:00.000Z",
              "requesterAgentId": "agent-1"$wireResultField,
              "action": {
                "type": "request:prepare",
                "addressee": { "kind": "user", "userId": "$deciderId", "handle": "Alice" }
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
                      "actions": { "type": "Stack", "props": { "direction": "row", "role": "actions" }, "children": $actionsChildren },
                      "decide": {
                        "type": "Button",
                        "props": {
                          "label": { "key": "actionCard.preparedRequest.startAgent.verb", "text": { "en": "Start agent" } },
                          "action": { "kind": "open_form", "form": "prepared_request_v1" }
                        }
                      }$linkElement
                    }
                  },
                  "forms": {
                    "prepared_request_v1": {
                      "title": { "key": "actionCard.assistantOwnerAction.form.title", "text": { "en": "Decide request" } },
                      "submitLabel": { "key": "actionCard.assistantOwnerAction.form.submit", "text": { "en": "Submit" } },
                      "submitLabels": {
                        "field": "decision",
                        "labels": {
                          "confirm": { "key": "actionCard.preparedRequest.startAgent.verb", "text": { "en": "Start agent" } },
                          "decline": { "key": "actionCard.assistantOwnerAction.form.decline", "text": { "en": "Decline" } }
                        }
                      },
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
                  }
                }
              }
            }
            """.trimIndent()
        return assertNotNull(json.decodeFromString(WireActionCardMetadata.serializer(), payload).toThreadActionCard())
    }

    @Test
    fun preparedRequestWireMetadataAndSpecRenderNativelyWithoutWebFallback() {
        val card = wireCard()
        assertTrue(card.isPreparedRequestAction)
        assertEquals(PreparedRequestActionCardType, card.type)
        assertEquals(deciderId, card.questionAddresseeUserId)
        assertEquals("Alice", card.questionAddresseeHandle)
        assertFalse(card.questionAsksAnyone)

        val roundTrip = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertEquals(card, roundTrip)

        val rendered = assertNotNull(roundTrip.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        assertEquals(ActionCardSpecIcon.Shield, rendered.icon)
        val decide = assertIs<ActionCardSpecButton>(rendered.spec.element("decide"))
        assertIs<ActionCardSpecAction.OpenForm>(decide.action)
        assertEquals(ThreadActionCardSpecPress.Store, threadActionCardSpecPress(roundTrip, rendered, "decide"))
    }

    @Test
    fun preparedRequestAddressedToViewerIsCaseInsensitiveAndFailClosed() {
        val card = wireCard()
        assertTrue(card.preparedRequestAddressedToViewer(deciderId))
        assertTrue(card.preparedRequestAddressedToViewer(deciderId.lowercase()))
        assertTrue(card.preparedRequestAddressedToViewer("  ${deciderId.lowercase()}  "))
        assertFalse(card.preparedRequestAddressedToViewer(otherUserId))
        assertFalse(card.preparedRequestAddressedToViewer(null))
        assertFalse(card.preparedRequestAddressedToViewer("   "))
        assertFalse(card.copy(questionAddresseeUserId = null).preparedRequestAddressedToViewer(deciderId))
    }

    @Test
    fun withoutAddressedCardActionButtonsDropsFormAndExecuteButtonsAndEmptiedStack() {
        val card = wireCard(includeLinkButton = false)
        val rendered = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        val stripped = rendered.spec.withoutAddressedCardActionButtons()
        assertNull(stripped.element("decide"))
        assertNull(stripped.element("actions"))
        assertNotNull(stripped.element("field0"))
        val root = assertIs<CardStack>(stripped.element("root"))
        assertEquals(listOf("properties"), root.children)
    }

    @Test
    fun withoutAddressedCardActionButtonsKeepsNavigationLinks() {
        val card = wireCard(includeLinkButton = true)
        val rendered = assertNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        val stripped = rendered.spec.withoutAddressedCardActionButtons()
        assertNull(stripped.element("decide"))
        val actions = assertIs<CardStack>(stripped.element("actions"))
        assertEquals(listOf("inspect"), actions.children)
        assertNotNull(stripped.element("inspect"))
    }

    @Test
    fun preparedRequestWithdrawnAndDeclinedStatesAreTerminalAndCannotRegress() {
        val withdrawn = wireCard(state = "withdrawn")
        assertTrue(withdrawn.isWithdrawn)
        assertTrue(withdrawn.hasEnded)
        assertTrue(withdrawn.isTerminalState)
        assertEquals(RaftActionCardStatus.Withdrawn, withdrawn.actionCardSpecStatus())

        val open = wireCard(state = "prepared")
        assertTrue(isRegressingActionCardState(withdrawn.toMessageMetadata(), open.toMessageMetadata()))

        val declined = wireCard(state = "declined")
        assertTrue(declined.isDeclined)
        assertFalse(declined.isExpired)
        assertTrue(declined.hasEnded)
        assertTrue(declined.isTerminalState)
        assertEquals(RaftActionCardStatus.Declined, declined.actionCardSpecStatus())
        assertTrue(isRegressingActionCardState(declined.toMessageMetadata(), open.toMessageMetadata()))

        val expired = wireCard(state = "expired")
        assertTrue(expired.isExpired)
        assertFalse(expired.isDeclined)
        assertFalse(expired.isUnrunnablePreparedRequest)
        assertTrue(expired.hasEnded)
        assertTrue(expired.isTerminalState)
        assertEquals(RaftActionCardStatus.Expired, expired.actionCardSpecStatus())
    }

    @Test
    fun unrunnablePreparedRequestCardShowsClosedStatusAndOmitsExpiredLine() {
        val archived =
            wireCard(
                state = "expired",
                resultJson = """{"kind":"prepared-request","outcome":"changed_since_prepared","note":"agent_archived"}""",
            )
        assertTrue(archived.isExpired)
        assertFalse(archived.isClosed)
        assertFalse(archived.isDeclined)
        assertTrue(archived.isUnrunnablePreparedRequest)
        assertEquals("agent_archived", archived.resultNote)
        assertTrue(archived.hasEnded)
        assertTrue(archived.isTerminalState)
        assertEquals(RaftActionCardStatus.Closed, archived.actionCardSpecStatus())
        assertNull(archived.actionCardExpiredLine(viewerUserId = deciderId, requesterName = null) { "12-26 00:00" })

        val roundTrip = assertNotNull(actionCardFromMessageMetadata(archived.toMessageMetadata()))
        assertEquals(archived, roundTrip)
        assertTrue(roundTrip.isUnrunnablePreparedRequest)
        assertEquals(RaftActionCardStatus.Closed, roundTrip.actionCardSpecStatus())

        val nameTaken =
            wireCard(
                state = "expired",
                resultJson = """{"kind":"prepared-request","outcome":"changed_since_prepared","note":"agent_name_taken"}""",
            )
        assertTrue(nameTaken.isUnrunnablePreparedRequest)
        assertEquals(RaftActionCardStatus.Closed, nameTaken.actionCardSpecStatus())

        // changed_since_prepared without note stays Expired (matches web metadata.result.note !== undefined).
        val changedWithoutNote =
            wireCard(
                state = "expired",
                resultJson = """{"kind":"prepared-request","outcome":"changed_since_prepared"}""",
            )
        assertFalse(changedWithoutNote.isUnrunnablePreparedRequest)
        assertEquals(RaftActionCardStatus.Expired, changedWithoutNote.actionCardSpecStatus())
        assertNotNull(changedWithoutNote.actionCardExpiredLine(viewerUserId = deciderId, requesterName = null) { "12-26 00:00" })

        // Executed success with note stays Executed / Done.
        val executedNotRunning =
            wireCard(
                state = "executed",
                resultJson = """{"kind":"prepared-request","outcome":"success","note":"not_running"}""",
            )
        assertFalse(executedNotRunning.isUnrunnablePreparedRequest)
        assertEquals(RaftActionCardStatus.Executed, executedNotRunning.actionCardSpecStatus())

        // Server-declined prepared request stays Declined.
        val declined =
            wireCard(
                state = "expired",
                resultJson = """{"kind":"prepared-request","outcome":"declined"}""",
            )
        assertFalse(declined.isUnrunnablePreparedRequest)
        assertTrue(declined.isDeclined)
        assertEquals(RaftActionCardStatus.Declined, declined.actionCardSpecStatus())

        // Blank or non-string result.note does not trigger unrunnable Closed status.
        for (rawNote in listOf("\"\"", "\"   \"", "123")) {
            val badNote =
                wireCard(
                    state = "expired",
                    resultJson = """{"kind":"prepared-request","outcome":"changed_since_prepared","note":$rawNote}""",
                )
            assertNull(badNote.resultNote)
            assertFalse(badNote.isUnrunnablePreparedRequest)
            assertEquals(RaftActionCardStatus.Expired, badNote.actionCardSpecStatus())
        }

        // Non-request:prepare card with changed_since_prepared + note stays Expired.
        val nonPreparedCard = archived.copy(type = "agent:stop")
        assertFalse(nonPreparedCard.isPreparedRequestAction)
        assertFalse(nonPreparedCard.isUnrunnablePreparedRequest)
        assertEquals(RaftActionCardStatus.Expired, nonPreparedCard.actionCardSpecStatus())
    }
}
