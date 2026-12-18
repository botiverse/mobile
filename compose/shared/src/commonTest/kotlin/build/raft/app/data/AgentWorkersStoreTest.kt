package build.raft.app.data

import build.raft.app.model.AgentWorkersChanged
import build.raft.app.model.MemberId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

// Payloads verified against botiverse/slock `packages/shared/src/workersSnapshot.ts`,
// `packages/server/src/routes/agents.ts`, and `packages/web/tests/agentWorkersHook.behavior.test.tsx`.
class AgentWorkersStoreTest {
    private val serverId = "server-1"
    private val agent1 = MemberId("agent-1")
    private val agent2 = MemberId("agent-2")

    private fun workerRow(
        agentId: MemberId = agent1,
        worker: String = "w1",
        objectRef: String = "#eng:#7",
        state: AgentWorkerState = AgentWorkerState.Running,
        since: String = "2026-11-23T10:00:00.000Z",
    ): AgentWorkerRow =
        AgentWorkerRow(
            agentId = agentId,
            worker = worker,
            objectRef = objectRef,
            objectKind = AgentWorkerObjectKind.Task,
            model = "claude-opus-5-5",
            since = since,
            state = state,
            launchId = "worker-$worker-abc",
        )

    private fun known(
        ageMs: Long = 2_000L,
        workers: List<AgentWorkerRow> = listOf(workerRow()),
        digest: String = "d0000001",
        stale: Boolean = ageMs > AGENT_WORKERS_SNAPSHOT_STALE_MS,
        omitted: Int = 0,
    ): DataResult.Content<AgentWorkersReadSnapshot> =
        DataResult.Content(
            AgentWorkersReadSnapshot.Known(
                receivedAt = "2026-11-23T10:05:00.000Z",
                ageMs = ageMs,
                stale = stale,
                digest = digest,
                workers = workers,
                omitted = omitted,
            )
        )

    @Test
    fun parseSharedAgentWorkersReadParsesUnknownKnownAndObservabilityFields() {
        assertEquals(AgentWorkersReadSnapshot.Unknown, parseSharedAgentWorkersRead("""{"status":"unknown"}"""))

        val body =
            """
            {
              "status": "known",
              "receivedAt": "2026-11-25T10:05:00.000Z",
              "ageMs": 1500,
              "stale": false,
              "digest": "d0000001",
              "workers": [
                {
                  "agentId": "agent-1",
                  "worker": "w1",
                  "object": "#eng:#7",
                  "objectKind": "task",
                  "taskTitle": "Ship Workers panel",
                  "runtime": "claude",
                  "model": "claude-opus-5-5",
                  "rule": "task conversations always go out",
                  "since": "2026-11-25T10:00:00.000Z",
                  "state": "running",
                  "progress": {"text": "Tests green.", "at": "2026-11-25T10:04:00.000Z"},
                  "launchId": "worker-w1-abc",
                  "turnStartedAt": "2026-11-25T10:03:00.000Z",
                  "lastEventAt": "2026-11-25T10:04:30.000Z",
                  "doing": "tool",
                  "tool": "Bash",
                  "queued": 2,
                  "oldestWaitingAt": "2026-11-25T10:02:00.000Z",
                  "stalled": false,
                  "inToolForMs": 720000,
                  "waitingFrom": "alice"
                },
                {"agentId": "agent-1", "worker": "", "object": "#bad", "objectKind": "task", "since": "2026-11-25T10:00:00.000Z", "state": "running"}
              ]
            }
            """.trimIndent()
        val parsed = assertIs<AgentWorkersReadSnapshot.Known>(parseSharedAgentWorkersRead(body))
        assertEquals("2026-11-25T10:05:00.000Z", parsed.receivedAt)
        assertEquals(1_500L, parsed.ageMs)
        assertFalse(parsed.stale)
        assertEquals("d0000001", parsed.digest)
        assertEquals(1, parsed.workers.size)
        val row = parsed.workers.single()
        assertEquals(agent1, row.agentId)
        assertEquals("w1", row.worker)
        assertEquals("#eng:#7", row.objectRef)
        assertEquals(AgentWorkerObjectKind.Task, row.objectKind)
        assertEquals("Ship Workers panel", row.taskTitle)
        assertEquals("claude", row.runtime)
        assertEquals("claude-opus-5-5", row.model)
        assertEquals("task conversations always go out", row.rule)
        assertEquals(AgentWorkerState.Running, row.state)
        assertEquals("Tests green.", row.progress?.text)
        assertEquals("worker-w1-abc", row.launchId)
        assertEquals(AgentWorkerDoing.Tool, row.doing)
        assertEquals("Bash", row.tool)
        assertEquals(2, row.queued)
        assertEquals(720_000L, row.inToolForMs)
        assertEquals("alice", row.waitingFrom)

        assertNull(parseSharedAgentWorkersRead("""{"status":"known"}"""))
        assertNull(parseSharedAgentWorkersRead("""{"status":"bogus"}"""))
        assertNull(parseSharedAgentWorkersRead("not json"))
    }

