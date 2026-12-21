package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.generated.VoiceDictationDisabledErrorDto
import build.raft.app.data.generated.VoiceDictationInvalidRequestErrorDto
import build.raft.app.data.generated.VoiceDictationPermitModeDto
import build.raft.app.data.generated.VoiceDictationPermitRequestDto
import build.raft.app.data.generated.VoiceDictationQuotaExceededV2ErrorDto
import build.raft.app.data.generated.VoiceDictationRateLimitedErrorDto
import build.raft.app.data.generated.VoiceDictationUnavailableErrorDto
import build.raft.app.data.generated.VoiceDictationV2PermitIssuedDto
import build.raft.app.model.ServerId
import build.raft.app.network.raftValidTraceIdOrNull
import build.raft.dictation.core.DICTATION_PROTOCOL_VERSION
import build.raft.dictation.core.DICTATION_RESUME_TOKEN_MAX_CHARS
import build.raft.dictation.core.isValidDictationPermitToken
import build.raft.dictation.core.isValidDictationStreamUrl
import build.raft.dictation.core.isValidDictationWssUrl
import build.raft.dictation.core.normalizeDictationLanguage
import build.raft.dictation.core.normalizeDictationSegmentLease
import build.raft.dictation.core.sanitizeDictationResumeSecrets
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

// Composer streaming voice dictation — thin-client protocol v2 HTTP permit API (`#wg-mobile-sync:#334`).
// Authoritative contract: `botiverse/slock/docs/contracts/voice-dictation-v2.md` (#17146 + #17149),
// `packages/shared/src/voiceDictation.ts`, `packages/server/src/routes/voiceDictation.ts`.
//
// Strictly v2 only: mobile never requests v1 permits, never renews permits every 30 s, and never
// reads or forwards v1 `context` or `ttlMs` fields.

/** Wire protocol version sent on `POST /api/voice/dictation/permits` and WS `start`. */
@RaftCoreInternalApi
const val VOICE_DICTATION_PROTOCOL_VERSION: Int = DICTATION_PROTOCOL_VERSION

/** Relative API path for minting a single-use dictation stream permit (`POST /api/voice/dictation/permits`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_PERMITS_PATH: String = "voice/dictation/permits"

/**
 * ISO-639-1 language hints accepted by `POST /api/voice/dictation/permits`
 * (mirrors `VOICE_DICTATION_LANGUAGES` in `@botiverse/raft-shared`; D7: Raft allowlist lives here
 * while `:dictation-core`'s [normalizeDictationLanguage] accepts any BCP-47 primary tag).
 */
@RaftCoreInternalApi
val VOICE_DICTATION_SUPPORTED_LANGUAGES: Set<String> =
    setOf("zh", "en", "ja", "ko", "es", "pt", "ru", "fr", "de")

private val VOICE_DICTATION_UUID_REGEX =
    Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

@OptIn(ExperimentalSerializationApi::class)
private val voiceDictationJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    explicitNulls = false
}

/**
 * Normalizes a BCP-47 or ISO-639-1 tag (e.g. `"zh-Hans-CN"`, `"en_US"`, `"JA"`) to the server's
 * strict [VOICE_DICTATION_SUPPORTED_LANGUAGES] allowlist, returning `null` when unsupported so the
 * client omits `language` instead of triggering `400 invalid_request`.
 */
@RaftCoreInternalApi
fun normalizeVoiceDictationLanguage(raw: String?): String? =
    normalizeDictationLanguage(raw)?.takeIf { it in VOICE_DICTATION_SUPPORTED_LANGUAGES }

/**
 * Validates and trims an optional conversation UUID for `channelId`, returning `null` when blank or
 * not a canonical UUID so the strict server schema never rejects it with `400 invalid_request`.
 */
@RaftCoreInternalApi
fun normalizeVoiceDictationChannelId(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return trimmed.takeIf { VOICE_DICTATION_UUID_REGEX.matches(it) }
}

/**
 * Validates a permit's `wss://` stream URL with the core check ([isValidDictationStreamUrl]). The app never
 * accepts plaintext `ws://`, not even on localhost (`allowInsecureLocalhost = false`).
 */
@RaftCoreInternalApi
fun isValidVoiceDictationStreamUrl(raw: String?): Boolean = isValidDictationStreamUrl(raw, allowInsecureLocalhost = false)

/**
 * Validates that [raw] is a strict `wss://` WebSocket URL (rejecting `ws://`, `http://`, `https://`),
 * used for server-provided `fallbackUrl` matching web `voiceDictationDirectPermit.ts` / `voiceDictationDirectTransport.ts`.
 */
@RaftCoreInternalApi
fun isValidVoiceDictationWssUrl(raw: String?): Boolean = isValidDictationWssUrl(raw)

/** Daily dictation quota snapshot returned by `POST /api/voice/dictation/permits` (`v: 2`). */
@RaftCoreInternalApi
data class VoiceDictationV2Quota(
    val usedSeconds: Int,
    val limitSeconds: Int,
    val remainingSeconds: Int,
    val resetsAtIso: String,
    val resetsAtEpochMs: Long? = null,
)

