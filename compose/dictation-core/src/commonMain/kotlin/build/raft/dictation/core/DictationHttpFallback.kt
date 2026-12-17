package build.raft.dictation.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// Weak-network whole-utterance HTTP fallback (`#wg-live:#42`, contract
// `botiverse/slock/docs/contracts/voice-dictation-v2.md` §Weak-network HTTP whole-utterance fallback,
// slock #17767, holt-live raft-deck #2722): the request headers, the `200` body, the answer
// classification, and the memory-only retained audio the upload is built from.
//
// Privacy: retained audio lives only in process memory, is zeroed on release, and never reaches disk,
// logs, crash reports, or telemetry.

/** Longest session id kept from a server answer (longer values are dropped as malformed). */
const val DICTATION_SESSION_ID_MAX_CHARS: Int = 128

/** Why a session fell back to `POST /v1/dictate` (`X-Holt-Fallback-Reason`, telemetry `fallback_reason`). */
enum class DictationFallbackReason(val wire: String) {
    /** Permit or WebSocket connect failed before `ready`; no WS session to supersede. */
    ConnectFailed("connect_failed"),

    /** The WebSocket dropped after `ready` while recording or draining. */
    MidStreamDrop("mid_stream_drop"),

    /** `done` never arrived within the stop drain window after `stop`. */
    StopTimeout("stop_timeout"),

    /** The user tapped "Retry transcription" after an automatic upload failed. */
    ManualRetry("manual_retry"),
}

/** `Content-Type` for `[u16 BE len][raw RFC 6716 packet]` frame streams. */
const val DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES: String = "application/vnd.holt.opus-frames"

/** `Content-Type` for raw signed 16-bit little-endian mono PCM. */
const val DICTATION_HTTP_CONTENT_TYPE_PCM: String = "audio/pcm"

const val DICTATION_HTTP_HEADER_FALLBACK_REASON: String = "X-Holt-Fallback-Reason"

const val DICTATION_HTTP_HEADER_SUPERSEDES_SESSION: String = "X-Holt-Supersedes-Session"

const val DICTATION_HTTP_HEADER_SAMPLE_RATE: String = "X-Audio-Sample-Rate"

const val DICTATION_HTTP_HEADER_TRACEPARENT: String = "traceparent"

/** Server body cap for `application/vnd.holt.opus-frames` (2.5 MiB); larger bodies get `413`. */
const val DICTATION_HTTP_OPUS_MAX_BODY_BYTES: Int = 2_621_440

/** Server body cap for `audio/pcm` (6 MiB); larger bodies get `413`. */
const val DICTATION_HTTP_PCM_MAX_BODY_BYTES: Int = 6_291_456

/** Retention TTL after release; the retry entry disappears with it and is never extended. */
const val DICTATION_FALLBACK_RETENTION_TTL_MS: Long = 180_000L

/** Opus retention cap by audio length (10 minutes). */
const val DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS: Long = 600_000L

/** Opus retention cap by framed bytes (2.5 MiB, matching the shared vector wire cap). */
const val DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES: Int = DICTATION_HTTP_OPUS_MAX_BODY_BYTES

/** Historical 3-minute PCM reference constant (PCM retention enforces the 6 MiB wire cap per D18). */
const val DICTATION_FALLBACK_PCM_MAX_AUDIO_MS: Long = 180_000L

/** Client-side bound on one `POST /v1/dictate` (server budget is 45 s plus upload time). */
const val DICTATION_HTTP_UPLOAD_TIMEOUT_MS: Long = 75_000L

/** A permit `jti` / WebSocket `session_id` as holt-live mints it (16 random bytes in base64url are 22 characters). */
private val DICTATION_SESSION_ID_PATTERN = Regex("^[A-Za-z0-9_-]{16,32}$")

/**
 * [raw] trimmed when it is a well-formed dictation session id (`^[A-Za-z0-9_-]{16,32}$`), else `null`:
 * anything else is never sent as `X-Holt-Supersedes-Session`.
 */
fun normalizeDictationSessionId(raw: String?): String? = raw?.trim()?.takeIf(DICTATION_SESSION_ID_PATTERN::matches)

/**
 * `X-Holt-Supersedes-Session` value for an upload: the interrupted WebSocket session's `session_id`
 * (its permit `jti`) when one was established, never on `connect_failed`. A manual retry carries it
 * only when the original failure had a WebSocket session ([originalReason] is not `connect_failed`).
 * An id that is not a well-formed session id ([normalizeDictationSessionId]) is dropped.
 */
