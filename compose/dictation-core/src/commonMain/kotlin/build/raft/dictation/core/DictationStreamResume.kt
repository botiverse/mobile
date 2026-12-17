package build.raft.dictation.core

import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

// Voice dictation WebSocket disconnect-resume protocol primitives (`#wg-live:#85`, `@holtjs/live@0.7.1`,
// `dictation-resume-protocol.md`, `vectors/dictation/ws-v2-resume.vectors.json`).
//
// Security invariant: resume tokens (`hrt1.<kid>.<body>.<sig>`) are opaque signed secrets and MUST NEVER
// be logged, printed in error messages, or emitted in telemetry/diagnostics. Every model below overrides
// `toString()` to redact tokens and transcript text.

/** Maximum wire character length of a resume token (`hrt1.<kid>.<body>.<sig>`). */
const val DICTATION_RESUME_TOKEN_MAX_CHARS: Int = 2_048

/** Wire pattern for an opaque server-signed resume token (`hrt1.<kid>.<body>.<sig>`). */
private val DICTATION_RESUME_TOKEN_PATTERN =
    Regex("^hrt1\\.[A-Za-z0-9_-]{1,32}\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$")

/** Wire pattern for a session segment lease: `<session_id>` (seg 0) or `<session_id>.r<n>` (resumed seg). */
private val DICTATION_SEGMENT_LEASE_PATTERN =
    Regex("^[A-Za-z0-9_-]{16,32}(\\.r\\d{1,2})?$")

/** Client overlap before server watermark (`from_ms = max(0, wm_ms - 300)`). */
const val DICTATION_RESUME_FROM_OVERLAP_MS: Long = 300L

/** Maximum overlap accepted by the server before the token watermark (`[wm - 1500, wm]`). */
const val DICTATION_RESUME_SERVER_OVERLAP_MAX_MS: Long = 1_500L

/** Maximum Unicode code points carried by `resume.prior_tail`. */
const val DICTATION_RESUME_PRIOR_TAIL_MAX_CODE_POINTS: Int = 500

/**
 * Minimum wait (ms) for `ready` after sending a resume `start` frame (server takeover wait up to 3 s + store).
 */
const val DICTATION_RESUME_READY_WAIT_MS: Long = 5_000L

/** Maximum retries after the initial attempt per disconnect drop (5 attempts total: 0..4). */
const val DICTATION_RESUME_MAX_RETRIES: Int = 4

/** Base backoff delays (ms) before attempt index 0..4 (`±20%` jitter applied to non-zero delays). */
internal val DICTATION_RESUME_BACKOFF_MS: LongArray = longArrayOf(0L, 250L, 1_000L, 2_000L, 4_000L)

/** Symmetric jitter fraction applied to non-zero resume backoff delays (`±20%`). */
const val DICTATION_RESUME_JITTER: Double = 0.2

/** Default bounded audio ring size (ms) retained for mid-stream disconnect-resume. */
const val DICTATION_RESUME_DEFAULT_MAX_BUFFER_MS: Long = 60_000L

/** Minimum clamped audio ring size (ms) for disconnect-resume. */
const val DICTATION_RESUME_MIN_BUFFER_MS: Long = 10_000L

/** Maximum clamped audio ring size (ms) for disconnect-resume. */
const val DICTATION_RESUME_MAX_BUFFER_MS: Long = 180_000L

/** Default per-drop reconnect time budget (ms). */
const val DICTATION_RESUME_DEFAULT_BUDGET_MS: Long = 12_000L

/** Minimum clamped per-drop reconnect time budget (ms). */
const val DICTATION_RESUME_MIN_BUDGET_MS: Long = 1_000L

/** Maximum clamped per-drop reconnect time budget (ms). */
const val DICTATION_RESUME_MAX_BUDGET_MS: Long = 60_000L

/** Max integer ms value accepted by `resume.from_ms`. */
const val DICTATION_RESUME_MAX_FROM_MS: Long = 1_800_000L

