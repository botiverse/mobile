package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentCodexRealtimeEventReceived
import build.raft.app.model.AgentCodexRealtimeSideband
import build.raft.app.model.ServerId
import build.raft.app.reportUnknownTypeDropped
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// Codex Realtime voice calls (`codex_realtime_voice_v0`, #wg-mobile-sync:#480): the app talks to OpenAI over
// WebRTC directly; Raft relays only the SDP offer/answer and the call's lifecycle.
// Wire contract verified against botiverse/slock staging 32f0adc04:
//  - packages/shared/src/agentCodexRealtime.ts (constants, AgentCodexRealtimeCallStarted, refusal codes,
//    AgentCodexRealtimeSocketEvent)
//  - packages/server/src/routes/agents.ts (POST /:id/codex-realtime/calls, /:id/codex-realtime/calls/:callId/stop)
//  - packages/server/src/services/agentCodexRealtimeService.ts (authorization, rate limits, caller-only events)
//  - packages/web/src/features/agent/codexRealtimeCallClient.ts (the web client this mirrors)

/** slock `CODEX_REALTIME_CALL_MAX_MINUTES`: the agent's Computer ends a call after this long (`max_duration`). */
@RaftCoreInternalApi const val CODEX_REALTIME_CALL_MAX_MINUTES: Int = 60

/** slock `CODEX_REALTIME_SDP_MAX_CHARS`: the server refuses a longer offer (400). */
@RaftCoreInternalApi const val CODEX_REALTIME_SDP_MAX_CHARS: Int = 64 * 1024

/** web `ICE_GATHER_TIMEOUT_MS`: the offer is sent whole (no trickle) once gathering completes or after this. */
@RaftCoreInternalApi const val CODEX_REALTIME_ICE_GATHER_TIMEOUT_MS: Long = 2_000L

/**
 * slock `CODEX_REALTIME_START_RELAY_BUDGET_MS` (25 s): the start request is answered only once the agent's
 * Computer has the OpenAI answer. The app waits that long plus a margin for the round trip.
 */
@RaftCoreInternalApi const val CODEX_REALTIME_START_REQUEST_TIMEOUT_MS: Long = 40_000L

/**
 * Mobile only: a call whose media has not connected this long after the answer was applied ends as
 * [AgentVoiceCallProblem.ConnectFailed] (`connect_timeout`), so a network that cannot reach OpenAI never shows
 * a ticking call. The web has no such limit.
 */
@RaftCoreInternalApi const val CODEX_REALTIME_CONNECT_TIMEOUT_MS: Long = 15_000L

/** Why a call did not start or did not connect, as the call card says it (web `AgentVoiceCallProblem` + mobile). */
@RaftCoreInternalApi
enum class AgentVoiceCallProblem(val recoverable: Boolean) {
    /** 404: flag off, not owner/admin/creator, agent hidden, DM closed: one answer for all. */
    NotAllowed(recoverable = false),
    /** 409 `agent_offline`: the agent is not running (v0 never wakes it). */
    AgentOffline(recoverable = true),
    /** 409 `call_in_progress`, `auth_error`, `voice_call_unavailable`. */
    Unavailable(recoverable = true),
    /** 409 `unsupported_runtime`. */
    UnsupportedRuntime(recoverable = false),
    /** 429 `voice_rate_limited`. */
    RateLimited(recoverable = true),
    /** 409 `timed_out`, 400, 5xx, no answer, an unreadable answer. */
    Failed(recoverable = true),
    MicPermission(recoverable = true),
    MicBusy(recoverable = true),
    MicNone(recoverable = true),
    /** Mobile: the media never connected (ICE failed or [CODEX_REALTIME_CONNECT_TIMEOUT_MS]): this network can't reach the call. */
    ConnectFailed(recoverable = true),
    /** Mobile: a phone call or another app took the audio before the call was live. */
    Interrupted(recoverable = true),
}

/** slock `AgentCodexRealtimeCallStarted` (201), read strictly. */
@RaftCoreInternalApi
data class AgentCodexRealtimeCallStarted(
    val callId: String,
    /** The OpenAI WebRTC SDP answer. */
    val sdp: String,
    val realtimeSessionId: String?,
)

