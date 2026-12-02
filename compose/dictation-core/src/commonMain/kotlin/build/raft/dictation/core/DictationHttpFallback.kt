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

/** Server body cap for `application/vnd.holt.opus-frames` (2.5 MiB); larger bodies get `413`. */
const val DICTATION_HTTP_OPUS_MAX_BODY_BYTES: Int = 2_621_440

/** Server body cap for `audio/pcm` (6 MiB); larger bodies get `413`. */
const val DICTATION_HTTP_PCM_MAX_BODY_BYTES: Int = 6_291_456

/** Retention TTL after release; the retry entry disappears with it and is never extended. */
const val DICTATION_FALLBACK_RETENTION_TTL_MS: Long = 180_000L

/** Opus retention cap by audio length (about 10 minutes). */
const val DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS: Long = 600_000L

/** Opus retention cap by framed bytes (about 2 MiB, under the 2.5 MiB wire cap). */
const val DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES: Int = 2_097_152

/** PCM retention cap by audio length (3 minutes; 16 kHz mono stays under the 6 MiB wire cap). */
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
    val id = normalizeDictationSessionId(wsSessionId) ?: return null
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
}

/**
 * Builds the request headers for one upload: `X-Holt-Fallback-Reason` always; `X-Holt-Supersedes-Session`
 * when [supersedesSessionId] is a well-formed session id ([normalizeDictationSessionId]);
 * `X-Audio-Sample-Rate` only for `audio/pcm` (Opus frames carry their
 * own rate and must not send it).
 */
fun buildDictationHttpFallbackHeaders(
    contentType: String,
    reason: DictationFallbackReason,
    supersedesSessionId: String?,
    pcmSampleRateHz: Int?,
): List<Pair<String, String>> =
    buildList {
        add(DICTATION_HTTP_HEADER_FALLBACK_REASON to reason.wire)
        normalizeDictationSessionId(supersedesSessionId)?.let { add(DICTATION_HTTP_HEADER_SUPERSEDES_SESSION to it) }
        if (contentType == DICTATION_HTTP_CONTENT_TYPE_PCM && pcmSampleRateHz != null) {
            add(DICTATION_HTTP_HEADER_SAMPLE_RATE to pcmSampleRateHz.toString())
        }
    }

/** Raw `POST /v1/dictate` answer handed back by the app's uploader. */
data class DictationHttpUploadResponse(
    val statusCode: Int,
    val bodyText: String?,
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

    /** `429 E_QUOTA`: daily quota is gone; retrying will not help today. */
    data object QuotaExceeded : DictationHttpUploadOutcome

    /**
     * Network error, timeout, `5xx`, `429 E_BUSY`, or an unreadable answer: a later retry may work.
     * [serverTimeout] marks `504 E_TIMEOUT` (transcription outlived its budget): one manual retry at most.
     */
    data class Retryable(val statusCode: Int?, val serverTimeout: Boolean = false) : DictationHttpUploadOutcome

    /** Any other `4xx` (bad permit, bad request): this upload is rejected, a new permit may work. */
    data class Rejected(val statusCode: Int) : DictationHttpUploadOutcome
}

private val dictationHttpJson = Json { ignoreUnknownKeys = true }

