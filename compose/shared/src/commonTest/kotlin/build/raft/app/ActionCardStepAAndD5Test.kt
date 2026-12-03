package build.raft.app

import build.raft.app.data.ACTION_CARD_HTTP_STATUS_SERVER_FIELD
import build.raft.app.data.ACTION_CARD_SPEC_CAPABILITIES
import build.raft.app.data.ActionCardCloseOutcome
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.AgentMigrateBatchActionCardType
import build.raft.app.data.ChannelInviteExternalActionCardType
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.ExternalInviteAddressesOutcome
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftIntegrationsActionsPushApiClient
import build.raft.app.data.RaftIntegrationsActionsPushNetworkApi
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.STORED_ACTION_CARD_ACTION_TYPES
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.actionCardHttpStatusOrNull
import build.raft.app.data.parseActionCardSpec
import build.raft.app.data.stripActionCardSpec
import build.raft.app.home.toAnswerEndedFromCloseOutcome
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.thread.RaftActionCardFrameState
import build.raft.app.thread.RaftActionCardStatus
import build.raft.app.thread.ThreadActionCardSpecError
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.actionCardFrameButtonState
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.dispatch
import build.raft.app.thread.threadActionCardSpecPress
import build.raft.app.thread.withChangingButtonsLabelled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

/**
 * Unit tests for Action Card schemaVersion 11 Step (a) (`close.v1`, `intent.invite_external`,
 * `intent.migrate_agent_batch_progress`) and D5 cleanup (`mcp_account_model`, `STORED_ACTION_CARD_ACTION_TYPES`).
 */
class ActionCardStepAAndD5Test {
    private fun msg(key: String, text: String) = """{"key":"$key","text":{"en":"$text"}}"""

    private fun closeCardSpecJson(closeLabel: String = "Not now"): String =
        """
        {"catalog":"action-card.v1","icon":"user_plus","title":${msg("actionCard.test.title", "Invite people")},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["actions"]},
           "actions":{"type":"Stack","props":{"direction":"row","role":"actions"},"children":["go","decline"]},
           "go":{"type":"Button","props":{"label":${msg("actionCard.test.go", "Invite people")},"emphasis":"primary","action":{"kind":"open","intent":"invite_external"}}},
           "decline":{"type":"Button","props":{"label":${msg("actionCard.test.close", closeLabel)},"emphasis":"secondary","action":{"kind":"close"}}}
         }}}
        """.trimIndent()

    private fun batchProgressSpecJson(): String =
        """
        {"catalog":"action-card.v1","icon":"bot","title":${msg("actionCard.test.batch", "Move 2 agents")},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["go"]},
           "go":{"type":"Button","props":{"label":${msg("actionCard.test.check", "Check and confirm")},"emphasis":"primary","action":{"kind":"open","intent":"migrate_agent_batch"}}}
         }},
         "result":{"root":"r","elements":{
           "r":{"type":"Stack","props":{},"children":["prog"]},
           "prog":{"type":"Button","props":{"label":${msg("actionCard.test.progress", "View progress")},"emphasis":"secondary","action":{"kind":"open","intent":"migrate_agent_batch_progress"}}}
         }}}
        """.trimIndent()

    private fun parseSpec(raw: String): ActionCardSpecCard =
        stripActionCardSpec(assertNotNull(parseActionCardSpec(Json.parseToJsonElement(raw))), RAFT_APP_ACTION_CARD_CAPABILITIES)!!

    @Test
    fun capabilitiesDeclareCloseInviteExternalAndBatchProgress() {
        for (cap in listOf("close.v1", "intent.invite_external", "intent.migrate_agent_batch_progress")) {
            assertTrue(cap in ACTION_CARD_SPEC_CAPABILITIES, "shared capabilities missing $cap")
            assertTrue(cap in RAFT_APP_ACTION_CARD_CAPABILITIES, "app capabilities missing $cap")
        }
    }