/** What `POST /agents/:id/codex-realtime/calls` came to. */
@RaftCoreInternalApi
sealed interface AgentCodexRealtimeStartOutcome {
    data class Started(val started: AgentCodexRealtimeCallStarted) : AgentCodexRealtimeStartOutcome

    data class Refused(
        val problem: AgentVoiceCallProblem,
        /** The server's `code` (`agent_offline`, `voice_rate_limited`, ...) or the HTTP status, for diagnostics. */
        val code: String? = null,
        val traceId: String? = null,
    ) : AgentCodexRealtimeStartOutcome
}

@Serializable
private data class AgentCodexRealtimeStartBodyDto(val sdp: String)

@Serializable
private data class AgentCodexRealtimeCallStartedDto(
    val callId: String? = null,
    val sdp: String? = null,
    val realtimeSessionId: String? = null,
)

@Serializable
private data class AgentCodexRealtimeRefusalDto(val code: String? = null)

private val agentCodexRealtimeJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** web `readStartedAnswer`: a non-empty `callId` and `sdp`, else null. */
@RaftCoreInternalApi
fun parseAgentCodexRealtimeCallStarted(bodyText: String?): AgentCodexRealtimeCallStarted? {
    val text = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val dto =
        runCatching { agentCodexRealtimeJson.decodeFromString(AgentCodexRealtimeCallStartedDto.serializer(), text) }
            .getOrNull() ?: return null
    val callId = dto.callId?.takeIf { it.isNotEmpty() } ?: return null
    val sdp = dto.sdp?.takeIf { it.isNotEmpty() } ?: return null
    return AgentCodexRealtimeCallStarted(callId = callId, sdp = sdp, realtimeSessionId = dto.realtimeSessionId)
}

/** The refusal `code` of an error body, or null. */
private fun refusalCodeOf(bodyText: String?): String? =
    bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching { agentCodexRealtimeJson.decodeFromString(AgentCodexRealtimeRefusalDto.serializer(), raw).code }
            .getOrNull()
    }?.takeIf { it.isNotBlank() }

/** web `codexRealtimeProblemOf`: a refused start as the call card says it. */
@RaftCoreInternalApi
fun agentCodexRealtimeProblemOf(statusCode: Int, code: String?): AgentVoiceCallProblem =
    when (statusCode) {
        404 -> AgentVoiceCallProblem.NotAllowed
        429 -> AgentVoiceCallProblem.RateLimited
        409 ->
            when (code) {
                "agent_offline" -> AgentVoiceCallProblem.AgentOffline
                "unsupported_runtime" -> AgentVoiceCallProblem.UnsupportedRuntime
                "call_in_progress", "auth_error", "voice_call_unavailable" -> AgentVoiceCallProblem.Unavailable
                "timed_out" -> AgentVoiceCallProblem.Failed
                else -> {
                    reportUnknownTypeDropped("agent_codex_realtime_start", "code", code, fallback = "failed")
                    AgentVoiceCallProblem.Failed
                }
            }
        else -> AgentVoiceCallProblem.Failed
    }

/** Starting and stopping a Codex Realtime call. Both are bound to the call's server, whatever server is shown. */
@RaftCoreInternalApi
interface AgentCodexRealtimeApi {
    suspend fun start(serverId: String, agentId: String, offerSdp: String): AgentCodexRealtimeStartOutcome

    /** `true` when the server took the stop (204); a 404 (already over, or not this caller's) is `false`. */
    suspend fun stop(serverId: String, agentId: String, callId: String): Boolean

    /**
     * Stops a call authenticated explicitly with [accessToken] (the prior account's verified token on
     * logout or account switch, slock #20382), never reading the ambient session store so a stop can
     * never go out as an incoming account.
     */
    suspend fun stopWithAccessToken(serverId: String, agentId: String, callId: String, accessToken: String): Boolean =
        stop(serverId, agentId, callId)
}

