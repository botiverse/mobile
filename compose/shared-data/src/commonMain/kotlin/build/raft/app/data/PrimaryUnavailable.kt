package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/**
 * The server's main database is down (`botiverse/slock#18208`, `#proj-deploy:#50`): every route
 * that needs it answers HTTP 503 with `{ "code": "primary_unavailable", "error": "<human text>" }`
 * and `Retry-After` (seconds).
 *
 * Status 503 AND exact code `"primary_unavailable"` — never match message text, and never treat
 * other 503 codes (`rw_overloaded`, `rw_unconfigured`, `computer_offline`, proxy errors) as this.
 */
@RaftCoreInternalApi const val PRIMARY_UNAVAILABLE_CODE: String = "primary_unavailable"

/**
 * `#proj-deploy:#51`: a read served by a replica that hit a replay conflict is refused before any
 * body byte with `503`, `code: "primary_unavailable"`, `reason: "replica_conflict"`, `Retry-After: 1`.
 * The primary database is not down: resend the same read once silently without raising the global
 * outage notice.
 */
@RaftCoreInternalApi const val REPLICA_CONFLICT_REASON: String = "replica_conflict"

/**
 * Lightweight signed-in read used by [ServiceNoticeStore]'s single process-level recovery probe
 * (`GET /servers`, once per attempt without read-retry looping).
 */
@RaftCoreInternalApi const val PRIMARY_PROBE_PATH: String = "servers"

/** How the HTTP client retries a repeatable read answered `503 primary_unavailable`. */
@RaftCoreInternalApi object PrimaryReadRetryPolicy {
    /** Retries after the first answer; the request is sent at most `1 + MAX_RETRIES` times. */
    const val MAX_RETRIES: Int = 3

    /** For `reason: "replica_conflict"`: one full resend; a second conflict goes to the caller. */
    const val REPLICA_CONFLICT_MAX_RETRIES: Int = 1

    /** Total retry waits of one request never exceed this; a retry that would is skipped. */
    const val MAX_TOTAL_WAIT_MILLIS: Long = 20_000L

    /** Wait when `Retry-After` is absent or unreadable. */
    const val DEFAULT_DELAY_MILLIS: Long = 3_000L

    /** Floor and ceiling applied to `Retry-After` before jitter. */
    const val MIN_DELAY_MILLIS: Long = 1_000L
    const val MAX_DELAY_MILLIS: Long = 10_000L

    /** Upper bound (exclusive) of random jitter added to each wait so clients don't synchronize. */
    const val MAX_JITTER_MILLIS: Long = 1_000L
}

/** Decoded `503 primary_unavailable` body facts. */
@RaftCoreInternalApi data class PrimaryUnavailableInfo(
    val reason: String? = null,
) {
    val isReplicaConflict: Boolean
        get() = reason == REPLICA_CONFLICT_REASON
}

@Serializable
private data class PrimaryUnavailableBodyDto(
    val code: String? = null,
    val reason: String? = null,
)

private val primaryUnavailableJson = Json { ignoreUnknownKeys = true }

/**
 * Returns [PrimaryUnavailableInfo] strictly when [statusCode] is `503` and the JSON body has exact
 * `code == "primary_unavailable"`; otherwise returns `null`.
 */
@RaftCoreInternalApi fun parsePrimaryUnavailableResponse(
    statusCode: Int,
    errorBodyText: String?,
    bodyText: String? = null,
): PrimaryUnavailableInfo? {
    if (statusCode != 503) return null
    val payload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText?.takeIf { it.isNotBlank() } ?: return null
    if (!payload.contains(PRIMARY_UNAVAILABLE_CODE)) return null
    val dto =
        runCatching { primaryUnavailableJson.decodeFromString(PrimaryUnavailableBodyDto.serializer(), payload) }
            .getOrNull()
            ?: return null
    if (dto.code != PRIMARY_UNAVAILABLE_CODE) return null
    val reason = dto.reason?.trim()?.takeIf { it.isNotEmpty() }
    return PrimaryUnavailableInfo(reason = reason)
}

@RaftCoreInternalApi fun isPrimaryUnavailableResponse(
    statusCode: Int,
    errorBodyText: String?,
    bodyText: String? = null,
): Boolean = parsePrimaryUnavailableResponse(statusCode, errorBodyText, bodyText) != null

@RaftCoreInternalApi fun isReplicaConflictResponse(
    statusCode: Int,
    errorBodyText: String?,
    bodyText: String? = null,
): Boolean = parsePrimaryUnavailableResponse(statusCode, errorBodyText, bodyText)?.isReplicaConflict == true

