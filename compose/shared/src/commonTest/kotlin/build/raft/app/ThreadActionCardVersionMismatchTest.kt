package build.raft.app

import build.raft.app.data.ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE
import build.raft.app.data.ACTION_CARD_HTTP_STATUS_SERVER_FIELD
import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.AgentCreateExternalActionCardType
import build.raft.app.data.CreateExternalAgentOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.ExecuteActionFormBody
import build.raft.app.data.ExternalAgentCardApi
import build.raft.app.data.ExternalAgentCardChoice
import build.raft.app.data.ExternalAgentLoginCancelOutcome
import build.raft.app.data.ExternalAgentRunBy
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.parseActionCardSpec
import build.raft.app.data.stripActionCardSpec
import build.raft.app.thread.ExternalAgentSubmitResult
import build.raft.app.thread.ThreadActionCardSpecError
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.redrawActionCardOnVersionMismatch
import build.raft.app.thread.submitCreateExternalAgent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

/**
 * A card press refused 409 `CONFIRMATION_VERSION_MISMATCH` (botiverse/slock #18929; web
 * `readActionCardStaleVersionRefusal`): with the card, the card is redrawn from it (its higher
 * `confirmationVersion`) and the person is asked to check it and press again; without it, the
 * error shows and the message is re-read. Never pressed again for them.
 */
class ThreadActionCardVersionMismatchTest {
    private fun msg(text: String) = """{"key":"actionCard.test.${text.filter(Char::isLetter).lowercase()}","text":{"en":"$text"}}"""

    private fun cardJson(id: String, action: String): String =
        """
            {"catalog":"action-card.v1","title":${msg("Card")},
             "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":["$id"]},
               "$id":{"type":"Button","props":{"label":${msg(id)},"emphasis":"secondary","action":$action}}}},
             "confirms":{"sure":{"title":${msg("Sure")},"confirmLabel":${msg("Yes")},"spec":{"root":"t","elements":{"t":{"type":"Text","props":{"text":"It is public."}}}}}},
             "forms":{"details":{"title":${msg("Details")},"submitLabel":${msg("Send")},
               "fields":[{"type":"TextInput","name":"title","label":${msg("Title")},"required":true,"maxLength":50,"default":"Hello"}]}}}
        """.trimIndent()

    private fun spec(id: String, action: String): ActionCardSpecCard =
        stripActionCardSpec(assertNotNull(parseActionCardSpec(Json.parseToJsonElement(cardJson(id, action)))), RAFT_APP_ACTION_CARD_CAPABILITIES)!!

    private val execute = """{"kind":"execute"}"""
    private val confirmed = """{"kind":"execute","confirm":"sure"}"""
    private val form = """{"kind":"open_form","form":"details"}"""

    private fun card(version: Int = 3, title: String? = null) =
        ThreadActionCard(type = "channel:create", state = "prepared", confirmationVersion = version, name = title.orEmpty())