@RaftCoreInternalApi
class RaftAgentCodexRealtimeNetworkApi(
    private val networkClient: RaftNetworkClient,
) : AgentCodexRealtimeApi {
    override suspend fun start(serverId: String, agentId: String, offerSdp: String): AgentCodexRealtimeStartOutcome =
        try {
            val response =
                networkClient.requestWithPerAttemptTimeout(
                    priority = DataRequestPriority.Foreground,
                    path = "agents/${agentId.percentEncode()}/codex-realtime/calls",
                    perAttemptTimeoutMillis = CODEX_REALTIME_START_REQUEST_TIMEOUT_MS,
                    method = "POST",
                    serverIdOverride = ServerId(serverId),
                    bodyText =
                        agentCodexRealtimeJson.encodeToString(
                            AgentCodexRealtimeStartBodyDto.serializer(),
                            AgentCodexRealtimeStartBodyDto(sdp = offerSdp),
                        ),
                )
            if (response.isSuccessful) {
                parseAgentCodexRealtimeCallStarted(response.bodyText)
                    ?.let { AgentCodexRealtimeStartOutcome.Started(it) }
                    ?: AgentCodexRealtimeStartOutcome.Refused(
                        problem = AgentVoiceCallProblem.Failed,
                        code = "unreadable_answer",
                        traceId = response.traceId,
                    )
            } else {
                val code = refusalCodeOf(response.errorBodyText ?: response.bodyText)
                AgentCodexRealtimeStartOutcome.Refused(
                    problem = agentCodexRealtimeProblemOf(response.code, code),
                    code = code ?: "http_${response.code}",
                    traceId = response.traceId,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            AgentCodexRealtimeStartOutcome.Refused(problem = AgentVoiceCallProblem.Failed, code = "no_answer")
        }

    override suspend fun stop(serverId: String, agentId: String, callId: String): Boolean =
        try {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "agents/${agentId.percentEncode()}/codex-realtime/calls/${callId.percentEncode()}/stop",
                method = "POST",
                serverIdOverride = ServerId(serverId),
                bodyText = "{}",
            ).isSuccessful
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }

    override suspend fun stopWithAccessToken(
        serverId: String,
        agentId: String,
        callId: String,
        accessToken: String,
    ): Boolean {
        val token = accessToken.trim().takeIf { it.isNotEmpty() } ?: return false
        val baseUrl = networkClient.currentApiBaseUrl()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return false
        val path = "agents/${agentId.percentEncode()}/codex-realtime/calls/${callId.percentEncode()}/stop"
        return try {
            networkClient.requestRawAbsoluteUrl(
                priority = DataRequestPriority.Foreground,
                url = "$baseUrl/$path",
                method = "POST",
                headers =
                    mapOf(
                        "Authorization" to "Bearer $token",
                        "X-Server-Id" to serverId,
                        "Content-Type" to "application/json",
                        "Accept" to "application/json",
                    ),
                bodyText = "{}",
            ).isSuccessful
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Realtime: agent:codex_realtime:event
// ---------------------------------------------------------------------------------------------

@Serializable
@RaftCoreInternalApi
data class AgentCodexRealtimeEventWire(
    val agentId: String? = null,
    val callId: String? = null,
    val event: AgentCodexRealtimeSidebandWire? = null,
)

@Serializable
@RaftCoreInternalApi
data class AgentCodexRealtimeSidebandWire(
    val kind: String? = null,
    val role: String? = null,
    val delta: String? = null,
    val text: String? = null,
    val message: String? = null,
    val reason: String? = null,
)

/** A frame we can place (agent, call and a known `kind` with its fields), else null; an unknown kind is reported. */
@RaftCoreInternalApi
fun AgentCodexRealtimeEventWire.toAgentCodexRealtimeEventReceived(): AgentCodexRealtimeEventReceived? {
    val agent = agentId?.takeIf { it.isNotBlank() } ?: return null
    val call = callId?.takeIf { it.isNotBlank() } ?: return null
    val wire = event ?: return null
    val sideband: AgentCodexRealtimeSideband =
        when (wire.kind) {
            "transcript_delta" ->
                AgentCodexRealtimeSideband.TranscriptDelta(
                    role = wire.role ?: return null,
                    delta = wire.delta ?: return null,
                )
            "transcript_done" ->
                AgentCodexRealtimeSideband.TranscriptDone(
                    role = wire.role ?: return null,
                    text = wire.text ?: return null,
                )
            "error" -> AgentCodexRealtimeSideband.Error(message = wire.message.orEmpty())
            "closed" -> AgentCodexRealtimeSideband.Closed(reason = wire.reason?.takeIf { it.isNotBlank() })
            else -> {
                reportUnknownTypeDropped("realtime_agent_codex_realtime", "event.kind", wire.kind)
                return null
            }
        }
    return AgentCodexRealtimeEventReceived(agentId = agent, callId = call, event = sideband)
}

// ---------------------------------------------------------------------------------------------
// ICE servers (TURN), handed out by the server right before the offer (#proj-mobile:#611)
// ---------------------------------------------------------------------------------------------
// slock#18792 (`issueAgentCodexRealtimeIceServers`, slock staging 0866fae13, packages/shared/openapi/openapi.json):
// POST /api/agents/:id/codex-realtime/ice-servers, same auth and X-Server-Id as /calls, no request fields (`{}`, as
// the web sends), Cache-Control no-store. Credentials live 70 minutes.
// 200 `{ iceServers: [{ urls: string[], username?, credential? }], expiresAt: ISO | null }`; an empty list means
// direct. 409 `agent_offline` / `unsupported_runtime` and 429 `voice_rate_limited` (its own bucket) refuse the
// call exactly as /calls would, and /calls is not asked. 404, 5xx or no answer (network, timeout) fall back to
// direct, as the web does on any exception. Asked after the microphone is on, right before the peer connection is built (as the web does).

/** How long the ICE server request may take before the call goes on direct (the server's TURN fetch has 4 s). */
@RaftCoreInternalApi const val CODEX_REALTIME_ICE_SERVERS_REQUEST_TIMEOUT_MS: Long = 8_000L

/** web `ICE_GATHER_TIMEOUT_MS` with relay candidates to gather: TURN allocation takes longer (#proj-mobile:#611). */
@RaftCoreInternalApi const val CODEX_REALTIME_ICE_GATHER_TIMEOUT_WITH_TURN_MS: Long = 3_000L

/** One standard `RTCIceServer`. */
@RaftCoreInternalApi
data class CodexRealtimeIceServer(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null,
)

/** The ICE servers for one call and when their credentials stop working (null: no expiry). Empty = direct. */
@RaftCoreInternalApi
data class CodexRealtimeIceServers(
    val servers: List<CodexRealtimeIceServer>,
    val expiresAtEpochMs: Long? = null,
) {
    /** How long the offer waits for ICE gathering: longer when TURN relay candidates are gathered. */
    val gatherTimeoutMs: Long
        get() = if (servers.isEmpty()) CODEX_REALTIME_ICE_GATHER_TIMEOUT_MS else CODEX_REALTIME_ICE_GATHER_TIMEOUT_WITH_TURN_MS

    companion object {
        /** No ICE servers: the peer connection gets no `iceServers` at all, as the web does today. */
        val Direct: CodexRealtimeIceServers = CodexRealtimeIceServers(servers = emptyList())
    }
}

/** What asking for a call's ICE servers came to. */
@RaftCoreInternalApi
sealed interface CodexRealtimeIceServersOutcome {
    data class Servers(val servers: CodexRealtimeIceServers) : CodexRealtimeIceServersOutcome

    /** 409 / 429 (or another refusal): the call does not start, with the same problem /calls would give. */
    data class Refused(
        val problem: AgentVoiceCallProblem,
        val code: String,
        val retryAfterSeconds: Long? = null,
        val traceId: String? = null,
    ) : CodexRealtimeIceServersOutcome
}

/** Where a call's ICE servers come from, asked fresh right before the peer connection is built (no caching). */
@RaftCoreInternalApi
fun interface CodexRealtimeIceServerProvider {
    suspend fun iceServers(serverId: String, agentId: String): CodexRealtimeIceServersOutcome
}

/** Always direct (no TURN): tests, and any build without the endpoint. */
@RaftCoreInternalApi
val DirectCodexRealtimeIceServerProvider: CodexRealtimeIceServerProvider =
    CodexRealtimeIceServerProvider { _, _ -> CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct) }

@Serializable
private data class CodexRealtimeIceServerDto(
    val urls: JsonElement? = null,
    val username: String? = null,
    val credential: String? = null,
)

private fun JsonElement?.iceUrls(): List<String> =
    when (this) {
        is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.takeIf { url -> url.isString }?.content }
        is JsonPrimitive -> if (isString) listOf(content) else emptyList()
        else -> emptyList()
    }

@Serializable
private data class CodexRealtimeIceServersDto(
    val iceServers: List<CodexRealtimeIceServerDto>? = null,
    val expiresAt: String? = null,
)

/**
 * A 200 body, or null when unreadable. Entries without a url are left out (a single-string `urls`, which the
 * contract does not send, is read as one url, as the web does); `expiresAt` that does not parse is no expiry.
 */
@RaftCoreInternalApi
fun parseCodexRealtimeIceServers(bodyText: String?): CodexRealtimeIceServers? {
    val text = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val dto =
        runCatching { agentCodexRealtimeJson.decodeFromString(CodexRealtimeIceServersDto.serializer(), text) }
            .getOrNull() ?: return null
    val servers =
        dto.iceServers.orEmpty().mapNotNull { server ->
            val urls = server.urls.iceUrls().map { it.trim() }.filter { it.isNotEmpty() }
            if (urls.isEmpty()) {
                null
            } else {
                CodexRealtimeIceServer(
                    urls = urls,
                    username = server.username?.takeIf { it.isNotEmpty() },
                    credential = server.credential?.takeIf { it.isNotEmpty() },
                )
            }
        }
    val expiresAt = dto.expiresAt?.let { iso -> runCatching { Instant.parse(iso).toEpochMilliseconds() }.getOrNull() }
    return CodexRealtimeIceServers(servers = servers, expiresAtEpochMs = expiresAt)
}

/** `POST /agents/:id/codex-realtime/ice-servers` on the call's server. */
@RaftCoreInternalApi
class RaftCodexRealtimeIceServerNetworkProvider(
    private val networkClient: RaftNetworkClient,
    private val log: (String) -> Unit = {},
) : CodexRealtimeIceServerProvider {
    override suspend fun iceServers(serverId: String, agentId: String): CodexRealtimeIceServersOutcome {
        val direct = CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct)
        val response =
            try {
                networkClient.requestWithPerAttemptTimeout(
                    priority = DataRequestPriority.Foreground,
                    path = "agents/${agentId.percentEncode()}/codex-realtime/ice-servers",
                    perAttemptTimeoutMillis = CODEX_REALTIME_ICE_SERVERS_REQUEST_TIMEOUT_MS,
                    method = "POST",
                    serverIdOverride = ServerId(serverId),
                    bodyText = "{}",
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                log("agent_voice_call_ice_servers source=direct reason=no_answer")
                return direct
            }
        if (response.isSuccessful) {
            val parsed = parseCodexRealtimeIceServers(response.bodyText)
            if (parsed == null) {
                log("agent_voice_call_ice_servers source=direct reason=unreadable")
                return direct
            }
            return CodexRealtimeIceServersOutcome.Servers(parsed)
        }
        // 404 (an older server), 5xx (the server's TURN lookup broke), or no HTTP status (no answer): direct.
        if (response.code == 404 || response.code >= 500 || response.code !in 100..599) {
            log(
                "agent_voice_call_ice_servers source=direct reason=" +
                    if (response.code in 100..599) "http_${response.code}" else "no_answer"
            )
            return direct
        }
        val code = refusalCodeOf(response.errorBodyText ?: response.bodyText)
        val retryAfter =
            if (response.code == 429) {
                response.responseHeaders.entries
                    .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
                    ?.value?.firstOrNull()?.trim()?.toLongOrNull()
            } else {
                null
            }
        return CodexRealtimeIceServersOutcome.Refused(
            problem = agentCodexRealtimeProblemOf(response.code, code),
            code = code ?: "http_${response.code}",
            retryAfterSeconds = retryAfter,
            traceId = response.traceId,
        )
    }
}

/** Credentials this close to expiry are asked for again before the call uses them. */
@RaftCoreInternalApi const val CODEX_REALTIME_ICE_EXPIRY_MARGIN_MS: Long = 10_000L

/**
 * The ICE servers to use now: asked for, asked once more when they come (nearly) expired, and direct when the
 * provider fails or only gives expired credentials. A refusal is passed on: the call does not start.
 */
@RaftCoreInternalApi
suspend fun resolveCodexRealtimeIceServers(
    provider: CodexRealtimeIceServerProvider,
    serverId: String,
    agentId: String,
    nowEpochMillis: () -> Long,
    log: (String) -> Unit = {},
): CodexRealtimeIceServersOutcome {
    fun CodexRealtimeIceServers.usable(): Boolean =
        expiresAtEpochMs == null || expiresAtEpochMs > nowEpochMillis() + CODEX_REALTIME_ICE_EXPIRY_MARGIN_MS

    suspend fun ask(): CodexRealtimeIceServersOutcome? =
        try {
            provider.iceServers(serverId, agentId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        }

    val direct = CodexRealtimeIceServersOutcome.Servers(CodexRealtimeIceServers.Direct)
    repeat(2) {
        when (val outcome = ask()) {
            null -> {
                log("agent_voice_call_ice_servers source=direct reason=provider_failed")
                return direct
            }
            is CodexRealtimeIceServersOutcome.Refused -> return outcome
            is CodexRealtimeIceServersOutcome.Servers -> if (outcome.servers.usable()) return outcome
        }
    }
    log("agent_voice_call_ice_servers source=direct reason=expired")
    return direct
}

/** The only runtime that takes Codex Realtime calls (slock `agentVoiceCallEntry.ts`). */
@RaftCoreInternalApi const val CODEX_REALTIME_VOICE_RUNTIME: String = "codex"

/**
 * Whether an agent shows "Call" (slock `packages/web/src/features/agent/agentVoiceCallEntry.ts`), all of:
 * - [CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY] is on for the server, and this platform has a transport;
 * - the viewer is a member (not a guest) and may manage the agent: owner/admin, or the agent's creator
 *   ([canManageAgent]);
 * - the agent is not deleted, not App-managed, not stopped;
 * - it runs on a Computer that is not known to be offline and says it takes calls (`codexRealtimeVoice`);
 * - its runtime is Codex.
 * The server checks the same on `POST …/codex-realtime/calls`; a stale "yes" only costs a refused call.
 */
@RaftCoreInternalApi
fun codexRealtimeVoiceCallEntryEligibility(
    featureEnabled: Boolean,
    serverId: String?,
    serverRole: String?,
    canManageAgent: Boolean,
    agentId: String?,
    deletedAt: String?,
    managedByAppInstallId: String?,
    agentStatus: String?,
    machineId: String?,
    computerOffline: Boolean,
    computerTakesCalls: Boolean,
    agentRuntime: String?,
    transportSupported: Boolean = CodexRealtimeTransportRegistry.isSupported(),
): Boolean {
    if (!featureEnabled || !transportSupported) return false
    if (serverId.isNullOrBlank()) return false
    val role = serverRole?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (role.equals("guest", ignoreCase = true)) return false
    if (!canManageAgent) return false
    if (agentId.isNullOrBlank()) return false
    if (!deletedAt.isNullOrBlank()) return false
    if (!managedByAppInstallId.isNullOrBlank()) return false
    if (agentStatus?.trim()?.equals("stopped", ignoreCase = true) == true) return false
    if (machineId.isNullOrBlank() || computerOffline || !computerTakesCalls) return false
    return agentRuntime?.trim()?.equals(CODEX_REALTIME_VOICE_RUNTIME, ignoreCase = true) == true
}
