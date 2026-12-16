package build.raft.dictation.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// holt-live voice dictation WebSocket protocol v2 (`/v1/stream`): the client `start` / `stop` frames
// and the closed set of server frames (`ready`, `text`, `done`, `error`).
// - Native auth uses `Authorization: Bearer <permit>` (never `?permit=` in the query string).
// - Client frames: `start`, binary audio (raw PCM16 LE mono, or one raw Opus packet each when `start`
//   carried `codec: "opus"`, strictly between `start` and `stop`), `stop`.

/** Wire protocol version sent in the permit request and in the WS `start` frame. */
const val DICTATION_PROTOCOL_VERSION: Int = 2

/** Default PCM16 mono sample rate requested from microphones. */
const val DICTATION_DEFAULT_SAMPLE_RATE_HZ: Int = 16_000

/** Minimum PCM16 sample rate accepted by holt-live `start.sample_rate`. */
const val DICTATION_MIN_SAMPLE_RATE_HZ: Int = 8_000

/** Maximum PCM16 sample rate accepted by holt-live `start.sample_rate`. */
const val DICTATION_MAX_SAMPLE_RATE_HZ: Int = 48_000

/** Gesture mode announced in the `start` frame (`mode`). */
enum class DictationSessionMode(val wire: String) {
    Tap("tap"),
    Hold("hold"),
}

/** Audio payload codec announced in the v2 `start` frame (`codec`). */
enum class DictationAudioCodec(val wire: String) {
    Pcm16("pcm16"),
    Opus("opus"),
}

/**
 * Typed error code carried by a v2 `{ "deck": "error", "code": ... }` frame.
 * Clients branch on the code, never on the diagnostic English `message`.
 */
sealed interface DictationV2ErrorCode {
    val wireCode: String

    data object InvalidPermit : DictationV2ErrorCode {
        override val wireCode: String = "invalid_permit"
    }

    data object SessionLimitReached : DictationV2ErrorCode {
        override val wireCode: String = "session_limit_reached"
    }

    data object QuotaExceeded : DictationV2ErrorCode {
        override val wireCode: String = "quota_exceeded"
    }

    data object Busy : DictationV2ErrorCode {
        override val wireCode: String = "busy"
    }

    data object Unavailable : DictationV2ErrorCode {
        override val wireCode: String = "unavailable"
    }

    data object ProtocolError : DictationV2ErrorCode {
        override val wireCode: String = "protocol_error"
    }

    data class Unknown(val raw: String) : DictationV2ErrorCode {
        override val wireCode: String get() = raw
    }

    companion object {
        fun fromWire(raw: String?): DictationV2ErrorCode =
            when (raw?.trim()) {
                InvalidPermit.wireCode -> InvalidPermit
                SessionLimitReached.wireCode -> SessionLimitReached
                QuotaExceeded.wireCode -> QuotaExceeded
                Busy.wireCode -> Busy
                Unavailable.wireCode -> Unavailable
                ProtocolError.wireCode -> ProtocolError
                else -> Unknown(raw.orEmpty())
            }
    }
}

/** Closed set of 4 server -> client frames on a v2 dictation WebSocket. */
sealed interface DictationV2ServerFrame {
    /** `{ "deck": "ready", "session_id"?: string, "trace_id"?: string }`: the stream accepted `start`; audio may flow. */
    data class Ready(
        val sessionId: String? = null,
        val traceId: String? = null,
    ) : DictationV2ServerFrame

    /**
     * `{ "deck": "text", "text": string, "stable_len"?: int, "refined"?: true }`: the complete session
     * transcript snapshot with [stableLen] clamped into `0..text.length` (UTF-16 code units).
     */
    data class Text(
        val text: String,
        val stableLen: Int,
        val refined: Boolean,
    ) : DictationV2ServerFrame

    /** `{ "deck": "done" }`: emitted once after `stop` flush + refine finished cleanly. */
    data object Done : DictationV2ServerFrame

    /** `{ "deck": "error", "code": string, "message"?: string }`: terminal server error. */
    data class Error(
        val code: DictationV2ErrorCode,
        val message: String? = null,
    ) : DictationV2ServerFrame
}