@RaftCoreInternalApi fun HomeNetworkResponse.primaryUnavailableInfo(): PrimaryUnavailableInfo? =
    parsePrimaryUnavailableResponse(code, errorBodyText, bodyText)

@RaftCoreInternalApi fun HomeNetworkResponse.isPrimaryUnavailable(): Boolean =
    primaryUnavailableInfo() != null

@RaftCoreInternalApi fun HomeNetworkResponse.isReplicaConflict(): Boolean =
    primaryUnavailableInfo()?.isReplicaConflict == true

@RaftCoreInternalApi fun AuthNetworkResponse.primaryUnavailableInfo(): PrimaryUnavailableInfo? =
    parsePrimaryUnavailableResponse(code, errorBodyText, bodyText)

@RaftCoreInternalApi fun AuthApiResult.Failure.isPrimaryUnavailable(): Boolean =
    isPrimaryUnavailableResponse(code, errorBodyText)

@RaftCoreInternalApi fun ScreenError.isPrimaryUnavailableError(): Boolean =
    serverCode == PRIMARY_UNAVAILABLE_CODE && code.endsWith("_503")

/**
 * Parses `Retry-After` in milliseconds from HTTP response headers (delta-seconds or IMF-fixdate
 * HTTP-date), uncapped; returns `null` when absent, negative, or unreadable.
 */
@RaftCoreInternalApi fun parseRetryAfterMillis(
    headers: Map<String, List<String>>,
    nowEpochMillis: () -> Long = ::defaultNowMillis,
): Long? {
    val raw =
        headers.entries
            .firstOrNull { (name, _) -> name.equals("Retry-After", ignoreCase = true) }
            ?.value
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
    raw.toDoubleOrNull()?.let { seconds ->
        return if (seconds.isFinite() && seconds >= 0.0) (seconds * 1_000.0).toLong() else null
    }
    val dateMillis = parseRaftHttpDateMillis(raw) ?: return null
    return (dateMillis - nowEpochMillis()).coerceAtLeast(0L)
}

private val RepeatableHttpMethods = setOf("GET", "HEAD", "OPTIONS")

/**
 * Only safe reads (`GET`, `HEAD`, `OPTIONS`) may be retried automatically on `503 primary_unavailable`.
 * A write's 503 may follow a server commit whose response was lost, so writes are never blind-retried.
 */
@RaftCoreInternalApi fun isRepeatableHttpMethod(method: String?): Boolean =
    (method?.trim()?.uppercase() ?: "GET") in RepeatableHttpMethods

@RaftCoreInternalApi data class PrimaryReadRetryState(
    val retries: Int = 0,
    val waitedMillis: Long = 0L,
)

/**
 * Delay in milliseconds before retrying a repeatable read answered with [statusCode] / [errorBodyText],
 * or `null` when it must not be retried (not `503 primary_unavailable`, retry cap reached, or total
 * wait cap would be exceeded).
 */
@RaftCoreInternalApi fun primaryReadRetryDelayMillis(
    statusCode: Int,
    errorBodyText: String?,
    responseHeaders: Map<String, List<String>>,
    state: PrimaryReadRetryState,
    bodyText: String? = null,
    random: () -> Double = { Random.nextDouble() },
    nowEpochMillis: () -> Long = ::defaultNowMillis,
): Long? {
    val info = parsePrimaryUnavailableResponse(statusCode, errorBodyText, bodyText) ?: return null
    val maxRetries =
        if (info.isReplicaConflict) {
            PrimaryReadRetryPolicy.REPLICA_CONFLICT_MAX_RETRIES
        } else {
            PrimaryReadRetryPolicy.MAX_RETRIES
        }
    if (state.retries >= maxRetries) return null
    val hinted = parseRetryAfterMillis(responseHeaders, nowEpochMillis) ?: PrimaryReadRetryPolicy.DEFAULT_DELAY_MILLIS
    val base = hinted.coerceIn(PrimaryReadRetryPolicy.MIN_DELAY_MILLIS, PrimaryReadRetryPolicy.MAX_DELAY_MILLIS)
    val jitter = randomJitterMillis(PrimaryReadRetryPolicy.MAX_JITTER_MILLIS, random)
    val delayMillis = base + jitter
    if (state.waitedMillis + delayMillis > PrimaryReadRetryPolicy.MAX_TOTAL_WAIT_MILLIS) return null
    return delayMillis
}

internal fun randomJitterMillis(maxExclusiveMillis: Long, random: () -> Double): Long {
    if (maxExclusiveMillis <= 0L) return 0L
    val clamped = random().takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
    val raw = (clamped * maxExclusiveMillis.toDouble()).toLong()
    return raw.coerceIn(0L, maxExclusiveMillis - 1L)
}
