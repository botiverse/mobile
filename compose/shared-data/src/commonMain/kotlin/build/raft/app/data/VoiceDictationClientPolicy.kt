package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.generated.VoiceDictationClientPolicyDto

/*
 * Shared voice dictation client policy & pre-ready fallback switch contract
 * (mirrors `packages/shared/src/voiceDictationPolicy.ts`, botiverse/slock #17593 / #17604):
 * - Single-source defaults and hard local clamp bounds.
 * - Pre-ready buffer invariant: when `fallbackUrl` is present, `fallbackAfterMs <= connectTimeoutMs`
 *   and `fallbackAfterMs + connectTimeoutMs <= preReadyBufferMs` so opening audio is preserved across
 *   a single pre-ready switch.
 * - Switching contract: switch at most once before `ready` on timeout/error/close; never switch
 *   after `ready`.
 */

@RaftCoreInternalApi const val VOICE_DICTATION_DEFAULT_CONNECT_TIMEOUT_MS: Long = 10_000L
@RaftCoreInternalApi const val VOICE_DICTATION_DEFAULT_FALLBACK_AFTER_MS: Long = 4_000L
@RaftCoreInternalApi const val VOICE_DICTATION_DEFAULT_PRE_READY_BUFFER_MS: Long = 10_000L

@RaftCoreInternalApi const val VOICE_DICTATION_MIN_CONNECT_TIMEOUT_MS: Long = 2_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_CONNECT_TIMEOUT_MS: Long = 30_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_FALLBACK_AFTER_MS: Long = 1_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_FALLBACK_AFTER_MS: Long = 15_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_STOP_DRAIN_TIMEOUT_MS: Long = 2_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_STOP_DRAIN_TIMEOUT_MS: Long = 30_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_STOP_POST_ROLL_MS: Long = 0L
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_STOP_POST_ROLL_MS: Long = 1_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_PRE_READY_BUFFER_MS: Long = 2_000L
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_PRE_READY_BUFFER_MS: Long = 30_000L

/** Server-computed daily dictation quota warning level (`"none" | "low" | "critical"`). */
@RaftCoreInternalApi
enum class VoiceDictationQuotaWarningLevel(val wire: String) {
    None("none"),
    Low("low"),
    Critical("critical"),
    ;

    companion object {
        /** Unknown or absent wire values degrade safely to [None] without rejecting the permit. */
        fun fromWire(raw: String?): VoiceDictationQuotaWarningLevel =
            when (raw) {
                Low.wire -> Low
                Critical.wire -> Critical
                else -> None
            }
    }
}

/** Codec tokens are `^[a-z0-9_]{1,32}$`; at most this many are read (`voiceDictationPolicy.ts`). */
private val VOICE_DICTATION_AUDIO_CODEC_TOKEN = Regex("^[a-z0-9_]{1,32}$")
private const val VOICE_DICTATION_MAX_AUDIO_CODECS = 16

/**
 * Mirrors `resolveAudioCodecs` (slock #17734, `dictation_opus_v0`): keeps the known codecs the
 * server permits in its order, always ends with PCM16, and fails closed to `[pcm16]` when the field
 * is missing, empty, or holds only unknown/malformed tokens.
 */
@RaftCoreInternalApi
fun resolveVoiceDictationAudioCodecs(raw: List<String>?): List<VoiceDictationAudioCodec> {
    val tokens =
        raw.orEmpty()
            .filter { VOICE_DICTATION_AUDIO_CODEC_TOKEN.matches(it) }
            .distinct()
            .take(VOICE_DICTATION_MAX_AUDIO_CODECS)
    val known = tokens.mapNotNull { token -> VoiceDictationAudioCodec.entries.firstOrNull { it.wire == token } }.toMutableList()
    if (VoiceDictationAudioCodec.Pcm16 !in known) known += VoiceDictationAudioCodec.Pcm16
    return known
}

/** Normalized, clamped client timing and quota-warning policy for one dictation session. */
@RaftCoreInternalApi
data class ResolvedVoiceDictationClientPolicy(
    val connectTimeoutMs: Long = VOICE_DICTATION_DEFAULT_CONNECT_TIMEOUT_MS,
    val fallbackAfterMs: Long = VOICE_DICTATION_DEFAULT_FALLBACK_AFTER_MS,
    val stopDrainTimeoutMs: Long = VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS,
    val stopPostRollMs: Long = VOICE_DICTATION_DEFAULT_STOP_POST_ROLL_MS,
    val preReadyBufferMs: Long = VOICE_DICTATION_DEFAULT_PRE_READY_BUFFER_MS,
    val quotaWarning: VoiceDictationQuotaWarningLevel = VoiceDictationQuotaWarningLevel.None,
    /**
     * Codecs this permit allows on the stream (`clientPolicy.audioCodecs`, server switch
     * `dictation_opus_v0`, `#wg-live:#39`). Always contains PCM16; Opus only when the server says so.
     */
    val audioCodecs: List<VoiceDictationAudioCodec> = listOf(VoiceDictationAudioCodec.Pcm16),
    /**
     * Whole-utterance `POST /v1/dictate` fallback allowed (`clientPolicy.httpFallback`, server switch
     * `dictation_http_fallback_v0`, `#wg-live:#42`). `false` when missing or not a boolean.
     */
    val httpFallback: Boolean = false,
) {
    /** True when the server permits `codec: "opus"` for this permit. */
    val opusAllowed: Boolean get() = VoiceDictationAudioCodec.Opus in audioCodecs
}

