package build.raft.app

import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.parseActionCardSpec
import build.raft.app.thread.ACTION_CARD_PLAIN_CLOSE_LABEL_KEY
import build.raft.app.thread.ActionCardButtonPlacement
import build.raft.app.thread.actionCardButtonPlacement
import build.raft.app.thread.headerCloseButtonId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.Json

/**
 * Which `close` button a plain card draws as the question card's header `×` (raft-design #1669,
 * #triage:#839): only `kind: close` with the label key the server's `withPlainCardClose` writes
 * (`actionCard.verb.closeCard`). Any other close, or a button this rule does not recognise, stays
 * in the button row; never chosen by its words or its place in the row.
 */
class ActionCardPlainCloseRuleTest {
    private fun button(key: String, en: String, action: ActionCardSpecAction) =
        ActionCardSpecButton(label = ActionCardSpecMsg(key = key, text = mapOf("en" to en)), action = action)

    @Test
    fun closeCardKeyOnACloseButtonGoesToTheHeader() {
        assertEquals("actionCard.verb.closeCard", ACTION_CARD_PLAIN_CLOSE_LABEL_KEY)
        assertEquals(ActionCardButtonPlacement.HeaderClose, actionCardButtonPlacement(button(ACTION_CARD_PLAIN_CLOSE_LABEL_KEY, "Close", ActionCardSpecAction.Close)))
        // The words do not matter: a translated label with the same key is the same Close.
        assertEquals(ActionCardButtonPlacement.HeaderClose, actionCardButtonPlacement(button(ACTION_CARD_PLAIN_CLOSE_LABEL_KEY, "关闭", ActionCardSpecAction.Close)))
    }

    @Test
    fun anotherCloseStaysInTheRow() {
        // An invite card's Decline / Not now is a close too, but its own refusal: it stays a row button.
        assertEquals(ActionCardButtonPlacement.ButtonRow, actionCardButtonPlacement(button("actionCard.inviteExternal.decline", "Not now", ActionCardSpecAction.Close)))
        // A close labelled "Close" under another key is not recognised by its words.
        assertEquals(ActionCardButtonPlacement.ButtonRow, actionCardButtonPlacement(button("actionCard.test.close", "Close", ActionCardSpecAction.Close)))
    }

    @Test
    fun unknownStaysInTheRow() {
        // The closeCard key on something that is not a close (or a close this build strips to Unsupported / Open in web) is never moved.
        assertEquals(ActionCardButtonPlacement.ButtonRow, actionCardButtonPlacement(button(ACTION_CARD_PLAIN_CLOSE_LABEL_KEY, "Close", ActionCardSpecAction.Unsupported("close"))))
        assertEquals(ActionCardButtonPlacement.ButtonRow, actionCardButtonPlacement(button(ACTION_CARD_PLAIN_CLOSE_LABEL_KEY, "Close", ActionCardSpecAction.OpenInWeb)))
        assertEquals(ActionCardButtonPlacement.ButtonRow, actionCardButtonPlacement(button(ACTION_CARD_PLAIN_CLOSE_LABEL_KEY, "Close", ActionCardSpecAction.Execute())))
        assertEquals(ActionCardButtonPlacement.ButtonRow, actionCardButtonPlacement(button("actionCard.verb.somethingNew", "Close", ActionCardSpecAction.Close)))
    }

    @Test
    fun headerCloseIdIsFoundByKeyWhereverTheButtonSits() {
        // The Close first in the row, not last: found by its key, not its position.
        val card =
            assertNotNull(
                parseActionCardSpec(
                    Json.parseToJsonElement(
                        """
                        {"catalog":"action-card.v1","title":{"key":"actionCard.test.t","text":{"en":"Create channel"}},
                         "spec":{"root":"root","elements":{
                           "root":{"type":"Stack","props":{"direction":"column"},"children":["actions"]},
                           "actions":{"type":"Stack","props":{"direction":"row","wrap":true,"role":"actions"},"children":["anything","go"]},
                           "anything":{"type":"Button","props":{"label":{"key":"actionCard.verb.closeCard","text":{"en":"Close"}},"emphasis":"secondary","action":{"kind":"close"}}},
                           "go":{"type":"Button","props":{"label":{"key":"actionCard.verb.createChannel","text":{"en":"Create channel"}},"emphasis":"primary","action":{"kind":"execute"}}}
                         }}}
                        """.trimIndent(),
                    ),
                ),
            )
        assertEquals("anything", card.spec.headerCloseButtonId())

        val declineOnly =
            assertNotNull(
                parseActionCardSpec(
                    Json.parseToJsonElement(
                        """
                        {"catalog":"action-card.v1","title":{"key":"actionCard.test.t","text":{"en":"Invite"}},
                         "spec":{"root":"root","elements":{
                           "root":{"type":"Stack","props":{"direction":"column"},"children":["actions"]},
                           "actions":{"type":"Stack","props":{"direction":"row","wrap":true,"role":"actions"},"children":["closeCard"]},
                           "closeCard":{"type":"Button","props":{"label":{"key":"actionCard.inviteExternal.decline","text":{"en":"Not now"}},"emphasis":"secondary","action":{"kind":"close"}}}
                         }}}
                        """.trimIndent(),
                    ),
                ),
            )
        // The element id is the server's "closeCard" here, but the key is not: still the row.
        assertNull(declineOnly.spec.headerCloseButtonId())
    }
}