/** Max integer ms value accepted by `resume.replay_ms` / `resume.gap_ms`. */
const val DICTATION_RESUME_TELEMETRY_MAX_MS: Long = 3_600_000L

/** Max 1-based attempt number accepted by `resume.attempt`. */
const val DICTATION_RESUME_MAX_ATTEMPT: Int = 100

/** Max UTF-16 length accepted by `resume.prior_chars`. */
const val DICTATION_RESUME_MAX_PRIOR_CHARS: Int = 1_000_000

/** Replay chunk size pushed from the resume ring onto the wire (100 ms of 16 kHz mono PCM16). */
const val DICTATION_RESUME_PUMP_CHUNK_BYTES: Int = 3_200

/** Optional HTTP fallback header carrying the latest segment's opaque `hrt1.` resume token. */
const val DICTATION_HTTP_HEADER_RESUME_TOKEN: String = "X-Holt-Resume-Token"

/** Optional HTTP fallback header carrying the session's total WS resume attempts (`0..99`). */
const val DICTATION_HTTP_HEADER_RESUME_ATTEMPTS: String = "X-Holt-Resume-Attempts"

/** Short RFC 6455 close reason sent when replacing a dropped socket for stream resume. */
const val DICTATION_CLOSE_REASON_RESUME: String = "resume"

/** Short RFC 6455 close reason sent when cleaning up a failed resume attempt socket. */
const val DICTATION_CLOSE_REASON_RESUME_FAILED: String = "resume_failed"

/** UI-facing state transitions for mid-stream disconnect-resume. */
enum class DictationResumeState(val wire: String) {
    Reconnecting("reconnecting"),
    Resumed("resumed"),
    GaveUp("gave_up"),
}

/** Closed `resume_outcome` enum emitted on `slock.composer.voice_dictation_session` (`#wg-live:#85`). */
enum class DictationResumeOutcome(val wire: String) {
    None("none"),
    Resumed("resumed"),
    GaveUpBudget("gave_up_budget"),
    GaveUpRefused("gave_up_refused"),
    Overflow("overflow"),
    HardError("hard_error"),
    UserStopped("user_stopped"),
    ;

    companion object {
        fun fromWire(raw: String?): DictationResumeOutcome? =
            entries.firstOrNull { it.wire == raw }
    }
}

/** Closed server refusal reasons for `{ "deck": "error", "code": "resume_refused", "why": ... }` (+ `"quota"`). */
enum class DictationResumeRefusalReason(val wire: String) {
    Disabled("disabled"),
    Token("token"),
    Expired("expired"),
    Mismatch("mismatch"),
    Max("max"),
    Replayed("replayed"),
    Overlap("overlap"),
    Store("store"),
    PrevBusy("prev_busy"),
    Quota("quota"),
    ;

    companion object {
        private val BY_MESSAGE: Map<String, DictationResumeRefusalReason> =
            mapOf(
                "resume is not enabled for this stream" to Disabled,
                "invalid resume token" to Token,
                "resume token expired" to Expired,
                "resume token does not match this permit" to Mismatch,
                "too many resumes for this session" to Max,
                "this resume token was used already" to Replayed,
                "from_ms is outside the resumable range" to Overlap,
                "try again" to Store,
                "the previous stream is still ending: try again" to PrevBusy,
            )

        fun fromWire(raw: String?): DictationResumeRefusalReason? =
            entries.firstOrNull { it.wire == raw }

        /** Parses 0.7.1 `why` first, falling back to 0.7.0 exact English refusal messages. */
        fun fromWireOrMessage(
            why: String?,
            message: String?,
        ): DictationResumeRefusalReason? = fromWire(why) ?: message?.let(BY_MESSAGE::get)
    }
}

/** Classification of a server `{ "deck": "error" }` frame with respect to disconnect-resume. */
enum class DictationResumeErrorVerdict {
    /** Hard terminal error: never resume (and on a resume attempt, give up immediately). */
    Hard,

