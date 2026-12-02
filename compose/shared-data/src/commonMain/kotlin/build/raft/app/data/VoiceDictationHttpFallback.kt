package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

// Weak-network whole-utterance HTTP fallback (`#wg-live:#42`, contract
// `botiverse/slock/docs/contracts/voice-dictation-v2.md` §Weak-network HTTP whole-utterance fallback,
// slock #17767, holt-live raft-deck #2722). When the dictation WebSocket cannot connect, drops
// mid-recording, or never answers `done` after `stop`, and the permit's
// `clientPolicy.httpFallback` is `true`, the client mints a `v: 2, mode: "http"` permit and uploads the
// whole utterance it kept in memory to `POST <url>` (`/v1/dictate`) in one request.
//
// Privacy: retained audio lives only in process memory, is zeroed on release, and never reaches disk,
// logs, crash reports, or telemetry. Telemetry carries closed-set enums and whole numbers only.

/** `transport` on `slock.composer.voice_dictation_session`. */
@RaftCoreInternalApi
enum class VoiceDictationTransport(val wire: String) {
    Ws("ws"),
    HttpFallback("http_fallback"),
}

/** Why a session fell back to `POST /v1/dictate` (`X-Holt-Fallback-Reason`, telemetry `fallback_reason`). */
@RaftCoreInternalApi
enum class VoiceDictationFallbackReason(val wire: String) {
    /** Permit or WebSocket connect failed before `ready`; no WS session to supersede. */
    ConnectFailed("connect_failed"),

    /** The WebSocket dropped after `ready` while recording or draining. */
    MidStreamDrop("mid_stream_drop"),

    /** `done` never arrived within the stop drain window after `stop`. */
    StopTimeout("stop_timeout"),

    /** The user tapped "Retry transcription" after an automatic upload failed. */
    ManualRetry("manual_retry"),
}

/** Which attempt produced the fallback result (telemetry `fallback_attempt`). */
@RaftCoreInternalApi
enum class VoiceDictationFallbackAttempt(val wire: String) {
    Auto("auto"),
    NetworkBack("network_back"),
    Manual("manual"),
}

/** How the fallback ended (telemetry `fallback_result`). */
@RaftCoreInternalApi
enum class VoiceDictationFallbackResult(val wire: String) {
    Ok("ok"),
    Failed("failed"),
    Expired("expired"),
    DiscardedUserEdited("discarded_user_edited"),
}

/** `Content-Type` for `[u16 BE len][raw RFC 6716 packet]` frame streams. */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES: String = "application/vnd.holt.opus-frames"

/** `Content-Type` for raw signed 16-bit little-endian mono PCM. */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM: String = "audio/pcm"

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON: String = "X-Holt-Fallback-Reason"

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION: String = "X-Holt-Supersedes-Session"

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE: String = "X-Audio-Sample-Rate"

/** Server body cap for `application/vnd.holt.opus-frames` (2.5 MiB); larger bodies get `413`. */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_OPUS_MAX_BODY_BYTES: Int = 2_621_440

/** Server body cap for `audio/pcm` (6 MiB); larger bodies get `413`. */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES: Int = 6_291_456

/** Largest single Opus packet `POST /v1/dictate` accepts inside a frame stream. */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES: Int = 1_500

/** Retention TTL after release; the retry entry disappears with it and is never extended. */
@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_RETENTION_TTL_MS: Long = 180_000L

/** Opus retention cap by audio length (about 10 minutes). */
@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS: Long = 600_000L

/** Opus retention cap by framed bytes (about 2 MiB, under the 2.5 MiB wire cap). */
@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES: Int = 2_097_152

/** PCM retention cap by audio length (3 minutes; 16 kHz mono stays under the 6 MiB wire cap). */
@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_PCM_MAX_AUDIO_MS: Long = 180_000L

/**
 * How long the last `clientPolicy.httpFallback` seen in this process is trusted (24 hours), so the first
 * dictation after a quiet spell is still covered. Older or unseen values read as off, since the contract
 * treats a missing policy or a failed fetch as `false`. Trusting it this long is safe: every upload mints
 * a fresh `mode: "http"` permit, so the server still decides at upload time, and a
 * `voice_dictation_http_fallback_disabled` answer records "off" at once.
 */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS: Long = 86_400_000L

