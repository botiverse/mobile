package build.raft.dictation.core

import kotlin.math.floor
import kotlin.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

// Host-agnostic dictation permit model, generic permit JSON parser (quota optional),
// and effective duration cap resolution.

/** Transport mode a single-use permit is minted for (`ws` for `/v1/stream`, `http` for `/v1/dictate`). */
enum class DictationPermitMode(val wire: String) {
    Ws("ws"),
    Http("http"),
}

/** Why the engine is requesting a single-use permit. */
enum class DictationPermitPurpose {
    Initial,
    FreshAfterOpen,
    CodecFallback,
    Resume,
    HttpFallback,
    ManualRetry,
}

/** Why a live dictation session is approaching its remaining duration cap (`slock#17797`). */
enum class DictationDurationCapReason(val wire: String) {
    Quota("quota"),
    SessionLimit("session_limit"),
}

/** Remaining-duration countdown notice in the final 60 s before session or daily quota cap. */
data class DictationDurationWarning(
    val remainingSeconds: Int,
    val maxDurationSeconds: Int,
    val capReason: DictationDurationCapReason,
)

/** Optional daily dictation quota snapshot attached to a permit (present on Raft, omitted on direct holt-live). */
data class DictationQuota(
    val usedSeconds: Int,
    val limitSeconds: Int,
    val remainingSeconds: Int,
    val resetsAtIso: String,
    val resetsAtEpochMs: Long? = null,
)

/** Host-agnostic v2/v3 dictation permit consumed by [DictationEngine] and [DictationReusablePool]. */
data class DictationPermit(
    val token: String,
    val url: String,
    val fallbackUrl: String? = null,
    val expiresAtIso: String = "",
    val expiresAtMs: Long,
    val maxDurationSeconds: Int,
    val capReason: DictationDurationCapReason? = null,
    val quota: DictationQuota? = null,
    val quotaDegraded: Boolean = false,
    val sessionId: String? = null,
    val traceId: String? = null,
    val streamUrlSource: String? = null,
    val policy: DictationClientPolicy = resolveDictationClientPolicy(input = null, hasFallbackUrl = isValidDictationWssUrl(fallbackUrl)),
    /** True ONLY when minted as a dictation v3 reusable 1-hour WebSocket token (`reusable: true`). */
    val reusable: Boolean = false,
    /** Token lifetime in ms (present on v3 reusable permits, e.g. `3600000`). */
    val ttlMs: Long? = null,
) {
    /** Never expose raw permit tokens in string representations or logs. */
    override fun toString(): String =
        "DictationPermit(reusable=$reusable, expiresAtMs=$expiresAtMs, maxDurationSeconds=$maxDurationSeconds, streamUrlSource=$streamUrlSource)"
}

/** Input to [DictationPermitProvider.requestPermit]. */
data class DictationPermitRequest(
    val mode: DictationPermitMode,
    val purpose: DictationPermitPurpose,
    val scopeKey: String,
    val language: String?,
    val supersedesSessionId: String? = null,
    val sessionTag: Any? = null,
    /** True when requesting a dictation v3 reusable 1-hour WebSocket token (`{ v: 2, reusable: true }`). */
    val reusable: Boolean = false,
    /**
     * Optional opaque `hrt1.` resume token for single-use `v: 2` WS resume permits (`#wg-live:#85`).
     * MUST NEVER be logged, printed in errors, or emitted in traces.
     */
    val resumeToken: String? = null,
) {
    /** Never expose opaque resume tokens or caller session tags in string representations or logs. */
    override fun toString(): String =
        "DictationPermitRequest(mode=$mode, purpose=$purpose, scopeKey=$scopeKey, language=$language, supersedesSessionId=$supersedesSessionId, reusable=$reusable, hasResumeToken=${resumeToken != null})"
}

/** Result of [DictationPermitProvider.requestPermit]. */
sealed interface DictationPermitResult {
    data class Issued(
        val permit: DictationPermit,
        val traceId: String? = null,
        val usedCallerContextFallback: Boolean = false,
    ) : DictationPermitResult

    data class Refused(
        val error: DictationError,
        val networkFailure: Boolean = false,
        val opaqueRefusal: Any? = null,
    ) : DictationPermitResult
}

private val dictationPermitJson = Json { ignoreUnknownKeys = true }

private fun JsonObject.strictString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull

private fun JsonObject.strictLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull

private fun JsonObject.strictBoolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull

/**
 * Generic v2 permit JSON parser (quota optional; corresponds to holt-live `permitParseCases`).
 *
 * Validates `permit` ([isValidDictationPermitToken]), `url` ([isValidDictationStreamUrl] for WS,
 * [isValidDictationHttpUrl] for HTTP), ISO-8601 `expiresAt`, and `maxDurationSeconds > 0`.
 * Invalid optional tracking/policy fields fail soft to `null`.
 */
