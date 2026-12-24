package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.AgentBackgroundTaskBucket
import build.raft.app.model.AgentLiveWaitBackground
import build.raft.app.model.AgentLiveWaitPhase
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * What a running agent waits on (`liveWait`, botiverse/slock #19834
 * 32964a7e362fed2ee3e7e4620b10a4eb935138bf). Payloads are the server's own: the `agent:activity` push of
 * packages/server/src/services/agentOrchestrator.deterministic.test.ts and the snapshots of
 * liveWaitActivitySnapshot.test.ts there.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentLiveWaitTest {
    private val serverId = ServerId("server-1")
    private val owner = ProcessServerMembersOwner(environmentId = "local", accountId = "local", serverId = serverId.value)
    private val diagnostics = mutableListOf<String>()

    /** `serverT0`; the tool started 90 s before it, was quiet for 60 s, and a sub-agent ran for 120 s. */
    private val t0 = 1_700_000_000_000L
    private val background = """"background":{"subagents":{"count":1,"oldestStartedAtMs":${t0 - 120_000}}}"""
    private val pushed =
        """{"subagentsReported":true,"serverNowMs":$t0,""" +
            """"phase":{"kind":"tool","toolName":"bash","toolDetailKind":"running_command","callId":"toolu_01ABC",""" +
            """"startedAtMs":${t0 - 90_000},"openCount":1,"quietSinceMs":${t0 - 60_000}},$background}"""

    private fun frame(
        liveWait: String?,
        serverSeq: Long = 1,
        activity: String = "working",
        detailKind: String = "running_command",
        nowMillis: () -> Long = { 0L },
    ): MemberPresenceUpdated =
        assertIs<MemberPresenceUpdated>(
            RealtimeEventMapper(diagnosticsLogger = { diagnostics += it }, monotonicNowMillis = nowMillis).map(
                RealtimeSocketEvents.AgentActivity,
                """{"agentId":"agent-1","activity":"$activity","detail":"Running command…","detailKind":"$detailKind",""" +
                    """"timestamp":$t0,"serverSeq":$serverSeq${liveWait?.let { ""","liveWait":$it""" }.orEmpty()}}""",
            )
        )

    private fun reported(token: String): List<String> = diagnostics.filter { it.startsWith(token) }

    @Test
    fun aFrameCarriesTheWaitAndAnOlderServersFrameHasNone() {
        val wait = assertNotNull(frame(pushed).liveWait)
        assertEquals(
            AgentLiveWaitPhase.Tool(
                toolName = "bash",
                toolDetailKind = "running_command",
                callId = "toolu_01ABC",
                sinceMs = t0 - 90_000,
                openCount = 1,
                quietSinceMs = t0 - 60_000,
            ),
            wait.phase,
        )
        assertEquals(AgentLiveWaitBackground(subagents = AgentBackgroundTaskBucket(1, t0 - 120_000)), wait.background)
        assertTrue(wait.subagentsReported)

        assertNull(frame(liveWait = null).liveWait)
        assertEquals(emptyList(), reported("projection_value"))
    }

    @Test
    fun anUnknownPhaseKindIsNoPhaseAndKeepsTheBackgroundWork() {
        val wait =
            assertNotNull(
                frame(
                    """{"subagentsReported":true,"serverNowMs":$t0,"phase":{"kind":"future_kind","sinceMs":${t0 - 30_000}},$background}"""
                ).liveWait
            )
        assertNull(wait.phase)
        assertEquals(1, wait.background?.subagents?.count)
        assertTrue(wait.subagentsReported)
        val line = reported("projection_value_unknown").single()
        assertTrue("future_kind" in line && "action=fallback_no_phase" in line, line)
    }

    @Test
    fun aMalformedWaitIsDroppedAndReportedWithoutItsFrame() {
        val malformed =
            listOf(
                "\"bad\"",
                """{"subagentsReported":"not-a-boolean","serverNowMs":$t0}""",
                """{"subagentsReported":true,"serverNowMs":$t0,"phase":{"kind":42}}""",
                """{"subagentsReported":true,"serverNowMs":$t0,"background":{"subagents":{"count":0,"oldestStartedAtMs":$t0}}}""",
                // Quiet since before the call began.
                pushed.replace("\"quietSinceMs\":${t0 - 60_000}", "\"quietSinceMs\":${t0 - 100_000}"),
                // Without the server's own time no age can be told.
                pushed.replace("\"serverNowMs\":$t0,", ""),
            )
        malformed.forEach { liveWait ->
            diagnostics.clear()
            val frame = frame(liveWait)
            assertNull(frame.liveWait, liveWait)
            assertEquals(AgentStatus.Working, frame.agentStatus, liveWait)
            assertEquals(1, reported("projection_value_rejected").size, liveWait)
        }
    }

    @Test
    fun noCommandTextComesThroughTheCallIdAndNoQuietTimeWhereOutputIsNotReported() {
        val withCommand = frame(pushed.replace("toolu_01ABC", "bash -lc 'ls /etc'")).liveWait
        assertNull(assertIs<AgentLiveWaitPhase.Tool>(withCommand?.phase).callId)

        val unreported = frame(pushed.replace("\"openCount\":1", "\"openCount\":1,\"outputUnreported\":true")).liveWait
        val tool = assertIs<AgentLiveWaitPhase.Tool>(unreported?.phase)
        assertTrue(tool.outputUnreported)
        assertNull(tool.quietSinceMs)
        assertEquals(0L, unreported?.viewAt(0L)?.quietMinutes)
    }

    @Test
    fun theTurnsEndIsReadOnlyAsTrueWithBackgroundWorkAndNoPhase() {
        fun wait(rest: String) =
            assertNotNull(
                frame("{\"subagentsReported\":true,\"serverNowMs\":$t0,$rest}", detailKind = "subagent_activity").liveWait,
                rest,
            )
        val ended = wait("\"turnEnded\":true,$background")
        assertTrue(ended.turnEnded)
        assertEquals(true, ended.viewAt(0L)?.turnEnded)
        val notEnded =
            listOf(
                // An older Computer.
                background,
                "\"turnEnded\":false,$background",
                "\"turnEnded\":null,$background",
                "\"turnEnded\":true",
                "\"turnEnded\":true,\"phase\":{\"kind\":\"waiting_model\",\"sinceMs\":$t0},$background",
                "\"turnEnded\":true,\"phase\":{\"kind\":\"future_kind\",\"sinceMs\":$t0},$background",
            )
        notEnded.forEach { assertEquals(false, wait(it).turnEnded, it) }
        // A bad flag drops only itself.
        listOf("\"yes\"", "\"true\"", "1").forEach {
            val wait = wait("\"turnEnded\":$it,$background")
            assertEquals(false, wait.turnEnded, it)
            assertEquals(1, wait.background?.subagents?.count, it)
        }
        assertEquals(emptyList(), reported("projection_value_rejected"))
    }

    @Test
    fun outsideATurnOnlyBackgroundWorkIsLeftAndAStoppedAgentWaitsOnNothing() {
        val afterTurn = assertNotNull(frame(pushed, activity = "online", detailKind = "subagent_activity").liveWait)
        assertNull(afterTurn.phase)
        assertEquals(1, afterTurn.background?.subagents?.count)

        assertNull(frame(pushed.replace(",$background", ""), activity = "online", detailKind = "idle").liveWait)
        assertNull(frame(pushed, activity = "offline", detailKind = "stopped").liveWait)
        assertNull(frame(pushed, activity = "online", detailKind = "machine_disconnected").liveWait)
    }

    @Test
    fun theStoreKeepsTheLatestWaitPerAgentUntilAFrameWithoutItOrAReconnect() {
        val registry = ProcessMemberPresenceRegistry()
        val store = SharedServerMembersStore(PresenceNoopMemberRepository, presenceRegistry = registry, liveWaitNowMillis = { 0L })
        fun current() = store.currentAgentLiveWait(serverId, "agent-1")

        store.applyPresence(serverId, frame(pushed, serverSeq = 1))
        assertNotNull(current()?.phase)
        assertNull(store.currentAgentLiveWait(serverId, "agent-2"))

        // The turn ended: the server's idle frame has no `liveWait`.
        store.applyPresence(serverId, frame(liveWait = null, serverSeq = 2, activity = "online", detailKind = "idle"))
        assertNull(current())
        store.applyPresence(serverId, frame(pushed, serverSeq = 1))
        assertNull(current(), "an older frame does not bring it back")

        store.applyPresence(serverId, frame(pushed, serverSeq = 3))
        assertNotNull(current())
        registry.rebaselineTransport(owner, registry.writeGeneration, ProcessPresenceTransportEpoch("family-1", 1L))
        assertNull(current(), "frames may have been missed while disconnected")
        assertEquals(AgentStatus.Working, registry.factFor(owner, "agent-1")?.agentStatus)
    }

    @Test
    fun agesRunOnTheServersClockPlusMonotonicTimeUntilTheStaleWindowEnds() = runTest {
        // The monotonic clock is the test's virtual one, far from the server's epoch time and from this
        // machine's wall clock: only the server's own difference and the time since receipt may count.
        val nowMillis = { currentTime }
        advanceTimeBy(5_000)
        val store = SharedServerMembersStore(PresenceNoopMemberRepository, liveWaitNowMillis = nowMillis)
        store.applyPresence(serverId, frame(pushed, serverSeq = 1, nowMillis = nowMillis))
        val seen = mutableListOf<Triple<Long, Long?, Long?>>()
        val collecting = launch {
            store.agentLiveWaitFlow(serverId, "agent-1").collect { view ->
                seen += Triple(currentTime - 5_000, view?.phaseMinutes, view?.quietMinutes)
            }
        }
        advanceTimeBy(ACTIVITY_READ_STALE_SEC * 1_000)
        runCurrent()
        // 90 s and 60 s old on arrival; each turns on its own full minute.
        assertEquals(
            listOf<Triple<Long, Long?, Long?>>(
                Triple(0L, 1L, 1L),
                Triple(30_000L, 2L, 1L),
                Triple(60_000L, 2L, 2L),
                Triple(90_000L, 3L, 2L),
                Triple(120_000L, 3L, 3L),
                Triple(150_000L, 4L, 3L),
            ),
            seen,
        )
        advanceTimeBy(1)
        runCurrent()
        assertEquals(Triple<Long, Long?, Long?>(150_001L, null, null), seen.last())

        // A heartbeat brings a new snapshot: the wait is back, aged by the server's newer time.
        val heartbeat = pushed.replace("\"serverNowMs\":$t0", "\"serverNowMs\":${t0 + 160_000}")
        store.applyPresence(serverId, frame(heartbeat, serverSeq = 2, nowMillis = nowMillis))
        runCurrent()
        assertEquals(4L, seen.last().second)
        collecting.cancel()
    }

    @Test
    fun theAgentRosterReadBringsTheWaitWithoutMakingTheRosterLookChanged() = runTest {
        // `GET /agents` row (routes/agents.ts `buildAgentListItems`), `liveWait` stamped at answer time.
        fun row(liveWait: String) =
            assertNotNull(
                parseSharedAgentProfile(
                    """{"id":"agent-1","name":"agent-one","serverId":"server-1","status":"active","activity":"working",""" +
                        """"activityDetailKind":"running_command","liveWait":$liveWait}"""
                )
            )
        val first = row(pushed)
        assertEquals(first, row(pushed.replace("\"serverNowMs\":$t0", "\"serverNowMs\":${t0 + 15_000}")))

        val repository =
            object : MemberRepository by PresenceNoopMemberRepository {
                override suspend fun getMembers(
                    priority: DataRequestPriority,
                    serverId: ServerId,
                ): DataResult<MemberSnapshot> =
                    DataResult.Content(MemberSnapshot(server = ServerSummary(id = serverId, name = "Raft"), members = listOf(first)))
            }
        val received = assertNotNull(first.agentLiveWait.liveWait).receivedAtMonotonicMs
        val store = SharedServerMembersStore(repository, liveWaitNowMillis = { received })
        store.refreshMembers(serverId, force = true, reason = "test_reconnect")
        assertEquals(1L, store.currentAgentLiveWait(serverId, "agent-1")?.phaseMinutes)
    }
}