/**
 * PCM chunks that may wait for the retention Opus encoder. When it falls this far behind, the segment
 * stops being retained (it is marked failed) instead of growing without bound.
 */
@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS: Int = 64

/**
 * Released utterances that may wait for their upload or retry at once (a newer one drops the oldest).
 * Each holds at most one capped segment, for at most [VOICE_DICTATION_FALLBACK_RETENTION_TTL_MS].
 */
@RaftCoreInternalApi
const val VOICE_DICTATION_MAX_PENDING_FALLBACKS: Int = 3

/** Client-side bound on one `POST /v1/dictate` (server budget is 45 s plus upload time). */
@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_UPLOAD_TIMEOUT_MS: Long = 75_000L

/**
 * `X-Holt-Supersedes-Session` value for an upload: the interrupted WebSocket session's `session_id`
 * (its permit `jti`) when one was established, never on `connect_failed`. A manual retry carries it
 * only when the original failure had a WebSocket session ([originalReason] is not `connect_failed`).
 */
@RaftCoreInternalApi
fun voiceDictationHttpFallbackSupersedesSession(
    reason: VoiceDictationFallbackReason,
    originalReason: VoiceDictationFallbackReason,
    wsSessionId: String?,
): String? {
    val id = wsSessionId?.trim()?.takeIf { it.isNotEmpty() && it.none { ch -> ch <= ' ' || ch.code == 0x7F } } ?: return null
    val effective = if (reason == VoiceDictationFallbackReason.ManualRetry) originalReason else reason
    return when (effective) {
        VoiceDictationFallbackReason.MidStreamDrop,
        VoiceDictationFallbackReason.StopTimeout,
        -> id
        VoiceDictationFallbackReason.ConnectFailed,
        VoiceDictationFallbackReason.ManualRetry,
        -> null
    }
}

/**
 * Packs Opus packets into the `application/vnd.holt.opus-frames` body: each packet as
 * `[uint16 big-endian length][raw packet]`, back to back, no container. Returns `null` when a packet is
 * empty or larger than [VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES], or when there is nothing to send.
 */
@RaftCoreInternalApi
fun packVoiceDictationOpusFrames(packets: List<ByteArray>): ByteArray? {
    if (packets.isEmpty()) return null
    var total = 0
    for (packet in packets) {
        if (packet.isEmpty() || packet.size > VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES) return null
        total += 2 + packet.size
    }
    val out = ByteArray(total)
    var offset = 0
    for (packet in packets) {
        out[offset] = ((packet.size ushr 8) and 0xFF).toByte()
        out[offset + 1] = (packet.size and 0xFF).toByte()
        packet.copyInto(out, destinationOffset = offset + 2)
        offset += 2 + packet.size
    }
    return out
}

/** One ready-to-send `POST /v1/dictate` request, minus the permit (added by the uploader as a Bearer header). */
@RaftCoreInternalApi
class VoiceDictationHttpFallbackRequest(
    val contentType: String,
    /** Extra request headers in send order (`X-Holt-*`, `X-Audio-Sample-Rate`). Never the permit. */
    val headers: List<Pair<String, String>>,
    val body: ByteArray,
) {
    /** Overwrites [body] with zeros once the upload settled. */
    fun wipe() {
        body.fill(0)
    }
}

/**
 * Builds the request headers for one upload: `X-Holt-Fallback-Reason` always; `X-Holt-Supersedes-Session`
 * when [supersedesSessionId] is set; `X-Audio-Sample-Rate` only for `audio/pcm` (Opus frames carry their
 * own rate and must not send it).
 */
@RaftCoreInternalApi
fun buildVoiceDictationHttpFallbackHeaders(
    contentType: String,
    reason: VoiceDictationFallbackReason,
    supersedesSessionId: String?,
    pcmSampleRateHz: Int?,
): List<Pair<String, String>> =
    buildList {
        add(VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to reason.wire)
        supersedesSessionId?.let { add(VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION to it) }
        if (contentType == VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM && pcmSampleRateHz != null) {
            add(VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE to pcmSampleRateHz.toString())
        }
    }

/** Raw `POST /v1/dictate` answer handed back by a [VoiceDictationHttpUploader]. */
@RaftCoreInternalApi
data class VoiceDictationHttpUploadResponse(
    val statusCode: Int,
    val bodyText: String?,
)