/** Parsed v2 dictation permit response (`201` / `200`). */
@RaftCoreInternalApi
data class VoiceDictationV2Permit(
    val permit: String,
    val url: String,
    val expiresAtIso: String,
    val expiresAtEpochMs: Long,
    val maxDurationSeconds: Int,
    val quota: VoiceDictationV2Quota,
    /** True when `holt-live` `DictationQuota` failed open under the 180 s cap (`quota_degraded: true`). */
    val quotaDegraded: Boolean = false,
    /** Server-authoritative dictation session ID (`permit.jti`) for feedback correlation (`slock#17246`). */
    val sessionId: String? = null,
    /** Server-generated 32-hex W3C trace ID forwarded via `?tp=` on `/v1/stream` (`slock#17246`). */
    val traceId: String? = null,
    /** Server-issued stream route label validated against `^[a-z0-9_]{1,32}$` (`#raft-feature-flag:#33`); null when omitted or malformed. */
    val streamUrlSource: String? = null,
    /**
     * Present when [url] is routed via `accel`: baseline (`direct`) `wss://` WebSocket URL
     * reserved for pre-ready switchover (`slock#17414`, `slock#17593`). Validated at the
     * trust boundary; invalid or non-`wss://` values fail soft to `null`.
     */
    val fallbackUrl: String? = null,
    /** Normalized, clamped session timing and quota-warning policy (`slock#17593` / `#17604`). */
    val clientPolicy: ResolvedVoiceDictationClientPolicy =
        resolveVoiceDictationClientPolicy(dto = null, hasFallbackUrl = isValidVoiceDictationWssUrl(fallbackUrl)),
    /** True ONLY when a dictation v3 reusable 1-hour WebSocket token was minted (`slock#18437`). */
    val reusable: Boolean = false,
    /** Token lifetime in ms (present on reusable v3 permits, e.g. `3600000`). */
    val ttlMs: Long? = null,
) {
    /** Never expose raw permit tokens in string representations or logs. */
    override fun toString(): String =
        "VoiceDictationV2Permit(reusable=$reusable, expiresAtEpochMs=$expiresAtEpochMs, maxDurationSeconds=$maxDurationSeconds, streamUrlSource=$streamUrlSource)"
}

/** Typed refusals and transport/contract failures for `POST /api/voice/dictation/permits` (`v: 2`). */
@RaftCoreInternalApi
sealed interface VoiceDictationV2PermitFailure {
    val traceId: String?
    val serverMessage: String?

    /** `404 voice_dictation_disabled` (`voice_dictation_v1` off or guest caller). */
    data class Disabled(
        override val traceId: String? = null,
        override val serverMessage: String? = null,
    ) : VoiceDictationV2PermitFailure

    /** `429 dictation_rate_limited` (short-window burst guard exceeded). */
    data class RateLimited(
        val retryAfterSeconds: Int? = null,
        override val traceId: String? = null,
        override val serverMessage: String? = null,
    ) : VoiceDictationV2PermitFailure

    /** `429 dictation_quota_exceeded` (per-server daily UTC allowance exhausted). */
    data class QuotaExceeded(
        val usedSeconds: Int? = null,
        val limitSeconds: Int? = null,
        val resetsAtIso: String? = null,
        val retryAfterSeconds: Int? = null,
        override val traceId: String? = null,
        override val serverMessage: String? = null,
    ) : VoiceDictationV2PermitFailure

    /** `503 voice_dictation_unavailable` (server unconfigured or `holt-live` v2 unavailable). */
    data class Unavailable(
        override val traceId: String? = null,
        override val serverMessage: String? = null,
    ) : VoiceDictationV2PermitFailure

    /** `400 invalid_request` (strict request validation failure). */
    data class InvalidRequest(
        override val traceId: String? = null,
        override val serverMessage: String? = null,
    ) : VoiceDictationV2PermitFailure

    /** Unexpected HTTP status, malformed response body (fail-closed), or transport error. */
    data class Failed(
        val statusCode: Int? = null,
        val code: String? = null,
        override val traceId: String? = null,
        override val serverMessage: String? = null,
    ) : VoiceDictationV2PermitFailure
}

/** Default negative-cache TTL for servers that reject caller-context permit fields with HTTP 400 (5 minutes). */
@RaftCoreInternalApi
const val VOICE_DICTATION_CALLER_CONTEXT_FALLBACK_TTL_MS: Long = 300_000L

/** Result of requesting a v2 dictation permit. */
@RaftCoreInternalApi
sealed interface VoiceDictationV2PermitOutcome {
    data class Issued(
        val permit: VoiceDictationV2Permit,
        val traceId: String? = null,
        val usedCallerContextFallback: Boolean = false,
    ) : VoiceDictationV2PermitOutcome

    data class Refused(
        val failure: VoiceDictationV2PermitFailure,
    ) : VoiceDictationV2PermitOutcome
}

/**
 * Returns `true` when [draftBefore], [draftAfter], or [contactHints] carries at least one
 * non-empty normalized caller-context value to attach to an initial
 * `POST /api/voice/dictation/permits` request.
 */