fun dictationHttpFallbackSupersedesSession(
    reason: DictationFallbackReason,
    originalReason: DictationFallbackReason,
    wsSessionId: String?,
): String? {
    val id = normalizeDictationSegmentLease(wsSessionId) ?: return null
    val effective = if (reason == DictationFallbackReason.ManualRetry) originalReason else reason
    return when (effective) {
        DictationFallbackReason.MidStreamDrop,
        DictationFallbackReason.StopTimeout,
        -> id
        DictationFallbackReason.ConnectFailed,
        DictationFallbackReason.ManualRetry,
        -> null
    }
}

/** One ready-to-send `POST /v1/dictate` request, minus the permit (added by the uploader as a Bearer header). */
class DictationHttpFallbackRequest(
    val contentType: String,
    /** Extra request headers in send order (`X-Holt-*`, `X-Audio-Sample-Rate`). Never the permit. */
    val headers: List<Pair<String, String>>,
    val body: ByteArray,
) {
    /** Overwrites [body] with zeros once the upload settled. */
    fun wipe() {
        body.fill(0)
    }

    /** Never expose opaque `X-Holt-Resume-Token` headers or raw audio bytes in string representations. */
    override fun toString(): String =
        "DictationHttpFallbackRequest(contentType=$contentType, headerCount=${headers.size}, bodyBytes=${body.size})"
}

/**
 * Builds the request headers for one upload: `X-Holt-Fallback-Reason` always; `X-Holt-Supersedes-Session`
 * when [supersedesSessionId] is a well-formed session id or segment lease ([normalizeDictationSegmentLease]);
 * `X-Holt-Resume-Token` when [resumeToken] is a valid `hrt1.` resume token (never logged);
 * `X-Holt-Resume-Attempts` (`0..99`) when [resumeAttempts] is non-negative;
 * `X-Audio-Sample-Rate` only for `audio/pcm` (Opus frames carry their own rate and must not send it);
 * and W3C `traceparent` when [traceId] is a valid 32-hex trace ID (D12).
 */
fun buildDictationHttpFallbackHeaders(
    contentType: String,
    reason: DictationFallbackReason,
    supersedesSessionId: String?,
    pcmSampleRateHz: Int?,
    traceId: String? = null,
    spanId: String? = null,
    resumeToken: String? = null,
    resumeAttempts: Int? = null,
): List<Pair<String, String>> =
    buildList {
        add(DICTATION_HTTP_HEADER_FALLBACK_REASON to reason.wire)
        normalizeDictationSegmentLease(supersedesSessionId)?.let { add(DICTATION_HTTP_HEADER_SUPERSEDES_SESSION to it) }
        resumeToken?.takeIf(::isValidDictationResumeToken)?.let { add(DICTATION_HTTP_HEADER_RESUME_TOKEN to it) }
        if (resumeAttempts != null && resumeAttempts >= 0) {
            add(DICTATION_HTTP_HEADER_RESUME_ATTEMPTS to resumeAttempts.coerceAtMost(99).toString())
        }
        if (contentType == DICTATION_HTTP_CONTENT_TYPE_PCM && pcmSampleRateHz != null) {
            add(DICTATION_HTTP_HEADER_SAMPLE_RATE to pcmSampleRateHz.toString())
        }
        buildDictationTraceparent(traceId = traceId, spanId = spanId)?.let {
            add(DICTATION_HTTP_HEADER_TRACEPARENT to it)
        }
    }

/** Raw `POST /v1/dictate` answer handed back by the app's uploader. */
data class DictationHttpUploadResponse(
    val statusCode: Int,
    val bodyText: String?,
    val headers: Map<String, String> = emptyMap(),
)

/** `200 OK` body of `POST /v1/dictate`. */
data class DictationHttpTranscript(
    val text: String,
    val rawText: String?,
    val durationMs: Long,
    val refined: Boolean,
    val sessionId: String?,
)

/** Classified result of one upload. */
sealed interface DictationHttpUploadOutcome {
    data class Ok(val transcript: DictationHttpTranscript) : DictationHttpUploadOutcome

    /** `413` (body too large) or `400 E_DURATION_EXCEEDED`: the same audio can never succeed. */
    data class TooLong(val statusCode: Int) : DictationHttpUploadOutcome

    /** `429 E_QUOTA`: daily quota is gone; host-defined retention policy (mobile clears audio + shows banner, D16). */
    data object QuotaExceeded : DictationHttpUploadOutcome

    /**
     * Network error, timeout, `5xx`, `429` (`E_BUSY` / rate limit), or an unreadable/malformed `200`
     * (including Wi-Fi captive portal HTML): audio is retained for retry.
     * [serverTimeout] marks `504` (transcription outlived its budget): one manual retry at most.
     */
    data class Retryable(
        val statusCode: Int?,
        val serverTimeout: Boolean = false,
        val errorCode: DictationErrorCode =
            when {
                serverTimeout -> DictationErrorCode.Timeout
                statusCode == null || statusCode == 0 -> DictationErrorCode.ConnectionLost
                statusCode == 429 -> DictationErrorCode.RateLimited
                statusCode == 500 -> DictationErrorCode.Failed
                else -> DictationErrorCode.Unavailable
            },
        val retryAfterSeconds: Int? = null,
    ) : DictationHttpUploadOutcome