private val dictationStreamJson = Json { ignoreUnknownKeys = true }

/**
 * Per-utterance composer context attached to a dictation v3 reusable `{ "deck": "start" }` frame
 * (`holt-live#50` / `#wg-live:#62`). Strictly omitted on single-use `v: 2` streams.
 */
data class DictationStartContext(
    val text: String? = null,
    val draftBefore: String? = null,
    val draftAfter: String? = null,
    val contactHints: List<String>? = null,
) {
    fun isEmpty(): Boolean =
        text.isNullOrEmpty() &&
            draftBefore.isNullOrEmpty() &&
            draftAfter.isNullOrEmpty() &&
            contactHints.isNullOrEmpty()
}

/** Max allowed millisecond value for client timing fields in `{ "deck": "metrics" }` (`holt-live#50`). */
const val DICTATION_CLIENT_METRICS_MAX_MS: Long = 600_000L

/**
 * Whitelisted client timing fields sent on a dictation v3 reusable WebSocket via `{ "deck": "metrics" }`
 * (`holt-live#50`). Strictly no-op on single-use `v: 2` streams.
 */
data class DictationClientMetricsPayload(
    val clientPermitMs: Long? = null,
    val clientConnectMs: Long? = null,
    val clientMicStartMs: Long? = null,
    val clientFirstPartialMs: Long? = null,
    val clientFinishingMs: Long? = null,
)

private val dictationStartLanguagePattern = Regex("^[a-z]{2}(?:-[a-zA-Z0-9]{2,8})?$")

/**
 * Encodes the v2/v3 client `start` frame:
 * - Single-use `v: 2`: `{ "deck": "start", "v": 2, "sample_rate": <sampleRateHz>, "mode": "tap" | "hold" }`
 *   plus `"codec": "opus"` only when [codec] is [DictationAudioCodec.Opus]. Strictly omits `language`
 *   and `context` when [reusable] is `false`.
 * - Reusable v3 (`reusable == true`): additionally carries normalized `language` (primary subtag, e.g. `"zh"`)
 *   and `context` (`text`, `draft_before`, `draft_after`, `contact_hints`) when provided.
 */
fun buildDictationV2StartFrame(
    sampleRateHz: Int,
    mode: DictationSessionMode = DictationSessionMode.Tap,
    codec: DictationAudioCodec = DictationAudioCodec.Pcm16,
    reusable: Boolean = false,
    language: String? = null,
    context: DictationStartContext? = null,
): String {
    require(sampleRateHz in DICTATION_MIN_SAMPLE_RATE_HZ..DICTATION_MAX_SAMPLE_RATE_HZ) {
        "Voice dictation sampleRateHz must be in $DICTATION_MIN_SAMPLE_RATE_HZ..$DICTATION_MAX_SAMPLE_RATE_HZ, got $sampleRateHz"
    }
    if (codec == DictationAudioCodec.Opus) {
        require(sampleRateHz in DICTATION_OPUS_SAMPLE_RATES_HZ) {
            "Opus voice dictation sampleRateHz must be one of $DICTATION_OPUS_SAMPLE_RATES_HZ, got $sampleRateHz"
        }
    }
    val normalizedLanguage =
        if (reusable) {
            language
                ?.trim()
                ?.takeIf { it.isNotEmpty() && dictationStartLanguagePattern.matches(it) }
                ?.substringBefore('-')
                ?.lowercase()
        } else {
            null
        }
    val normalizedContext = if (reusable && context != null && !context.isEmpty()) context else null
    return buildJsonObject {
        put("deck", "start")
        put("v", DICTATION_PROTOCOL_VERSION)
        put("sample_rate", sampleRateHz)
        put("mode", mode.wire)
        if (codec == DictationAudioCodec.Opus) {
            put("codec", codec.wire)
        }
        if (normalizedLanguage != null) {
            put("language", normalizedLanguage)
        }
        if (normalizedContext != null) {
            put(
                "context",
                buildJsonObject {
                    normalizedContext.text?.takeIf { it.isNotEmpty() }?.let { put("text", it) }
                    normalizedContext.draftBefore?.takeIf { it.isNotEmpty() }?.let { put("draft_before", it) }
                    normalizedContext.draftAfter?.takeIf { it.isNotEmpty() }?.let { put("draft_after", it) }
                    normalizedContext.contactHints
                        ?.filter { it.isNotEmpty() }
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { hints ->
                            put(
                                "contact_hints",
                                buildJsonArray {
                                    hints.forEach { add(it) }
                                },
                            )
                        }
                },
            )
        }
    }.toString()
}