    /** Retryable resume refusal (`store` or `prev_busy`): back off and try again within budget. */
    Retry,

    /** Transient server/upstream error (e.g. `unavailable` during drain, or unknown): resumable/retryable. */
    Resumable,
}

private val DICTATION_RESUME_HARD_CODES: Set<String> =
    setOf(
        "quota_exceeded",
        "session_limit_reached",
        "busy",
        "rate_limited",
        "invalid_permit",
        "protocol_error",
        "resume_refused",
    )

private val DICTATION_RESUME_RETRYABLE_REFUSALS: Set<DictationResumeRefusalReason> =
    setOf(
        DictationResumeRefusalReason.Store,
        DictationResumeRefusalReason.PrevBusy,
    )

/**
 * Classifies a server error frame for disconnect-resume (mirrors `classifyDictationResumeError` in `@holtjs/live@0.7.1`).
 */
fun classifyDictationResumeError(
    codeRaw: String?,
    why: DictationResumeRefusalReason? = null,
): DictationResumeErrorVerdict {
    val code = codeRaw?.trim()?.lowercase().orEmpty()
    if (code == "resume_refused") {
        return if (why != null && why in DICTATION_RESUME_RETRYABLE_REFUSALS) {
            DictationResumeErrorVerdict.Retry
        } else {
            DictationResumeErrorVerdict.Hard
        }
    }
    return if (code in DICTATION_RESUME_HARD_CODES) {
        DictationResumeErrorVerdict.Hard
    } else {
        DictationResumeErrorVerdict.Resumable
    }
}

/** Strict client `start.resume` payload (`dictation-resume-protocol.md` §5.3). */
data class DictationResumeStartPayload(
    val rt: String,
    val fromMs: Long,
    val replayMs: Long,
    val gapMs: Long,
    val attempt: Int,
    val priorChars: Int,
    val priorTail: String? = null,
) {
    /** Never expose opaque resume tokens or prior transcript text in logs/assertions. */
    override fun toString(): String =
        "DictationResumeStartPayload(fromMs=$fromMs, replayMs=$replayMs, gapMs=$gapMs, attempt=$attempt, priorChars=$priorChars, hasPriorTail=${!priorTail.isNullOrEmpty()})"
}

/** HTTP fallback handoff state captured from a resume-capable session (opaque token: never log). */
data class DictationResumeHandoff(
    val lease: String?,
    val resumeToken: String?,
    val attempts: Int,
) {
    override fun toString(): String =
        "DictationResumeHandoff(lease=$lease, hasResumeToken=${resumeToken != null}, attempts=$attempts)"
}

/** Returns `true` when [raw] is a structurally valid `hrt1.<kid>.<body>.<sig>` resume token (`<= 2048` chars). */
fun isValidDictationResumeToken(raw: String?): Boolean =
    raw != null && raw.length in 1..DICTATION_RESUME_TOKEN_MAX_CHARS && DICTATION_RESUME_TOKEN_PATTERN.matches(raw)

/**
 * Validates and trims a session segment lease: `<session_id>` or `<session_id>.r<n>`
 * (`^[A-Za-z0-9_-]{16,32}(\.r\d{1,2})?$`), returning `null` when malformed.
 */
fun normalizeDictationSegmentLease(raw: String?): String? =
    raw?.trim()?.takeIf(DICTATION_SEGMENT_LEASE_PATTERN::matches)

private val SPILLED_RESUME_TOKEN_JSON_RE =
    Regex("""(['"]?resume_?token['"]?\s*[:=]\s*)(?:'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|\S+)""", RegexOption.IGNORE_CASE)
