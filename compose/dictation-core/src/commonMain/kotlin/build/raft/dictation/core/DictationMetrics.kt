package build.raft.dictation.core

// Pure zero-text session metrics, stop reasons, error codes, and closed-set timing log formatting.
// Every value retained or logged here is a closed-set enum, boolean, or non-negative whole number:
// never transcript text, permit tokens, URLs, server/channel IDs, or audio bytes.

/** Closed stop reason for a voice dictation session (`stopped_by` attribute). */
enum class DictationStopReason(val wire: String) {
    Button("button"),
    Esc("esc"),
    Blur("blur"),
    Error("error"),
    Server("server"),
    Submit("submit"),
    Reset("reset"),
    Interruption("interruption"),
    RouteChange("route_change"),
    AppBackground("app_background"),
    AudioStall("audio_stall"),
}

/**
 * Closed error code set emitted on `slock.composer.voice_dictation_session`'s `error_code` attribute
 * strictly when `stopped_by == "error"`.
 */
enum class DictationSessionErrorCode(val wire: String) {
    Disabled("disabled"),
    InvalidRequest("invalid_request"),
    QuotaExceeded("quota_exceeded"),
    SessionLimitReached("session_limit_reached"),
    Busy("busy"),
    RateLimited("rate_limited"),
    Unavailable("unavailable"),
    MicPermission("mic_permission"),
    MicBusy("mic_busy"),
    MicNone("mic_none"),
    MicUnsupported("mic_unsupported"),
    MicEnded("mic_ended"),
    MicSilent("mic_silent"),
    ConnectionLost("connection_lost"),
    Failed("failed"),
}

/** Closed set of dictation engine error codes aligned with the holt-live shared dictation vectors. */
enum class DictationErrorCode(val wire: String) {
    Disabled("disabled"),
    ReusableDisabled("reusable_disabled"),
    HttpFallbackDisabled("http_fallback_disabled"),
    InvalidRequest("invalid_request"),
    QuotaExceeded("quota_exceeded"),
    SessionLimitReached("session_limit_reached"),
    Busy("busy"),
    RateLimited("rate_limited"),
    Unavailable("unavailable"),
    DurationExceeded("duration_exceeded"),
    TooLarge("too_large"),
    MicPermission("mic_permission"),
    MicBusy("mic_busy"),
    MicNone("mic_none"),
    MicUnsupported("mic_unsupported"),
    MicEnded("mic_ended"),
    MicSilent("mic_silent"),
    ConnectionLost("connection_lost"),
    Timeout("timeout"),
    Failed("failed"),
}

/** Structured dictation error emitted by [DictationEngine]. */
data class DictationError(
    val code: DictationErrorCode,
    val retryAfterSeconds: Int? = null,
    val quota: DictationQuota? = null,
    val reason: String? = null,
    val isNetworkFailure: Boolean = true,
    val fromPermit: Boolean = false,
    val fromAudioCapture: Boolean = false,
    val streamErrorCode: DictationV2ErrorCode? = null,
    val streamErrorMessage: String? = null,
    val opaqueCause: Any? = null,
) {
    companion object {
        fun fromStreamError(
            code: DictationV2ErrorCode,
            message: String? = null,
        ): DictationError {
            val mapped =
                when (code) {
                    DictationV2ErrorCode.SessionLimitReached -> DictationErrorCode.SessionLimitReached
                    DictationV2ErrorCode.QuotaExceeded -> DictationErrorCode.QuotaExceeded
                    DictationV2ErrorCode.Busy -> DictationErrorCode.Busy
                    DictationV2ErrorCode.Unavailable -> DictationErrorCode.Unavailable
                    DictationV2ErrorCode.InvalidPermit,
                    DictationV2ErrorCode.ProtocolError,
                    DictationV2ErrorCode.ResumeRefused,
                    -> DictationErrorCode.Failed
                    is DictationV2ErrorCode.Unknown -> {
                        val lower = code.raw.lowercase()
                        when {
                            "quota" in lower -> DictationErrorCode.QuotaExceeded
                            "rate" in lower -> DictationErrorCode.RateLimited
                            "unavailable" in lower || "upstream" in lower -> DictationErrorCode.Unavailable
                            else -> DictationErrorCode.ConnectionLost
                        }
                    }
                }
            return DictationError(
                code = mapped,
                isNetworkFailure = false,
                streamErrorCode = code,
                streamErrorMessage = message,
            )
        }
    }
}

/**
 * Whether a WebSocket error code is recoverable via pre-ready `fallbackUrl` switch or whole-utterance
 * HTTP fallback (`ws-v2-protocol.vectors.json` `constants.recoverableWsErrorsForHttpFallback`).
 */
internal fun isRecoverableWsError(code: DictationErrorCode): Boolean =
    code == DictationErrorCode.ConnectionLost ||
        code == DictationErrorCode.Unavailable ||
        code == DictationErrorCode.Timeout

/** Maps a [DictationError] to the closed 15-value [DictationSessionErrorCode] telemetry set. */
fun dictationSessionErrorCode(error: DictationError): DictationSessionErrorCode =
    when (error.code) {
        DictationErrorCode.Disabled -> DictationSessionErrorCode.Disabled
        DictationErrorCode.InvalidRequest -> DictationSessionErrorCode.InvalidRequest
        DictationErrorCode.QuotaExceeded -> DictationSessionErrorCode.QuotaExceeded
        DictationErrorCode.SessionLimitReached -> DictationSessionErrorCode.SessionLimitReached
        DictationErrorCode.Busy -> DictationSessionErrorCode.Busy
        DictationErrorCode.RateLimited -> DictationSessionErrorCode.RateLimited
        DictationErrorCode.Unavailable -> DictationSessionErrorCode.Unavailable
        DictationErrorCode.MicPermission -> DictationSessionErrorCode.MicPermission
        DictationErrorCode.MicBusy -> DictationSessionErrorCode.MicBusy
        DictationErrorCode.MicNone -> DictationSessionErrorCode.MicNone
        DictationErrorCode.MicUnsupported -> DictationSessionErrorCode.MicUnsupported
        DictationErrorCode.MicEnded -> DictationSessionErrorCode.MicEnded
        DictationErrorCode.MicSilent -> DictationSessionErrorCode.MicSilent
        DictationErrorCode.ConnectionLost -> DictationSessionErrorCode.ConnectionLost
        DictationErrorCode.ReusableDisabled,
        DictationErrorCode.HttpFallbackDisabled,
        DictationErrorCode.DurationExceeded,
        DictationErrorCode.TooLarge,
        DictationErrorCode.Timeout,
        DictationErrorCode.Failed,
        ->
            if (error.fromPermit && error.isNetworkFailure) {
                DictationSessionErrorCode.ConnectionLost
            } else {
                DictationSessionErrorCode.Failed
            }
    }

/** Per-session handshake & permit timing breakdown for diagnostic logs and telemetry enrichment. */
data class DictationSessionTiming(
    val permitMs: Long? = null,
    val wsConnectMs: Long? = null,
    val readyWaitMs: Long? = null,
    val parallelPermit: Boolean = false,
    val callerContextFallback: Boolean = false,
    val sessionSeq: Int? = null,
    val enginePreloaded: Boolean? = null,
    val micWarmed: Boolean? = null,
    /** Mic permission state captured right before `connect_mode` resolved; null if not captured. */
    val micPermissionState: DictationMicPermissionState? = null,
    /** Actual microphone capture profile active for this session; null when not applicable. */
    val captureProfile: DictationCaptureProfile? = null,
)

/**
 * Closed `capture_profile` enum on `slock.composer.voice_dictation_session` (`#wg-live:#93`):
 * records the actual microphone capture profile activated on the device (`raw` vs
 * `voice_processing`). A `null` value means capture profile does not apply (e.g. desktop) or
 * capture did not start.
 */
enum class DictationCaptureProfile(val wire: String) {
    Raw("raw"),
    VoiceProcessing("voice_processing"),
}

/**
 * Closed `mic_permission_state` enum on `slock.composer.voice_dictation_session` (web parity, slock#19601).
 * [Pending] is the web "Permissions API probe not settled yet" token; native platforms read their
 * permission synchronously and never emit it. A `null` state means it was not captured.
 */
enum class DictationMicPermissionState(val wire: String) {
    Granted("granted"),
    Prompt("prompt"),
    Denied("denied"),
    Unsupported("unsupported"),
    Pending("pending"),
}

/** Immutable zero-text summary emitted once per ended voice dictation session. */
data class DictationSessionSummary(
    val mode: DictationSessionMode,
    val stoppedBy: DictationStopReason,
    val durationMs: Long,
    val utterances: Int,
    val finalsCount: Int,
    val stopAfterFinalMs: Long?,
    val stopAfterLastPartialMs: Long?,
    val maxMidSentenceGapMs: Long?,
    val maxGapBetweenFinalsMs: Long?,
    val preReadyChunksQueued: Int,
    val preReadyChunksSent: Int,
    val micStartMs: Long?,
    val connectMs: Long?,
    val firstPartialMs: Long?,
    val finishingMs: Long?,
    val streamUrlSource: String?,
    val errorCode: DictationSessionErrorCode?,
    /** Permit round-trip duration in whole ms, omitted if not reached. */
    val permitMs: Long? = null,
    /** WebSocket handshake duration (`connect` start -> open) in whole ms, omitted if not reached. */
    val wsConnectMs: Long? = null,
    /** WebSocket open -> `{ "deck": "ready" }` duration in whole ms, omitted if not reached. */
    val readyWaitMs: Long? = null,
    /** 1-based dictation attempt counter within this process/controller (`session_seq`). */
    val sessionSeq: Int? = null,
    /** True when client HTTP/codec prewarm completed before press (`engine_preloaded`). */
    val enginePreloaded: Boolean? = null,
    /** True when mic capture reused a prewarmed audio pipeline, null if unknown/not applicable (`mic_warmed`). */
    val micWarmed: Boolean? = null,
    /** Mic permission state captured right before `connect_mode` resolved (`mic_permission_state`). */
    val micPermissionState: DictationMicPermissionState? = null,
    /** Actual microphone capture profile activated on the device (`capture_profile`, `#wg-live:#93`). */
    val captureProfile: DictationCaptureProfile? = null,
    /** `"parallel"` when permit ran concurrently with mic start, `"serial"` otherwise (`connect_mode`). */
    val connectMode: String? = null,
    /** True when the session switched from primary `url` to `fallbackUrl` before `ready`. */
    val usedFallback: Boolean = false,
    /** Codec announced in the last `start` frame sent (`audio_codec`, `#wg-live:#39`). */
    val audioCodec: DictationAudioCodec = DictationAudioCodec.Pcm16,
    /** Audio bytes actually sent as WebSocket binary messages (`wire_audio_bytes`). */
    val wireAudioBytes: Long = 0L,
    /** PCM16 bytes captured and handed to the wire, before any compression (`pcm_audio_bytes`). */
    val pcmAudioBytes: Long = 0L,
    /** Why a session that wanted Opus sent PCM16 (`codec_fallback`); `null` when Opus was not wanted or was used. */
    val codecFallback: DictationCodecFallbackReason? = null,
    /** `ws`, or `http_fallback` when the text came (or was meant to come) from `POST /v1/dictate` (`#wg-live:#42`). */
    val transport: DictationTransport = DictationTransport.Ws,
    val fallbackReason: DictationFallbackReason? = null,
    val fallbackAttempt: DictationFallbackAttempt? = null,
    val fallbackResult: DictationFallbackResult? = null,
    /** Mic release -> fallback text applied, in whole ms. */
    val releaseToTextMs: Long? = null,
    /** Length of the locally retained utterance audio, in whole ms. */
    val bufferedMs: Long? = null,
    /** Successful mid-stream WS disconnect-resumes in this session (`resumes`, `#wg-live:#85`). */
    val resumes: Int = 0,
    /** Total WS disconnect-resume reconnect attempts in this session (`resume_attempts`, `#wg-live:#85`). */
    val resumeAttempts: Int = 0,
    /** Total buffered audio replayed across resume segments, whole non-neg ms (`resume_replayed_ms`, `#wg-live:#85`). */
    val resumeReplayedMs: Long = 0L,
    /** Cumulative disconnect-to-resumed gap duration across drops, whole non-neg ms (`resume_gap_ms_total`, `#wg-live:#85`). */
    val resumeGapMsTotal: Long = 0L,
    /** Longest single disconnect-to-resumed gap duration, whole non-neg ms (`resume_gap_ms_max`, `#wg-live:#85`). */
    val resumeGapMsMax: Long = 0L,
    /** Peak local audio ring buffer depth retained for resume, whole non-neg ms (`resume_buffer_peak_ms`, `#wg-live:#85`). */
    val resumeBufferPeakMs: Long = 0L,
    /** Closed resume outcome enum (`resume_outcome`, `#wg-live:#85`); `null` when stream resume was inactive. */
    val resumeOutcome: DictationResumeOutcome? = null,
)

/**
 * Pure per-session accumulator mirroring `voiceDictationSessionMetrics.ts`.
 * Retains zero transcript text — incoming snapshot slices are inspected strictly for whitespace
 * emptiness and discarded immediately.
 */
class DictationSessionMetrics(
    var mode: DictationSessionMode,
    val startedAtMs: Long,
) {
    var micReadyAtMs: Long? = null
    var connectedAtMs: Long? = null
    var firstPartialAtMs: Long? = null
    var streamUrlSource: String? = null
    var usedFallback: Boolean = false
    var audioCodec: DictationAudioCodec = DictationAudioCodec.Pcm16
    var wireAudioBytes: Long = 0L
    var pcmAudioBytes: Long = 0L
    var codecFallback: DictationCodecFallbackReason? = null
    var transport: DictationTransport = DictationTransport.Ws
    var fallbackReason: DictationFallbackReason? = null
    var fallbackAttempt: DictationFallbackAttempt? = null
    var fallbackResult: DictationFallbackResult? = null
    var releaseToTextMs: Long? = null
    var bufferedMs: Long? = null
    var resumes: Int = 0
    var resumeAttempts: Int = 0
    var resumeReplayedMs: Long = 0L
    var resumeGapMsTotal: Long = 0L
    var resumeGapMsMax: Long = 0L
    var resumeBufferPeakMs: Long = 0L
    var resumeOutcome: DictationResumeOutcome? = null
    var stopRequestedAtMs: Long? = null
        private set
    var stoppedBy: DictationStopReason? = null
        private set
    var durationMs: Long? = null
        private set
    var stopAfterFinalMs: Long? = null
        private set
    var stopAfterLastPartialMs: Long? = null
        private set
    var utterances: Int = 0
        private set
    var finalsCount: Int = 0
        private set
    var utteranceActive: Boolean = false
        private set
    var lastUtterancePartialAtMs: Long? = null
        private set
    var lastFinalAtMs: Long? = null
        private set
    var lastSpeechAtMs: Long? = null
        private set
    var maxMidSentenceGapMs: Long? = null
        private set
    var maxGapBetweenFinalsMs: Long? = null
        private set
    var preReadyChunksQueued: Int = 0
    var preReadyChunksSent: Int = 0
    var lastSnapshotStableLen: Int = 0
        private set
    var emitted: Boolean = false
        private set

    fun recordPartial(
        text: String,
        timestampMs: Long,
        isActiveSession: Boolean,
    ) {
        val nonEmpty = text.trim().isNotEmpty()
        if (nonEmpty && firstPartialAtMs == null) {
            firstPartialAtMs = timestampMs
        }
        if (!isActiveSession || !nonEmpty) return
        if (!utteranceActive) {
            lastFinalAtMs?.let { lastFinal ->
                maxGapBetweenFinalsMs = maxNullable(maxGapBetweenFinalsMs, timestampMs - lastFinal)
            }
            utteranceActive = true
        } else {
            lastUtterancePartialAtMs?.let { lastPartial ->
                maxMidSentenceGapMs = maxNullable(maxMidSentenceGapMs, timestampMs - lastPartial)
            }
        }
        lastUtterancePartialAtMs = timestampMs
        lastSpeechAtMs = timestampMs
    }

    fun recordFinal(
        text: String,
        timestampMs: Long,
        isActiveSession: Boolean,
    ) {
        finalsCount += 1
        val nonEmpty = text.trim().isNotEmpty()
        if (nonEmpty) {
            utterances += 1
            if (firstPartialAtMs == null) {
                firstPartialAtMs = timestampMs
            }
        }
        if (!isActiveSession) return
        if (nonEmpty) {
            if (!utteranceActive) {
                lastFinalAtMs?.let { lastFinal ->
                    maxGapBetweenFinalsMs = maxNullable(maxGapBetweenFinalsMs, timestampMs - lastFinal)
                }
            }
            lastSpeechAtMs = timestampMs
        }
        utteranceActive = false
        lastUtterancePartialAtMs = null
        lastFinalAtMs = timestampMs
    }

    /** Records zero-text pause/utterance telemetry from a v2 `{ "deck": "text" }` snapshot. */
    fun recordSnapshot(
        text: String,
        stableLen: Int,
        refined: Boolean,
        timestampMs: Long,
        isActiveSession: Boolean,
    ) {
        if (refined) return
        val clampedStable = stableLen.coerceIn(0, text.length)
        val hasPartialTail = clampedStable < text.length
        if (!hasPartialTail && text.trim().isNotEmpty() && clampedStable > lastSnapshotStableLen) {
            lastSnapshotStableLen = clampedStable
            recordFinal(text = text, timestampMs = timestampMs, isActiveSession = isActiveSession)
            return
        }
        if (hasPartialTail) {
            if (clampedStable > lastSnapshotStableLen) {
                lastSnapshotStableLen = clampedStable
                recordFinal(
                    text = text.substring(0, clampedStable),
                    timestampMs = timestampMs,
                    isActiveSession = isActiveSession,
                )
            }
            recordPartial(
                text = text.substring(clampedStable),
                timestampMs = timestampMs,
                isActiveSession = isActiveSession,
            )
        }
    }

    /** Freezes duration and post-speech stop delays at the first stop request (idempotent). */
    fun freezeStop(
        stoppedBy: DictationStopReason,
        stopAtMs: Long,
    ) {
        if (stopRequestedAtMs != null) return
        stopRequestedAtMs = stopAtMs
        this.stoppedBy = stoppedBy
        durationMs = (stopAtMs - startedAtMs).coerceAtLeast(0L)
        stopAfterFinalMs = lastFinalAtMs?.let { (stopAtMs - it).coerceAtLeast(0L) }
        stopAfterLastPartialMs = lastSpeechAtMs?.let { (stopAtMs - it).coerceAtLeast(0L) }
    }

    /**
     * Builds the immutable session summary at most once per session; subsequent calls return
     * `null` so a session can never emit duplicate telemetry across concurrent teardown paths.
     */
    fun buildSummary(
        stoppedBy: DictationStopReason,
        finishingMs: Long?,
        errorCode: DictationSessionErrorCode?,
        nowMs: Long,
    ): DictationSessionSummary? {
        if (emitted) return null
        emitted = true
        val endAt = stopRequestedAtMs ?: nowMs
        val resolvedDurationMs = durationMs ?: (endAt - startedAtMs).coerceAtLeast(0L)
        return DictationSessionSummary(
            mode = mode,
            stoppedBy = stoppedBy,
            durationMs = resolvedDurationMs.coerceAtLeast(0L),
            utterances = utterances.coerceAtLeast(0),
            finalsCount = finalsCount.coerceAtLeast(0),
            stopAfterFinalMs = stopAfterFinalMs?.coerceAtLeast(0L),
            stopAfterLastPartialMs = stopAfterLastPartialMs?.coerceAtLeast(0L),
            maxMidSentenceGapMs = maxMidSentenceGapMs?.coerceAtLeast(0L),
            maxGapBetweenFinalsMs = maxGapBetweenFinalsMs?.coerceAtLeast(0L),
            preReadyChunksQueued = preReadyChunksQueued.coerceAtLeast(0),
            preReadyChunksSent = preReadyChunksSent.coerceAtLeast(0),
            micStartMs = micReadyAtMs?.let { (it - startedAtMs).coerceAtLeast(0L) },
            connectMs = connectedAtMs?.let { (it - startedAtMs).coerceAtLeast(0L) },
            firstPartialMs = firstPartialAtMs?.let { (it - startedAtMs).coerceAtLeast(0L) },
            finishingMs = finishingMs?.coerceAtLeast(0L),
            streamUrlSource = streamUrlSource,
            errorCode = errorCode,
            usedFallback = usedFallback,
            audioCodec = audioCodec,
            wireAudioBytes = wireAudioBytes.coerceAtLeast(0L),
            pcmAudioBytes = pcmAudioBytes.coerceAtLeast(0L),
            codecFallback = codecFallback,
            transport = transport,
            fallbackReason = fallbackReason,
            fallbackAttempt = fallbackAttempt,
            fallbackResult = fallbackResult,
            releaseToTextMs = releaseToTextMs?.coerceAtLeast(0L),
            bufferedMs = bufferedMs?.coerceAtLeast(0L),
            resumes = resumes.coerceAtLeast(0),
            resumeAttempts = resumeAttempts.coerceAtLeast(0),
            resumeReplayedMs = resumeReplayedMs.coerceAtLeast(0L),
            resumeGapMsTotal = resumeGapMsTotal.coerceAtLeast(0L),
            resumeGapMsMax = resumeGapMsMax.coerceAtLeast(0L),
            resumeBufferPeakMs = resumeBufferPeakMs.coerceAtLeast(0L),
            resumeOutcome = resumeOutcome,
        )
    }

    private fun maxNullable(current: Long?, candidate: Long): Long {
        val nonNeg = candidate.coerceAtLeast(0L)
        return if (current == null) nonNeg else maxOf(current, nonNeg)
    }
}

/**
 * Produces the ordered closed-set / numeric-only fields for the `voice_dictation_session_timing`
 * diagnostic log event (exact key order preserved for log volume/privacy tests).
 */
fun formatDictationSessionTimingLogFields(
    summary: DictationSessionSummary,
    timing: DictationSessionTiming,
): Map<String, Any?> =
    linkedMapOf<String, Any?>(
        "mode" to summary.mode.wire,
        "stoppedBy" to summary.stoppedBy.wire,
        "durationMs" to summary.durationMs.coerceAtLeast(0L),
        "micStartMs" to (summary.micStartMs?.coerceAtLeast(0L) ?: "none"),
        "permitMs" to (timing.permitMs?.coerceAtLeast(0L) ?: "none"),
        "wsConnectMs" to (timing.wsConnectMs?.coerceAtLeast(0L) ?: "none"),
        "readyWaitMs" to (timing.readyWaitMs?.coerceAtLeast(0L) ?: "none"),
        "connectMs" to (summary.connectMs?.coerceAtLeast(0L) ?: "none"),
        "firstPartialMs" to (summary.firstPartialMs?.coerceAtLeast(0L) ?: "none"),
        "finishingMs" to (summary.finishingMs?.coerceAtLeast(0L) ?: "none"),
        "parallelPermit" to timing.parallelPermit,
        "callerContextFallback" to timing.callerContextFallback,
        "preReadyQueued" to summary.preReadyChunksQueued.coerceAtLeast(0),
        "preReadySent" to summary.preReadyChunksSent.coerceAtLeast(0),
        "streamSource" to (sanitizeDictationStreamUrlSource(summary.streamUrlSource) ?: DICTATION_STREAM_URL_SOURCE_UNKNOWN),
        "usedFallback" to summary.usedFallback,
        "codec" to summary.audioCodec.wire,
        "wireBytes" to summary.wireAudioBytes.coerceAtLeast(0L),
        "pcmBytes" to summary.pcmAudioBytes.coerceAtLeast(0L),
        "codecFallback" to (summary.codecFallback?.wire ?: "none"),
        "errorCode" to (summary.errorCode?.wire ?: "none"),
    ).apply {
        val resolvedProfile = summary.captureProfile ?: timing.captureProfile
        if (resolvedProfile != null) {
            put("capture_profile", resolvedProfile.wire)
        }
    }