    @Test
    fun parseSharedAgentWorkersReadSupportsEmptyMultiFullPostOnlyAndLegacyRows() {
        val body =
            """
            {
              "status": "known",
              "receivedAt": "2026-11-27T10:12:00.000Z",
              "ageMs": 1000,
              "stale": false,
              "digest": "d0000099",
              "workers": [
                {
                  "agentId": "agent-1",
                  "worker": "w1",
                  "object": "#eng:#7",
                  "objectKind": "task",
                  "conversations": [
                    {"mode": "full", "object": "#eng:#7", "objectKind": "task"},
                    {"mode": "full", "object": "#eng:5be3e1aa", "objectKind": "thread"},
                    {"mode": "post", "object": "#announcements"},
                    {"mode": "unknown", "object": "#ignored"}
                  ],
                  "since": "2026-11-27T10:00:00.000Z",
                  "state": "running",
                  "launchId": "worker-w1-abc"
                },
                {
                  "agentId": "agent-1",
                  "worker": "w2",
                  "object": "#ops:#3",
                  "objectKind": "task",
                  "since": "2026-11-27T10:00:00.000Z",
                  "state": "running"
                },
                {
                  "agentId": "agent-1",
                  "worker": "w3",
                  "conversations": [{"mode": "post", "object": "#announcements"}],
                  "since": "2026-11-27T10:00:00.000Z",
                  "state": "running",
                  "launchId": "worker-w3-abc"
                },
                {
                  "agentId": "agent-1",
                  "worker": "w4",
                  "conversations": [],
                  "since": "2026-11-27T10:00:00.000Z",
                  "state": "running",
                  "launchId": "worker-w4-abc"
                }
              ]
            }
            """.trimIndent()
        val parsed = assertIs<AgentWorkersReadSnapshot.Known>(parseSharedAgentWorkersRead(body))
        assertEquals(4, parsed.workers.size)

        val multi = parsed.workers[0]
        assertEquals("w1", multi.worker)
        assertEquals("#eng:#7", multi.objectRef)
        assertEquals(AgentWorkerObjectKind.Task, multi.objectKind)
        assertEquals(
            listOf(
                WorkerConversationHolding(WorkerConversationHoldingMode.Full, "#eng:#7", AgentWorkerObjectKind.Task),
                WorkerConversationHolding(WorkerConversationHoldingMode.Full, "#eng:5be3e1aa", AgentWorkerObjectKind.Thread),
                WorkerConversationHolding(WorkerConversationHoldingMode.Post, "#announcements", null),
            ),
            multi.conversations,
        )
        assertEquals(listOf("#eng:#7", "#eng:5be3e1aa"), multi.fullObjectRefs())
        assertEquals(listOf("#announcements"), multi.postObjectRefs())

        val legacy = parsed.workers[1]
        assertEquals("w2", legacy.worker)
        assertNull(legacy.conversations)
        assertEquals(listOf("#ops:#3"), legacy.fullObjectRefs())
        assertEquals(emptyList(), legacy.postObjectRefs())

        val postOnly = parsed.workers[2]
        assertEquals("w3", postOnly.worker)
        assertNull(postOnly.objectRef)
        assertNull(postOnly.objectKind)
        assertEquals(emptyList(), postOnly.fullObjectRefs())
        assertEquals(listOf("#announcements"), postOnly.postObjectRefs())

        val empty = parsed.workers[3]
        assertEquals("w4", empty.worker)
        assertNull(empty.objectRef)
        assertNull(empty.objectKind)
        assertEquals(emptyList(), empty.conversations)
        assertEquals(emptyList(), empty.fullObjectRefs())
        assertEquals(emptyList(), empty.postObjectRefs())
    }

    @Test
    fun parseSharedAgentWorkerStopOutcomeAndApiRequestsMatchSlockRoutes() = runTest {
        assertEquals(AgentWorkerStopOutcome.Stopped, parseSharedAgentWorkerStopOutcome("""{"outcome":"stopped"}"""))
        assertEquals(AgentWorkerStopOutcome.NotFound, parseSharedAgentWorkerStopOutcome("""{"outcome":"not_found"}"""))
        assertEquals(AgentWorkerStopOutcome.NotFound, parseSharedAgentWorkerStopOutcome("""{}"""))
        assertNull(parseSharedAgentWorkerStopOutcome("bad"))

        val network = ScriptedAgentControlsNetworkClient()
        network.respond("GET", "agents/agent-1/workers", 200, """{"status":"unknown"}""")
        network.respond("POST", "agents/agent-1/workers/w1/stop", 200, """{"outcome":"stopped"}""")

        val api = RaftAgentControlsApi(network)
        assertEquals(DataResult.Content(AgentWorkersReadSnapshot.Unknown), api.listWorkers(agent1))
        assertEquals(DataResult.Content(AgentWorkerStopOutcome.Stopped), api.stopWorker(agent1, "w1"))
        assertEquals(listOf("GET agents/agent-1/workers", "POST agents/agent-1/workers/w1/stop"), network.requests.map { "${it.method} ${it.path}" })
    }

