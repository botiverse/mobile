package build.raft.app.data

import build.raft.app.data.realtime.GeneratedRealtimeContract
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.AgentFailedTurnAuthKind
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.AgentFailedTurnRefusalCategory
import build.raft.app.model.AgentTurnFailedCleared
import build.raft.app.model.AgentTurnFailedUpdated
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.thread.FailedTurnShowableGate
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.failedTurnConversationTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConversationFailedTurnsContractAndStoreTest {
    private val mapper = RealtimeEventMapper()
    private val server = "srv-1"

    private fun noticeFixture(
        turnId: String = "turn-1",
        agentId: String = "agent-niko",
        serverId: String = server,
        channelId: String = "ch-1",
        parentMessageId: String? = null,
        failureClass: AgentFailedTurnFailureClass = AgentFailedTurnFailureClass.ProviderServerError,
        resetsAt: String? = null,
        partialOutput: Boolean = false,
        canRetry: Boolean = true,
        canManage: Boolean = false,
        managerDisplayName: String? = null,
        providerName: String? = "Claude",
        runtimeName: String? = "Claude Code",
        authKind: AgentFailedTurnAuthKind? = null,
        createdAt: String = "2026-12-02T10:00:00.000Z",
    ) = AgentFailedTurnNotice(
        turnId = turnId,
        agentId = MemberId(agentId),
        serverId = ServerId(serverId),
        channelId = ChannelId(channelId),
        parentMessageId = parentMessageId?.let(::MessageId),
        failureClass = failureClass,
        resetsAt = resetsAt,
        partialOutput = partialOutput,
        canRetry = canRetry,
        canManage = canManage,
        managerDisplayName = managerDisplayName,
        providerName = providerName,
        runtimeName = runtimeName,
        authKind = authKind,
        createdAt = createdAt,
    )

    @Test
    fun socketContractAndFeatureFlagRegistration() {
        assertEquals("agent:turn_failed", RealtimeSocketEvents.AgentTurnFailed)
        assertEquals("agent:turn_failed", GeneratedRealtimeContract.SocketEvent.AgentTurnFailed)
        assertTrue(RealtimeSocketEvents.AgentTurnFailed in RealtimeSocketEvents.ServerWireEvents)

        assertEquals("agent:turn_failed_cleared", RealtimeSocketEvents.AgentTurnFailedCleared)
        assertEquals("agent:turn_failed_cleared", GeneratedRealtimeContract.SocketEvent.AgentTurnFailedCleared)
        assertTrue(RealtimeSocketEvents.AgentTurnFailedCleared in RealtimeSocketEvents.ServerWireEvents)

        assertEquals("failed_turn_notice", FAILED_TURN_NOTICE_FEATURE_FLAG_KEY)
        assertTrue(FAILED_TURN_NOTICE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(FAILED_TURN_NOTICE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(FAILED_TURN_NOTICE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
    }

    @Test
    fun realtimeMapperParsesTurnFailedAndClearedPayloadsStrictly() {
        val failed =
            assertIs<AgentTurnFailedUpdated>(
                mapper.map(
                    RealtimeSocketEvents.AgentTurnFailed,
                    """
                    {
                      "turnId": "turn-1",
                      "agentId": "agent-niko",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "parentMessageId": "msg-root",
                      "failureClass": "AuthError",
                      "resetsAt": null,
                      "partialOutput": true,
                      "canRetry": false,
                      "canManage": true,
                      "managerDisplayName": null,
                      "providerName": "Claude",
                      "runtimeName": "Claude Code",
                      "authKind": "api_key",
                      "rawDetail": "must_be_ignored_on_wire",
                      "createdAt": "2026-12-02T10:00:00.000Z"
                    }
                    """.trimIndent(),
                ),
            )
        assertEquals("turn-1", failed.notice.turnId)
        assertEquals("agent-niko", failed.notice.agentId.value)
        assertEquals("srv-1", failed.notice.serverId.value)
        assertEquals("ch-1", failed.notice.channelId.value)
        assertEquals("msg-root", failed.notice.parentMessageId?.value)
        assertEquals(AgentFailedTurnFailureClass.AuthError, failed.notice.failureClass)
        assertTrue(failed.notice.partialOutput)
        assertFalse(failed.notice.canRetry)
        assertTrue(failed.notice.canManage)
        assertEquals(AgentFailedTurnAuthKind.ApiKey, failed.notice.authKind)

        val outsider =
            assertIs<AgentTurnFailedUpdated>(
                mapper.map(
                    RealtimeSocketEvents.AgentTurnFailed,
                    """
                    {
                      "turnId": "turn-2",
                      "agentId": "agent-niko",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "parentMessageId": null,
                      "failureClass": "manager_action_required",
                      "resetsAt": null,
                      "partialOutput": false,
                      "canRetry": false,
                      "canManage": false,
                      "managerDisplayName": null,
                      "providerName": null,
                      "runtimeName": null,
                      "createdAt": "2026-12-02T10:01:00.000Z"
                    }
                    """.trimIndent(),
                ),
            )
        assertEquals(AgentFailedTurnFailureClass.ManagerActionRequired, outsider.notice.failureClass)
        assertNull(outsider.notice.authKind)

        val cleared =
            assertIs<AgentTurnFailedCleared>(
                mapper.map(
                    RealtimeSocketEvents.AgentTurnFailedCleared,
                    """
                    {
                      "agentId": "agent-niko",
                      "turnId": "turn-1",
                      "channelId": "ch-1",
                      "parentMessageId": "msg-root",
                      "reason": "retrying"
                    }
                    """.trimIndent(),
                ),
            )
        assertEquals("agent-niko", cleared.agentId.value)
        assertEquals("turn-1", cleared.turnId)
        assertEquals("ch-1", cleared.channelId.value)
        assertEquals("msg-root", cleared.parentMessageId?.value)
        assertEquals("retrying", cleared.reason)
    }

    @Test
    fun realtimeMapperMapsUnknownClassToFallbackAndRejectsMalformedPayloads() {
        val unknown =
            assertIs<AgentTurnFailedUpdated>(
                mapper.map(
                    RealtimeSocketEvents.AgentTurnFailed,
                    """
                    {
                      "turnId": "turn-1",
                      "agentId": "agent-niko",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "failureClass": "UnknownFutureError",
                      "partialOutput": false,
                      "canRetry": true,
                      "canManage": false,
                      "createdAt": "2026-12-02T10:00:00.000Z"
                    }
                    """.trimIndent(),
                ),
            )
        assertEquals(AgentFailedTurnFailureClass.Unknown, unknown.notice.failureClass)
        assertNull(unknown.notice.refusalCategory)
        assertNull(
            mapper.map(
                RealtimeSocketEvents.AgentTurnFailed,
                """{"turnId":"turn-1","agentId":"a1","serverId":"srv-1","channelId":"ch-1","failureClass":"RuntimeError","partialOutput":"false","canRetry":true,"canManage":false,"createdAt":"2026-12-02T10:00:00.000Z"}""",
            ),
        )
        assertNull(
            mapper.map(
                RealtimeSocketEvents.AgentTurnFailedCleared,
                """{"agentId":"a1","channelId":"ch-1","reason":"retrying"}""",
            ),
        )
    }

    @Test
    fun parsesModelRefusedErrorAndSkipsManagerRawDetailFetch() = runTest {
        val list =
            parseConversationFailedTurnsResponse(
                """
                {
                  "failedTurns": [
                    {
                      "turnId": "turn-cyber",
                      "agentId": "agent-niko",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "failureClass": "ModelRefusedError",
                      "refusalCategory": "cyber",
                      "partialOutput": false,
                      "canRetry": false,
                      "canManage": true,
                      "canDismiss": true,
                      "createdAt": "2026-12-30T10:00:00.000Z"
                    },
                    {
                      "turnId": "turn-bio",
                      "agentId": "agent-niko",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "failureClass": "ModelRefusedError",
                      "refusalCategory": "bio",
                      "partialOutput": true,
                      "canRetry": false,
                      "canManage": false,
                      "canDismiss": true,
                      "createdAt": "2026-12-30T10:01:00.000Z"
                    },
                    {
                      "turnId": "turn-future-cat",
                      "agentId": "agent-niko",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "failureClass": "ModelRefusedError",
                      "refusalCategory": "future_category",
                      "partialOutput": false,
                      "canRetry": false,
                      "canManage": true,
                      "canDismiss": true,
                      "createdAt": "2026-12-30T10:02:00.000Z"
                    }
                  ]
                }
                """.trimIndent(),
            )
        assertEquals(3, list.size)
        assertEquals(AgentFailedTurnFailureClass.ModelRefusedError, list[0].failureClass)
        assertEquals(AgentFailedTurnRefusalCategory.Cyber, list[0].refusalCategory)
        assertTrue(list[0].canDismiss)
        assertEquals(AgentFailedTurnRefusalCategory.Bio, list[1].refusalCategory)
        assertTrue(list[1].partialOutput)
        assertNull(list[2].refusalCategory, "unknown refusalCategory must normalize to null")

        var detailCalls = 0
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ -> listOf(list[0]) },
                fetchDetail = { _, _, _ ->
                    detailCalls++
                    "unexpected detail"
                },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
            )
        store.loadRawDetailIfManager(server, list[0])
        runCurrent()
        assertEquals(0, detailCalls, "ModelRefusedError must never fetch GET /detail")
        assertNull(store.state.value.rawDetailByTurnId[list[0].turnId])
    }

    @Test
    fun parsesHttpListAndManagerDetailResponses() {
        val list =
            parseConversationFailedTurnsResponse(
                """
                {
                  "failedTurns": [
                    {
                      "turnId": "t1",
                      "agentId": "a1",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "parentMessageId": null,
                      "failureClass": "TimeoutError",
                      "resetsAt": null,
                      "partialOutput": false,
                      "canRetry": true,
                      "canManage": false,
                      "managerDisplayName": null,
                      "providerName": "OpenAI",
                      "runtimeName": "Codex",
                      "createdAt": "2026-12-02T10:00:00.000Z"
                    },
                    {
                      "turnId": "t2",
                      "agentId": "a2",
                      "serverId": "srv-1",
                      "channelId": "ch-1",
                      "parentMessageId": null,
                      "failureClass": "RuntimeError",
                      "resetsAt": null,
                      "partialOutput": false,
                      "canRetry": true,
                      "canManage": true,
                      "managerDisplayName": null,
                      "providerName": null,
                      "runtimeName": null,
                      "canDismiss": true,
                      "createdAt": "2026-12-02T10:01:00.000Z"
                    },
                    {"invalid": true}
                  ]
                }
                """.trimIndent(),
            )
        assertEquals(listOf("t1", "t2"), list.map { it.turnId })
        // `canDismiss` (#proj-runtime:#173) is optional: servers before it omit it, which means no ×.
        assertFalse(list[0].canDismiss)
        assertTrue(list[1].canDismiss)

        assertEquals(
            "HTTP 503 upstream",
            parseFailedTurnDetailResponse("""{"turnId":"t1","rawDetail":"  HTTP 503 upstream  "}"""),
        )
        assertNull(parseFailedTurnDetailResponse("""{"turnId":"t1","rawDetail":"   "}"""))
        assertNull(parseFailedTurnDetailResponse("""{"turnId":"t1","rawDetail":null}"""))
    }

    @Test
    fun flagOffPerformsZeroNetworkCallsAndIgnoresSocketPushes() = runTest {
        var fetchCalls = 0
        var detailCalls = 0
        var retryCalls = 0
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ ->
                    fetchCalls++
                    listOf(noticeFixture())
                },
                fetchDetail = { _, _, _ ->
                    detailCalls++
                    "detail"
                },
                dispatchRetry = { _, _ ->
                    retryCalls++
                    AgentFailedTurnRetryResult.Success
                },
                isEnabledForServer = { false },
            )
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()
        store.consume(server, AgentTurnFailedUpdated(noticeFixture()))
        store.loadRawDetailIfManager(server, noticeFixture(canManage = true))
        val retryResult = store.retry(server, noticeFixture())
        runCurrent()

        assertEquals(0, fetchCalls)
        assertEquals(0, detailCalls)
        assertEquals(0, retryCalls)
        assertEquals(AgentFailedTurnRetryResult.Failed, retryResult)
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())
    }

    @Test
    fun livePushDuringInFlightReadWinsOverStaleRestResponse() = runTest {
        var clock = 1_000L
        val pendingRead = CompletableDeferred<List<AgentFailedTurnNotice>>()
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ -> pendingRead.await() },
                fetchDetail = { _, _, _ -> null },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
                now = { clock },
            )
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()

        // While initial read is in flight, a live cleared push arrives for agent-niko.
        clock = 1_500L
        val staleNotice = noticeFixture(turnId = "turn-old", agentId = "agent-niko")
        store.consume(server, AgentTurnFailedUpdated(staleNotice))
        clock = 1_600L
        store.consume(
            server,
            AgentTurnFailedCleared(
                agentId = MemberId("agent-niko"),
                turnId = "turn-old",
                channelId = ChannelId("ch-1"),
                parentMessageId = null,
                reason = "agent_replied",
            ),
        )

        // Now the older REST read finishes carrying turn-old + turn-other.
        clock = 2_000L
        val otherNotice = noticeFixture(turnId = "turn-other", agentId = "agent-kirby")
        pendingRead.complete(listOf(staleNotice, otherNotice))
        runCurrent()

        val held = store.state.value.heldNoticesFor(server, target)
        assertEquals(listOf("agent-kirby"), held.map { it.notice.agentId.value })
    }

    @Test
    fun retryClearsOnSuccessRefreshesOnConflictAndKeepsNoticeOnOfflineOrRateLimit() = runTest {
        var nextRetryResult: AgentFailedTurnRetryResult = AgentFailedTurnRetryResult.ComputerOffline
        var refreshCount = 0
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ ->
                    refreshCount++
                    emptyList()
                },
                fetchDetail = { _, _, _ -> null },
                dispatchRetry = { _, _ -> nextRetryResult },
            )
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        val notice = noticeFixture(turnId = "turn-1")
        store.acquire(server, target)
        runCurrent()
        assertEquals(1, refreshCount)

        store.consume(server, AgentTurnFailedUpdated(notice))
        assertEquals(1, store.state.value.heldNoticesFor(server, target).size)

        // 503 offline keeps notice visible.
        assertEquals(AgentFailedTurnRetryResult.ComputerOffline, store.retry(server, notice))
        assertEquals(1, store.state.value.heldNoticesFor(server, target).size)
        assertFalse("turn-1" in store.state.value.retryingTurnIds)

        // 429 rate limited keeps notice visible.
        nextRetryResult = AgentFailedTurnRetryResult.RateLimited
        assertEquals(AgentFailedTurnRetryResult.RateLimited, store.retry(server, notice))
        assertEquals(1, store.state.value.heldNoticesFor(server, target).size)

        // 409/403 triggers authoritative refresh.
        nextRetryResult = AgentFailedTurnRetryResult.RefreshRequired
        assertEquals(AgentFailedTurnRetryResult.RefreshRequired, store.retry(server, notice))
        runCurrent()
        assertEquals(2, refreshCount)

        // 200 clears notice immediately.
        store.consume(server, AgentTurnFailedUpdated(notice))
        nextRetryResult = AgentFailedTurnRetryResult.Success
        assertEquals(AgentFailedTurnRetryResult.Success, store.retry(server, notice))
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())
    }

    @Test
    fun loadRawDetailFetchesOnlyOnceAndOnlyForManagers() = runTest {
        var detailCalls = 0
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ -> emptyList() },
                fetchDetail = { _, _, _ ->
                    detailCalls++
                    "HTTP 500 internal error"
                },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
            )
        store.bindServer(server)

        // Non-manager never calls detail endpoint.
        store.loadRawDetailIfManager(server, noticeFixture(turnId = "t-member", canManage = false))
        runCurrent()
        assertEquals(0, detailCalls)
        assertNull(store.state.value.rawDetailByTurnId["t-member"])

        // Manager fetches once and caches.
        val managerNotice = noticeFixture(turnId = "t-mgr", canManage = true)
        store.loadRawDetailIfManager(server, managerNotice)
        store.loadRawDetailIfManager(server, managerNotice)
        runCurrent()
        assertEquals(1, detailCalls)
        assertEquals(
            FailedTurnRawDetailState.Loaded("HTTP 500 internal error"),
            store.state.value.rawDetailByTurnId["t-mgr"],
        )

        // Server switch clears cached details.
        store.bindServer("srv-2")
        assertTrue(store.state.value.rawDetailByTurnId.isEmpty())
    }

    @Test
    fun elapsedQuotaExhaustedIsIgnoredOnPushAndPrunedAtResetWhileManagerUnblockedKeepsRetry() = runTest {
        val beforeResetMs = parseRaftTimestampEpochMillisOrNull("2026-12-02T11:59:00.000Z")!!
        val atResetMs = parseRaftTimestampEpochMillisOrNull("2026-12-02T12:00:00.000Z")!!
        var clock = beforeResetMs
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ -> emptyList() },
                fetchDetail = { _, _, _ -> null },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
                now = { clock },
            )
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()

        val quotaWithReset =
            noticeFixture(
                turnId = "turn-quota",
                agentId = "agent-niko",
                failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                resetsAt = "2026-12-02T12:00:00.000Z",
                canRetry = false,
            )
        assertFalse(isFailedTurnQuotaResetElapsed(quotaWithReset, beforeResetMs))
        assertTrue(isFailedTurnQuotaResetElapsed(quotaWithReset, atResetMs))

        // Before reset: accepted and visible.
        store.consume(server, AgentTurnFailedUpdated(quotaWithReset))
        assertEquals(listOf("turn-quota"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })

        // At reset: pruned locally immediately (0 ms) and subsequent already-elapsed pushes are ignored.
        clock = atResetMs
        assertEquals(1, store.pruneExpiredQuotaNotices(server, target, atResetMs))
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())

        store.consume(server, AgentTurnFailedUpdated(quotaWithReset))
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())

        // Manager switched model early -> server sends resetsAt = null, canRetry = true -> still shown for Retry.
        val unblockedEarly =
            noticeFixture(
                turnId = "turn-unblocked",
                agentId = "agent-niko",
                failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                resetsAt = null,
                canRetry = true,
            )
        assertFalse(isFailedTurnQuotaResetElapsed(unblockedEarly, atResetMs))
        store.consume(server, AgentTurnFailedUpdated(unblockedEarly))
        assertEquals(listOf("turn-unblocked"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
    }

    @Test
    fun quotaAutoResumeFlagKeepsEligibleRowAlivePastResetsAtWhileExpiringWeeklyLimits() = runTest {
        val createdAt = "2026-12-02T10:00:00.000Z"
        val shortReset = "2026-12-02T12:00:00.000Z"
        val atShortResetMs = parseRaftTimestampEpochMillisOrNull(shortReset)!!
        val weeklyReset = "2026-12-05T10:00:00.000Z"
        val atWeeklyResetMs = parseRaftTimestampEpochMillisOrNull(weeklyReset)!!
        var clock = atShortResetMs

        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ -> emptyList() },
                fetchDetail = { _, _, _ -> null },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
                isEnabledForServer = { it == server },
                isAutoResumeEnabledForServer = { it == server },
                now = { clock },
            )
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()

        val eligibleQuota =
            noticeFixture(
                turnId = "turn-auto",
                agentId = "agent-niko",
                failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                resetsAt = shortReset,
                canRetry = false,
            ).copy(createdAt = createdAt)
        assertTrue(isQuotaAutoResumeEligible(eligibleQuota))
        assertFalse(shouldAutoExpireQuotaLocally(eligibleQuota, atShortResetMs, autoResumeEnabled = true))
        assertTrue(shouldAutoExpireQuotaLocally(eligibleQuota, atShortResetMs, autoResumeEnabled = false))

        // With auto-resume ON, eligible notice survives past resetsAt and is NOT pruned locally.
        store.consume(server, AgentTurnFailedUpdated(eligibleQuota))
        assertEquals(listOf("turn-auto"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
        assertEquals(0, store.pruneExpiredQuotaNotices(server, target, atShortResetMs))
        assertEquals(listOf("turn-auto"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })

        // Server socket clear removes it once auto-resume dispatches.
        store.consume(
            server,
            AgentTurnFailedCleared(
                agentId = MemberId("agent-niko"),
                turnId = "turn-auto",
                channelId = ChannelId("ch-1"),
                parentMessageId = null,
                reason = "retrying",
            ),
        )
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())

        // Weekly limit (>24h TTL) is ineligible and still locally expires at resetsAt even with flag ON.
        val weeklyQuota =
            noticeFixture(
                turnId = "turn-weekly",
                agentId = "agent-niko",
                failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                resetsAt = weeklyReset,
                canRetry = false,
            ).copy(createdAt = createdAt)
        assertFalse(isQuotaAutoResumeEligible(weeklyQuota))
        assertTrue(shouldAutoExpireQuotaLocally(weeklyQuota, atWeeklyResetMs, autoResumeEnabled = true))

        clock = atShortResetMs
        store.consume(server, AgentTurnFailedUpdated(weeklyQuota))
        assertEquals(listOf("turn-weekly"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
        clock = atWeeklyResetMs
        assertEquals(1, store.pruneExpiredQuotaNotices(server, target, atWeeklyResetMs))
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())
    }

    /** A store whose dismiss calls each wait on their own deferred, with the reads gated as in [gatedStore]. */
    private fun TestScope.dismissStore(
        reads: GatedFailedTurnReads,
        dismissals: MutableList<CompletableDeferred<AgentFailedTurnDismissResult>>,
        clock: () -> Long,
    ) = SharedConversationFailedTurnStore(
        scope = backgroundScope,
        fetchNotices = { _, _ -> reads.fetch() },
        fetchDetail = { _, _, _ -> null },
        dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
        dispatchDismiss = { _, _ ->
            val call = CompletableDeferred<AgentFailedTurnDismissResult>()
            dismissals += call
            call.await()
        },
        now = clock,
    )

    @Test
    fun dismissHidesAtOnceAndARepublishOfTheSameFailureStaysHidden() = runTest {
        var clock = 1_000L
        val reads = GatedFailedTurnReads()
        val dismissals = mutableListOf<CompletableDeferred<AgentFailedTurnDismissResult>>()
        val store = dismissStore(reads, dismissals) { clock }
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        val notice = noticeFixture(turnId = "turn-1").copy(canDismiss = true)
        store.acquire(server, target)
        runCurrent()
        reads.pending[0].complete(listOf(notice))
        runCurrent()

        clock = 2_000L
        val result = async { store.dismiss(server, notice) }
        runCurrent()
        assertEquals(1, dismissals.size)
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty(), "hidden before the server answers")

        // A blocker-cleared re-publish of the same turn racing the dismiss does not bring it back.
        clock = 2_100L
        store.consume(server, AgentTurnFailedUpdated(notice.copy(canRetry = true)))
        dismissals[0].complete(AgentFailedTurnDismissResult.Success)
        assertEquals(AgentFailedTurnDismissResult.Success, result.await())
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())

        // Nor does a read that still lists it; a new failure of the same agent shows again.
        store.refresh(server, target)
        runCurrent()
        reads.pending[1].complete(listOf(notice))
        runCurrent()
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())
        clock = 3_000L
        store.consume(server, AgentTurnFailedUpdated(noticeFixture(turnId = "turn-2").copy(canDismiss = true)))
        assertEquals(listOf("turn-2"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
    }

    @Test
    fun dismissFailureBringsTheNoticeBackAndRereads() = runTest {
        var clock = 1_000L
        val reads = GatedFailedTurnReads()
        val dismissals = mutableListOf<CompletableDeferred<AgentFailedTurnDismissResult>>()
        val store = dismissStore(reads, dismissals) { clock }
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        val notice = noticeFixture(turnId = "turn-1").copy(canDismiss = true)
        store.acquire(server, target)
        runCurrent()
        reads.pending[0].complete(listOf(notice))
        runCurrent()

        clock = 2_000L
        val result = async { store.dismiss(server, notice) }
        runCurrent()
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())

        clock = 2_100L
        val traceId = "0123456789abcdef0123456789abcdef"
        dismissals[0].complete(AgentFailedTurnDismissResult.Failed(traceId))
        // The caller gets the failure (and its trace id) for the error toast.
        assertEquals(AgentFailedTurnDismissResult.Failed(traceId), result.await())
        runCurrent()
        assertEquals(listOf("turn-1"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
        assertEquals(2, reads.calls, "an authoritative read is queued after the rollback")

        // The rolled-back turn is no longer suppressed: the read's copy and later pushes apply.
        clock = 2_200L
        reads.pending[1].complete(listOf(notice.copy(canRetry = false)))
        runCurrent()
        assertFalse(store.state.value.heldNoticesFor(server, target).single().notice.canRetry)
    }

    /** "Agents working" drops an agent only for a genuinely new failure (botiverse/slock#19729). */
    @Test
    fun onlyAGenuinelyNewFailedTurnIsReported() = runTest {
        var clock = parseRaftTimestampEpochMillisOrNull("2026-12-02T10:00:00.000Z")!!
        val reported = mutableListOf<Pair<String, String>>()
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ -> emptyList() },
                fetchDetail = { _, _, _ -> null },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
                dispatchDismiss = { _, _ -> AgentFailedTurnDismissResult.Success },
                onNewFailedTurn = { serverId, agentId -> reported += serverId to agentId },
                now = { clock },
            )
        store.acquire(server, FailedTurnConversationTarget(channelId = "ch-1"))
        runCurrent()

        val first = noticeFixture(turnId = "turn-1")
        store.consume(server, AgentTurnFailedUpdated(first))
        assertEquals(listOf(server to "agent-niko"), reported)

        // The same turn again, an older one, and an elapsed quota one.
        store.consume(server, AgentTurnFailedUpdated(first.copy(canRetry = false)))
        store.consume(server, AgentTurnFailedUpdated(noticeFixture(turnId = "turn-0", createdAt = "2026-12-02T09:00:00.000Z")))
        clock += 60_000L
        store.consume(
            server,
            AgentTurnFailedUpdated(
                noticeFixture(
                    turnId = "turn-quota",
                    failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                    resetsAt = "2026-12-02T10:00:30.000Z",
                    canRetry = false,
                    createdAt = "2026-12-02T10:00:10.000Z",
                ),
            ),
        )
        assertEquals(1, reported.size)

        // Dismissed, then re-published.
        store.dismiss(server, first)
        store.consume(server, AgentTurnFailedUpdated(first))
        assertEquals(1, reported.size)

        store.consume(server, AgentTurnFailedUpdated(noticeFixture(turnId = "turn-2", createdAt = "2026-12-02T10:01:00.000Z")))
        assertEquals(2, reported.size)
    }

    /** Hiding the last notice removes the line that asked for it: that must not cancel the request. */
    @Test
    fun cancellingTheDismissCallerKeepsTheRequestAndTheNoticeHidden() = runTest {
        var clock = 1_000L
        val reads = GatedFailedTurnReads()
        val dismissals = mutableListOf<CompletableDeferred<AgentFailedTurnDismissResult>>()
        var requestCompleted = false
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ -> reads.fetch() },
                fetchDetail = { _, _, _ -> null },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
                dispatchDismiss = { _, _ ->
                    val call = CompletableDeferred<AgentFailedTurnDismissResult>()
                    dismissals += call
                    call.await().also { requestCompleted = true }
                },
                now = { clock },
            )
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        val notice = noticeFixture(turnId = "turn-1").copy(canDismiss = true)
        store.acquire(server, target)
        runCurrent()
        reads.pending[0].complete(listOf(notice))
        runCurrent()

        clock = 2_000L
        val caller = async { store.dismiss(server, notice) }
        runCurrent()
        caller.cancel()
        runCurrent()
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty(), "the notice does not come back")

        dismissals.single().complete(AgentFailedTurnDismissResult.Success)
        runCurrent()
        assertTrue(requestCompleted, "the request ran to its end")
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())
    }

    /** A store whose reads each wait on their own deferred, so a test controls when each lands. */
    private class GatedFailedTurnReads {
        val pending = mutableListOf<CompletableDeferred<List<AgentFailedTurnNotice>?>>()
        val calls: Int get() = pending.size

        /** Completing a read with null is a failed read (what the real fetcher returns on error). */
        suspend fun fetch(): List<AgentFailedTurnNotice>? {
            val read = CompletableDeferred<List<AgentFailedTurnNotice>?>()
            pending += read
            return read.await()
        }
    }

    private fun TestScope.gatedStore(
        reads: GatedFailedTurnReads,
        clock: () -> Long,
    ) = SharedConversationFailedTurnStore(
        scope = backgroundScope,
        fetchNotices = { _, _ -> reads.fetch() },
        fetchDetail = { _, _, _ -> null },
        dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
        now = clock,
    )

    @Test
    fun concurrentAcquiresOfOneConversationSendOneRead() = runTest {
        val reads = GatedFailedTurnReads()
        val store = gatedStore(reads) { 1_000L }
        val target = FailedTurnConversationTarget(channelId = "ch-1")

        repeat(4) { store.acquire(server, target) }
        runCurrent()
        assertEquals(1, reads.calls)

        // A mount arriving while that read is in flight joins it.
        store.acquire(server, target)
        runCurrent()
        assertEquals(1, reads.calls)

        reads.pending[0].complete(listOf(noticeFixture()))
        runCurrent()
        assertEquals(1, store.state.value.heldNoticesFor(server, target).size)
        assertEquals(1, reads.calls)
    }

    @Test
    fun forcedRefreshesDuringAnInFlightReadKeepItAndRunExactlyOneFollowUp() = runTest {
        var clock = 1_000L
        val reads = GatedFailedTurnReads()
        val store = gatedStore(reads) { clock }
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()
        assertEquals(1, reads.calls)

        // Reconnect, quota tick and reset session all land while the first read is in flight.
        clock = 1_100L
        repeat(3) { store.refresh(server, target) }
        runCurrent()
        assertEquals(1, reads.calls)

        // The first read is not cancelled: its result lands, then exactly one follow-up starts.
        clock = 1_200L
        reads.pending[0].complete(listOf(noticeFixture(turnId = "turn-first")))
        runCurrent()
        assertEquals(listOf("turn-first"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
        assertEquals(2, reads.calls)

        clock = 1_300L
        reads.pending[1].complete(listOf(noticeFixture(turnId = "turn-follow-up")))
        runCurrent()
        assertEquals(listOf("turn-follow-up"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
        assertEquals(2, reads.calls)

        // With nothing in flight a forced refresh reads at once, even while the last read is fresh.
        store.refresh(server, target)
        runCurrent()
        assertEquals(3, reads.calls)
    }

    @Test
    fun remountWithinTheFreshWindowDoesNotReReadAndKeepsTakingPushes() = runTest {
        var clock = 1_000L
        val reads = GatedFailedTurnReads()
        val store = gatedStore(reads) { clock }
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()
        reads.pending[0].complete(emptyList())
        runCurrent()

        // A transient unmount/remount (page flag flip, quick close and reopen) does not re-read.
        clock = 2_000L
        store.release(server, target)
        store.consume(server, AgentTurnFailedUpdated(noticeFixture(turnId = "turn-while-closed")))
        store.acquire(server, target)
        runCurrent()
        assertEquals(1, reads.calls)
        assertEquals(
            listOf("turn-while-closed"),
            store.state.value.heldNoticesFor(server, target).map { it.notice.turnId },
        )

        // Past the window, the last release forgets the notices and the next open reads again.
        clock = 2_000L + CONVERSATION_FAILED_TURNS_FRESH_READ_TTL_MS
        store.release(server, target)
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())
        store.consume(server, AgentTurnFailedUpdated(noticeFixture(turnId = "turn-ignored")))
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())
        store.acquire(server, target)
        runCurrent()
        assertEquals(2, reads.calls)
    }

    /** A network client that answers each failed-turns read with the next queued response. */
    private class QueuedFailedTurnsClient(vararg responses: HomeNetworkResponse) : RaftNetworkClient {
        private val queue = ArrayDeque(responses.toList())
        var calls = 0

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            calls++
            return queue.removeFirst()
        }
    }

    private fun TestScope.realFetcherStore(client: RaftNetworkClient, clock: () -> Long) =
        SharedConversationFailedTurnStore(
            scope = backgroundScope,
            fetchNotices = { serverId, target -> fetchConversationFailedTurns(client, serverId, target) },
            fetchDetail = { _, _, _ -> null },
            dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
            now = clock,
        )

    private val oneNoticeBody =
        """{"failedTurns":[{"turnId":"t-held","agentId":"a1","serverId":"srv-1","channelId":"ch-1",""" +
            """"parentMessageId":null,"failureClass":"TimeoutError","resetsAt":null,"partialOutput":false,""" +
            """"canRetry":true,"canManage":false,"managerDisplayName":null,"providerName":"OpenAI",""" +
            """"runtimeName":"Codex","createdAt":"2026-12-02T10:00:00.000Z"}]}"""

    @Test
    fun theRealFetcherReportsFailedReadsAsNull() = runTest {
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        val client =
            QueuedFailedTurnsClient(
                HomeNetworkResponse(code = 503, bodyText = """{"error":"upstream"}"""),
                HomeNetworkResponse(code = 0, bodyText = null),
                HomeNetworkResponse(code = 200, bodyText = """{"unexpected":true}"""),
                HomeNetworkResponse(code = 200, bodyText = """{"failedTurns":[]}"""),
            )
        assertNull(fetchConversationFailedTurns(client, ServerId(server), target))
        assertNull(fetchConversationFailedTurns(client, ServerId(server), target))
        assertNull(fetchConversationFailedTurns(client, ServerId(server), target))
        assertEquals(emptyList(), fetchConversationFailedTurns(client, ServerId(server), target))
    }

    @Test
    fun aFailedReadIsNotFreshSoTheNextOpenReadsAgain() = runTest {
        val client =
            QueuedFailedTurnsClient(
                HomeNetworkResponse(code = 503, bodyText = """{"error":"upstream"}"""),
                HomeNetworkResponse(code = 0, bodyText = null),
                HomeNetworkResponse(code = 200, bodyText = oneNoticeBody),
            )
        val store = realFetcherStore(client) { 1_000L }
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()
        store.release(server, target)
        store.acquire(server, target)
        runCurrent()
        assertEquals(2, client.calls)
        store.release(server, target)
        store.acquire(server, target)
        runCurrent()
        assertEquals(3, client.calls)
        assertEquals(listOf("t-held"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
    }

    @Test
    fun aFailedReadKeepsThePreviousNoticesAndIsNotFresh() = runTest {
        var clock = 1_000L
        val client =
            QueuedFailedTurnsClient(
                HomeNetworkResponse(code = 200, bodyText = oneNoticeBody),
                HomeNetworkResponse(code = 403, bodyText = """{"code":"forbidden"}"""),
                HomeNetworkResponse(code = 0, bodyText = null),
            )
        val store = realFetcherStore(client) { clock }
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()
        assertEquals(listOf("t-held"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })

        // A reconnect read is refused: the held notice stays.
        clock = 2_000L
        store.refresh(server, target)
        runCurrent()
        assertEquals(2, client.calls)
        assertEquals(listOf("t-held"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })

        // The refused read did not count as fresh (the 200 at 1 000 ms still would have), so a
        // read-unless-fresh reads again; that offline read keeps the notice too.
        store.refreshIfStale(server, target)
        runCurrent()
        assertEquals(3, client.calls)
        assertEquals(listOf("t-held"), store.state.value.heldNoticesFor(server, target).map { it.notice.turnId })
    }

    @Test
    fun aStrayCancellationDoesNotLeaveTheReadStuckInFlight() = runTest {
        var calls = 0
        val store =
            SharedConversationFailedTurnStore(
                scope = backgroundScope,
                fetchNotices = { _, _ ->
                    calls++
                    if (calls == 1) throw CancellationException("request timed out") else emptyList()
                },
                fetchDetail = { _, _, _ -> null },
                dispatchRetry = { _, _ -> AgentFailedTurnRetryResult.Success },
                now = { 1_000L },
            )
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()
        assertEquals(1, calls)

        // Not registered as in flight any more: a forced refresh reads at once (no follow-up queued
        // behind a dead read), and so does a reopen.
        store.refresh(server, target)
        runCurrent()
        assertEquals(2, calls)
    }

    @Test
    fun aReadLandingAfterTheLastMountLeftWithARefreshQueuedIsNotFresh() = runTest {
        val reads = GatedFailedTurnReads()
        val store = gatedStore(reads) { 1_000L }
        val target = FailedTurnConversationTarget(channelId = "ch-1")
        store.acquire(server, target)
        runCurrent()
        store.refresh(server, target)
        store.release(server, target)
        reads.pending[0].complete(listOf(noticeFixture()))
        runCurrent()
        // No follow-up runs for an unmounted conversation, and the stale result is not kept.
        assertEquals(1, reads.calls)
        assertTrue(store.state.value.heldNoticesFor(server, target).isEmpty())

        // A remount within the fresh window reads again.
        store.acquire(server, target)
        runCurrent()
        assertEquals(2, reads.calls)
    }

    @Test
    fun refreshIfStaleReadsAfterARefusedReadButNotAfterAFreshOne() = runTest {
        var clock = 1_000L
        val reads = GatedFailedTurnReads()
        val store = gatedStore(reads) { clock }
        val target = FailedTurnConversationTarget(channelId = "ch-1")

        // Opened while previewing: the read is refused. Joining reads again.
        store.acquire(server, target)
        runCurrent()
        reads.pending[0].complete(null)
        runCurrent()
        store.refreshIfStale(server, target)
        runCurrent()
        assertEquals(2, reads.calls)
        reads.pending[1].complete(listOf(noticeFixture()))
        runCurrent()
        assertEquals(1, store.state.value.heldNoticesFor(server, target).size)

        // The line becoming showable right after a read succeeded adds no read.
        clock = 1_100L
        store.refreshIfStale(server, target)
        runCurrent()
        assertEquals(2, reads.calls)

        // Past the fresh window it reads.
        clock = 1_000L + CONVERSATION_FAILED_TURNS_FRESH_READ_TTL_MS + 1
        store.refreshIfStale(server, target)
        runCurrent()
        assertEquals(3, reads.calls)
        reads.pending[2].complete(emptyList())
        runCurrent()
    }

    @Test
    fun refreshIfStaleDuringAnInFlightReadRetriesOnlyIfThatReadFails() = runTest {
        val reads = GatedFailedTurnReads()
        val store = gatedStore(reads) { 1_000L }
        val target = FailedTurnConversationTarget(channelId = "ch-1")

        // The page's composer flag settles while the first read is in flight and that read succeeds.
        store.acquire(server, target)
        runCurrent()
        store.refreshIfStale(server, target)
        reads.pending[0].complete(emptyList())
        runCurrent()
        assertEquals(1, reads.calls)

        // Joined while a refused read was in flight: exactly one more read after it fails.
        val other = FailedTurnConversationTarget(channelId = "ch-2")
        store.acquire(server, other)
        runCurrent()
        store.refreshIfStale(server, other)
        reads.pending[1].complete(null)
        runCurrent()
        assertEquals(3, reads.calls)
        reads.pending[2].complete(null)
        runCurrent()
        assertEquals(3, reads.calls)
    }

    @Test
    fun showableGateFiresOnlyWhenTheLineTurnsOn() {
        val loadingThenShown = FailedTurnShowableGate(canShow = false)
        assertTrue(loadingThenShown.becameShowable(true))
        assertFalse(loadingThenShown.becameShowable(true))
        assertFalse(loadingThenShown.becameShowable(false))
        assertTrue(loadingThenShown.becameShowable(true))

        val shownFromTheStart = FailedTurnShowableGate(canShow = true)
        assertFalse(shownFromTheStart.becameShowable(true))
        assertFalse(shownFromTheStart.becameShowable(false))
    }

    @Test
    fun bindingTargetFollowsConversationIdsNotWhetherTheLineCanShow() {
        val shown =
            RaftThreadScreenPayload(
                instanceId = "shared-shell-thread-ch-1",
                sourceThreadId = "ch-1",
                showComposer = true,
                joined = true,
                channelArchived = false,
            )
        val target = shown.failedTurnConversationTarget()
        assertEquals(FailedTurnConversationTarget(channelId = "ch-1"), target)
        // Composer / joined / archived flips while the page loads must not change the binding.
        assertEquals(target, shown.copy(showComposer = false).failedTurnConversationTarget())
        assertEquals(target, shown.copy(joined = false).failedTurnConversationTarget())
        assertEquals(target, shown.copy(channelArchived = true).failedTurnConversationTarget())
    }
}