private val SPILLED_HRT1_TOKEN_RE =
    Regex("""\bhrt1\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")

/** Redacts any leaked `hrt1.*` tokens or `resumeToken`/`resume_token` assignments from diagnostic text. */
fun sanitizeDictationResumeSecrets(raw: String?): String? {
    if (raw.isNullOrEmpty()) return raw
    var sanitized = SPILLED_HRT1_TOKEN_RE.replace(raw, "[hrt1 redacted]")
    sanitized = SPILLED_RESUME_TOKEN_JSON_RE.replace(sanitized, "$1[redacted]")
    return sanitized
}

/** Converts timeline milliseconds into a 2-byte aligned PCM16 LE mono byte offset. */
fun dictationResumeMsToByte(
    ms: Long,
    sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
): Long {
    val safeRate = sampleRateHz.toLong().coerceAtLeast(1L)
    val bytesPerSecond = safeRate * DICTATION_PCM16_BYTES_PER_SAMPLE
    val maxSafeMs = Long.MAX_VALUE / bytesPerSecond
    val safeMs = ms.coerceIn(0L, maxSafeMs)
    val rawBytes = (safeMs * bytesPerSecond) / 1_000L
    return rawBytes - (rawBytes % DICTATION_PCM16_BYTES_PER_SAMPLE)
}

/** Converts PCM16 LE mono byte count into rounded timeline milliseconds. */
fun dictationResumeByteToMs(
    bytes: Long,
    sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
): Long {
    val safeBytes = bytes.coerceAtLeast(0L)
    val bytesPerSecond = sampleRateHz.toLong().coerceAtLeast(1L) * DICTATION_PCM16_BYTES_PER_SAMPLE
    return ((safeBytes * 1_000L) + (bytesPerSecond / 2L)) / bytesPerSecond
}

/**
 * Returns the trailing up to [maxCodePoints] Unicode code points of [kept] without splitting UTF-16
 * surrogate pairs, or `null` when [kept] is empty.
 */
fun dictationResumePriorTail(
    kept: String,
    maxCodePoints: Int = DICTATION_RESUME_PRIOR_TAIL_MAX_CODE_POINTS,
): String? {
    if (kept.isEmpty() || maxCodePoints <= 0) return null
    var index = kept.length
    var count = 0
    while (index > 0 && count < maxCodePoints) {
        index -= 1
        if (kept[index].isLowSurrogate() && index > 0 && kept[index - 1].isHighSurrogate()) {
            index -= 1
        }
        count += 1
    }
    return kept.substring(index).takeIf { it.isNotEmpty() }
}

internal fun countDictationUnicodeCodePoints(text: String): Int {
    var i = 0
    var count = 0
    while (i < text.length) {
        if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
            i += 2
        } else {
            i += 1
        }
        count += 1
    }
    return count
}

/**
 * Computes the delay (ms) before 0-based attempt [attemptIndex] of a disconnect drop, with ±20% jitter
 * driven by [randomUnit] in `[0.0, 1.0)`.
 */
fun dictationResumeBackoffMs(
    attemptIndex: Int,
    randomUnit: Double = 0.5,
): Long {
    val clampedIdx = attemptIndex.coerceIn(0, DICTATION_RESUME_BACKOFF_MS.lastIndex)
    val base = DICTATION_RESUME_BACKOFF_MS[clampedIdx]
    if (base == 0L) return 0L
    val r = if (randomUnit.isFinite()) randomUnit.coerceIn(0.0, 1.0) else 0.5
    val factor = 1.0 + ((r * 2.0 - 1.0) * DICTATION_RESUME_JITTER)
    return (base.toDouble() * factor).roundToLong().coerceAtLeast(0L)
}

/**
 * Bounded timeline PCM16 byte ring buffer retained for mid-stream WS disconnect-resume
 * (mirrors `DictationResumeBuffer` in `@holtjs/live@0.7.1`).
 *
 * Privacy: all dropped or cleared chunks are zero-filled in memory.
 */
class DictationResumeBuffer(
    maxMs: Long = DICTATION_RESUME_DEFAULT_MAX_BUFFER_MS,
    val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
) {
    private val maxBytes: Long =
        dictationResumeMsToByte(
            ms = maxMs.coerceIn(DICTATION_RESUME_MIN_BUFFER_MS, DICTATION_RESUME_MAX_BUFFER_MS),
            sampleRateHz = sampleRateHz,
        )
    private val chunks = ArrayDeque<ByteArray>()
    private var chunksAt: Long = 0L
    private var headSkip: Int = 0
    private var end: Long = 0L
    private var peakBytes: Long = 0L
    private var off: Boolean = false

    /** True once the buffer exceeded its cap or was cleared permanently (`clear(forGood = true)`). */
    val overflowed: Boolean get() = off

    /** Timeline offset of the oldest byte currently held. */
    val startByte: Long get() = chunksAt + headSkip.toLong()

    /** Timeline offset just past the newest byte pushed. */
    val endByte: Long get() = end

    /** Current buffered audio length in ms. */
    val bufferedMs: Long get() = dictationResumeByteToMs(end - startByte, sampleRateHz)

    /** Peak buffered audio length ever retained by this buffer, in ms. */
    val peakMs: Long get() = dictationResumeByteToMs(peakBytes, sampleRateHz)

    /**
     * Appends a copy of [pcm16]. Returns `false` when already off/overflowed or when appending would
     * exceed [maxBytes] (leaving existing bytes untouched so the caller can decide how to drain/clear).
     */
    fun push(pcm16: ByteArray): Boolean {
        if (off) return false
        val aligned = pcm16.size - (pcm16.size % DICTATION_PCM16_BYTES_PER_SAMPLE)
        if (aligned <= 0) return true
        val held = end - startByte
        if (held + aligned.toLong() > maxBytes) return false
        chunks.addLast(pcm16.copyOf(aligned))
        end += aligned.toLong()
        val nextHeld = end - startByte
        if (nextHeld > peakBytes) peakBytes = nextHeld
        return true
    }

    /** Zero-fills and drops all audio before timeline offset [byteOffset] (clamped to `0..endByte`). */
    fun trimTo(byteOffset: Long) {
        val target = byteOffset.coerceIn(0L, end)
        while (chunks.isNotEmpty() && startByte < target) {
            val head = chunks.first()
            val headEnd = chunksAt + head.size.toLong()
            if (headEnd <= target) {
                head.fill(0)
                chunks.removeFirst()
                chunksAt = headEnd
                headSkip = 0
            } else {
                val skip = (target - chunksAt).toInt().coerceIn(0, head.size)
                head.fill(0, headSkip, skip)
                headSkip = skip
            }
        }
        if (chunks.isEmpty()) {
            chunksAt = end
            headSkip = 0
        }
    }

    /** Returns a fresh copy of up to [maxBytes] starting at timeline offset [fromByte], or `null` if unavailable. */
    fun read(
        fromByte: Long,
        maxBytes: Int = DICTATION_RESUME_PUMP_CHUNK_BYTES,
    ): ByteArray? {
        if (fromByte < startByte || fromByte >= end || maxBytes <= 0) return null
        val len = minOf(maxBytes.toLong(), end - fromByte).toInt()
        if (len <= 0) return null
        val out = ByteArray(len)
        var at = chunksAt
        var written = 0
        for (chunk in chunks) {
            val cEnd = at + chunk.size.toLong()
            if (cEnd > fromByte && written < len) {
                val s = maxOf(0L, (fromByte + written.toLong()) - at).toInt()
                val take = minOf(chunk.size - s, len - written)
                chunk.copyInto(out, destinationOffset = written, startIndex = s, endIndex = s + take)
                written += take
            }
            at = cEnd
            if (written >= len) break
        }
        return out
    }

    /** Zero-fills and drops every chunk held. When [forGood] is `true`, permanently disables the ring. */
    fun clear(forGood: Boolean = false) {
        for (chunk in chunks) {
            chunk.fill(0)
        }
        chunks.clear()
        chunksAt = end
        headSkip = 0
        if (forGood) off = true
    }
}

private val resumeVectorJson = Json { ignoreUnknownKeys = false }
private val RESUME_START_ALLOWED_KEYS: Set<String> =
    setOf("rt", "from_ms", "replay_ms", "gap_ms", "attempt", "prior_chars", "prior_tail")
private val START_FRAME_COMMON_KEYS: Set<String> =
    setOf("deck", "v", "sample_rate", "mode", "codec", "resume")
private val START_FRAME_REUSABLE_KEYS: Set<String> =
    START_FRAME_COMMON_KEYS + setOf("context", "language", "hotwords")

/**
 * Strictly parses the `resume` object inside a v2/v3 `{ "deck": "start", ... }` control frame
 * (mirrors `parseStreamFrameV2` + `parseResumeStart` in `@holtjs/live@0.7.1`, tested against all 20
 * `ws-v2-resume.vectors.json` `resumeStart` cases).
 */
fun parseDictationResumeStartFrame(
    rawJson: String,
    reusable: Boolean = false,
): DictationResumeStartPayload? {
    val root = runCatching { resumeVectorJson.parseToJsonElement(rawJson) }.getOrNull() as? JsonObject ?: return null
    val allowedTopKeys = if (reusable) START_FRAME_REUSABLE_KEYS else START_FRAME_COMMON_KEYS
    if (root.keys.any { it !in allowedTopKeys }) return null
    val deck = (root["deck"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull
    if (deck != "start") return null
    val v = (root["v"] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull
    if (v != DICTATION_PROTOCOL_VERSION.toLong()) return null
    val sampleRate = (root["sample_rate"] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull
    if (sampleRate == null || sampleRate !in DICTATION_MIN_SAMPLE_RATE_HZ.toLong()..DICTATION_MAX_SAMPLE_RATE_HZ.toLong()) return null
    val resumeObj = root["resume"] as? JsonObject ?: return null
    if (resumeObj.keys.any { it !in RESUME_START_ALLOWED_KEYS }) return null
    val hasPriorTail = "prior_tail" in resumeObj
    val expectedKeyCount = if (hasPriorTail) 7 else 6
    if (resumeObj.size != expectedKeyCount) return null

    fun strictIntInRange(key: String, min: Long, max: Long): Long? {
        val prim = resumeObj[key] as? JsonPrimitive ?: return null
        if (prim.isString) return null
        val content = prim.content
        // Reject floats (e.g. "1.5") and non-integer tokens strictly.
        val value = content.toLongOrNull() ?: return null
        return value.takeIf { it in min..max }
    }

    val rt = (resumeObj["rt"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull ?: return null
    if (!isValidDictationResumeToken(rt)) return null
    val fromMs = strictIntInRange("from_ms", 0L, DICTATION_RESUME_MAX_FROM_MS) ?: return null
    val replayMs = strictIntInRange("replay_ms", 0L, DICTATION_RESUME_TELEMETRY_MAX_MS) ?: return null
    val gapMs = strictIntInRange("gap_ms", 0L, DICTATION_RESUME_TELEMETRY_MAX_MS) ?: return null
    val attempt = strictIntInRange("attempt", 1L, DICTATION_RESUME_MAX_ATTEMPT.toLong())?.toInt() ?: return null
    val priorChars = strictIntInRange("prior_chars", 0L, DICTATION_RESUME_MAX_PRIOR_CHARS.toLong())?.toInt() ?: return null
    val priorTail =
        if (hasPriorTail) {
            val tail = (resumeObj["prior_tail"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull ?: return null
            if (countDictationUnicodeCodePoints(tail) > DICTATION_RESUME_PRIOR_TAIL_MAX_CODE_POINTS) return null
            tail
        } else {
            null
        }
    return DictationResumeStartPayload(
        rt = rt,
        fromMs = fromMs,
        replayMs = replayMs,
        gapMs = gapMs,
        attempt = attempt,
        priorChars = priorChars,
        priorTail = priorTail,
    )
}
