package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DictationCaptureProfile
import build.raft.dictation.core.DictationResumeOutcome
import build.raft.dictation.core.DictationSessionErrorCode
import build.raft.dictation.core.DictationSessionMetrics
import build.raft.dictation.core.DictationSessionMode
import build.raft.dictation.core.DictationSessionSummary
import build.raft.dictation.core.DictationStopReason
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Pure per-session pause, timing, and pre-ready audio buffer telemetry accumulator for composer
// streaming voice dictation v2 (`#wg-mobile-sync:#357`). Core accumulators live in :dictation-core
// (`DictationMetrics.kt`); this file keeps the old names and Raft client trace serialization.

/** Canonical trace family name registered in `botiverse/slock` `TRACE_FAMILY_REGISTRY`. */
@RaftCoreInternalApi
const val VoiceDictationSessionEventName: String = "slock.composer.voice_dictation_session"

/** Closed gesture mode for a voice dictation session (`mode` attribute). */
@RaftCoreInternalApi
typealias VoiceDictationSessionMode = DictationSessionMode

/** Closed stop reason for a voice dictation session (`stopped_by` attribute). */
@RaftCoreInternalApi
typealias VoiceDictationStopReason = DictationStopReason

/** Closed `capture_profile` enum emitted on `slock.composer.voice_dictation_session` (`#wg-live:#93`). */
@RaftCoreInternalApi
typealias VoiceDictationCaptureProfile = DictationCaptureProfile

/** Closed `resume_outcome` enum emitted on `slock.composer.voice_dictation_session` (`#wg-live:#85`). */
@RaftCoreInternalApi
typealias VoiceDictationResumeOutcome = DictationResumeOutcome

/**
 * Closed error code set matching `VOICE_DICTATION_ERROR_CODES` in web `voiceDictationTransport.ts`.
 * Emitted on `error_code` strictly when `stopped_by == "error"`.
 */
@RaftCoreInternalApi
typealias VoiceDictationSessionErrorCode = DictationSessionErrorCode

/** Closed set of `client_scheme` values mirroring web `directPutClientScheme`. */
@RaftCoreInternalApi
val VoiceDictationAllowedClientSchemes: Set<String> = setOf("app", "https", "http", "other")

/** Classifies a typed [VoiceDictationV2Error] into the closed [VoiceDictationSessionErrorCode] set. */
@RaftCoreInternalApi
fun voiceDictationSessionErrorCode(error: VoiceDictationV2Error): VoiceDictationSessionErrorCode =
    when (error) {
        VoiceDictationV2Error.PermissionDenied -> VoiceDictationSessionErrorCode.MicPermission
        VoiceDictationV2Error.DeviceUnavailable -> VoiceDictationSessionErrorCode.MicNone
        VoiceDictationV2Error.MicrophoneSilent -> VoiceDictationSessionErrorCode.MicSilent
        is VoiceDictationV2Error.AudioCaptureFailed -> VoiceDictationSessionErrorCode.Failed
        is VoiceDictationV2Error.PermitRefused ->
            when (val failure = error.failure) {
                is VoiceDictationV2PermitFailure.Disabled -> VoiceDictationSessionErrorCode.Disabled
                is VoiceDictationV2PermitFailure.InvalidRequest -> VoiceDictationSessionErrorCode.InvalidRequest
                is VoiceDictationV2PermitFailure.QuotaExceeded -> VoiceDictationSessionErrorCode.QuotaExceeded
                is VoiceDictationV2PermitFailure.RateLimited -> VoiceDictationSessionErrorCode.RateLimited
                is VoiceDictationV2PermitFailure.Unavailable -> VoiceDictationSessionErrorCode.Unavailable
                is VoiceDictationV2PermitFailure.Failed ->
                    if (failure.isNetworkFailure()) {
                        VoiceDictationSessionErrorCode.ConnectionLost
                    } else {
                        VoiceDictationSessionErrorCode.Failed
                    }
            }
        is VoiceDictationV2Error.StreamError ->
            when (val code = error.code) {
                VoiceDictationV2ErrorCode.SessionLimitReached -> VoiceDictationSessionErrorCode.SessionLimitReached
                VoiceDictationV2ErrorCode.QuotaExceeded -> VoiceDictationSessionErrorCode.QuotaExceeded
                VoiceDictationV2ErrorCode.Busy -> VoiceDictationSessionErrorCode.Busy
                VoiceDictationV2ErrorCode.Unavailable -> VoiceDictationSessionErrorCode.Unavailable
                VoiceDictationV2ErrorCode.InvalidPermit,
                VoiceDictationV2ErrorCode.ProtocolError,
                VoiceDictationV2ErrorCode.ResumeRefused,
                -> VoiceDictationSessionErrorCode.ConnectionLost
                is VoiceDictationV2ErrorCode.Unknown -> {
                    val lower = code.raw.lowercase()
                    when {
                        "quota" in lower -> VoiceDictationSessionErrorCode.QuotaExceeded
                        "rate" in lower -> VoiceDictationSessionErrorCode.RateLimited
                        "unavailable" in lower || "upstream" in lower -> VoiceDictationSessionErrorCode.Unavailable
                        else -> VoiceDictationSessionErrorCode.ConnectionLost
                    }
                }
            }
        is VoiceDictationV2Error.ConnectionLost -> VoiceDictationSessionErrorCode.ConnectionLost
    }

/** Immutable zero-text summary emitted once per ended composer voice dictation session. */
@RaftCoreInternalApi
typealias VoiceDictationSessionSummary = DictationSessionSummary

/** Pure per-session accumulator mirroring `voiceDictationSessionMetrics.ts`. */
@RaftCoreInternalApi
typealias VoiceDictationSessionMetrics = DictationSessionMetrics

/**
 * Serializes [summary] into snake_case attributes for `slock.composer.voice_dictation_session`.
 */
@RaftCoreInternalApi
fun voiceDictationSessionTraceAttrs(
    summary: VoiceDictationSessionSummary,
    clientScheme: String? = null,
): JsonObject =
    buildJsonObject {
        put("mode", summary.mode.wire)
        put("stopped_by", summary.stoppedBy.wire)
        put("duration_ms", summary.durationMs.coerceAtLeast(0L))
        put("utterances", summary.utterances.coerceAtLeast(0))
        put("finals_count", summary.finalsCount.coerceAtLeast(0))
        summary.stopAfterFinalMs?.let { put("stop_after_final_ms", it.coerceAtLeast(0L)) }
        summary.stopAfterLastPartialMs?.let { put("stop_after_last_partial_ms", it.coerceAtLeast(0L)) }
        summary.maxMidSentenceGapMs?.let { put("max_midsentence_gap_ms", it.coerceAtLeast(0L)) }
        summary.maxGapBetweenFinalsMs?.let { put("max_gap_between_finals_ms", it.coerceAtLeast(0L)) }
        put("pre_ready_chunks_queued", summary.preReadyChunksQueued.coerceAtLeast(0))
        put("pre_ready_chunks_sent", summary.preReadyChunksSent.coerceAtLeast(0))
        summary.sessionSeq?.takeIf { it > 0 }?.let { put("session_seq", it) }
        summary.enginePreloaded?.let { put("engine_preloaded", it) }
        summary.micWarmed?.let { put("mic_warmed", it) }
        summary.micPermissionState?.let { put("mic_permission_state", it.wire) }
        summary.captureProfile?.let { put("capture_profile", it.wire) }
        summary.connectMode?.takeIf { it == "parallel" || it == "serial" }?.let { put("connect_mode", it) }
        summary.micStartMs?.let { put("mic_start_ms", it.coerceAtLeast(0L)) }
        summary.permitMs?.let { put("permit_ms", it.coerceAtLeast(0L)) }
        summary.wsConnectMs?.let { ms ->
            val clamped = ms.coerceAtLeast(0L)
            put("ws_connect_ms", clamped)
            put("ws_open_ms", clamped)
        }
        summary.readyWaitMs?.let { put("ready_wait_ms", it.coerceAtLeast(0L)) }
        summary.connectMs?.let { put("connect_ms", it.coerceAtLeast(0L)) }
        summary.firstPartialMs?.let { put("first_partial_ms", it.coerceAtLeast(0L)) }
        summary.finishingMs?.let { put("finishing_ms", it.coerceAtLeast(0L)) }
        put("stream_url_source", sanitizeVoiceStreamUrlSource(summary.streamUrlSource) ?: VOICE_STREAM_URL_SOURCE_UNKNOWN)
        put("used_fallback", summary.usedFallback)
        put("audio_codec", summary.audioCodec.wire)
        put("wire_audio_bytes", summary.wireAudioBytes.coerceAtLeast(0L))
        put("pcm_audio_bytes", summary.pcmAudioBytes.coerceAtLeast(0L))
        summary.codecFallback?.let { put("codec_fallback", it.wire) }
        put("transport", summary.transport.wire)
        summary.fallbackReason?.let { put("fallback_reason", it.wire) }
        summary.fallbackAttempt?.let { put("fallback_attempt", it.wire) }
        summary.fallbackResult?.let { put("fallback_result", it.wire) }
        summary.releaseToTextMs?.let { put("release_to_text_ms", it.coerceAtLeast(0L)) }
        summary.bufferedMs?.let { put("buffered_ms", it.coerceAtLeast(0L)) }
        put("resumes", summary.resumes.coerceAtLeast(0))
        put("resume_attempts", summary.resumeAttempts.coerceAtLeast(0))
        put("resume_replayed_ms", summary.resumeReplayedMs.coerceAtLeast(0L))
        put("resume_gap_ms_total", summary.resumeGapMsTotal.coerceAtLeast(0L))
        put("resume_gap_ms_max", summary.resumeGapMsMax.coerceAtLeast(0L))
        put("resume_buffer_peak_ms", summary.resumeBufferPeakMs.coerceAtLeast(0L))
        summary.resumeOutcome?.let { put("resume_outcome", it.wire) }
        if (summary.stoppedBy == VoiceDictationStopReason.Error) {
            put("error_code", (summary.errorCode ?: VoiceDictationSessionErrorCode.Failed).wire)
        }
        clientScheme
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
            ?.let { normalized ->
                put("client_scheme", if (normalized in VoiceDictationAllowedClientSchemes) normalized else "other")
            }
    }
