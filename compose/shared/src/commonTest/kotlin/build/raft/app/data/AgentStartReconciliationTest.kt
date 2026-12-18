@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.MembersAgentLifecycleAction
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class AgentStartReconciliationTest {
    private val agentId = MemberId("agent-504")
    private val serverId = ServerId("server-1")

    private fun sampleStore(): RaftAuthSessionStore =
        InMemoryRaftAuthSessionStore(
            StoredAuthSession(
                user =
                    StoredAuthUser(
                        id = "user-1",
                        email = "user@raft.build",
                        name = "User",
                        displayName = "Raft User",
                        description = null,
                        avatarUrl = null,
                        emailVerified = true,
                    ),
                accessToken = "token-access",
                refreshToken = "token-refresh",
                selectedServerId = serverId.value,
                selectedServerSlug = "raft-test",
                servers =
                    listOf(
                        StoredAuthServer(
                            id = serverId.value,
                            name = "Raft Test",
                            slug = "raft-test",
                            ownerId = "user-1",
                            onboardingAgentId = agentId.value,
                            plan = "team",
                            planDowngradedAt = null,
                            role = "owner",
                            createdAt = "2026-05-06T00:00:00Z",
                        )
                    ),
            )
        )

    private fun presenceEvent(
        status: AgentStatus?,
        serverSeq: Long? = null,
        lastSeenAt: String? = null,
    ): MemberPresenceUpdated =
        MemberPresenceUpdated(
            memberId = agentId,
            presence = status?.presence ?: Presence.Offline,
            kind = MemberKind.Agent,
            agentStatus = status,
            serverSeq = serverSeq,
            lastSeenAt = lastSeenAt,
        )

    @Test
    fun isAgentLiveRunningActivityMatchesWebRunningStatesOnly() {
        assertTrue(isAgentLiveRunningActivity(AgentStatus.Online))
        assertTrue(isAgentLiveRunningActivity(AgentStatus.Working))
        assertTrue(isAgentLiveRunningActivity(AgentStatus.Thinking))

        assertFalse(isAgentLiveRunningActivity(AgentStatus.Offline))
        assertFalse(isAgentLiveRunningActivity(AgentStatus.Disconnected))
        assertFalse(isAgentLiveRunningActivity(AgentStatus.Error))
        assertFalse(isAgentLiveRunningActivity(AgentStatus.Idle))
        assertFalse(isAgentLiveRunningActivity(null))

        assertTrue(isAgentLiveRunningActivityWire("online"))
        assertTrue(isAgentLiveRunningActivityWire("working"))
        assertTrue(isAgentLiveRunningActivityWire("thinking"))
        assertFalse(isAgentLiveRunningActivityWire("offline"))
        assertFalse(isAgentLiveRunningActivityWire("error"))
        assertFalse(isAgentLiveRunningActivityWire("idle"))
        assertFalse(isAgentLiveRunningActivityWire(null))
    }

    @Test
    fun repositoryStartAgentReconciles504WhenLiveRunningArrivedFirstButRejects4xxAndOffline504() {
        runBlocking {
        var liveStatus: AgentStatus? = AgentStatus.Offline
        val startGate = CompletableDeferred<HomeNetworkResponse>()
        var nextResponse: (() -> HomeNetworkResponse)? = null
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    assertEquals("POST", method)
                    assertEquals("agents/${agentId.value}/start", path)
                    return nextResponse?.invoke() ?: startGate.await()
                }
            }
        val repository =
            RealMemberRepository(
                sessionStore = sampleStore(),
                networkClient = network,
                channelAuthorityStore = null,
                liveAgentActivityProvider = { sid, mid ->
                    if (sid == serverId && mid == agentId) liveStatus else null
                },
            )

        // Order 1: Start is in-flight, live online arrives first, then 504 settles -> reconciled as started.
        val pending = async { repository.startAgent(DataRequestPriority.Foreground, agentId) }
        yield()
        liveStatus = AgentStatus.Online
        startGate.complete(
            HomeNetworkResponse(
                code = 504,
                bodyText = null,
                errorBodyText = """{"code":"machine_affinity_replay_timeout","error":"Timed out routing request to machine owner replica"}""",
            )
        )
        val reconciled = assertIs<DataResult.Content<AgentLifecycleActionResult>>(pending.await())
        assertTrue(reconciled.data.success)
        assertEquals("start", reconciled.data.action)

        // Explicit 403 refusal STILL rejects even while live status is Online.
        nextResponse = {
            HomeNetworkResponse(
                code = 403,
                bodyText = null,
                errorBodyText = """{"error":"Only the agent's owner can start it."}""",
            )
        }
        val forbidden = assertIs<DataResult.NoPermission>(repository.startAgent(DataRequestPriority.Foreground, agentId))
        assertEquals("Only the agent's owner can start it.", forbidden.blocker.serverMessage)

        // Explicit 409 refusal STILL rejects even while live status is Working.
        liveStatus = AgentStatus.Working
        nextResponse = {
            HomeNetworkResponse(
                code = 409,
                bodyText = null,
                errorBodyText = """{"code":"machine_offline","error":"Computer is offline."}""",
            )
        }
        val conflict = assertIs<DataResult.Error>(repository.startAgent(DataRequestPriority.Foreground, agentId))
        assertEquals(409, conflict.error.httpStatus)
        assertEquals("machine_offline", conflict.error.serverCode)

        // Offline 504 STILL fails (not reconciled).
        liveStatus = AgentStatus.Offline
        nextResponse = {
            HomeNetworkResponse(
                code = 504,
                bodyText = null,
                errorBodyText = """{"code":"machine_affinity_replay_timeout","error":"Timed out routing request to machine owner replica"}""",
            )
        }
        val offline504 = assertIs<DataResult.Error>(repository.startAgent(DataRequestPriority.Foreground, agentId))
        assertEquals(504, offline504.error.httpStatus)
        assertEquals("machine_affinity_replay_timeout", offline504.error.serverCode)

        // Error activity 504 STILL fails (error is not live running).
        liveStatus = AgentStatus.Error
        assertIs<DataResult.Error>(repository.startAgent(DataRequestPriority.Foreground, agentId))
        }
    }

    @Test
    fun repositoryStartAgentReconcilesTransportExceptionWhenLiveWorkingArrivedFirst() {
        runBlocking {
        var liveStatus: AgentStatus? = AgentStatus.Offline
        val gate = CompletableDeferred<Unit>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    gate.await()
                    throw IllegalStateException("socket timeout")
                }
            }
        val repository =
            RealMemberRepository(
                sessionStore = sampleStore(),
                networkClient = network,
                channelAuthorityStore = null,
                liveAgentActivityProvider = { _, _ -> liveStatus },
            )

        val pending = async { repository.startAgent(DataRequestPriority.Foreground, agentId) }
        yield()
        liveStatus = AgentStatus.Thinking
        gate.complete(Unit)

        val reconciled = assertIs<DataResult.Content<AgentLifecycleActionResult>>(pending.await())
        assertTrue(reconciled.data.success)
        }
    }

    @Test
    fun storeReconcilesOrder1Start504AndClearsOrder2StartErrorPermanentlyWhileKeepingStopAndCopyErrors() {
        runBlocking {
        val store = SharedAgentDetailStore(logger = {})
        val initialDetail =
            AgentDetailSnapshot(
                agentId = agentId,
                summary = AgentDetailSummary(id = agentId.value, name = "agent-504", status = "stopped", activity = "offline"),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
            )
        store.dispatch(SharedAgentDetailIntent.SelectMember(agentId))
        store.dispatch(SharedAgentDetailIntent.SetDetail(agentId, initialDetail))

        // Order 1: Live Working arrives before 504 settles -> reconciled to success, status updated to active.
        val order1Gate = CompletableDeferred<DataResult<AgentLifecycleActionResult>>()
        val actions =
            object : SharedAgentDetailActions {
                var next: (suspend (MembersAgentLifecycleAction) -> DataResult<AgentLifecycleActionResult>)? = null
                var copyShouldThrow = false

                override suspend fun runLifecycleAction(
                    agentId: MemberId,
                    action: MembersAgentLifecycleAction,
                    workspaceChoice: AgentArchiveWorkspaceChoice,
                ): DataResult<AgentLifecycleActionResult> = next?.invoke(action) ?: order1Gate.await()

                override fun copyDiagnostics(diagnostics: String) {
                    if (copyShouldThrow) throw IllegalStateException("clipboard failed")
                }

                override suspend fun reportIssue(request: SharedAgentIssueReportRequest): DataResult<AgentIssueReportResult> =
                    DataResult.Empty(EmptyReason.NoMembers)

                override suspend fun updateAgentProfile(request: AgentProfileUpdateRequest): DataResult<MemberProfile> =
                    DataResult.Empty(EmptyReason.NoMembers)
            }

        val order1Job = async { store.runLifecycleAction(agentId, MembersAgentLifecycleAction.Start, actions) }
        yield()
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Working, serverSeq = 1L)))
        order1Gate.complete(
            DataResult.Error(
                ScreenError(
                    code = "server_unavailable",
                    serverCode = "machine_affinity_replay_timeout",
                    serverMessage = "Timed out routing request to machine owner replica",
                    httpStatus = 504,
                )
            )
        )
        val order1Result = assertIs<DataResult.Content<AgentLifecycleActionResult>>(order1Job.await())
        assertTrue(order1Result.data.success)
        assertNull(store.state.value.lastActionResult?.error)
        assertEquals(AgentStatus.Working, store.state.value.liveAgentActivity[agentId])

        // Explicit 403 refusal while already Working STILL fails at the store layer.
        actions.next = {
            DataResult.NoPermission(
                PermissionBlocker(
                    code = "server_forbidden",
                    serverMessage = "Only the agent's owner can start it.",
                )
            )
        }
        val forbidden = assertIs<DataResult.NoPermission>(store.runLifecycleAction(agentId, MembersAgentLifecycleAction.Start, actions))
        assertEquals("Only the agent's owner can start it.", forbidden.blocker.serverMessage)
        assertEquals(403, store.state.value.lastActionResult?.error?.httpStatus)

        // Order 2: Agent goes Offline -> Start fails with 504 -> Start error stored -> Online clears it permanently ->
        // subsequent Offline does NOT bring the old Start error back.
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Offline, serverSeq = 2L)))
        actions.next = {
            DataResult.Error(
                ScreenError(
                    code = "server_unavailable",
                    serverCode = "machine_affinity_replay_timeout",
                    serverMessage = "Timed out routing request to machine owner replica",
                    httpStatus = 504,
                )
            )
        }
        assertIs<DataResult.Error>(store.runLifecycleAction(agentId, MembersAgentLifecycleAction.Start, actions))
        assertNotNull(store.state.value.lastActionResult?.error)

        // Seq-less agent:seen event must NOT clear the Start error.
        store.dispatch(
            SharedAgentDetailIntent.ApplyAgentActivityUpdate(
                presenceEvent(status = null, serverSeq = null, lastSeenAt = "2026-12-18T18:00:00Z")
            )
        )
        assertNotNull(store.state.value.lastActionResult?.error)

        // Live Online clears the stale Start error.
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Online, serverSeq = 3L)))
        assertNull(store.state.value.lastActionResult)

        // Later Offline does NOT resurrect the cleared Start error.
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Offline, serverSeq = 4L)))
        assertNull(store.state.value.lastActionResult)

        // Stop failure while Online MUST stay intact across live Online/Working updates.
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Online, serverSeq = 5L)))
        actions.next = {
            DataResult.Error(ScreenError(code = "server_unavailable", serverMessage = "Internal error", httpStatus = 500))
        }
        assertIs<DataResult.Error>(store.runLifecycleAction(agentId, MembersAgentLifecycleAction.Stop, actions))
        assertEquals("stop", store.state.value.lastActionResult?.actionKey)
        assertNotNull(store.state.value.lastActionResult?.error)
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Working, serverSeq = 6L)))
        assertEquals("stop", store.state.value.lastActionResult?.actionKey)
        assertNotNull(store.state.value.lastActionResult?.error)

        // Copy diagnostics failure MUST stay intact across live Online/Thinking updates.
        actions.copyShouldThrow = true
        assertFalse(store.copyDiagnostics("diag", actions, "Copied"))
        assertEquals("copy", store.state.value.lastActionResult?.actionKey)
        assertNotNull(store.state.value.lastActionResult?.error)
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Thinking, serverSeq = 7L)))
        assertEquals("copy", store.state.value.lastActionResult?.actionKey)
        assertNotNull(store.state.value.lastActionResult?.error)
        }
    }

    @Test
    fun refusalSentenceScrubs5xx401CodesHtmlAndAllows4xxHumanSentences() {
        assertEquals(
            "Only the agent's owner can start it.",
            ScreenError(
                code = "server_forbidden",
                serverMessage = "Only the agent's owner can start it.",
                httpStatus = 403,
            ).agentLifecycleRefusalSentenceOrNull(),
        )
        assertNull(
            ScreenError(
                code = "server_unavailable",
                serverCode = "machine_affinity_replay_timeout",
                serverMessage = "Timed out routing request to machine owner replica",
                httpStatus = 504,
            ).agentLifecycleRefusalSentenceOrNull(),
        )
        assertNull(
            ScreenError(
                code = "auth_required",
                serverMessage = "Session token expired.",
                httpStatus = 401,
            ).agentLifecycleRefusalSentenceOrNull(),
        )
        assertNull(
            ScreenError(
                code = "http_409",
                serverMessage = "machine_offline",
                httpStatus = 409,
            ).agentLifecycleRefusalSentenceOrNull(),
        )
        assertNull(
            ScreenError(
                code = "http_400",
                serverMessage = "Run raft start --force now",
                httpStatus = 400,
            ).agentLifecycleRefusalSentenceOrNull(),
        )
        assertNull(
            ScreenError(
                code = "http_400",
                serverMessage = "<!doctype html><html>denied</html>",
                httpStatus = 400,
            ).agentLifecycleRefusalSentenceOrNull(),
        )
        // Untrimmed control / newline characters are rejected even if trimming would remove them (refusal.ts).
        assertNull(
            ScreenError(
                code = "http_403",
                serverMessage = "Only the owner can start it.\n",
                httpStatus = 403,
            ).agentLifecycleRefusalSentenceOrNull(),
        )
        // Handles ending in "raft" are names, NOT CLI commands (refusal.ts REFUSAL_COMMAND_PATTERN).
        for (handleSentence in listOf(
            "@raft cannot be started here.",
            "@ops-raft needs a computer first.",
            "@team.raft is paused.",
            "@团队raft cannot start right now.",
            "@Zoëraft is archived.",
        )) {
            assertEquals(
                handleSentence,
                ScreenError(code = "http_409", serverMessage = handleSentence, httpStatus = 409)
                    .agentLifecycleRefusalSentenceOrNull(),
                "Expected handle sentence to pass: $handleSentence",
            )
        }
        // Embedded CLI commands / flags are rejected.
        for (cmdSentence in listOf(
            "raft start failed",
            "Run `raft artifact pull` first.",
            "Add --title to name it.",
        )) {
            assertNull(
                ScreenError(code = "http_400", serverMessage = cmdSentence, httpStatus = 400)
                    .agentLifecycleRefusalSentenceOrNull(),
                "Expected CLI command sentence to be rejected: $cmdSentence",
            )
        }
    }

    @Test
    fun resetAgentActivitySeqAndSelectMemberClearStaleLiveAgentActivity() {
        val store = SharedAgentDetailStore(logger = {})
        store.dispatch(SharedAgentDetailIntent.SelectMember(agentId))
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Online, serverSeq = 1L)))
        assertEquals(AgentStatus.Online, store.state.value.liveAgentActivity[agentId])

        store.dispatch(SharedAgentDetailIntent.ResetAgentActivitySeq)
        assertNull(store.state.value.liveAgentActivity[agentId])

        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Working, serverSeq = 2L)))
        assertEquals(AgentStatus.Working, store.state.value.liveAgentActivity[agentId])

        store.dispatch(SharedAgentDetailIntent.SelectMember(MemberId("agent-other")))
        assertNull(store.state.value.liveAgentActivity[agentId])

        store.dispatch(SharedAgentDetailIntent.SelectMember(agentId))
        store.dispatch(SharedAgentDetailIntent.ApplyAgentActivityUpdate(presenceEvent(AgentStatus.Online, serverSeq = 3L)))
        store.dispatch(SharedAgentDetailIntent.DeselectMember)
        assertNull(store.state.value.liveAgentActivity[agentId])
    }
}