    @Test
    fun stopRefusalsMapToTypedFeedbackAndKeepServerError() = runTest {
        val cases =
            listOf(
                Triple(409, """{"error":"This agent's Computer is offline.","code":"computer_offline"}""", AgentWorkerStopFeedback.ComputerOffline::class),
                Triple(409, """{"error":"Stale snapshot","code":"workers_snapshot_stale"}""", AgentWorkerStopFeedback.SnapshotStale::class),
                Triple(409, """{"error":"Upgrade needed","code":"computer_upgrade_required"}""", AgentWorkerStopFeedback.UpgradeRequired::class),
                Triple(504, """{"error":"Timed out","code":"computer_timeout"}""", AgentWorkerStopFeedback.Failed::class),
                Triple(403, """{"error":"Forbidden"}""", AgentWorkerStopFeedback.Failed::class),
            )
        cases.forEach { (status, body, expected) ->
            val network = ScriptedAgentControlsNetworkClient()
            network.respond("POST", "agents/agent-1/workers/w1/stop", status, body)
            val feedback = RaftAgentControlsApi(network).stopWorker(agent1, "w1").toAgentWorkerStopFeedback("w1", "#eng:#7")
            assertEquals(expected, feedback::class, body)
        }
    }

    @Test
    fun canStopAgentWorkersMatchesServerAuthorityMatrix() {
        assertTrue(canStopAgentWorkers(serverRole = "owner", isCreator = false, isExternalAgent = false, deleted = false))
        assertTrue(canStopAgentWorkers(serverRole = "admin", isCreator = false, isExternalAgent = false, deleted = false))
        assertTrue(canStopAgentWorkers(serverRole = "member", isCreator = false, isExternalAgent = false, deleted = false))
        assertFalse(canStopAgentWorkers(serverRole = "guest", isCreator = false, isExternalAgent = false, deleted = false))
        assertTrue(canStopAgentWorkers(serverRole = "guest", isCreator = true, isExternalAgent = false, deleted = false))
        assertFalse(canStopAgentWorkers(serverRole = "owner", isCreator = true, isExternalAgent = true, deleted = false))
        assertFalse(canStopAgentWorkers(serverRole = "owner", isCreator = true, isExternalAgent = false, deleted = true))
        // Personal assistant: owner only.
        assertTrue(
            canStopAgentWorkers(
                serverRole = "member",
                isCreator = false,
                isExternalAgent = false,
                deleted = false,
                assistantOwnerUserId = "u-1",
                currentUserId = "u-1",
            )
        )
        assertFalse(
            canStopAgentWorkers(
                serverRole = "owner",
                isCreator = false,
                isExternalAgent = false,
                deleted = false,
                assistantOwnerUserId = "u-1",
                currentUserId = "u-2",
            )
        )
    }