    @Test
    fun closePressRoutesCorrectlyAndKeepsLabelDisabledOnReconfirmRequired() {
        val spec = parseSpec(closeCardSpecJson("Decline"))
        val prepared = ThreadActionCard(type = ChannelInviteExternalActionCardType, state = "prepared", presentationCardJson = closeCardSpecJson("Decline"))
        val reconfirm = prepared.copy(state = "reconfirm_required")
        val frozen = prepared.copy(state = "frozen")
        val executed = prepared.copy(state = "executed")
        val expired = prepared.copy(state = "expired")

        assertEquals(ThreadActionCardSpecPress.Store, threadActionCardSpecPress(prepared, spec, "decline"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(reconfirm, spec, "decline"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(frozen, spec, "decline"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(executed, spec, "decline"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(expired, spec, "decline"))

        // Close button is NEVER relabeled to "Reconfirm" on reconfirm_required, while Invite is.
        val reconfirmMsg = ActionCardSpecMsg(key = "actionCard.reconfirm", text = mapOf("en" to "Reconfirm"))
        val relabelled = spec.withChangingButtonsLabelled(reconfirmMsg)
        assertEquals("Reconfirm", (relabelled.spec.element("go") as ActionCardSpecButton).label.text["en"])
        assertEquals("Decline", (relabelled.spec.element("decline") as ActionCardSpecButton).label.text["en"])

        val closeBtn = spec.spec.element("decline") as ActionCardSpecButton
        assertEquals(
            RaftCardButtonState.Disabled,
            actionCardFrameButtonState(RaftActionCardFrameState(status = RaftActionCardStatus.ReconfirmRequired), "decline", closeBtn),
        )
        assertEquals(
            RaftCardButtonState.Disabled,
            actionCardFrameButtonState(RaftActionCardFrameState(status = RaftActionCardStatus.Frozen), "decline", closeBtn),
        )
        assertEquals(
            RaftCardButtonState.Hidden,
            actionCardFrameButtonState(RaftActionCardFrameState(status = RaftActionCardStatus.Prepared, readOnly = true), "decline", closeBtn),
        )
        assertEquals(
            RaftCardButtonState.Enabled,
            actionCardFrameButtonState(RaftActionCardFrameState(status = RaftActionCardStatus.Prepared), "decline", closeBtn),
        )
    }

    @Test
    fun specCloseStoreHandles200AlreadyEnded403And409Reread() = runTest {
        val spec = parseSpec(closeCardSpecJson("Decline"))
        val openCard = ThreadActionCard(type = ChannelInviteExternalActionCardType, state = "prepared", presentationCardJson = closeCardSpecJson("Decline"))
        val closedCard = openCard.copy(state = "closed")
        val executedCard = openCard.copy(state = "executed", executedByUserName = "Ada")
        val frozenCard = openCard.copy(state = "frozen")

        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        val rereadIds = mutableListOf<String>()
        var nextCloseResult: DataResult<ActionCardCloseOutcome> = DataResult.Content(ActionCardCloseOutcome.Closed(closedCard, alreadyEnded = false))
        var nextReread: ThreadActionCard? = frozenCard

        val store =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("unused") },
                closeActionCard = { _, _ -> nextCloseResult },
                rereadActionCard = { id ->
                    rereadIds += id
                    nextReread
                },
                applyCard = { id, card -> applied += id to card },
            )

        // 1. 200 fresh close: draws returned closed card, no error, close not refused.
        store.dispatch(ThreadActionCardSpecIntent.Press("m-1", "decline", openCard, spec))
        runCurrent()
        assertEquals(listOf("m-1" to closedCard), applied)
        assertNull(store.state.value.slice("m-1").error)
        assertFalse(store.state.value.slice("m-1").closeRefused)

        // 2. 200 alreadyEnded = true: ALWAYS draws returned card (e.g. executed by Ada), no error.
        applied.clear()
        nextCloseResult = DataResult.Content(ActionCardCloseOutcome.Closed(executedCard, alreadyEnded = true))
        store.dispatch(ThreadActionCardSpecIntent.Press("m-2", "decline", openCard, spec))
        runCurrent()
        assertEquals(listOf("m-2" to executedCard), applied)
        assertNull(store.state.value.slice("m-2").error)
        assertFalse(store.state.value.slice("m-2").closeRefused)

        // 3. 403 refusal: shows server's sentence AND stops offering close on this card.
        applied.clear()
        nextCloseResult =
            DataResult.Error(
                ScreenError(
                    code = "action_card_close_failed",
                    serverMessage = "Only a server admin can close this card.",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "403"),
                ),
            )
        store.dispatch(ThreadActionCardSpecIntent.Press("m-3", "decline", openCard, spec))
        runCurrent()
        assertTrue(applied.isEmpty())
        assertTrue(store.state.value.slice("m-3").closeRefused)
        assertEquals(
            "Only a server admin can close this card.",
            assertIs<ThreadActionCardSpecError.Failed>(store.state.value.slice("m-3").error).serverMessage,
        )
        assertTrue(rereadIds.isEmpty())

        // 4. 409 frozen/non-closable: shows server sentence AND re-reads card via GET /messages/context/:id, without hiding close via 403 flag.
        applied.clear()
        nextCloseResult =
            DataResult.Error(
                ScreenError(
                    code = "action_card_close_failed",
                    serverCode = "BAD_STATE",
                    serverMessage = "This card is frozen while the channel moves.",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "409"),
                ),
            )
        store.dispatch(ThreadActionCardSpecIntent.Press("m-4", "decline", openCard, spec))
        runCurrent()
        assertEquals(listOf("m-4"), rereadIds)
        assertEquals(listOf("m-4" to frozenCard), applied)
        assertFalse(store.state.value.slice("m-4").closeRefused)
        assertEquals(
            "This card is frozen while the channel moves.",
            assertIs<ThreadActionCardSpecError.Failed>(store.state.value.slice("m-4").error).serverMessage,
        )

        // 5. Legacy 409 ALREADY_EXECUTED returning metadata: draws returned card with no error and no reread.
        applied.clear()
        rereadIds.clear()
        nextCloseResult = DataResult.Content(ActionCardCloseOutcome.AlreadyExecuted(executedCard))
        store.dispatch(ThreadActionCardSpecIntent.Press("m-5", "decline", openCard, spec))
        runCurrent()
        assertEquals(listOf("m-5" to executedCard), applied)
        assertNull(store.state.value.slice("m-5").error)
        assertTrue(rereadIds.isEmpty())
    }

