package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS
import build.raft.dictation.core.DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES
import build.raft.dictation.core.DICTATION_FALLBACK_PCM_MAX_AUDIO_MS
import build.raft.dictation.core.DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS
import build.raft.dictation.core.DICTATION_FALLBACK_RETENTION_TTL_MS
import build.raft.dictation.core.DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES
import build.raft.dictation.core.DICTATION_HTTP_CONTENT_TYPE_PCM
import build.raft.dictation.core.DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS
import build.raft.dictation.core.DICTATION_HTTP_HEADER_FALLBACK_REASON
import build.raft.dictation.core.DICTATION_HTTP_HEADER_RESUME_ATTEMPTS
import build.raft.dictation.core.DICTATION_HTTP_HEADER_RESUME_TOKEN
import build.raft.dictation.core.DICTATION_HTTP_HEADER_SAMPLE_RATE
import build.raft.dictation.core.DICTATION_HTTP_HEADER_SUPERSEDES_SESSION
import build.raft.dictation.core.DICTATION_HTTP_HEADER_TRACEPARENT
import build.raft.dictation.core.DICTATION_HTTP_OPUS_MAX_BODY_BYTES
import build.raft.dictation.core.DICTATION_HTTP_OPUS_MAX_PACKET_BYTES
import build.raft.dictation.core.DICTATION_HTTP_PCM_MAX_BODY_BYTES
import build.raft.dictation.core.DICTATION_HTTP_UPLOAD_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_MAX_PENDING_FALLBACKS
import build.raft.dictation.core.DictationErrorCode
import build.raft.dictation.core.DictationFallbackAttempt
import build.raft.dictation.core.DictationFallbackReason
import build.raft.dictation.core.DictationFallbackResult
import build.raft.dictation.core.DictationHttpFallbackGateCache
import build.raft.dictation.core.DictationHttpFallbackRequest
import build.raft.dictation.core.DictationHttpTranscript
import build.raft.dictation.core.DictationHttpUploadOutcome
import build.raft.dictation.core.DictationHttpUploadResponse
import build.raft.dictation.core.DictationOpusPackResult
import build.raft.dictation.core.DictationRetainedAudio
import build.raft.dictation.core.DictationRetainedAudioFormat
import build.raft.dictation.core.DictationRetentionPcmQueue
import build.raft.dictation.core.DictationTransport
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

// Weak-network whole-utterance HTTP fallback (`#wg-live:#42`). The wire pieces, retained audio,
// retention queue, and gate cache live in :dictation-core (`DictationHttpFallback.kt`); this file
// keeps the old names and the Ktor uploader.

/** `transport` on `slock.composer.voice_dictation_session`. */
@RaftCoreInternalApi
typealias VoiceDictationTransport = DictationTransport

/** Why a session fell back to `POST /v1/dictate` (`X-Holt-Fallback-Reason`, telemetry `fallback_reason`). */
@RaftCoreInternalApi
typealias VoiceDictationFallbackReason = DictationFallbackReason

/** Which attempt produced the fallback result (telemetry `fallback_attempt`). */
@RaftCoreInternalApi
typealias VoiceDictationFallbackAttempt = DictationFallbackAttempt

/** How the fallback ended (telemetry `fallback_result`). */
@RaftCoreInternalApi
typealias VoiceDictationFallbackResult = DictationFallbackResult

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES: String = DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM: String = DICTATION_HTTP_CONTENT_TYPE_PCM

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON: String = DICTATION_HTTP_HEADER_FALLBACK_REASON

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION: String = DICTATION_HTTP_HEADER_SUPERSEDES_SESSION

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_RESUME_TOKEN: String = DICTATION_HTTP_HEADER_RESUME_TOKEN

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_RESUME_ATTEMPTS: String = DICTATION_HTTP_HEADER_RESUME_ATTEMPTS

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE: String = DICTATION_HTTP_HEADER_SAMPLE_RATE

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_HEADER_TRACEPARENT: String = DICTATION_HTTP_HEADER_TRACEPARENT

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

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS: Long = DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS

@RaftCoreInternalApi
const val VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS: Int = DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS

@RaftCoreInternalApi
const val VOICE_DICTATION_MAX_PENDING_FALLBACKS: Int = DICTATION_MAX_PENDING_FALLBACKS

@RaftCoreInternalApi
const val VOICE_DICTATION_HTTP_UPLOAD_TIMEOUT_MS: Long = DICTATION_HTTP_UPLOAD_TIMEOUT_MS

@RaftCoreInternalApi
fun voiceDictationHttpFallbackSupersedesSession(
    reason: VoiceDictationFallbackReason,
    originalReason: VoiceDictationFallbackReason,
    wsSessionId: String?,
): String? = dictationHttpFallbackSupersedesSession(reason = reason, originalReason = originalReason, wsSessionId = wsSessionId)

/**
 * The `application/vnd.holt.opus-frames` body for [packets], or `null` when a packet is empty,
 * larger than [VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES], starts with a container header, or
 * when there is nothing to send.
 */
@RaftCoreInternalApi
fun packVoiceDictationOpusFrames(packets: List<ByteArray>): ByteArray? =
    if (packets.isEmpty()) {
        null
    } else {
        (packDictationOpusFrames(packets) as? DictationOpusPackResult.Packed)?.bytes
    }

@RaftCoreInternalApi
typealias VoiceDictationHttpFallbackRequest = DictationHttpFallbackRequest

@RaftCoreInternalApi
fun buildVoiceDictationHttpFallbackHeaders(
    contentType: String,
    reason: VoiceDictationFallbackReason,
    supersedesSessionId: String?,
    pcmSampleRateHz: Int?,
    traceId: String? = null,
    resumeToken: String? = null,
    resumeAttempts: Int? = null,
): List<Pair<String, String>> =
    buildDictationHttpFallbackHeaders(
        contentType = contentType,
        reason = reason,
        supersedesSessionId = supersedesSessionId,
        pcmSampleRateHz = pcmSampleRateHz,
        traceId = traceId,
        resumeToken = resumeToken,
        resumeAttempts = resumeAttempts,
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
     * [serverTimeout] marks `504` (transcription outlived its budget): one manual retry at most.
     */
    data class Retryable(
        val statusCode: Int?,
        val serverTimeout: Boolean = false,
        val errorCode: DictationErrorCode = DictationErrorCode.Unavailable,
        val retryAfterSeconds: Int? = null,
    ) : VoiceDictationHttpUploadOutcome

    /** Other `4xx` responses: permanent (`404`, `415`, `400 E_INVALID`) vs non-permanent (`401`, `403`). */
    data class Rejected(
        val statusCode: Int,
        val errorCode: DictationErrorCode = DictationErrorCode.Unavailable,
        val permanent: Boolean = false,
    ) : VoiceDictationHttpUploadOutcome
}

/** The app's name for a core [DictationHttpUploadOutcome] (same cases, same fields). */
@RaftCoreInternalApi
fun DictationHttpUploadOutcome.toVoiceDictationHttpUploadOutcome(): VoiceDictationHttpUploadOutcome =
    when (this) {
        is DictationHttpUploadOutcome.Ok -> VoiceDictationHttpUploadOutcome.Ok(transcript)
        is DictationHttpUploadOutcome.TooLong -> VoiceDictationHttpUploadOutcome.TooLong(statusCode)
        DictationHttpUploadOutcome.QuotaExceeded -> VoiceDictationHttpUploadOutcome.QuotaExceeded
        is DictationHttpUploadOutcome.Retryable ->
            VoiceDictationHttpUploadOutcome.Retryable(
                statusCode = statusCode,
                serverTimeout = serverTimeout,
                errorCode = errorCode,
                retryAfterSeconds = retryAfterSeconds,
            )
        is DictationHttpUploadOutcome.Rejected ->
            VoiceDictationHttpUploadOutcome.Rejected(
                statusCode = statusCode,
                errorCode = errorCode,
                permanent = permanent,
            )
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

/** Bounded hand-off of PCM chunks from the recorder to the retention Opus encoder. */
@RaftCoreInternalApi
typealias VoiceDictationRetentionPcmQueue = DictationRetentionPcmQueue

/** Process-lifetime memory of each server's last `clientPolicy.httpFallback` and Opus permission. */
@RaftCoreInternalApi
typealias VoiceDictationHttpFallbackGateCache = DictationHttpFallbackGateCache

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
                val retryAfterHeader = response.headers[HttpHeaders.RetryAfter]
                val responseHeaders =
                    if (retryAfterHeader != null) mapOf(HttpHeaders.RetryAfter to retryAfterHeader) else emptyMap()
                VoiceDictationHttpUploadResponse(statusCode = statusCode, bodyText = bodyText, headers = responseHeaders)
            }
        return result ?: throw VoiceDictationHttpUploadTimeoutException()
    }
}

/** Thrown by [KtorVoiceDictationHttpUploader] when an upload outlives its timeout. */
@RaftCoreInternalApi
class VoiceDictationHttpUploadTimeoutException : RuntimeException("voice_dictation_http_upload_timeout")