/**
 * Encodes `{ "deck": "metrics", ... }` with whitelisted client timing fields clamped to `0..600000`
 * whole ms (`holt-live#50`), or returns `null` if no timing field is present.
 */
fun buildDictationV2MetricsFrame(payload: DictationClientMetricsPayload): String? {
    fun clamp(value: Long?): Long? = value?.coerceIn(0L, DICTATION_CLIENT_METRICS_MAX_MS)
    val permitMs = clamp(payload.clientPermitMs)
    val connectMs = clamp(payload.clientConnectMs)
    val micStartMs = clamp(payload.clientMicStartMs)
    val firstPartialMs = clamp(payload.clientFirstPartialMs)
    val finishingMs = clamp(payload.clientFinishingMs)
    if (permitMs == null && connectMs == null && micStartMs == null && firstPartialMs == null && finishingMs == null) {
        return null
    }
    return buildJsonObject {
        put("deck", "metrics")
        permitMs?.let { put("client_permit_ms", it) }
        connectMs?.let { put("client_connect_ms", it) }
        micStartMs?.let { put("client_mic_start_ms", it) }
        firstPartialMs?.let { put("client_first_partial_ms", it) }
        finishingMs?.let { put("client_finishing_ms", it) }
    }.toString()
}

/** Encodes the strict v2 client `stop` frame: `{ "deck": "stop" }`. */
fun buildDictationV2StopFrame(): String =
    buildJsonObject {
        put("deck", "stop")
    }.toString()

/**
 * Decodes one of the 4 closed-set v2 server frames (`ready`, `text`, `done`, `error`), returning
 * `null` (without throwing) for unknown, v1-only, or malformed frames.
 */
fun parseDictationV2ServerFrame(rawJson: String): DictationV2ServerFrame? {
    val root = runCatching { dictationStreamJson.parseToJsonElement(rawJson) }.getOrNull() as? JsonObject ?: return null
    val deck = (root["deck"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull ?: return null
    return when (deck) {
        "ready" ->
            DictationV2ServerFrame.Ready(
                sessionId =
                    normalizeDictationSessionId(
                        (root["session_id"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull,
                    ),
                traceId =
                    normalizeDictationTraceId(
                        (root["trace_id"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull,
                    ),
            )
        "text" -> {
            val textPrimitive = root["text"] as? JsonPrimitive ?: return null
            if (!textPrimitive.isString) return null
            val text = textPrimitive.content
            val rawStableLen =
                (root["stable_len"] as? JsonPrimitive)
                    ?.takeUnless(JsonPrimitive::isString)
                    ?.intOrNull
            val stableLen = (rawStableLen ?: text.length).coerceIn(0, text.length)
            val refined =
                (root["refined"] as? JsonPrimitive)
                    ?.takeUnless(JsonPrimitive::isString)
                    ?.booleanOrNull == true
            DictationV2ServerFrame.Text(
                text = text,
                stableLen = stableLen,
                refined = refined,
            )
        }
        "done" -> DictationV2ServerFrame.Done
        "error" -> {
            val rawCode = (root["code"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull
            val message = (root["message"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull
            DictationV2ServerFrame.Error(
                code = DictationV2ErrorCode.fromWire(rawCode),
                message = message,
            )
        }
        else -> null
    }
}

/**
 * A permit token the client may put in `Authorization: Bearer <permit>`: not empty, and without
 * whitespace, control characters (NUL, CR/LF: no header injection) or DEL.
 */
fun isValidDictationPermitToken(token: String): Boolean =
    token.isNotEmpty() && token.none { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }
