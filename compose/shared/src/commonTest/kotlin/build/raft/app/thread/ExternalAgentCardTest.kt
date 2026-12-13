package build.raft.app.thread

import build.raft.app.data.ACTION_CARD_HTTP_STATUS_SERVER_FIELD
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.AgentCreateExternalActionCardType
import build.raft.app.data.CreateExternalAgentOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.ExternalAgentCardApi
import build.raft.app.data.ExternalAgentCardChoice
import build.raft.app.data.ExternalAgentConfirmRefusal
import build.raft.app.data.ExternalAgentLoginCancelOutcome
import build.raft.app.data.ExternalAgentLoginCancelRefusal
import build.raft.app.data.ExternalAgentRunBy
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.buildCreateExternalAgentFromCardBody
import build.raft.app.data.externalAgentCardDefaults
import build.raft.app.data.externalAgentExpectedConfirmationVersion
import build.raft.app.data.isAgentCreateExternalAction
import build.raft.app.data.parseActionCardSpec
import build.raft.app.data.parseExternalAgentConfirmRefusal
import build.raft.app.data.parseExternalAgentLoginCancelRefusal
import build.raft.app.data.stripActionCardSpec
import build.raft.app.data.toCreateExternalAgentOutcome
import build.raft.app.data.toExternalAgentLoginCancelOutcome
import build.raft.app.data.toThreadActionCard
import build.raft.designsystem.theme.RaftStrings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `agent:create_external` cards (slock #18640 / #18647 / #18809): the confirm body, the answers'
 * mapping, Create agent / Cancel login routing and who may cancel.
 */
class ExternalAgentCardTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val channelA = "aaaaaaaa-0000-4000-8000-000000000001"
    private val channelB = "bbbbbbbb-0000-4000-8000-000000000002"
    private val channelC = "cccccccc-0000-4000-8000-000000000003"

    private fun card(
        confirmationVersion: Int? = null,
        runBy: String? = "proposer",
        channels: List<String> = listOf(channelA, channelB, channelC),
        state: String = "prepared",
    ) = ThreadActionCard(
        type = AgentCreateExternalActionCardType,
        state = state,
        name = "@deploy-bot",
        description = "Ships things",
        confirmationVersion = confirmationVersion,
        requesterAgentId = "agent-proposer",
        externalAgentRunBy = runBy,
        externalAgentChannels = channels,
    )

    private fun choice(
        name: String = "deploy-bot",
        description: String = "Ships things",
        runBy: ExternalAgentRunBy = ExternalAgentRunBy.Proposer,
        channelIds: Set<String> = setOf(channelA, channelB, channelC),
    ) = ExternalAgentCardChoice(name = name, description = description, runBy = runBy, channelIds = channelIds)

    private fun body(card: ThreadActionCard, choice: ExternalAgentCardChoice): JsonObject =
        json.parseToJsonElement(buildCreateExternalAgentFromCardBody(card, choice)).jsonObject

    @Test
    fun confirmWithoutAConfirmationVersionSendsOneNeverNothing() {
        // slock #18809: a card whose metadata lacks `confirmationVersion` must still send 1, or every confirm is refused.
        val missing = card(confirmationVersion = null)
        assertEquals(1, missing.externalAgentExpectedConfirmationVersion)
        val sent = body(missing, choice())
        assertTrue("expectedConfirmationVersion" in sent)
        assertEquals(1, sent.getValue("expectedConfirmationVersion").jsonPrimitive.int)

        assertEquals(3, body(card(confirmationVersion = 3), choice()).getValue("expectedConfirmationVersion").jsonPrimitive.int)
        assertEquals(0, body(card(confirmationVersion = 0), choice()).getValue("expectedConfirmationVersion").jsonPrimitive.int)
    }

    @Test
    fun confirmOnlyEverTightensTheCard() {
        val sent = body(card(), choice(name = "  @deploy-bot ", description = "   ", channelIds = setOf(channelC, channelA, "dddddddd-0000-4000-8000-000000000004")))
        assertEquals("deploy-bot", sent.getValue("name").jsonPrimitive.content)
        // An empty description is left out.
        assertFalse("description" in sent)
        assertEquals("proposer", sent.getValue("runBy").jsonPrimitive.content)
        // The kept channels in the card's order; one the card never named is not sent.
        assertEquals(listOf(channelA, channelC), sent.getValue("channelIds").jsonArray.map { it.jsonPrimitive.content })

        // The person may move "run by the proposer" to signing it in themselves...
        assertEquals("human", body(card(), choice(runBy = ExternalAgentRunBy.Human)).getValue("runBy").jsonPrimitive.content)
        // ...never the other way.
        assertEquals("human", body(card(runBy = "human"), choice(runBy = ExternalAgentRunBy.Proposer)).getValue("runBy").jsonPrimitive.content)
        // All channels dropped sends an empty list.
        assertEquals(0, body(card(), choice(channelIds = emptySet())).getValue("channelIds").jsonArray.size)
        assertEquals("Ships things", body(card(), choice()).getValue("description").jsonPrimitive.content)
    }

    @Test
    fun defaultsComeFromTheCard() {
        val defaults = card(channels = listOf(channelA.uppercase(), channelA, " ", channelB)).externalAgentCardDefaults()
        assertEquals("deploy-bot", defaults.name)
        assertEquals("Ships things", defaults.description)
        assertEquals(ExternalAgentRunBy.Proposer, defaults.runBy)
        assertEquals(listOf(channelA, channelB), defaults.channelIds)
        assertEquals(ExternalAgentRunBy.Human, card(runBy = "human").externalAgentCardDefaults().runBy)
        // A card without runBy reads as web's default, the proposer.
        assertEquals(ExternalAgentRunBy.Proposer, card(runBy = null).externalAgentCardDefaults().runBy)
    }

    @Test
    fun confirmRefusalsMapAsWeb() {
        fun refusal(body: String?) = parseExternalAgentConfirmRefusal(body)
        assertEquals(ExternalAgentConfirmRefusal.FeatureDisabled, refusal("""{"code":"FEATURE_DISABLED","error":"x"}"""))
        assertEquals(ExternalAgentConfirmRefusal.Widens, refusal("""{"code":"CONFIRM_WIDENS_CARD"}"""))
        assertEquals(ExternalAgentConfirmRefusal.ProposerGone, refusal("""{"code":"PROPOSER_GONE"}"""))
        assertEquals(ExternalAgentConfirmRefusal.NameTaken, refusal("""{"code":"NAME_TAKEN"}"""))
        assertEquals(ExternalAgentConfirmRefusal.NameTaken, refusal("""{"errorCode":"agent_name_taken"}"""))
        assertEquals(ExternalAgentConfirmRefusal.NameConfusable, refusal("""{"code":"NAME_CONFUSABLE"}"""))
        assertEquals(ExternalAgentConfirmRefusal.NameConfusable, refusal("""{"code":"handle_confusable"}"""))
        assertEquals(ExternalAgentConfirmRefusal.InvalidName, refusal("""{"code":"INVALID_NAME"}"""))
        assertEquals(ExternalAgentConfirmRefusal.InvalidName, refusal("""{"code":"agent_name_reserved_for_assistants"}"""))
        assertEquals(ExternalAgentConfirmRefusal.Forbidden, refusal("""{"code":"FORBIDDEN"}"""))
        // A capacity refusal first, whatever its code.
        assertEquals(ExternalAgentConfirmRefusal.NoSeat, refusal("""{"code":"SEAT_LIMIT","error":"No seats","capacityLimit":{"limit":3}}"""))
        assertNull(refusal("""{"code":"BAD_STATE"}"""))
        assertNull(refusal("""{"code":"second_factor_step_up_required"}"""))
        assertNull(refusal("not json"))
        assertNull(refusal(null))
    }

    private fun createdMetadata(): String =
        """
        {"messageId":"m-1","agentId":"agent-new","metadata":{
          "kind":"action-card","confirmationVersion":1,"state":"executed","executedByUserId":"u-1","executedByUserName":"Ann",
          "requesterAgentId":"agent-proposer",
          "action":{"type":"agent:create_external","name":"deploy-bot","runBy":"proposer","channels":["$channelA","$channelB"]},
          "result":{"kind":"external-agent","id":"agent-new","name":"deploy-bot","runBy":"proposer","channelIds":["$channelA"],
                    "login":"waiting","loginClaimExpiresAt":"2026-12-11T10:00:00.000Z"}
        }}
        """.trimIndent()

    @Test
    fun createdAnswerCarriesTheExecutedCardAndTheAgentMade() {
        val result = HomeNetworkResponse(code = 200, bodyText = createdMetadata()).toCreateExternalAgentOutcome(choice())
        val created = assertIs<CreateExternalAgentOutcome.Created>(assertIs<DataResult.Content<CreateExternalAgentOutcome>>(result).data)
        assertEquals("agent-new", created.agentId)
        assertEquals("deploy-bot", created.name)
        assertEquals(ExternalAgentRunBy.Proposer, created.runBy)
        assertEquals(listOf(channelA), created.channelIds)
        assertEquals("2026-12-11T10:00:00.000Z", created.loginClaimExpiresAt)
        val card = assertNotNull(created.card)
        assertTrue(card.isAgentCreateExternalAction())
        assertTrue(card.isExecuted)
        assertEquals("proposer", card.externalAgentRunBy)
        assertEquals(listOf(channelA, channelB), card.externalAgentChannels)
        assertEquals("waiting", card.resultLogin)
        assertEquals("proposer", card.resultRunBy)
        assertEquals(listOf(channelA), card.resultChannelIds)
    }

    @Test
    fun createdCardSurvivesTheMessageMetadataRoundTrip() {
        val wire = json.parseToJsonElement(createdMetadata()).jsonObject.getValue("metadata")
        val card = assertNotNull(json.decodeFromJsonElement(WireActionCardMetadata.serializer(), wire).toThreadActionCard())
        val back = assertNotNull(actionCardFromMessageMetadata(card.toMessageMetadata()))
        assertEquals(card.externalAgentRunBy, back.externalAgentRunBy)
        assertEquals(card.externalAgentChannels, back.externalAgentChannels)
        assertEquals(card.resultRunBy, back.resultRunBy)
        assertEquals(card.resultChannelIds, back.resultChannelIds)
        assertEquals(card.resultLogin, back.resultLogin)
        assertEquals(card.resultLoginClaimExpiresAt, back.resultLoginClaimExpiresAt)
    }

    @Test
    fun runByAndChannelsAreReadOnlyOnAnExternalAgentCard() {
        val wire =
            json.parseToJsonElement(
                """{"kind":"action-card","state":"prepared","action":{"type":"agent:create","name":"x","runBy":"proposer","channels":["$channelA"]}}""",
            )
        val card = assertNotNull(json.decodeFromJsonElement(WireActionCardMetadata.serializer(), wire).toThreadActionCard())
        assertNull(card.externalAgentRunBy)
        assertEquals(emptyList(), card.externalAgentChannels)
    }

    @Test
    fun endedRefusedStepUpAndSignInAnswersMap() {
        val ended =
            HomeNetworkResponse(
                code = 409,
                bodyText = null,
                errorBodyText = """{"code":"CARD_WITHDRAWN","error":"gone","metadata":{"kind":"action-card","state":"withdrawn","action":{"type":"agent:create_external","name":"x"}}}""",
            ).toCreateExternalAgentOutcome(choice())
        val endedCard = assertIs<CreateExternalAgentOutcome.Ended>(assertIs<DataResult.Content<CreateExternalAgentOutcome>>(ended).data).card
        assertEquals("withdrawn", endedCard?.state)

        val taken = HomeNetworkResponse(code = 409, bodyText = null, errorBodyText = """{"code":"NAME_TAKEN","error":"That name is taken"}""").toCreateExternalAgentOutcome(choice())
        val refused = assertIs<CreateExternalAgentOutcome.Refused>(assertIs<DataResult.Content<CreateExternalAgentOutcome>>(taken).data)
        assertEquals(ExternalAgentConfirmRefusal.NameTaken, refused.refusal)
        assertEquals("That name is taken", refused.serverMessage)

        val noSeat =
            HomeNetworkResponse(code = 400, bodyText = null, errorBodyText = """{"code":"X","error":"No seat","capacityLimit":{"kind":"agents"}}""")
                .toCreateExternalAgentOutcome(choice())
        assertEquals(ExternalAgentConfirmRefusal.NoSeat, assertIs<CreateExternalAgentOutcome.Refused>(assertIs<DataResult.Content<CreateExternalAgentOutcome>>(noSeat).data).refusal)

        val badState = HomeNetworkResponse(code = 409, bodyText = null, errorBodyText = """{"code":"BAD_STATE","error":"Not open"}""").toCreateExternalAgentOutcome(choice())
        val error = assertIs<DataResult.Error>(badState).error
        assertEquals("action_create_external_agent_failed", error.code)
        assertEquals("BAD_STATE", error.serverCode)
        assertEquals("Not open", error.serverMessage)
        assertEquals("409", error.serverFields[ACTION_CARD_HTTP_STATUS_SERVER_FIELD])

        val signIn = HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"Unauthorized"}""").toCreateExternalAgentOutcome(choice())
        assertEquals("auth_required", assertIs<DataResult.NoPermission>(signIn).blocker.code)
    }

    @Test
    fun cancelLoginAnswersMap() {
        val cancelled = HomeNetworkResponse(code = 200, bodyText = """{"login":"cancelled","alreadyCancelled":true}""").toExternalAgentLoginCancelOutcome()
        assertEquals(ExternalAgentLoginCancelOutcome.Cancelled(alreadyCancelled = true), cancelled)
        assertEquals(
            ExternalAgentLoginCancelOutcome.Cancelled(alreadyCancelled = false),
            HomeNetworkResponse(code = 200, bodyText = """{"login":"cancelled","alreadyCancelled":false}""").toExternalAgentLoginCancelOutcome(),
        )
        fun refusal(code: Int, body: String) =
            assertIs<ExternalAgentLoginCancelOutcome.Refused>(HomeNetworkResponse(code = code, bodyText = null, errorBodyText = body).toExternalAgentLoginCancelOutcome()).refusal
        assertEquals(ExternalAgentLoginCancelRefusal.NotFound, refusal(404, """{"code":"handoff_not_found"}"""))
        assertEquals(ExternalAgentLoginCancelRefusal.Claimed, refusal(409, """{"code":"handoff_claimed"}"""))
        assertEquals(ExternalAgentLoginCancelRefusal.Expired, refusal(409, """{"code":"handoff_expired"}"""))
        assertEquals(ExternalAgentLoginCancelRefusal.Failed, refusal(500, """{"error":"boom"}"""))
        assertEquals(ExternalAgentLoginCancelRefusal.Failed, parseExternalAgentLoginCancelRefusal(null))
    }

    private fun msg(key: String, text: String) = """{"key":"$key","text":{"en":"$text"}}"""

    private fun specJson(): String =
        """
        {"catalog":"action-card.v1","icon":"bot","title":${msg("actionCard.title.createExternalAgent", "Create external agent")},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["create"]},
           "create":{"type":"Button","props":{"label":${msg("actionCard.createExternalAgent.create", "Create agent")},"emphasis":"primary","action":{"kind":"open","intent":"create_external_agent"}}}
         }},
         "result":{"root":"r","elements":{
           "r":{"type":"Stack","props":{},"children":["cancelLogin"]},
           "cancelLogin":{"type":"Button","props":{"label":${msg("actionCard.createExternalAgent.cancelLogin", "Cancel login")},"emphasis":"secondary","action":{"kind":"open","intent":"cancel_external_agent_login"}}}
         }}}
        """.trimIndent()

    private fun spec(): ActionCardSpecCard =
        stripActionCardSpec(assertNotNull(parseActionCardSpec(json.parseToJsonElement(specJson()))), RAFT_APP_ACTION_CARD_CAPABILITIES)!!

    @Test
    fun createAgentOpensTheNativeDialogOnlyOnItsOwnLiveCard() {
        val spec = spec()
        assertEquals(ThreadActionCardSpecPress.OpenCreateExternalAgent, threadActionCardSpecPress(card(), spec, "create"))
        assertEquals(ThreadActionCardSpecPress.OpenInWeb, threadActionCardSpecPress(card().copy(type = "agent:create"), spec, "create"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(card(state = "executed"), spec, "create"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(card(state = "withdrawn"), spec, "create"))
    }

    @Test
    fun cancelLoginRoutesFromTheDoneCardsResult() {
        val spec = spec()
        val done = card(state = "executed").copy(resultKind = "external-agent", resultLogin = "waiting", resultRunBy = "proposer")
        assertEquals(ThreadActionCardSpecPress.CancelExternalAgentLogin, threadActionCardSpecPress(done, spec, "cancelLogin"))
        assertEquals(ThreadActionCardSpecPress.OpenInWeb, threadActionCardSpecPress(done.copy(type = "agent:create"), spec, "cancelLogin"))
    }

    @Test
    fun cancelLoginIsTheConfirmersOrAnOwnerOrAdmins() {
        val done = card(state = "executed").copy(executedByUserId = "u-confirmer")
        assertTrue(mayCancelExternalAgentLogin(done, "u-confirmer", "member"))
        assertTrue(mayCancelExternalAgentLogin(done, "u-other", "admin"))
        assertTrue(mayCancelExternalAgentLogin(done, "u-other", "owner"))
        assertFalse(mayCancelExternalAgentLogin(done, "u-other", "member"))
        assertFalse(mayCancelExternalAgentLogin(done, "u-other", "guest"))
        // Can't tell: drawn, the server decides.
        assertTrue(mayCancelExternalAgentLogin(done, "u-other", null))
        assertTrue(mayCancelExternalAgentLogin(done.copy(executedByUserId = null), "u-other", "member"))
        val shown = assertNotNull(spec().result).withoutCancelExternalAgentLoginButtons()
        assertNull(shown.element("cancelLogin"))
    }

    @Test
    fun createAgentButtonIsDroppedForAViewerWhoCannotOperate() {
        assertNull(spec().spec.withoutCreateExternalAgentButtons().element("create"))
    }

    @Test
    fun channelRowsKnowOnlyTheChannelsTheViewerCanSee() {
        val rows = externalAgentChannelRows(card()) { id -> if (id == channelA) "general" else null }
        assertEquals(
            listOf(
                ExternalAgentChannelRow(channelA, "general", addable = true),
                ExternalAgentChannelRow(channelB, null, addable = false),
                ExternalAgentChannelRow(channelC, null, addable = false),
            ),
            rows,
        )
    }

    private class FakeApi(private val answer: DataResult<CreateExternalAgentOutcome>) : ExternalAgentCardApi {
        val sent = mutableListOf<ExternalAgentCardChoice>()

        override suspend fun createExternalAgent(messageId: String, card: ThreadActionCard, choice: ExternalAgentCardChoice): DataResult<CreateExternalAgentOutcome> {
            sent += choice
            return answer
        }

        override suspend fun cancelExternalAgentLogin(messageId: String): ExternalAgentLoginCancelOutcome = ExternalAgentLoginCancelOutcome.Cancelled(false)
    }

    @Test
    fun submitAppliesTheAnswersCardAndHandsSignInToTheRoute() = runTest {
        val executed = card(state = "executed")
        val created = CreateExternalAgentOutcome.Created(executed, "agent-new", "deploy-bot", ExternalAgentRunBy.Human, listOf(channelA), null)
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        val api = FakeApi(DataResult.Content(created))
        val result =
            submitCreateExternalAgent(api, null, null, "m-1", card(), choice(), { id, c -> applied += id to c }, { true })
        assertEquals(ExternalAgentSubmitResult.Created(created), result)
        assertEquals(listOf("m-1" to executed), applied)
        assertEquals(1, api.sent.size)

        val ended = submitCreateExternalAgent(FakeApi(DataResult.Content(CreateExternalAgentOutcome.Ended(executed))), null, null, "m-2", card(), choice(), { id, c -> applied += id to c }, { true })
        assertEquals(ExternalAgentSubmitResult.Closed(keepOpen = false), ended)
        assertEquals("m-2", applied.last().first)

        val noPermission = DataResult.NoPermission(PermissionBlocker(code = "auth_required", requiredCapability = "auth_session"))
        assertEquals(
            ExternalAgentSubmitResult.Closed(keepOpen = false),
            submitCreateExternalAgent(FakeApi(noPermission), null, null, "m-3", card(), choice(), { _, _ -> }, { true }),
        )
        assertEquals(
            ExternalAgentSubmitResult.Refused(ExternalAgentConfirmRefusal.Forbidden),
            submitCreateExternalAgent(FakeApi(noPermission), null, null, "m-3", card(), choice(), { _, _ -> }, { false }),
        )
    }

    @Test
    fun joinedChannelsUseTheLocalesListSeparator() {
        val names = mapOf("c-1" to "general", "c-2" to "#ops")
        val ids = listOf("c-1", "c-2", "c-gone")
        // common_list_pair: "、" in zh-CN / zh-TW / ja, ", " in the other locales.
        assertEquals(
            "#general、#ops、一个你看不到的频道",
            externalAgentJoinedChannels(ids, names::get, "一个你看不到的频道", RaftStrings(listPair = "%1\$s、%2\$s")),
        )
        assertEquals(
            "#general, #ops, A channel you can’t see",
            externalAgentJoinedChannels(ids, names::get, "A channel you can’t see", RaftStrings(listPair = "%1\$s, %2\$s")),
        )
        assertEquals("#general", externalAgentJoinedChannels(listOf("c-1"), names::get, "?", RaftStrings(listPair = "%1\$s、%2\$s")))
        assertEquals("", externalAgentJoinedChannels(emptyList(), names::get, "?", RaftStrings()))
    }
}