/** Sends one whole-utterance upload. Throws on transport failure; never logs the permit or the body. */
@RaftCoreInternalApi
fun interface VoiceDictationHttpUploader {
    suspend fun upload(
        url: String,
        permit: String,
        request: VoiceDictationHttpFallbackRequest,
    ): VoiceDictationHttpUploadResponse
}

/** `200 OK` body of `POST /v1/dictate`. */
@RaftCoreInternalApi
data class VoiceDictationHttpTranscript(
    val text: String,
    val rawText: String?,
    val durationMs: Long,
    val refined: Boolean,
    val sessionId: String?,
)

/** Classified result of one upload. */
@RaftCoreInternalApi
sealed interface VoiceDictationHttpUploadOutcome {
    data class Ok(val transcript: VoiceDictationHttpTranscript) : VoiceDictationHttpUploadOutcome

    /** `413` (body too large) or `400 E_DURATION_EXCEEDED`: the same audio can never succeed. */
    data class TooLong(val statusCode: Int) : VoiceDictationHttpUploadOutcome

    /** `429 E_QUOTA`: daily quota is gone; retrying will not help today. */
    data object QuotaExceeded : VoiceDictationHttpUploadOutcome

    /**
     * Network error, timeout, `5xx`, `429 E_BUSY`, or an unreadable answer: a later retry may work.
     * [serverTimeout] marks `504 E_TIMEOUT` (transcription outlived its budget): one manual retry at most.
     */
    data class Retryable(val statusCode: Int?, val serverTimeout: Boolean = false) : VoiceDictationHttpUploadOutcome

    /** Any other `4xx` (bad permit, bad request): this upload is rejected, a new permit may work. */
    data class Rejected(val statusCode: Int) : VoiceDictationHttpUploadOutcome
}

private val voiceDictationHttpJson = Json { ignoreUnknownKeys = true }

