package build.raft.app.data

import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * A card press under a confirmation version the card has moved past: 409 with shared
 * `ActionCardConfirmationVersionMismatchBody` (botiverse/slock #18929, staging 5d9bd1547:
 * routes/actions.ts `handleError`, actionCardConversionService `actionCardConversionRefusalBody`,
 * productFeedback `sendFeedbackCardRefusal`). Read the same way on every route that takes a
 * confirmation version: the card it carries (its current `confirmationVersion`) rides on the
 * error to redraw from; without it the refusal stands alone.
 */
class ActionCardVersionMismatchApiTest {
    private val currentCard =
        """{"kind":"action-card","state":"prepared","confirmationVersion":4,"action":{"type":"channel:create","name":"review"}}"""

    private fun mismatchBody(metadata: String? = currentCard, errorCode: Boolean = true): String =
        buildString {
            append("""{"error":"This action card confirmation is stale; reconfirm the card and retry.","code":"CONFIRMATION_VERSION_MISMATCH"""")
            if (errorCode) append(""","errorCode":"CONFIRMATION_VERSION_MISMATCH"""")
            if (metadata != null) append(""","metadata":$metadata""")
            append("}")
        }

    /** The production transport: a non-2xx body in `errorBodyText`, `bodyText` null. */
    private fun refusal(body: String, code: Int = 409) = HomeNetworkResponse(code = code, bodyText = null, errorBodyText = body)

    private class ActionsTransport(private val response: HomeNetworkResponse) : RaftIntegrationsActionsPushApi {
        val executed = mutableListOf<String>()
        val marked = mutableListOf<String>()

        override suspend fun executeAction(messageId: MessageId, body: String): HomeNetworkResponse {
            executed += body
            return response
        }

        override suspend fun markActionExecuted(messageId: MessageId, body: String): HomeNetworkResponse {
            marked += body
            return response
        }

        private fun unused(): Nothing = error("not used")
        override suspend fun integrationsOverview() = unused()
        override suspend fun integrationClients() = unused()
        override suspend fun createIntegrationClient(body: String) = unused()
        override suspend fun approveIntegrationRequest(requestId: String, body: String) = unused()
        override suspend fun denyIntegrationRequest(requestId: String) = unused()
        override suspend fun revokeIntegrationGrant(grantId: String) = unused()
        override suspend fun agentIntegrations(agentId: MemberId) = unused()
        override suspend fun emitActionEvent(messageId: MessageId, body: String) = unused()
        override suspend fun reconfirmAction(messageId: MessageId) = unused()
        override suspend fun pushVapidKey() = unused()
        override suspend fun recordPushPromptEvent(body: String) = unused()
        override suspend fun subscribePush(body: String) = unused()
        override suspend fun unsubscribePush(body: String) = unused()
        override suspend fun testPush() = unused()
    }

    @Test
    fun theRefusalIsReadWithTheCardWithoutItAndOnlyAsA409OfThatCode() {
        val withCard = assertNotNull(refusal(mismatchBody()).actionCardVersionMismatchOrNull())
        val card = assertNotNull(withCard.card)
        assertEquals(4, card.confirmationVersion)
        assertEquals("prepared", card.state)
        assertEquals("channel:create", card.type)
        // Card gone, not theirs to see, or an older server: the refusal alone.
        assertNull(assertNotNull(refusal(mismatchBody(metadata = null)).actionCardVersionMismatchOrNull()).card)
        // POST /api/product-feedback names it in `code` only.
        assertNotNull(refusal(mismatchBody(errorCode = false)).actionCardVersionMismatchOrNull()?.card)
        // A body the transport left in `bodyText` reads the same.
        assertNotNull(HomeNetworkResponse(code = 409, bodyText = mismatchBody()).actionCardVersionMismatchOrNull()?.card)
        // Anything else is not this refusal.
        assertNull(refusal(mismatchBody(), code = 400).actionCardVersionMismatchOrNull())
        assertNull(refusal("""{"error":"x","errorCode":"ALREADY_EXECUTED","metadata":$currentCard}""").actionCardVersionMismatchOrNull())
        assertNull(refusal("not json").actionCardVersionMismatchOrNull())
        assertNull(refusal("").actionCardVersionMismatchOrNull())
    }

    @Test
    fun anExecuteRefusedForAStaleVersionCarriesTheCardAsItIsNow() = runTest {
        val transport = ActionsTransport(refusal(mismatchBody()))
        val client = RaftIntegrationsActionsPushApiClient(transport)
        val body = buildExecuteActionBody(expectedState = "prepared", expectedConfirmationVersion = 3)

        // A spec card's execute: an error (not a form refusal), with the card to redraw from.
        val spec = assertIs<DataResult.Error>(client.executeActionCardSpec(MessageId("m-1"), body)).error
        assertTrue(spec.isActionCardVersionMismatch())
        assertEquals(ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE, spec.serverCode)
        assertEquals(4, spec.currentActionCard?.confirmationVersion)
        assertEquals(409, spec.actionCardHttpStatusOrNull())
        assertEquals("This action card confirmation is stale; reconfirm the card and retry.", spec.serverMessage)
        assertFalse(spec.isActionCardExpiredRefusal())
        // A typed card's execute and a mark-executed answer the same way.
        assertEquals(4, assertIs<DataResult.Error>(client.executeAction(MessageId("m-1"), body)).error.currentActionCard?.confirmationVersion)
        assertEquals(4, assertIs<DataResult.Error>(client.markActionExecuted(MessageId("m-1"), "{}")).error.currentActionCard?.confirmationVersion)
        // Each was sent once; nothing pressed again.
        assertEquals(2, transport.executed.size)
        assertEquals(1, transport.marked.size)
    }

    @Test
    fun anExecuteRefusedWithoutTheCardIsStillAStaleVersionRefusal() = runTest {
        val client = RaftIntegrationsActionsPushApiClient(ActionsTransport(refusal(mismatchBody(metadata = null))))
        val error =
            assertIs<DataResult.Error>(
                client.executeActionCardSpec(MessageId("m-1"), buildExecuteActionBody(expectedState = "prepared", expectedConfirmationVersion = 3)),
            ).error
        assertTrue(error.isActionCardVersionMismatch())
        assertNull(error.currentActionCard)
        // Another 409 stays as it was.
        val other =
            assertIs<DataResult.Error>(
                RaftIntegrationsActionsPushApiClient(ActionsTransport(refusal("""{"error":"Frozen","errorCode":"action_card_conversion_frozen"}""")))
                    .executeAction(MessageId("m-1"), "{}"),
            ).error
        assertFalse(other.isActionCardVersionMismatch())
        assertNull(other.currentActionCard)
    }

    @Test
    fun anExternalAgentConfirmRefusedForAStaleVersionCarriesTheCard() {
        val choice = ExternalAgentCardChoice(name = "deploy-bot", description = "", runBy = ExternalAgentRunBy.Human, channelIds = emptySet())
        val error = assertIs<DataResult.Error>(refusal(mismatchBody()).toCreateExternalAgentOutcome(choice)).error
        assertTrue(error.isActionCardVersionMismatch())
        assertEquals(4, error.currentActionCard?.confirmationVersion)
        val bare = assertIs<DataResult.Error>(refusal(mismatchBody(metadata = null)).toCreateExternalAgentOutcome(choice)).error
        assertTrue(bare.isActionCardVersionMismatch())
        assertNull(bare.currentActionCard)
    }

    @Test
    fun aFeedbackCardSendNamesItInCodeAndTheFormSaysTheCardChanged() {
        // slock productFeedback `sendFeedbackCardRefusal`: `{ error, code, metadata? }`, no errorCode.
        val failure = feedbackFailureOf(409, mismatchBody(errorCode = false))
        assertEquals(ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE, failure.code)
        assertEquals(409, failure.httpStatus)
    }
}