/** Strictly parses the `200` body `{ text, raw_text?, duration_ms, refined, session_id }`; `null` when malformed. */
fun parseDictationHttpTranscript(bodyText: String?): DictationHttpTranscript? {
    if (bodyText.isNullOrBlank()) return null
    val root = runCatching { dictationHttpJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val text = (root["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
    val durationMs = (root["duration_ms"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.coerceAtLeast(0L) ?: 0L
    val refined = (root["refined"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: false
    val rawText = (root["raw_text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    val sessionId =
        (root["session_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.takeIf { it.isNotBlank() && it.length <= DICTATION_SESSION_ID_MAX_CHARS }
    return DictationHttpTranscript(
        text = text,
        rawText = rawText,
        durationMs = durationMs,
        refined = refined,
        sessionId = sessionId,
    )
}

/** Reads holt-live's `{ "error": { "code": "E_..." } }` refusal code. */
fun parseDictationHttpErrorCode(bodyText: String?): String? {
    if (bodyText.isNullOrBlank()) return null
    val root = runCatching { dictationHttpJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val error = root["error"] as? JsonObject ?: return null
    return (error["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.length <= 64 }
}

/** Maps an upload answer to a [DictationHttpUploadOutcome]. */
fun classifyDictationHttpUpload(response: DictationHttpUploadResponse): DictationHttpUploadOutcome {
    val status = response.statusCode
    if (status == 200) {
        val transcript = parseDictationHttpTranscript(response.bodyText) ?: return DictationHttpUploadOutcome.Retryable(status)
        return DictationHttpUploadOutcome.Ok(transcript)
    }
    val code = parseDictationHttpErrorCode(response.bodyText)
    return when {
        status == 413 -> DictationHttpUploadOutcome.TooLong(status)
        status == 400 && code == "E_DURATION_EXCEEDED" -> DictationHttpUploadOutcome.TooLong(status)
        status == 429 && code == "E_QUOTA" -> DictationHttpUploadOutcome.QuotaExceeded
        status == 504 && code == "E_TIMEOUT" -> DictationHttpUploadOutcome.Retryable(status, serverTimeout = true)
        status == 429 || status == 408 || status >= 500 -> DictationHttpUploadOutcome.Retryable(status)
        status in 400..499 -> DictationHttpUploadOutcome.Rejected(status)
        else -> DictationHttpUploadOutcome.Retryable(status)
    }
}

/** Which body a retained segment uploads as. */
enum class DictationRetainedAudioFormat {
    Pcm16,
    Opus,
}

/**
 * Memory-only, capped store of one dictation segment for the HTTP fallback.
 *
 * - [DictationRetainedAudioFormat.Pcm16]: keeps the recorder's PCM16 chunks, up to
 *   [DICTATION_FALLBACK_PCM_MAX_AUDIO_MS] and [DICTATION_HTTP_PCM_MAX_BODY_BYTES].
 * - [DictationRetainedAudioFormat.Opus]: counts the PCM input and keeps the encoded packets, up to
 *   [DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS] and [DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES].
 *
 * At a cap it keeps what it has and refuses more ([capped]); the caller ends the recording there or,
 * while the WebSocket still streams, gives the segment up. An encoder failure or an unusable packet
 * makes it [failed]. [release] zeroes and drops everything; nothing is kept afterwards.
 * [expiresAtMs] starts at [markEnded] (the end of recording) and is never extended.
 */
class DictationRetainedAudio(
    val format: DictationRetainedAudioFormat,
    /** Recorder rate of the PCM16 input (and of the PCM upload). */
    val inputSampleRateHz: Int,
    private val ttlMs: Long = DICTATION_FALLBACK_RETENTION_TTL_MS,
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

    private val bytesPerSecond: Long = inputSampleRateHz.toLong().coerceAtLeast(1L) * DICTATION_PCM16_BYTES_PER_SAMPLE

    private val maxAudioMs: Long =
        when (format) {
            DictationRetainedAudioFormat.Pcm16 -> DICTATION_FALLBACK_PCM_MAX_AUDIO_MS
            DictationRetainedAudioFormat.Opus -> DICTATION_FALLBACK_OPUS_MAX_AUDIO_MS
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
            if (format == DictationRetainedAudioFormat.Pcm16) {
                if (keptBytes.toLong() + chunk.size > DICTATION_HTTP_PCM_MAX_BODY_BYTES) {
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
            if (releasedFlag || failedFlag || format != DictationRetainedAudioFormat.Opus) return false
            for (packet in packets) {
                if (packet.isEmpty()) continue
                if (
                    packet.size > DICTATION_HTTP_OPUS_MAX_PACKET_BYTES ||
                    keptBytes + 2 + packet.size > DICTATION_FALLBACK_OPUS_MAX_FRAMED_BYTES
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
    ): DictationHttpFallbackRequest? =
        synchronized(lock) {
            if (releasedFlag || failedFlag) return null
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
                            ),
                        body = body,
                    )
                }
                DictationRetainedAudioFormat.Opus -> {
                    val body = (packDictationOpusFrames(opusPackets) as? DictationOpusPackResult.Packed)?.bytes ?: return null
                    if (body.size > DICTATION_HTTP_OPUS_MAX_BODY_BYTES) return null
                    DictationHttpFallbackRequest(
                        contentType = DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES,
                        headers =
                            buildDictationHttpFallbackHeaders(
                                contentType = DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES,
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
