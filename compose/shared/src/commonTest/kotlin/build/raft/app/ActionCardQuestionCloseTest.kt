package build.raft.app

import build.raft.app.data.ACTION_CARD_HTTP_STATUS_SERVER_FIELD
import build.raft.app.data.ActionCardCloseOutcome
import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.ActionCardResult
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.ChannelInviteExternalActionCardType
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.RaftIntegrationsActionsPushApi
import build.raft.app.data.RaftIntegrationsActionsPushApiClient
import build.raft.app.data.RaftIntegrationsActionsPushNetworkApi
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedToAnswerState
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardClosedBy
import build.raft.app.data.ToAnswerAddressee
import build.raft.app.data.ToAnswerCardKind
import build.raft.app.data.ToAnswerConversation
import build.raft.app.data.ToAnswerEnded
import build.raft.app.data.ToAnswerItem
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.isAmbiguousActionCloseTransportFailure
import build.raft.app.data.isRegressingActionCardState
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.thread.ACTION_CARD_CLOSE_ELEMENT_ID
import build.raft.app.thread.ThreadActionCardCommands
import build.raft.app.thread.ThreadActionCardSpecError
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.dispatch
import build.raft.app.thread.questionAnswererCanClose
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

/**
 * Answerer close on `question:ask` cards (botiverse/slock #16473, `#wg-mobile-sync:#273`):
 * `answererCanClose` wire/metadata round-trip, visibility gate, terminal-state regression guard,
 * `POST /api/actions/:messageId/close` API client & commands, and `ThreadActionCardSpecStore`.
 */
class ActionCardQuestionCloseTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val deadline = "2026-12-05T10:00:00.000Z"
    private val deadlineMillis = assertNotNull(parseRaftTimestampEpochMillisOrNull(deadline))
    private val before = deadlineMillis - 60_000
    private val after = deadlineMillis + 60_000

    private fun wire(body: String): ThreadActionCard =
        assertNotNull(json.decodeFromString(WireActionCardMetadata.serializer(), body).toThreadActionCard())

    private fun questionCard(
        state: String = "prepared",
        answererCanClose: Boolean = true,
        expiresAt: String? = deadline,
        type: String = "question:ask",
    ) = ThreadActionCard(
        type = type,
        state = state,
        expiresAt = expiresAt,
        answererCanClose = answererCanClose,
    )

    @Test
    fun answererCanCloseParsesLenientlyAndRoundTripsThroughMetadata() {
        val closable =
            wire(
                """{"kind":"action-card","state":"prepared","answererCanClose":true,
                   "action":{"type":"question:ask"}}""",
            )
        assertTrue(closable.answererCanClose)
        assertEquals(closable, actionCardFromMessageMetadata(closable.toMessageMetadata()))

        // Older server omits `answererCanClose`, or sends false / malformed values -> false.
        for (raw in listOf(
            """{"kind":"action-card","state":"prepared","action":{"type":"question:ask"}}""",
            """{"kind":"action-card","state":"prepared","answererCanClose":false,"action":{"type":"question:ask"}}""",
            """{"kind":"action-card","state":"prepared","answererCanClose":"true","action":{"type":"question:ask"}}""",
            """{"kind":"action-card","state":"prepared","answererCanClose":1,"action":{"type":"question:ask"}}""",
        )) {
            val parsed = wire(raw)
            assertFalse(parsed.answererCanClose, raw)
            assertFalse(actionCardFromMessageMetadata(parsed.toMessageMetadata())!!.answererCanClose, raw)
        }
    }

    @Test
    fun questionAnswererCanCloseRequiresPreparedQuestionCardWithServerFlagAndAnswererEligibility() {
        assertTrue(questionCard().questionAnswererCanClose(canAnswer = true, nowMillis = before))
        assertFalse(questionCard(answererCanClose = false).questionAnswererCanClose(canAnswer = true, nowMillis = before))
        assertFalse(questionCard().questionAnswererCanClose(canAnswer = false, nowMillis = before))
        // Soft expiry (slock #18039): a prepared question:ask card past expiresAt remains closable.
        assertTrue(questionCard().questionAnswererCanClose(canAnswer = true, nowMillis = after))
        assertFalse(questionCard(type = "channel:create").questionAnswererCanClose(canAnswer = true, nowMillis = before))
        for (state in listOf("executed", "closed", "withdrawn", "expired", "frozen", "reconfirm_required", "someday")) {
            assertFalse(questionCard(state = state).questionAnswererCanClose(canAnswer = true, nowMillis = before), state)
        }
    }

    @Test
    fun aClosedOrEndedCardNeverRegressesToAnOpenState() {
        val prepared = questionCard(state = "prepared").toMessageMetadata()
        val frozen = questionCard(state = "frozen").toMessageMetadata()
        val closedDirect = questionCard(state = "closed").toMessageMetadata()
        val closedServed =
            questionCard(state = "expired")
                .copy(closedAt = "2026-11-23T10:00:00.000Z", closedBy = ThreadActionCardClosedBy("u-mei", "mei"))
                .toMessageMetadata()
        val executed = questionCard(state = "executed").toMessageMetadata()
        val withdrawn = questionCard(state = "withdrawn").toMessageMetadata()
        val expired = questionCard(state = "expired").toMessageMetadata()

        for (terminal in listOf(closedDirect, closedServed, executed, withdrawn, expired)) {
            assertTrue(isRegressingActionCardState(held = terminal, incoming = prepared))
            assertTrue(isRegressingActionCardState(held = terminal, incoming = frozen))
            assertFalse(isRegressingActionCardState(held = prepared, incoming = terminal))
        }
        assertFalse(isRegressingActionCardState(held = frozen, incoming = prepared))
    }

    private class RecordingNetworkClient(private val response: HomeNetworkResponse) : RaftNetworkClient {
        val requests = mutableListOf<Triple<String, String, String?>>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            requests += Triple(method, path, bodyText)
            return response
        }
    }

    @Test
    fun closeQuestionActionPostsToActionsMessageIdCloseWithoutBodyAndMapsResponses() = runTest {
        val closedMetadata =
            """{"kind":"action-card","state":"expired","closedAt":"2026-11-23T10:00:00.000Z",
               "closedBy":{"userId":"u-mei","handle":"mei"},"action":{"type":"question:ask"}}"""
        val network = RecordingNetworkClient(HomeNetworkResponse(200, """{"messageId":"m-1","metadata":$closedMetadata}"""))
        val client = RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(network))
        val ok = assertIs<DataResult.Content<ActionCardCloseOutcome>>(client.closeQuestionActionCard(MessageId("m-1"))).data
        val closed = assertIs<ActionCardCloseOutcome.Closed>(ok)
        assertEquals(listOf(Triple<String, String, String?>("POST", "actions/m-1/close", null)), network.requests)
        assertTrue(assertNotNull(closed.card).isClosed)
        assertEquals(ThreadActionCardClosedBy("u-mei", "mei"), closed.card?.closedBy)

        // 409 ALREADY_EXECUTED returns the answered card as typed content.
        val answeredMetadata =
            """{"kind":"action-card","state":"executed","executedByUserName":"Ada","action":{"type":"question:ask"}}"""
        val answeredClient =
            RaftIntegrationsActionsPushApiClient(
                RaftIntegrationsActionsPushNetworkApi(
                    RecordingNetworkClient(
                        HomeNetworkResponse(
                            code = 409,
                            bodyText = null,
                            errorBodyText = """{"error":"This question was already answered; it was not closed","errorCode":"ALREADY_EXECUTED","metadata":$answeredMetadata}""",
                        ),
                    ),
                ),
            )
        val already =
            assertIs<ActionCardCloseOutcome.AlreadyExecuted>(
                assertIs<DataResult.Content<ActionCardCloseOutcome>>(answeredClient.closeQuestionActionCard(MessageId("m-1"))).data,
            )
        assertEquals("executed" to "Ada", already.card?.state to already.card?.executedByUserName)

        // 409 QUESTION_WITHDRAWN keeps the server's message, errorCode and trace id.
        val traceId = "4bf92f3577b34da6a3ce929d0e0e4736"
        val withdrawnClient =
            RaftIntegrationsActionsPushApiClient(
                RaftIntegrationsActionsPushNetworkApi(
                    RecordingNetworkClient(
                        HomeNetworkResponse(
                            code = 409,
                            bodyText = null,
                            errorBodyText = """{"error":"This question was already withdrawn; it was not closed","errorCode":"QUESTION_WITHDRAWN"}""",
                            responseHeaders = mapOf("X-Trace-Id" to listOf(traceId.uppercase())),
                        ),
                    ),
                ),
            )
        val withdrawnErr = assertIs<DataResult.Error>(withdrawnClient.closeQuestionActionCard(MessageId("m-1"))).error
        assertEquals("QUESTION_WITHDRAWN", withdrawnErr.serverCode)
        assertEquals("This question was already withdrawn; it was not closed", withdrawnErr.serverMessage)
        assertEquals(traceId, withdrawnErr.traceId)
        assertFalse(withdrawnErr.retryable)

        // 401 maps to auth_required NoPermission.
        val unauthClient =
            RaftIntegrationsActionsPushApiClient(
                RaftIntegrationsActionsPushNetworkApi(RecordingNetworkClient(HomeNetworkResponse(401, null, """{"error":"Unauthorized"}"""))),
            )
        assertEquals("auth_required", assertIs<DataResult.NoPermission>(unauthClient.closeQuestionActionCard(MessageId("m-1"))).blocker.code)

        // 409 CARD_WITHDRAWN & CARD_CLOSED on execute, close, and mark-executed carry ended metadata (slock #18521).
        val withdrawnMeta = """{"kind":"action-card","state":"withdrawn","withdrawnAt":"2026-12-07T08:40:00Z","action":{"type":"channel:add_member"}}"""
        val closedMeta =
            """{"kind":"action-card","state":"closed","closedAt":"2026-12-07T08:41:00Z","closedBy":{"userId":"u-mei","handle":"mei"},"action":{"type":"channel:add_member"}}"""
        val execWithdrawnClient =
            RaftIntegrationsActionsPushApiClient(
                RaftIntegrationsActionsPushNetworkApi(
                    RecordingNetworkClient(
                        HomeNetworkResponse(
                            code = 409,
                            bodyText = null,
                            errorBodyText = """{"error":"The agent withdrew this card","errorCode":"CARD_WITHDRAWN","metadata":$withdrawnMeta}""",
                        ),
                    ),
                ),
            )
        val execEnded =
            assertIs<ActionCardExecuteOutcome.Ended>(
                assertIs<DataResult.Content<ActionCardExecuteOutcome>>(execWithdrawnClient.executeActionCardSpec(MessageId("m-2"), "{}")).data,
            )
        assertTrue(assertNotNull(execEnded.card).isWithdrawn)
        val markEnded =
            assertIs<DataResult.Content<ActionCardResult>>(execWithdrawnClient.markActionExecuted(MessageId("m-2"), "{}")).data
        assertTrue(markEnded.alreadyEnded)
        assertTrue(assertNotNull(markEnded.actionCard).isWithdrawn)

        val closeClosedClient =
            RaftIntegrationsActionsPushApiClient(
                RaftIntegrationsActionsPushNetworkApi(
                    RecordingNetworkClient(
                        HomeNetworkResponse(
                            code = 409,
                            bodyText = null,
                            errorBodyText = """{"error":"This card was closed","errorCode":"CARD_CLOSED","metadata":$closedMeta}""",
                        ),
                    ),
                ),
            )
        val closeEnded =
            assertIs<ActionCardCloseOutcome.Closed>(
                assertIs<DataResult.Content<ActionCardCloseOutcome>>(closeClosedClient.closeQuestionActionCard(MessageId("m-3"))).data,
            )
        assertTrue(closeEnded.alreadyEnded)
        assertTrue(assertNotNull(closeEnded.card).isClosed)
        assertEquals(ThreadActionCardClosedBy("u-mei", "mei"), closeEnded.card?.closedBy)
    }

    @Test
    fun commandsFallbackToClosedWhenResponseHasNoMetadataAndGuardFrozenCards() = runTest {
        val network = RecordingNetworkClient(HomeNetworkResponse(200, """{"messageId":"m-1"}"""))
        val commands =
            ThreadActionCardCommands(
                agentsApiClient = null,
                actionCardsApiClient = RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(network)),
                createAgentCoordinator = null,
                channelRepository = null,
                memberRepository = null,
                serverMembersStore = null,
                readSession = { null },
            )
        val frozen = assertIs<DataResult.Error>(commands.closeQuestionActionCard("m-1", questionCard(state = "frozen")))
        assertEquals("action_card_frozen", frozen.error.code)
        assertTrue(network.requests.isEmpty())

        val fallback =
            assertIs<ActionCardCloseOutcome.Closed>(
                assertIs<DataResult.Content<ActionCardCloseOutcome>>(commands.closeQuestionActionCard("m-1", questionCard())).data,
            )
        assertEquals("closed", fallback.card?.state)
        assertTrue(assertNotNull(fallback.card).isClosed)
    }

    @Test
    fun storeClosesOnceAppliesResultAndHandlesAlreadyExecutedRefusalsAndNonPreparedGuards() = runTest {
        val calls = mutableListOf<String>()
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        var approvals = 0
        val pending = CompletableDeferred<DataResult<ActionCardCloseOutcome>>()
        val store =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("execute must not run") },
                closeQuestion = { messageId, _ ->
                    calls += messageId
                    pending.await()
                },
                applyCard = { messageId, card -> applied += messageId to card },
                nowMillis = { before },
                onApproved = { approvals++ },
            )

        // Inline choices get cleared on close; concurrent close while busy is ignored; closing is not an approval.
        store.dispatch(ThreadActionCardSpecIntent.InlineValuesChanged("m-1", mapOf("db" to ActionCardFormValue.Choice(listOf("postgres")))))
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-1", questionCard()))
        runCurrent()
        assertEquals(ACTION_CARD_CLOSE_ELEMENT_ID, store.state.value.slice("m-1").busy)
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-1", questionCard()))
        runCurrent()
        assertEquals(listOf("m-1"), calls)

        val closed = questionCard(state = "expired").copy(closedAt = "2026-11-23T10:00:00.000Z", closedBy = ThreadActionCardClosedBy("u-mei", "mei"))
        pending.complete(DataResult.Content(ActionCardCloseOutcome.Closed(closed)))
        runCurrent()
        assertNull(store.state.value.slice("m-1").busy)
        assertNull(store.state.value.slice("m-1").error)
        assertNull(store.state.value.slice("m-1").inlineValues)
        assertEquals(listOf("m-1" to closed), applied)
        assertEquals(0, approvals, "closing without answering is not an approval")

        // Non-prepared cards send nothing.
        for (state in listOf("executed", "closed", "withdrawn", "expired", "frozen", "reconfirm_required")) {
            store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-$state", questionCard(state = state)))
        }
        runCurrent()
        assertEquals(listOf("m-1"), calls)

        // Soft expiry (slock #18039): a prepared question:ask card past its deadline still posts close.
        val lateCalls = mutableListOf<String>()
        val lateApplied = mutableListOf<ThreadActionCard>()
        val lateClosed =
            questionCard(state = "expired").copy(closedAt = "2026-12-06T10:00:00.000Z", closedBy = ThreadActionCardClosedBy("u-mei", "mei"))
        val lateStore =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("not used") },
                closeQuestion = { messageId, _ ->
                    lateCalls += messageId
                    DataResult.Content(ActionCardCloseOutcome.Closed(lateClosed))
                },
                applyCard = { _, card -> lateApplied += card },
                nowMillis = { after },
            )
        lateStore.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-late", questionCard()))
        runCurrent()
        assertEquals(listOf("m-late"), lateCalls)
        assertTrue(lateApplied.single().isClosed)

        // Stored expired question card sends nothing.
        lateStore.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-stored-expired", questionCard(state = "expired")))
        runCurrent()
        assertEquals(listOf("m-late"), lateCalls)
    }

    @Test
    fun storeAppliesAnsweredCardOnAlreadyExecutedAndShowsErrorOnOtherRefusals() = runTest {
        val answers = ArrayDeque<DataResult<ActionCardCloseOutcome>>()
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        var authRouted = false
        val store =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("not used") },
                closeQuestion = { _, _ -> answers.removeFirst() },
                applyCard = { messageId, card -> applied += messageId to card },
                onNoPermission = { authRouted = true; true },
                nowMillis = { before },
            )

        // 409 ALREADY_EXECUTED: applies answered card, sets no error.
        val answered = questionCard(state = "executed").copy(executedByUserName = "Ada")
        answers += DataResult.Content(ActionCardCloseOutcome.AlreadyExecuted(answered, "Already answered"))
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-1", questionCard()))
        runCurrent()
        assertEquals(listOf("m-1" to answered), applied)
        assertNull(store.state.value.slice("m-1").error)

        // 409 QUESTION_WITHDRAWN: shows server message under card, clears busy for recovery.
        val traceId = "4bf92f3577b34da6a3ce929d0e0e4736"
        answers +=
            DataResult.Error(
                ScreenError(
                    code = "action_close_contract_mismatch",
                    retryable = false,
                    serverCode = "QUESTION_WITHDRAWN",
                    serverMessage = "This question was already withdrawn; it was not closed",
                    traceId = traceId,
                ),
            )
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-2", questionCard()))
        runCurrent()
        assertNull(store.state.value.slice("m-2").busy)
        assertEquals(
            ThreadActionCardSpecError.Failed("This question was already withdrawn; it was not closed", traceId),
            store.state.value.slice("m-2").error,
        )

        // 409 QUESTION_EXPIRED: marks expired locally, no banner.
        answers +=
            DataResult.Error(
                ScreenError(
                    code = "action_close_contract_mismatch",
                    retryable = false,
                    serverCode = "QUESTION_EXPIRED",
                    serverMessage = "This question already expired; it was not closed",
                ),
            )
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-3", questionCard()))
        runCurrent()
        assertEquals("expired", applied.last().second.state)
        assertNull(store.state.value.slice("m-3").error)

        // 401 NoPermission routes to onNoPermission without error banner.
        answers += DataResult.NoPermission(PermissionBlocker(code = "auth_required", requiredCapability = "auth_session"))
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-4", questionCard()))
        runCurrent()
        assertTrue(authRouted)
        assertNull(store.state.value.slice("m-4").error)
    }

    private class IdempotentTrackingNetworkClient(private val response: HomeNetworkResponse) : RaftNetworkClient {
        val standardRequests = mutableListOf<Triple<String, String, ServerId?>>()
        val idempotentRequests = mutableListOf<Triple<String, String, ServerId?>>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            standardRequests += Triple(method, path, serverIdOverride)
            return response
        }

        override suspend fun requestIdempotent(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
            headers: Map<String, String>,
        ): HomeNetworkResponse {
            idempotentRequests += Triple(method, path, serverIdOverride)
            return response
        }
    }

    @Test
    fun closeQuestionActionAndKeyedMessageSendUseTransportIdempotentLaneWithServerOverride() = runTest {
        // First-principles transport idempotency (Hands 4d56f4cf): closeQuestionAction delegates
        // connection-failure retry to RaftNetworkClient.requestIdempotent (with serverIdOverride),
        // and sendMessage uses requestIdempotent iff a non-blank randomId is present.
        val closedMetadata =
            """{"kind":"action-card","state":"expired","closedAt":"2026-12-27T06:02:22Z",
               "closedBy":{"userId":"u-mei","handle":"mei"},"action":{"type":"question:ask"}}"""
        val network =
            IdempotentTrackingNetworkClient(
                HomeNetworkResponse(
                    code = 200,
                    bodyText = """{"messageId":"m-h2","metadata":$closedMetadata,"alreadyEnded":true}""",
                ),
            )
        val client = RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(network))
        val outcome =
            assertIs<ActionCardCloseOutcome.Closed>(
                assertIs<DataResult.Content<ActionCardCloseOutcome>>(
                    client.closeQuestionActionCard(MessageId("m-h2"), serverIdOverride = ServerId("srv-origin")),
                ).data,
            )
        assertEquals(emptyList(), network.standardRequests)
        assertEquals(listOf(Triple<String, String, ServerId?>("POST", "actions/m-h2/close", ServerId("srv-origin"))), network.idempotentRequests)
        assertTrue(outcome.alreadyEnded)
        assertTrue(assertNotNull(outcome.card).isClosed)

        // ThreadApi.sendMessage: non-blank randomId routes via requestIdempotent; null/blank stays non-idempotent.
        val threadNetwork = IdempotentTrackingNetworkClient(HomeNetworkResponse(201, """{}"""))
        val threadApi = build.raft.app.data.NetworkRaftThreadApi(threadNetwork)
        threadApi.sendMessage(channelId = "c-1", body = "hi", asTask = false, attachmentIds = emptyList(), randomId = "rnd-1")
        threadApi.sendMessage(channelId = "c-1", body = "hi2", asTask = false, attachmentIds = emptyList(), randomId = null)
        threadApi.sendMessageWithMentions(
            channelId = "c-1",
            body = "hi3",
            asTask = false,
            attachmentIds = emptyList(),
            randomId = "  ",
            mentions = emptyList(),
        )
        assertEquals(listOf(Triple<String, String, ServerId?>("POST", "v2/messages", null)), threadNetwork.idempotentRequests)
        assertEquals(2, threadNetwork.standardRequests.size)

        // Ambiguous failure classification: code=0 transport/timeout and 502/503/504 are ambiguous;
        // definitive client/4xx refusals are not.
        assertTrue(ScreenError(code = "action_close_contract_mismatch", retryable = false).isAmbiguousActionCloseTransportFailure())
        assertTrue(ScreenError(code = "action_close_contract_mismatch", retryable = false, serverMessage = "network_timeout").isAmbiguousActionCloseTransportFailure())
        assertTrue(
            ScreenError(
                code = "action_close_contract_mismatch",
                retryable = false,
                serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "503"),
            ).isAmbiguousActionCloseTransportFailure(),
        )
        assertFalse(ScreenError(code = "action_card_frozen", retryable = false).isAmbiguousActionCloseTransportFailure())
        assertFalse(
            ScreenError(
                code = "action_close_contract_mismatch",
                retryable = false,
                serverCode = "QUESTION_WITHDRAWN",
                serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "409"),
            ).isAmbiguousActionCloseTransportFailure(),
        )
    }

    @Test
    fun migratedRepositoriesUseRequestIdempotentAndGateMessageSendOnRandomId() = runTest {
        val session =
            build.raft.app.data.StoredAuthSession(
                user = build.raft.app.data.StoredAuthUser(id = "u-1", email = "u@raft.test", name = "User"),
                accessToken = "at-1",
                refreshToken = "rt-1",
                selectedServerId = "srv-1",
                servers = listOf(build.raft.app.data.StoredAuthServer(id = "srv-1", name = "Raft")),
            )
        val sessionStore = build.raft.app.data.InMemoryRaftAuthSessionStore(session)
        val network = IdempotentTrackingNetworkClient(HomeNetworkResponse(200, """{"ok":true,"savedIds":[]}"""))
        val readRepo = build.raft.app.data.RealReadReceiptRepository(sessionStore, network)
        val savedRepo = build.raft.app.data.RealSavedRepository(sessionStore, network)
        val inboxRepo = build.raft.app.data.RealInboxRepository(sessionStore, network)
        val convRepo = build.raft.app.data.RealConversationRepository(sessionStore, network)

        readRepo.markChannelReadToSeq(build.raft.app.model.ChannelId("ch-1"), seq = 42L)
        savedRepo.checkSavedMessages(ServerId("srv-1"), listOf(MessageId("11111111-2222-3333-4444-555555555555")))
        savedRepo.saveMessage(ServerId("srv-1"), MessageId("11111111-2222-3333-4444-555555555555"))
        savedRepo.unsaveMessage(ServerId("srv-1"), MessageId("11111111-2222-3333-4444-555555555555"))
        inboxRepo.markDone(
            serverId = ServerId("srv-1"),
            channelId = build.raft.app.model.ChannelId("ch-1"),
            frontier = build.raft.app.data.InboxDoneFrontier.Storage("42"),
        )
        convRepo.followThread(MessageId("parent-1"))
        convRepo.sendMessage(build.raft.app.model.ChannelId("ch-1"), body = "with-key", randomId = "rnd-1")
        convRepo.sendMessage(build.raft.app.model.ChannelId("ch-1"), body = "without-key", randomId = null)
        convRepo.sendMessage(build.raft.app.model.ChannelId("ch-1"), body = "blank-key", randomId = "   ")

        assertEquals(
            listOf(
                "POST" to "channels/ch-1/read",
                "POST" to "channels/saved/check",
                "POST" to "channels/saved",
                "DELETE" to "channels/saved/11111111-2222-3333-4444-555555555555",
                "POST" to "channels/inbox/done",
                "POST" to "channels/threads/follow",
                "POST" to "v2/messages",
            ),
            network.idempotentRequests.map { it.first to it.second },
        )
        assertEquals(
            listOf("POST" to "v2/messages", "POST" to "v2/messages"),
            network.standardRequests.map { it.first to it.second },
        )
    }

    @Test
    fun realtimeTerminalCardDuringFailedCloseAndRereadSuppressesStaleErrorBanner() = runTest {
        val closeDeferred = CompletableDeferred<DataResult<ActionCardCloseOutcome>>()
        val store =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("not used") },
                closeQuestion = { _, _ -> closeDeferred.await() },
                rereadActionCard = { null },
                applyCard = { _, _ -> },
                nowMillis = { before },
            )
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-ws", questionCard()))
        runCurrent()
        assertEquals(ACTION_CARD_CLOSE_ELEMENT_ID, store.state.value.slice("m-ws").busy)

        // Realtime WebSocket delivers the closed card while HTTP close is still in flight.
        val closedViaWs =
            questionCard(state = "expired").copy(
                closedAt = "2026-12-27T06:02:22Z",
                closedBy = ThreadActionCardClosedBy("u-mei", "mei"),
            )
        store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-ws", closedViaWs))
        // Now both HTTP close and HTTP reread fail — the store must NOT overwrite realtime truth with an error.
        closeDeferred.complete(DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false)))
        runCurrent()
        assertNull(store.state.value.slice("m-ws").busy)
        assertNull(store.state.value.slice("m-ws").error)
    }

    @Test
    fun storeRereadsAfterAmbiguousCloseTransportErrorAndSettlesWhenServerAlreadyClosedOrAnswered() = runTest {
        // Hands 4d56f4cf: when close fails with an ambiguous transport error / timeout / 502-504 after
        // the server already closed the card, rereading settles the card cleanly with no error banner.
        val answers = ArrayDeque<DataResult<ActionCardCloseOutcome>>()
        val rereads = ArrayDeque<ThreadActionCard?>()
        val rereadIds = mutableListOf<String>()
        val applied = mutableListOf<Pair<String, ThreadActionCard>>()
        val store =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("not used") },
                closeQuestion = { _, _ -> answers.removeFirst() },
                closeActionCard = { _, _ -> answers.removeFirst() },
                declineExternalInvite = { _, _ -> answers.removeFirst() },
                rereadActionCard = { messageId ->
                    rereadIds += messageId
                    rereads.removeFirst()
                },
                applyCard = { messageId, card -> applied += messageId to card },
                nowMillis = { before },
            )

        // 1) Question close hits code=0 transport reset, reread finds server already closed the card -> settled cleanly.
        val closedByServer =
            questionCard(state = "expired").copy(
                closedAt = "2026-12-27T06:02:22Z",
                closedBy = ThreadActionCardClosedBy("u-mei", "mei"),
            )
        store.dispatch(ThreadActionCardSpecIntent.InlineValuesChanged("m-closed", mapOf("q" to ActionCardFormValue.Choice(listOf("a")))))
        answers += DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false))
        rereads += closedByServer
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-closed", questionCard()))
        runCurrent()
        assertEquals(listOf("m-closed"), rereadIds)
        assertEquals(listOf("m-closed" to closedByServer), applied)
        assertNull(store.state.value.slice("m-closed").busy)
        assertNull(store.state.value.slice("m-closed").error)
        assertNull(store.state.value.slice("m-closed").inlineValues)

        // 2) Question close hits timeout, reread finds someone else answered (executed) -> settled cleanly.
        val executedByOther = questionCard(state = "executed").copy(executedByUserName = "Ada")
        answers += DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false, serverMessage = "network_timeout"))
        rereads += executedByOther
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-exec", questionCard()))
        runCurrent()
        assertEquals("m-exec" to executedByOther, applied.last())
        assertNull(store.state.value.slice("m-exec").error)

        // 3) Question close hits 503 gateway drop, reread shows card is STILL prepared -> keeps error banner for retry.
        answers +=
            DataResult.Error(
                ScreenError(
                    code = "action_close_contract_mismatch",
                    retryable = true,
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "503"),
                ),
            )
        rereads += questionCard(state = "prepared")
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-open", questionCard()))
        runCurrent()
        assertNotNull(store.state.value.slice("m-open").error)

        // 4) Definitive 403 refusal does NOT trigger an unnecessary reread.
        val prereadCount = rereadIds.size
        answers +=
            DataResult.Error(
                ScreenError(
                    code = "action_close_contract_mismatch",
                    retryable = false,
                    serverMessage = "Forbidden",
                    serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "403"),
                ),
            )
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-403", questionCard()))
        runCurrent()
        assertEquals(prereadCount, rereadIds.size)
        assertNotNull(store.state.value.slice("m-403").error)

        // 5) Invite-external decline ambiguous transport failure also settles via reread when already declined/closed.
        val inviteCard = ThreadActionCard(type = ChannelInviteExternalActionCardType, state = "prepared", expiresAt = deadline)
        val declinedCard = inviteCard.copy(state = "closed", closedBy = ThreadActionCardClosedBy("u-mei", "mei"))
        answers += DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false))
        rereads += declinedCard
        store.dispatch(ThreadActionCardSpecIntent.DeclineInviteExternal("m-invite", inviteCard))
        runCurrent()
        assertEquals("m-invite" to declinedCard, applied.last())
        assertNull(store.state.value.slice("m-invite").busy)
        assertNull(store.state.value.slice("m-invite").error)

        // 6) Plain card close ambiguous transport failure also settles cleanly when reread returns ended card.
        val plainSpec =
            ActionCardSpecCard(
                title = ActionCardSpecMsg(key = "t", text = mapOf("en" to "Create")),
                spec =
                    ActionCardSpecTree(
                        root = "closeBtn",
                        elements =
                            mapOf(
                                "closeBtn" to
                                    ActionCardSpecButton(
                                        label = ActionCardSpecMsg(key = "actionCard.verb.closeCard", text = mapOf("en" to "Close")),
                                        action = ActionCardSpecAction.Close,
                                    ),
                            ),
                    ),
            )
        val plainCard = ThreadActionCard(type = "channel:create", state = "prepared", expiresAt = deadline)
        val plainClosed = plainCard.copy(state = "closed", closedBy = ThreadActionCardClosedBy("u-mei", "mei"))
        answers += DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false))
        rereads += plainClosed
        store.dispatch(ThreadActionCardSpecIntent.Press("m-plain", "closeBtn", plainCard, plainSpec))
        runCurrent()
        assertEquals("m-plain" to plainClosed, applied.last())
        assertNull(store.state.value.slice("m-plain").busy)
        assertNull(store.state.value.slice("m-plain").error)
    }

    @Test
    fun storeClearsBusyOnRereadFailureOrTimeoutCancellationAndClearsErrorOnTerminalCardUpdate() = runTest {
        var rereadAction: suspend (String) -> ThreadActionCard? = { null }
        val store =
            ThreadActionCardSpecStore(
                scope = backgroundScope,
                execute = { _, _, _ -> error("not used") },
                closeQuestion = { _, _ -> DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false)) },
                applyCard = { _, _ -> },
                rereadActionCard = { id -> rereadAction(id) },
                nowMillis = { before },
            )

        // 1) Reread returns null -> busy cleared, failure banner shown.
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-null", questionCard()))
        runCurrent()
        assertNull(store.state.value.slice("m-null").busy)
        assertNotNull(store.state.value.slice("m-null").error)

        // Terminal realtime card update clears any stale failure banner.
        val closed = questionCard(state = "closed").copy(closedBy = ThreadActionCardClosedBy("u-mei", "mei"))
        store.dispatch(ThreadActionCardSpecIntent.CardUpdated("m-null", closed))
        runCurrent()
        assertNull(store.state.value.slice("m-null").error)

        // 2) Reread throws non-cancellation exception -> busy cleared, failure banner shown.
        rereadAction = { throw IllegalStateException("reread boom") }
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-throw", questionCard()))
        runCurrent()
        assertNull(store.state.value.slice("m-throw").busy)
        assertNotNull(store.state.value.slice("m-throw").error)

        // 3) Reread throws TimeoutCancellationException -> CancellationException propagates without leaking busy.
        rereadAction = {
            kotlinx.coroutines.withTimeout(1L) {
                kotlinx.coroutines.delay(100L)
                null
            }
        }
        store.dispatch(ThreadActionCardSpecIntent.CloseQuestion("m-timeout", questionCard()))
        testScheduler.advanceTimeBy(10L)
        runCurrent()
        assertNull(store.state.value.slice("m-timeout").busy, "TimeoutCancellationException must not leave busy stuck")
    }

    @Test
    fun toAnswerCloseRecoveryHonorsServerIdOverrideServerSwitchFenceAndRealtimeSettlement() = runTest {
        val item =
            ToAnswerItem(
                messageId = "m-ta-1",
                kind = ToAnswerCardKind.Question,
                addressee = ToAnswerAddressee.You,
                conversation = ToAnswerConversation(id = "ch-1", type = "thread", name = "Thread"),
                createdAt = "2026-12-27T06:00:00Z",
            )
        val closedCard = questionCard(state = "expired").copy(closedBy = ThreadActionCardClosedBy("u-mei", "mei"))

        // 1) Ambiguous close failure -> reread on origin server finds closed -> ends row, no toast.
        var activeServer = "srv-a"
        var storeState = SharedToAnswerState(serverId = "srv-a", items = listOf(item))
        val closeServers = mutableListOf<ServerId?>()
        val rereadArgs = mutableListOf<Triple<MessageId, String?, ServerId?>>()
        val endedCalls = mutableListOf<Pair<String, ToAnswerEnded>>()
        val toasts = mutableListOf<String>()
        val settled =
            closeToAnswerCardAndRecover(
                item = item,
                originServerId = "srv-a",
                currentServerId = { activeServer },
                readStoreState = { storeState },
                closeCard = { _, srv ->
                    closeServers += srv
                    DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false))
                },
                rereadCard = { id, ch, srv ->
                    rereadArgs += Triple(id, ch, srv)
                    closedCard
                },
                endRow = { id, how ->
                    endedCalls += id to how
                    storeState = storeState.copy(ended = storeState.ended + (id to how))
                },
                showToast = { toasts += it },
                closeCardFailedMessage = "Action failed",
            )
        assertTrue(settled)
        assertEquals(listOf<ServerId?>(ServerId("srv-a")), closeServers)
        assertEquals(listOf<Triple<MessageId, String?, ServerId?>>(Triple(MessageId("m-ta-1"), "ch-1", ServerId("srv-a"))), rereadArgs)
        assertEquals(listOf("m-ta-1" to ToAnswerEnded(state = "closed")), endedCalls)
        assertTrue(toasts.isEmpty())

        // 2) Ambiguous failure -> reread still prepared -> shows toast and returns false so closing spinner clears.
        storeState = SharedToAnswerState(serverId = "srv-a", items = listOf(item))
        toasts.clear()
        val stillOpenSettled =
            closeToAnswerCardAndRecover(
                item = item,
                originServerId = "srv-a",
                currentServerId = { activeServer },
                readStoreState = { storeState },
                closeCard = { _, _ -> DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false)) },
                rereadCard = { _, _, _ -> questionCard(state = "prepared") },
                endRow = { _, _ -> error("must not end still-prepared card") },
                showToast = { toasts += it },
                closeCardFailedMessage = "Action failed",
            )
        assertFalse(stillOpenSettled)
        assertEquals(listOf("Action failed"), toasts)

        // 3) Mid-flight server switch to srv-b -> passes origin srv-a on both calls, fences stale toast on srv-b.
        storeState = SharedToAnswerState(serverId = "srv-b", items = emptyList())
        toasts.clear()
        val switchedServers = mutableListOf<ServerId?>()
        val switchedSettled =
            closeToAnswerCardAndRecover(
                item = item,
                originServerId = "srv-a",
                currentServerId = { activeServer },
                readStoreState = { storeState },
                closeCard = { _, srv ->
                    switchedServers += srv
                    activeServer = "srv-b"
                    DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false))
                },
                rereadCard = { _, _, srv ->
                    switchedServers += srv
                    null
                },
                endRow = { _, _ -> error("must not end row on another server") },
                showToast = { toasts += it },
                closeCardFailedMessage = "Action failed",
            )
        assertFalse(switchedSettled)
        assertEquals(listOf<ServerId?>(ServerId("srv-a"), ServerId("srv-a")), switchedServers)
        assertTrue(toasts.isEmpty(), "must not show srv-a toast after switching to srv-b")

        // 4) Realtime already removed/ended row on origin server while close + reread failed -> suppresses spurious toast.
        activeServer = "srv-a"
        storeState = SharedToAnswerState(serverId = "srv-a", items = emptyList())
        toasts.clear()
        val realtimeSettled =
            closeToAnswerCardAndRecover(
                item = item,
                originServerId = "srv-a",
                currentServerId = { activeServer },
                readStoreState = { storeState },
                closeCard = { _, _ -> DataResult.Error(ScreenError(code = "action_close_contract_mismatch", retryable = false)) },
                rereadCard = { _, _, _ -> null },
                endRow = { _, _ -> error("already removed") },
                showToast = { toasts += it },
                closeCardFailedMessage = "Action failed",
            )
        assertFalse(realtimeSettled)
        assertTrue(toasts.isEmpty(), "must not toast when realtime already settled the row")
    }
}
