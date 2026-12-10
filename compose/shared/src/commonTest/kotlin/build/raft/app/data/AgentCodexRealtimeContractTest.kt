package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.AgentCodexRealtimeEventReceived
import build.raft.app.model.AgentCodexRealtimeSideband
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Codex Realtime voice call wire contract, botiverse/slock staging 32f0adc04:
 * `packages/shared/src/agentCodexRealtime.ts` (`AGENT_CODEX_REALTIME_SOCKET_EVENT`, `AgentCodexRealtimeSocketEvent`,
 * `AgentCodexRealtimeCallStarted`, refusal codes), `packages/server/src/routes/agents.ts` (the two routes and their
 * status codes) and `packages/server/src/services/agentCodexRealtimeService.ts` (`emitToCaller` payloads).
 */
class AgentCodexRealtimeContractTest {
    private val mapper = RealtimeEventMapper()

    private fun map(payload: String) = mapper.map(RealtimeSocketEvents.AgentCodexRealtimeEvent, payload)

    @Test fun theSocketSubscribesToTheCallersEvent() {
        assertEquals("agent:codex_realtime:event", RealtimeSocketEvents.AgentCodexRealtimeEvent)
        assertTrue(RealtimeSocketEvents.AgentCodexRealtimeEvent in RealtimeSocketEvents.ServerWireEvents)
    }

    @Test fun everySidebandKindTheServerEmitsIsRead() {
        val delta =
            assertIs<AgentCodexRealtimeEventReceived>(
                map("""{"agentId":"agent-1","callId":"cr_0123456789abcdef0123456789abcdef","event":{"kind":"transcript_delta","role":"assistant","delta":"Hel"}}"""),
            )
        assertEquals("agent-1", delta.agentId)
        assertEquals("cr_0123456789abcdef0123456789abcdef", delta.callId)
        assertEquals(AgentCodexRealtimeSideband.TranscriptDelta(role = "assistant", delta = "Hel"), delta.event)

        val done = assertIs<AgentCodexRealtimeEventReceived>(map("""{"agentId":"a","callId":"c","event":{"kind":"transcript_done","role":"user","text":"Hi there"}}"""))
        assertEquals(AgentCodexRealtimeSideband.TranscriptDone(role = "user", text = "Hi there"), done.event)

        val error = assertIs<AgentCodexRealtimeEventReceived>(map("""{"agentId":"a","callId":"c","event":{"kind":"error","message":"rate limited"}}"""))
        assertEquals(AgentCodexRealtimeSideband.Error(message = "rate limited"), error.event)

        val closed = assertIs<AgentCodexRealtimeEventReceived>(map("""{"agentId":"a","callId":"c","event":{"kind":"closed","reason":"max_duration"}}"""))
        assertEquals(AgentCodexRealtimeSideband.Closed(reason = "max_duration"), closed.event)
        val closedNoReason = assertIs<AgentCodexRealtimeEventReceived>(map("""{"agentId":"a","callId":"c","event":{"kind":"closed","reason":null}}"""))
        assertEquals(AgentCodexRealtimeSideband.Closed(reason = null), closedNoReason.event)
    }

    @Test fun framesWeCannotPlaceAreDropped() {
        assertNull(map("""{"callId":"c","event":{"kind":"closed","reason":null}}"""))
        assertNull(map("""{"agentId":"a","event":{"kind":"closed","reason":null}}"""))
        assertNull(map("""{"agentId":"a","callId":"c","event":{"kind":"heartbeat"}}"""))
        assertNull(map("""{"agentId":"a","callId":"c","event":{"kind":"transcript_delta","role":"user"}}"""))
    }

    @Test fun theStartAnswerIsReadStrictly() {
        val started =
            parseAgentCodexRealtimeCallStarted(
                """{"callId":"cr_0123456789abcdef0123456789abcdef","sdp":"v=0\r\no=- 1 2 IN IP4 0.0.0.0\r\n","realtimeSessionId":null}""",
            )
        assertEquals("cr_0123456789abcdef0123456789abcdef", started?.callId)
        assertEquals("v=0\r\no=- 1 2 IN IP4 0.0.0.0\r\n", started?.sdp)
        assertNull(started?.realtimeSessionId)
        assertNull(parseAgentCodexRealtimeCallStarted("""{"callId":"cr_1","sdp":""}"""))
        assertNull(parseAgentCodexRealtimeCallStarted("""{"call":{"callId":"cr_1","sdp":"v=0"}}"""))
    }