fun parseDictationPermit(
    bodyText: String,
    mode: DictationPermitMode = DictationPermitMode.Ws,
    allowInsecureLocalhost: Boolean = false,
    requireReusable: Boolean = false,
): DictationPermit? {
    val root = runCatching { dictationPermitJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val httpMode = mode == DictationPermitMode.Http
    val reusable = root.strictBoolean("reusable") == true
    if (requireReusable && (!reusable || httpMode)) return null
    val ttlMs = root.strictLong("ttlMs")?.takeIf { it > 0L }
    val token = root.strictString("permit")?.takeIf(::isValidDictationPermitToken) ?: return null
    val url =
        root.strictString("url")?.takeIf {
            if (httpMode) {
                isValidDictationHttpUrl(it, allowInsecureLocalhost = allowInsecureLocalhost)
            } else {
                isValidDictationStreamUrl(it, allowInsecureLocalhost = allowInsecureLocalhost)
            }
        } ?: return null
    val expiresAtIso = root.strictString("expiresAt")?.takeIf { it.isNotBlank() } ?: return null
    val expiresAtMs = runCatching { Instant.parse(expiresAtIso).toEpochMilliseconds() }.getOrNull() ?: return null
    val maxDurationSeconds = root.strictLong("maxDurationSeconds")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt() ?: return null

    val quotaObj = root["quota"] as? JsonObject
    val quota =
        if (quotaObj != null) {
            val used = quotaObj.strictLong("usedSeconds")?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            val limit = quotaObj.strictLong("limitSeconds")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
            val remaining = quotaObj.strictLong("remainingSeconds")?.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            val resetsAt = quotaObj.strictString("resetsAt")?.takeIf { it.isNotBlank() }
            if (used != null && limit != null && remaining != null && resetsAt != null) {
                DictationQuota(
                    usedSeconds = used,
                    limitSeconds = limit,
                    remainingSeconds = remaining,
                    resetsAtIso = resetsAt,
                    resetsAtEpochMs = runCatching { Instant.parse(resetsAt).toEpochMilliseconds() }.getOrNull(),
                )
            } else {
                null
            }
        } else {
            null
        }

    val quotaDegraded = root.strictBoolean("quota_degraded") ?: root.strictBoolean("quotaDegraded") ?: false
    val sessionId = root.strictString("sessionId")?.takeIf { it.isNotBlank() && it.length <= DICTATION_SESSION_ID_MAX_CHARS }
    val traceId = normalizeDictationTraceId(root.strictString("traceId"))
    val streamUrlSource = sanitizeDictationStreamUrlSource(root.strictString("streamUrlSource"))
    val fallbackUrl =
        root.strictString("fallbackUrl")?.takeIf {
            if (httpMode) {
                isValidDictationHttpUrl(it, allowInsecureLocalhost = allowInsecureLocalhost)
            } else {
                isValidDictationStreamUrl(it, allowInsecureLocalhost = allowInsecureLocalhost)
            }
        }
    val policy =
        resolveDictationClientPolicy(
            input = parseDictationClientPolicyInput(root["clientPolicy"]),
            hasFallbackUrl = fallbackUrl != null,
        )
    val explicitCapReason =
        when (root.strictString("capReason")) {
            DictationDurationCapReason.Quota.wire -> DictationDurationCapReason.Quota
            DictationDurationCapReason.SessionLimit.wire -> DictationDurationCapReason.SessionLimit
            else -> null
        }

    return DictationPermit(
        token = token,
        url = url,
        fallbackUrl = fallbackUrl,
        expiresAtIso = expiresAtIso,
        expiresAtMs = expiresAtMs,
        maxDurationSeconds = maxDurationSeconds,
        capReason = explicitCapReason,
        quota = quota,
        quotaDegraded = quotaDegraded,
        sessionId = sessionId,
        traceId = traceId,
        streamUrlSource = streamUrlSource,
        policy = policy,
        reusable = reusable,
        ttlMs = ttlMs,
    )
}

/**
 * Resolves the effective recording duration cap (in whole seconds) and why it binds
 * (`quota` vs `session_limit`). Matches the holt-live `durationCapResolutionCases` vector suite.
 */
fun resolveDictationDurationCap(
    maxDurationSeconds: Int,
    quotaRemainingSeconds: Double? = null,
    quotaDegraded: Boolean = false,
    explicitCapReason: DictationDurationCapReason? = null,
): Pair<Int, DictationDurationCapReason>? {
    val sessionMaxSec = maxDurationSeconds
    val flooredQuotaSec =
        if (!quotaDegraded && quotaRemainingSeconds != null && quotaRemainingSeconds.isFinite() && quotaRemainingSeconds > 0.0) {
            floor(quotaRemainingSeconds).toLong().coerceIn(0L, Int.MAX_VALUE.toLong()).toInt().takeIf { it > 0 }
        } else {
            null
        }
    val capSeconds: Int
    val inferredReason: DictationDurationCapReason
    when {
        sessionMaxSec <= 0 && flooredQuotaSec == null -> return null
        flooredQuotaSec != null && (sessionMaxSec <= 0 || flooredQuotaSec <= sessionMaxSec) -> {
            capSeconds = flooredQuotaSec
            inferredReason = DictationDurationCapReason.Quota
        }
        else -> {
            capSeconds = sessionMaxSec
            inferredReason = DictationDurationCapReason.SessionLimit
        }
    }
    if (capSeconds <= 0) return null
    return capSeconds to (explicitCapReason ?: inferredReason)
}