    /** The refusal as the data layer reads it (ActionCardVersionMismatch.kt). */
    private fun mismatch(current: ThreadActionCard?): DataResult.Error =
        DataResult.Error(
            ScreenError(
                code = "action_execute_contract_mismatch",
                retryable = false,
                serverMessage = "This action card confirmation is stale; reconfirm the card and retry.",
                serverCode = ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE,
                serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "409"),
                currentActionCard = current,
                traceId = null,
            )
        )

    private class Harness(scope: TestScope, private val reread: ThreadActionCard? = null) {
        val calls = mutableListOf<Pair<Int?, ExecuteActionFormBody?>>()
        val answers = ArrayDeque<DataResult<ActionCardExecuteOutcome>>()
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        val rereads = mutableListOf<String>()
        val store =
            ThreadActionCardSpecStore(
                scope = scope.backgroundScope,
                execute = { _, card, form ->
                    calls += card.confirmationVersion to form
                    answers.removeFirst()
                },
                applyCard = { messageId, card -> applied += messageId to card },
                rereadActionCard = { messageId ->
                    rereads += messageId
                    reread
                },
            )
    }

    @Test
    fun aPressRefusedWithTheCardRedrawsItAndAsksToPressAgainWithoutPressing() = runTest {
        val h = Harness(this)
        val current = card(version = 4, title = "renamed")
        h.answers += mismatch(current)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec("go", execute)))
        runCurrent()
        // Sent once, under the version this client drew; nothing pressed again.
        assertEquals(listOf<Int?>(3), h.calls.map { it.first })
        assertTrue(h.calls.all { it.second == null })
        // The card as it is now, through the thread's card merge, and the line asking to check it.
        assertEquals(listOf("m-1" to current), h.applied)
        assertEquals(ThreadActionCardSpecError.CardChanged, h.store.state.value.errors["m-1"])
        assertTrue(h.rereads.isEmpty())
        assertNull(h.store.state.value.busyElement("m-1", typedPending = false))

        // The person checks it and presses again: under the new version.
        h.answers += DataResult.Content(ActionCardExecuteOutcome.Executed(current.copy(state = "executed")))
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", current, spec("go", execute)))
        runCurrent()
        assertEquals(listOf<Int?>(3, 4), h.calls.map { it.first })
        assertTrue(h.calls.all { it.second == null })
        assertNull(h.store.state.value.errors["m-1"])
    }

    @Test
    fun aPressRefusedWithoutTheCardShowsTheErrorAndRereadsTheMessage() = runTest {
        val fresh = card(version = 6)
        val h = Harness(this, reread = fresh)
        h.answers += mismatch(null)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "go", card(), spec("go", execute)))
        runCurrent()
        assertEquals(1, h.calls.size)
        assertEquals(
            ThreadActionCardSpecError.Failed("This action card confirmation is stale; reconfirm the card and retry."),
            h.store.state.value.errors["m-1"],
        )
        assertEquals(listOf("m-1"), h.rereads)
        assertEquals(listOf("m-1" to fresh), h.applied)
    }

    @Test
    fun aConfirmRefusedWithTheCardClosesAndTheCardSaysItChanged() = runTest {
        val h = Harness(this)
        val current = card(version = 4)
        h.answers += mismatch(current)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "sure", card(), spec("sure", confirmed)))
        runCurrent()
        assertNotNull(h.store.state.value.confirm)
        h.store.dispatch(ThreadActionCardSpecIntent.ConfirmExecute)
        runCurrent()
        assertEquals(1, h.calls.size)
        assertNull(h.store.state.value.confirm, "web: the dialog closes with nothing done")
        assertEquals(ThreadActionCardSpecError.CardChanged, h.store.state.value.errors["m-1"])
        assertEquals(listOf("m-1" to current), h.applied)
    }

    @Test
    fun aFormRefusedWithTheCardKeepsTheValuesAndSendsAgainOnlyUnderTheNewVersion() = runTest {
        val h = Harness(this)
        val current = card(version = 4)
        val values = mapOf("title" to ActionCardFormValue.Text("Hi"))
        h.answers += mismatch(current)
        h.store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "fill", card(), spec("fill", form)))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        val open = assertNotNull(h.store.state.value.form, "web: the sheet keeps the values")
        assertEquals(values, open.values)
        assertFalse(open.submitting)
        assertEquals(ThreadActionCardSpecError.CardChanged, open.error)
        assertEquals(4, open.card.confirmationVersion)
        assertEquals(listOf("m-1" to current), h.applied)
        assertEquals(1, h.calls.size)

        // The person sends again: once, under the card's new version.
        h.answers += DataResult.Content(ActionCardExecuteOutcome.Executed(current.copy(state = "executed")))
        h.store.dispatch(ThreadActionCardSpecIntent.SubmitForm(values))
        runCurrent()
        assertEquals(listOf<Int?>(3, 4), h.calls.map { it.first })
        assertNull(h.store.state.value.form)
    }

    @Test
    fun theRedrawHelperAppliesTheCardRereadsWithoutItAndLeavesOtherErrorsAlone() = runTest {
        val applied = mutableListOf<ThreadActionCard>()
        var rereads = 0
        val current = card(version = 9)
        assertTrue(
            redrawActionCardOnVersionMismatch(backgroundScope, mismatch(current).error, { applied += it }, { rereads++; null }),
        )
        assertEquals(listOf(current), applied)
        assertEquals(0, rereads)

        assertFalse(redrawActionCardOnVersionMismatch(backgroundScope, mismatch(null).error, { applied += it }, { rereads++; card(version = 10) }))
        runCurrent()
        assertEquals(1, rereads)
        assertEquals(10, applied.last().confirmationVersion)

        assertFalse(
            redrawActionCardOnVersionMismatch(backgroundScope, ScreenError(code = "x", serverCode = "ALREADY_EXECUTED"), { applied += it }, { rereads++; null }),
        )
        assertFalse(redrawActionCardOnVersionMismatch(backgroundScope, DataResult.Content(Unit), { applied += it }, { rereads++; null }))
        runCurrent()
        assertEquals(1, rereads)
        assertEquals(2, applied.size)
    }

    private class ExternalAgentApi(private val answer: DataResult<CreateExternalAgentOutcome>) : ExternalAgentCardApi {
        var sent = 0

        override suspend fun createExternalAgent(messageId: String, card: ThreadActionCard, choice: ExternalAgentCardChoice): DataResult<CreateExternalAgentOutcome> {
            sent++
            return answer
        }

        override suspend fun cancelExternalAgentLogin(messageId: String): ExternalAgentLoginCancelOutcome = ExternalAgentLoginCancelOutcome.Cancelled(false)
    }

    @Test
    fun anExternalAgentConfirmRefusedForAStaleVersionRedrawsTheCardOrRereadsIt() = runTest {
        val drawn = ThreadActionCard(type = AgentCreateExternalActionCardType, state = "prepared", name = "@deploy-bot", confirmationVersion = 2)
        val current = drawn.copy(confirmationVersion = 3)
        val choice = ExternalAgentCardChoice(name = "deploy-bot", description = "", runBy = ExternalAgentRunBy.Human, channelIds = emptySet())
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()

        val api = ExternalAgentApi(mismatch(current))
        val changed = submitCreateExternalAgent(api, null, null, "m-1", drawn, choice, { id, c -> applied += id to c }, { false }, rereadCard = { error("not re-read") })
        assertEquals(ExternalAgentSubmitResult.CardChanged(current), changed)
        assertEquals(listOf("m-1" to current), applied)
        assertEquals(1, api.sent)

        val fresh = drawn.copy(confirmationVersion = 5)
        val bare = submitCreateExternalAgent(ExternalAgentApi(mismatch(null)), null, null, "m-2", drawn, choice, { id, c -> applied += id to c }, { false }, rereadCard = { fresh })
        assertIs<ExternalAgentSubmitResult.Failed>(bare)
        assertEquals("m-2" to fresh, applied.last())
    }
}
