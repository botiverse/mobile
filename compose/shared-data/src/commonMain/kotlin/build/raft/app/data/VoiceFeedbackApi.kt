package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import build.raft.dictation.core.DictationCaptureProfile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Voice dictation outcome telemetry proxy API (`#wg-call:#7`, parity with `botiverse/slock#17246`).
// Authoritative contracts:
// - `botiverse/slock/packages/shared/src/voiceFeedback.ts`
// - `botiverse/slock/packages/server/src/routes/voiceDictation.ts` (`POST /api/voice/dictation/feedback`)
//
// Security & privacy invariants:
// 1. Mobile ALWAYS calls Raft's proxy routes (NEVER `holt-live` directly).
// 2. Clients NEVER supply `traceId` or `streamUrlSource` in feedback payloads (server-authoritative).
// 3. Fail-closed under `RAFT_PRIVACY_MODE`: submission is blocked locally whenever
//    `RaftTelemetryPrivacy.state.value != RaftPrivacyMode.Off` (both `Unknown` and `On`).
// 4. Only numeric `clientMetrics` are sent: never a rating, note or transcript sample (`botiverse/slock#19074`).

/** Relative API path for composer voice dictation feedback (`POST /api/voice/dictation/feedback`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_FEEDBACK_PATH: String = "voice/dictation/feedback"

/** Max character length of server-minted `sessionId` (`permit.jti`). */
@RaftCoreInternalApi
const val VOICE_FEEDBACK_SESSION_ID_MAX_CHARS: Int = 128

/** Max integer value accepted for `dictatedChars`, `sentChars`, `editDistance`. */
@RaftCoreInternalApi
const val VOICE_FEEDBACK_MAX_CLIENT_CHARS: Int = 100_000

/** Max integer value accepted for `clientConnectMs` and `clientFirstPartialMs`. */
@RaftCoreInternalApi
const val VOICE_FEEDBACK_MAX_CLIENT_LATENCY_MS: Int = 600_000

/** Closed client platform enum matching `VOICE_FEEDBACK_CLIENT_PLATFORMS` in `@botiverse/raft-shared`. */
@RaftCoreInternalApi
enum class VoiceFeedbackClientPlatform(val wire: String) {
    Web("web"),
    Desktop("desktop"),
    Mobile("mobile"),
}

/** Fallback `stream_url_source` trace value when server omits `streamUrlSource` or sends a malformed value (`#raft-feature-flag:#33`). */
@RaftCoreInternalApi
const val VOICE_STREAM_URL_SOURCE_UNKNOWN: String = "unknown"

private val VoiceStreamUrlSourcePattern = Regex("^[a-z0-9_]{1,32}$")

/**
 * Validates a server-issued `streamUrlSource` route label (`^[a-z0-9_]{1,32}$`, `#raft-feature-flag:#33`).
 * Clients do not maintain a closed allowlist of edge POP names: valid values pass through verbatim
 * to client traces, while missing or malformed values return `null` (never failing permit parsing
 * or WebSocket connection; trace serialization records [VOICE_STREAM_URL_SOURCE_UNKNOWN]).
 */
@RaftCoreInternalApi
fun sanitizeVoiceStreamUrlSource(raw: String?): String? =
    raw?.takeIf { VoiceStreamUrlSourcePattern.matches(it) }

/** Resolves the closed client platform value for this KMP host (`"desktop"` on Desktop Compose, `"mobile"` on Android/iOS). */
@RaftCoreInternalApi
fun currentVoiceFeedbackClientPlatform(
    os: String = runCatching(::featureFlagClientOs).getOrDefault("mobile"),
): VoiceFeedbackClientPlatform =
    if (os.trim().equals("desktop", ignoreCase = true)) {
        VoiceFeedbackClientPlatform.Desktop
    } else {
        VoiceFeedbackClientPlatform.Mobile
    }

/**
 * Fail-closed `RAFT_PRIVACY_MODE` check for voice feedback and implicit dictation outcome metrics
 * (`slock#17246`, matching `agentIssueReportAllowed` / web `privacyAllowsSend()`): allowed ONLY
 * when client config has explicitly answered [RaftPrivacyMode.Off] (blocked while `Unknown` or `On`).
 */
@RaftCoreInternalApi
fun voiceFeedbackAllowed(mode: RaftPrivacyMode = RaftTelemetryPrivacy.state.value): Boolean =
    mode == RaftPrivacyMode.Off

/**
 * Numeric-only, zero-text client outcome metrics for composer voice dictation
 * (`voiceDictationClientMetricsSchema` in `@botiverse/raft-shared`).
 */