    @Test fun refusalsMapToWhatTheCardSays() {
        assertEquals(AgentVoiceCallProblem.NotAllowed, agentCodexRealtimeProblemOf(404, "agent_not_found"))
        assertEquals(AgentVoiceCallProblem.RateLimited, agentCodexRealtimeProblemOf(429, "voice_rate_limited"))
        assertEquals(AgentVoiceCallProblem.AgentOffline, agentCodexRealtimeProblemOf(409, "agent_offline"))
        assertEquals(AgentVoiceCallProblem.UnsupportedRuntime, agentCodexRealtimeProblemOf(409, "unsupported_runtime"))
        for (code in listOf("call_in_progress", "auth_error", "voice_call_unavailable")) {
            assertEquals(AgentVoiceCallProblem.Unavailable, agentCodexRealtimeProblemOf(409, code), code)
        }
        assertEquals(AgentVoiceCallProblem.Failed, agentCodexRealtimeProblemOf(409, "timed_out"))
        assertEquals(AgentVoiceCallProblem.Failed, agentCodexRealtimeProblemOf(400, "invalid_request"))
        assertEquals(AgentVoiceCallProblem.Failed, agentCodexRealtimeProblemOf(500, null))
    }

    @Test fun startPostsTheOfferToTheCallsServerAndReadsARefusal() = runTest {
        val client =
            RecordingClient(
                HomeNetworkResponse(
                    code = 409,
                    bodyText = null,
                    errorBodyText = """{"code":"agent_offline","error":"The agent isn't running right now."}""",
                    responseHeaders = mapOf("X-Trace-Id" to listOf("0af7651916cd43dd8448eb211c80319c")),
                ),
            )
        val outcome = RaftAgentCodexRealtimeNetworkApi(client).start(serverId = "srv-1", agentId = "agent 1", offerSdp = "v=0\r\n")

        val refused = assertIs<AgentCodexRealtimeStartOutcome.Refused>(outcome)
        assertEquals(AgentVoiceCallProblem.AgentOffline, refused.problem)
        assertEquals("agent_offline", refused.code)
        assertEquals("0af7651916cd43dd8448eb211c80319c", refused.traceId)
        val sent = client.requests.single()
        assertEquals("POST", sent.method)
        assertEquals("agents/agent%201/codex-realtime/calls", sent.path)
        assertEquals(ServerId("srv-1"), sent.serverId)
        assertEquals("v=0\r\n", Json.parseToJsonElement(sent.body.orEmpty()).jsonObject["sdp"]?.jsonPrimitive?.content)
    }

    @Test fun stopNamesTheCall() = runTest {
        val client = RecordingClient(HomeNetworkResponse(code = 204, bodyText = null))
        assertTrue(RaftAgentCodexRealtimeNetworkApi(client).stop(serverId = "srv-1", agentId = "agent-1", callId = "cr_abc"))
        val sent = client.requests.single()
        assertEquals("agents/agent-1/codex-realtime/calls/cr_abc/stop", sent.path)
        assertEquals(ServerId("srv-1"), sent.serverId)
    }

    /**
     * `POST /agents/:id/codex-realtime/ice-servers` per slock#18792 (`issueAgentCodexRealtimeIceServers`, slock
     * staging 0866fae13 openapi.json `AgentCodexRealtimeIceServersResponse`).
     */
    @Test fun iceServersReadTurnAndFallBackToDirect() = runTest {
        val turn =
            RecordingClient(
                HomeNetworkResponse(
                    code = 200,
                    bodyText =
                        """{"iceServers":[{"urls":["turn:turn.example:3478?transport=udp","turns:turn.example:443?transport=tcp"],"username":"u1","credential":"c1"},{"urls":[]}],"expiresAt":"2026-12-10T08:00:00.000Z"}""",
                ),
            )
        val servers =
            assertIs<CodexRealtimeIceServersOutcome.Servers>(
                RaftCodexRealtimeIceServerNetworkProvider(turn).iceServers(serverId = "srv-1", agentId = "agent-1"),
            ).servers
        assertEquals(
            listOf(
                CodexRealtimeIceServer(
                    urls = listOf("turn:turn.example:3478?transport=udp", "turns:turn.example:443?transport=tcp"),
                    username = "u1",
                    credential = "c1",
                ),
            ),
            servers.servers,
        )
        assertEquals(1_796_889_600_000L, servers.expiresAtEpochMs)
        assertEquals(CODEX_REALTIME_ICE_GATHER_TIMEOUT_WITH_TURN_MS, servers.gatherTimeoutMs)
        assertEquals("agents/agent-1/codex-realtime/ice-servers", turn.requests.single().path)
        assertEquals("POST", turn.requests.single().method)
        assertEquals(ServerId("srv-1"), turn.requests.single().serverId)

        val direct =
            assertIs<CodexRealtimeIceServersOutcome.Servers>(
                RaftCodexRealtimeIceServerNetworkProvider(RecordingClient(HomeNetworkResponse(code = 200, bodyText = """{"iceServers":[],"expiresAt":null}""")))
                    .iceServers("srv-1", "agent-1"),
            ).servers
        assertEquals(CodexRealtimeIceServers.Direct, direct)
        assertEquals(CODEX_REALTIME_ICE_GATHER_TIMEOUT_MS, direct.gatherTimeoutMs)

        val notFound =
            RaftCodexRealtimeIceServerNetworkProvider(
                RecordingClient(HomeNetworkResponse(code = 404, bodyText = null, errorBodyText = """{"code":"agent_not_found"}""")),
            ).iceServers("srv-1", "agent-1")
        assertEquals(CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct), notFound)