    @Test
    fun flagOffReadsNothingAndIgnoresRealtimeNudges() = runTest {
        var reads = 0
        val signals = RaftAgentWorkersChangedSignals()
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> reads += 1; known() },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                workersChangedSignals = signals.events,
                freshness = MutableSharedFlow(),
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = false))
        signals.publish(serverId, AgentWorkersChanged(agent1, "d0000002", "2026-11-23T10:05:30.000Z"))
        runCurrent()
        assertEquals(0, reads)
        assertFalse(store.state.value.enabled)
    }

    @Test
    fun liveNudgeDedupsByDigestRefreshesOnChangeAndCatchesUpOnReconnect() = runTest {
        var reads = 0
        var nextAnswer: DataResult<AgentWorkersReadSnapshot> = known(ageMs = 2_000L, workers = listOf(workerRow()), digest = "d0000001")
        val signals = RaftAgentWorkersChangedSignals()
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 8)
        var now = 1_000_000L
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> reads += 1; nextAnswer },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                workersChangedSignals = signals.events,
                freshness = freshness,
                wallNowMillis = { now },
                monotonicNowMillis = { now },
                liveConnectionToken = { 1L },
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()
        assertEquals(1, reads)
        assertEquals(AgentWorkersLoadStatus.Known, store.state.value.status)
        assertEquals(1, store.state.value.workers.size)
        assertFalse(store.state.value.stale)

        // Matching digest or other agent or other server -> skipped.
        signals.publish(serverId, AgentWorkersChanged(agent1, "d0000001", "2026-11-23T10:05:15.000Z"))
        signals.publish(serverId, AgentWorkersChanged(agent2, "d0000009", "2026-11-23T10:05:15.000Z"))
        signals.publish("other-server", AgentWorkersChanged(agent1, "d0000009", "2026-11-23T10:05:15.000Z"))
        runCurrent()
        assertEquals(1, reads)

        // New digest -> re-reads and stores the new digest.
        nextAnswer = known(ageMs = 0L, workers = emptyList(), digest = "d0000002")
        signals.publish(serverId, AgentWorkersChanged(agent1, "d0000002", "2026-11-23T10:05:30.000Z"))
        runCurrent()
        assertEquals(2, reads)
        assertEquals(0, store.state.value.workers.size)

        // Repeat of new digest -> skipped.
        signals.publish(serverId, AgentWorkersChanged(agent1, "d0000002", "2026-11-23T10:05:31.000Z"))
        runCurrent()
        assertEquals(2, reads)

        // Socket reconnect -> always re-reads (nudges are not replayed).
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = serverId, transportEpoch = 2L))
        runCurrent()
        assertEquals(3, reads)
    }

    @Test
    fun switchingAgentClearsPreviousRowsAndDigest() = runTest {
        val gate = CompletableDeferred<DataResult<AgentWorkersReadSnapshot>>()
        val requestedAgents = mutableListOf<MemberId>()
        val signals = RaftAgentWorkersChangedSignals()
        val store =
            AgentWorkersStore(
                listWorkers = { id, _ ->
                    requestedAgents += id
                    if (id == agent1) known(digest = "d0000001") else gate.await()
                },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                workersChangedSignals = signals.events,
                freshness = MutableSharedFlow(),
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()
        assertEquals(1, store.state.value.workers.size)

        store.dispatch(AgentWorkersIntent.Bind(serverId, agent2, enabled = true))
        runCurrent()
        assertEquals(AgentWorkersLoadStatus.Loading, store.state.value.status)
        assertEquals(emptyList(), store.state.value.workers)

        gate.complete(known(workers = emptyList(), digest = "d0000003"))
        runCurrent()
        assertEquals(AgentWorkersLoadStatus.Known, store.state.value.status)

        // agent1's old digest must not suppress a nudge for agent2.
        signals.publish(serverId, AgentWorkersChanged(agent2, "d0000001", "2026-11-23T10:06:00.000Z"))
        runCurrent()
        assertEquals(listOf(agent1, agent2, agent2), requestedAgents)
    }

    @Test
    fun staleFollowsServerVerdictAndAgesLocallyPastSixtySeconds() = runTest {
        var now = 100_000L
        var answer: DataResult<AgentWorkersReadSnapshot> = known(ageMs = 31_000L, stale = true)
        val foreground = MutableStateFlow(true)
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> answer },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                freshness = MutableSharedFlow(),
                foreground = foreground,
                wallNowMillis = { now },
                monotonicNowMillis = { now },
                rereadIntervalMillis = 600_000L,
                freshnessTickIntervalMillis = 5_000L,
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        store.dispatch(AgentWorkersIntent.SetPanelOpen(true))
        runCurrent()
        assertTrue(store.state.value.stale)

        // Newer snapshot clears staleness.
        answer = known(ageMs = 1_000L, stale = false)
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertFalse(store.state.value.stale)

        // 40 s later (under 30s + 30s): still live.
        now += 40_000L
        advanceTimeBy(5_000L)
        runCurrent()
        assertFalse(store.state.value.stale)

        // Past 60 s without a newer read: stale locally too.
        now += 25_000L
        advanceTimeBy(5_000L)
        runCurrent()
        assertTrue(store.state.value.stale)
    }

    @Test
    fun stopIsSingleFlightOptimisticallyHidesRowAndRereadsAfterThreeSeconds() = runTest {
        val stopGate = CompletableDeferred<DataResult<AgentWorkerStopOutcome>>()
        var reads = 0
        val stopCalls = mutableListOf<Pair<MemberId, String>>()
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> reads += 1; known(workers = listOf(workerRow(worker = "w1"))) },
                stopWorker = { id, worker -> stopCalls += id to worker; stopGate.await() },
                scope = backgroundScope,
                freshness = MutableSharedFlow(),
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()
        assertEquals(1, reads)
        assertEquals(1, store.state.value.workers.size)

        // Invalid worker name is ignored.
        store.dispatch(AgentWorkersIntent.Stop(agent1, "not-a-worker", "#eng:#7"))
        runCurrent()
        assertEquals(emptyList(), stopCalls)

        // Single-flight: second Stop while in flight is ignored.
        store.dispatch(AgentWorkersIntent.Stop(agent1, "w1", "#eng:#7"))
        store.dispatch(AgentWorkersIntent.Stop(agent1, "w2", "#eng:#8"))
        runCurrent()
        assertEquals("w1", store.state.value.stoppingWorker)
        assertEquals(listOf(agent1 to "w1"), stopCalls)

        stopGate.complete(DataResult.Content(AgentWorkerStopOutcome.Stopped))
        runCurrent()
        assertNull(store.state.value.stoppingWorker)
        assertEquals(emptyList(), store.state.value.workers)
        assertEquals(AgentWorkerStopFeedback.Stopped("w1", "#eng:#7"), store.state.value.feedback)
        assertEquals(agent1, store.state.value.feedbackAgentId)

        // After-stop re-read runs 3 s later.
        advanceTimeBy(AGENT_WORKERS_AFTER_STOP_READ_MS)
        runCurrent()
        assertEquals(2, reads)

        store.dispatch(AgentWorkersIntent.ConsumeFeedback)
        assertNull(store.state.value.feedback)
    }

    @Test
    fun failedStopKeepsRowVisibleAndReportsRefusalFeedback() = runTest {
        val staleError = ScreenError(code = AgentControlErrorCodes.WorkersSnapshotStale, serverCode = AgentControlErrorCodes.WorkersSnapshotStale, traceId = "trace-1")
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> known(workers = listOf(workerRow(worker = "w1"))) },
                stopWorker = { _, _ -> DataResult.Error(staleError) },
                scope = backgroundScope,
                freshness = MutableSharedFlow(),
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()

        store.dispatch(AgentWorkersIntent.Stop(agent1, "w1", "#eng:#7"))
        runCurrent()
        assertEquals(1, store.state.value.workers.size)
        assertEquals(AgentWorkerStopFeedback.SnapshotStale(staleError), store.state.value.feedback)
    }

    @Test
    fun stopPropagatesZeroAndMultipleHoldingObjectRefs() = runTest {
        val zeroRow =
            AgentWorkerRow(
                agentId = agent1,
                worker = "w3",
                objectRef = null,
                objectKind = null,
                since = "2026-11-27T10:00:00.000Z",
                state = AgentWorkerState.Running,
                conversations = emptyList(),
            )
        val multiRow =
            AgentWorkerRow(
                agentId = agent1,
                worker = "w1",
                objectRef = "#eng:#7",
                objectKind = AgentWorkerObjectKind.Task,
                since = "2026-11-27T10:00:00.000Z",
                state = AgentWorkerState.Running,
                conversations =
                    listOf(
                        WorkerConversationHolding(WorkerConversationHoldingMode.Full, "#eng:#7", AgentWorkerObjectKind.Task),
                        WorkerConversationHolding(WorkerConversationHoldingMode.Full, "#eng:5be3e1aa", AgentWorkerObjectKind.Thread),
                    ),
            )
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> known(workers = listOf(zeroRow, multiRow)) },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                freshness = MutableSharedFlow(),
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()

        store.dispatch(AgentWorkersIntent.Stop(agent1, "w3", zeroRow.fullObjectRefs()))
        runCurrent()
        val zeroFeedback = assertIs<AgentWorkerStopFeedback.Stopped>(store.state.value.feedback)
        assertEquals("w3", zeroFeedback.worker)
        assertEquals(emptyList(), zeroFeedback.objectRefs)
        assertNull(zeroFeedback.objectRef)

        store.dispatch(AgentWorkersIntent.Stop(agent1, "w1", multiRow.fullObjectRefs()))
        runCurrent()
        val multiFeedback = assertIs<AgentWorkerStopFeedback.Stopped>(store.state.value.feedback)
        assertEquals("w1", multiFeedback.worker)
        assertEquals(listOf("#eng:#7", "#eng:5be3e1aa"), multiFeedback.objectRefs)
        assertEquals("#eng:#7", multiFeedback.objectRef)
    }

    @Test
    fun realtimeDomainOwnerRoutesAgentWorkersChangedToInstalledSink() = runTest {
        val authority =
            RealtimeAuthorityRegistry(
                authRevisionStore = KeyValueRealtimeAuthRevisionStore(InMemoryRaftKeyValueStore()),
                processInstanceId = "workers-test-process",
            )
        authority.initialize()
        authority.advanceAuth(
            RealtimeAuthRevision(
                generation = 1L,
                session = RealtimeAuthoritySession("account-1", listOf(serverId), environmentId = "env-test"),
            )
        )
        val lease = authority.register("process-realtime-host")
        val grant = requireNotNull(authority.currentGrant(lease.id, serverId))
        val signals = RaftAgentWorkersChangedSignals()
        val received = mutableListOf<RaftAgentWorkersChangedSignal>()
        val owner =
            SharedRealtimeDomainEventOwner(runIfCurrentGrant = authority::runIfCurrentGrant).also {
                it.installAgentWorkersChangedSink { srv, event ->
                    signals.publish(srv, event)
                    received += RaftAgentWorkersChangedSignal(srv, event.agentId, event.digest, event.receivedAt)
                }
            }
        val event = AgentWorkersChanged(agent1, "d0000042", "2026-11-25T10:15:00.000Z")
        assertTrue(owner.acceptProcessMutation(grant, event, source = "process_normal_realtime"))
        assertEquals(listOf(RaftAgentWorkersChangedSignal(serverId, agent1, "d0000042", "2026-11-25T10:15:00.000Z")), received)
    }

    @Test
    fun freshnessAndVisibilityCatchUpAlsoRefreshRecentWorkersWhenPanelOpen() = runTest {
        var reads = 0
        var recentReads = 0
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 8)
        var now = 1_000_000L
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> reads += 1; known() },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                listRecentWorkers = { _, _, _ -> recentReads += 1; DataResult.Content(emptyList()) },
                freshness = freshness,
                wallNowMillis = { now },
                monotonicNowMillis = { now },
                liveConnectionToken = { 1L },
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()
        store.dispatch(AgentWorkersIntent.SetPanelOpen(true))
        runCurrent()
        assertEquals(2, reads)
        assertEquals(1, recentReads)

        // Reconnect catch-up refreshes both live workers and recent workers when panel is open.
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Reconnect, serverId = serverId, transportEpoch = 2L))
        runCurrent()
        assertEquals(3, reads)
        assertEquals(2, recentReads, "Reconnect catch-up must also refresh recent workers when panel is open")

        // Visibility return draining a held Foreground event also refreshes recent workers.
        store.dispatch(AgentWorkersIntent.SetPageVisible(false))
        now += RAFT_FRESHNESS_CONNECTED_FOREGROUND_SKIP_MILLIS + 1L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(3, reads)
        assertEquals(2, recentReads)

        store.dispatch(AgentWorkersIntent.SetPageVisible(true))
        runCurrent()
        assertEquals(4, reads)
        assertEquals(3, recentReads, "Visibility catch-up must also refresh recent workers when panel is open")
    }

    @Test
    fun parseSharedAgentWorkersReadParsesAndClampsOmitted() {
        val olderServerBody =
            """{"status":"known","receivedAt":"2026-12-06T18:17:38.000Z","ageMs":1200,"stale":false,"digest":"d1","workers":[]}"""
        val older = assertIs<AgentWorkersReadSnapshot.Known>(parseSharedAgentWorkersRead(olderServerBody))
        assertEquals(0, older.omitted)

        val omittedBody =
            """{"status":"known","receivedAt":"2026-12-06T18:17:38.000Z","ageMs":1200,"stale":false,"digest":"d2","omitted":7,"workers":[]}"""
        val omitted = assertIs<AgentWorkersReadSnapshot.Known>(parseSharedAgentWorkersRead(omittedBody))
        assertEquals(7, omitted.omitted)

        val negativeBody =
            """{"status":"known","receivedAt":"2026-12-06T18:17:38.000Z","ageMs":1200,"stale":false,"digest":"d3","omitted":-3,"workers":[]}"""
        val clamped = assertIs<AgentWorkersReadSnapshot.Known>(parseSharedAgentWorkersRead(negativeBody))
        assertEquals(0, clamped.omitted)
    }

    @Test
    fun omittedWorkersPopulateStatePollWhenRowsEmptyAndResetOnUnknown() = runTest {
        var reads = 0
        var nextAnswer: DataResult<AgentWorkersReadSnapshot> =
            known(workers = emptyList(), omitted = 7, digest = "d-omitted-7")
        val fg = MutableStateFlow(true)
        var now = 1_000_000L
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> reads += 1; nextAnswer },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                freshness = MutableSharedFlow(),
                foreground = fg,
                wallNowMillis = { now },
                monotonicNowMillis = { now },
            )
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()
        assertEquals(1, reads)
        assertEquals(AgentWorkersLoadStatus.Known, store.state.value.status)
        assertEquals(emptyList(), store.state.value.workers)
        assertEquals(7, store.state.value.omitted)

        // Open panel with omitted > 0 and workers empty: 30 s periodic poll still runs (web parity).
        store.dispatch(AgentWorkersIntent.SetPanelOpen(true))
        runCurrent()
        assertEquals(2, reads)

        now += AGENT_WORKERS_PANEL_REREAD_MS
        advanceTimeBy(AGENT_WORKERS_PANEL_REREAD_MS)
        runCurrent()
        assertEquals(3, reads)

        // Transitioning to Unknown resets omitted to 0 and stops periodic re-read polling.
        nextAnswer = DataResult.Content(AgentWorkersReadSnapshot.Unknown)
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertEquals(4, reads)
        assertEquals(AgentWorkersLoadStatus.Unknown, store.state.value.status)
        assertEquals(0, store.state.value.omitted)

        now += AGENT_WORKERS_PANEL_REREAD_MS
        advanceTimeBy(AGENT_WORKERS_PANEL_REREAD_MS)
        runCurrent()
        assertEquals(4, reads)

        // Known with 0 workers and 0 omitted keeps omitted = 0 and does not poll.
        nextAnswer = known(workers = emptyList(), omitted = 0, digest = "d-empty")
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertEquals(5, reads)
        assertEquals(0, store.state.value.omitted)

        now += AGENT_WORKERS_PANEL_REREAD_MS
        advanceTimeBy(AGENT_WORKERS_PANEL_REREAD_MS)
        runCurrent()
        assertEquals(5, reads)

        // Error response resets omitted to 0.
        nextAnswer = known(workers = emptyList(), omitted = 4, digest = "d-omitted-4")
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertEquals(4, store.state.value.omitted)

        nextAnswer = DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError))
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertEquals(AgentWorkersLoadStatus.Unknown, store.state.value.status)
        assertEquals(0, store.state.value.omitted)

        // Switching agent clears previous omitted count immediately.
        nextAnswer = known(workers = emptyList(), omitted = 6, digest = "d-omitted-6")
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertEquals(6, store.state.value.omitted)

        nextAnswer = known(workers = emptyList(), omitted = 0, digest = "d-agent2")
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent2, enabled = true))
        runCurrent()
        assertEquals(agent2, store.state.value.agentId)
        assertEquals(0, store.state.value.omitted)
    }

    @Test
    fun stoppedWorkerDoesNotReappearOnPreStopInFlightReadOrCachedPreStopSnapshotAndAllowsNewLaunch() = runTest {
        var now = 1_000_000L
        var readCount = 0
        val inFlightPreStopRead = CompletableDeferred<DataResult<AgentWorkersReadSnapshot>>()
        var nextAnswer: DataResult<AgentWorkersReadSnapshot> =
            known(
                ageMs = 1_000L,
                workers =
                    listOf(
                        workerRow(worker = "w1", objectRef = "#eng:#7"),
                        workerRow(worker = "w2", objectRef = "#eng:#8"),
                    ),
                digest = "d1",
            )
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ ->
                    readCount += 1
                    if (readCount == 2) inFlightPreStopRead.await() else nextAnswer
                },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                freshness = MutableSharedFlow(),
                wallNowMillis = { now },
                monotonicNowMillis = { now },
            )

        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true))
        runCurrent()
        assertEquals(listOf("w1", "w2"), store.state.value.workers.map { it.worker })

        // Start a manual refresh BEFORE issuing Stop so read #2 is already in flight.
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertTrue(store.state.value.refreshing)

        // Stop w1 at t = 1_005_000.
        now = 1_005_000L
        store.dispatch(AgentWorkersIntent.Stop(agent1, "w1", "#eng:#7"))
        runCurrent()
        assertEquals(listOf("w2"), store.state.value.workers.map { it.worker })

        // Pre-stop read #2 lands late at t = 1_006_000 still carrying w1: must NOT resurrect w1 or
        // wipe stoppedLocally, and must clear `refreshing`.
        now = 1_006_000L
        inFlightPreStopRead.complete(
            known(
                ageMs = 500L,
                workers =
                    listOf(
                        workerRow(worker = "w1", objectRef = "#eng:#7"),
                        workerRow(worker = "w2", objectRef = "#eng:#8"),
                    ),
                digest = "d1-late",
            )
        )
        runCurrent()
        assertFalse(store.state.value.refreshing)
        assertEquals(listOf("w2"), store.state.value.workers.map { it.worker })

        // Post-stop 3 s re-read (t = 1_008_000) returns a cached daemon snapshot taken BEFORE Stop
        // (ageMs = 5_000 -> receivedAt = 1_003_000 < stoppedAt = 1_005_000): w1 stays suppressed.
        now = 1_008_000L
        nextAnswer =
            known(
                ageMs = 5_000L,
                stale = false,
                workers =
                    listOf(
                        workerRow(worker = "w1", objectRef = "#eng:#7"),
                        workerRow(worker = "w2", objectRef = "#eng:#8"),
                    ),
                digest = "d1-cached",
            )
        advanceTimeBy(AGENT_WORKERS_AFTER_STOP_READ_MS)
        runCurrent()
        assertEquals(listOf("w2"), store.state.value.workers.map { it.worker })

        // Next post-stop read returns a server-stale snapshot still listing w1: w1 stays suppressed.
        now = 1_012_000L
        nextAnswer =
            known(
                ageMs = 35_000L,
                stale = true,
                workers =
                    listOf(
                        workerRow(worker = "w1", objectRef = "#eng:#7"),
                        workerRow(worker = "w2", objectRef = "#eng:#8"),
                    ),
                digest = "d1-stale",
            )
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertEquals(listOf("w2"), store.state.value.workers.map { it.worker })

        // Daemon pushes a fresh snapshot omitting w1: w1 is pruned from stoppedLocally.
        now = 1_015_000L
        nextAnswer =
            known(
                ageMs = 500L,
                stale = false,
                workers = listOf(workerRow(worker = "w2", objectRef = "#eng:#8")),
                digest = "d2",
            )
        store.dispatch(AgentWorkersIntent.Refresh)
        runCurrent()
        assertEquals(listOf("w2"), store.state.value.workers.map { it.worker })

        // Stop w2, then before an omitting snapshot arrives, a brand-new launch reuses worker id "w2"
        // (distinct launchId + newer since), even inside a stale snapshot: new run is NOT suppressed.
        now = 1_020_000L
        store.dispatch(AgentWorkersIntent.Stop(agent1, "w2", "#eng:#8"))
        runCurrent()
        assertEquals(emptyList(), store.state.value.workers)

        now = 1_023_000L
        val relaunchedW2 =
            AgentWorkerRow(
                agentId = agent1,
                worker = "w2",
                objectRef = "#eng:#99",
                objectKind = AgentWorkerObjectKind.Task,
                model = "claude-opus-5-5",
                since = "2026-11-23T10:10:00.000Z",
                state = AgentWorkerState.Running,
                launchId = "worker-w2-relaunch",
            )
        nextAnswer = known(ageMs = 200L, stale = true, workers = listOf(relaunchedW2), digest = "d3")
        advanceTimeBy(AGENT_WORKERS_AFTER_STOP_READ_MS)
        runCurrent()
        assertEquals(listOf("w2"), store.state.value.workers.map { it.worker })
        assertEquals("#eng:#99", store.state.value.workers.single().objectRef)
    }

    @Test
    fun workerLabelValidationSortingByStartAndLabelWireParsingMatchSlock19515() {
        assertEquals("fix-ci", workerLabelOrNull("fix-ci"))
        assertEquals("review_1", workerLabelOrNull("review_1"))
        assertNull(workerLabelOrNull("  review_1  "))
        assertNull(workerLabelOrNull(null))
        assertNull(workerLabelOrNull("   "))
        assertNull(workerLabelOrNull("all"))
        assertNull(workerLabelOrNull("parent"))
        assertNull(workerLabelOrNull("PARENT"))
        assertNull(workerLabelOrNull("w1"))
        assertNull(workerLabelOrNull("w12"))
        assertNull(workerLabelOrNull("-lead"))
        assertNull(workerLabelOrNull("a".repeat(25)))

        val rows =
            listOf(
                workerRow(worker = "w10", since = "2026-12-18T10:00:00.000Z"),
                workerRow(worker = "w3", since = "2026-12-18T10:05:00.000Z"),
                workerRow(worker = "w2", since = "2026-12-18T10:00:00.000Z"),
                workerRow(worker = "w1", since = "2026-12-18T09:55:00.000Z"),
            )
        // Oldest start first; ties broken numerically so w2 precedes w10.
        assertEquals(listOf("w1", "w2", "w10", "w3"), rows.sortedByStart().map { it.worker })

        val parsed =
            assertIs<AgentWorkersReadSnapshot.Known>(
                parseSharedAgentWorkersRead(
                    """
                    {
                      "status": "known",
                      "receivedAt": "2026-12-18T10:10:00.000Z",
                      "ageMs": 500,
                      "stale": false,
                      "digest": "d-label",
                      "workers": [
                        {
                          "agentId": "agent-1",
                          "worker": "w4",
                          "label": "audit-pr",
                          "conversations": [],
                          "since": "2026-12-18T10:00:00.000Z",
                          "state": "starting",
                          "launchId": "launch-w4"
                        }
                      ]
                    }
                    """.trimIndent(),
                )
            )
        val row = parsed.workers.single()
        assertEquals("audit-pr", row.label)
        assertEquals(AgentWorkerState.Starting, row.state)
        assertEquals(AgentWorkerOpenTimeline(launchId = "launch-w4", worker = "w4", objectRef = null), row.toOpenTimelineOrNull())
        assertNull(row.copy(launchId = null).toOpenTimelineOrNull())
    }

    @Test
    fun offlineProfileMakesZeroReadsAndOnlineProfilePollsLiveWorkersWithoutRecentReads() = runTest {
        var reads = 0
        var recentReads = 0
        val fg = MutableStateFlow(true)
        var now = 1_000_000L
        val store =
            AgentWorkersStore(
                listWorkers = { _, _ -> reads += 1; known() },
                stopWorker = { _, _ -> DataResult.Content(AgentWorkerStopOutcome.Stopped) },
                scope = backgroundScope,
                listRecentWorkers = { _, _, _ -> recentReads += 1; DataResult.Content(emptyList()) },
                freshness = MutableSharedFlow(),
                foreground = fg,
                wallNowMillis = { now },
                monotonicNowMillis = { now },
            )

        // Computer offline on Profile: 0 reads even if profile active is toggled.
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true, computerOffline = true))
        store.dispatch(AgentWorkersIntent.SetProfileActive(true))
        runCurrent()
        assertEquals(0, reads)
        assertEquals(0, recentReads)

        // Computer comes online: profile immediately reads live workers and polls every 30 s,
        // without ever fetching /workers/recent (only Activity › Workers reads recent history).
        store.dispatch(AgentWorkersIntent.Bind(serverId, agent1, enabled = true, computerOffline = false))
        runCurrent()
        assertEquals(1, reads)
        assertEquals(0, recentReads)

        now += AGENT_WORKERS_PANEL_REREAD_MS
        advanceTimeBy(AGENT_WORKERS_PANEL_REREAD_MS)
        runCurrent()
        assertEquals(2, reads)
        assertEquals(0, recentReads)

        // Leaving profile stops periodic polling when Activity › Workers panel is closed.
        store.dispatch(AgentWorkersIntent.SetProfileActive(false))
        now += AGENT_WORKERS_PANEL_REREAD_MS
        advanceTimeBy(AGENT_WORKERS_PANEL_REREAD_MS)
        runCurrent()
        assertEquals(2, reads)
    }
}