@RaftCoreInternalApi
data class VoiceDictationClientMetrics(
    val dictatedChars: Int? = null,
    val sentChars: Int? = null,
    val editDistance: Int? = null,
    val editRatio: Double? = null,
    val sentAsIs: Boolean? = null,
    val abandoned: Boolean? = null,
    val reRecorded: Boolean? = null,
    val sentBeforeRefineDone: Boolean? = null,
    val clientConnectMs: Int? = null,
    val clientFirstPartialMs: Int? = null,
    val clientPlatform: VoiceFeedbackClientPlatform? = null,
    val usedFallback: Boolean? = null,
    /**
     * Actual active microphone capture profile (`"raw"` | `"voice_processing"`, `#wg-live:#93`).
     * Only populated when `dictation_voice_processing_v0` was enabled for the session so clients
     * talking to older strict-schema servers never send an unknown field while the flag is OFF.
     */
    val captureProfile: DictationCaptureProfile? = null,
)

/** Request payload for `POST /api/voice/dictation/feedback`. */
@RaftCoreInternalApi
data class VoiceDictationFeedbackRequest(
    val sessionId: String,
    val clientMetrics: VoiceDictationClientMetrics,
)

/**
 * Encodes `POST /api/voice/dictation/feedback` matching `voiceDictationFeedbackRequestSchema`
 * (`z.strictObject`). Returns `null` when `sessionId` is blank or oversized.
 *
 * Omits absent optional fields (never emitting `null` for non-nullable Zod fields) and never emits
 * `traceId` or `streamUrlSource`.
 */
@RaftCoreInternalApi
fun buildVoiceDictationFeedbackRequestBody(request: VoiceDictationFeedbackRequest): String? {
    val cleanSessionId = request.sessionId.trim()
    if (cleanSessionId.isEmpty() || cleanSessionId.length > VOICE_FEEDBACK_SESSION_ID_MAX_CHARS) return null
    val metrics = request.clientMetrics

    return buildJsonObject {
        put("sessionId", cleanSessionId)
        put(
            "clientMetrics",
            buildJsonObject {
                metrics.dictatedChars?.let { put("dictatedChars", it.coerceIn(0, VOICE_FEEDBACK_MAX_CLIENT_CHARS)) }
                metrics.sentChars?.let { put("sentChars", it.coerceIn(0, VOICE_FEEDBACK_MAX_CLIENT_CHARS)) }
                metrics.editDistance?.let { put("editDistance", it.coerceIn(0, VOICE_FEEDBACK_MAX_CLIENT_CHARS)) }
                metrics.editRatio?.takeIf(Double::isFinite)?.let { put("editRatio", it.coerceIn(0.0, 1.0)) }
                metrics.sentAsIs?.let { put("sentAsIs", it) }
                metrics.abandoned?.let { put("abandoned", it) }
                metrics.reRecorded?.let { put("reRecorded", it) }
                metrics.sentBeforeRefineDone?.let { put("sentBeforeRefineDone", it) }
                metrics.clientConnectMs?.let {
                    put("clientConnectMs", it.coerceIn(0, VOICE_FEEDBACK_MAX_CLIENT_LATENCY_MS))
                }
                metrics.clientFirstPartialMs?.let {
                    put("clientFirstPartialMs", it.coerceIn(0, VOICE_FEEDBACK_MAX_CLIENT_LATENCY_MS))
                }
                metrics.clientPlatform?.let { put("clientPlatform", it.wire) }
                metrics.usedFallback?.let { put("usedFallback", it) }
                metrics.captureProfile?.let { put("captureProfile", it.wire) }
            },
        )
    }.toString()
}

/** Network contract for Raft's voice dictation feedback proxy route. */
@RaftCoreInternalApi
interface VoiceFeedbackApi {
    /** Best-effort: a refused or failed report is dropped, never shown to the user or retried. */
    suspend fun submitDictationFeedback(
        serverId: String,
        request: VoiceDictationFeedbackRequest,
    )
}

/**
 * Shared `RaftNetworkClient` implementation for Raft's voice dictation feedback proxy route:
 * - `POST /api/voice/dictation/feedback`
 *
 * Enforces fail-closed `RAFT_PRIVACY_MODE` locally before touching the network, and always pins
 * `serverIdOverride = ServerId(serverId)` so `X-Server-Id` matches the originating session.
 */
@RaftCoreInternalApi
class RaftVoiceFeedbackNetworkApi(
    private val networkClient: RaftNetworkClient,
    private val privacyModeProvider: () -> RaftPrivacyMode = { RaftTelemetryPrivacy.state.value },
) : VoiceFeedbackApi {
    override suspend fun submitDictationFeedback(
        serverId: String,
        request: VoiceDictationFeedbackRequest,
    ) {
        if (!voiceFeedbackAllowed(privacyModeProvider())) return
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val bodyText = buildVoiceDictationFeedbackRequestBody(request) ?: return
        try {
            networkClient.request(
                priority = DataRequestPriority.Background,
                path = VOICE_DICTATION_FEEDBACK_PATH,
                method = "POST",
                serverIdOverride = ServerId(cleanServerId),
                bodyText = bodyText,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Telemetry must never interrupt the composer.
        }
    }
}
