package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.generated.VoiceDictationClientPolicyDto
import build.raft.dictation.core.DICTATION_DEFAULT_CONNECT_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_DEFAULT_FALLBACK_AFTER_MS
import build.raft.dictation.core.DICTATION_DEFAULT_PRE_READY_BUFFER_MS
import build.raft.dictation.core.DICTATION_MAX_CONNECT_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_MAX_FALLBACK_AFTER_MS
import build.raft.dictation.core.DICTATION_MAX_PRE_READY_BUFFER_MS
import build.raft.dictation.core.DICTATION_MAX_STOP_DRAIN_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_MAX_STOP_POST_ROLL_MS
import build.raft.dictation.core.DICTATION_MIN_CONNECT_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_MIN_FALLBACK_AFTER_MS
import build.raft.dictation.core.DICTATION_MIN_PRE_READY_BUFFER_MS
import build.raft.dictation.core.DICTATION_MIN_STOP_DRAIN_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_MIN_STOP_POST_ROLL_MS
import build.raft.dictation.core.DictationClientPolicy
import build.raft.dictation.core.DictationClientPolicyInput
import build.raft.dictation.core.DictationFallbackSwitchAction
import build.raft.dictation.core.DictationFallbackSwitchDecision
import build.raft.dictation.core.DictationQuotaWarningLevel
import build.raft.dictation.core.decideDictationFallbackSwitch
import build.raft.dictation.core.dictationPreReadyMaxChunks
import build.raft.dictation.core.resolveDictationAudioCodecs
import build.raft.dictation.core.resolveDictationClientPolicy

// clientPolicy clamping and the pre-ready fallbackUrl switch decision moved to :dictation-core
// (`DictationClientPolicy.kt`). These are the old names; the Raft permit DTO is mapped onto the
// core's `DictationClientPolicyInput` here.

@RaftCoreInternalApi const val VOICE_DICTATION_DEFAULT_CONNECT_TIMEOUT_MS: Long = DICTATION_DEFAULT_CONNECT_TIMEOUT_MS
@RaftCoreInternalApi const val VOICE_DICTATION_DEFAULT_FALLBACK_AFTER_MS: Long = DICTATION_DEFAULT_FALLBACK_AFTER_MS
@RaftCoreInternalApi const val VOICE_DICTATION_DEFAULT_PRE_READY_BUFFER_MS: Long = DICTATION_DEFAULT_PRE_READY_BUFFER_MS

@RaftCoreInternalApi const val VOICE_DICTATION_MIN_CONNECT_TIMEOUT_MS: Long = DICTATION_MIN_CONNECT_TIMEOUT_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_CONNECT_TIMEOUT_MS: Long = DICTATION_MAX_CONNECT_TIMEOUT_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_FALLBACK_AFTER_MS: Long = DICTATION_MIN_FALLBACK_AFTER_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_FALLBACK_AFTER_MS: Long = DICTATION_MAX_FALLBACK_AFTER_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_STOP_DRAIN_TIMEOUT_MS: Long = DICTATION_MIN_STOP_DRAIN_TIMEOUT_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_STOP_DRAIN_TIMEOUT_MS: Long = DICTATION_MAX_STOP_DRAIN_TIMEOUT_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_STOP_POST_ROLL_MS: Long = DICTATION_MIN_STOP_POST_ROLL_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_STOP_POST_ROLL_MS: Long = DICTATION_MAX_STOP_POST_ROLL_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MIN_PRE_READY_BUFFER_MS: Long = DICTATION_MIN_PRE_READY_BUFFER_MS
@RaftCoreInternalApi const val VOICE_DICTATION_MAX_PRE_READY_BUFFER_MS: Long = DICTATION_MAX_PRE_READY_BUFFER_MS

/** Server-computed daily dictation quota warning level (`"none" | "low" | "critical"`). */
@RaftCoreInternalApi
typealias VoiceDictationQuotaWarningLevel = DictationQuotaWarningLevel

@RaftCoreInternalApi
fun resolveVoiceDictationAudioCodecs(raw: List<String>?): List<VoiceDictationAudioCodec> = resolveDictationAudioCodecs(raw)

/** Normalized, clamped client timing and quota-warning policy for one dictation session. */
@RaftCoreInternalApi
typealias ResolvedVoiceDictationClientPolicy = DictationClientPolicy

/**
 * Mirrors `resolveVoiceDictationClientPolicy` (`packages/shared/src/voiceDictationPolicy.ts`) over the
 * Raft permit DTO; the clamping itself is [resolveDictationClientPolicy].
 */
@RaftCoreInternalApi
fun resolveVoiceDictationClientPolicy(
    dto: VoiceDictationClientPolicyDto?,
    hasFallbackUrl: Boolean = false,
    reusablePermit: Boolean? = null,
    streamResume: Boolean? = null,
): ResolvedVoiceDictationClientPolicy =
    resolveDictationClientPolicy(
        input =
            if (dto != null || reusablePermit != null || streamResume != null) {
                DictationClientPolicyInput(
                    connectTimeoutMs = dto?.connectTimeoutMs,
                    fallbackAfterMs = dto?.fallbackAfterMs,
                    stopDrainTimeoutMs = dto?.stopDrainTimeoutMs,
                    stopPostRollMs = dto?.stopPostRollMs,
                    preReadyBufferMs = dto?.preReadyBufferMs,
                    quotaWarning = dto?.quotaWarning,
                    audioCodecs = dto?.audioCodecs,
                    httpFallback = dto?.httpFallback,
                    reusablePermit = reusablePermit ?: dto?.reusablePermit,
                    streamResume = streamResume ?: dto?.streamResume,
                )
            } else {
                null
            },
        hasFallbackUrl = hasFallbackUrl,
    )

@RaftCoreInternalApi
typealias VoiceDictationFallbackSwitchAction = DictationFallbackSwitchAction

@RaftCoreInternalApi
typealias VoiceDictationFallbackSwitchDecision = DictationFallbackSwitchDecision

@RaftCoreInternalApi
fun decideVoiceDictationFallbackSwitch(
    hasFallbackUrl: Boolean,
    reachedReady: Boolean,
    alreadySwitched: Boolean,
): VoiceDictationFallbackSwitchDecision =
    decideDictationFallbackSwitch(hasFallbackUrl = hasFallbackUrl, reachedReady = reachedReady, alreadySwitched = alreadySwitched)

/** Converts logical [preReadyBufferMs] into max queued PCM chunks (matches Web `Math.max(1, Math.ceil(ms / 100))`). */
@RaftCoreInternalApi
fun voiceDictationPreReadyMaxChunks(
    preReadyBufferMs: Long,
    chunkDurationMs: Int = VOICE_DICTATION_CHUNK_DURATION_MS,
): Int = dictationPreReadyMaxChunks(preReadyBufferMs = preReadyBufferMs, chunkDurationMs = chunkDurationMs)
