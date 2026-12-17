package build.raft.dictation.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Voice dictation client policy & pre-ready fallback switch contract (mirrors
 * `packages/shared/src/voiceDictationPolicy.ts`, botiverse/slock #17593 / #17604):
 * - Single-source defaults and hard local clamp bounds.
 * - Pre-ready buffer invariant: when `fallbackUrl` is present, `fallbackAfterMs <= connectTimeoutMs`
 *   and `fallbackAfterMs + connectTimeoutMs <= preReadyBufferMs` so opening audio is preserved across
 *   a single pre-ready switch.
 * - Switching contract: switch at most once before `ready` on timeout/error/close; never switch
 *   after `ready`.
 */

const val DICTATION_DEFAULT_CONNECT_TIMEOUT_MS: Long = 10_000L
const val DICTATION_DEFAULT_FALLBACK_AFTER_MS: Long = 4_000L
const val DICTATION_DEFAULT_PRE_READY_BUFFER_MS: Long = 10_000L

/** Default background drain window for `done` after `stop` (ms). */
const val DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS: Long = 10_500L

/** Default microphone post-roll after a non-submit stop (ms). */
const val DICTATION_DEFAULT_STOP_POST_ROLL_MS: Long = 300L

const val DICTATION_MIN_CONNECT_TIMEOUT_MS: Long = 2_000L
const val DICTATION_MAX_CONNECT_TIMEOUT_MS: Long = 30_000L
const val DICTATION_MIN_FALLBACK_AFTER_MS: Long = 1_000L
const val DICTATION_MAX_FALLBACK_AFTER_MS: Long = 15_000L
const val DICTATION_MIN_STOP_DRAIN_TIMEOUT_MS: Long = 2_000L
const val DICTATION_MAX_STOP_DRAIN_TIMEOUT_MS: Long = 30_000L
const val DICTATION_MIN_STOP_POST_ROLL_MS: Long = 0L
const val DICTATION_MAX_STOP_POST_ROLL_MS: Long = 1_000L
const val DICTATION_MIN_PRE_READY_BUFFER_MS: Long = 2_000L
const val DICTATION_MAX_PRE_READY_BUFFER_MS: Long = 30_000L

/** Server-computed daily dictation quota warning level (`"none" | "low" | "critical"`). */
enum class DictationQuotaWarningLevel(val wire: String) {
    None("none"),
    Low("low"),
    Critical("critical"),
    ;

    companion object {
        /** Unknown or absent wire values degrade safely to [None] without rejecting the permit. */
        fun fromWire(raw: String?): DictationQuotaWarningLevel =
            when (raw) {
                Low.wire -> Low
                Critical.wire -> Critical
                else -> None
            }
    }
}

/** Codec tokens are `^[a-z0-9_]{1,32}$`; at most this many are read (`voiceDictationPolicy.ts`). */
private val DICTATION_AUDIO_CODEC_TOKEN = Regex("^[a-z0-9_]{1,32}$")
private const val DICTATION_MAX_AUDIO_CODECS = 16

/**
 * Mirrors `resolveAudioCodecs` (slock #17734, `dictation_opus_v0`): keeps the known codecs the
 * server permits in its order, always ends with PCM16, and fails closed to `[pcm16]` when the field
 * is missing, empty, or holds only unknown/malformed tokens.
 */
fun resolveDictationAudioCodecs(raw: List<String>?): List<DictationAudioCodec> {
    val tokens =
        raw.orEmpty()
            .filter { DICTATION_AUDIO_CODEC_TOKEN.matches(it) }
            .distinct()
            .take(DICTATION_MAX_AUDIO_CODECS)
    val known = tokens.mapNotNull { token -> DictationAudioCodec.entries.firstOrNull { it.wire == token } }.toMutableList()
    if (DictationAudioCodec.Pcm16 !in known) known += DictationAudioCodec.Pcm16
    return known
}

/** Normalized, clamped client timing and quota-warning policy for one dictation session. */
data class DictationClientPolicy(
    val connectTimeoutMs: Long = DICTATION_DEFAULT_CONNECT_TIMEOUT_MS,
    val fallbackAfterMs: Long = DICTATION_DEFAULT_FALLBACK_AFTER_MS,
    val stopDrainTimeoutMs: Long = DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS,
    val stopPostRollMs: Long = DICTATION_DEFAULT_STOP_POST_ROLL_MS,
    val preReadyBufferMs: Long = DICTATION_DEFAULT_PRE_READY_BUFFER_MS,
    val quotaWarning: DictationQuotaWarningLevel = DictationQuotaWarningLevel.None,
    /**
     * Codecs this permit allows on the stream (`clientPolicy.audioCodecs`, server switch
     * `dictation_opus_v0`). Always contains PCM16; Opus only when the server says so.
     */
    val audioCodecs: List<DictationAudioCodec> = listOf(DictationAudioCodec.Pcm16),
    /**
     * Whole-utterance `POST /v1/dictate` fallback allowed (`clientPolicy.httpFallback`, server switch
     * `dictation_http_fallback_v0`). `false` when missing or not a boolean.
     */
    val httpFallback: Boolean = false,
    /**
     * Dictation v3 reusable 1-hour WebSocket tokens allowed (`clientPolicy.reusablePermit`, server
     * switch `dictation_reusable_permit_v0`, `#wg-live:#62`). `false` when missing or not a boolean.
     */
    val reusablePermit: Boolean = false,
    /**
     * WebSocket mid-stream disconnect-resume allowed (`clientPolicy.streamResume`, server switch
     * `dictation_stream_resume_v0`, `#wg-live:#85`). Explicit `false` acts as a remote kill switch;
     * fail-closed `false` when missing or not a boolean.
     */
    val streamResume: Boolean = false,
) {
    /** True when the server permits `codec: "opus"` for this permit. */
    val opusAllowed: Boolean get() = DictationAudioCodec.Opus in audioCodecs
}

/**
 * The raw `clientPolicy` fields of a permit after lenient reading: a field of the wrong JSON type is
 * absent (`null`), never a reason to reject the permit.
 */
data class DictationClientPolicyInput(
    val connectTimeoutMs: Long? = null,
    val fallbackAfterMs: Long? = null,
    val stopDrainTimeoutMs: Long? = null,
    val stopPostRollMs: Long? = null,
    val preReadyBufferMs: Long? = null,
    val quotaWarning: String? = null,
    val audioCodecs: List<String>? = null,
    val httpFallback: Boolean? = null,
    val reusablePermit: Boolean? = null,
    val streamResume: Boolean? = null,
)

/**
 * Leniently reads a permit's `clientPolicy` JSON: integer fields only from JSON integers, `quotaWarning`
 * only from a string, `httpFallback` and `reusablePermit` only from booleans, and `audioCodecs` keeps
 * the string items of an array. Anything else (a non-object, strings, floats, nulls, objects) reads as
 * absent. Same rules as the Raft permit DTO's `VoiceDictationClientPolicyDtoSerializer`.
 */
fun parseDictationClientPolicyInput(element: JsonElement?): DictationClientPolicyInput? {
    val obj = element as? JsonObject ?: return null
    fun long(key: String): Long? =
        (obj[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
    fun strictBool(key: String): Boolean? =
        (obj[key] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.content
            ?.let { if (it == "true") true else if (it == "false") false else null }
    return DictationClientPolicyInput(
        connectTimeoutMs = long("connectTimeoutMs"),
        fallbackAfterMs = long("fallbackAfterMs"),
        stopDrainTimeoutMs = long("stopDrainTimeoutMs"),
        stopPostRollMs = long("stopPostRollMs"),
        preReadyBufferMs = long("preReadyBufferMs"),
        quotaWarning = (obj["quotaWarning"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
        audioCodecs =
            (obj["audioCodecs"] as? JsonArray)
                ?.filter { it is JsonPrimitive && it.isString }
                ?.map { (it as JsonPrimitive).content },
        httpFallback = strictBool("httpFallback"),
        reusablePermit = strictBool("reusablePermit"),
        streamResume = strictBool("streamResume"),
    )
}

/**
 * Mirrors `resolveVoiceDictationClientPolicy` (`packages/shared/src/voiceDictationPolicy.ts`):
 * clamps every present integer field to its hard local `[min, max]` bounds, fills missing or
 * leniently-dropped fields from defaults, and enforces the dial/pre-ready buffer invariants.
 */
fun resolveDictationClientPolicy(
    input: DictationClientPolicyInput?,
    hasFallbackUrl: Boolean = false,
): DictationClientPolicy {
    var connectTimeoutMs =
        input?.connectTimeoutMs?.coerceIn(DICTATION_MIN_CONNECT_TIMEOUT_MS, DICTATION_MAX_CONNECT_TIMEOUT_MS)
            ?: DICTATION_DEFAULT_CONNECT_TIMEOUT_MS
    var fallbackAfterMs =
        input?.fallbackAfterMs?.coerceIn(DICTATION_MIN_FALLBACK_AFTER_MS, DICTATION_MAX_FALLBACK_AFTER_MS)
            ?: DICTATION_DEFAULT_FALLBACK_AFTER_MS
    val stopDrainTimeoutMs =
        input?.stopDrainTimeoutMs?.coerceIn(DICTATION_MIN_STOP_DRAIN_TIMEOUT_MS, DICTATION_MAX_STOP_DRAIN_TIMEOUT_MS)
            ?: DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS
    val stopPostRollMs =
        input?.stopPostRollMs?.coerceIn(DICTATION_MIN_STOP_POST_ROLL_MS, DICTATION_MAX_STOP_POST_ROLL_MS)
            ?: DICTATION_DEFAULT_STOP_POST_ROLL_MS
    var preReadyBufferMs =
        input?.preReadyBufferMs?.coerceIn(DICTATION_MIN_PRE_READY_BUFFER_MS, DICTATION_MAX_PRE_READY_BUFFER_MS)
            ?: DICTATION_DEFAULT_PRE_READY_BUFFER_MS

    if (hasFallbackUrl) {
        if (fallbackAfterMs > connectTimeoutMs) {
            fallbackAfterMs = connectTimeoutMs
        }
        val neededBufferMs = fallbackAfterMs + connectTimeoutMs
        if (neededBufferMs > preReadyBufferMs) {
            preReadyBufferMs = minOf(DICTATION_MAX_PRE_READY_BUFFER_MS, neededBufferMs)
        }
        if (fallbackAfterMs + connectTimeoutMs > preReadyBufferMs) {
            connectTimeoutMs = preReadyBufferMs - fallbackAfterMs
        }
    } else if (connectTimeoutMs > preReadyBufferMs) {
        preReadyBufferMs = connectTimeoutMs
    }

    return DictationClientPolicy(
        connectTimeoutMs = connectTimeoutMs,
        fallbackAfterMs = fallbackAfterMs,
        stopDrainTimeoutMs = stopDrainTimeoutMs,
        stopPostRollMs = stopPostRollMs,
        preReadyBufferMs = preReadyBufferMs,
        quotaWarning = DictationQuotaWarningLevel.fromWire(input?.quotaWarning),
        audioCodecs = resolveDictationAudioCodecs(input?.audioCodecs),
        httpFallback = input?.httpFallback == true,
        reusablePermit = input?.reusablePermit == true,
        streamResume = input?.streamResume == true,
    )
}

enum class DictationFallbackSwitchAction {
    SwitchToFallback,
    FailConnectionLost,
}

data class DictationFallbackSwitchDecision(
    val action: DictationFallbackSwitchAction,
    val usedFallback: Boolean,
)

/**
 * Mirrors `decideVoiceDictationFallbackSwitch` (`packages/shared/src/voiceDictationPolicy.ts`):
 * switches at most once before `ready`; never switches after `ready` or on a fallback failure.
 */
fun decideDictationFallbackSwitch(
    hasFallbackUrl: Boolean,
    reachedReady: Boolean,
    alreadySwitched: Boolean,
): DictationFallbackSwitchDecision =
    if (hasFallbackUrl && !reachedReady && !alreadySwitched) {
        DictationFallbackSwitchDecision(
            action = DictationFallbackSwitchAction.SwitchToFallback,
            usedFallback = true,
        )
    } else {
        DictationFallbackSwitchDecision(
            action = DictationFallbackSwitchAction.FailConnectionLost,
            usedFallback = alreadySwitched,
        )
    }

/** Converts logical [preReadyBufferMs] into max queued PCM chunks (matches Web `Math.max(1, Math.ceil(ms / 100))`). */
fun dictationPreReadyMaxChunks(
    preReadyBufferMs: Long,
    chunkDurationMs: Int = DICTATION_CHUNK_DURATION_MS,
): Int {
    val safeChunkMs = chunkDurationMs.coerceAtLeast(10).toLong()
    val safeBufferMs = preReadyBufferMs.coerceAtLeast(safeChunkMs)
    return ((safeBufferMs + safeChunkMs - 1L) / safeChunkMs).toInt().coerceAtLeast(1)
}