@RaftCoreInternalApi
fun hasVoiceDictationPermitCallerContext(
    draftBefore: String? = null,
    draftAfter: String? = null,
    contactHints: List<String>? = null,
): Boolean =
    normalizeVoiceDictationDraftBefore(draftBefore) != null ||
        normalizeVoiceDictationDraftAfter(draftAfter) != null ||
        normalizeVoiceDictationContactHints(contactHints) != null

/**
 * Encodes the strict JSON body for `POST /api/voice/dictation/permits`:
 * `{ "v": 2, "language"?: <iso639-1>, "channelId"?: <uuid>, "draftBefore"?: <string>, "draftAfter"?: <string>, "contactHints"?: [<string>, ...], "mode"?: "http", "supersedesSessionId"?: <jti|lease>, "resumeToken"?: <hrt1...> }`.
 * Omits `draftBefore` / `draftAfter` when null/blank, omits `contactHints` when null/empty, emits
 * `supersedesSessionId` only for `mode: "http"` when it is a well-formed session ID or segment lease,
 * and emits `resumeToken` (1..2048 chars, never logged) ONLY for single-use `v: 2` WS permits.
 */
@RaftCoreInternalApi
fun buildVoiceDictationV2PermitRequestBody(
    language: String? = null,
    channelId: String? = null,
    draftBefore: String? = null,
    draftAfter: String? = null,
    contactHints: List<String>? = null,
    mode: VoiceDictationPermitModeDto? = null,
    supersedesSessionId: String? = null,
    reusable: Boolean = false,
    resumeToken: String? = null,
): String {
    if (reusable && mode != VoiceDictationPermitModeDto.Http) {
        // Strict dictation v3 reusable payload (`slock#18437`): MUST omit channelId, language,
        // draftBefore, draftAfter, contactHints, resumeToken, and mode (per-utterance context travels on `start`).
        val payload =
            JsonObject(
                mapOf(
                    "v" to JsonPrimitive(VOICE_DICTATION_PROTOCOL_VERSION.toLong()),
                    "reusable" to JsonPrimitive(true),
                ),
            )
        return voiceDictationJson.encodeToString(JsonObject.serializer(), payload)
    }
    val validResumeToken =
        if (mode != VoiceDictationPermitModeDto.Http && !reusable) {
            resumeToken?.takeIf { it.isNotEmpty() && it.length <= DICTATION_RESUME_TOKEN_MAX_CHARS }
        } else {
            null
        }
    val dtoObj =
        voiceDictationJson.encodeToJsonElement(
            VoiceDictationPermitRequestDto.serializer(),
            VoiceDictationPermitRequestDto(
                channelId = normalizeVoiceDictationChannelId(channelId),
                contactHints = normalizeVoiceDictationContactHints(contactHints),
                draftAfter = normalizeVoiceDictationDraftAfter(draftAfter),
                draftBefore = normalizeVoiceDictationDraftBefore(draftBefore),
                language = normalizeVoiceDictationLanguage(language),
                v = VOICE_DICTATION_PROTOCOL_VERSION.toLong(),
                mode = mode?.takeIf { it != VoiceDictationPermitModeDto.Unknown },
                resumeToken = validResumeToken,
            ),
        ).jsonObject
    val validSupersedes =
        if (mode == VoiceDictationPermitModeDto.Http) {
            normalizeDictationSegmentLease(supersedesSessionId)
        } else {
            null
        }
    val payload =
        if (validSupersedes != null) {
            JsonObject(dtoObj + ("supersedesSessionId" to JsonPrimitive(validSupersedes)))
        } else {
            dtoObj
        }
    return voiceDictationJson.encodeToString(JsonObject.serializer(), payload)
}

/**
 * Strictly parses a v2 permit response (`201` / `200`) via OpenAPI-generated [VoiceDictationV2PermitIssuedDto],
 * failing closed (`null`) if `permit` is empty or contains whitespace or control characters, `url` is not a
 * valid `wss://` URL ([isValidVoiceDictationStreamUrl]; `https://…/v1/dictate` for `mode: "http"`,
 * [isValidVoiceDictationHttpUrl]), `expiresAt` is not valid ISO-8601, `maxDurationSeconds <= 0`, or `quota`
 * is missing/invalid.
 * Unknown top-level, `quota`, and `clientPolicy` keys are ignored under `ignoreUnknownKeys = true`.
 */
