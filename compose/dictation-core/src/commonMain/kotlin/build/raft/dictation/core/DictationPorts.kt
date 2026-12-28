package build.raft.dictation.core

import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow

// Injection ports, public state/event types, and configuration for [DictationEngine].
// Zero Raft, Ktor, Compose, or UI dependencies.

/** RFC 6455 normal WebSocket closure code (`1000`). */
const val DICTATION_WS_NORMAL_CLOSURE: Int = 1000

/** holt-live WebSocket close code for v2 protocol / unsupported codec rejection (`4003`). */
const val DICTATION_WS_CLOSE_PROTOCOL_ERROR: Int = 4003

/** Strict fail-closed pre-ready PCM chunk cap (100 * 100 ms = 10 s). */
const val DICTATION_MAX_PRE_READY_CHUNKS: Int = 100

/** Default leading all-zero audio duration (ms) before emitting `mic_silent`. */
const val DICTATION_DEFAULT_DEAD_MIC_SILENCE_MS: Long = 3_500L

/** Default mid-session zero-PCM-callback stall duration (ms) before graceful `audio_stall` stop (`#wg-live:#95`). */
const val DICTATION_DEFAULT_AUDIO_STALL_MS: Long = 6_000L

/** Default minimum recording duration (ms) below which a textless button stop is silently ignored. */
const val DICTATION_DEFAULT_MIN_RECORDING_MS: Long = 500L

/** Default final-seconds countdown window before session or daily quota cap. */
const val DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS: Int = 60

/** Normalized raw PCM16 RMS threshold above which recent speech counts as in-flight on Send (`#wg-live:#71`). */
const val DICTATION_SUBMIT_FLUSH_SPEECH_RMS_THRESHOLD: Float = 0.022f

/** Recency window (ms) for normalized raw RMS >= [DICTATION_SUBMIT_FLUSH_SPEECH_RMS_THRESHOLD] (`#wg-live:#71`). */
const val DICTATION_SUBMIT_FLUSH_SPEECH_WINDOW_MS: Long = 800L

/** Recency window (ms) for an effective transcript update that changed text (`#wg-live:#71`). */
const val DICTATION_SUBMIT_FLUSH_TRANSCRIPT_WINDOW_MS: Long = 600L

/** Hard ceiling (ms) for conditional submit-flush short wait before forcing send (`#wg-live:#71`). */
const val DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS: Long = 700L

// Short ASCII RFC 6455 close reasons sent with DICTATION_WS_NORMAL_CLOSURE (1000).
const val DICTATION_CLOSE_REASON_DONE: String = "done"
const val DICTATION_CLOSE_REASON_USER_CANCEL: String = "user_cancel"
const val DICTATION_CLOSE_REASON_OWNER_CHANGED: String = "owner_changed"
const val DICTATION_CLOSE_REASON_DRAIN_TIMEOUT: String = "drain_timeout"
const val DICTATION_CLOSE_REASON_PRE_READY_OVERFLOW: String = "pre_ready_overflow"
const val DICTATION_CLOSE_REASON_CODEC_FALLBACK: String = "codec_fallback"
const val DICTATION_CLOSE_REASON_SUBMIT: String = "submit"
const val DICTATION_CLOSE_REASON_SUPERSEDED: String = "superseded"
const val DICTATION_CLOSE_REASON_ERROR: String = "error"
const val DICTATION_CLOSE_REASON_FALLBACK: String = "fallback"
const val DICTATION_CLOSE_REASON_CONNECT_TIMEOUT: String = "connect_timeout"
const val DICTATION_CLOSE_REASON_WARM_RECYCLED: String = "warm_recycled"
const val DICTATION_CLOSE_REASON_WARM_DISPOSED: String = "warm_disposed"

// ---- Injection ports ----

/** Mints single-use v2 permits (for WS `/v1/stream` and HTTP `/v1/dictate`). */
fun interface DictationPermitProvider {
    suspend fun requestPermit(request: DictationPermitRequest): DictationPermitResult
}