/** Strictly parses the `200` body `{ text, raw_text?, duration_ms, refined, session_id }`; `null` when malformed. */
@RaftCoreInternalApi
fun parseVoiceDictationHttpTranscript(bodyText: String?): VoiceDictationHttpTranscript? {
    if (bodyText.isNullOrBlank()) return null
    val root = runCatching { voiceDictationHttpJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val text = (root["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
    val durationMs = (root["duration_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.coerceAtLeast(0L) ?: 0L
    val refined = (root["refined"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: false
    val rawText = (root["raw_text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    val sessionId =
        (root["session_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.takeIf { it.isNotBlank() && it.length <= VOICE_FEEDBACK_SESSION_ID_MAX_CHARS }
    return VoiceDictationHttpTranscript(
        text = text,
        rawText = rawText,
        durationMs = durationMs,
        refined = refined,
        sessionId = sessionId,
    )
}

/** Reads holt-live's `{ "error": { "code": "E_..." } }` refusal code. */
@RaftCoreInternalApi
fun parseVoiceDictationHttpErrorCode(bodyText: String?): String? {
    if (bodyText.isNullOrBlank()) return null
    val root = runCatching { voiceDictationHttpJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val error = root["error"] as? JsonObject ?: return null
    return (error["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.length <= 64 }
}

/** Maps an upload answer to a [VoiceDictationHttpUploadOutcome]. */
@RaftCoreInternalApi
fun classifyVoiceDictationHttpUpload(response: VoiceDictationHttpUploadResponse): VoiceDictationHttpUploadOutcome {
    val status = response.statusCode
    if (status == 200) {
        val transcript = parseVoiceDictationHttpTranscript(response.bodyText) ?: return VoiceDictationHttpUploadOutcome.Retryable(status)
        return VoiceDictationHttpUploadOutcome.Ok(transcript)
    }
    val code = parseVoiceDictationHttpErrorCode(response.bodyText)
    return when {
        status == 413 -> VoiceDictationHttpUploadOutcome.TooLong(status)
        status == 400 && code == "E_DURATION_EXCEEDED" -> VoiceDictationHttpUploadOutcome.TooLong(status)
        status == 429 && code == "E_QUOTA" -> VoiceDictationHttpUploadOutcome.QuotaExceeded
        status == 504 && code == "E_TIMEOUT" -> VoiceDictationHttpUploadOutcome.Retryable(status, serverTimeout = true)
        status == 429 || status == 408 || status >= 500 -> VoiceDictationHttpUploadOutcome.Retryable(status)
        status in 400..499 -> VoiceDictationHttpUploadOutcome.Rejected(status)
        else -> VoiceDictationHttpUploadOutcome.Retryable(status)
    }
}

/**
 * Validates the `https://.../v1/dictate` URL of a `mode: "http"` permit: `https://` (or `http://` for a
 * local dev server), a host, no credentials, no whitespace or control characters.
 */
@RaftCoreInternalApi
fun isValidVoiceDictationHttpUrl(raw: String?): Boolean {
    val url = raw ?: return false
    if (url.isEmpty() || url.any { it <= ' ' || it.code == 0x7F || it == '\\' }) return false
    val afterScheme =
        when {
            url.startsWith("https://", ignoreCase = true) -> url.substring(8)
            url.startsWith("http://", ignoreCase = true) -> url.substring(7)
            else -> return false
        }
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty() || '@' in authority) return false
    // Same host/port rules as the WebSocket URL check.
    return isValidVoiceDictationStreamUrl("wss://$authority")
}

/** Which body a retained segment uploads as. */
@RaftCoreInternalApi
enum class VoiceDictationRetainedAudioFormat {
    Pcm16,
    Opus,
}

/**
 * Memory-only, capped store of one dictation segment for the HTTP fallback.
 *
 * - [VoiceDictationRetainedAudioFormat.Pcm16]: keeps the recorder's PCM16 chunks, up to
 *   [VOICE_DICTATION_FALLBACK_PCM_MAX_AUDIO_MS] and [VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES].
 * - [VoiceDictationRetainedAudioFormat.Opus]: counts the PCM input and keeps the encoded packets, up to
 *   [VOICE_DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS] and [VOICE_DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES].
 *
 * At a cap it keeps what it has and refuses more ([capped]); the caller ends the recording there or,
 * while the WebSocket still streams, gives the segment up. An encoder failure or an unusable packet
 * makes it [failed]. [release] zeroes and drops everything; nothing is kept afterwards.
 * [expiresAtMs] starts at [markEnded] (the end of recording) and is never extended.
 */
@RaftCoreInternalApi
class VoiceDictationRetainedAudio(
    val format: VoiceDictationRetainedAudioFormat,
    /** Recorder rate of the PCM16 input (and of the PCM upload). */
    val inputSampleRateHz: Int,
    private val ttlMs: Long = VOICE_DICTATION_FALLBACK_RETENTION_TTL_MS,
) {
    private val lock = SynchronizedObject()
    private val pcmChunks = ArrayList<ByteArray>()
    private val opusPackets = ArrayList<ByteArray>()
    private var keptBytes = 0
    private var inputPcmBytes = 0L
    private var cappedFlag = false
    private var failedFlag = false
    private var releasedFlag = false
    private var expiresAt: Long? = null

    private val bytesPerSecond: Long = inputSampleRateHz.toLong().coerceAtLeast(1L) * VOICE_DICTATION_PCM16_BYTES_PER_SAMPLE

    private val maxAudioMs: Long =
        when (format) {
            VoiceDictationRetainedAudioFormat.Pcm16 -> VOICE_DICTATION_FALLBACK_PCM_MAX_AUDIO_MS
            VoiceDictationRetainedAudioFormat.Opus -> VOICE_DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS
        }

    /** True once a cap refused audio; what was kept is still a whole (shorter) segment. */
    val capped: Boolean get() = synchronized(lock) { cappedFlag }

    /** True once the segment became unusable (encoder failure, bad packet). */
    val failed: Boolean get() = synchronized(lock) { failedFlag }

    val released: Boolean get() = synchronized(lock) { releasedFlag }

    val expiresAtMs: Long? get() = synchronized(lock) { expiresAt }

    /** Length of the audio kept so far, in ms of input PCM. */
    val bufferedMs: Long get() = synchronized(lock) { inputPcmBytes * 1_000L / bytesPerSecond }

    /** Encoded bytes kept so far (PCM bytes, or framed Opus bytes). */
    val keptByteCount: Int get() = synchronized(lock) { keptBytes }

    /**
     * Accounts one PCM16 chunk from the recorder. In PCM mode the chunk is copied in; in Opus mode
     * only its length is counted (packets arrive via [appendOpusPackets]). Returns `false` when the
     * chunk was not kept (capped, failed, or released).
     */
    fun appendPcm(chunk: ByteArray): Boolean =
        synchronized(lock) {
            if (releasedFlag || cappedFlag || failedFlag) return false
            if (chunk.isEmpty()) return true
            val nextInput = inputPcmBytes + chunk.size
            if (nextInput * 1_000L > maxAudioMs * bytesPerSecond) {
                cappedFlag = true
                return false
            }
            if (format == VoiceDictationRetainedAudioFormat.Pcm16) {
                if (keptBytes.toLong() + chunk.size > VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES) {
                    cappedFlag = true
                    return false
                }
                pcmChunks += chunk.copyOf()
                keptBytes += chunk.size
            }
            inputPcmBytes = nextInput
            true
        }

    /** Keeps encoded Opus packets (Opus mode only). An unusable packet or an overflow fails the segment. */
    fun appendOpusPackets(packets: List<ByteArray>): Boolean =
        synchronized(lock) {
            if (releasedFlag || failedFlag || format != VoiceDictationRetainedAudioFormat.Opus) return false
            for (packet in packets) {
                if (packet.isEmpty()) continue
                if (
                    packet.size > VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES ||
                    keptBytes + 2 + packet.size > VOICE_DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES
                ) {
                    // A dropped packet would silently cut the utterance: the segment is no longer whole.
                    failedFlag = true
                    return false
                }
                opusPackets += packet.copyOf()
                keptBytes += 2 + packet.size
            }
            true
        }

    /** Marks the segment unusable (Opus encoder failure). */
    fun markFailed() {
        synchronized(lock) { failedFlag = true }
    }

    /** Starts the retention TTL at the end of recording (first call wins). */
    fun markEnded(nowMs: Long) {
        synchronized(lock) {
            if (expiresAt == null) expiresAt = nowMs + ttlMs
        }
    }

    fun isExpired(nowMs: Long): Boolean = synchronized(lock) { expiresAt?.let { nowMs >= it } ?: false }

    /** True when the kept audio is a non-empty, usable segment. */
    val uploadable: Boolean
        get() =
            synchronized(lock) {
                !releasedFlag && !failedFlag &&
                    when (format) {
                        VoiceDictationRetainedAudioFormat.Pcm16 -> pcmChunks.isNotEmpty()
                        VoiceDictationRetainedAudioFormat.Opus -> opusPackets.isNotEmpty()
                    }
            }

    /**
     * Builds the upload body as a fresh copy (the retained audio stays for a retry), or `null` when
     * nothing usable is kept.
     */
    fun buildRequest(
        reason: VoiceDictationFallbackReason,
        supersedesSessionId: String?,
    ): VoiceDictationHttpFallbackRequest? =
        synchronized(lock) {
            if (releasedFlag || failedFlag) return null
            when (format) {
                VoiceDictationRetainedAudioFormat.Pcm16 -> {
                    if (pcmChunks.isEmpty()) return null
                    val body = ByteArray(keptBytes)
                    var offset = 0
                    for (chunk in pcmChunks) {
                        chunk.copyInto(body, destinationOffset = offset)
                        offset += chunk.size
                    }
                    VoiceDictationHttpFallbackRequest(
                        contentType = VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM,
                        headers =
                            buildVoiceDictationHttpFallbackHeaders(
                                contentType = VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM,
                                reason = reason,
                                supersedesSessionId = supersedesSessionId,
                                pcmSampleRateHz = inputSampleRateHz,
                            ),
                        body = body,
                    )
                }
                VoiceDictationRetainedAudioFormat.Opus -> {
                    val body = packVoiceDictationOpusFrames(opusPackets) ?: return null
                    if (body.size > VOICE_DICTATION_HTTP_OPUS_MAX_BODY_BYTES) return null
                    VoiceDictationHttpFallbackRequest(
                        contentType = VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES,
                        headers =
                            buildVoiceDictationHttpFallbackHeaders(
                                contentType = VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES,
                                reason = reason,
                                supersedesSessionId = supersedesSessionId,
                                pcmSampleRateHz = null,
                            ),
                        body = body,
                    )
                }
            }
        }

    /** Zeroes and drops all kept audio. Idempotent; nothing is kept afterwards. */
    fun release() {
        synchronized(lock) {
            if (releasedFlag) return
            releasedFlag = true
            pcmChunks.forEach { it.fill(0) }
            pcmChunks.clear()
            opusPackets.forEach { it.fill(0) }
            opusPackets.clear()
            keptBytes = 0
        }
    }
}

/**
 * Bounded hand-off of PCM chunks from the recorder to the retention Opus encoder. It never grows past
 * [capacity] chunks: [offer] fails when the encoder falls that far behind (the caller then stops
 * retaining). Chunks still queued at [cancel] are zeroed.
 */
@RaftCoreInternalApi
class VoiceDictationRetentionPcmQueue(
    val capacity: Int = VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS,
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

/**
 * Process-lifetime memory of each server's last `clientPolicy.httpFallback` and Opus permission, used
 * to decide whether a new session retains audio at all and, when this session's permit failed (so it has
 * no policy), whether it may fall back. A value is trusted for [maxAgeMs] after it was fetched; unknown
 * servers and older values read `false`. Holds no user data.
 */
@RaftCoreInternalApi
class VoiceDictationHttpFallbackGateCache(
    private val maxAgeMs: Long = VOICE_DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS,
) {
    private class Entry(val httpFallback: Boolean, val opusAllowed: Boolean, val recordedAtMs: Long)

    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<String, Entry>()

    fun record(
        serverId: String,
        httpFallback: Boolean,
        opusAllowed: Boolean,
        nowMs: Long,
    ) {
        synchronized(lock) {
            entries.remove(serverId)
            while (entries.size >= MAX_ENTRIES) {
                val oldest = entries.keys.firstOrNull() ?: break
                entries.remove(oldest)
            }
            entries[serverId] = Entry(httpFallback, opusAllowed, nowMs)
        }
    }

    /** Records a `voice_dictation_http_fallback_disabled` answer. */
    fun recordDisabled(serverId: String, nowMs: Long) {
        synchronized(lock) {
            val previous = entries[serverId]
            entries[serverId] = Entry(httpFallback = false, opusAllowed = previous?.opusAllowed ?: false, recordedAtMs = nowMs)
        }
    }

    /** The server's `httpFallback` when fetched within [maxAgeMs] of [nowMs]; otherwise `false`. */
    fun lastKnown(serverId: String, nowMs: Long): Boolean = synchronized(lock) { freshLocked(serverId, nowMs)?.httpFallback ?: false }

    /** The server's `opusAllowed` when fetched within [maxAgeMs] of [nowMs]; otherwise `false`. */
    fun lastKnownOpusAllowed(serverId: String, nowMs: Long): Boolean =
        synchronized(lock) { freshLocked(serverId, nowMs)?.opusAllowed ?: false }

    private fun freshLocked(serverId: String, nowMs: Long): Entry? =
        entries[serverId]?.takeIf { nowMs >= it.recordedAtMs && nowMs - it.recordedAtMs <= maxAgeMs }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    companion object {
        private const val MAX_ENTRIES = 32

        val Process: VoiceDictationHttpFallbackGateCache = VoiceDictationHttpFallbackGateCache()
    }
}

/** [VoiceDictationHttpUploader] over a Ktor [HttpClient]: `POST` with `Authorization: Bearer` only. */
@RaftCoreInternalApi
class KtorVoiceDictationHttpUploader(
    private val httpClientProvider: () -> HttpClient,
    private val timeoutMs: Long = VOICE_DICTATION_HTTP_UPLOAD_TIMEOUT_MS,
) : VoiceDictationHttpUploader {
    override suspend fun upload(
        url: String,
        permit: String,
        request: VoiceDictationHttpFallbackRequest,
    ): VoiceDictationHttpUploadResponse {
        val result =
            withTimeoutOrNull(timeoutMs) {
                val response =
                    httpClientProvider().post(url) {
                        header(HttpHeaders.Authorization, "Bearer $permit")
                        for ((name, value) in request.headers) {
                            header(name, value)
                        }
                        contentType(ContentType.parse(request.contentType))
                        setBody(request.body)
                    }
                val statusCode = response.status.value
                val bodyText =
                    try {
                        response.bodyAsText()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Throwable) {
                        if (statusCode == 200) throw failure
                        null
                    }
                VoiceDictationHttpUploadResponse(statusCode = statusCode, bodyText = bodyText)
            }
        return result ?: throw VoiceDictationHttpUploadTimeoutException()
    }
}

/** Thrown by [KtorVoiceDictationHttpUploader] when an upload outlives its timeout. */
@RaftCoreInternalApi
class VoiceDictationHttpUploadTimeoutException : RuntimeException("voice_dictation_http_upload_timeout")