/**
 * Mirrors `resolveVoiceDictationClientPolicy` (`packages/shared/src/voiceDictationPolicy.ts`):
 * clamps every present integer field to its hard local `[min, max]` bounds, fills missing or
 * leniently-dropped fields from defaults, and enforces the dial/pre-ready buffer invariants.
 */
@RaftCoreInternalApi
fun resolveVoiceDictationClientPolicy(
    dto: VoiceDictationClientPolicyDto?,
    hasFallbackUrl: Boolean = false,
): ResolvedVoiceDictationClientPolicy {
    var connectTimeoutMs =
        dto?.connectTimeoutMs?.coerceIn(VOICE_DICTATION_MIN_CONNECT_TIMEOUT_MS, VOICE_DICTATION_MAX_CONNECT_TIMEOUT_MS)
            ?: VOICE_DICTATION_DEFAULT_CONNECT_TIMEOUT_MS
    var fallbackAfterMs =
        dto?.fallbackAfterMs?.coerceIn(VOICE_DICTATION_MIN_FALLBACK_AFTER_MS, VOICE_DICTATION_MAX_FALLBACK_AFTER_MS)
            ?: VOICE_DICTATION_DEFAULT_FALLBACK_AFTER_MS
    val stopDrainTimeoutMs =
        dto?.stopDrainTimeoutMs?.coerceIn(VOICE_DICTATION_MIN_STOP_DRAIN_TIMEOUT_MS, VOICE_DICTATION_MAX_STOP_DRAIN_TIMEOUT_MS)
            ?: VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS
    val stopPostRollMs =
        dto?.stopPostRollMs?.coerceIn(VOICE_DICTATION_MIN_STOP_POST_ROLL_MS, VOICE_DICTATION_MAX_STOP_POST_ROLL_MS)
            ?: VOICE_DICTATION_DEFAULT_STOP_POST_ROLL_MS
    var preReadyBufferMs =
        dto?.preReadyBufferMs?.coerceIn(VOICE_DICTATION_MIN_PRE_READY_BUFFER_MS, VOICE_DICTATION_MAX_PRE_READY_BUFFER_MS)
            ?: VOICE_DICTATION_DEFAULT_PRE_READY_BUFFER_MS

    if (hasFallbackUrl) {
        if (fallbackAfterMs > connectTimeoutMs) {
            fallbackAfterMs = connectTimeoutMs
        }
        val neededBufferMs = fallbackAfterMs + connectTimeoutMs
        if (neededBufferMs > preReadyBufferMs) {
            preReadyBufferMs = minOf(VOICE_DICTATION_MAX_PRE_READY_BUFFER_MS, neededBufferMs)
        }
        if (fallbackAfterMs + connectTimeoutMs > preReadyBufferMs) {
            connectTimeoutMs = preReadyBufferMs - fallbackAfterMs
        }
    } else if (connectTimeoutMs > preReadyBufferMs) {
        preReadyBufferMs = connectTimeoutMs
    }

    return ResolvedVoiceDictationClientPolicy(
        connectTimeoutMs = connectTimeoutMs,
        fallbackAfterMs = fallbackAfterMs,
        stopDrainTimeoutMs = stopDrainTimeoutMs,
        stopPostRollMs = stopPostRollMs,
        preReadyBufferMs = preReadyBufferMs,
        quotaWarning = VoiceDictationQuotaWarningLevel.fromWire(dto?.quotaWarning),
        audioCodecs = resolveVoiceDictationAudioCodecs(dto?.audioCodecs),
        httpFallback = dto?.httpFallback == true,
    )
}

@RaftCoreInternalApi
enum class VoiceDictationFallbackSwitchAction {
    SwitchToFallback,
    FailConnectionLost,
}

@RaftCoreInternalApi
data class VoiceDictationFallbackSwitchDecision(
    val action: VoiceDictationFallbackSwitchAction,
    val usedFallback: Boolean,
)

/**
 * Mirrors `decideVoiceDictationFallbackSwitch` (`packages/shared/src/voiceDictationPolicy.ts`):
 * switches at most once before `ready`; never switches after `ready` or on a fallback failure.
 */
@RaftCoreInternalApi
fun decideVoiceDictationFallbackSwitch(
    hasFallbackUrl: Boolean,
    reachedReady: Boolean,
    alreadySwitched: Boolean,
): VoiceDictationFallbackSwitchDecision =
    if (hasFallbackUrl && !reachedReady && !alreadySwitched) {
        VoiceDictationFallbackSwitchDecision(
            action = VoiceDictationFallbackSwitchAction.SwitchToFallback,
            usedFallback = true,
        )
    } else {
        VoiceDictationFallbackSwitchDecision(
            action = VoiceDictationFallbackSwitchAction.FailConnectionLost,
            usedFallback = alreadySwitched,
        )
    }

/** Converts logical [preReadyBufferMs] into max queued PCM chunks (matches Web `Math.max(1, Math.ceil(ms / 100))`). */
@RaftCoreInternalApi
fun voiceDictationPreReadyMaxChunks(
    preReadyBufferMs: Long,
    chunkDurationMs: Int = VOICE_DICTATION_CHUNK_DURATION_MS,
): Int {
    val safeChunkMs = chunkDurationMs.coerceAtLeast(10).toLong()
    val safeBufferMs = preReadyBufferMs.coerceAtLeast(safeChunkMs)
    return ((safeBufferMs + safeChunkMs - 1L) / safeChunkMs).toInt().coerceAtLeast(1)
}