@RaftCoreInternalApi
fun parseVoiceDictationV2Permit(
    bodyText: String,
    mode: VoiceDictationPermitModeDto = VoiceDictationPermitModeDto.Ws,
    requireReusable: Boolean = false,
): VoiceDictationV2Permit? {
    val httpMode = mode == VoiceDictationPermitModeDto.Http
    val root = runCatching { voiceDictationJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val reusable = root.strictBoolean("reusable") == true
    if (requireReusable && (!reusable || httpMode)) return null
    val ttlMs = root.strictLong("ttlMs")?.takeIf { it > 0L }
    // Fail-soft on optional tracking/policy metadata with wrong JSON types (e.g. non-string `fallbackUrl`
    // or `streamUrlSource`) while keeping strict DTO validation on all required permit/quota fields.
    val sanitizedRoot =
        JsonObject(
            root.filterNot { (key, value) ->
                when (key) {
                    "sessionId", "traceId", "streamUrlSource", "fallbackUrl" ->
                        !(value is JsonPrimitive && value.isString)
                    else -> false
                }
            },
        )
    val dto =
        runCatching { voiceDictationJson.decodeFromJsonElement(VoiceDictationV2PermitIssuedDto.serializer(), sanitizedRoot) }
            .getOrNull() ?: return null

    val permit = dto.permit.takeIf(::isValidDictationPermitToken) ?: return null
    // `mode: "http"` permits point at `https://.../v1/dictate`; WebSocket permits at `wss://.../v1/stream`.
    val url =
        dto.url.takeIf { if (httpMode) isValidVoiceDictationHttpUrl(it) else isValidVoiceDictationStreamUrl(it) } ?: return null
    val expiresAtIso = dto.expiresAt.takeIf { it.isNotBlank() } ?: return null
    val expiresAtEpochMs = runCatching { Instant.parse(expiresAtIso).toEpochMilliseconds() }.getOrNull() ?: return null
    val maxDurationSeconds = dto.maxDurationSeconds.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt() ?: return null

    val usedSeconds = dto.quota.usedSeconds.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt() ?: return null
    val limitSeconds = dto.quota.limitSeconds.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt() ?: return null
    val remainingSeconds = dto.quota.remainingSeconds.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt() ?: return null
    val resetsAtIso = dto.quota.resetsAt.takeIf { it.isNotBlank() } ?: return null
    val resetsAtEpochMs = runCatching { Instant.parse(resetsAtIso).toEpochMilliseconds() }.getOrNull()

    // Legacy fail-open flag (`quota_degraded`, #17149) omitted from OpenAPI v2 schema; still read for older servers.
    val quotaDegraded =
        root.strictBoolean("quota_degraded")
            ?: root.strictBoolean("quotaDegraded")
            ?: false

    // Optional feedback, trace-stitching, accel fallback, and clientPolicy metadata.
    val sessionId =
        dto.sessionId
            ?.takeIf { it.isNotBlank() && it.length <= VOICE_FEEDBACK_SESSION_ID_MAX_CHARS }
    val traceId = raftValidTraceIdOrNull(dto.traceId)
    val streamUrlSource = sanitizeVoiceStreamUrlSource(dto.streamUrlSource)
    val fallbackUrl =
        dto.fallbackUrl?.takeIf {
            if (httpMode) isValidVoiceDictationHttpUrl(it) else isValidVoiceDictationWssUrl(it)
        }
    val reusablePermitPolicy =
        dto.clientPolicy?.reusablePermit ?: (root["clientPolicy"] as? JsonObject)?.strictBoolean("reusablePermit")
    val streamResumePolicy =
        dto.clientPolicy?.streamResume ?: (root["clientPolicy"] as? JsonObject)?.strictBoolean("streamResume")
    val clientPolicy =
        resolveVoiceDictationClientPolicy(
            dto = dto.clientPolicy,
            hasFallbackUrl = fallbackUrl != null,
            reusablePermit = reusablePermitPolicy,
            streamResume = streamResumePolicy,
        )

    return VoiceDictationV2Permit(
        permit = permit,
        url = url,
        expiresAtIso = expiresAtIso,
        expiresAtEpochMs = expiresAtEpochMs,
        maxDurationSeconds = maxDurationSeconds,
        quota =
            VoiceDictationV2Quota(
                usedSeconds = usedSeconds,
                limitSeconds = limitSeconds,
                remainingSeconds = remainingSeconds,
                resetsAtIso = resetsAtIso,
                resetsAtEpochMs = resetsAtEpochMs,
            ),
        quotaDegraded = quotaDegraded,
        sessionId = sessionId,
        traceId = traceId,
        streamUrlSource = streamUrlSource,
        fallbackUrl = fallbackUrl,
        clientPolicy = clientPolicy,
        reusable = reusable,
        ttlMs = ttlMs,
    )
}

/** Parses a non-2xx response from `POST /api/voice/dictation/permits` into a typed failure. */
@RaftCoreInternalApi
fun parseVoiceDictationV2PermitRefusal(response: HomeNetworkResponse): VoiceDictationV2PermitFailure {
    val traceId = response.traceId
    val rawBody = response.errorBodyText?.takeIf { it.isNotBlank() } ?: response.bodyText
    val root =
        rawBody
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { voiceDictationJson.parseToJsonElement(it) }.getOrNull() as? JsonObject }

    val code =
        looseRefusalCode(
            code = root?.strictString("code"),
            errorCode = root?.strictString("errorCode"),
            error = root?.strictString("error"),
        )?.lowercase()
    fun sanitizedRefusalMessage(raw: String?): String? =
        sanitizeDictationResumeSecrets(usableServerRefusalMessage(raw))

    val rawServerMessage = sanitizedRefusalMessage(root?.strictString("error"))

    val bodyRetryAfter = root?.strictInt("retryAfterSeconds")?.takeIf { it > 0 }
    val headerRetryAfter =
        response.retryAfterHeaderSeconds()
            ?.takeIf { it > 0L }
            ?.coerceAtMost(Int.MAX_VALUE.toLong())
            ?.toInt()
    val fallbackRetryAfterSeconds = bodyRetryAfter ?: headerRetryAfter

    val details = root?.get("details") as? JsonObject

    return when {
        code == VOICE_DICTATION_REUSABLE_DISABLED_CODE ->
            VoiceDictationV2PermitFailure.Failed(
                statusCode = response.code,
                code = VOICE_DICTATION_REUSABLE_DISABLED_CODE,
                traceId = traceId,
                serverMessage = rawServerMessage,
            )

        code == "voice_dictation_disabled" ||
            (response.code == 404 && (code == null || code == "unsupported_capability")) -> {
            val dto =
                root?.let {
                    runCatching { voiceDictationJson.decodeFromJsonElement(VoiceDictationDisabledErrorDto.serializer(), it) }.getOrNull()
                }
            VoiceDictationV2PermitFailure.Disabled(
                traceId = traceId,
                serverMessage = sanitizedRefusalMessage(dto?.error) ?: rawServerMessage,
            )
        }

        code == "dictation_quota_exceeded" -> {
            val dto =
                root?.let {
                    runCatching { voiceDictationJson.decodeFromJsonElement(VoiceDictationQuotaExceededV2ErrorDto.serializer(), it) }.getOrNull()
                }
            VoiceDictationV2PermitFailure.QuotaExceeded(
                usedSeconds =
                    dto?.details?.usedSeconds?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
                        ?: (details?.strictInt("usedSeconds") ?: details?.strictInt("used_seconds"))?.takeIf { it >= 0 },
                limitSeconds =
                    dto?.details?.limitSeconds?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
                        ?: (details?.strictInt("limitSeconds") ?: details?.strictInt("limit_seconds"))?.takeIf { it > 0 },
                resetsAtIso =
                    dto?.details?.resetsAt?.trim()?.takeIf { it.isNotEmpty() }
                        ?: (details?.strictString("resetsAt") ?: details?.strictString("resets_at"))
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() },
                retryAfterSeconds =
                    dto?.retryAfterSeconds?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
                        ?: fallbackRetryAfterSeconds,
                traceId = traceId,
                serverMessage = sanitizedRefusalMessage(dto?.error) ?: rawServerMessage,
            )
        }

        code == "dictation_rate_limited" || response.code == 429 -> {
            val dto =
                root?.let {
                    runCatching { voiceDictationJson.decodeFromJsonElement(VoiceDictationRateLimitedErrorDto.serializer(), it) }.getOrNull()
                }
            VoiceDictationV2PermitFailure.RateLimited(
                retryAfterSeconds =
                    dto?.retryAfterSeconds?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
                        ?: fallbackRetryAfterSeconds,
                traceId = traceId,
                serverMessage = sanitizedRefusalMessage(dto?.error) ?: rawServerMessage,
            )
        }

        code == "voice_dictation_unavailable" || response.code == 503 -> {
            val dto =
                root?.let {
                    runCatching { voiceDictationJson.decodeFromJsonElement(VoiceDictationUnavailableErrorDto.serializer(), it) }.getOrNull()
                }
            VoiceDictationV2PermitFailure.Unavailable(
                traceId = traceId,
                serverMessage = sanitizedRefusalMessage(dto?.error) ?: rawServerMessage,
            )
        }

        code == "invalid_request" || response.code == 400 -> {
            val dto =
                root?.let {
                    runCatching { voiceDictationJson.decodeFromJsonElement(VoiceDictationInvalidRequestErrorDto.serializer(), it) }.getOrNull()
                }
            VoiceDictationV2PermitFailure.InvalidRequest(
                traceId = traceId,
                serverMessage = sanitizedRefusalMessage(dto?.error) ?: rawServerMessage,
            )
        }

        else ->
            VoiceDictationV2PermitFailure.Failed(
                statusCode = response.code,
                code = code,
                traceId = traceId,
                serverMessage = rawServerMessage,
            )
    }
}

