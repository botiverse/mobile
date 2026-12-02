package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS
import build.raft.dictation.core.DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES
import build.raft.dictation.core.DICTATION_FALLBACK_PCM_MAX_AUDIO_MS
import build.raft.dictation.core.DICTATION_FALLBACK_RETENTION_TTL_MS
import build.raft.dictation.core.DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES
import build.raft.dictation.core.DICTATION_HTTP_CONTENT_TYPE_PCM
import build.raft.dictation.core.DICTATION_HTTP_HEADER_FALLBACK_REASON
import build.raft.dictation.core.DICTATION_HTTP_HEADER_SAMPLE_RATE
import build.raft.dictation.core.DICTATION_HTTP_HEADER_SUPERSEDES_SESSION
import build.raft.dictation.core.DICTATION_HTTP_OPUS_MAX_BODY_BYTES
import build.raft.dictation.core.DICTATION_HTTP_OPUS_MAX_PACKET_BYTES
import build.raft.dictation.core.DICTATION_HTTP_PCM_MAX_BODY_BYTES
import build.raft.dictation.core.DICTATION_HTTP_UPLOAD_TIMEOUT_MS
import build.raft.dictation.core.DictationFallbackReason
import build.raft.dictation.core.DictationHttpFallbackRequest
import build.raft.dictation.core.DictationHttpTranscript
import build.raft.dictation.core.DictationHttpUploadOutcome
import build.raft.dictation.core.DictationHttpUploadResponse
import build.raft.dictation.core.DictationOpusPackResult
import build.raft.dictation.core.DictationRetainedAudio
import build.raft.dictation.core.DictationRetainedAudioFormat
import build.raft.dictation.core.buildDictationHttpFallbackHeaders
import build.raft.dictation.core.classifyDictationHttpUpload
import build.raft.dictation.core.dictationHttpFallbackSupersedesSession
import build.raft.dictation.core.isValidDictationHttpUrl
import build.raft.dictation.core.packDictationOpusFrames
import build.raft.dictation.core.parseDictationHttpErrorCode
import build.raft.dictation.core.parseDictationHttpTranscript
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

// Weak-network whole-utterance HTTP fallback (`#wg-live:#42`, contract
// `botiverse/slock/docs/contracts/voice-dictation-v2.md` §Weak-network HTTP whole-utterance fallback,
// slock #17767, holt-live raft-deck #2722). When the dictation WebSocket cannot connect, drops
// mid-recording, or never answers `done` after `stop`, and the permit's
// `clientPolicy.httpFallback` is `true`, the client mints a `v: 2, mode: "http"` permit and uploads the
// whole utterance it kept in memory to `POST <url>` (`/v1/dictate`) in one request.
//
// Privacy: retained audio lives only in process memory, is zeroed on release, and never reaches disk,
// logs, crash reports, or telemetry. Telemetry carries closed-set enums and whole numbers only.
//
// The wire pieces (headers, the `200` body, answer classification, retained audio) moved to
// :dictation-core (`DictationHttpFallback.kt`); the old names below forward to them.

/** `transport` on `slock.composer.voice_dictation_session`. */
@RaftCoreInternalApi
enum class VoiceDictationTransport(val wire: String) {
    Ws("ws"),
    HttpFallback("http_fallback"),
}

/** Why a session fell back to `POST /v1/dictate` (`X-Holt-Fallback-Reason`, telemetry `fallback_reason`). */
@RaftCoreInternalApi
typealias VoiceDictationFallbackReason = DictationFallbackReason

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

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES: String = DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM: String = DICTATION_HTTP_CONTENT_TYPE_PCM

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON: String = DICTATION_HTTP_HEADER_FALLBACK_REASON

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION: String = DICTATION_HTTP_HEADER_SUPERSEDES_SESSION

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE: String = DICTATION_HTTP_HEADER_SAMPLE_RATE

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_OPUS_MAX_BODY_BYTES: Int = DICTATION_HTTP_OPUS_MAX_BODY_BYTES

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES: Int = DICTATION_HTTP_PCM_MAX_BODY_BYTES

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES: Int = DICTATION_HTTP_OPUS_MAX_PACKET_BYTES

@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_RETENTION_TTL_MS: Long = DICTATION_FALLBACK_RETENTION_TTL_MS

@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS: Long = DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS

@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES: Int = DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES

@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_PCM_MAX_AUDIO_MS: Long = DICTATION_FALLBACK_PCM_MAX_AUDIO_MS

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

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_UPLOAD_TIMEOUT_MS: Long = DICTATION_HTTP_UPLOAD_TIMEOUT_MS

@RaftCoreInternalApi
fun voiceDictationHttpFallbackSupersedesSession(
    reason: VoiceDictationFallbackReason,
    originalReason: VoiceDictationFallbackReason,
    wsSessionId: String?,
): String? = dictationHttpFallbackSupersedesSession(reason = reason, originalReason = originalReason, wsSessionId = wsSessionId)

/**
 * The `application/vnd.holt.opus-frames` body for [packets], or `null` when a packet is empty or larger
 * than [VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES], or when there is nothing to send.
 */
@RaftCoreInternalApi
fun packVoiceDictationOpusFrames(packets: List<ByteArray>): ByteArray? =
    (packDictationOpusFrames(packets) as? DictationOpusPackResult.Packed)?.bytes

@RaftCoreInternalApi
typealias VoiceDictationHttpFallbackRequest = DictationHttpFallbackRequest

@RaftCoreInternalApi
fun buildVoiceDictationHttpFallbackHeaders(
    contentType: String,
    reason: VoiceDictationFallbackReason,
    supersedesSessionId: String?,
    pcmSampleRateHz: Int?,
): List<Pair<String, String>> =
    buildDictationHttpFallbackHeaders(
        contentType = contentType,
        reason = reason,
        supersedesSessionId = supersedesSessionId,
        pcmSampleRateHz = pcmSampleRateHz,
    )

/** Raw `POST /v1/dictate` answer handed back by a [VoiceDictationHttpUploader]. */
@RaftCoreInternalApi
typealias VoiceDictationHttpUploadResponse = DictationHttpUploadResponse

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
typealias VoiceDictationHttpTranscript = DictationHttpTranscript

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

/** The app's name for a core [DictationHttpUploadOutcome] (same cases, same fields). */
@RaftCoreInternalApi
fun DictationHttpUploadOutcome.toVoiceDictationHttpUploadOutcome(): VoiceDictationHttpUploadOutcome =
    when (this) {
        is DictationHttpUploadOutcome.Ok -> VoiceDictationHttpUploadOutcome.Ok(transcript)
        is DictationHttpUploadOutcome.TooLong -> VoiceDictationHttpUploadOutcome.TooLong(statusCode)
        DictationHttpUploadOutcome.QuotaExceeded -> VoiceDictationHttpUploadOutcome.QuotaExceeded
        is DictationHttpUploadOutcome.Retryable -> VoiceDictationHttpUploadOutcome.Retryable(statusCode, serverTimeout = serverTimeout)
        is DictationHttpUploadOutcome.Rejected -> VoiceDictationHttpUploadOutcome.Rejected(statusCode)
    }

/** Strictly parses the `200` body `{ text, raw_text?, duration_ms, refined, session_id }`; `null` when malformed. */
@RaftCoreInternalApi
fun parseVoiceDictationHttpTranscript(bodyText: String?): VoiceDictationHttpTranscript? = parseDictationHttpTranscript(bodyText)

/** Reads holt-live's `{ "error": { "code": "E_..." } }` refusal code. */
@RaftCoreInternalApi
fun parseVoiceDictationHttpErrorCode(bodyText: String?): String? = parseDictationHttpErrorCode(bodyText)

/** Maps an upload answer to a [VoiceDictationHttpUploadOutcome]. */
@RaftCoreInternalApi
fun classifyVoiceDictationHttpUpload(response: VoiceDictationHttpUploadResponse): VoiceDictationHttpUploadOutcome =
    classifyDictationHttpUpload(response).toVoiceDictationHttpUploadOutcome()

/**
 * Validates the `https://.../v1/dictate` URL of a `mode: "http"` permit with the core check
 * ([isValidDictationHttpUrl]); the app never accepts plaintext `http://`, not even on localhost.
 */
@RaftCoreInternalApi
fun isValidVoiceDictationHttpUrl(raw: String?): Boolean = isValidDictationHttpUrl(raw, allowInsecureLocalhost = false)

/** Which body a retained segment uploads as. */
@RaftCoreInternalApi
typealias VoiceDictationRetainedAudioFormat = DictationRetainedAudioFormat

/** Memory-only, capped store of one dictation segment for the HTTP fallback. */
@RaftCoreInternalApi
typealias VoiceDictationRetainedAudio = DictationRetainedAudio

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