    /**
     * Other `4xx` responses:
     * - [permanent] = `true` for `404` (`http_fallback_disabled` / `disabled`), `415` (`invalid_request`),
     *   and `400` (`E_INVALID` / `invalid_request`): audio is released without offering retry (D15).
     * - [permanent] = `false` for `401 E_PERMIT` / `403 E_ORIGIN`: audio stays for manual retry with a fresh permit (D11).
     */
    data class Rejected(
        val statusCode: Int,
        val errorCode: DictationErrorCode = DictationErrorCode.Unavailable,
        val permanent: Boolean = false,
    ) : DictationHttpUploadOutcome
}

private val dictationHttpJson = Json { ignoreUnknownKeys = true }

/**
 * Strictly parses the `200` body `{ text, raw_text?, duration_ms, refined, session_id }`; returns `null`
 * when the body is non-JSON or violates the schema (missing/blank `session_id`, non-string `text`,
 * non-boolean `refined`, or non-number/negative `duration_ms`; D14).
 */
fun parseDictationHttpTranscript(bodyText: String?): DictationHttpTranscript? {
    if (bodyText.isNullOrBlank()) return null
    val root = runCatching { dictationHttpJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val text = (root["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
    val durationPrimitive = (root["duration_ms"] as? JsonPrimitive)?.takeUnless { it.isString } ?: return null
    val durationMs =
        durationPrimitive.longOrNull?.takeIf { it >= 0L }
            ?: durationPrimitive.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 }?.toLong()
            ?: return null
    val refined = (root["refined"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
    val rawText = (root["raw_text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    val sessionId =
        (root["session_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.takeIf { it.isNotBlank() && it.length <= DICTATION_SESSION_ID_MAX_CHARS }
            ?: return null
    return DictationHttpTranscript(
        text = text,
        rawText = rawText,
        durationMs = durationMs,
        refined = refined,
        sessionId = sessionId,
    )
}

/** Reads holt-live's `{ "error": { "code": "E_..." } }` or top-level `{ "code": "..." }` refusal code. */
fun parseDictationHttpErrorCode(bodyText: String?): String? {
    if (bodyText.isNullOrBlank()) return null
    val root = runCatching { dictationHttpJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val nested =
        (root["error"] as? JsonObject)
            ?.let { (it["code"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
            ?.takeIf { it.isNotBlank() && it.length <= 64 }
    if (nested != null) return nested
    return ((root["code"] as? JsonPrimitive) ?: (root["errorCode"] as? JsonPrimitive))
        ?.takeIf(JsonPrimitive::isString)
        ?.contentOrNull
        ?.takeIf { it.isNotBlank() && it.length <= 64 }
}

/** Parses positive integer seconds from a case-insensitive `Retry-After` header or JSON `retryAfterSeconds`. */
fun parseDictationRetryAfterSeconds(
    headers: Map<String, String>,
    bodyText: String? = null,
): Int? {
    val headerValue =
        headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value?.trim()
    val fromHeader =
        headerValue
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
            ?.coerceAtMost(Int.MAX_VALUE.toLong())
            ?.toInt()
    if (fromHeader != null) return fromHeader
    if (bodyText.isNullOrBlank()) return null
    val root = runCatching { dictationHttpJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    return (root["retryAfterSeconds"] as? JsonPrimitive)
        ?.takeUnless(JsonPrimitive::isString)
        ?.longOrNull
        ?.takeIf { it > 0L }
        ?.coerceAtMost(Int.MAX_VALUE.toLong())
        ?.toInt()
}

/** Maps an upload answer to a [DictationHttpUploadOutcome] (aligned with shared HTTP fallback vectors; D14/D15). */
fun classifyDictationHttpUpload(response: DictationHttpUploadResponse): DictationHttpUploadOutcome {
    val status = response.statusCode
    if (status == 200) {
        // D14: strict JSON schema validation, but both malformed JSON and non-JSON (captive portal HTML)
        // stay retryable so retained audio is never lost.
        val transcript =
            parseDictationHttpTranscript(response.bodyText)
                ?: return DictationHttpUploadOutcome.Retryable(
                    statusCode = status,
                    errorCode = DictationErrorCode.Failed,
                )
        return DictationHttpUploadOutcome.Ok(transcript)
    }
    val code = parseDictationHttpErrorCode(response.bodyText)
    val retryAfter = parseDictationRetryAfterSeconds(response.headers, response.bodyText)
    return when {
        status == 413 -> DictationHttpUploadOutcome.TooLong(status)
        status == 400 && code == "E_DURATION_EXCEEDED" -> DictationHttpUploadOutcome.TooLong(status)
        status == 404 && code.equals("voice_dictation_disabled", ignoreCase = true) ->
            DictationHttpUploadOutcome.Rejected(
                statusCode = status,
                errorCode = DictationErrorCode.Disabled,
                permanent = true,
            )
        status == 404 || code.equals("voice_dictation_http_fallback_disabled", ignoreCase = true) ->
            DictationHttpUploadOutcome.Rejected(
                statusCode = status,
                errorCode = DictationErrorCode.HttpFallbackDisabled,
                permanent = true,
            )
        status == 415 || status == 400 ->
            DictationHttpUploadOutcome.Rejected(
                statusCode = status,
                errorCode = DictationErrorCode.InvalidRequest,
                permanent = true,
            )
        status == 429 && (code == "E_QUOTA" || code.equals("dictation_quota_exceeded", ignoreCase = true)) ->
            DictationHttpUploadOutcome.QuotaExceeded
        status == 429 && code == "E_BUSY" ->
            DictationHttpUploadOutcome.Retryable(
                statusCode = status,
                errorCode = DictationErrorCode.Busy,
                retryAfterSeconds = retryAfter,
            )
        status == 429 ->
            DictationHttpUploadOutcome.Retryable(
                statusCode = status,
                errorCode = DictationErrorCode.RateLimited,
                retryAfterSeconds = retryAfter,
            )
        status == 504 ->
            DictationHttpUploadOutcome.Retryable(
                statusCode = status,
                serverTimeout = true,
                errorCode = DictationErrorCode.Timeout,
                retryAfterSeconds = retryAfter,
            )
        status == 408 ->
            DictationHttpUploadOutcome.Retryable(
                statusCode = status,
                errorCode = DictationErrorCode.Timeout,
                retryAfterSeconds = retryAfter,
            )
        status == 502 || status == 503 ->
            DictationHttpUploadOutcome.Retryable(
                statusCode = status,
                errorCode = DictationErrorCode.Unavailable,
                retryAfterSeconds = retryAfter,
            )
        status >= 500 ->
            DictationHttpUploadOutcome.Retryable(
                statusCode = status,
                errorCode = DictationErrorCode.Failed,
                retryAfterSeconds = retryAfter,
            )
        status in 400..499 ->
            DictationHttpUploadOutcome.Rejected(
                statusCode = status,
                errorCode = DictationErrorCode.Unavailable,
                permanent = false,
            )
        else ->
            DictationHttpUploadOutcome.Retryable(
                statusCode = status,
                errorCode = if (status == 0) DictationErrorCode.ConnectionLost else DictationErrorCode.Unavailable,
                retryAfterSeconds = retryAfter,
            )
    }
}

/** Which body a retained segment uploads as. */
enum class DictationRetainedAudioFormat {
    Pcm16,
    Opus,
}

/**
 * Memory-only, capped store of one dictation segment for the HTTP fallback (D18).
 *
 * - [DictationRetainedAudioFormat.Pcm16]: keeps 2-byte aligned PCM16 chunks up to [maxPcmBodyBytes]
 *   (default 6 MiB, [DICTATION_HTTP_PCM_MAX_BODY_BYTES]).
 * - [DictationRetainedAudioFormat.Opus]: keeps raw RFC 6716 Opus packets up to [maxOpusBodyBytes]
 *   (default 2.5 MiB including 2-byte length prefix per packet) and [maxOpusDurationMs] (default 10 min).
 *
 * Recording-cap vs abnormal overflow (Tenny §10 D18):
 * - Exceeding wire/duration caps sets [capped]. When [wipeOnCapOverflow] is `false` (default for
 *   mobile recording), the valid prefix stays uploadable so the caller can stop the mic gracefully
 *   and upload it; when `true` (`capPolicy = "buffer_overflow_wipe"`), retained audio is wiped.
 * - Abnormal / corrupt input (container headers `OggS`/`OpusHead`/`OpusTags` or single Opus packet
 *   > [DICTATION_HTTP_OPUS_MAX_PACKET_BYTES]) ALWAYS sets [failed] and wipes retained audio.
 *
 * [clear] zeroes retained audio and resets state/TTL for reuse; [release] zeroes and permanently closes
 * the buffer. [expiresAtMs] starts at [markEnded] (first call wins, never extended) and fires [onExpire]
 * once when reached (synchronously if `ttlMs == 0`).
 */
class DictationRetainedAudio(
    val format: DictationRetainedAudioFormat,
    /** Recorder rate of the PCM16 input (and of the PCM upload). */
    val inputSampleRateHz: Int,
    private val ttlMs: Long = DICTATION_FALLBACK_RETENTION_TTL_MS,
    private val maxOpusBodyBytes: Int = DICTATION_HTTP_OPUS_MAX_BODY_BYTES,
    private val maxOpusDurationMs: Long = DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS,
    private val maxPcmBodyBytes: Int = DICTATION_HTTP_PCM_MAX_BODY_BYTES,
    private val wipeOnCapOverflow: Boolean = false,
    private val onExpire: (() -> Unit)? = null,
) {
    private val lock = SynchronizedObject()
    private val pcmChunks = ArrayList<ByteArray>()
    private val opusPackets = ArrayList<ByteArray>()
    private var keptBytes = 0
    private var inputPcmBytes = 0L
    private var opusDurationMs = 0L
    private var cappedFlag = false
    private var failedFlag = false
    private var releasedFlag = false
    private var expiredFlag = false
    private var expireCallbackFired = false
    private var expiresAt: Long? = null

    private val bytesPerSecond: Long = inputSampleRateHz.toLong().coerceAtLeast(1L) * DICTATION_PCM16_BYTES_PER_SAMPLE

    /** True once a wire/duration cap refused audio. */
    val capped: Boolean get() = synchronized(lock) { cappedFlag }

    /** True once abnormal input or encoder failure invalidated the segment. */
    val failed: Boolean get() = synchronized(lock) { failedFlag }

    val released: Boolean get() = synchronized(lock) { releasedFlag }

    val expired: Boolean get() = synchronized(lock) { expiredFlag }

    val expiresAtMs: Long? get() = synchronized(lock) { expiresAt }

    /** Number of non-empty chunks/packets currently retained. */
    val chunkCount: Int
        get() =
            synchronized(lock) {
                when (format) {
                    DictationRetainedAudioFormat.Pcm16 -> pcmChunks.size
                    DictationRetainedAudioFormat.Opus -> opusPackets.size
                }
            }

    /** Length of the audio kept so far, in ms. */
    val bufferedMs: Long
        get() =
            synchronized(lock) {
                when (format) {
                    DictationRetainedAudioFormat.Pcm16 -> inputPcmBytes * 1_000L / bytesPerSecond
                    DictationRetainedAudioFormat.Opus -> maxOf(opusDurationMs, inputPcmBytes * 1_000L / bytesPerSecond)
                }
            }

    /** Encoded bytes kept so far (PCM bytes, or framed Opus bytes including 2-byte prefixes). */
    val keptByteCount: Int get() = synchronized(lock) { keptBytes }

    private fun wipeAudioBytesLocked() {
        pcmChunks.forEach { it.fill(0) }
        pcmChunks.clear()
        opusPackets.forEach { it.fill(0) }
        opusPackets.clear()
        keptBytes = 0
    }

    private fun wipeAllDataLocked() {
        wipeAudioBytesLocked()
        inputPcmBytes = 0L
        opusDurationMs = 0L
    }

    private fun pushPcm16Locked(chunk: ByteArray): Boolean {
        if (format != DictationRetainedAudioFormat.Pcm16) return false
        if (releasedFlag || expiredFlag || cappedFlag || failedFlag) return false
        val alignedSize = chunk.size - (chunk.size % DICTATION_PCM16_BYTES_PER_SAMPLE)
        if (alignedSize <= 0) return true
        if (keptBytes.toLong() + alignedSize > maxPcmBodyBytes.toLong()) {
            cappedFlag = true
            if (wipeOnCapOverflow) wipeAllDataLocked()
            return false
        }
        pcmChunks += chunk.copyOf(alignedSize)
        keptBytes += alignedSize
        inputPcmBytes += alignedSize
        return true
    }

    /**
     * Strict PCM16 push (codec-isolated): returns `false` without overflowing when [format] is not
     * [DictationRetainedAudioFormat.Pcm16]. Truncates any odd trailing byte to 2-byte PCM16 sample
     * alignment; a 0- or 1-byte input is a no-op returning `true`.
     */
    fun pushPcm16(chunk: ByteArray): Boolean = synchronized(lock) { pushPcm16Locked(chunk) }

    /**
     * Accounts one PCM16 chunk from the recorder.
     * - In [DictationRetainedAudioFormat.Pcm16] mode: delegates directly to [pushPcm16].
     * - In [DictationRetainedAudioFormat.Opus] mode: tracks input PCM duration against [maxOpusDurationMs]
     *   (kept for compatibility with callers that account duration from recorder PCM chunks).
     */
    fun appendPcm(chunk: ByteArray): Boolean =
        synchronized(lock) {
            if (format == DictationRetainedAudioFormat.Pcm16) {
                return@synchronized pushPcm16Locked(chunk)
            }
            if (releasedFlag || expiredFlag || cappedFlag || failedFlag) return false
            val alignedSize = chunk.size - (chunk.size % DICTATION_PCM16_BYTES_PER_SAMPLE)
            if (alignedSize <= 0) return true
            val nextInput = inputPcmBytes + alignedSize
            if (nextInput * 1_000L > maxOpusDurationMs * bytesPerSecond) {
                cappedFlag = true
                if (wipeOnCapOverflow) wipeAllDataLocked()
                return false
            }
            inputPcmBytes = nextInput
            true
        }

    private fun pushOpusPacketLocked(
        packet: ByteArray,
        durationMs: Long,
    ): Boolean {
        if (format != DictationRetainedAudioFormat.Opus) return false
        if (releasedFlag || expiredFlag || cappedFlag || failedFlag) return false
        if (packet.isEmpty()) return true
        if (packet.size > DICTATION_HTTP_OPUS_MAX_PACKET_BYTES || packet.isOpusContainerHeader()) {
            // Abnormal / corrupt input: always reject and wipe retained audio across all platforms.
            failedFlag = true
            wipeAllDataLocked()
            return false
        }
        val safeDurationMs = durationMs.coerceAtLeast(0L)
        val nextWireBytes = keptBytes.toLong() + 2L + packet.size.toLong()
        val nextDurationMs = opusDurationMs + safeDurationMs
        if (nextWireBytes > maxOpusBodyBytes.toLong() || nextDurationMs > maxOpusDurationMs) {
            cappedFlag = true
            if (wipeOnCapOverflow) wipeAllDataLocked()
            return false
        }
        opusPackets += packet.copyOf()
        keptBytes += 2 + packet.size
        opusDurationMs = nextDurationMs
        return true
    }

    /**
     * Strict Opus packet push (codec-isolated): returns `false` without overflowing when [format] is not
     * [DictationRetainedAudioFormat.Opus]. An empty packet is a no-op returning `true`.
     * Container headers (`OggS`/`OpusHead`/`OpusTags`) and packets > [DICTATION_HTTP_OPUS_MAX_PACKET_BYTES]
     * are abnormal input and ALWAYS set [failed] and wipe prior audio.
     */
    fun pushOpusPacket(
        packet: ByteArray,
        durationMs: Long = 0L,
    ): Boolean = synchronized(lock) { pushOpusPacketLocked(packet, durationMs = durationMs) }

    /**
     * Records cumulative Opus input duration in ms (codec-isolated: returns `false` without overflowing
     * in PCM16 mode). Exceeding [maxOpusDurationMs] marks [capped] (and wipes when [wipeOnCapOverflow]).
     */
    fun recordOpusDurationMs(totalInputMs: Long): Boolean =
        synchronized(lock) {
            if (format != DictationRetainedAudioFormat.Opus) return false
            if (releasedFlag || expiredFlag || cappedFlag || failedFlag) return false
            val clamped = totalInputMs.coerceAtLeast(0L)
            if (clamped > maxOpusDurationMs) {
                cappedFlag = true
                if (wipeOnCapOverflow) wipeAllDataLocked()
                return false
            }
            if (clamped > opusDurationMs) {
                opusDurationMs = clamped
            }
            true
        }

    /** Keeps encoded Opus packets (Opus mode only). */
    fun appendOpusPackets(
        packets: List<ByteArray>,
        durationMsPerPacket: Long = 0L,
    ): Boolean =
        synchronized(lock) {
            if (format != DictationRetainedAudioFormat.Opus) return false
            if (releasedFlag || expiredFlag || cappedFlag || failedFlag) return false
            for (packet in packets) {
                if (!pushOpusPacketLocked(packet, durationMs = durationMsPerPacket)) return false
            }
            true
        }

    /** Marks the segment unusable (Opus encoder failure) and zeroes retained audio bytes. */
    fun markFailed() {
        synchronized(lock) {
            failedFlag = true
            wipeAudioBytesLocked()
        }
    }

    /** Starts the retention TTL at the end of recording (first call wins; expires synchronously if `ttlMs == 0`). */
    fun markEnded(nowMs: Long) {
        var fireExpire = false
        synchronized(lock) {
            if (releasedFlag) return
            if (expiresAt == null) {
                expiresAt = nowMs + ttlMs.coerceAtLeast(0L)
            }
            val deadline = expiresAt
            if (deadline != null && nowMs >= deadline && !expiredFlag) {
                expiredFlag = true
                wipeAllDataLocked()
                if (!expireCallbackFired) {
                    expireCallbackFired = true
                    fireExpire = true
                }
            }
        }
        if (fireExpire) {
            onExpire?.invoke()
        }
    }

    fun isExpired(nowMs: Long): Boolean {
        var fireExpire = false
        val result =
            synchronized(lock) {
                if (expiredFlag) return@synchronized true
                val deadline = expiresAt ?: return@synchronized false
                if (nowMs >= deadline) {
                    expiredFlag = true
                    wipeAllDataLocked()
                    if (!expireCallbackFired) {
                        expireCallbackFired = true
                        fireExpire = true
                    }
                    true
                } else {
                    false
                }
            }
        if (fireExpire) {
            onExpire?.invoke()
        }
        return result
    }

    /** True when the kept audio is a non-empty, usable segment. */
    val uploadable: Boolean
        get() =
            synchronized(lock) {
                !releasedFlag && !expiredFlag && !failedFlag &&
                    when (format) {
                        DictationRetainedAudioFormat.Pcm16 -> pcmChunks.isNotEmpty()
                        DictationRetainedAudioFormat.Opus -> opusPackets.isNotEmpty()
                    }
            }

    /**
     * Builds the upload body as a fresh copy (the retained audio stays for a retry), or `null` when
     * nothing usable is kept.
     */
    fun buildRequest(
        reason: DictationFallbackReason,
        supersedesSessionId: String?,
        traceId: String? = null,
        resumeToken: String? = null,
        resumeAttempts: Int? = null,
    ): DictationHttpFallbackRequest? =
        synchronized(lock) {
            if (releasedFlag || expiredFlag || failedFlag) return null
            when (format) {
                DictationRetainedAudioFormat.Pcm16 -> {
                    if (pcmChunks.isEmpty()) return null
                    val body = ByteArray(keptBytes)
                    var offset = 0
                    for (chunk in pcmChunks) {
                        chunk.copyInto(body, destinationOffset = offset)
                        offset += chunk.size
                    }
                    DictationHttpFallbackRequest(
                        contentType = DICTATION_HTTP_CONTENT_TYPE_PCM,
                        headers =
                            buildDictationHttpFallbackHeaders(
                                contentType = DICTATION_HTTP_CONTENT_TYPE_PCM,
                                reason = reason,
                                supersedesSessionId = supersedesSessionId,
                                pcmSampleRateHz = inputSampleRateHz,
                                traceId = traceId,
                                resumeToken = resumeToken,
                                resumeAttempts = resumeAttempts,
                            ),
                        body = body,
                    )
                }
                DictationRetainedAudioFormat.Opus -> {
                    if (opusPackets.isEmpty()) return null
                    val body = (packDictationOpusFrames(opusPackets) as? DictationOpusPackResult.Packed)?.bytes ?: return null
                    if (body.isEmpty() || body.size > maxOpusBodyBytes) return null
                    DictationHttpFallbackRequest(
                        contentType = DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES,
                        headers =
                            buildDictationHttpFallbackHeaders(
                                contentType = DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES,
                                reason = reason,
                                supersedesSessionId = supersedesSessionId,
                                pcmSampleRateHz = null,
                                traceId = traceId,
                                resumeToken = resumeToken,
                                resumeAttempts = resumeAttempts,
                            ),
                        body = body,
                    )
                }
            }
        }

    /** Zeroes and drops all kept audio, cancels any armed TTL, and resets state for reuse. */
    fun clear() {
        synchronized(lock) {
            wipeAllDataLocked()
            cappedFlag = false
            failedFlag = false
            expiredFlag = false
            expireCallbackFired = false
            expiresAt = null
        }
    }

    /** Zeroes and drops all kept audio permanently. Idempotent; nothing is kept afterwards. */
    fun release() {
        synchronized(lock) {
            if (releasedFlag) return
            releasedFlag = true
            wipeAudioBytesLocked()
        }
    }
}

/** `transport` on `slock.composer.voice_dictation_session`. */
enum class DictationTransport(val wire: String) {
    Ws("ws"),
    HttpFallback("http_fallback"),
}

/** Which attempt produced the fallback result (telemetry `fallback_attempt`). */
enum class DictationFallbackAttempt(val wire: String) {
    Auto("auto"),
    NetworkBack("network_back"),
    Manual("manual"),
}

/** How the fallback ended (telemetry `fallback_result`). */
enum class DictationFallbackResult(val wire: String) {
    Ok("ok"),
    Failed("failed"),
    Expired("expired"),
    DiscardedUserEdited("discarded_user_edited"),
}

/** How long the last `clientPolicy.httpFallback` seen in this process is trusted (24 hours). */
const val DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS: Long = 86_400_000L

/** PCM chunks that may wait for the retention Opus encoder before retention fails closed. */
const val DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS: Int = 64

/** Released utterances that may wait for their upload or retry at once (a newer one drops the oldest). */
const val DICTATION_MAX_PENDING_FALLBACKS: Int = 3

/**
 * Bounded hand-off of PCM chunks from the recorder to the retention Opus encoder. It never grows past
 * [capacity] chunks: [offer] fails when the encoder falls that far behind (the caller then stops
 * retaining). Chunks still queued at [cancel] are zeroed.
 */
class DictationRetentionPcmQueue(
    val capacity: Int = DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS,
) {
    private val channel = Channel<ByteArray>(capacity, onUndeliveredElement = { it.fill(0) })

    /** The encoder's side; each received chunk is the receiver's to zero. */
    val chunks: ReceiveChannel<ByteArray> get() = channel

    /** Takes ownership of [chunk]. Returns `false` (and zeroes it) when the queue is full or closed. */
    fun offer(chunk: ByteArray): Boolean {
        val sent = channel.trySend(chunk).isSuccess
        if (!sent) chunk.fill(0)
        return sent
    }

    /** End of input: queued chunks still drain to the encoder. */
    fun close() {
        channel.close()
    }

    /** Drops and zeroes every queued chunk. */
    fun cancel() {
        channel.cancel()
    }
}

/** Stored gate record for one scope (server). Holds no user data. */
data class DictationHttpFallbackGateEntry(
    val httpFallback: Boolean,
    val opusAllowed: Boolean,
    val recordedAtMs: Long,
)

/** Backing storage seam for [DictationHttpFallbackGateCache] (injected by hosts; defaults to in-memory). */
interface DictationHttpFallbackGateStorage {
    fun get(scopeKey: String): DictationHttpFallbackGateEntry?

    fun put(scopeKey: String, entry: DictationHttpFallbackGateEntry)

    fun clear()
}

/** Default bounded in-memory [DictationHttpFallbackGateStorage]. */
class InMemoryDictationHttpFallbackGateStorage(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : DictationHttpFallbackGateStorage {
    private val entries = LinkedHashMap<String, DictationHttpFallbackGateEntry>()

    override fun get(scopeKey: String): DictationHttpFallbackGateEntry? = entries[scopeKey]

    override fun put(scopeKey: String, entry: DictationHttpFallbackGateEntry) {
        entries.remove(scopeKey)
        val limit = maxEntries.coerceAtLeast(1)
        while (entries.size >= limit) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
        entries[scopeKey] = entry
    }

    override fun clear() {
        entries.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 32
    }
}

/**
 * Memory of each server's last `clientPolicy.httpFallback` and Opus permission, used to decide whether
 * a new session retains audio at all and, when this session's permit failed (so it has no policy),
 * whether it may fall back. A value is trusted for [maxAgeMs] after it was fetched; unknown servers
 * and older values read `false`. Holds no user data.
 */
class DictationHttpFallbackGateCache(
    private val maxAgeMs: Long = DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS,
    private val storage: DictationHttpFallbackGateStorage = InMemoryDictationHttpFallbackGateStorage(),
) {
    private val lock = SynchronizedObject()

    fun record(
        serverId: String,
        httpFallback: Boolean,
        opusAllowed: Boolean,
        nowMs: Long,
    ) {
        synchronized(lock) {
            storage.put(serverId, DictationHttpFallbackGateEntry(httpFallback, opusAllowed, nowMs))
        }
    }

    /** Records a `voice_dictation_http_fallback_disabled` answer. */
    fun recordDisabled(serverId: String, nowMs: Long) {
        synchronized(lock) {
            val previous = storage.get(serverId)
            storage.put(
                serverId,
                DictationHttpFallbackGateEntry(
                    httpFallback = false,
                    opusAllowed = previous?.opusAllowed ?: false,
                    recordedAtMs = nowMs,
                ),
            )
        }
    }

    /** The server's `httpFallback` when fetched within [maxAgeMs] of [nowMs]; otherwise `false`. */
    fun lastKnown(serverId: String, nowMs: Long): Boolean =
        synchronized(lock) { freshLocked(serverId, nowMs)?.httpFallback ?: false }

    /** The server's `opusAllowed` when fetched within [maxAgeMs] of [nowMs]; otherwise `false`. */
    fun lastKnownOpusAllowed(serverId: String, nowMs: Long): Boolean =
        synchronized(lock) { freshLocked(serverId, nowMs)?.opusAllowed ?: false }

    private fun freshLocked(serverId: String, nowMs: Long): DictationHttpFallbackGateEntry? =
        storage.get(serverId)?.takeIf { nowMs >= it.recordedAtMs && nowMs - it.recordedAtMs <= maxAgeMs }

    fun clear() {
        synchronized(lock) { storage.clear() }
    }

    companion object {
        val Process: DictationHttpFallbackGateCache = DictationHttpFallbackGateCache()
    }
}