/** Network contract for minting thin-client v2 voice dictation permits. */
@RaftCoreInternalApi
interface VoiceDictationV2PermitApi {
    suspend fun requestPermit(
        serverId: String,
        language: String? = null,
        channelId: String? = null,
    ): VoiceDictationV2PermitOutcome

    /**
     * Initial-session permit request carrying optional normalized read-only [draftBefore] and
     * server-scoped [contactHints] (`#wg-call:#10`). Defaults to delegating to the 3-arg overload
     * so legacy fakes/implementations stay source-compatible without overload ambiguity.
     */
    suspend fun requestPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        draftBefore: String?,
        contactHints: List<String>?,
    ): VoiceDictationV2PermitOutcome =
        requestPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
        )

    /**
     * Initial-session permit request carrying optional normalized read-only [draftBefore],
     * read-only [draftAfter] (`#wg-live:#21`), and server-scoped [contactHints] (`#wg-call:#10`).
     * Defaults to delegating to the 5-arg overload so legacy fakes/implementations stay
     * source-compatible without overload ambiguity.
     */
    suspend fun requestPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        draftBefore: String?,
        draftAfter: String?,
        contactHints: List<String>?,
    ): VoiceDictationV2PermitOutcome =
        requestPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
            draftBefore = draftBefore,
            contactHints = contactHints,
        )

    /**
     * Single-use `v: 2` WS permit request carrying optional opaque `hrt1.` [resumeToken] for
     * mid-stream disconnect-resume (`#wg-live:#85`). [resumeToken] MUST NEVER be logged.
     * Defaults to delegating to the 6-arg overload so legacy fakes stay source-compatible.
     */
    suspend fun requestPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        draftBefore: String?,
        draftAfter: String?,
        contactHints: List<String>?,
        resumeToken: String?,
    ): VoiceDictationV2PermitOutcome =
        requestPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
            draftBefore = draftBefore,
            draftAfter = draftAfter,
            contactHints = contactHints,
        )

    /**
     * Mints a single-use `v: 2, mode: "http"` permit for the whole-utterance `POST /v1/dictate`
     * fallback (`#wg-live:#42`). The issued permit's `url` is the upload URL; it is never built locally.
     * Defaults to the `voice_dictation_http_fallback_disabled` refusal so implementations without HTTP
     * fallback never upload.
     */
    suspend fun requestHttpFallbackPermit(
        serverId: String,
        language: String?,
        channelId: String?,
    ): VoiceDictationV2PermitOutcome =
        VoiceDictationV2PermitOutcome.Refused(
            VoiceDictationV2PermitFailure.Failed(statusCode = 404, code = VOICE_DICTATION_HTTP_FALLBACK_DISABLED_CODE),
        )

    /**
     * Mints a single-use `v: 2, mode: "http"` permit carrying optional [supersedesSessionId] for
     * quota deduplication when replacing an interrupted WebSocket session. Defaults to delegating
     * to the 3-arg overload so legacy fakes/implementations stay source-compatible.
     */
    suspend fun requestHttpFallbackPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        supersedesSessionId: String?,
    ): VoiceDictationV2PermitOutcome =
        requestHttpFallbackPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
        )

    /**
     * Mints a dictation v3 reusable 1-hour WebSocket token (`{ v: 2, reusable: true }`, `#wg-live:#62`).
     * Defaults to the `voice_dictation_reusable_disabled` refusal so legacy test fakes fall back cleanly
     * to single-use `v: 2` permits.
     */
    suspend fun requestReusablePermit(serverId: String): VoiceDictationV2PermitOutcome =
        VoiceDictationV2PermitOutcome.Refused(
            VoiceDictationV2PermitFailure.Failed(statusCode = 404, code = VOICE_DICTATION_REUSABLE_DISABLED_CODE),
        )
}

