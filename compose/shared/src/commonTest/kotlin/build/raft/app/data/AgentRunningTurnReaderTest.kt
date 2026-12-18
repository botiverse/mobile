package build.raft.app.data

import build.raft.app.evaluateWorkingNowCanReadActivity
import build.raft.app.hasOwnWorkTurn
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerPermissions
import build.raft.app.model.ServerSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Unit tests for `botiverse/slock#19525` (`runningTurnReader.ts` + `canReadAgentActivity` +
 * `hasOwnTurn`): one read per running turn, heartbeat/refreshOnly suppression, idle grace retention,
 * in-flight invalidation on new turn start, transient-error retention vs new-turn clear, reconnect
 * epoch dedupe, shared concurrency semaphore, and permission matrix.
 */
class AgentRunningTurnReaderTest {
    private val serverId = "srv-1"
    private val agentId = "agent-1"

    private fun runningTurn(id: String, startedAt: Long = 1_000_000L): AgentActivityTurn =
        AgentActivityTurn(
            id = id,
            startedAtEpochMillis = startedAt,
            endedAtEpochMillis = startedAt,
            outcome = AgentActivityTurnOutcome.Unknown,
            trigger =
                AgentActivityTurnTrigger.Visible(
                    target = "#triage",
                    channelId = "ch-triage",
                    sender = "alice",
                    messageId = "m1",
                    display = AgentActivityTurnTrigger.Display.Channel("triage", "alice", thread = false),
                ),
            actions = emptyList(),
            toolCalls = 0,
            problems = emptyList(),
            problemCount = 0,
            messagesSent = 0,
            lastReplyMessageId = null,
            running = true,
        )

    private fun signal(
        status: AgentStatus? = AgentStatus.Working,
        detailKind: String? = null,
        isHeartbeat: Boolean = false,
        isRefreshOnly: Boolean = false,
        agent: String = agentId,
        server: String = serverId,
    ): RaftAgentActivityPushSignal =
        RaftAgentActivityPushSignal(
            serverId = server,
            agentId = agent,
            agentStatus = status,
            detailKind = detailKind,
            isHeartbeat = isHeartbeat,
            isRefreshOnly = isRefreshOnly,
        )

    @Test
    fun readsOncePerTurnIgnoresHeartbeatsKeepsThroughIdleGraceAndRereadsOnTurnStart() = runTest {
        var reads = 0
        var nextResult: AgentRunningTurnLoadResult = AgentRunningTurnLoadResult.Loaded(runningTurn("turn-1"))
        val signals = MutableSharedFlow<RaftAgentActivityPushSignal>(extraBufferCapacity = 16)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var now = 1_000_000L

        val reader =
            AgentRunningTurnReader(
                serverId = serverId,
                agentId = agentId,
                scope = backgroundScope,
                loadCurrentTurn = {
                    reads += 1
                    nextResult
                },
                activitySignals = signals,
                freshness = freshness,
                nowMillis = { now },
            )
        reader.start()
        runCurrent()
        assertEquals(1, reads)
        assertEquals("turn-1", reader.turn.value?.id)

        // Heartbeat, refreshOnly, ordinary tool activity while already settled, other agent/server -> 0 extra reads.
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = AGENT_RUNNING_TURN_START_KIND, isHeartbeat = true))
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = AGENT_RUNNING_TURN_START_KIND, isRefreshOnly = true))
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = "tool_call"))
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = AGENT_RUNNING_TURN_START_KIND, agent = "other"))
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = AGENT_RUNNING_TURN_START_KIND, server = "other"))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS * 2)
        runCurrent()
        assertEquals(1, reads)

        // Idle grace: transitioning to Online keeps the current turn line without reading.
        signals.tryEmit(signal(status = AgentStatus.Online))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS * 2)
        runCurrent()
        assertEquals(1, reads)
        assertEquals("turn-1", reader.turn.value?.id)

        // Work resumes after idle -> waits 250ms settle, then re-reads once.
        nextResult = AgentRunningTurnLoadResult.Loaded(runningTurn("turn-2"))
        signals.tryEmit(signal(status = AgentStatus.Working))
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(2, reads)
        assertEquals("turn-2", reader.turn.value?.id)

        // Back-to-back turn via model_request_started -> waits 250ms settle, then re-reads once.
        nextResult = AgentRunningTurnLoadResult.Loaded(runningTurn("turn-3"))
        signals.tryEmit(signal(status = AgentStatus.Thinking, detailKind = AGENT_RUNNING_TURN_START_KIND))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(3, reads)
        assertEquals("turn-3", reader.turn.value?.id)

        reader.stop()
    }

    @Test
    fun invalidatesInFlightReadOnNewTurnStartAndHandlesTransientFailureVsRefusal() = runTest {
        val firstGate = CompletableDeferred<AgentRunningTurnLoadResult>()
        val secondGate = CompletableDeferred<AgentRunningTurnLoadResult>()
        var loadCall = 0
        var nextResult: AgentRunningTurnLoadResult = AgentRunningTurnLoadResult.Failed
        val signals = MutableSharedFlow<RaftAgentActivityPushSignal>(extraBufferCapacity = 16)
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        var now = 2_000_000L

        val reader =
            AgentRunningTurnReader(
                serverId = serverId,
                agentId = agentId,
                scope = backgroundScope,
                loadCurrentTurn = {
                    loadCall += 1
                    when (loadCall) {
                        1 -> firstGate.await()
                        2 -> secondGate.await()
                        else -> nextResult
                    }
                },
                activitySignals = signals,
                freshness = freshness,
                nowMillis = { now },
            )
        reader.start()
        runCurrent()
        assertEquals(1, loadCall)

        // A new turn starts while read #1 is still in flight: read #1 must be invalidated.
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = AGENT_RUNNING_TURN_START_KIND))
        firstGate.complete(AgentRunningTurnLoadResult.Loaded(runningTurn("stale-turn-1")))
        runCurrent()
        assertNull(reader.turn.value, "Invalidated in-flight read must not populate turn")

        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(2, loadCall)
        secondGate.complete(AgentRunningTurnLoadResult.Loaded(runningTurn("turn-2")))
        runCurrent()
        assertEquals("turn-2", reader.turn.value?.id)

        // Transient failure on Reconnect (no new turn started) -> keeps existing turn-2.
        nextResult = AgentRunningTurnLoadResult.Failed
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = serverId, transportEpoch = 1L))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(3, loadCall)
        assertEquals("turn-2", reader.turn.value?.id)

        // Duplicate Reconnect with same transportEpoch -> ignored.
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = serverId, transportEpoch = 1L))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(3, loadCall)

        // New turn started, then read fails transiently -> clears to null instead of showing old turn-2.
        nextResult = AgentRunningTurnLoadResult.Failed
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = AGENT_RUNNING_TURN_START_KIND))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(4, loadCall)
        assertNull(reader.turn.value)

        // Unsettled activity obeys 5s floor before re-reading.
        now += 1_000L
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = "tool_call"))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(4, loadCall)

        now += AGENT_RUNNING_TURN_NO_TURN_REREAD_MS
        nextResult = AgentRunningTurnLoadResult.Refused
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = "tool_call"))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(5, loadCall)

        // Once Refused (4xx), unsettled activity no longer retries even after 5s.
        now += AGENT_RUNNING_TURN_NO_TURN_REREAD_MS * 2
        signals.tryEmit(signal(status = AgentStatus.Working, detailKind = "tool_call"))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(5, loadCall)

        // NetworkRestored still triggers a catch-up read.
        nextResult = AgentRunningTurnLoadResult.Loaded(runningTurn("turn-after-net"))
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        advanceTimeBy(AGENT_RUNNING_TURN_SETTLE_MS)
        runCurrent()
        assertEquals(6, loadCall)
        assertEquals("turn-after-net", reader.turn.value?.id)

        reader.stop()
    }

    @Test
    fun concurrencySemaphoreCapsConcurrentReadsAcrossMultipleReaders() = runTest {
        val limit = Semaphore(2)
        var inFlight = 0
        var maxInFlight = 0
        val gates = List(4) { CompletableDeferred<AgentRunningTurnLoadResult>() }
        var startedCount = 0

        val readers =
            List(4) { idx ->
                AgentRunningTurnReader(
                    serverId = serverId,
                    agentId = "agent-$idx",
                    scope = backgroundScope,
                    loadCurrentTurn = {
                        val myGate = gates[startedCount++]
                        inFlight += 1
                        if (inFlight > maxInFlight) maxInFlight = inFlight
                        try {
                            myGate.await()
                        } finally {
                            inFlight -= 1
                        }
                    },
                    concurrencyLimit = limit,
                )
            }

        readers.forEach { it.start() }
        runCurrent()
        assertEquals(2, inFlight)
        assertEquals(2, maxInFlight)

        gates[0].complete(AgentRunningTurnLoadResult.Loaded(runningTurn("t0")))
        gates[1].complete(AgentRunningTurnLoadResult.Loaded(runningTurn("t1")))
        runCurrent()
        assertEquals(2, inFlight)
        assertEquals(2, maxInFlight)

        gates[2].complete(AgentRunningTurnLoadResult.Loaded(runningTurn("t2")))
        gates[3].complete(AgentRunningTurnLoadResult.Loaded(runningTurn("t3")))
        runCurrent()
        assertEquals(0, inFlight)
        assertEquals(2, maxInFlight)

        readers.forEach { it.stop() }
    }

    @Test
    fun pushSignalsIgnoreCoarseFramesAndHasOwnWorkTurnExcludesWorkersOnlyOnlineAgents() = runTest {
        val signals = RaftAgentActivityPushSignals()
        val emitted = mutableListOf<RaftAgentActivityPushSignal>()
        backgroundScope.launch {
            signals.events.collect { emitted += it }
        }
        runCurrent()

        assertFalse(AgentStatus.Online.isLiveWorkActivity())
        assertTrue(AgentStatus.Working.isLiveWorkActivity())
        assertTrue(AgentStatus.Thinking.isLiveWorkActivity())

        val workersOnly =
            RaftLiveAgentActivityItem(
                agentId = "a1",
                name = "Reef",
                avatarWireValue = null,
                status = AgentStatus.Online,
                startedAt = 1_000L,
                runningWorkers = 2,
            )
        assertFalse(workersOnly.hasOwnWorkTurn(typing = false))
        assertTrue(workersOnly.hasOwnWorkTurn(typing = true))
        assertTrue(workersOnly.copy(status = AgentStatus.Working).hasOwnWorkTurn(typing = false))
        assertTrue(workersOnly.copy(status = AgentStatus.Thinking).hasOwnWorkTurn(typing = false))

        // Coarse presence event does not publish onto detailed activity signal bus.
        signals.publish(
            serverId,
            MemberPresenceUpdated(
                memberId = MemberId(agentId),
                presence = Presence.Active,
                agentStatus = AgentStatus.Working,
                coarseState = true,
            ),
        )
        runCurrent()
        assertTrue(emitted.isEmpty())

        // Detailed frame publishes with heartbeat/refreshOnly flags intact.
        signals.publish(
            serverId,
            MemberPresenceUpdated(
                memberId = MemberId(agentId),
                presence = Presence.Active,
                agentStatus = AgentStatus.Thinking,
                detailKind = AGENT_RUNNING_TURN_START_KIND,
                coarseState = false,
                isHeartbeat = false,
                isRefreshOnly = true,
            ),
        )
        runCurrent()
        assertEquals(
            listOf(
                RaftAgentActivityPushSignal(
                    serverId = serverId,
                    agentId = agentId,
                    agentStatus = AgentStatus.Thinking,
                    detailKind = AGENT_RUNNING_TURN_START_KIND,
                    isHeartbeat = false,
                    isRefreshOnly = true,
                )
            ),
            emitted,
        )
    }

    @Test
    fun evaluateWorkingNowCanReadActivityMatchesServerAccessMatrix() {
        val normalAgent =
            MemberProfile(
                id = MemberId("agent-1"),
                handle = "reef",
                displayName = "Reef",
                kind = MemberKind.Agent,
                serverId = ServerId(serverId),
                agentCreatorUserId = "creator-1",
                agentCreatorType = "human",
            )
        val archivedAgent = normalAgent.copy(id = MemberId("agent-archived"), agentDeletedAt = "2026-12-18T00:00:00Z")
        val appManagedAgent = normalAgent.copy(id = MemberId("agent-app"), managedByAppInstallId = "app-install-1")
        val remoteAgent = normalAgent.copy(id = MemberId("agent-remote"), serverId = ServerId("other-server"))
        val boundedAgent = normalAgent.copy(id = MemberId("agent-bounded"), profileProjection = "channel_summary")

        val state =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf(
                        serverId to
                            SharedServerMembersEntry(
                                serverId = serverId,
                                server = ServerSummary(id = ServerId(serverId), name = "Raft", permissions = ServerPermissions()),
                                members = listOf(normalAgent, archivedAgent, appManagedAgent, remoteAgent, boundedAgent),
                                status = SharedServerMembersLoadStatus.Loaded,
                            )
                    )
            )

        // Creator, owner, and admin can read normal agent's Activity; plain member cannot.
        assertTrue(evaluateWorkingNowCanReadActivity(serverId, "agent-1", state, currentUserId = "creator-1", sessionServerRole = "member"))
        assertTrue(evaluateWorkingNowCanReadActivity(serverId, "agent-1", state, currentUserId = "other-user", sessionServerRole = "owner"))
        assertTrue(evaluateWorkingNowCanReadActivity(serverId, "agent-1", state, currentUserId = "other-user", sessionServerRole = "admin"))
        assertFalse(evaluateWorkingNowCanReadActivity(serverId, "agent-1", state, currentUserId = "other-user", sessionServerRole = "member"))

        // Archived, app-managed, remote, and bounded agents are always hidden even from owners/creators.
        assertFalse(evaluateWorkingNowCanReadActivity(serverId, "agent-archived", state, currentUserId = "creator-1", sessionServerRole = "owner"))
        assertFalse(evaluateWorkingNowCanReadActivity(serverId, "agent-app", state, currentUserId = "creator-1", sessionServerRole = "owner"))
        assertFalse(evaluateWorkingNowCanReadActivity(serverId, "agent-remote", state, currentUserId = "creator-1", sessionServerRole = "owner"))
        assertFalse(evaluateWorkingNowCanReadActivity(serverId, "agent-bounded", state, currentUserId = "creator-1", sessionServerRole = "owner"))
    }
}