        val noAnswer = RaftCodexRealtimeIceServerNetworkProvider(RecordingClient(null)).iceServers("srv-1", "agent-1")
        assertEquals(CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct), noAnswer)

        val limited =
            RaftCodexRealtimeIceServerNetworkProvider(
                RecordingClient(
                    HomeNetworkResponse(
                        code = 429,
                        bodyText = null,
                        errorBodyText = """{"code":"voice_rate_limited","retryAfterSeconds":120}""",
                        responseHeaders = mapOf("Retry-After" to listOf("120")),
                    ),
                ),
            ).iceServers("srv-1", "agent-1")
        val rateLimited = assertIs<CodexRealtimeIceServersOutcome.Refused>(limited)
        assertEquals(AgentVoiceCallProblem.RateLimited, rateLimited.problem)
        assertEquals("voice_rate_limited", rateLimited.code)
        assertEquals(120L, rateLimited.retryAfterSeconds)

        // A single-string `urls` (not in the contract) reads as one url, as the web does.
        val single =
            RaftCodexRealtimeIceServerNetworkProvider(
                RecordingClient(HomeNetworkResponse(code = 200, bodyText = """{"iceServers":[{"urls":"stun:stun.example:3478"}],"expiresAt":null}""")),
            ).iceServers("srv-1", "agent-1")
        assertEquals(
            listOf(CodexRealtimeIceServer(urls = listOf("stun:stun.example:3478"))),
            assertIs<CodexRealtimeIceServersOutcome.Servers>(single).servers.servers,
        )
    }

    /** 409 / 429 from /ice-servers refuse the call exactly as /calls would; 404, 5xx or no answer go on direct. */
    @Test fun iceServerRefusalsAreTheSameAsStartRefusals() = runTest {
        suspend fun refusal(code: Int, body: String?): CodexRealtimeIceServersOutcome =
            RaftCodexRealtimeIceServerNetworkProvider(
                RecordingClient(HomeNetworkResponse(code = code, bodyText = null, errorBodyText = body)),
            ).iceServers("srv-1", "agent-1")

        val offline = assertIs<CodexRealtimeIceServersOutcome.Refused>(refusal(409, """{"code":"agent_offline","error":"x"}"""))
        assertEquals(AgentVoiceCallProblem.AgentOffline, offline.problem)
        assertEquals("agent_offline", offline.code)
        assertNull(offline.retryAfterSeconds)
        val runtime = assertIs<CodexRealtimeIceServersOutcome.Refused>(refusal(409, """{"code":"unsupported_runtime","error":"x"}"""))
        assertEquals(AgentVoiceCallProblem.UnsupportedRuntime, runtime.problem)
        assertEquals(CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct), refusal(500, """{"error":"Failed"}"""))
        assertEquals(CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct), refusal(503, null))
        val forbidden = assertIs<CodexRealtimeIceServersOutcome.Refused>(refusal(403, null))
        assertEquals(AgentVoiceCallProblem.Failed, forbidden.problem)
        assertEquals("http_403", forbidden.code)
        // No HTTP status at all: the request got no answer.
        assertEquals(CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct), refusal(0, null))
    }

    /** Answers every request with [response]; null throws as a request that got no answer. */
    private class RecordingClient(private val response: HomeNetworkResponse?) : RaftNetworkClient {
        data class Sent(val method: String, val path: String, val serverId: ServerId?, val body: String?)

        val requests = mutableListOf<Sent>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            requests += Sent(method, path, serverIdOverride, bodyText)
            return response ?: throw IllegalStateException("no answer")
        }
    }
}