    @Test
    fun networkApiParsesAlreadyEndedHttpStatusAndRereadsCardContext() = runTest {
        val requests = mutableListOf<Triple<String, String, List<Pair<String, String>>>>()
        var nextResponse = HomeNetworkResponse(200, "{}")
        val fakeNetwork =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    requests += Triple(method, path, query)
                    return nextResponse
                }
            }
        val client = RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(fakeNetwork))

        // 200 with alreadyEnded: true
        nextResponse =
            HomeNetworkResponse(
                200,
                """{"messageId":"m-1","alreadyEnded":true,"metadata":{"kind":"action-card","state":"executed","executedByUserName":"Ada","action":{"type":"question:ask"}}}""",
            )
        val alreadyRes = assertIs<DataResult.Content<ActionCardCloseOutcome>>(client.closeQuestionActionCard(MessageId("m-1")))
        val closedOutcome = assertIs<ActionCardCloseOutcome.Closed>(alreadyRes.data)
        assertTrue(closedOutcome.alreadyEnded)
        assertEquals("executed", closedOutcome.card?.state)
        assertEquals("Ada", closedOutcome.card?.executedByUserName)
        assertEquals("POST" to "actions/m-1/close", requests.last().first to requests.last().second)

        // 403 preserves HTTP status
        nextResponse = HomeNetworkResponse(403, null, errorBodyText = """{"error":"Forbidden close","errorCode":"FORBIDDEN"}""")
        val forbidden = assertIs<DataResult.Error>(client.closeQuestionActionCard(MessageId("m-2")))
        assertEquals(403, forbidden.error.actionCardHttpStatusOrNull())
        assertEquals("Forbidden close", forbidden.error.serverMessage)

        // 409 frozen preserves HTTP status
        nextResponse = HomeNetworkResponse(409, null, errorBodyText = """{"error":"Card is frozen","errorCode":"BAD_STATE"}""")
        val conflict = assertIs<DataResult.Error>(client.closeQuestionActionCard(MessageId("m-3")))
        assertEquals(409, conflict.error.actionCardHttpStatusOrNull())
        assertEquals("Card is frozen", conflict.error.serverMessage)

        // GET messages/context/:id?channelId=&before=0&after=0 parses actionMetadata
        nextResponse =
            HomeNetworkResponse(
                200,
                """{"targetMessageId":"m-3","messages":[{"id":"m-3","actionMetadata":{"kind":"action-card","state":"frozen","action":{"type":"channel:invite_external","channel":"ch-1","addresses":1}}}]}""",
            )
        val reread = client.rereadActionCard(MessageId("m-3"), "ch-1")
        assertEquals("frozen", reread?.state)
        assertEquals(
            Triple("GET", "messages/context/m-3", listOf("channelId" to "ch-1", "before" to "0", "after" to "0")),
            requests.last(),
        )
    }

    @Test
    fun toAnswerEndedFromCloseOutcomeHonorsAlreadyEnded() {
        val closedFresh = ActionCardCloseOutcome.Closed(ThreadActionCard(type = "question:ask", state = "closed"), alreadyEnded = false)
        assertEquals("closed", toAnswerEndedFromCloseOutcome(closedFresh).state)
        assertNull(toAnswerEndedFromCloseOutcome(closedFresh).byName)

        // 200 alreadyEnded: true with executed card -> ends row as executed by Ada (NOT "closed").
        val alreadyAnswered =
            ActionCardCloseOutcome.Closed(
                ThreadActionCard(type = "question:ask", state = "executed", executedByUserName = "Ada"),
                alreadyEnded = true,
            )
        val endedAnswered = toAnswerEndedFromCloseOutcome(alreadyAnswered)
        assertEquals("executed", endedAnswered.state)
        assertEquals("Ada", endedAnswered.byName)

        // 200 alreadyEnded: true with withdrawn card -> ends row as withdrawn (NOT "closed").
        val alreadyWithdrawn =
            ActionCardCloseOutcome.Closed(
                ThreadActionCard(type = "question:ask", state = "withdrawn"),
                alreadyEnded = true,
            )
        val endedWithdrawn = toAnswerEndedFromCloseOutcome(alreadyWithdrawn)
        assertEquals("withdrawn", endedWithdrawn.state)
        assertNull(endedWithdrawn.byName)

        // Legacy 409 AlreadyExecuted
        val legacy = ActionCardCloseOutcome.AlreadyExecuted(ThreadActionCard(type = "question:ask", state = "executed", executedByUserName = "Mei"))
        assertEquals("executed", toAnswerEndedFromCloseOutcome(legacy).state)
        assertEquals("Mei", toAnswerEndedFromCloseOutcome(legacy).byName)
    }

    @Test
    fun specInviteExternalOpensAddressesDialogAndSupportsZeroAddresses() = runTest {
        val spec = parseSpec(closeCardSpecJson())
        val inviteCard =
            ThreadActionCard(
                type = ChannelInviteExternalActionCardType,
                state = "prepared",
                channel = "ch-1",
                externalInviteAddresses = 2,
                presentationCardJson = closeCardSpecJson(),
            )
        val nonInviteCard = ThreadActionCard(type = "channel:create", state = "prepared")

        assertEquals(ThreadActionCardSpecPress.Store, threadActionCardSpecPress(inviteCard, spec, "go"))
        assertEquals(ThreadActionCardSpecPress.Typed, threadActionCardSpecPress(inviteCard.copy(state = "reconfirm_required"), spec, "go"))
        assertEquals(ThreadActionCardSpecPress.OpenInWeb, threadActionCardSpecPress(nonInviteCard, spec, "go"))

        var loadedEmails = listOf("a@ext.test", "b@ext.test")
        val store =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("unused") },
                readExternalInviteAddresses = { _, _ -> DataResult.Content(ExternalInviteAddressesOutcome.Loaded(loadedEmails)) },
                applyCard = { _, _ -> },
            )
        store.dispatch(ThreadActionCardSpecIntent.Press("m-inv", "go", inviteCard, spec))
        runCurrent()
        assertEquals(listOf("a@ext.test", "b@ext.test"), store.state.value.inviteExternal?.emails)

        // Dismiss and open with 0 addresses (Connect your servers fallback)
        store.dispatch(ThreadActionCardSpecIntent.DismissInviteExternal)
        loadedEmails = emptyList()
        store.dispatch(ThreadActionCardSpecIntent.Press("m-inv-0", "go", inviteCard.copy(externalInviteAddresses = 0), spec))
        runCurrent()
        assertEquals(emptyList(), store.state.value.inviteExternal?.emails)
        assertEquals(0, store.state.value.inviteExternal?.card?.externalInviteAddresses)
    }

    @Test
    fun batchProgressResultButtonSurvivesFeedbackTicketStrippingAndRoutesToOpenMigrateAgentBatch() {
        val batchCard =
            ThreadActionCard(
                type = AgentMigrateBatchActionCardType,
                state = "executed",
                resultKind = "agent-migration-batch",
                resultBatchState = "running",
                batchId = "batch-42",
                presentationCardJson = batchProgressSpecJson(),
            )
        // feedbackTicketVisible = false must NOT strip migrate_agent_batch_progress from result!
        val rendered = assertNotNull(batchCard.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES, feedbackTicketVisible = false))
        val progressButton = assertIs<ActionCardSpecButton>(rendered.result?.element("prog"))
        assertEquals(ActionCardSpecAction.Open(ActionCardSpecIntent.MigrateAgentBatchProgress), progressButton.action)

        assertEquals(ThreadActionCardSpecPress.OpenMigrateAgentBatch, threadActionCardSpecPress(batchCard, rendered, "prog"))
        assertEquals(
            ThreadActionCardSpecPress.OpenInWeb,
            threadActionCardSpecPress(ThreadActionCard(type = "channel:create", state = "executed"), rendered, "prog"),
        )
    }

    @Test
    fun mcpAccountModelFlagAndStoredActionCardTypesMatchContract() {
        assertEquals("mcp_account_model", MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY)
        assertTrue(MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MCP_ACCOUNT_MODEL_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse("plan:trial" in STORED_ACTION_CARD_ACTION_TYPES)
        assertEquals(19, STORED_ACTION_CARD_ACTION_TYPES.size)
        assertTrue("integration:connect_mcp" in STORED_ACTION_CARD_ACTION_TYPES)
        assertTrue("channel:invite_external" in STORED_ACTION_CARD_ACTION_TYPES)
        assertTrue("agent:migrate_batch" in STORED_ACTION_CARD_ACTION_TYPES)
    }
}