/** `404` refusal code when `dictation_http_fallback_v0` is off: give up the upload only, keep dictation. */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_FALLBACK_DISABLED_CODE: String = "voice_dictation_http_fallback_disabled"

/** `404` refusal code when the server has reusable permits turned off: fall back smoothly to single-use v2 permits. */
@RaftCoreInternalApi
const val VOICE_DICTATION_REUSABLE_DISABLED_CODE: String = "voice_dictation_reusable_disabled"

/** True when [failure] is the `404 voice_dictation_http_fallback_disabled` refusal. */
@RaftCoreInternalApi
fun isVoiceDictationHttpFallbackDisabled(failure: VoiceDictationV2PermitFailure): Boolean =
    failure is VoiceDictationV2PermitFailure.Failed && failure.code == VOICE_DICTATION_HTTP_FALLBACK_DISABLED_CODE

/** True when [failure] is the `404 voice_dictation_reusable_disabled` refusal. */
@RaftCoreInternalApi
fun isVoiceDictationReusableDisabled(failure: VoiceDictationV2PermitFailure): Boolean =
    failure is VoiceDictationV2PermitFailure.Failed && failure.code == VOICE_DICTATION_REUSABLE_DISABLED_CODE

/** True when [failure] reflects a client/transport network error rather than an HTTP server refusal. */
@RaftCoreInternalApi
fun VoiceDictationV2PermitFailure.isNetworkFailure(): Boolean =
    this is VoiceDictationV2PermitFailure.Failed &&
        (code == "voice_dictation_network_error" || statusCode == 0)

/**
 * Bounded, thread-safe short-TTL negative cache remembering server scopes whose strict permit
 * schema recently returned HTTP `400` (`invalid_request`) when caller-context fields
 * (`draftBefore`/`draftAfter`/`contactHints`) were sent, then succeeded on the stripped retry.
 *
 * Process-scoped by default ([Process]) because [RaftVoiceDictationV2PermitApi] is recreated per
 * composer screen; entries expire after [VOICE_DICTATION_CALLER_CONTEXT_FALLBACK_TTL_MS] (5 min)
 * so backend upgrades auto-heal without app restart.
 */