/** Incoming events on a connected [DictationStreamSocket]. */
sealed interface DictationSocketEvent {
    data class Text(val text: String) : DictationSocketEvent

    class Binary(val bytes: ByteArray) : DictationSocketEvent

    /**
     * Emitted once when the socket closes.
     * [unexpected] may be provided explicitly by adapters that already compute it; when `null`,
     * [DictationEngine] computes it from whether a local close or terminal server frame occurred.
     */
    data class Closed(
        val code: Int? = null,
        val reason: String? = null,
        val causeMessage: String? = null,
        val unexpected: Boolean? = null,
    ) : DictationSocketEvent
}

/** Connected WebSocket returned by [DictationStreamTransport.open] after HTTP 101 upgrade. */
interface DictationStreamSocket {
    val events: Flow<DictationSocketEvent>

    suspend fun sendText(text: String): Boolean

    suspend fun sendBinary(bytes: ByteArray): Boolean

    suspend fun close(code: Int = DICTATION_WS_NORMAL_CLOSURE, reason: String = "")
}

/** Opens a v2 dictation WebSocket stream. Must throw before 101 upgrade fails. */
fun interface DictationStreamTransport {
    suspend fun open(url: String, headers: Map<String, String>): DictationStreamSocket
}

/** Raw HTTP response from [DictationHttpTransport]. */
data class DictationHttpResponse(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    val bodyText: String? = null,
)

/** HTTP transport for `POST /v1/dictate` whole-utterance fallback and `GET /health` Opus probe. */
interface DictationHttpTransport {
    /** Throws on network/timeout failure before response headers arrive. */
    suspend fun post(
        url: String,
        headers: List<Pair<String, String>>,
        body: ByteArray,
        timeoutMs: Long,
    ): DictationHttpResponse

    /** Plain unauthenticated `GET`, returning `null` on any transport or non-200 failure. */
    suspend fun get(
        url: String,
        timeoutMs: Long,
    ): DictationHttpResponse?
}

/** Outcome of starting microphone PCM16 capture. */
sealed interface DictationAudioStartResult {
    data object Started : DictationAudioStartResult

    data object PermissionDenied : DictationAudioStartResult

    data object DeviceUnavailable : DictationAudioStartResult

    data class Failed(val reason: String? = null) : DictationAudioStartResult
}

/** Platform microphone PCM16 LE mono capture source. */
interface DictationAudioSource {
    val sampleRateHz: Int
        get() = DICTATION_DEFAULT_SAMPLE_RATE_HZ

    fun hasPermission(): Boolean = false

    /**
     * Synchronous, prompt-free microphone permission snapshot for `mic_permission_state` telemetry;
     * `null` when the platform cannot tell. Read just before `connect_mode` is decided.
     */
    fun micPermissionState(): DictationMicPermissionState? = null

    /** Actual capture profile active for the current/last start, or null when not applicable (e.g. desktop). */
    fun activeCaptureProfile(): DictationCaptureProfile? = null

    /**
     * Starts capture. [onChunk] may be invoked on any thread; `pcm16` may be empty when only
     * updating [level] (normalized `0f..1f`), and [level] may be `null` when only delivering PCM.
     */
    suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult

    /**
     * Starts capture using [captureProfile] when supported by the platform recorder, falling back
     * to [start] for implementations that do not differentiate capture profiles.
     */
    suspend fun start(
        captureProfile: DictationCaptureProfile,
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
    ): DictationAudioStartResult = start(onChunk)

    /**
     * Starts capture using [captureProfile] and an optional mid-session platform interruption
     * callback ([onInterrupted]). Platforms that detect OS audio interruptions or unrecoverable
     * audio route changes invoke [onInterrupted] (from any thread) with the closed-set
     * [DictationStopReason] (e.g. [DictationStopReason.Interruption] or
     * [DictationStopReason.RouteChange]) after stopping capture so the engine can perform a
     * graceful stop and preserve transcribed text.
     */
    suspend fun start(
        captureProfile: DictationCaptureProfile,
        onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
        onInterrupted: (DictationStopReason) -> Unit,
    ): DictationAudioStartResult = start(captureProfile, onChunk)

    /** Stops capture (idempotent). */
    suspend fun stop()
}

/** Diagnostic logger receiving ONLY closed-set event names and numeric/boolean/enum fields. */
fun interface DictationLogger {
    fun log(event: String, fields: Map<String, Any?>)

    companion object {
        val NoOp: DictationLogger = DictationLogger { _, _ -> }
    }
}

/** Monotonic / wall clock source; in tests, wire to `TestScope.testScheduler.currentTime`. */
fun interface DictationClock {
    fun nowMs(): Long

    companion object {
        val System: DictationClock = DictationClock { Clock.System.now().toEpochMilliseconds() }
    }
}

// ---- Transcript sink ----

/** Opaque handle identifying one dictation session started on [DictationEngine]. */
data class DictationSessionKey(val id: Long) {
    companion object {
        val None: DictationSessionKey = DictationSessionKey(0L)
    }
}

/** Which transport produced a [DictationTranscript]. */
enum class DictationTranscriptSource {
    Stream,
    HttpFallback,
}

/** Whole-session transcript snapshot delivered synchronously to [DictationTranscriptSink]. */
data class DictationTranscript(
    val key: DictationSessionKey,
    val text: String,
    val stableLen: Int,
    val refined: Boolean,
    val source: DictationTranscriptSource,
    val background: Boolean,
)

/** Result returned synchronously by [DictationTranscriptSink.onTranscript]. */
enum class DictationApplyResult {
    Applied,
    Ignored,
    DiscardedUserEdited,
    BlankRejected,
}

/**
 * Synchronous transcript receiver handed to [DictationEngine.start].
 * [DictationEngine] NEVER holds its internal lock when invoking [onTranscript], so calling
 * [DictationEngine.ignoreFurtherText] (or any other engine method) inside [onTranscript] is safe.
 */
fun interface DictationTranscriptSink {
    fun onTranscript(transcript: DictationTranscript): DictationApplyResult
}

// ---- Engine state, events, request, config & deps ----

/** Foreground lifecycle phase of [DictationEngine]. */
enum class DictationPhase {
    Idle,
    Connecting,
    Listening,
}

/** Pending manual-retry offer after an automatic HTTP fallback upload failed. */
data class DictationFallbackRetryOffer(
    val expiresAtEpochMs: Long,
    val networkFailure: Boolean = false,
)

/** Immutable core state exposed by [DictationEngine.state]. */
data class DictationState(
    val phase: DictationPhase = DictationPhase.Idle,
    val audioLevel: Float = 0f,
    val durationWarning: DictationDurationWarning? = null,
    val hasBackgroundDrain: Boolean = false,
    val awaitingSubmitFlush: Boolean = false,
    val keptRecordings: Int = 0,
    val fallbackUploading: Boolean = false,
    val fallbackRetry: DictationFallbackRetryOffer? = null,
    val reconnecting: Boolean = false,
    val error: DictationError? = null,
) {
    val isActive: Boolean
        get() = phase == DictationPhase.Connecting || phase == DictationPhase.Listening
}

/** Ordered lifecycle events emitted by [DictationEngine] (always delivered outside the engine lock). */
sealed interface DictationEvent {
    val key: DictationSessionKey

    data class Phase(
        override val key: DictationSessionKey,
        val phase: DictationPhase,
    ) : DictationEvent

    data class PermitApplied(
        override val key: DictationSessionKey,
        val permit: DictationPermit,
        val isCurrentDisplaySession: Boolean,
    ) : DictationEvent

    data class Ready(
        override val key: DictationSessionKey,
        val connectedAtMs: Long,
        val sessionId: String? = null,
        val traceId: String? = null,
    ) : DictationEvent

    data class Stopped(
        override val key: DictationSessionKey,
        val kept: Boolean,
        val hasBackgroundDrain: Boolean,
        val forSubmitFlush: Boolean = false,
    ) : DictationEvent

    data class DurationWarning(
        override val key: DictationSessionKey,
        val warning: DictationDurationWarning?,
    ) : DictationEvent

    data class FallbackChanged(
        override val key: DictationSessionKey,
        val uploading: Boolean,
        val retry: DictationFallbackRetryOffer?,
        val clearedError: Boolean = false,
    ) : DictationEvent

    /** Emitted on mid-stream WS disconnect-resume transitions (`#wg-live:#85`). */
    data class ResumeStateChanged(
        override val key: DictationSessionKey,
        val state: DictationResumeState,
        val attempt: Int,
        val gapMs: Long,
        val replayedMs: Long = 0L,
    ) : DictationEvent

    data class Failed(
        override val key: DictationSessionKey,
        val error: DictationError,
        val surface: Boolean,
        val fromBackground: Boolean = false,
        val fromFallback: Boolean = false,
        val hasBackgroundDrain: Boolean = false,
        val usedFallback: Boolean = false,
        val captureProfile: DictationCaptureProfile? = null,
    ) : DictationEvent

    /** Emitted when a session finishes cleanly (e.g. `done`, normal close, drain timeout, or fallback handoff). */
    data class SessionCompleted(
        override val key: DictationSessionKey,
        val wasActive: Boolean,
        val wasBackground: Boolean,
        val usedFallback: Boolean,
        val sessionId: String?,
        val connectedAtMs: Long?,
        val firstPartialAtMs: Long?,
        val handedOffToFallback: Boolean = false,
        val captureProfile: DictationCaptureProfile? = null,
    ) : DictationEvent

    /** Emitted when a session is aborted (cancel, submit, owner change, superseded). */
    data class SessionAborted(
        override val key: DictationSessionKey,
        val closeReason: String,
        val usedFallback: Boolean = false,
        val captureProfile: DictationCaptureProfile? = null,
    ) : DictationEvent

    /** Emitted when a released utterance is registered as a pending HTTP fallback entry. */
    data class FallbackEntryStarted(
        override val key: DictationSessionKey,
    ) : DictationEvent

    /** Emitted when a pending fallback entry finishes (ok, failed, expired, or discarded). */
    data class FallbackEntryResolved(
        override val key: DictationSessionKey,
        val result: DictationFallbackResult,
    ) : DictationEvent

    /** Zero-text session telemetry summary emitted once per ended session (and per manual fallback attempt). */
    data class SessionFinished(
        override val key: DictationSessionKey,
        val scopeKey: String,
        val summary: DictationSessionSummary,
        val timing: DictationSessionTiming = DictationSessionTiming(),
    ) : DictationEvent
}

/** Parameters for [DictationEngine.start]. */
data class DictationStartRequest(
    /** Server/tenant scope key used for permit requests and gate caches. */
    val scopeKey: String,
    /** Conversation key used to preserve/drop pending fallback entries across conversations. */
    val conversationKey: String = scopeKey,
    val language: String? = null,
    val mode: DictationSessionMode = DictationSessionMode.Tap,
    val deferStartMode: Boolean = false,
    /** Opaque host context forwarded untouched on [DictationPermitRequest.sessionTag]. */
    val sessionTag: Any? = null,
    /**
     * Memory-only reusable pool key (`"$serverId:$userId"`) for dictation v3 reusable 1-hour tokens
     * (`#wg-live:#62`); `null` uses single-use permits.
     */
    val reusableScopeKey: String? = null,
    /** Per-utterance composer context forwarded on v3 reusable `{ "deck": "start" }` frames. */
    val startContext: DictationStartContext? = null,
    /** Requested microphone capture profile (`#wg-live:#93`); defaults to [DictationCaptureProfile.Raw]. */
    val captureProfile: DictationCaptureProfile = DictationCaptureProfile.Raw,
)

/** Behavioral knobs and overrides for [DictationEngine]. */
data class DictationConfig(
    val stopDrainTimeoutMs: Long? = null,
    val stopPostRollMs: Long? = null,
    val connectTimeoutMsOverride: Long? = null,
    val fallbackAfterMsOverride: Long? = null,
    val codecProbeWaitMs: Long = DICTATION_CODEC_PROBE_WAIT_MS,
    val codecHealthTimeoutMs: Long = DICTATION_CODEC_HEALTH_TIMEOUT_MS,
    val httpUploadTimeoutMs: Long = DICTATION_HTTP_UPLOAD_TIMEOUT_MS,
    val fallbackRetentionTtlMs: Long = DICTATION_FALLBACK_RETENTION_TTL_MS,
    val deadMicSilenceMs: Long = DICTATION_DEFAULT_DEAD_MIC_SILENCE_MS,
    /** Mid-session zero-PCM-callback stall duration (ms) before graceful `audio_stall` stop (`<= 0` disables; `#wg-live:#95`). */
    val audioStallTimeoutMs: Long = DICTATION_DEFAULT_AUDIO_STALL_MS,
    val minRecordingMs: Long = DICTATION_DEFAULT_MIN_RECORDING_MS,
    val durationWarningThresholdSeconds: Int = DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS,
    /** Hard upper bound (ms) for conditional submit-flush short wait (`#wg-live:#71`). */
    val submitFlushMaxWaitMs: Long = DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS,
    /** Whether whole-utterance HTTP fallback uploads are enabled (requires [DictationDeps.httpTransport]). */
    val enableHttpFallback: Boolean = true,
    /** Whether `GET /health` Opus capability probing is enabled (requires [DictationDeps.httpTransport]). */
    val enableCodecProbe: Boolean = true,
    /** Whether WS mid-stream disconnect-resume is enabled on the client (still strictly gated by server `clientPolicy.streamResume == true`, `#wg-live:#85`). */
    val enableStreamResume: Boolean = true,
    /** Bounded resume audio ring duration in ms (clamped to `[10_000, 180_000]`). */
    val resumeMaxBufferMs: Long = DICTATION_RESUME_DEFAULT_MAX_BUFFER_MS,
    /** Per-drop reconnect time budget in ms (clamped to `[1_000, 60_000]`). */
    val resumeBudgetMs: Long = DICTATION_RESUME_DEFAULT_BUDGET_MS,
    /** Whether `ws://localhost` / `http://localhost` permit URLs are allowed (apps always pass `false`). */
    val allowInsecureLocalhost: Boolean = false,
)

/** Injected runtime dependencies for [DictationEngine]. */
class DictationDeps(
    val permitProvider: DictationPermitProvider,
    val streamTransport: DictationStreamTransport,
    val audioSourceProvider: () -> DictationAudioSource?,
    val httpTransport: DictationHttpTransport? = null,
    val opusEncoderFactoryProvider: () -> DictationOpusEncoderFactory? = { null },
    val opusCapabilityCache: DictationOpusCapabilityCache = DictationOpusCapabilityCache.Process,
    val httpFallbackGateCache: DictationHttpFallbackGateCache = DictationHttpFallbackGateCache.Process,
    /** Optional memory-only dictation v3 reusable 1-hour token & warm WS pool (`#wg-live:#62`). */
    val reusablePool: DictationReusablePool? = null,
    val encoderDispatcher: CoroutineDispatcher? = Dispatchers.Default,
    val logger: DictationLogger = DictationLogger.NoOp,
    val clock: DictationClock = DictationClock.System,
    /** Optional synchronous listener called outside the engine lock alongside [DictationEngine.events]. */
    val onEvent: ((DictationEvent) -> Unit)? = null,
    /** Optional synchronous listener called outside the engine lock when audio level changes. */
    val onAudioLevelChanged: ((Float) -> Unit)? = null,
    /** Optional process-wide 1-based attempt counter for `session_seq` telemetry (defaults to per-engine count). */
    val nextSessionSeq: (() -> Int)? = null,
    /** Reports whether client HTTP/codec prewarm completed before this attempt (`engine_preloaded`). */
    val isEnginePreloaded: () -> Boolean = { false },
    /** Reports whether microphone capture reused a prewarmed pipeline (`mic_warmed`, null if not applicable). */
    val isMicWarmed: () -> Boolean? = { null },
    /** Random unit `[0.0, 1.0)` source for resume backoff ±20% jitter (override in tests for determinism). */
    val resumeRandom: () -> Double = { Random.nextDouble() },
)
