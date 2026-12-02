package build.raft.dictation.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
 * Encodes the strict v2 client `start` frame:
 * `{ "deck": "start", "v": 2, "sample_rate": <sampleRateHz>, "mode": "tap" | "hold" }`, plus
 * `"codec": "opus"` only when [codec] is [DictationAudioCodec.Opus] (PCM16 omits the key so servers
 * without codec support keep accepting the frame).
 * Carries none of the forbidden fields (`permit`, `context`, `hotwords`, `language`, `refine`).
 */
fun buildDictationV2StartFrame(
    sampleRateHz: Int,
    mode: DictationSessionMode = DictationSessionMode.Tap,
    codec: DictationAudioCodec = DictationAudioCodec.Pcm16,
): String {
    require(sampleRateHz in DICTATION_MIN_SAMPLE_RATE_HZ..DICTATION_MAX_SAMPLE_RATE_HZ) {
        "Voice dictation sampleRateHz must be in $DICTATION_MIN_SAMPLE_RATE_HZ..$DICTATION_MAX_SAMPLE_RATE_HZ, got $sampleRateHz"
    }
    if (codec == DictationAudioCodec.Opus) {
        require(sampleRateHz in DICTATION_OPUS_SAMPLE_RATES_HZ) {
            "Opus voice dictation sampleRateHz must be one of $DICTATION_OPUS_SAMPLE_RATES_HZ, got $sampleRateHz"
        }
    }
    return buildJsonObject {
        put("deck", "start")
        put("v", DICTATION_PROTOCOL_VERSION)
        put("sample_rate", sampleRateHz)
        put("mode", mode.wire)
        if (codec == DictationAudioCodec.Opus) {
            put("codec", codec.wire)
        }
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