@RaftCoreInternalApi
class VoiceDictationCallerContextFallbackCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private data class ScopeKey(
        val environmentKey: String,
        val serverId: String,
    )

    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<ScopeKey, Long>()

    fun isActive(
        environmentKey: String,
        serverId: String,
        nowMs: Long,
    ): Boolean =
        synchronized(lock) {
            val key = ScopeKey(environmentKey = environmentKey, serverId = serverId)
            val expiresAt = entries[key] ?: return false
            if (nowMs >= expiresAt) {
                entries.remove(key)
                false
            } else {
                true
            }
        }

    fun recordFallback(
        environmentKey: String,
        serverId: String,
        nowMs: Long,
        ttlMs: Long,
    ) {
        synchronized(lock) {
            val key = ScopeKey(environmentKey = environmentKey, serverId = serverId)
            if (ttlMs <= 0L) {
                entries.remove(key)
                return
            }
            val expiredKeys = entries.entries.filter { it.value <= nowMs }.map { it.key }
            for (expiredKey in expiredKeys) {
                entries.remove(expiredKey)
            }
            entries.remove(key)
            val limit = maxEntries.coerceAtLeast(1)
            while (entries.size >= limit) {
                val oldest = entries.keys.firstOrNull() ?: break
                entries.remove(oldest)
            }
            val expiresAt =
                if (nowMs > 0L && Long.MAX_VALUE - nowMs < ttlMs) {
                    Long.MAX_VALUE
                } else {
                    nowMs + ttlMs
                }
            entries[key] = expiresAt
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 32

        val Process: VoiceDictationCallerContextFallbackCache = VoiceDictationCallerContextFallbackCache()

        fun clear() {
            Process.clear()
        }
    }
}

/**
 * Shared `RaftNetworkClient` implementation for `POST /api/voice/dictation/permits` (`v: 2`).
 * Always passes `serverIdOverride = ServerId(serverId)` so `X-Server-Id` stays bound to the
 * dictation session's server even across concurrent server switches.
 *
 * Rollback compatibility (`#wg-call:#10`, `#wg-live:#21`): if an initial request carrying
 * `draftBefore`, `draftAfter`, and/or `contactHints` receives HTTP `400` (`invalid_request`) from
 * an older/rolled-back server whose strict permit schema does not yet accept those keys, silently
 * retries ONCE without them and records the `(environment, serverId)` scope in [fallbackCache] for
 * [fallbackTtlMs] (default 5 minutes) so subsequent dictation taps skip the wasted 400 RTT.
 */
@RaftCoreInternalApi
class RaftVoiceDictationV2PermitApi(
    private val networkClient: RaftNetworkClient,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val fallbackCache: VoiceDictationCallerContextFallbackCache = VoiceDictationCallerContextFallbackCache.Process,
    private val fallbackTtlMs: Long = VOICE_DICTATION_CALLER_CONTEXT_FALLBACK_TTL_MS,
) : VoiceDictationV2PermitApi {
    override suspend fun requestPermit(
        serverId: String,
        language: String?,
        channelId: String?,
    ): VoiceDictationV2PermitOutcome =
        requestPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
            draftBefore = null,
            draftAfter = null,
            contactHints = null,
        )

    override suspend fun requestPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        draftBefore: String?,
        contactHints: List<String>?,
    ): VoiceDictationV2PermitOutcome =
        requestPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
            draftBefore = draftBefore,
            draftAfter = null,
            contactHints = contactHints,
        )

    override suspend fun requestPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        draftBefore: String?,
        draftAfter: String?,
        contactHints: List<String>?,
    ): VoiceDictationV2PermitOutcome =
        requestPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
            draftBefore = draftBefore,
            draftAfter = draftAfter,
            contactHints = contactHints,
            resumeToken = null,
        )

    override suspend fun requestPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        draftBefore: String?,
        draftAfter: String?,
        contactHints: List<String>?,
        resumeToken: String?,
    ): VoiceDictationV2PermitOutcome {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) {
            return VoiceDictationV2PermitOutcome.Refused(
                VoiceDictationV2PermitFailure.InvalidRequest(),
            )
        }
        val validResumeToken =
            resumeToken?.takeIf { it.isNotEmpty() && it.length <= DICTATION_RESUME_TOKEN_MAX_CHARS }
        val normalizedDraftBefore = normalizeVoiceDictationDraftBefore(draftBefore)
        val normalizedDraftAfter = normalizeVoiceDictationDraftAfter(draftAfter)
        val normalizedContactHints = normalizeVoiceDictationContactHints(contactHints)
        val hasCallerContext =
            normalizedDraftBefore != null ||
                normalizedDraftAfter != null ||
                normalizedContactHints != null
        val environmentKey =
            networkClient.currentApiBaseUrl()?.normalizedEnvironmentId()?.lowercase().orEmpty()

        if (hasCallerContext && fallbackCache.isActive(environmentKey, cleanServerId, nowMillis())) {
            val compatOutcome =
                executePermitRequest(
                    serverId = cleanServerId,
                    bodyText =
                        buildVoiceDictationV2PermitRequestBody(
                            language = language,
                            channelId = channelId,
                            resumeToken = validResumeToken,
                        ),
                )
            return when (compatOutcome) {
                is VoiceDictationV2PermitOutcome.Issued ->
                    compatOutcome.copy(usedCallerContextFallback = true)
                is VoiceDictationV2PermitOutcome.Refused -> compatOutcome
            }
        }

        val initialOutcome =
            executePermitRequest(
                serverId = cleanServerId,
                bodyText =
                    buildVoiceDictationV2PermitRequestBody(
                        language = language,
                        channelId = channelId,
                        draftBefore = normalizedDraftBefore,
                        draftAfter = normalizedDraftAfter,
                        contactHints = normalizedContactHints,
                        resumeToken = validResumeToken,
                    ),
            )
        if (
            hasCallerContext &&
            initialOutcome is VoiceDictationV2PermitOutcome.Refused &&
            initialOutcome.failure is VoiceDictationV2PermitFailure.InvalidRequest
        ) {
            val fallbackOutcome =
                executePermitRequest(
                    serverId = cleanServerId,
                    bodyText =
                        buildVoiceDictationV2PermitRequestBody(
                            language = language,
                            channelId = channelId,
                            resumeToken = validResumeToken,
                        ),
                )
            if (fallbackOutcome is VoiceDictationV2PermitOutcome.Issued) {
                fallbackCache.recordFallback(
                    environmentKey = environmentKey,
                    serverId = cleanServerId,
                    nowMs = nowMillis(),
                    ttlMs = fallbackTtlMs,
                )
                return fallbackOutcome.copy(usedCallerContextFallback = true)
            }
            return fallbackOutcome
        }
        return initialOutcome
    }

    override suspend fun requestHttpFallbackPermit(
        serverId: String,
        language: String?,
        channelId: String?,
    ): VoiceDictationV2PermitOutcome =
        requestHttpFallbackPermit(
            serverId = serverId,
            language = language,
            channelId = channelId,
            supersedesSessionId = null,
        )

    override suspend fun requestHttpFallbackPermit(
        serverId: String,
        language: String?,
        channelId: String?,
        supersedesSessionId: String?,
    ): VoiceDictationV2PermitOutcome {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) {
            return VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.InvalidRequest())
        }
        val validSupersedes = normalizeDictationSegmentLease(supersedesSessionId)
        val initialOutcome =
            executePermitRequest(
                serverId = cleanServerId,
                bodyText =
                    buildVoiceDictationV2PermitRequestBody(
                        language = language,
                        channelId = channelId,
                        mode = VoiceDictationPermitModeDto.Http,
                        supersedesSessionId = validSupersedes,
                    ),
                mode = VoiceDictationPermitModeDto.Http,
            )
        if (
            validSupersedes != null &&
            initialOutcome is VoiceDictationV2PermitOutcome.Refused &&
            initialOutcome.failure is VoiceDictationV2PermitFailure.InvalidRequest
        ) {
            // Rollback compatibility: if an older server's strict schema rejects supersedesSessionId with 400,
            // retry once without it so whole-utterance HTTP fallback keeps working.
            return executePermitRequest(
                serverId = cleanServerId,
                bodyText =
                    buildVoiceDictationV2PermitRequestBody(
                        language = language,
                        channelId = channelId,
                        mode = VoiceDictationPermitModeDto.Http,
                    ),
                mode = VoiceDictationPermitModeDto.Http,
            )
        }
        return initialOutcome
    }

    override suspend fun requestReusablePermit(serverId: String): VoiceDictationV2PermitOutcome {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) {
            return VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.InvalidRequest())
        }
        return executePermitRequest(
            serverId = cleanServerId,
            bodyText = buildVoiceDictationV2PermitRequestBody(reusable = true),
            mode = VoiceDictationPermitModeDto.Ws,
            requireReusable = true,
        )
    }

    private suspend fun executePermitRequest(
        serverId: String,
        bodyText: String,
        mode: VoiceDictationPermitModeDto = VoiceDictationPermitModeDto.Ws,
        requireReusable: Boolean = false,
    ): VoiceDictationV2PermitOutcome =
        try {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = VOICE_DICTATION_PERMITS_PATH,
                    method = "POST",
                    serverIdOverride = ServerId(serverId),
                    bodyText = bodyText,
                )
            if (!response.isSuccessful) {
                VoiceDictationV2PermitOutcome.Refused(parseVoiceDictationV2PermitRefusal(response))
            } else {
                val parsed =
                    parseVoiceDictationV2Permit(
                        bodyText = response.bodyText.orEmpty(),
                        mode = mode,
                        requireReusable = requireReusable,
                    )
                if (parsed != null) {
                    VoiceDictationV2PermitOutcome.Issued(permit = parsed, traceId = response.traceId)
                } else {
                    VoiceDictationV2PermitOutcome.Refused(
                        VoiceDictationV2PermitFailure.Failed(
                            statusCode = response.code,
                            code = "voice_dictation_contract_mismatch",
                            traceId = response.traceId,
                        ),
                    )
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            VoiceDictationV2PermitOutcome.Refused(
                VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error"),
            )
        }
}

private fun JsonObject.strictString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull

private fun JsonObject.strictInt(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull

private fun JsonObject.strictLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.contentOrNull?.toLongOrNull()

private fun JsonObject.strictBoolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull
