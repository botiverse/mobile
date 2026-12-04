package build.raft.app.data

import build.raft.app.agents.hasComputerVoiceWorkerForVoiceCall
import build.raft.app.agents.isComputerOfflineForVoiceCall
import build.raft.app.agents.resolveAgentRuntimeForVoiceCall
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class AgentVoiceApiTest {
    @AfterTest
    fun tearDownRegistry() {
        RaftAgentVoiceCallEngineRegistry.unregister()
    }

    @Test
    fun featureFlagIsRegisteredAndDefaultOff() {
        assertEquals("agent_voice_v1", AGENT_VOICE_FEATURE_FLAG_KEY)
        assertTrue(AGENT_VOICE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_VOICE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
    }

    @Test
    fun parsesVoiceSettingsAndHandlesNotFoundAsNull() = runTest {
        val client = FakeVoiceNetworkClient()
        client.nextResponse = HomeNetworkResponse(code = 200, bodyText = """{"askable":true,"callable":false}""")
        val api = RaftAgentVoiceSettingsApi(client)

        val loaded = api.readSettings(agentId = "agent-1", serverId = "srv-1")
        assertIs<DataResult.Content<AgentVoiceSettings?>>(loaded)
        assertEquals(AgentVoiceSettings(askable = true, callable = false), loaded.data)
        assertEquals("agents/agent-1/voice-settings", client.lastPath)
        assertEquals("GET", client.lastMethod)
        assertEquals(ServerId("srv-1"), client.lastServerIdOverride)

        client.nextResponse = HomeNetworkResponse(code = 404, bodyText = """{"code":"agent_not_found"}""")
        val hidden = api.readSettings(agentId = "agent-1", serverId = "srv-1")
        assertIs<DataResult.Content<AgentVoiceSettings?>>(hidden)
        assertNull(hidden.data)
    }

    @Test
    fun updatesSingleVoiceSettingFieldAndPreservesTraceIdOnError() = runTest {
        val client = FakeVoiceNetworkClient()
        client.nextResponse = HomeNetworkResponse(code = 200, bodyText = """{"askable":false,"callable":true}""")
        val api = RaftAgentVoiceSettingsApi(client)

        val updated = api.updateSettings(agentId = "agent-1", callable = true, serverId = "srv-1")
        assertIs<DataResult.Content<AgentVoiceSettings>>(updated)
        assertEquals(AgentVoiceSettings(askable = false, callable = true), updated.data)
        assertEquals("PUT", client.lastMethod)
        assertEquals("""{"callable":true}""", client.lastBodyText)

        client.nextResponse =
            HomeNetworkResponse(
                code = 500,
                bodyText = null,
                errorBodyText = """{"error":"Server busy","code":"internal_error"}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf("4bf92f3577b34da6a3ce929d0e0e4736")),
            )
        val failed = api.updateSettings(agentId = "agent-1", askable = true, serverId = "srv-1")
        assertIs<DataResult.Error>(failed)
        assertEquals("Server busy", failed.error.serverMessage)
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", failed.error.traceId)
    }

    @Test
    fun parsesVoiceQuestionsAndHandlesNotFoundAsNull() = runTest {
        val client = FakeVoiceNetworkClient()
        client.nextResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """
                    {
                      "questions": [
                        {
                          "id": "q-1",
                          "at": "2026-11-26T10:15:00.000Z",
                          "asker": {"id": "u-1", "name": "Alice"},
                          "app": {"id": "app-1", "name": "Voice Companion"}
                        },
                        {
                          "at": "2026-11-25T08:00:00.000Z",
                          "asker": null,
                          "app": null
                        }
                      ]
                    }
                    """.trimIndent(),
            )
        val api = RaftAgentVoiceSettingsApi(client)
        val result = api.readQuestions(agentId = "agent-1", serverId = "srv-1")
        assertIs<DataResult.Content<List<AgentVoiceQuestion>?>>(result)
        val list = assertNotNull(result.data)
        assertEquals(2, list.size)
        assertEquals("q-1", list[0].id)
        assertEquals("Alice", list[0].asker?.name)
        assertEquals("Voice Companion", list[0].app?.name)
        assertEquals("q-1", list[0].stableKey)
        assertNull(list[1].asker)
        assertNull(list[1].app)
        assertEquals("2026-11-25T08:00:00.000Z-former", list[1].stableKey)

        client.nextResponse = HomeNetworkResponse(code = 404, bodyText = """{"code":"agent_not_found"}""")
        val hidden = api.readQuestions(agentId = "agent-1", serverId = "srv-1")
        assertIs<DataResult.Content<List<AgentVoiceQuestion>?>>(hidden)
        assertNull(hidden.data)
    }

    @Test
    fun mapsVoiceCallStartProblemsMatchingWebContract() {
        assertEquals(AgentVoiceCallProblem.NotAllowed, startProblemOf(404, """{"code":"agent_not_found"}"""))
        assertEquals(AgentVoiceCallProblem.RateLimited, startProblemOf(429, """{"code":"voice_rate_limited"}"""))
        assertEquals(AgentVoiceCallProblem.Unavailable, startProblemOf(409, """{"code":"voice_call_unavailable"}"""))
        assertEquals(AgentVoiceCallProblem.AgentOffline, startProblemOf(409, """{"code":"agent_offline"}"""))
        assertEquals(AgentVoiceCallProblem.UnsupportedRuntime, startProblemOf(409, """{"code":"unsupported_runtime"}"""))
        assertEquals(AgentVoiceCallProblem.UnsupportedRuntime, startProblemOf(409, """{"errorCode":"unsupported_runtime"}"""))
        assertFalse(AgentVoiceCallProblem.UnsupportedRuntime.recoverable)
        assertEquals(AgentVoiceCallProblem.Failed, startProblemOf(409, """{"code":"something_else"}"""))
        assertEquals(AgentVoiceCallProblem.Failed, startProblemOf(500, """{"error":"boom"}"""))
    }

    @Test
    fun agentRuntimeTakesVoiceCallsAllowsClaudeOnly() {
        assertTrue(agentRuntimeTakesVoiceCalls("claude"))
        assertFalse(agentRuntimeTakesVoiceCalls("antigravity"))
        assertFalse(agentRuntimeTakesVoiceCalls("codex"))
        assertFalse(agentRuntimeTakesVoiceCalls("grok"))
        assertFalse(agentRuntimeTakesVoiceCalls("external"))
        assertFalse(agentRuntimeTakesVoiceCalls("kimi"))
        assertFalse(agentRuntimeTakesVoiceCalls("Claude"))
        assertFalse(agentRuntimeTakesVoiceCalls(" claude "))
        assertFalse(agentRuntimeTakesVoiceCalls(""))
        assertFalse(agentRuntimeTakesVoiceCalls(null))
    }

    @Test
    fun resolveAgentRuntimeForVoiceCallPrefersAuthoritativeDetailAndIgnoresHumanRole() {
        val claudeMember =
            MemberProfile(
                id = MemberId("agent-1"),
                displayName = "Nova",
                handle = "nova",
                kind = MemberKind.Agent,
                roleDescription = "claude",
            )
        val antigravityMember = claudeMember.copy(roleDescription = "antigravity")
        val humanWithClaudeRole =
            MemberProfile(
                id = MemberId("human-1"),
                displayName = "Alice",
                handle = "alice",
                kind = MemberKind.Human,
                roleDescription = "claude",
            )

        assertEquals("claude", resolveAgentRuntimeForVoiceCall(detail = null, member = claudeMember))
        assertEquals("antigravity", resolveAgentRuntimeForVoiceCall(detail = null, member = antigravityMember))
        assertNull(resolveAgentRuntimeForVoiceCall(detail = null, member = humanWithClaudeRole))

        // Authoritative detail overrides stale roster runtime, including when server reports null runtime.
        val authoritativeSwitched =
            AgentDetailSnapshot(
                agentId = MemberId("agent-1"),
                summary = AgentDetailSummary(id = "agent-1", name = "nova", runtime = "codex"),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                fromSeed = false,
            )
        assertEquals("codex", resolveAgentRuntimeForVoiceCall(detail = authoritativeSwitched, member = claudeMember))

        val authoritativeNullRuntime =
            AgentDetailSnapshot(
                agentId = MemberId("agent-1"),
                summary = AgentDetailSummary(id = "agent-1", name = "nova", runtime = null),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                fromSeed = false,
            )
        assertNull(resolveAgentRuntimeForVoiceCall(detail = authoritativeNullRuntime, member = claudeMember))

        // Seed snapshot with null summary runtime still falls back to roster roleDescription.
        val seedWithNullRuntime =
            AgentDetailSnapshot(
                agentId = MemberId("agent-1"),
                summary = AgentDetailSummary(id = "agent-1", name = "nova", runtime = null),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                fromSeed = true,
            )
        assertEquals("claude", resolveAgentRuntimeForVoiceCall(detail = seedWithNullRuntime, member = claudeMember))
    }

    @Test
    fun parsesValidCallStartAndRejectsMalformedGrants() {
        val validCallId = "123e4567-e89b-12d3-a456-426614174000"
        val parsed =
            parseAgentVoiceCallStartResult(
                """{"callId":"$validCallId","room":{"url":"wss://live.example.test","token":"tok-1","expiresAt":"2026-11-26T13:15:00.000Z"}}""",
            )
        assertNotNull(parsed)
        assertEquals(validCallId, parsed.callId)
        assertEquals("wss://live.example.test", parsed.room.url)
        assertEquals("tok-1", parsed.room.token)
        assertTrue(parsed.room.expiresAtEpochMs > 0L)

        // Non-UUID callId rejected
        assertNull(
            parseAgentVoiceCallStartResult(
                """{"callId":"not-a-uuid","room":{"url":"wss://live.example.test","token":"tok-1","expiresAt":"2026-11-26T13:15:00.000Z"}}""",
            ),
        )
        // Missing token or invalid expiresAt rejected
        assertNull(
            parseAgentVoiceCallStartResult(
                """{"callId":"$validCallId","room":{"url":"wss://live.example.test","token":"","expiresAt":"2026-11-26T13:15:00.000Z"}}""",
            ),
        )
        assertNull(
            parseAgentVoiceCallStartResult(
                """{"callId":"$validCallId","room":{"url":"wss://live.example.test","token":"tok-1","expiresAt":"not-a-date"}}""",
            ),
        )
    }

    @Test
    fun callApiSendsServerIdOverrideForStartRenewAndHangUp() = runTest {
        val callId = "123e4567-e89b-12d3-a456-426614174000"
        val client = FakeVoiceNetworkClient()
        val api = RaftAgentVoiceCallNetworkApi(client)

        client.nextResponse =
            HomeNetworkResponse(
                code = 201,
                bodyText = """{"callId":"$callId","room":{"url":"wss://live.example.test","token":"tok-1","expiresAt":"2026-11-26T13:15:00.000Z"}}""",
            )
        val started = api.startCall(agentId = "agent-1", serverId = "srv-origin")
        assertIs<AgentVoiceCallStartOutcome.Started>(started)
        assertEquals("agents/agent-1/voice/calls", client.lastPath)
        assertEquals("POST", client.lastMethod)
        assertEquals("{}", client.lastBodyText)
        assertEquals(ServerId("srv-origin"), client.lastServerIdOverride)

        client.nextResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"callId":"$callId","room":{"url":"wss://live.example.test","token":"tok-2","expiresAt":"2026-11-26T13:20:00.000Z"}}""",
            )
        val renewed = api.renewToken(agentId = "agent-1", callId = callId, serverId = "srv-origin")
        assertNotNull(renewed)
        assertEquals("tok-2", renewed.room.token)
        assertEquals("agents/agent-1/voice/calls/$callId/token", client.lastPath)
        assertEquals(ServerId("srv-origin"), client.lastServerIdOverride)

        client.nextResponse = HomeNetworkResponse(code = 204, bodyText = null)
        assertTrue(api.hangUp(agentId = "agent-1", callId = callId, serverId = "srv-origin"))
        assertEquals("agents/agent-1/voice/calls/$callId/hang-up", client.lastPath)
        assertEquals(ServerId("srv-origin"), client.lastServerIdOverride)
    }

    @Test
    fun eligibilityPredicateMirrorsWebRulesAndEngineSupport() {
        fun check(
            featureEnabled: Boolean = true,
            serverId: String? = "srv-1",
            serverRole: String? = "member",
            agentId: String? = "agent-1",
            deletedAt: String? = null,
            managedByAppInstallId: String? = null,
            agentStatus: String? = "active",
            machineId: String? = "machine-1",
            computerOffline: Boolean = false,
            agentRuntime: String? = "claude",
            computerVoiceWorker: Boolean = false,
            engineSupported: Boolean = true,
        ): Boolean =
            agentVoiceCallEntryEligibility(
                featureEnabled = featureEnabled,
                serverId = serverId,
                serverRole = serverRole,
                agentId = agentId,
                deletedAt = deletedAt,
                managedByAppInstallId = managedByAppInstallId,
                agentStatus = agentStatus,
                machineId = machineId,
                computerOffline = computerOffline,
                agentRuntime = agentRuntime,
                computerVoiceWorker = computerVoiceWorker,
                engineSupported = engineSupported,
            )

        assertTrue(check())
        assertTrue(check(serverRole = "owner"))
        assertTrue(check(serverRole = "admin"))
        assertTrue(check(agentStatus = "idle"))
        assertTrue(check(agentStatus = null))
        assertTrue(check(agentRuntime = "claude", computerVoiceWorker = false), "claude stays callable without voiceWorker")
        assertTrue(check(agentRuntime = "claude", computerVoiceWorker = true), "claude callable with voiceWorker")

        // Non-Claude runtimes become callable when the agent's Computer has voiceWorker == true (slock #18055).
        assertTrue(check(agentRuntime = "codex", computerVoiceWorker = true), "codex callable with voiceWorker")
        assertTrue(check(agentRuntime = "antigravity", computerVoiceWorker = true), "antigravity callable with voiceWorker")
        assertTrue(check(agentRuntime = "grok", computerVoiceWorker = true), "grok callable with voiceWorker")
        assertTrue(check(agentRuntime = "external", computerVoiceWorker = true), "external callable with voiceWorker")
        assertTrue(check(agentRuntime = "", computerVoiceWorker = true), "empty runtime callable with voiceWorker")
        assertTrue(check(agentRuntime = null, computerVoiceWorker = true), "null runtime callable with voiceWorker")

        assertFalse(check(featureEnabled = false), "flag off")
        assertFalse(check(featureEnabled = false, agentRuntime = "codex", computerVoiceWorker = true), "flag off blocks voiceWorker too")
        assertFalse(check(engineSupported = false), "native engine unsupported")
        assertFalse(check(engineSupported = false, agentRuntime = "codex", computerVoiceWorker = true), "engine unsupported blocks voiceWorker")
        assertFalse(check(serverId = null), "missing server")
        assertFalse(check(serverRole = null), "unknown role")
        assertFalse(check(serverRole = "guest"), "guest blocked")
        assertFalse(check(serverRole = "guest", agentRuntime = "codex", computerVoiceWorker = true), "guest blocked even with voiceWorker")
        assertFalse(check(serverRole = "Guest"), "guest case-insensitive")
        assertFalse(check(agentId = ""), "missing agent")
        assertFalse(check(deletedAt = "2026-11-26T00:00:00Z"), "deleted agent")
        assertFalse(check(managedByAppInstallId = "install-1"), "app bot blocked")
        assertFalse(check(agentStatus = "stopped"), "stopped agent")
        assertFalse(check(agentStatus = "stopped", agentRuntime = "codex", computerVoiceWorker = true), "stopped blocked even with voiceWorker")
        assertFalse(check(agentStatus = "Stopped"), "stopped case-insensitive")
        assertFalse(check(machineId = null), "no computer")
        assertFalse(check(machineId = null, agentRuntime = "codex", computerVoiceWorker = true), "missing machineId blocked even with voiceWorker")
        assertFalse(check(machineId = "  "), "blank computer id")
        assertFalse(check(computerOffline = true), "computer offline")
        assertFalse(check(computerOffline = true, agentRuntime = "codex", computerVoiceWorker = true), "offline computer blocked even with voiceWorker")
        assertFalse(check(agentRuntime = "antigravity"), "non-claude antigravity runtime blocked without voiceWorker")
        assertFalse(check(agentRuntime = "codex"), "non-claude codex runtime blocked without voiceWorker")
        assertFalse(check(agentRuntime = "grok"), "non-claude grok runtime blocked without voiceWorker")
        assertFalse(check(agentRuntime = "external"), "external runtime blocked without voiceWorker")
        assertFalse(check(agentRuntime = "Claude"), "case-sensitive claude match without voiceWorker")
        assertFalse(check(agentRuntime = ""), "empty runtime blocked without voiceWorker")
        assertFalse(check(agentRuntime = null), "missing runtime blocked without voiceWorker")
    }

    @Test
    fun hasComputerVoiceWorkerForVoiceCallTracksAgentMachineLiveState() {
        fun machine(id: String, status: ComputerStatus = ComputerStatus.Online, voiceWorker: Boolean = false) =
            ComputerSummary(
                id = id,
                name = id,
                status = status,
                statusVersion = 1L,
                apiKeyPrefix = null,
                runtimes = listOf("claude", "codex"),
                daemonVersion = null,
                computerVersion = null,
                isComputer = true,
                hostname = null,
                os = null,
                description = null,
                lastHeartbeat = null,
                createdAt = null,
                voiceWorker = voiceWorker,
            )

        val machines = listOf(machine("machine-1", voiceWorker = true), machine("machine-2", voiceWorker = false))
        assertTrue(hasComputerVoiceWorkerForVoiceCall("machine-1", machines))
        assertTrue(hasComputerVoiceWorkerForVoiceCall("  machine-1  ", machines))
        assertFalse(hasComputerVoiceWorkerForVoiceCall("machine-2", machines))
        assertFalse(hasComputerVoiceWorkerForVoiceCall("machine-missing", machines))
        assertFalse(hasComputerVoiceWorkerForVoiceCall(null, machines))
        assertFalse(hasComputerVoiceWorkerForVoiceCall("  ", machines))
        assertFalse(hasComputerVoiceWorkerForVoiceCall("machine-1", emptyList()))

        // Offline machine with voiceWorker=true is still blocked by computerOffline in entry eligibility.
        val offlineCapable = listOf(machine("machine-1", status = ComputerStatus.Offline, voiceWorker = true))
        assertTrue(isComputerOfflineForVoiceCall("machine-1", offlineCapable))
        assertFalse(
            agentVoiceCallEntryEligibility(
                featureEnabled = true,
                serverId = "srv-1",
                serverRole = "member",
                agentId = "agent-1",
                deletedAt = null,
                managedByAppInstallId = null,
                agentStatus = "active",
                machineId = "machine-1",
                computerOffline = isComputerOfflineForVoiceCall("machine-1", offlineCapable),
                agentRuntime = "codex",
                computerVoiceWorker = hasComputerVoiceWorkerForVoiceCall("machine-1", offlineCapable),
                engineSupported = true,
            ),
        )
    }

    @Test
    fun engineRegistryTracksSupportAndUnregistersCleanly() {
        assertFalse(RaftAgentVoiceCallEngineRegistry.isSupported())
        val supported =
            object : RaftAgentVoiceCallEngine {
                override val isSupported: Boolean = true
                override fun connect(
                    callId: String,
                    url: String,
                    token: String,
                    muted: Boolean,
                    speakerOn: Boolean,
                    listener: RaftAgentVoiceEngineListener,
                ) = Unit
                override fun setMuted(muted: Boolean) = Unit
                override fun setSpeakerOn(speakerOn: Boolean) = Unit
                override fun updateToken(token: String) = Unit
                override fun disconnect() = Unit
            }
        RaftAgentVoiceCallEngineRegistry.register(supported)
        assertTrue(RaftAgentVoiceCallEngineRegistry.isSupported())
        assertEquals(supported, RaftAgentVoiceCallEngineRegistry.currentOrNull())

        RaftAgentVoiceCallEngineRegistry.unregister()
        assertFalse(RaftAgentVoiceCallEngineRegistry.isSupported())
        assertNull(RaftAgentVoiceCallEngineRegistry.currentOrNull())
    }

    private class FakeVoiceNetworkClient : RaftNetworkClient {
        var lastPath: String? = null
        var lastMethod: String? = null
        var lastBodyText: String? = null
        var lastServerIdOverride: ServerId? = null
        var nextResponse: HomeNetworkResponse = HomeNetworkResponse(code = 200, bodyText = "{}")

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            lastPath = path
            lastMethod = method
            lastBodyText = bodyText
            lastServerIdOverride = serverIdOverride
            return nextResponse
        }
    }
}
