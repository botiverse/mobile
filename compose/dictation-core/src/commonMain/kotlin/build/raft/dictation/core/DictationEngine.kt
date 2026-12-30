package build.raft.dictation.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Host-agnostic voice dictation protocol v2 & weak-network HTTP fallback state machine.
 *
 * Responsibilities:
 * - Zero-wait instant start (`Connecting -> Listening` once mic starts; permit + WS dial concurrently).
 * - Pre-ready PCM buffer (`preReadyBufferMs`), single pre-ready `fallbackUrl` switchover, optional Opus
 *   encoding with `/health` probe + pre-ready `protocol_error` fallback to PCM16.
 * - Non-blocking `stop()` returning foreground to `Idle` while draining post-stop snapshots in background.
 * - Weak-network whole-utterance `POST /v1/dictate` fallback with memory-only retention, automatic
 *   upload, up to [DICTATION_MAX_PENDING_FALLBACKS] pending entries, 3-minute non-extendable TTL,
 *   and manual retry / dismiss.
 * - Capture guards: leading all-zero dead-mic detection, short-tap silent ignore, and duration countdown.
 * - Zero-text numeric/enum-only session metrics and diagnostic logging.
 *
 * Lock discipline: [stateLock] is NEVER held while calling [DictationTranscriptSink.onTranscript],
 * [DictationDeps.onEvent], [DictationDeps.onAudioLevelChanged], [DictationDeps.logger], or any
 * suspending transport/permit/audio port.
 */
class DictationEngine(
    private val deps: DictationDeps,
    private val config: DictationConfig = DictationConfig(),
    private val scope: CoroutineScope,
) {
    private sealed interface DialAttemptOutcome {
        data object Completed : DialAttemptOutcome

        /** The host refused `codec:"opus"` before `ready`: redial the same URL once with PCM16. */
        data object RetryWithPcm : DialAttemptOutcome

        data class TransportFailure(
            val error: DictationError,
            val wsOpened: Boolean = false,
        ) : DialAttemptOutcome

        data class TerminalError(val error: DictationError) : DialAttemptOutcome

        /** Resume start was refused by the server with a final (non-retryable) error. */
        data class ResumeRefusedHard(val error: DictationError) : DialAttemptOutcome

        /** Resume start was refused with a retryable reason (`store`, `prev_busy`, `unavailable`). */
        data class ResumeRefusedRetryable(val error: DictationError) : DialAttemptOutcome
    }

    private sealed interface ResumeLoopResult {
        data object NotEligible : ResumeLoopResult

        data object Completed : ResumeLoopResult

        /** Another owner (e.g. `stop()` while reconnecting or ring overflow) already took over fallback/completion. */
        data object HandedOff : ResumeLoopResult

        data class DroppedAgain(val permit: DictationPermit) : ResumeLoopResult

        data class TerminalError(val error: DictationError) : ResumeLoopResult

        data class GaveUp(
            val error: DictationError,
            val isNetworkFailure: Boolean,
        ) : ResumeLoopResult
    }

    private class AttemptSettledCancellation(val outcome: DialAttemptOutcome) : CancellationException("attempt_settled")

    private class ResumeGiveUpCancellation(val outcome: DictationResumeOutcome) : CancellationException("resume_give_up")

    private class QueuedAudioChunk(
        val bytes: ByteArray,
        val preReady: Boolean,
    )

    private inner class Session(
        val key: DictationSessionKey,
        val scopeKey: String,
        val conversationKey: String,
        val language: String?,
        val sessionTag: Any?,
        val audioSource: DictationAudioSource,
        val startedAtMs: Long,
        val sessionSeq: Int,
        val enginePreloaded: Boolean,
        val micWarmed: Boolean?,
        mode: DictationSessionMode,
        deferStartMode: Boolean,
        val sink: DictationTranscriptSink,
        val reusableScopeKey: String? = null,
        val startContext: DictationStartContext? = null,
        val requestedCaptureProfile: DictationCaptureProfile = DictationCaptureProfile.Raw,
    ) {
        var liveAudioChannel: Channel<QueuedAudioChunk> = Channel(Channel.UNLIMITED)
        var readyReceived: CompletableDeferred<Unit> = CompletableDeferred()
        val recorderReleased: CompletableDeferred<Unit> = CompletableDeferred()
        val startModeDeferred: CompletableDeferred<DictationSessionMode> =
            CompletableDeferred<DictationSessionMode>().apply {
                if (!deferStartMode) {
                    complete(mode)
                }
            }

        // Protected by [stateLock].
        val preReadyQueue: ArrayDeque<ByteArray> = ArrayDeque()
        val metrics: DictationSessionMetrics =
            DictationSessionMetrics(
                mode = mode,
                startedAtMs = startedAtMs,
            )
        var aborted: Boolean = false
        var stopping: Boolean = false
        var ignoredFurtherText: Boolean = false
        var hasNonBlankTranscript: Boolean = false
        var transportReady: Boolean = false
        var wasEverReady: Boolean = false
        var stopDispatchStarted: Boolean = false
        var stopFrameSent: Boolean = false
        var recorderNeedsStop: Boolean = false
        var recorderStopStarted: Boolean = false
        var recorderStopped: Boolean = false
        var micFlushed: Boolean = false
        var sessionId: String? = null
        var traceId: String? = null
        var streamUrlSource: String? = null
        var resolvedPolicy: DictationClientPolicy =
            resolveDictationClientPolicy(input = null, hasFallbackUrl = false)
        var preReadyMaxChunks: Int = DICTATION_MAX_PRE_READY_CHUNKS
        var usedFallback: Boolean = false

        /** The permit's `clientPolicy.audioCodecs` allows Opus. */
        var opusWanted: Boolean = false

        /** Once an attempt fell back to PCM16 after a refusal, later attempts never go back to Opus. */
        var codecLockedPcm: Boolean = false
        var activeAttemptId: Int = 0
        var timedOutAttemptId: Int = 0
        var drainTimeoutRescheduled: Boolean = false
        var connectedAtMs: Long? = null
        var firstPartialAtMs: Long? = null
        var permitStartedAtMs: Long? = null
        var permitFinishedAtMs: Long? = null
        var wsConnectStartedAtMs: Long? = null
        var wsConnectedAtMs: Long? = null
        var micPermissionState: DictationMicPermissionState? = null
        var captureProfile: DictationCaptureProfile? = null
        var parallelPermit: Boolean = false
        var callerContextFallback: Boolean = false
        var reusableActive: Boolean = false
        var firstMetricsSent: Boolean = false
        var finalMetricsSent: Boolean = false
        var closeReason: String = DICTATION_CLOSE_REASON_DONE
        var closeReasonLatched: Boolean = false
        var socket: DictationStreamSocket? = null
        var connectionClosed: Boolean = false
        var runJob: Job? = null
        var senderJob: Job? = null
        var handshakeTimeoutJob: Job? = null
        var stopJob: Job? = null
        var drainTimeoutJob: Job? = null
        var durationWarningJob: Job? = null
        var audioStallWatchdogJob: Job? = null

        // Stream disconnect-resume (`#wg-live:#85`, `@holtjs/live@0.7.1`); protected by [stateLock].
        // `resumeRing` stays `null` whenever `clientPolicy.streamResume` is false (zero overhead).
        var resumeRing: DictationResumeBuffer? = null
        var resumeToken: String? = null
        var resumeTokenWmMs: Long = 0L
        var resumeTokenFinLen: Int = 0
        var leaseId: String? = null
        var handoffLease: String? = null
        var handoffToken: String? = null
        var segText: String = ""
        var keptPrefix: String = ""
        var shownText: String? = null
        var shownStableLen: Int = -1
        var reconnecting: Boolean = false
        var hardErrorAfterReady: Boolean = false
        var dropAtMs: Long = 0L
        var dropAttempt: Int = 0
        var dropFromMs: Long = 0L
        var dropKept: String = ""
        var resumeSentByteOffset: Long = 0L
        var resumeBudgetJob: Job? = null
        var resumeLoopJob: Job? = null
        var stopFallbackPending: Boolean = false

        fun syncResumePeakLocked() {
            val peak = resumeRing?.peakMs ?: return
            if (peak > metrics.resumeBufferPeakMs) {
                metrics.resumeBufferPeakMs = peak
            }
        }

        fun releaseResumeLocked() {
            syncResumePeakLocked()
            resumeRing?.clear(forGood = true)
            resumeRing = null
            resumeToken = null
            handoffToken = null
            reconnecting = false
            resumeBudgetJob?.cancel()
            resumeBudgetJob = null
            resumeLoopJob?.cancel()
            resumeLoopJob = null
        }

        // Capture guards; protected by [stateLock].
        var heardNonZeroAudio: Boolean = false
        var leadingZeroSamples: Long = 0L
        var pcmCallbackSeq: Long = 0L
        var lastPcmCallbackAtMs: Long? = null

        // Conditional submit-flush tracking (#wg-live:#71); protected by [stateLock].
        var lastSpeechActivityAtMs: Long? = null
        var lastEffectiveTranscriptAtMs: Long? = null
        var lastEffectiveTranscriptText: String = ""
        var hasProvisionalText: Boolean = false
        var submitFlush: Boolean = false
        var submitFlushDeferred: CompletableDeferred<Boolean>? = null

        // Weak-network HTTP fallback; protected by [stateLock].
        var retained: DictationRetainedAudio? = null
        var retainedOpusInputPcmBytes: Long = 0L
        var retentionQueue: DictationRetentionPcmQueue? = null
        var retentionEncoderJob: Job? = null
        var httpFallbackGate: Boolean? = null
        var fallbackReason: DictationFallbackReason? = null
        var initialFailureWasNetwork: Boolean = true
        var localRecording: Boolean = false
        var capStopRequested: Boolean = false
        var maxDurationMs: Long? = null
        var fallbackHandedOff: Boolean = false
        var deferTelemetry: Boolean = false
        var deferredTiming: DictationSessionTiming = DictationSessionTiming()
        var emittedSummary: DictationSessionSummary? = null
        val localRecordingEnded: CompletableDeferred<Unit> = CompletableDeferred()

        fun releaseRetentionLocked() {
            retained?.release()
            retained = null
            retentionQueue?.cancel()
            retentionQueue = null
            retentionEncoderJob?.cancel()
            retentionEncoderJob = null
        }

        fun timingSnapshotLocked(): DictationSessionTiming =
            DictationSessionTiming(
                permitMs =
                    permitStartedAtMs?.let { start ->
                        permitFinishedAtMs?.let { finish -> (finish - start).coerceAtLeast(0L) }
                    },
                wsConnectMs =
                    wsConnectStartedAtMs?.let { start ->
                        wsConnectedAtMs?.let { finish -> (finish - start).coerceAtLeast(0L) }
                    },
                readyWaitMs =
                    wsConnectedAtMs?.let { wsConnected ->
                        metrics.connectedAtMs?.let { readyAt -> (readyAt - wsConnected).coerceAtLeast(0L) }
                    },
                parallelPermit = parallelPermit,
                callerContextFallback = callerContextFallback,
                sessionSeq = sessionSeq,
                enginePreloaded = enginePreloaded,
                micWarmed = micWarmed,
                micPermissionState = micPermissionState,
                captureProfile = captureProfile,
            )

        fun markRecorderNeedsStop() {
            synchronized(stateLock) { recorderNeedsStop = true }
        }

        fun recordCloseReasonLocked(reason: String) {
            if (!closeReasonLatched) {
                closeReasonLatched = true
                closeReason = reason
            }
        }

        fun resolvedCloseReason(): String = synchronized(stateLock) { closeReason }

        fun attachSocket(sock: DictationStreamSocket): Boolean =
            synchronized(stateLock) {
                if (aborted || connectionClosed || fallbackReason != null || !isLiveLocked(this)) {
                    false
                } else {
                    socket = sock
                    true
                }
            }

        fun detachSocketLocked(expected: DictationStreamSocket): Boolean {
            if (socket !== expected) return false
            socket = null
            connectionClosed = false
            return true
        }

        suspend fun stopRecorderOnce() {
            val target =
                synchronized(stateLock) {
                    if (recorderNeedsStop && !recorderStopStarted) {
                        recorderStopStarted = true
                        audioSource
                    } else {
                        null
                    }
                }
            if (target != null) {
                withContext(NonCancellable) {
                    try {
                        runCatching { target.stop() }
                    } finally {
                        synchronized(stateLock) {
                            recorderStopped = true
                        }
                        recorderReleased.complete(Unit)
                    }
                }
            } else {
                val shouldComplete = synchronized(stateLock) { !recorderNeedsStop || recorderStopped }
                if (shouldComplete) {
                    recorderReleased.complete(Unit)
                } else {
                    recorderReleased.await()
                }
            }
        }

        suspend fun closeSocketOnce() {
            val (socketToClose, reason) =
                synchronized(stateLock) {
                    if (!connectionClosed && socket != null) {
                        connectionClosed = true
                        socket to closeReason
                    } else {
                        null to closeReason
                    }
                }
            if (socketToClose != null) {
                runCatching {
                    socketToClose.close(
                        code = DICTATION_WS_NORMAL_CLOSURE,
                        reason = reason,
                    )
                }
            }
        }

        suspend fun cleanupResources() {
            val channelToClose =
                synchronized(stateLock) {
                    preReadyQueue.clear()
                    if (aborted || !stopFallbackPending) {
                        releaseResumeLocked()
                    }
                    if (aborted || (fallbackReason == null && !stopFallbackPending)) {
                        releaseRetentionLocked()
                    }
                    liveAudioChannel
                }
            channelToClose.close()
            stopRecorderOnce()
            closeSocketOnce()
        }
    }

    private class FallbackContext(
        val key: DictationSessionKey,
        val scopeKey: String,
        val conversationKey: String,
        val language: String?,
        val sessionTag: Any?,
        val sink: DictationTranscriptSink,
        val retained: DictationRetainedAudio,
        val retentionQueue: DictationRetentionPcmQueue?,
        val retentionEncoderJob: Job?,
        val originalReason: DictationFallbackReason,
        val initialFailureWasNetwork: Boolean,
        val wsSessionId: String?,
        val wsTraceId: String?,
        val releasedAtMs: Long,
        val resumeToken: String? = null,
        val resumeAttempts: Int? = null,
    ) {
        fun release() {
            retained.release()
            retentionQueue?.cancel()
            retentionEncoderJob?.cancel()
        }

        /** Never expose opaque `hrt1.` resume tokens in string representations or diagnostics. */
        override fun toString(): String =
            "FallbackContext(key=$key, scopeKey=$scopeKey, reason=$originalReason, hasResumeToken=${resumeToken != null}, resumeAttempts=$resumeAttempts)"
    }

    private sealed interface FallbackAttemptOutcome {
        val uploadedBytes: Long

        data class Transcript(val transcript: DictationHttpTranscript, override val uploadedBytes: Long) : FallbackAttemptOutcome

        data class Retryable(
            override val uploadedBytes: Long,
            val serverTimeout: Boolean = false,
            val networkFailure: Boolean = false,
        ) : FallbackAttemptOutcome

        data class Final(val error: DictationError?, override val uploadedBytes: Long) : FallbackAttemptOutcome

        data object Expired : FallbackAttemptOutcome {
            override val uploadedBytes: Long = 0L
        }
    }

    private class FallbackEntry(
        val ctx: FallbackContext,
        val baseSummary: DictationSessionSummary?,
        val baseTiming: DictationSessionTiming,
    ) {
        var job: Job? = null
        var expiryJob: Job? = null
        var uploading: Boolean = true
        var retryOffered: Boolean = false
        var serverTimedOut: Boolean = false
        var lastFailureWasNetwork: Boolean = false
        var autoReported: Boolean = false
        var ignoredFurtherText: Boolean = false
        var lastAttempt: DictationFallbackAttempt = DictationFallbackAttempt.Auto
        var lastReason: DictationFallbackReason = ctx.originalReason
    }

    private val stateLock = SynchronizedObject()
    private var nextSessionId: Long = 0L
    private var activeSession: Session? = null
    private var backgroundSession: Session? = null
    private var pendingRecorderCleanupJob: Job? = null
    private val codecProbeJobs: HashMap<String, Job> = HashMap()
    private val fallbackEntries = ArrayList<FallbackEntry>()

    private val stateFlow = MutableStateFlow(DictationState())
    val state: StateFlow<DictationState> = stateFlow.asStateFlow()

    private val eventChannel = Channel<DictationEvent>(Channel.UNLIMITED)
    val events: Flow<DictationEvent> = eventChannel.receiveAsFlow()

    private fun nowMillis(): Long = deps.clock.nowMs()

    private fun httpFallbackTransportOrNull(): DictationHttpTransport? =
        if (config.enableHttpFallback) deps.httpTransport else null

    private fun healthProbeTransportOrNull(): DictationHttpTransport? =
        if (config.enableCodecProbe) deps.httpTransport else null

    private fun emitEvent(event: DictationEvent) {
        eventChannel.trySend(event)
        runCatching { deps.onEvent?.invoke(event) }
    }

    /** Current active foreground session key, or `null`. */
    fun activeSessionKey(): DictationSessionKey? = synchronized(stateLock) { activeSession?.takeIf { !it.aborted }?.key }

    /** Current background-draining session key, or `null`. */
    fun backgroundSessionKey(): DictationSessionKey? = synchronized(stateLock) { backgroundSession?.takeIf { !it.aborted }?.key }

    /** Snapshot of currently live pending HTTP fallback session keys (oldest first). */
    fun pendingFallbackKeys(): List<DictationSessionKey> =
        synchronized(stateLock) { fallbackEntries.map { it.ctx.key } }

    /** Whether session [key] switched from primary stream URL to `fallbackUrl` before `ready`. */
    fun usedFallbackFor(key: DictationSessionKey): Boolean =
        synchronized(stateLock) {
            when {
                activeSession?.key == key -> activeSession?.usedFallback == true
                backgroundSession?.key == key -> backgroundSession?.usedFallback == true
                else -> false
            }
        }

    /** Actual active microphone capture profile recorded for session [key], or `null` when unavailable. */
    fun captureProfileFor(key: DictationSessionKey): DictationCaptureProfile? =
        synchronized(stateLock) {
            when {
                activeSession?.key == key -> activeSession?.captureProfile
                backgroundSession?.key == key -> backgroundSession?.captureProfile
                else -> null
            }
        }

    /** Updates and settles the active foreground session's gesture mode (`Tap` or `Hold`). */
    fun setMode(mode: DictationSessionMode) {
        val deferredToComplete =
            synchronized(stateLock) {
                val active = activeSession?.takeIf { !it.aborted } ?: return
                active.metrics.mode = mode
                active.startModeDeferred
            }
        deferredToComplete.complete(mode)
    }

    /**
     * Marks [key] as ignoring all subsequent transcript deliveries (e.g. after a manual user edit).
     * Safe to call from inside [DictationTranscriptSink.onTranscript].
     */
    fun ignoreFurtherText(key: DictationSessionKey) {
        var cancelPendingSubmitFlush = false
        synchronized(stateLock) {
            if (activeSession?.key == key) activeSession?.ignoredFurtherText = true
            if (backgroundSession?.key == key) {
                backgroundSession?.ignoredFurtherText = true
                if (backgroundSession?.submitFlush == true && backgroundSession?.aborted == false) {
                    cancelPendingSubmitFlush = true
                }
            }
            fallbackEntries.firstOrNull { it.ctx.key == key }?.ignoredFurtherText = true
        }
        if (cancelPendingSubmitFlush) {
            cancelSubmitFlush(stoppedBy = DictationStopReason.Reset)
        }
    }

    /** Drops a pending HTTP fallback entry for [key] as user-edited (cancels upload and releases audio). */
    fun discardFallback(key: DictationSessionKey) {
        val entry = synchronized(stateLock) { fallbackEntries.firstOrNull { it.ctx.key == key } } ?: return
        resolveFallbackEntry(entry, DictationFallbackResult.DiscardedUserEdited, cancelAttempt = true)
    }

    /**
     * Starts a new dictation session. Any previously active or background session is aborted cleanly
     * first; any in-flight fallback upload (or fallback of another conversation) is dropped (#6346),
     * while a failed upload's idle retry offer in the same conversation is kept.
     */
    fun start(
        request: DictationStartRequest,
        sink: DictationTranscriptSink,
    ): DictationSessionKey {
        val cleanScopeKey = request.scopeKey.trim()
        val conversationKey = request.conversationKey

        // #6346: tapping the mic while composing ends any active upload or other-conversation fallback,
        // keeping only a failed upload's idle "Retry transcription" entry in the same conversation.
        clearFallbackEntries(DictationFallbackResult.Failed) { it.uploading || it.ctx.conversationKey != conversationKey }
        val now = nowMillis()
        val previousCleanup =
            abortAllSessionsLocked(
                resetState = false,
                closeReason = DICTATION_CLOSE_REASON_SUPERSEDED,
                activeStopReason = DictationStopReason.Reset,
            )

        if (cleanScopeKey.isEmpty()) {
            val error = DictationError(code = DictationErrorCode.InvalidRequest, isNetworkFailure = false, fromPermit = true)
            synchronized(stateLock) {
                stateFlow.value = DictationState(phase = DictationPhase.Idle, error = error)
            }
            emitEvent(DictationEvent.Failed(key = DictationSessionKey.None, error = error, surface = true))
            return DictationSessionKey.None
        }

        val audioSource = deps.audioSourceProvider()
        if (audioSource == null) {
            val error = DictationError(code = DictationErrorCode.MicNone, isNetworkFailure = false)
            synchronized(stateLock) {
                stateFlow.value = DictationState(phase = DictationPhase.Idle, error = error)
            }
            emitEvent(DictationEvent.Failed(key = DictationSessionKey.None, error = error, surface = true))
            emitImmediateStartFailureTelemetry(
                scopeKey = cleanScopeKey,
                mode = request.mode,
                startedAtMs = now,
                errorCode = DictationSessionErrorCode.MicNone,
            )
            return DictationSessionKey.None
        }

        val sampleRateHz = audioSource.sampleRateHz
        if (sampleRateHz !in DICTATION_MIN_SAMPLE_RATE_HZ..DICTATION_MAX_SAMPLE_RATE_HZ) {
            val error =
                DictationError(
                    code = DictationErrorCode.MicUnsupported,
                    reason = "Unsupported sample rate: $sampleRateHz",
                    isNetworkFailure = false,
                    fromAudioCapture = true,
                )
            synchronized(stateLock) {
                stateFlow.value = DictationState(phase = DictationPhase.Idle, error = error)
            }
            emitEvent(DictationEvent.Failed(key = DictationSessionKey.None, error = error, surface = true))
            emitImmediateStartFailureTelemetry(
                scopeKey = cleanScopeKey,
                mode = request.mode,
                startedAtMs = now,
                errorCode = DictationSessionErrorCode.MicUnsupported,
            )
            return DictationSessionKey.None
        }

        val preloadedBeforeStart = runCatching { deps.isEnginePreloaded() }.getOrDefault(false)
        val micWarmedBeforeStart = runCatching { deps.isMicWarmed() }.getOrNull()
        var fallbackEvent: DictationEvent.FallbackChanged? = null
        val session =
            synchronized(stateLock) {
                nextSessionId += 1L
                val seq =
                    runCatching { deps.nextSessionSeq?.invoke() }
                        .getOrNull()
                        ?.takeIf { it > 0 }
                        ?: nextSessionId.toInt().coerceAtLeast(1)
                val created =
                    Session(
                        key = DictationSessionKey(nextSessionId),
                        scopeKey = cleanScopeKey,
                        conversationKey = conversationKey,
                        language = request.language,
                        sessionTag = request.sessionTag,
                        audioSource = audioSource,
                        startedAtMs = now,
                        sessionSeq = seq,
                        enginePreloaded = preloadedBeforeStart,
                        micWarmed = micWarmedBeforeStart,
                        mode = request.mode,
                        deferStartMode = request.deferStartMode,
                        sink = sink,
                        reusableScopeKey = request.reusableScopeKey?.trim()?.takeIf { it.isNotEmpty() },
                        startContext = request.startContext,
                        requestedCaptureProfile = request.captureProfile,
                    )
                val prev = stateFlow.value
                activeSession = created
                setUpRetentionLocked(created, sampleRateHz)
                stateFlow.value =
                    DictationState(
                        phase = DictationPhase.Connecting,
                        audioLevel = 0f,
                        durationWarning = null,
                        hasBackgroundDrain = false,
                        keptRecordings = prev.keptRecordings,
                        fallbackUploading = false,
                        fallbackRetry = null,
                        error = null,
                    )
                fallbackEvent = publishFallbackUiLocked(created.key)
                created
            }

        emitEvent(DictationEvent.Phase(key = session.key, phase = DictationPhase.Connecting))
        fallbackEvent?.let(::emitEvent)

        val job =
            scope.launch {
                var parallelPermitDeferred: Deferred<DictationPermitResult>? = null
                var takenWarmStream: DictationWarmStream? = null
                try {
                    previousCleanup?.join()
                    if (!isActiveForeground(session)) return@launch

                    val reusablePool = deps.reusablePool
                    val reusableScopeKey = session.reusableScopeKey
                    val useReusable = reusablePool != null && reusableScopeKey != null
                    if (useReusable) {
                        takenWarmStream = reusablePool!!.takeWarmStream(reusableScopeKey!!)
                        if (takenWarmStream != null) {
                            val warmNow = nowMillis()
                            synchronized(stateLock) {
                                session.reusableActive = true
                                session.permitStartedAtMs = warmNow
                                session.permitFinishedAtMs = warmNow
                            }
                        }
                    }

                    val preAuthorized =
                        runCatching { session.audioSource.hasPermission() }.getOrDefault(false)
                    val micPermissionState =
                        runCatching { session.audioSource.micPermissionState() }.getOrNull()
                    synchronized(stateLock) { session.micPermissionState = micPermissionState }
                    if (takenWarmStream == null && preAuthorized) {
                        synchronized(stateLock) {
                            session.parallelPermit = true
                        }
                        parallelPermitDeferred = async { acquireInitialPermitSafely(session) }
                    }

                    val audioStart =
                        try {
                            session.audioSource.start(
                                captureProfile = session.requestedCaptureProfile,
                                onChunk = { pcm16, level ->
                                    handleAudioChunk(session, pcm16, level)
                                },
                                onInterrupted = { stopReason ->
                                    handleAudioInterrupted(session, stopReason)
                                },
                            )
                        } catch (cancellation: CancellationException) {
                            parallelPermitDeferred?.cancel()
                            session.markRecorderNeedsStop()
                            throw cancellation
                        } catch (error: Throwable) {
                            parallelPermitDeferred?.cancel()
                            failSession(
                                session,
                                error =
                                    DictationError(
                                        code = DictationErrorCode.Failed,
                                        reason = error.message,
                                        isNetworkFailure = false,
                                        fromAudioCapture = true,
                                    ),
                            )
                            return@launch
                        }

                    when (audioStart) {
                        DictationAudioStartResult.Started -> {
                            session.markRecorderNeedsStop()
                            val activeCaptureProfile =
                                runCatching { session.audioSource.activeCaptureProfile() }.getOrNull()
                            val micReadyAt = nowMillis()
                            val enteredListening =
                                synchronized(stateLock) {
                                    session.captureProfile = activeCaptureProfile
                                    if (session.aborted || activeSession !== session) {
                                        false
                                    } else {
                                        if (session.metrics.micReadyAtMs == null) {
                                            session.metrics.micReadyAtMs = micReadyAt
                                        }
                                        if (session.lastPcmCallbackAtMs == null) {
                                            session.lastPcmCallbackAtMs = micReadyAt
                                        }
                                        stateFlow.value = stateFlow.value.copy(phase = DictationPhase.Listening)
                                        true
                                    }
                                }
                            if (!enteredListening) {
                                parallelPermitDeferred?.cancel()
                                return@launch
                            }
                            emitEvent(DictationEvent.Phase(key = session.key, phase = DictationPhase.Listening))
                            startAudioStallWatchdog(session)
                        }
                        DictationAudioStartResult.PermissionDenied -> {
                            parallelPermitDeferred?.cancel()
                            failSession(
                                session,
                                error = DictationError(code = DictationErrorCode.MicPermission, isNetworkFailure = false),
                            )
                            return@launch
                        }
                        DictationAudioStartResult.DeviceUnavailable -> {
                            parallelPermitDeferred?.cancel()
                            failSession(
                                session,
                                error = DictationError(code = DictationErrorCode.MicNone, isNetworkFailure = false),
                            )
                            return@launch
                        }
                        is DictationAudioStartResult.Failed -> {
                            parallelPermitDeferred?.cancel()
                            failSession(
                                session,
                                error =
                                    DictationError(
                                        code = DictationErrorCode.Failed,
                                        reason = audioStart.reason,
                                        isNetworkFailure = false,
                                        fromAudioCapture = true,
                                    ),
                            )
                            return@launch
                        }
                    }

                    if (takenWarmStream == null && useReusable) {
                        val warmedDuringMicStart = reusablePool!!.takeWarmStream(reusableScopeKey!!)
                        if (warmedDuringMicStart != null) {
                            takenWarmStream = warmedDuringMicStart
                            parallelPermitDeferred?.cancel()
                            parallelPermitDeferred = null
                            val warmNow = nowMillis()
                            synchronized(stateLock) {
                                session.reusableActive = true
                                if (session.permitStartedAtMs == null) {
                                    session.permitStartedAtMs = warmNow
                                }
                                if (session.permitFinishedAtMs == null) {
                                    session.permitFinishedAtMs = warmNow
                                }
                            }
                        }
                    }

                    val permitResult =
                        takenWarmStream?.let { warm -> DictationPermitResult.Issued(warm.permit) }
                            ?: parallelPermitDeferred?.await()
                            ?: acquireInitialPermitSafely(session)
                    if (!isLive(session)) {
                        takenWarmStream?.socket?.let { warmSocket ->
                            withContext(NonCancellable) {
                                runCatching { warmSocket.close(DICTATION_WS_NORMAL_CLOSURE, DICTATION_CLOSE_REASON_WARM_DISPOSED) }
                            }
                        }
                        return@launch
                    }

                    val permit =
                        when (permitResult) {
                            is DictationPermitResult.Issued -> permitResult.permit
                            is DictationPermitResult.Refused -> {
                                if (enterHttpFallbackAfterPermitFailure(session, permitResult)) return@launch
                                failSession(
                                    session,
                                    error =
                                        permitResult.error.copy(
                                            fromPermit = true,
                                            isNetworkFailure = permitResult.networkFailure,
                                            opaqueCause = permitResult.opaqueRefusal ?: permitResult.error.opaqueCause,
                                        ),
                                )
                                return@launch
                            }
                        }

                    var rescheduleDrainTimeoutMs: Long? = null
                    var oldDrainTimeoutJob: Job? = null
                    var isCurrentDisplaySession = false
                    val updatedPermitState =
                        synchronized(stateLock) {
                            if (session.aborted || !isLiveLocked(session)) {
                                false
                            } else {
                                val policy = permit.policy
                                session.sessionId = permit.sessionId
                                session.traceId = permit.traceId
                                session.streamUrlSource = permit.streamUrlSource
                                session.metrics.streamUrlSource = permit.streamUrlSource
                                session.resolvedPolicy = policy
                                session.opusWanted = policy.opusAllowed
                                session.preReadyMaxChunks = dictationPreReadyMaxChunks(policy.preReadyBufferMs)
                                initStreamResumeLocked(session, policy = policy, sampleRateHz = sampleRateHz)
                                applyHttpFallbackGateLocked(session, permit)
                                if (session.stopping && !session.submitFlush && config.stopDrainTimeoutMs == null) {
                                    val stopAt = session.metrics.stopRequestedAtMs ?: nowMillis()
                                    val elapsed = (nowMillis() - stopAt).coerceAtLeast(0L)
                                    oldDrainTimeoutJob = session.drainTimeoutJob
                                    session.drainTimeoutRescheduled = true
                                    rescheduleDrainTimeoutMs = (policy.stopDrainTimeoutMs - elapsed).coerceAtLeast(0L)
                                }
                                isCurrentDisplaySession =
                                    activeSession === session || (activeSession == null && backgroundSession === session)
                                true
                            }
                        }
                    if (!updatedPermitState) return@launch

                    emitEvent(
                        DictationEvent.PermitApplied(
                            key = session.key,
                            permit = permit,
                            isCurrentDisplaySession = isCurrentDisplaySession,
                        ),
                    )

                    startDurationWarningCountdown(session, permit)

                    rescheduleDrainTimeoutMs?.let { remainingMs ->
                        oldDrainTimeoutJob?.cancel()
                        if (remainingMs <= 0L) {
                            onDrainTimeout(session)
                            return@launch
                        }
                        val updatedTimeoutJob =
                            scope.launch {
                                delay(remainingMs)
                                onDrainTimeout(session)
                            }
                        var staleTimeoutToCancel: Job? = null
                        synchronized(stateLock) {
                            if (session.aborted || backgroundSession !== session) {
                                updatedTimeoutJob.cancel()
                            } else {
                                staleTimeoutToCancel = session.drainTimeoutJob
                                session.drainTimeoutJob = updatedTimeoutJob
                            }
                        }
                        staleTimeoutToCancel?.cancel()
                    }

                    if (
                        permit.policy.opusAllowed &&
                        deps.opusEncoderFactoryProvider() != null &&
                        !deps.opusCapabilityCache.encoderFailed()
                    ) {
                        ensureCodecProbe(permit.url)
                    }

                    val policy = permit.policy
                    val validFallbackUrl =
                        permit.fallbackUrl?.takeIf {
                            isValidDictationStreamUrl(it, allowInsecureLocalhost = config.allowInsecureLocalhost)
                        }
                    val hasFallbackUrl = validFallbackUrl != null
                    val connectTimeoutMs = (config.connectTimeoutMsOverride ?: policy.connectTimeoutMs).coerceAtLeast(1L)
                    val fallbackAfterMs =
                        (config.fallbackAfterMsOverride ?: policy.fallbackAfterMs)
                            .coerceAtMost(connectTimeoutMs)
                            .coerceAtLeast(1L)

                    var currentPermit = permit
                    var pendingWarmSocket: DictationStreamSocket? = takenWarmStream?.socket
                    var attemptUrl = takenWarmStream?.url ?: currentPermit.url
                    var isFallbackAttempt = takenWarmStream?.usedFallbackUrl == true
                    var recoveredReusableInvalidPermit = false
                    while (true) {
                        val attemptId =
                            synchronized(stateLock) {
                                if (session.aborted || !isLiveLocked(session)) {
                                    -1
                                } else {
                                    session.activeAttemptId += 1
                                    session.reusableActive = currentPermit.reusable
                                    if (isFallbackAttempt) {
                                        session.usedFallback = true
                                        session.metrics.usedFallback = true
                                    }
                                    session.activeAttemptId
                                }
                            }
                        if (attemptId < 0) {
                            pendingWarmSocket?.let { warmSocket ->
                                withContext(NonCancellable) {
                                    runCatching { warmSocket.close(DICTATION_WS_NORMAL_CLOSURE, DICTATION_CLOSE_REASON_WARM_DISPOSED) }
                                }
                            }
                            return@launch
                        }

                    val warmSocketForAttempt = pendingWarmSocket
                    pendingWarmSocket = null
                    takenWarmStream = null
                        val dialTimeoutMs =
                            if (!isFallbackAttempt && hasFallbackUrl) {
                                fallbackAfterMs
                            } else {
                                connectTimeoutMs
                            }
                        val outcome =
                            runDialAndCollectAttempt(
                                session = session,
                                attemptId = attemptId,
                                attemptUrl = attemptUrl,
                                permit = currentPermit,
                                sampleRateHz = sampleRateHz,
                                dialTimeoutMs = dialTimeoutMs,
                                canSwitchOnPreReadyFailure = hasFallbackUrl && !isFallbackAttempt,
                                preconnectedWarmSocket = warmSocketForAttempt,
                            )
                        when (outcome) {
                            DialAttemptOutcome.Completed -> return@launch
                            DialAttemptOutcome.RetryWithPcm -> {
                                if (synchronized(stateLock) { session.submitFlush }) {
                                    failSession(
                                        session,
                                        error =
                                            DictationError(
                                                code = DictationErrorCode.ConnectionLost,
                                                reason = "submit_flush_codec_refused",
                                                isNetworkFailure = false,
                                            ),
                                        closeReason = DICTATION_CLOSE_REASON_ERROR,
                                    )
                                    return@launch
                                }
                                if (currentPermit.reusable) {
                                    // Reusable 1-hour token can open another stream in PCM16 with 0 extra permit mints (holt-live#50).
                                    continue
                                }
                                // D2: the previous single-use WS permit was consumed during the 101 upgrade before Opus
                                // was refused; mint a fresh single-use permit before redialing in PCM16.
                                val freshPermit =
                                    mintFreshWsPermitOrTerminate(
                                        session = session,
                                        purpose = DictationPermitPurpose.CodecFallback,
                                    ) ?: return@launch
                                currentPermit = freshPermit
                                attemptUrl =
                                    if (isFallbackAttempt) {
                                        freshPermit.fallbackUrl?.takeIf {
                                            isValidDictationStreamUrl(it, allowInsecureLocalhost = config.allowInsecureLocalhost)
                                        } ?: attemptUrl
                                    } else {
                                        freshPermit.url.takeIf {
                                            isValidDictationStreamUrl(it, allowInsecureLocalhost = config.allowInsecureLocalhost)
                                        } ?: attemptUrl
                                    }
                                continue
                            }
                            is DialAttemptOutcome.TerminalError -> {
                                val (reachedReady, isSubmitFlush) =
                                    synchronized(stateLock) { session.transportReady to session.submitFlush }
                                if (
                                    !isSubmitFlush &&
                                    currentPermit.reusable &&
                                    !reachedReady &&
                                    !recoveredReusableInvalidPermit &&
                                    outcome.error.streamErrorCode == DictationV2ErrorCode.InvalidPermit
                                ) {
                                    recoveredReusableInvalidPermit = true
                                    session.reusableScopeKey?.let { key ->
                                        deps.reusablePool?.invalidateScope(key, DICTATION_CLOSE_REASON_ERROR)
                                    }
                                    val freshPermit =
                                        mintFreshWsPermitOrTerminate(
                                            session = session,
                                            purpose = DictationPermitPurpose.FreshAfterOpen,
                                        ) ?: return@launch
                                    currentPermit = freshPermit
                                    attemptUrl = freshPermit.url
                                    isFallbackAttempt = false
                                    continue
                                }
                                failSession(
                                    session,
                                    error = outcome.error,
                                    closeReason = DICTATION_CLOSE_REASON_ERROR,
                                )
                                return@launch
                            }
                            is DialAttemptOutcome.TransportFailure -> {
                                val (reachedReady, alreadySwitched, isSubmitFlush) =
                                    synchronized(stateLock) {
                                        if (session.aborted || !isLiveLocked(session)) return@launch
                                        Triple(session.transportReady, session.usedFallback, session.submitFlush)
                                    }
                                if (isSubmitFlush) {
                                    failSession(
                                        session,
                                        error = outcome.error,
                                        closeReason = DICTATION_CLOSE_REASON_ERROR,
                                    )
                                    return@launch
                                }
                                // Pre-ready warm socket death (e.g. raced with server 60 s idle timeout): redial
                                // once with the cached reusable 1-hour token before switching to fallbackUrl.
                                if (warmSocketForAttempt != null && !reachedReady && currentPermit.reusable) {
                                    continue
                                }
                                val decision =
                                    decideDictationFallbackSwitch(
                                        hasFallbackUrl = hasFallbackUrl,
                                        reachedReady = reachedReady,
                                        alreadySwitched = alreadySwitched,
                                    )
                                if (
                                    decision.action == DictationFallbackSwitchAction.SwitchToFallback &&
                                    validFallbackUrl != null
                                ) {
                                    if (outcome.wsOpened && !currentPermit.reusable) {
                                        // D1: primary completed HTTP 101 upgrade, consuming the single-use permit;
                                        // mint a fresh v2 permit before dialing fallbackUrl.
                                        val freshPermit =
                                            mintFreshWsPermitOrTerminate(
                                                session = session,
                                                purpose = DictationPermitPurpose.FreshAfterOpen,
                                            ) ?: return@launch
                                        currentPermit = freshPermit
                                        attemptUrl =
                                            freshPermit.fallbackUrl?.takeIf {
                                                isValidDictationStreamUrl(it, allowInsecureLocalhost = config.allowInsecureLocalhost)
                                            } ?: validFallbackUrl
                                    } else {
                                        attemptUrl = validFallbackUrl
                                    }
                                    isFallbackAttempt = true
                                    continue
                                }
                                if (reachedReady) {
                                    var resumePermit = currentPermit
                                    var resumeOutcomeError = outcome.error
                                    var resumeLoopDone = false
                                    while (true) {
                                        when (
                                            val resumeResult =
                                                runStreamResumeLoop(
                                                    session = session,
                                                    initialPermit = resumePermit,
                                                    sampleRateHz = sampleRateHz,
                                                    connectTimeoutMs = connectTimeoutMs,
                                                    fallbackAfterMs = fallbackAfterMs,
                                                )
                                        ) {
                                            ResumeLoopResult.NotEligible -> break
                                            ResumeLoopResult.Completed,
                                            ResumeLoopResult.HandedOff,
                                            -> {
                                                resumeLoopDone = true
                                                break
                                            }
                                            is ResumeLoopResult.DroppedAgain -> {
                                                resumePermit = resumeResult.permit
                                                currentPermit = resumePermit
                                                continue
                                            }
                                            is ResumeLoopResult.TerminalError -> {
                                                failSession(
                                                    session,
                                                    error = resumeResult.error,
                                                    closeReason = DICTATION_CLOSE_REASON_ERROR,
                                                )
                                                resumeLoopDone = true
                                                break
                                            }
                                            is ResumeLoopResult.GaveUp -> {
                                                resumeOutcomeError = resumeResult.error
                                                break
                                            }
                                        }
                                    }
                                    if (resumeLoopDone) return@launch
                                    if (synchronized(stateLock) { session.aborted || !isLiveLocked(session) || session.fallbackReason != null }) {
                                        return@launch
                                    }
                                    val isNetworkFailure =
                                        resumeOutcomeError.code == DictationErrorCode.ConnectionLost &&
                                            resumeOutcomeError.streamErrorCode == null &&
                                            resumeOutcomeError.isNetworkFailure
                                    if (enterHttpFallback(session, DictationFallbackReason.MidStreamDrop, isNetworkFailure = isNetworkFailure)) return@launch
                                    failSession(
                                        session,
                                        error = resumeOutcomeError,
                                        closeReason = DICTATION_CLOSE_REASON_ERROR,
                                    )
                                    return@launch
                                }
                                val fallbackReason =
                                    if (reachedReady || synchronized(stateLock) { session.wasEverReady }) {
                                        DictationFallbackReason.MidStreamDrop
                                    } else {
                                        DictationFallbackReason.ConnectFailed
                                    }
                                val isNetworkFailure =
                                    outcome.error.code == DictationErrorCode.ConnectionLost &&
                                        outcome.error.streamErrorCode == null &&
                                        outcome.error.isNetworkFailure
                                if (enterHttpFallback(session, fallbackReason, isNetworkFailure = isNetworkFailure)) return@launch
                                failSession(
                                    session,
                                    error = outcome.error,
                                    closeReason = DICTATION_CLOSE_REASON_ERROR,
                                )
                                return@launch
                            }
                            is DialAttemptOutcome.ResumeRefusedHard,
                            is DialAttemptOutcome.ResumeRefusedRetryable,
                            -> return@launch
                        }
                    }
                } finally {
                    parallelPermitDeferred?.cancel()
                    takenWarmStream?.socket?.let { unusedWarm ->
                        withContext(NonCancellable) {
                            runCatching { unusedWarm.close(DICTATION_WS_NORMAL_CLOSURE, DICTATION_CLOSE_REASON_WARM_DISPOSED) }
                        }
                    }
                    if (synchronized(stateLock) { session.localRecording }) {
                        runCatching { session.localRecordingEnded.await() }
                    }
                    withContext(NonCancellable) {
                        session.cleanupResources()
                    }
                }
            }

        synchronized(stateLock) {
            if (session.aborted || activeSession !== session) {
                job.cancel()
            } else {
                session.runJob = job
            }
        }
        return session.key
    }

    /**
     * Non-blocking stop: immediately returns foreground to `Idle`, running optional post-roll and
     * background drain up to `stopDrainTimeoutMs`.
     */
    fun stop(reason: DictationStopReason = DictationStopReason.Button) {
        stopInternal(reason = reason, expectedSession = null)
    }

    private fun stopInternal(
        reason: DictationStopReason,
        expectedSession: Session?,
    ) {
        var sessionToDrain: Session? = null
        var abortedPreStart: Session? = null
        var abortedPreStartSummary: DictationSessionSummary? = null
        var abortedPreStartTiming = DictationSessionTiming()
        var abortedPreStartUsedFallback = false
        var abortedPreStartCaptureProfile: DictationCaptureProfile? = null
        var abortedPreStartHelperJobs: List<Job> = emptyList()
        var abortedPreStartRunJob: Job? = null
        var abortedPreStartHasSocket = false
        var ignoredShortTap: Session? = null
        var ignoredShortTapSummary: DictationSessionSummary? = null
        var ignoredShortTapTiming = DictationSessionTiming()
        var ignoredShortTapHelperJobs: List<Job> = emptyList()
        var ignoredShortTapRunJob: Job? = null
        var ignoredShortTapHasSocket = false
        var durationWarningJobToCancel: Job? = null
        var audioStallWatchdogJobToCancel: Job? = null
        var effectivePostRollMs = 0L
        var effectiveDrainTimeoutMs = DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS
        var modeToSettle: Pair<CompletableDeferred<DictationSessionMode>, DictationSessionMode>? = null
        var previousBg: Session? = null
        var previousBgSummary: DictationSessionSummary? = null
        var previousBgTiming = DictationSessionTiming()
        var previousBgUsedFallback = false
        var previousBgCaptureProfile: DictationCaptureProfile? = null
        var previousBgHelperJobs: List<Job> = emptyList()
        var previousBgRunJob: Job? = null
        var previousBgHasSocket = false
        var previousBgSubmitFlush: CompletableDeferred<Boolean>? = null
        var stoppedWhileReconnecting = false
        var resumeStoppedAttempt = 1
        var resumeStoppedGapMs = 0L
        var resumeJobsToCancel: List<Job> = emptyList()
        var resumeSocketToClose: DictationStreamSocket? = null

        // A released utterance in its post-roll gets its own upload instead of being superseded below.
        handOffReleasedFallbackSession()
        val stopAt = nowMillis()

        synchronized(stateLock) {
            val session = activeSession ?: return
            if (expectedSession != null && session !== expectedSession) return
            if (session.aborted || session.stopping) return
            val recordingAnchorMs = session.metrics.micReadyAtMs ?: session.startedAtMs
            val elapsedRecordingMs = (stopAt - recordingAnchorMs).coerceAtLeast(0L)
            val isIgnoredShortTap =
                reason == DictationStopReason.Button &&
                    config.minRecordingMs > 0L &&
                    !session.hasNonBlankTranscript &&
                    !session.reconnecting &&
                    elapsedRecordingMs < config.minRecordingMs
            if (!session.recorderNeedsStop) {
                session.recordCloseReasonLocked(DICTATION_CLOSE_REASON_USER_CANCEL)
                session.aborted = true
                session.stopFallbackPending = false
                session.syncResumePeakLocked()
                session.releaseRetentionLocked()
                session.metrics.freezeStop(stoppedBy = reason, stopAtMs = stopAt)
                abortedPreStartSummary =
                    session.metrics.buildSummary(
                        stoppedBy = reason,
                        finishingMs = null,
                        errorCode = null,
                        nowMs = stopAt,
                    )
                abortedPreStartTiming = session.timingSnapshotLocked()
                abortedPreStartUsedFallback = session.usedFallback
                abortedPreStartCaptureProfile = session.captureProfile
                modeToSettle = session.startModeDeferred to session.metrics.mode
                activeSession = null
                abortedPreStart = session
                abortedPreStartHelperJobs = collectHelperJobsLocked(session)
                session.releaseResumeLocked()
                abortedPreStartRunJob = session.runJob
                abortedPreStartHasSocket = session.socket != null
                stateFlow.value =
                    stateFlow.value.copy(
                        phase = DictationPhase.Idle,
                        audioLevel = 0f,
                        error = null,
                        durationWarning = null,
                        reconnecting = false,
                    )
            } else if (isIgnoredShortTap) {
                session.recordCloseReasonLocked(DICTATION_CLOSE_REASON_USER_CANCEL)
                session.aborted = true
                session.syncResumePeakLocked()
                session.releaseRetentionLocked()
                session.metrics.freezeStop(stoppedBy = reason, stopAtMs = stopAt)
                ignoredShortTapSummary =
                    session.metrics.buildSummary(
                        stoppedBy = reason,
                        finishingMs = 0L,
                        errorCode = null,
                        nowMs = stopAt,
                    )
                ignoredShortTapTiming = session.timingSnapshotLocked()
                modeToSettle = session.startModeDeferred to session.metrics.mode
                activeSession = null
                ignoredShortTap = session
                ignoredShortTapHelperJobs = collectHelperJobsLocked(session)
                ignoredShortTapRunJob = session.runJob
                ignoredShortTapHasSocket = session.socket != null
                stateFlow.value =
                    stateFlow.value.copy(
                        phase = DictationPhase.Idle,
                        audioLevel = 0f,
                        error = null,
                        durationWarning = null,
                        reconnecting = false,
                    )
            } else {
                val existingBg = backgroundSession
                if (existingBg != null && existingBg !== session) {
                    markFallbackAbortedLocked(existingBg, DICTATION_CLOSE_REASON_SUPERSEDED)
                    existingBg.recordCloseReasonLocked(DICTATION_CLOSE_REASON_SUPERSEDED)
                    existingBg.aborted = true
                    existingBg.syncResumePeakLocked()
                    existingBg.releaseRetentionLocked()
                    previousBgSubmitFlush = existingBg.submitFlushDeferred
                    existingBg.submitFlushDeferred = null
                    val bgReason = existingBg.metrics.stoppedBy ?: DictationStopReason.Button
                    val bgFinishingMs = existingBg.metrics.stopRequestedAtMs?.let { (stopAt - it).coerceAtLeast(0L) }
                    previousBgSummary =
                        existingBg.metrics.buildSummary(
                            stoppedBy = bgReason,
                            finishingMs = bgFinishingMs,
                            errorCode = null,
                            nowMs = stopAt,
                        )
                    previousBgTiming = existingBg.timingSnapshotLocked()
                    previousBgUsedFallback = existingBg.usedFallback
                    previousBgCaptureProfile = existingBg.captureProfile
                    previousBg = existingBg
                    previousBgRunJob = existingBg.runJob
                    previousBgHasSocket = existingBg.socket != null
                    previousBgHelperJobs = collectHelperJobsLocked(existingBg)
                }

                if (session.reconnecting) {
                    stoppedWhileReconnecting = true
                    session.stopFallbackPending = true
                    session.reconnecting = false
                    session.metrics.resumeOutcome = DictationResumeOutcome.UserStopped
                    session.syncResumePeakLocked()
                    resumeStoppedAttempt = session.dropAttempt.coerceAtLeast(1)
                    resumeStoppedGapMs = (stopAt - session.dropAtMs).coerceAtLeast(0L)
                    session.activeAttemptId += 1
                    resumeJobsToCancel =
                        listOfNotNull(
                            session.resumeBudgetJob,
                            session.resumeLoopJob,
                            session.handshakeTimeoutJob,
                            session.senderJob,
                        )
                    session.resumeBudgetJob = null
                    session.resumeLoopJob = null
                    session.handshakeTimeoutJob = null
                    session.senderJob = null
                    val sock = session.socket
                    if (sock != null && !session.connectionClosed) {
                        session.connectionClosed = true
                        resumeSocketToClose = sock
                    }
                }

                effectivePostRollMs =
                    if (reason == DictationStopReason.Button && !stoppedWhileReconnecting) {
                        (config.stopPostRollMs ?: session.resolvedPolicy.stopPostRollMs).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                effectiveDrainTimeoutMs =
                    (config.stopDrainTimeoutMs ?: session.resolvedPolicy.stopDrainTimeoutMs).coerceAtLeast(0L)

                session.stopping = true
                durationWarningJobToCancel = session.durationWarningJob
                session.durationWarningJob = null
                audioStallWatchdogJobToCancel = session.audioStallWatchdogJob
                session.audioStallWatchdogJob = null
                session.metrics.freezeStop(stoppedBy = reason, stopAtMs = stopAt)
                modeToSettle = session.startModeDeferred to session.metrics.mode
                activeSession = null
                backgroundSession = session
                sessionToDrain = session
                stateFlow.value =
                    stateFlow.value.copy(
                        phase = DictationPhase.Idle,
                        audioLevel = 0f,
                        error = null,
                        durationWarning = null,
                        reconnecting = false,
                        hasBackgroundDrain = true,
                        awaitingSubmitFlush = false,
                        keptRecordings = stateFlow.value.keptRecordings + 1,
                    )
            }
        }

        durationWarningJobToCancel?.cancel()
        audioStallWatchdogJobToCancel?.cancel()
        resumeJobsToCancel.forEach { it.cancel() }
        resumeSocketToClose?.let { sock ->
            scope.launch {
                runCatching { sock.close(code = DICTATION_WS_NORMAL_CLOSURE, reason = DICTATION_CLOSE_REASON_USER_CANCEL) }
            }
        }
        modeToSettle?.let { (deferred, mode) -> deferred.complete(mode) }

        ignoredShortTap?.let { discarded ->
            emitEvent(DictationEvent.Stopped(key = discarded.key, kept = false, hasBackgroundDrain = false))
            emitSessionTelemetrySafely(discarded.key, discarded.scopeKey, ignoredShortTapSummary, ignoredShortTapTiming)
            discarded.liveAudioChannel.close()
            ignoredShortTapHelperJobs.forEach { it.cancel() }
            if (!ignoredShortTapHasSocket) {
                ignoredShortTapRunJob?.cancel()
            }
            scheduleCleanup(
                session = discarded,
                runJob = ignoredShortTapRunJob,
                cancelRunJobAfterClose = ignoredShortTapHasSocket,
                trackRecorderCleanup = !discarded.recorderReleased.isCompleted,
            )
            return
        }

        previousBg?.let { stale ->
            emitEvent(
                DictationEvent.SessionAborted(
                    key = stale.key,
                    closeReason = DICTATION_CLOSE_REASON_SUPERSEDED,
                    usedFallback = previousBgUsedFallback,
                    captureProfile = previousBgCaptureProfile,
                ),
            )
            emitSessionTelemetrySafely(stale.key, stale.scopeKey, previousBgSummary, previousBgTiming)
            previousBgSubmitFlush?.complete(false)
            stale.liveAudioChannel.close()
            previousBgHelperJobs.forEach { it.cancel() }
            if (!previousBgHasSocket) {
                previousBgRunJob?.cancel()
            }
            scheduleCleanup(
                session = stale,
                runJob = previousBgRunJob,
                cancelRunJobAfterClose = previousBgHasSocket,
                trackRecorderCleanup = false,
            )
        }

        abortedPreStart?.let { aborted ->
            emitEvent(
                DictationEvent.SessionAborted(
                    key = aborted.key,
                    closeReason = DICTATION_CLOSE_REASON_USER_CANCEL,
                    usedFallback = abortedPreStartUsedFallback,
                    captureProfile = abortedPreStartCaptureProfile,
                ),
            )
            emitSessionTelemetrySafely(aborted.key, aborted.scopeKey, abortedPreStartSummary, abortedPreStartTiming)
            aborted.liveAudioChannel.close()
            abortedPreStartHelperJobs.forEach { it.cancel() }
            if (!abortedPreStartHasSocket) {
                abortedPreStartRunJob?.cancel()
            }
            scheduleCleanup(
                session = aborted,
                runJob = abortedPreStartRunJob,
                cancelRunJobAfterClose = abortedPreStartHasSocket,
                trackRecorderCleanup = !aborted.recorderReleased.isCompleted,
            )
            return
        }

        val session = sessionToDrain ?: return
        if (stoppedWhileReconnecting) {
            emitEvent(
                DictationEvent.ResumeStateChanged(
                    key = session.key,
                    state = DictationResumeState.GaveUp,
                    attempt = resumeStoppedAttempt,
                    gapMs = resumeStoppedGapMs,
                ),
            )
        }
        emitEvent(DictationEvent.Stopped(key = session.key, kept = true, hasBackgroundDrain = true))

        val timeoutJob =
            scope.launch {
                delay(effectiveDrainTimeoutMs)
                onDrainTimeout(session)
            }
        val stopJob =
            scope.launch {
                val postRoll = effectivePostRollMs
                if (postRoll > 0L) {
                    delay(postRoll)
                }
                if (!isLive(session)) return@launch
                session.stopRecorderOnce()
                if (stoppedWhileReconnecting) {
                    if (!isLive(session)) return@launch
                    if (!enterHttpFallback(session, DictationFallbackReason.MidStreamDrop)) {
                        val fallbackAlreadyInFlight =
                            synchronized(stateLock) { session.fallbackReason != null || session.fallbackHandedOff }
                        if (!fallbackAlreadyInFlight) {
                            completeSession(session, closeReason = DICTATION_CLOSE_REASON_USER_CANCEL)
                        }
                    }
                    return@launch
                }
                if (synchronized(stateLock) { session.fallbackReason != null }) {
                    handOffSessionToFallback(session)
                    return@launch
                }
                val shouldSendStopNow =
                    synchronized(stateLock) {
                        if (session.aborted || backgroundSession !== session) {
                            false
                        } else {
                            session.micFlushed = true
                            if (session.transportReady) {
                                session.liveAudioChannel.close()
                                if (!session.stopDispatchStarted) {
                                    session.stopDispatchStarted = true
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        }
                    }
                if (shouldSendStopNow) {
                    sendStopAfterSenderDrains(session)
                }
            }

        synchronized(stateLock) {
            if (session.aborted || backgroundSession !== session) {
                timeoutJob.cancel()
                stopJob.cancel()
            } else {
                if (stoppedWhileReconnecting || session.drainTimeoutRescheduled || session.fallbackReason != null) {
                    timeoutJob.cancel()
                } else {
                    session.drainTimeoutJob = timeoutJob
                }
                session.stopJob = stopJob
            }
        }
    }

    /**
     * Returns `true` when composer Send should enter a bounded short-wait submit flush (`<= 700 ms`)
     * instead of 0 ms WYSIWYG immediate submit (`#wg-live:#71`):
     * - Strictly requires `phase == Listening` with a confirmed-live microphone (`micReady`),
     *   not ignored/detached, and not already in HTTP fallback mode;
     * - AND at least one in-flight signal:
     *   1. Uncommitted provisional text (`hasProvisionalRange` when supplied, else engine's `hasProvisionalText`);
     *   2. Normalized raw PCM16 RMS `>= 0.022` within the last `800 ms`;
     *   3. An effective transcript update that actually changed text within the last `600 ms`.
     */
    fun shouldWaitForSubmitFlush(hasProvisionalRange: Boolean? = null): Boolean =
        synchronized(stateLock) {
            val session = activeSession ?: return@synchronized false
            if (
                session.aborted ||
                session.stopping ||
                session.reconnecting ||
                session.ignoredFurtherText ||
                session.fallbackReason != null
            ) {
                return@synchronized false
            }
            if (stateFlow.value.phase != DictationPhase.Listening) return@synchronized false
            if (session.metrics.micReadyAtMs == null || !session.recorderNeedsStop) return@synchronized false
            val provisional = hasProvisionalRange ?: session.hasProvisionalText
            if (provisional) return@synchronized true
            val now = nowMillis()
            val lastSpeech = session.lastSpeechActivityAtMs
            if (lastSpeech != null && (now - lastSpeech).coerceAtLeast(0L) <= DICTATION_SUBMIT_FLUSH_SPEECH_WINDOW_MS) {
                return@synchronized true
            }
            val lastText = session.lastEffectiveTranscriptAtMs
            if (lastText != null && (now - lastText).coerceAtLeast(0L) <= DICTATION_SUBMIT_FLUSH_TRANSCRIPT_WINDOW_MS) {
                return@synchronized true
            }
            false
        }

    /** Returns `true` while a short-wait submit flush is currently pending. */
    fun isAwaitingSubmitFlush(): Boolean =
        synchronized(stateLock) {
            backgroundSession?.let { !it.aborted && it.submitFlush } == true
        }

    /**
     * Starts a bounded short-wait submit flush synchronously on the currently active live-mic
     * session (`stopReason = Submit`, `skipPostRoll = true`, hard ceiling [maxWaitMs]):
     * - Immediately exits `Listening` (`phase = Idle`, `awaitingSubmitFlush = true`) and stops
     *   capture with 0 ms post-roll so the `<100 ms` trailing packet flushes and `stop` is sent.
     * - Resolves the returned [Deferred] with `true` (`shouldSend`) when the server finishes
     *   (`done`), when [maxWaitMs] elapses, or when a WS error occurs (suppressing error/fallback UI).
     * - Resolves with `false` (keep text in composer, do not send) if cancelled via Esc, a new
     *   mic start, `ignoreFurtherText`, conversation change, or `cancelSubmitFlush`.
     * - Returns `null` if no eligible live-mic session is active or a submit flush is already pending.
     */
    fun beginSubmitFlush(maxWaitMs: Long = config.submitFlushMaxWaitMs): Deferred<Boolean>? {
        val effectiveMaxWaitMs = maxWaitMs.coerceAtLeast(0L)
        var sessionToFlush: Session? = null
        var durationWarningJobToCancel: Job? = null
        var audioStallWatchdogJobToCancel: Job? = null
        var modeToSettle: Pair<CompletableDeferred<DictationSessionMode>, DictationSessionMode>? = null
        var previousBg: Session? = null
        var previousBgSummary: DictationSessionSummary? = null
        var previousBgTiming = DictationSessionTiming()
        var previousBgUsedFallback = false
        var previousBgCaptureProfile: DictationCaptureProfile? = null
        var previousBgHelperJobs: List<Job> = emptyList()
        var previousBgRunJob: Job? = null
        var previousBgHasSocket = false
        var previousBgSubmitFlush: CompletableDeferred<Boolean>? = null

        val stopAt = nowMillis()
        val deferred = CompletableDeferred<Boolean>()

        synchronized(stateLock) {
            if (backgroundSession?.let { !it.aborted && it.submitFlush } == true) return null
            val session = activeSession ?: return null
            if (
                session.aborted ||
                session.stopping ||
                session.ignoredFurtherText ||
                session.fallbackReason != null ||
                stateFlow.value.phase != DictationPhase.Listening ||
                session.metrics.micReadyAtMs == null ||
                !session.recorderNeedsStop
            ) {
                return null
            }

            val existingBg = backgroundSession
            if (existingBg != null && existingBg !== session) {
                markFallbackAbortedLocked(existingBg, DICTATION_CLOSE_REASON_SUPERSEDED)
                existingBg.recordCloseReasonLocked(DICTATION_CLOSE_REASON_SUPERSEDED)
                existingBg.aborted = true
                existingBg.releaseRetentionLocked()
                previousBgSubmitFlush = existingBg.submitFlushDeferred
                existingBg.submitFlushDeferred = null
                val bgReason = existingBg.metrics.stoppedBy ?: DictationStopReason.Button
                val bgFinishingMs = existingBg.metrics.stopRequestedAtMs?.let { (stopAt - it).coerceAtLeast(0L) }
                previousBgSummary =
                    existingBg.metrics.buildSummary(
                        stoppedBy = bgReason,
                        finishingMs = bgFinishingMs,
                        errorCode = null,
                        nowMs = stopAt,
                    )
                previousBgTiming = existingBg.timingSnapshotLocked()
                previousBgUsedFallback = existingBg.usedFallback
                previousBgCaptureProfile = existingBg.captureProfile
                previousBg = existingBg
                previousBgRunJob = existingBg.runJob
                previousBgHasSocket = existingBg.socket != null
                previousBgHelperJobs = collectHelperJobsLocked(existingBg)
            }

            // Submit flush never enters weak-network HTTP fallback.
            session.releaseRetentionLocked()
            session.stopping = true
            session.submitFlush = true
            session.submitFlushDeferred = deferred
            durationWarningJobToCancel = session.durationWarningJob
            session.durationWarningJob = null
            audioStallWatchdogJobToCancel = session.audioStallWatchdogJob
            session.audioStallWatchdogJob = null
            session.metrics.freezeStop(stoppedBy = DictationStopReason.Submit, stopAtMs = stopAt)
            modeToSettle = session.startModeDeferred to session.metrics.mode
            activeSession = null
            backgroundSession = session
            sessionToFlush = session
            stateFlow.value =
                stateFlow.value.copy(
                    phase = DictationPhase.Idle,
                    audioLevel = 0f,
                    error = null,
                    durationWarning = null,
                    hasBackgroundDrain = true,
                    awaitingSubmitFlush = true,
                )
        }

        durationWarningJobToCancel?.cancel()
        audioStallWatchdogJobToCancel?.cancel()
        modeToSettle?.let { (modeDeferred, mode) -> modeDeferred.complete(mode) }

        previousBg?.let { stale ->
            emitEvent(
                DictationEvent.SessionAborted(
                    key = stale.key,
                    closeReason = DICTATION_CLOSE_REASON_SUPERSEDED,
                    usedFallback = previousBgUsedFallback,
                    captureProfile = previousBgCaptureProfile,
                ),
            )
            emitSessionTelemetrySafely(stale.key, stale.scopeKey, previousBgSummary, previousBgTiming)
            previousBgSubmitFlush?.complete(false)
            stale.liveAudioChannel.close()
            previousBgHelperJobs.forEach { it.cancel() }
            if (!previousBgHasSocket) {
                previousBgRunJob?.cancel()
            }
            scheduleCleanup(
                session = stale,
                runJob = previousBgRunJob,
                cancelRunJobAfterClose = previousBgHasSocket,
                trackRecorderCleanup = false,
            )
        }

        val session = sessionToFlush ?: return null
        emitEvent(
            DictationEvent.Stopped(
                key = session.key,
                kept = true,
                hasBackgroundDrain = true,
                forSubmitFlush = true,
            ),
        )

        if (effectiveMaxWaitMs == 0L) {
            onSubmitFlushTimeout(session)
            return deferred
        }

        val timeoutJob =
            scope.launch {
                delay(effectiveMaxWaitMs)
                onSubmitFlushTimeout(session)
            }
        val stopJob =
            scope.launch {
                // 0 ms post-roll (skipPostRoll = true): stop capture immediately to flush trailing
                // <100 ms packet and send {"deck":"stop"} as soon as transport is ready.
                if (!isLive(session)) return@launch
                session.stopRecorderOnce()
                val shouldSendStopNow =
                    synchronized(stateLock) {
                        if (session.aborted || backgroundSession !== session) {
                            false
                        } else {
                            session.micFlushed = true
                            if (session.transportReady) {
                                session.liveAudioChannel.close()
                                if (!session.stopDispatchStarted) {
                                    session.stopDispatchStarted = true
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        }
                    }
                if (shouldSendStopNow) {
                    sendStopAfterSenderDrains(session)
                }
            }

        synchronized(stateLock) {
            if (session.aborted || backgroundSession !== session) {
                timeoutJob.cancel()
                stopJob.cancel()
            } else {
                session.drainTimeoutJob = timeoutJob
                session.stopJob = stopJob
            }
        }
        return deferred
    }

    /**
     * Convenience suspending submit-flush gate:
     * - Returns `false` if a submit flush is already pending (re-entrancy guard).
     * - Executes 0 ms WYSIWYG [finishForSubmit] and returns `true` when [shouldWaitForSubmitFlush] is `false`.
     * - Otherwise starts [beginSubmitFlush], awaits its result (`shouldSend`), and cancels the
     *   submit flush cleanly if the caller's coroutine is cancelled.
     */
    suspend fun awaitSubmitFlush(
        maxWaitMs: Long = config.submitFlushMaxWaitMs,
        hasProvisionalRange: Boolean? = null,
    ): Boolean {
        if (isAwaitingSubmitFlush()) return false
        if (!shouldWaitForSubmitFlush(hasProvisionalRange = hasProvisionalRange)) {
            finishForSubmit()
            return true
        }
        val deferred = beginSubmitFlush(maxWaitMs = maxWaitMs)
        if (deferred == null) {
            finishForSubmit()
            return true
        }
        return try {
            deferred.await()
        } catch (cancellation: CancellationException) {
            cancelSubmitFlush(stoppedBy = DictationStopReason.Reset)
            throw cancellation
        }
    }

    /**
     * Cancels a pending short-wait submit flush without sending (`shouldSend = false`), preserving
     * already-visible composer text and any unrelated earlier fallback entries.
     */
    fun cancelSubmitFlush(stoppedBy: DictationStopReason = DictationStopReason.Esc): Boolean {
        var target: Session? = null
        var summary: DictationSessionSummary? = null
        var timing = DictationSessionTiming()
        var usedFallback = false
        var captureProfile: DictationCaptureProfile? = null
        var submitFlushDeferred: CompletableDeferred<Boolean>? = null
        var helperJobs: List<Job> = emptyList()
        var runJob: Job? = null
        var hasSocket = false
        val cancelledAt = nowMillis()
        synchronized(stateLock) {
            val bg = backgroundSession ?: return false
            if (bg.aborted || !bg.submitFlush) return false
            usedFallback = bg.usedFallback
            captureProfile = bg.captureProfile
            bg.recordCloseReasonLocked(DICTATION_CLOSE_REASON_USER_CANCEL)
            bg.aborted = true
            backgroundSession = null
            submitFlushDeferred = bg.submitFlushDeferred
            bg.submitFlushDeferred = null
            val finishingMs = bg.metrics.stopRequestedAtMs?.let { (cancelledAt - it).coerceAtLeast(0L) }
            summary =
                bg.metrics.buildSummary(
                    stoppedBy = stoppedBy,
                    finishingMs = finishingMs,
                    errorCode = null,
                    nowMs = cancelledAt,
                )
            timing = bg.timingSnapshotLocked()
            bg.releaseRetentionLocked()
            helperJobs = collectHelperJobsLocked(bg)
            runJob = bg.runJob
            hasSocket = bg.socket != null
            target = bg
            stateFlow.value =
                stateFlow.value.copy(
                    hasBackgroundDrain = false,
                    awaitingSubmitFlush = false,
                )
        }
        val session = target ?: return false
        emitEvent(
            DictationEvent.SessionAborted(
                key = session.key,
                closeReason = DICTATION_CLOSE_REASON_USER_CANCEL,
                usedFallback = usedFallback,
                captureProfile = captureProfile,
            ),
        )
        emitSessionTelemetrySafely(session.key, session.scopeKey, summary, timing)
        submitFlushDeferred?.complete(false)
        session.liveAudioChannel.close()
        helperJobs.forEach { it.cancel() }
        if (!hasSocket) {
            runJob?.cancel()
        }
        scheduleCleanup(
            session = session,
            runJob = runJob,
            cancelRunJobAfterClose = hasSocket,
            trackRecorderCleanup = !session.recorderReleased.isCompleted,
        )
        return true
    }

    private fun onSubmitFlushTimeout(session: Session) {
        var summary: DictationSessionSummary? = null
        var timing = DictationSessionTiming()
        var usedFallback = false
        var captureProfile: DictationCaptureProfile? = null
        var submitFlushDeferred: CompletableDeferred<Boolean>? = null
        val timedOutAt = nowMillis()
        val termination =
            synchronized(stateLock) {
                if (session.aborted || backgroundSession !== session || !session.submitFlush) return
                usedFallback = session.usedFallback
                captureProfile = session.captureProfile
                session.recordCloseReasonLocked(DICTATION_CLOSE_REASON_SUBMIT)
                session.aborted = true
                backgroundSession = null
                submitFlushDeferred = session.submitFlushDeferred
                session.submitFlushDeferred = null
                val reason = session.metrics.stoppedBy ?: DictationStopReason.Submit
                val finishingMs = session.metrics.stopRequestedAtMs?.let { (timedOutAt - it).coerceAtLeast(0L) }
                summary =
                    session.metrics.buildSummary(
                        stoppedBy = reason,
                        finishingMs = finishingMs,
                        errorCode = null,
                        nowMs = timedOutAt,
                    )
                timing = session.timingSnapshotLocked()
                stateFlow.value =
                    stateFlow.value.copy(
                        hasBackgroundDrain = false,
                        awaitingSubmitFlush = false,
                        error = null,
                    )
                session.releaseRetentionLocked()
                Triple(collectHelperJobsLocked(session), session.runJob, session.socket != null)
            }
        clearFallbackEntries(DictationFallbackResult.DiscardedUserEdited)
        emitEvent(
            DictationEvent.SessionAborted(
                key = session.key,
                closeReason = DICTATION_CLOSE_REASON_SUBMIT,
                usedFallback = usedFallback,
                captureProfile = captureProfile,
            ),
        )
        emitSessionTelemetrySafely(session.key, session.scopeKey, summary, timing)
        submitFlushDeferred?.complete(true)
        val (helperJobs, runJob, hasSocket) = termination
        session.liveAudioChannel.close()
        helperJobs.forEach { it.cancel() }
        if (!hasSocket) {
            runJob?.cancel()
        }
        scheduleCleanup(
            session = session,
            runJob = runJob,
            cancelRunJobAfterClose = hasSocket,
            trackRecorderCleanup = !session.recorderReleased.isCompleted,
        )
    }

    /** Ends any active, background, and pending fallback sessions for instant composer submit. */
    fun finishForSubmit() {
        clearFallbackEntries(DictationFallbackResult.DiscardedUserEdited)
        abortAllSessionsLocked(
            resetState = true,
            closeReason = DICTATION_CLOSE_REASON_SUBMIT,
            activeStopReason = DictationStopReason.Submit,
            submitFlushResult = true,
        )
    }

    /** Aborts active and background sessions, optionally clearing pending fallback entries. */
    fun cancel(
        stoppedBy: DictationStopReason = DictationStopReason.Reset,
        clearFallbacks: Boolean = true,
    ) {
        if (clearFallbacks) clearFallbackEntries(DictationFallbackResult.Failed)
        abortAllSessionsLocked(
            resetState = true,
            closeReason = DICTATION_CLOSE_REASON_USER_CANCEL,
            activeStopReason = stoppedBy,
        )
    }

    /**
     * Aborts any active/background session and releases any pending fallback whose conversation key
     * differs from [nextConversationKey]. Returns `true` if any active/background session was aborted.
     */
    fun onConversationChanged(nextConversationKey: String?): Boolean {
        val shouldAbort =
            synchronized(stateLock) {
                val active = activeSession
                val bg = backgroundSession
                (active != null && active.conversationKey != nextConversationKey) ||
                    (bg != null && bg.conversationKey != nextConversationKey)
            }
        clearFallbackEntries(DictationFallbackResult.Failed) { it.ctx.conversationKey != nextConversationKey }
        if (shouldAbort) {
            abortAllSessionsLocked(
                resetState = true,
                closeReason = DICTATION_CLOSE_REASON_OWNER_CHANGED,
                activeStopReason = DictationStopReason.Reset,
            )
            return true
        }
        return false
    }

    /** Clears the current error on [state]. */
    fun clearError() {
        synchronized(stateLock) {
            val current = stateFlow.value
            if (current.error != null) {
                stateFlow.value = current.copy(error = null)
            }
        }
    }

    /** One manual upload of each offered fallback segment (never extends retention TTL). */
    fun retryFallback() {
        val now = nowMillis()
        val expired = ArrayList<FallbackEntry>()
        val toRetry = ArrayList<FallbackEntry>()
        var clearedError = false
        var fallbackEvent: DictationEvent.FallbackChanged? = null
        synchronized(stateLock) {
            for (entry in fallbackEntries) {
                if (!entry.retryOffered || entry.uploading) continue
                if (entry.ctx.retained.isExpired(now)) {
                    expired += entry
                } else {
                    entry.uploading = true
                    entry.lastAttempt = DictationFallbackAttempt.Manual
                    entry.lastReason = DictationFallbackReason.ManualRetry
                    toRetry += entry
                }
            }
            if (toRetry.isNotEmpty() && activeSession == null && stateFlow.value.error != null) {
                stateFlow.value = stateFlow.value.copy(error = null)
                clearedError = true
            }
            fallbackEvent = publishFallbackUiLocked(toRetry.firstOrNull()?.ctx?.key ?: DictationSessionKey.None, clearedError = clearedError)
        }
        fallbackEvent?.let(::emitEvent)
        expired.forEach { resolveFallbackEntry(it, DictationFallbackResult.Expired, cancelAttempt = true) }
        for (entry in toRetry) {
            val job =
                scope.launch {
                    settleFallbackAttempt(entry, performHttpFallbackAttempt(entry.ctx, DictationFallbackReason.ManualRetry))
                }
            synchronized(stateLock) {
                if (entry in fallbackEntries) {
                    entry.job = job
                    null
                } else {
                    job
                }
            }?.cancel()
        }
    }

    /** Drops offered fallback retry segments immediately. */
    fun dismissFallback() {
        val offered = synchronized(stateLock) { fallbackEntries.filter { it.retryOffered && !it.uploading } }
        offered.forEach { resolveFallbackEntry(it, DictationFallbackResult.Failed, cancelAttempt = true) }
    }

    /** Releases all active, background, pending fallback, and probe resources. */
    fun dispose() {
        cancel(stoppedBy = DictationStopReason.Reset, clearFallbacks = true)
        val probes =
            synchronized(stateLock) {
                val list = codecProbeJobs.values.toList()
                codecProbeJobs.clear()
                list
            }
        probes.forEach { it.cancel() }
    }

    // ---- Weak-network whole-utterance HTTP fallback ----

    private fun setUpRetentionLocked(session: Session, sampleRateHz: Int) {
        if (httpFallbackTransportOrNull() == null) return
        val now = nowMillis()
        if (!deps.httpFallbackGateCache.lastKnown(session.scopeKey, now)) return
        val factory = deps.opusEncoderFactoryProvider()
        val useOpus =
            factory != null &&
                !deps.opusCapabilityCache.encoderFailed() &&
                deps.httpFallbackGateCache.lastKnownOpusAllowed(session.scopeKey, now)
        val retained =
            DictationRetainedAudio(
                format = if (useOpus) DictationRetainedAudioFormat.Opus else DictationRetainedAudioFormat.Pcm16,
                inputSampleRateHz = sampleRateHz,
                ttlMs = config.fallbackRetentionTtlMs,
            )
        session.retained = retained
        val opusFactory = if (useOpus) factory else null
        if (opusFactory != null) {
            val queue = DictationRetentionPcmQueue()
            session.retentionQueue = queue
            session.retentionEncoderJob = scope.launch { runRetentionEncoder(retained, opusFactory, sampleRateHz, queue) }
        }
    }

    private suspend fun runRetentionEncoder(
        retained: DictationRetainedAudio,
        factory: DictationOpusEncoderFactory,
        inputSampleRateHz: Int,
        queue: DictationRetentionPcmQueue,
    ) {
        val dispatcher = deps.encoderDispatcher
        val encoder =
            runCatching {
                if (dispatcher == null) {
                    factory.createOpusEncoder(inputSampleRateHz)
                } else {
                    withContext(dispatcher + NonCancellable) { factory.createOpusEncoder(inputSampleRateHz) }
                }
            }.getOrNull()
        if (
            encoder == null ||
            encoder.codec != DictationAudioCodec.Opus ||
            encoder.wireSampleRateHz !in DICTATION_OPUS_SAMPLE_RATES_HZ
        ) {
            encoder?.let { runCatching { it.release() } }
            retained.markFailed()
            queue.cancel()
            return
        }
        try {
            suspend fun encodeOff(block: (DictationOpusEncoder) -> List<ByteArray>): List<ByteArray>? =
                try {
                    if (dispatcher == null) block(encoder) else withContext(dispatcher) { block(encoder) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            for (chunk in queue.chunks) {
                val packets =
                    try {
                        encodeOff { it.encode(chunk) }
                    } finally {
                        chunk.fill(0)
                    }
                if (packets == null) {
                    retained.markFailed()
                    queue.cancel()
                    return
                }
                if (!retained.appendOpusPackets(packets)) {
                    // D18: abnormal overflow already marked failed & wiped; a recording cap preserves the valid prefix.
                    if (!retained.capped && !retained.failed) retained.markFailed()
                    queue.cancel()
                    return
                }
            }
            val tail = encodeOff { it.flush() }
            if (tail == null) {
                retained.markFailed()
            } else if (!retained.appendOpusPackets(tail) && !retained.capped && !retained.failed) {
                retained.markFailed()
            }
        } finally {
            queue.cancel()
            runCatching { encoder.release() }
        }
    }

    private fun retainAudioChunkLocked(session: Session, chunk: ByteArray): Pair<Boolean, Long?> {
        val retained = session.retained ?: return false to null
        val accepted =
            when (retained.format) {
                DictationRetainedAudioFormat.Pcm16 -> retained.pushPcm16(chunk)
                DictationRetainedAudioFormat.Opus -> {
                    val alignedSize = chunk.size - (chunk.size % DICTATION_PCM16_BYTES_PER_SAMPLE)
                    if (alignedSize <= 0) {
                        true
                    } else {
                        val bytesPerSecond = retained.inputSampleRateHz.toLong().coerceAtLeast(1L) * DICTATION_PCM16_BYTES_PER_SAMPLE
                        val nextInput = session.retainedOpusInputPcmBytes + alignedSize.toLong()
                        val nextMs = nextInput * 1_000L / bytesPerSecond
                        if (retained.recordOpusDurationMs(nextMs)) {
                            session.retainedOpusInputPcmBytes = nextInput
                            true
                        } else {
                            false
                        }
                    }
                }
            }
        if (accepted) {
            var overflowBufferedMs: Long? = null
            session.retentionQueue?.let { queue ->
                if (!queue.offer(chunk.copyOf())) {
                    overflowBufferedMs = retained.bufferedMs
                    retained.markFailed()
                    queue.cancel()
                }
            }
            val maxMs = session.maxDurationMs
            if (session.localRecording && !session.capStopRequested && maxMs != null && retained.bufferedMs >= maxMs) {
                session.capStopRequested = true
                return true to overflowBufferedMs
            }
            return false to overflowBufferedMs
        }
        if (session.localRecording) {
            if (!session.capStopRequested) {
                session.capStopRequested = true
                return true to null
            }
            return false to null
        }
        if (session.fallbackReason == null) session.releaseRetentionLocked()
        return false to null
    }

    private fun applyHttpFallbackGateLocked(session: Session, permit: DictationPermit) {
        val policy = permit.policy
        session.httpFallbackGate = policy.httpFallback
        session.maxDurationMs = permit.maxDurationSeconds.toLong() * 1_000L
        deps.httpFallbackGateCache.record(session.scopeKey, policy.httpFallback, policy.opusAllowed, nowMillis())
        val retained = session.retained
        if (
            !policy.httpFallback ||
            (retained?.format == DictationRetainedAudioFormat.Opus && !policy.opusAllowed)
        ) {
            session.releaseRetentionLocked()
        }
    }

    private fun httpFallbackAllowedLocked(session: Session): Boolean {
        if (httpFallbackTransportOrNull() == null) return false
        val gate = session.httpFallbackGate ?: deps.httpFallbackGateCache.lastKnown(session.scopeKey, nowMillis())
        if (!gate) return false
        val retained = session.retained ?: return false
        return !retained.released && !retained.failed && (activeSession === session || retained.uploadable)
    }

    private fun enterHttpFallbackAfterPermitFailure(
        session: Session,
        refusal: DictationPermitResult.Refused,
    ): Boolean {
        val connectFailure =
            refusal.error.code == DictationErrorCode.Unavailable ||
                refusal.error.code == DictationErrorCode.Failed ||
                refusal.error.code == DictationErrorCode.ConnectionLost ||
                refusal.networkFailure
        if (!connectFailure) {
            synchronized(stateLock) { session.releaseRetentionLocked() }
            return false
        }
        synchronized(stateLock) {
            session.httpFallbackGate = deps.httpFallbackGateCache.lastKnown(session.scopeKey, nowMillis())
        }
        return enterHttpFallback(
            session = session,
            reason = DictationFallbackReason.ConnectFailed,
            isNetworkFailure = refusal.networkFailure,
        )
    }

    private fun enterHttpFallback(
        session: Session,
        reason: DictationFallbackReason,
        isNetworkFailure: Boolean = true,
    ): Boolean {
        var socketToClose: DictationStreamSocket? = null
        var jobsToCancel: List<Job> = emptyList()
        var uploadNow = false
        synchronized(stateLock) {
            if (session.aborted || !isLiveLocked(session)) return false
            if (session.submitFlush) return false
            if (session.fallbackReason != null) return true
            if (!httpFallbackAllowedLocked(session)) return false
            session.fallbackReason = reason
            session.stopFallbackPending = false
            session.initialFailureWasNetwork = isNetworkFailure
            session.metrics.transport = DictationTransport.HttpFallback
            session.metrics.fallbackReason = reason
            session.syncResumePeakLocked()
            session.resumeRing?.clear(forGood = true)
            session.resumeRing = null
            session.resumeToken = null
            session.reconnecting = false
            session.activeAttemptId += 1
            session.preReadyQueue.clear()
            session.recordCloseReasonLocked(DICTATION_CLOSE_REASON_FALLBACK)
            val sock = session.socket
            if (sock != null && !session.connectionClosed) {
                session.connectionClosed = true
                socketToClose = sock
            }
            val isBackground = backgroundSession === session
            jobsToCancel =
                listOfNotNull(
                    session.senderJob,
                    session.handshakeTimeoutJob,
                    session.drainTimeoutJob,
                    session.resumeBudgetJob,
                    session.resumeLoopJob,
                    if (isBackground) session.stopJob else null,
                )
            session.senderJob = null
            session.handshakeTimeoutJob = null
            session.drainTimeoutJob = null
            session.resumeBudgetJob = null
            session.resumeLoopJob = null
            if (activeSession === session && stateFlow.value.reconnecting) {
                stateFlow.value = stateFlow.value.copy(reconnecting = false)
            }
            if (isBackground) {
                session.stopJob = null
                uploadNow = true
            } else {
                session.localRecording = true
            }
        }
        jobsToCancel.forEach { it.cancel() }
        socketToClose?.let { sock ->
            scope.launch {
                runCatching {
                    sock.close(code = DICTATION_WS_NORMAL_CLOSURE, reason = DICTATION_CLOSE_REASON_FALLBACK)
                }
            }
        }
        runCatching {
            deps.logger.log("voice_dictation_http_fallback", linkedMapOf("reason" to reason.wire))
        }
        if (uploadNow) handOffSessionToFallback(session)
        return true
    }

    private fun onDrainTimeout(session: Session) {
        val reason =
            synchronized(stateLock) {
                if (session.transportReady || session.wasEverReady) {
                    DictationFallbackReason.StopTimeout
                } else {
                    DictationFallbackReason.ConnectFailed
                }
            }
        if (enterHttpFallback(session, reason)) return
        completeSession(session, closeReason = DICTATION_CLOSE_REASON_DRAIN_TIMEOUT)
    }

    private fun handOffReleasedFallbackSession() {
        val pending =
            synchronized(stateLock) {
                backgroundSession?.takeIf { it.fallbackReason != null && !it.aborted && it !== activeSession }
            } ?: return
        handOffSessionToFallback(pending)
    }

    private fun handOffSessionToFallback(session: Session) {
        val ctx =
            synchronized(stateLock) {
                if (session.aborted || !isLiveLocked(session) || session.fallbackHandedOff) return
                val reason = session.fallbackReason ?: return
                session.fallbackHandedOff = true
                session.micFlushed = true
                session.localRecording = false
                session.stopJob = null
                val retained = session.retained
                if (retained == null || retained.released || retained.failed) {
                    null
                } else {
                    val releasedAt = session.metrics.stopRequestedAtMs ?: nowMillis()
                    retained.markEnded(releasedAt)
                    session.retentionQueue?.close()
                    session.metrics.bufferedMs = retained.bufferedMs
                    session.metrics.fallbackAttempt = DictationFallbackAttempt.Auto
                    session.syncResumePeakLocked()
                    session.deferTelemetry = true
                    val afterResume = session.metrics.resumeAttempts > 0 && reason != DictationFallbackReason.ConnectFailed
                    val handoffSessionId =
                        when {
                            reason == DictationFallbackReason.ConnectFailed -> null
                            afterResume && session.handoffLease != null -> session.handoffLease
                            else -> session.leaseId ?: session.sessionId
                        }
                    FallbackContext(
                        key = session.key,
                        scopeKey = session.scopeKey,
                        conversationKey = session.conversationKey,
                        language = session.language,
                        sessionTag = session.sessionTag,
                        sink = session.sink,
                        retained = retained,
                        retentionQueue = session.retentionQueue,
                        retentionEncoderJob = session.retentionEncoderJob,
                        originalReason = reason,
                        initialFailureWasNetwork = session.initialFailureWasNetwork,
                        wsSessionId = handoffSessionId,
                        wsTraceId = session.traceId,
                        releasedAtMs = releasedAt,
                        resumeToken = if (afterResume) session.handoffToken else null,
                        resumeAttempts = if (afterResume) session.metrics.resumeAttempts else null,
                    ).also {
                        session.retained = null
                        session.retentionQueue = null
                        session.retentionEncoderJob = null
                    }
                }
            }
        session.localRecordingEnded.complete(Unit)
        if (ctx == null) {
            val (initialFailureWasNetwork, usedFallback, captureProfile) =
                synchronized(stateLock) {
                    session.metrics.fallbackResult = DictationFallbackResult.Failed
                    Triple(session.initialFailureWasNetwork, session.usedFallback, session.captureProfile)
                }
            completeSession(session, closeReason = DICTATION_CLOSE_REASON_FALLBACK)
            val err =
                DictationError(
                    code = DictationErrorCode.ConnectionLost,
                    reason = "fallback_unavailable",
                    isNetworkFailure = initialFailureWasNetwork,
                )
            val surface =
                synchronized(stateLock) {
                    if (activeSession == null) {
                        stateFlow.value = stateFlow.value.copy(error = err)
                        true
                    } else {
                        false
                    }
                }
            if (surface) {
                emitEvent(
                    DictationEvent.Failed(
                        key = session.key,
                        error = err,
                        surface = true,
                        fromFallback = true,
                        usedFallback = usedFallback,
                        captureProfile = captureProfile,
                    ),
                )
            }
            return
        }
        completeSession(session, closeReason = DICTATION_CLOSE_REASON_FALLBACK)
        val (summary, timing) = synchronized(stateLock) { session.emittedSummary to session.deferredTiming }
        startFallbackEntry(FallbackEntry(ctx = ctx, baseSummary = summary, baseTiming = timing))
    }

    private fun startFallbackEntry(entry: FallbackEntry) {
        val evicted =
            synchronized(stateLock) {
                val overflow = (fallbackEntries.size + 1 - DICTATION_MAX_PENDING_FALLBACKS).coerceAtLeast(0)
                fallbackEntries.take(overflow)
            }
        evicted.forEach { resolveFallbackEntry(it, DictationFallbackResult.Failed, cancelAttempt = true) }
        val expiresAt = entry.ctx.retained.expiresAtMs ?: (nowMillis() + config.fallbackRetentionTtlMs)
        var fallbackEvent: DictationEvent.FallbackChanged? = null
        synchronized(stateLock) {
            fallbackEntries += entry
            fallbackEvent = publishFallbackUiLocked(entry.ctx.key)
        }
        emitEvent(DictationEvent.FallbackEntryStarted(key = entry.ctx.key))
        fallbackEvent?.let(::emitEvent)
        val expiry =
            scope.launch {
                delay((expiresAt - nowMillis()).coerceAtLeast(0L))
                resolveFallbackEntry(entry, DictationFallbackResult.Expired, cancelAttempt = true)
            }
        val job =
            scope.launch {
                entry.ctx.retentionEncoderJob?.join()
                settleFallbackAttempt(entry, performHttpFallbackAttempt(entry.ctx, entry.ctx.originalReason))
            }
        synchronized(stateLock) {
            if (entry in fallbackEntries) {
                entry.expiryJob = expiry
                entry.job = job
                null
            } else {
                Unit
            }
        }?.let {
            expiry.cancel()
            job.cancel()
        }
    }

    private fun publishFallbackUiLocked(
        key: DictationSessionKey,
        clearedError: Boolean = false,
    ): DictationEvent.FallbackChanged? {
        val uploading = fallbackEntries.any { it.uploading }
        val retryEntry =
            fallbackEntries
                .filter { it.retryOffered && it.ctx.retained.expiresAtMs != null }
                .minByOrNull { it.ctx.retained.expiresAtMs ?: Long.MAX_VALUE }
        val current = stateFlow.value
        val retry =
            retryEntry?.ctx?.retained?.expiresAtMs?.let { expiresAt ->
                DictationFallbackRetryOffer(
                    expiresAtEpochMs = expiresAt,
                    networkFailure = retryEntry.lastFailureWasNetwork,
                )
            }
        return if (current.fallbackUploading != uploading || current.fallbackRetry != retry || clearedError) {
            stateFlow.value = current.copy(fallbackUploading = uploading, fallbackRetry = retry)
            DictationEvent.FallbackChanged(
                key = key,
                uploading = uploading,
                retry = retry,
                clearedError = clearedError,
            )
        } else {
            null
        }
    }

    private suspend fun performHttpFallbackAttempt(
        ctx: FallbackContext,
        reason: DictationFallbackReason,
    ): FallbackAttemptOutcome {
        val transport = httpFallbackTransportOrNull() ?: return FallbackAttemptOutcome.Final(error = null, uploadedBytes = 0L)
        if (ctx.retained.isExpired(nowMillis())) return FallbackAttemptOutcome.Expired
        val supersedes = dictationHttpFallbackSupersedesSession(reason, ctx.originalReason, ctx.wsSessionId)
        val purpose =
            if (reason == DictationFallbackReason.ManualRetry) {
                DictationPermitPurpose.ManualRetry
            } else {
                DictationPermitPurpose.HttpFallback
            }
        val permitResult =
            try {
                deps.permitProvider.requestPermit(
                    DictationPermitRequest(
                        mode = DictationPermitMode.Http,
                        purpose = purpose,
                        scopeKey = ctx.scopeKey,
                        language = ctx.language,
                        supersedesSessionId = supersedes,
                        sessionTag = ctx.sessionTag,
                    ),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return FallbackAttemptOutcome.Retryable(uploadedBytes = 0L, networkFailure = true)
            }
        val permit =
            when (permitResult) {
                is DictationPermitResult.Issued -> permitResult.permit
                is DictationPermitResult.Refused -> return classifyHttpFallbackPermitRefusal(ctx, permitResult)
            }
        if (
            !isValidDictationHttpUrl(permit.url, allowInsecureLocalhost = config.allowInsecureLocalhost) ||
            !isValidDictationPermitToken(permit.token)
        ) {
            return FallbackAttemptOutcome.Final(
                DictationError(
                    code = DictationErrorCode.InvalidRequest,
                    reason = "fallback_invalid_request",
                    isNetworkFailure = false,
                ),
                uploadedBytes = 0L,
            )
        }
        if (ctx.retained.format == DictationRetainedAudioFormat.Opus && !permit.policy.opusAllowed) {
            return FallbackAttemptOutcome.Final(
                DictationError(
                    code = DictationErrorCode.ConnectionLost,
                    reason = "fallback_codec_refused",
                    isNetworkFailure = false,
                ),
                uploadedBytes = 0L,
            )
        }
        if (ctx.retained.isExpired(nowMillis())) return FallbackAttemptOutcome.Expired
        val uploadTraceId = permit.traceId ?: ctx.wsTraceId
        val request =
            ctx.retained.buildRequest(
                reason = reason,
                supersedesSessionId = supersedes,
                traceId = uploadTraceId,
                resumeToken = ctx.resumeToken,
                resumeAttempts = ctx.resumeAttempts,
            )
                ?: return FallbackAttemptOutcome.Final(
                    DictationError(
                        code = DictationErrorCode.ConnectionLost,
                        reason = "fallback_unavailable",
                        isNetworkFailure = ctx.initialFailureWasNetwork,
                    ),
                    uploadedBytes = 0L,
                )
        val bytes = request.body.size.toLong()
        val headers =
            listOf(
                "Authorization" to "Bearer ${permit.token}",
                "Content-Type" to request.contentType,
            ) + request.headers
        var usedFallbackUrl = false
        val response =
            try {
                try {
                    transport.post(
                        url = permit.url,
                        headers = headers,
                        body = request.body,
                        timeoutMs = config.httpUploadTimeoutMs,
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    // D11: network failure before HTTP response headers means the permit jti was likely not
                    // spent yet; retry once on a distinct valid fallbackUrl. If the server did spend it and
                    // fallbackUrl replies 401 E_PERMIT, Rejected(401) maps to Retryable so audio stays for
                    // manual retry with a fresh permit.
                    val fallbackUrl =
                        permit.fallbackUrl?.takeIf { candidate ->
                            candidate != permit.url &&
                                isValidDictationHttpUrl(candidate, allowInsecureLocalhost = config.allowInsecureLocalhost)
                        }
                    if (fallbackUrl == null) {
                        return FallbackAttemptOutcome.Retryable(uploadedBytes = bytes, networkFailure = true)
                    }
                    if (ctx.retained.isExpired(nowMillis())) {
                        return FallbackAttemptOutcome.Expired
                    }
                    usedFallbackUrl = true
                    try {
                        transport.post(
                            url = fallbackUrl,
                            headers = headers,
                            body = request.body,
                            timeoutMs = config.httpUploadTimeoutMs,
                        )
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        return FallbackAttemptOutcome.Retryable(uploadedBytes = bytes, networkFailure = true)
                    }
                }
            } finally {
                request.wipe()
            }
        runCatching {
            deps.logger.log(
                "voice_dictation_http_fallback_upload",
                linkedMapOf(
                    "reason" to reason.wire,
                    "status" to response.status,
                    "bytes" to bytes,
                    "usedFallback" to usedFallbackUrl,
                ),
            )
        }
        return when (val classified = classifyDictationHttpUpload(DictationHttpUploadResponse(response.status, response.bodyText, response.headers))) {
            is DictationHttpUploadOutcome.Ok -> FallbackAttemptOutcome.Transcript(classified.transcript, bytes)
            is DictationHttpUploadOutcome.TooLong ->
                FallbackAttemptOutcome.Final(
                    DictationError(
                        code =
                            if (classified.statusCode == 413) {
                                DictationErrorCode.TooLarge
                            } else {
                                DictationErrorCode.DurationExceeded
                            },
                        reason = "fallback_too_long",
                        isNetworkFailure = false,
                    ),
                    bytes,
                )
            DictationHttpUploadOutcome.QuotaExceeded ->
                FallbackAttemptOutcome.Final(
                    DictationError(
                        code = DictationErrorCode.QuotaExceeded,
                        isNetworkFailure = false,
                        fromPermit = true,
                    ),
                    bytes,
                )
            is DictationHttpUploadOutcome.Retryable ->
                FallbackAttemptOutcome.Retryable(
                    uploadedBytes = bytes,
                    serverTimeout = classified.serverTimeout,
                    networkFailure = classified.statusCode == null || classified.statusCode == 0,
                )
            is DictationHttpUploadOutcome.Rejected ->
                if (classified.permanent) {
                    if (classified.errorCode == DictationErrorCode.HttpFallbackDisabled) {
                        deps.httpFallbackGateCache.recordDisabled(ctx.scopeKey, nowMillis())
                    }
                    FallbackAttemptOutcome.Final(
                        DictationError(
                            code = classified.errorCode,
                            reason =
                                when (classified.errorCode) {
                                    DictationErrorCode.HttpFallbackDisabled -> "fallback_disabled"
                                    DictationErrorCode.Disabled -> "fallback_disabled"
                                    else -> "fallback_invalid_request"
                                },
                            isNetworkFailure = false,
                        ),
                        bytes,
                    )
                } else {
                    FallbackAttemptOutcome.Retryable(bytes)
                }
        }
    }

    private fun classifyHttpFallbackPermitRefusal(
        ctx: FallbackContext,
        refusal: DictationPermitResult.Refused,
    ): FallbackAttemptOutcome =
        when (refusal.error.code) {
            DictationErrorCode.HttpFallbackDisabled -> {
                deps.httpFallbackGateCache.recordDisabled(ctx.scopeKey, nowMillis())
                FallbackAttemptOutcome.Final(
                    DictationError(
                        code = DictationErrorCode.ConnectionLost,
                        reason = "fallback_disabled",
                        isNetworkFailure = ctx.initialFailureWasNetwork,
                    ),
                    0L,
                )
            }
            DictationErrorCode.QuotaExceeded,
            DictationErrorCode.Disabled,
            ->
                FallbackAttemptOutcome.Final(
                    refusal.error.copy(
                        fromPermit = true,
                        opaqueCause = refusal.opaqueRefusal ?: refusal.error.opaqueCause,
                    ),
                    0L,
                )
            DictationErrorCode.InvalidRequest ->
                FallbackAttemptOutcome.Final(
                    DictationError(
                        code = DictationErrorCode.ConnectionLost,
                        reason = "fallback_invalid_request",
                        isNetworkFailure = false,
                    ),
                    0L,
                )
            else -> FallbackAttemptOutcome.Retryable(0L, networkFailure = refusal.networkFailure)
        }

    private fun settleFallbackAttempt(
        entry: FallbackEntry,
        outcome: FallbackAttemptOutcome,
    ) {
        when (outcome) {
            is FallbackAttemptOutcome.Transcript -> {
                val canDeliver =
                    synchronized(stateLock) {
                        entry in fallbackEntries && !entry.ignoredFurtherText
                    }
                val result =
                    when {
                        !canDeliver -> DictationFallbackResult.DiscardedUserEdited
                        outcome.transcript.text.isBlank() -> DictationFallbackResult.Failed
                        else -> {
                            // Never hold stateLock while invoking the host TranscriptSink.
                            when (
                                entry.ctx.sink.onTranscript(
                                    DictationTranscript(
                                        key = entry.ctx.key,
                                        text = outcome.transcript.text,
                                        stableLen = outcome.transcript.text.length,
                                        refined = outcome.transcript.refined,
                                        source = DictationTranscriptSource.HttpFallback,
                                        background = true,
                                    ),
                                )
                            ) {
                                DictationApplyResult.Applied -> DictationFallbackResult.Ok
                                DictationApplyResult.BlankRejected -> DictationFallbackResult.Failed
                                DictationApplyResult.Ignored,
                                DictationApplyResult.DiscardedUserEdited,
                                -> DictationFallbackResult.DiscardedUserEdited
                            }
                        }
                    }
                resolveFallbackEntry(
                    entry,
                    result,
                    uploadedBytes = outcome.uploadedBytes,
                    releaseToTextMs =
                        if (result == DictationFallbackResult.Ok) (nowMillis() - entry.ctx.releasedAtMs).coerceAtLeast(0L) else null,
                )
            }
            is FallbackAttemptOutcome.Final ->
                resolveFallbackEntry(entry, DictationFallbackResult.Failed, error = outcome.error, uploadedBytes = outcome.uploadedBytes)
            FallbackAttemptOutcome.Expired -> resolveFallbackEntry(entry, DictationFallbackResult.Expired)
            is FallbackAttemptOutcome.Retryable -> {
                var fallbackEvent: DictationEvent.FallbackChanged? = null
                val offered =
                    synchronized(stateLock) {
                        if (entry !in fallbackEntries) return
                        val noMoreRetries = entry.lastAttempt == DictationFallbackAttempt.Manual && entry.serverTimedOut
                        if (outcome.serverTimeout) entry.serverTimedOut = true
                        if (noMoreRetries || entry.ctx.retained.isExpired(nowMillis())) {
                            false
                        } else {
                            entry.job = null
                            entry.uploading = false
                            entry.retryOffered = true
                            entry.lastFailureWasNetwork = outcome.networkFailure
                            fallbackEvent = publishFallbackUiLocked(entry.ctx.key)
                            true
                        }
                    }
                fallbackEvent?.let(::emitEvent)
                if (offered) {
                    emitFallbackTelemetry(entry, DictationFallbackResult.Failed, outcome.uploadedBytes, releaseToTextMs = null)
                } else {
                    resolveFallbackEntry(
                        entry,
                        DictationFallbackResult.Failed,
                        error =
                            DictationError(
                                code = DictationErrorCode.ConnectionLost,
                                reason = if (outcome.networkFailure) "fallback_network_failed" else "fallback_failed",
                                isNetworkFailure = outcome.networkFailure,
                            ),
                        uploadedBytes = outcome.uploadedBytes,
                    )
                }
            }
        }
    }

    private fun resolveFallbackEntry(
        entry: FallbackEntry,
        result: DictationFallbackResult,
        error: DictationError? = null,
        uploadedBytes: Long = 0L,
        releaseToTextMs: Long? = null,
        cancelAttempt: Boolean = false,
    ) {
        var fallbackEvent: DictationEvent.FallbackChanged? = null
        var surfaceError = false
        synchronized(stateLock) {
            if (!fallbackEntries.remove(entry)) return
            entry.ctx.release()
            fallbackEvent = publishFallbackUiLocked(entry.ctx.key)
            if (error != null && activeSession == null) {
                stateFlow.value = stateFlow.value.copy(error = error)
                surfaceError = true
            }
        }
        entry.expiryJob?.cancel()
        if (cancelAttempt) entry.job?.cancel()
        fallbackEvent?.let(::emitEvent)
        emitEvent(DictationEvent.FallbackEntryResolved(key = entry.ctx.key, result = result))
        if (surfaceError && error != null) {
            emitEvent(
                DictationEvent.Failed(
                    key = entry.ctx.key,
                    error = error,
                    surface = true,
                    fromFallback = true,
                    usedFallback = entry.baseSummary?.usedFallback == true,
                    captureProfile = entry.baseSummary?.captureProfile ?: entry.baseTiming.captureProfile,
                ),
            )
        }
        emitFallbackTelemetry(entry, result, uploadedBytes, releaseToTextMs)
    }

    private fun emitFallbackTelemetry(
        entry: FallbackEntry,
        result: DictationFallbackResult,
        uploadedBytes: Long,
        releaseToTextMs: Long?,
    ) {
        val base = entry.baseSummary ?: return
        val (firstReport, attempt, reason) =
            synchronized(stateLock) {
                val first = !entry.autoReported
                entry.autoReported = true
                Triple(first, entry.lastAttempt, entry.lastReason)
            }
        if (firstReport) {
            emitSessionTelemetrySafely(
                entry.ctx.key,
                entry.ctx.scopeKey,
                base.copy(
                    fallbackAttempt = DictationFallbackAttempt.Auto,
                    fallbackResult = result,
                    releaseToTextMs = releaseToTextMs,
                    wireAudioBytes = base.wireAudioBytes + uploadedBytes,
                ),
                entry.baseTiming,
            )
            return
        }
        emitSessionTelemetrySafely(
            entry.ctx.key,
            entry.ctx.scopeKey,
            base.copy(
                transport = DictationTransport.HttpFallback,
                fallbackReason = reason,
                fallbackAttempt = attempt,
                fallbackResult = result,
                releaseToTextMs = releaseToTextMs,
                wireAudioBytes = uploadedBytes,
                pcmAudioBytes = 0L,
            ),
        )
    }

    private fun clearFallbackEntries(
        result: DictationFallbackResult,
        which: (FallbackEntry) -> Boolean = { true },
    ) {
        val entries = synchronized(stateLock) { fallbackEntries.filter(which) }
        entries.forEach { resolveFallbackEntry(it, result, cancelAttempt = true) }
    }

    private fun markFallbackAbortedLocked(session: Session, closeReason: String) {
        if (session.fallbackReason == null || session.metrics.fallbackResult != null) return
        session.metrics.fallbackResult =
            if (closeReason == DICTATION_CLOSE_REASON_SUBMIT) {
                DictationFallbackResult.DiscardedUserEdited
            } else {
                DictationFallbackResult.Failed
            }
        if (session.metrics.fallbackAttempt == null && !session.localRecording) {
            session.metrics.fallbackAttempt = DictationFallbackAttempt.Auto
        }
    }

    // ---- Audio capture & guards ----

    private fun handleAudioChunk(session: Session, bytes: ByteArray, level: Float?) {
        val hasPositiveLevel = level != null && level.isFinite() && level > 0f
        if (level != null) {
            updateAudioLevel(session, level)
        }
        if (bytes.isEmpty()) {
            // D20: platform-reported positive finite rms/level proves the mic is live even without PCM bytes.
            if (hasPositiveLevel) {
                synchronized(stateLock) {
                    if (!session.aborted && !session.stopping && activeSession === session) {
                        session.heardNonZeroAudio = true
                    }
                }
            }
            return
        }
        val copy = bytes.copyOf()
        val sampleCount = (copy.size / DICTATION_PCM16_BYTES_PER_SAMPLE).toLong()
        val isAllZeroChunk = sampleCount > 0L && isDictationPcm16LeAllZero(copy)
        val chunkAtMs = nowMillis()
        val speechActivityAtMs =
            if (sampleCount > 0L && computeDictationPcm16LeRawRms(copy) >= DICTATION_SUBMIT_FLUSH_SPEECH_RMS_THRESHOLD) {
                chunkAtMs
            } else {
                -1L
            }
        var overflow = false
        var resumeOverflowWhileReconnecting = false
        var resumeOverflowAttempt = 1
        var resumeOverflowGapMs = 0L
        var resumeOverflowJobsToCancel: List<Job> = emptyList()
        var resumeOverflowSocketToClose: DictationStreamSocket? = null
        var stopAtCap = false
        var deadMicTriggered = false
        var retentionOverflowBufferedMs: Long? = null
        synchronized(stateLock) {
            if (session.aborted || session.micFlushed || !isLiveLocked(session)) return
            session.pcmCallbackSeq += 1L
            session.lastPcmCallbackAtMs = session.lastPcmCallbackAtMs?.let { maxOf(it, chunkAtMs) } ?: chunkAtMs
            if (
                activeSession === session &&
                !session.stopping &&
                session.metrics.micReadyAtMs != null &&
                speechActivityAtMs >= 0L
            ) {
                session.lastSpeechActivityAtMs = speechActivityAtMs
            }
            if (
                activeSession === session &&
                !session.stopping &&
                config.deadMicSilenceMs > 0L &&
                !session.heardNonZeroAudio &&
                sampleCount > 0L
            ) {
                if (!isAllZeroChunk || hasPositiveLevel) {
                    session.heardNonZeroAudio = true
                } else {
                    session.leadingZeroSamples += sampleCount
                    val sampleRateHz = session.audioSource.sampleRateHz.toLong().coerceAtLeast(1L)
                    if (session.leadingZeroSamples * 1_000L >= config.deadMicSilenceMs * sampleRateHz) {
                        deadMicTriggered = true
                    }
                }
            }
            if (!deadMicTriggered) {
                val (hitCap, overflowMs) = retainAudioChunkLocked(session, copy)
                stopAtCap = hitCap
                retentionOverflowBufferedMs = overflowMs
                if (session.fallbackReason != null) {
                    // WebSocket path given up: chunk lives only in retained segment.
                } else {
                    val ring = session.resumeRing
                    if (ring != null && !ring.overflowed) {
                        val pushed = ring.push(copy)
                        session.syncResumePeakLocked()
                        if (!pushed) {
                            if (session.reconnecting) {
                                resumeOverflowWhileReconnecting = true
                                session.reconnecting = false
                                session.metrics.resumeOutcome = DictationResumeOutcome.Overflow
                                ring.clear(forGood = true)
                                session.activeAttemptId += 1
                                resumeOverflowAttempt = session.dropAttempt.coerceAtLeast(1)
                                resumeOverflowGapMs = (nowMillis() - session.dropAtMs).coerceAtLeast(0L)
                                resumeOverflowJobsToCancel =
                                    listOfNotNull(
                                        session.resumeBudgetJob,
                                        session.resumeLoopJob,
                                        session.handshakeTimeoutJob,
                                        session.senderJob,
                                    )
                                session.resumeBudgetJob = null
                                session.resumeLoopJob = null
                                session.handshakeTimeoutJob = null
                                session.senderJob = null
                                val sock = session.socket
                                if (sock != null && !session.connectionClosed) {
                                    session.connectionClosed = true
                                    resumeOverflowSocketToClose = sock
                                }
                                if (activeSession === session && stateFlow.value.reconnecting) {
                                    stateFlow.value = stateFlow.value.copy(reconnecting = false)
                                }
                            } else {
                                ring.clear(forGood = true)
                            }
                        }
                    }
                    if (resumeOverflowWhileReconnecting || session.reconnecting) {
                        // While reconnecting, audio stays in resumeRing (and retained fallback buffer); never sent pre-ready.
                    } else if (session.transportReady) {
                        session.liveAudioChannel.trySend(QueuedAudioChunk(copy, preReady = false))
                        if (ring != null && !ring.overflowed) {
                            session.resumeSentByteOffset = ring.endByte
                        }
                    } else if (session.preReadyQueue.size >= session.preReadyMaxChunks) {
                        overflow = true
                    } else {
                        session.preReadyQueue.addLast(copy)
                        session.metrics.preReadyChunksQueued += 1
                    }
                }
            }
        }
        if (resumeOverflowWhileReconnecting) {
            resumeOverflowJobsToCancel.forEach { it.cancel() }
            resumeOverflowSocketToClose?.let { sock ->
                scope.launch {
                    runCatching { sock.close(code = DICTATION_WS_NORMAL_CLOSURE, reason = DICTATION_CLOSE_REASON_FALLBACK) }
                }
            }
            emitEvent(
                DictationEvent.ResumeStateChanged(
                    key = session.key,
                    state = DictationResumeState.GaveUp,
                    attempt = resumeOverflowAttempt,
                    gapMs = resumeOverflowGapMs,
                ),
            )
            if (!enterHttpFallback(session, DictationFallbackReason.MidStreamDrop)) {
                failSession(
                    session = session,
                    error = DictationError(code = DictationErrorCode.ConnectionLost, reason = "resume_buffer_overflow", isNetworkFailure = true),
                    closeReason = DICTATION_CLOSE_REASON_ERROR,
                )
            }
            return
        }
        retentionOverflowBufferedMs?.let { bufferedMs ->
            runCatching {
                deps.logger.log(
                    "voice_dictation_fallback_retention_overflow",
                    linkedMapOf(
                        "queued_chunks" to DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS,
                        "buffered_ms" to bufferedMs,
                    ),
                )
            }
        }
        if (deadMicTriggered) {
            failSession(
                session = session,
                error = DictationError(code = DictationErrorCode.MicSilent, isNetworkFailure = false),
                closeReason = DICTATION_CLOSE_REASON_ERROR,
            )
            return
        }
        if (stopAtCap) {
            scope.launch { stopInternal(reason = DictationStopReason.Server, expectedSession = session) }
        }
        if (overflow && enterHttpFallback(session, DictationFallbackReason.ConnectFailed)) return
        if (overflow) {
            val bufferLimitMs = synchronized(stateLock) { session.resolvedPolicy.preReadyBufferMs }
            failSession(
                session,
                error =
                    DictationError(
                        code = DictationErrorCode.ConnectionLost,
                        reason = "Pre-ready audio buffer exceeded $bufferLimitMs ms limit",
                        isNetworkFailure = true,
                    ),
                closeReason = DICTATION_CLOSE_REASON_PRE_READY_OVERFLOW,
            )
        }
    }

    private fun handleAudioInterrupted(
        session: Session,
        reason: DictationStopReason,
    ) {
        val shouldStop =
            synchronized(stateLock) {
                !session.aborted && !session.stopping && activeSession === session
            }
        if (!shouldStop) return
        scope.launch {
            stopInternal(reason = reason, expectedSession = session)
        }
    }

    private fun startAudioStallWatchdog(session: Session) {
        val stallMs = config.audioStallTimeoutMs
        if (stallMs <= 0L) return
        val watchdogJob =
            scope.launch {
                val initial =
                    synchronized(stateLock) {
                        if (session.aborted || session.stopping || activeSession !== session) {
                            null
                        } else {
                            session.pcmCallbackSeq to nowMillis()
                        }
                    } ?: return@launch
                var observedSeq = initial.first
                var sleepStartClockMs = initial.second
                var waitMs = stallMs
                while (true) {
                    delay(waitMs)
                    val nextWaitMs =
                        synchronized(stateLock) {
                            if (session.aborted || session.stopping || activeSession !== session) {
                                return@launch
                            }
                            val wakeClockMs = nowMillis()
                            val currentSeq = session.pcmCallbackSeq
                            if (currentSeq == observedSeq) {
                                0L
                            } else {
                                observedSeq = currentSeq
                                val lastAt = session.lastPcmCallbackAtMs
                                val clockAdvanceMs = wakeClockMs - sleepStartClockMs
                                sleepStartClockMs = wakeClockMs
                                // Ignore non-monotonic or forward-stepped wall-clock deltas (e.g. NTP/NITZ
                                // adjustments or frozen test clocks) so healthy speech never false-triggers.
                                val validClock =
                                    lastAt != null &&
                                        clockAdvanceMs > 0L &&
                                        clockAdvanceMs <= waitMs + 1_000L &&
                                        lastAt >= wakeClockMs - clockAdvanceMs &&
                                        lastAt <= wakeClockMs
                                if (validClock) {
                                    val elapsedSinceLastChunkMs = (wakeClockMs - lastAt!!).coerceAtLeast(0L)
                                    (stallMs - elapsedSinceLastChunkMs).coerceAtLeast(0L)
                                } else {
                                    stallMs
                                }
                            }
                        }
                    if (nextWaitMs <= 0L) {
                        stopInternal(reason = DictationStopReason.AudioStall, expectedSession = session)
                        return@launch
                    }
                    waitMs = nextWaitMs
                }
            }
        var staleWatchdogToCancel: Job? = null
        synchronized(stateLock) {
            if (session.aborted || session.stopping || activeSession !== session) {
                watchdogJob.cancel()
            } else {
                staleWatchdogToCancel = session.audioStallWatchdogJob
                session.audioStallWatchdogJob = watchdogJob
            }
        }
        staleWatchdogToCancel?.cancel()
    }

    private fun startDurationWarningCountdown(
        session: Session,
        permit: DictationPermit,
    ) {
        val thresholdSeconds = config.durationWarningThresholdSeconds
        if (thresholdSeconds <= 0) return
        val quotaRemainingDouble =
            permit.quota
                ?.takeIf { !permit.quotaDegraded && it.limitSeconds > 0 && it.remainingSeconds > 0 }
                ?.remainingSeconds
                ?.toDouble()
        val (capSeconds, capReason) =
            resolveDictationDurationCap(
                maxDurationSeconds = permit.maxDurationSeconds,
                quotaRemainingSeconds = quotaRemainingDouble,
                quotaDegraded = permit.quotaDegraded,
                explicitCapReason = permit.capReason,
            ) ?: return

        val anchorMs = synchronized(stateLock) { session.metrics.micReadyAtMs ?: session.startedAtMs }
        val deadlineMs = anchorMs + capSeconds.toLong() * 1_000L
        val thresholdMs = thresholdSeconds.toLong() * 1_000L

        fun tickAndNextDelayMs(nowMs: Long): Long? {
            var emittedWarning: DictationDurationWarning? = null
            var changed = false
            val nextDelay =
                synchronized(stateLock) {
                    if (session.aborted || session.stopping || activeSession !== session) return null
                    val remainingMs = deadlineMs - nowMs
                    if (remainingMs <= 0L) {
                        val finalWarning =
                            DictationDurationWarning(
                                remainingSeconds = 1,
                                maxDurationSeconds = capSeconds,
                                capReason = capReason,
                            )
                        if (stateFlow.value.durationWarning != finalWarning) {
                            stateFlow.value = stateFlow.value.copy(durationWarning = finalWarning)
                            emittedWarning = finalWarning
                            changed = true
                        }
                        return@synchronized null
                    }
                    if (remainingMs > thresholdMs) {
                        return@synchronized (remainingMs - thresholdMs).coerceAtLeast(1L)
                    }
                    val remainingSeconds = ((remainingMs + 999L) / 1_000L).toInt().coerceIn(1, capSeconds)
                    val nextWarning =
                        DictationDurationWarning(
                            remainingSeconds = remainingSeconds,
                            maxDurationSeconds = capSeconds,
                            capReason = capReason,
                        )
                    if (stateFlow.value.durationWarning != nextWarning) {
                        stateFlow.value = stateFlow.value.copy(durationWarning = nextWarning)
                        emittedWarning = nextWarning
                        changed = true
                    }
                    val nextBoundaryRemainingMs = (remainingSeconds - 1).toLong() * 1_000L
                    (remainingMs - nextBoundaryRemainingMs).coerceIn(1L, 1_000L)
                }
            if (changed) {
                emitEvent(DictationEvent.DurationWarning(key = session.key, warning = emittedWarning))
            }
            return nextDelay
        }

        val initialDelayMs = tickAndNextDelayMs(nowMillis()) ?: return
        val warningJob =
            scope.launch {
                var nextDelayMs: Long? = initialDelayMs
                while (nextDelayMs != null) {
                    delay(nextDelayMs)
                    nextDelayMs = tickAndNextDelayMs(nowMillis())
                }
            }
        var previousJob: Job? = null
        synchronized(stateLock) {
            if (session.aborted || session.stopping || activeSession !== session) {
                warningJob.cancel()
            } else {
                previousJob = session.durationWarningJob
                session.durationWarningJob = warningJob
            }
        }
        previousJob?.cancel()
    }

    // ---- WebSocket dial, send, and collect ----

    private suspend fun runDialAndCollectAttempt(
        session: Session,
        attemptId: Int,
        attemptUrl: String,
        permit: DictationPermit,
        sampleRateHz: Int,
        dialTimeoutMs: Long,
        canSwitchOnPreReadyFailure: Boolean,
        preconnectedWarmSocket: DictationStreamSocket? = null,
        isResumeAttempt: Boolean = false,
        resumePayloadProvider: (() -> DictationResumeStartPayload?)? = null,
        resumeReadyWaitMs: Long = DICTATION_RESUME_READY_WAIT_MS,
    ): DialAttemptOutcome =
        coroutineScope {
            var timedOut = false
            var wsOpened = false
            var attemptOutcome: DialAttemptOutcome? = null
            var attemptSocket: DictationStreamSocket? = preconnectedWarmSocket
            var attemptSenderJob: Job? = null
            var dialTimerJob: Job? = null
            var resumeStartSent = false
            var resumeReadyTimerJob: Job? = null
            var attemptEncoder: DictationOpusEncoder? = null
            var attemptCodec = DictationAudioCodec.Pcm16
            var sawTerminalFrame = false
            val attemptOrigin = dictationStreamOrigin(attemptUrl)
            val attemptAudioChannel = synchronized(stateLock) { session.liveAudioChannel }
            val attemptReadySignal = synchronized(stateLock) { session.readyReceived }

            val attemptJob =
                launch {
                    fun settle(outcome: DialAttemptOutcome): Nothing {
                        val cause = AttemptSettledCancellation(outcome)
                        attemptOutcome = outcome
                        coroutineContext.cancel(cause)
                        throw cause
                    }

                    try {
                        val socket =
                            if (preconnectedWarmSocket != null) {
                                val warmNow = nowMillis()
                                if (!isResumeAttempt) {
                                    synchronized(stateLock) {
                                        session.wsConnectStartedAtMs = warmNow
                                        session.wsConnectedAtMs = warmNow
                                    }
                                }
                                wsOpened = true
                                preconnectedWarmSocket
                            } else {
                                val wsConnectStartedAt = nowMillis()
                                if (!isResumeAttempt) {
                                    synchronized(stateLock) {
                                        session.wsConnectStartedAtMs = wsConnectStartedAt
                                        session.wsConnectedAtMs = null
                                    }
                                }
                                val opened =
                                    try {
                                        // Omit the 1-hour permit's traceId on reusable streams so holt-live
                                        // mints a fresh unique trace_id per utterance on `ready` (holt-live#50).
                                        val resolvedUrl =
                                            buildDictationStreamUrl(
                                                baseUrl = attemptUrl,
                                                traceId = if (permit.reusable) null else permit.traceId,
                                                allowInsecureLocalhost = config.allowInsecureLocalhost,
                                            )
                                        deps.streamTransport.open(
                                            url = resolvedUrl,
                                            headers = mapOf("Authorization" to "Bearer ${permit.token}"),
                                        )
                                    } catch (cancellation: CancellationException) {
                                        currentCoroutineContext().ensureActive()
                                        settle(
                                            DialAttemptOutcome.TransportFailure(
                                                DictationError(
                                                    code = DictationErrorCode.ConnectionLost,
                                                    reason = cancellation.message,
                                                    isNetworkFailure = true,
                                                ),
                                            ),
                                        )
                                    } catch (error: Throwable) {
                                        settle(
                                            DialAttemptOutcome.TransportFailure(
                                                DictationError(
                                                    code = DictationErrorCode.ConnectionLost,
                                                    reason = error.message,
                                                    isNetworkFailure = true,
                                                ),
                                            ),
                                        )
                                    }
                                wsOpened = true
                                val wsConnectedAt = nowMillis()
                                if (!isResumeAttempt) {
                                    synchronized(stateLock) {
                                        session.wsConnectedAtMs = wsConnectedAt
                                    }
                                }
                                opened
                            }

                        attemptSocket = socket
                        if (!session.attachSocket(socket)) {
                            withContext(NonCancellable) {
                                runCatching {
                                    socket.close(
                                        code = DICTATION_WS_NORMAL_CLOSURE,
                                        reason = session.resolvedCloseReason(),
                                    )
                                }
                            }
                            attemptSocket = null
                            settle(DialAttemptOutcome.Completed)
                        }

                        val resolvedMode = session.startModeDeferred.await()
                        if (!isLiveAttempt(session, attemptId)) {
                            settle(DialAttemptOutcome.Completed)
                        }

                        val (encoder, codecFallback) = resolveAttemptCodec(session, attemptUrl, sampleRateHz)
                        attemptEncoder = encoder
                        attemptCodec = encoder?.codec ?: DictationAudioCodec.Pcm16
                        if (!isLiveAttempt(session, attemptId)) {
                            settle(DialAttemptOutcome.Completed)
                        }
                        val resumePayload =
                            if (isResumeAttempt) {
                                resumePayloadProvider?.invoke()
                                    ?: settle(
                                        DialAttemptOutcome.ResumeRefusedHard(
                                            DictationError(
                                                code = DictationErrorCode.ConnectionLost,
                                                reason = "resume_payload_unavailable",
                                                isNetworkFailure = false,
                                            ),
                                        ),
                                    )
                            } else {
                                null
                            }
                        val startSampleRateHz = encoder?.wireSampleRateHz ?: sampleRateHz
                        val startFrame =
                            buildDictationV2StartFrame(
                                sampleRateHz = startSampleRateHz,
                                mode = resolvedMode,
                                codec = attemptCodec,
                                reusable = permit.reusable,
                                language = if (permit.reusable) session.language else null,
                                context = if (permit.reusable) session.startContext else null,
                                resume = resumePayload,
                            )
                        if (isResumeAttempt) {
                            // Protocol §5.3: once a resume `start` is sent, wait at least 5 s for `ready`
                            // (server may wait up to 3 s for the previous segment to settle + store).
                            val readyWaitMs = maxOf(DICTATION_RESUME_READY_WAIT_MS, resumeReadyWaitMs)
                            val prevTimer =
                                synchronized(stateLock) {
                                    resumeStartSent = true
                                    val prev = session.handshakeTimeoutJob
                                    session.handshakeTimeoutJob = null
                                    prev
                                }
                            prevTimer?.cancel()
                            val targetAttemptJob = coroutineContext[Job]
                            val resumeReadyTimer =
                                this@coroutineScope.launch {
                                    delay(readyWaitMs)
                                    val shouldTimeout =
                                        synchronized(stateLock) {
                                            if (
                                                !session.aborted &&
                                                isLiveLocked(session) &&
                                                !session.transportReady &&
                                                session.activeAttemptId == attemptId
                                            ) {
                                                session.timedOutAttemptId = attemptId
                                                timedOut = true
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                    if (shouldTimeout) {
                                        targetAttemptJob?.cancel(CancellationException("voice_dictation_resume_ready_timeout"))
                                    }
                                }
                            resumeReadyTimerJob = resumeReadyTimer
                            dialTimerJob = resumeReadyTimer
                            synchronized(stateLock) {
                                if (session.aborted || !isLiveLocked(session) || session.transportReady || session.activeAttemptId != attemptId) {
                                    resumeReadyTimer.cancel()
                                } else {
                                    session.handshakeTimeoutJob = resumeReadyTimer
                                }
                            }
                        }
                        val startSent =
                            try {
                                socket.sendText(startFrame)
                            } catch (cancellation: CancellationException) {
                                currentCoroutineContext().ensureActive()
                                settle(
                                    DialAttemptOutcome.TransportFailure(
                                        DictationError(
                                            code = DictationErrorCode.ConnectionLost,
                                            reason = cancellation.message,
                                            isNetworkFailure = true,
                                        ),
                                        wsOpened = wsOpened,
                                    ),
                                )
                            } catch (error: Throwable) {
                                settle(
                                    DialAttemptOutcome.TransportFailure(
                                        DictationError(
                                            code = DictationErrorCode.ConnectionLost,
                                            reason = error.message,
                                            isNetworkFailure = true,
                                        ),
                                        wsOpened = wsOpened,
                                    ),
                                )
                            }
                        if (!startSent) {
                            settle(
                                DialAttemptOutcome.TransportFailure(
                                    DictationError(
                                        code = DictationErrorCode.ConnectionLost,
                                        reason = "Failed to send start frame",
                                        isNetworkFailure = true,
                                    ),
                                    wsOpened = wsOpened,
                                ),
                            )
                        }
                        if (permit.reusable && !isResumeAttempt) {
                            session.reusableScopeKey?.let { rScope ->
                                deps.reusablePool?.scheduleWarmRefill(
                                    scopeKey = rScope,
                                    streamTransport = deps.streamTransport,
                                )
                            }
                        }
                        synchronized(stateLock) {
                            session.metrics.audioCodec = attemptCodec
                            session.metrics.codecFallback = codecFallback
                        }

                        if (!isLiveAttempt(session, attemptId)) {
                            settle(DialAttemptOutcome.Completed)
                        }

                        val senderEncoder = encoder
                        val sender =
                            scope.launch {
                                attemptReadySignal.await()
                                var drained = true
                                for (chunk in attemptAudioChannel) {
                                    if (!isLiveAttempt(session, attemptId)) {
                                        drained = false
                                        break
                                    }
                                    val payloads =
                                        if (senderEncoder == null) {
                                            listOf(chunk.bytes)
                                        } else {
                                            runEncoder(session, senderEncoder) { it.encode(chunk.bytes) }
                                        }
                                    if (payloads == null || !sendAudioPayloads(session, socket, payloads)) {
                                        drained = false
                                        break
                                    }
                                    synchronized(stateLock) {
                                        session.metrics.pcmAudioBytes += chunk.bytes.size.toLong()
                                        if (chunk.preReady) {
                                            session.metrics.preReadyChunksSent += 1
                                        }
                                    }
                                }
                                if (drained && senderEncoder != null && isLiveAttempt(session, attemptId)) {
                                    val tail = runEncoder(session, senderEncoder) { it.flush() }
                                    if (tail != null) {
                                        sendAudioPayloads(session, socket, tail)
                                    }
                                }
                            }
                        if (senderEncoder != null) {
                            attemptEncoder = null
                            sender.invokeOnCompletion { runCatching { senderEncoder.release() } }
                        }
                        val continueAfterSenderAttach =
                            synchronized(stateLock) {
                                if (session.aborted || !isLiveLocked(session) || session.activeAttemptId != attemptId) {
                                    sender.cancel()
                                    false
                                } else {
                                    session.senderJob = sender
                                    true
                                }
                            }
                        if (!continueAfterSenderAttach) {
                            settle(DialAttemptOutcome.Completed)
                        }
                        attemptSenderJob = sender

                        socket.events.collect { event ->
                            if (!isLiveAttempt(session, attemptId)) {
                                settle(DialAttemptOutcome.Completed)
                            }
                            when (event) {
                                is DictationSocketEvent.Binary -> Unit
                                is DictationSocketEvent.Text -> {
                                    val frame = parseDictationV2ServerFrame(event.text) ?: return@collect
                                    when (frame) {
                                        is DictationV2ServerFrame.Ready -> {
                                            val readyAccepted = handleServerFrame(session, frame, attemptId = attemptId)
                                            if (readyAccepted) {
                                                val timerToCancel =
                                                    synchronized(stateLock) {
                                                        val current = session.handshakeTimeoutJob
                                                        if (current === dialTimerJob) {
                                                            session.handshakeTimeoutJob = null
                                                        }
                                                        current
                                                    }
                                                timerToCancel?.cancel()
                                            } else if (synchronized(stateLock) { session.timedOutAttemptId == attemptId }) {
                                                settle(
                                                    DialAttemptOutcome.TransportFailure(
                                                        DictationError(
                                                            code = DictationErrorCode.ConnectionLost,
                                                            reason = "Timed out waiting for voice dictation ready",
                                                            isNetworkFailure = true,
                                                        ),
                                                        wsOpened = wsOpened,
                                                    ),
                                                )
                                            }
                                        }
                                        is DictationV2ServerFrame.Text -> handleServerFrame(session, frame, attemptId = attemptId)
                                        DictationV2ServerFrame.Done -> {
                                            sawTerminalFrame = true
                                            emitKeptSnapshotOnEmptyResumedDoneIfNeeded(session, attemptId)
                                            completeSession(session, closeReason = DICTATION_CLOSE_REASON_DONE)
                                            settle(DialAttemptOutcome.Completed)
                                        }
                                        is DictationV2ServerFrame.Error -> {
                                            sawTerminalFrame = true
                                            val (wasReady, isCurrentlyReconnecting, hasResumeRing) =
                                                synchronized(stateLock) {
                                                    Triple(session.transportReady, session.reconnecting, session.resumeRing != null)
                                                }
                                            val err = DictationError.fromStreamError(code = frame.code, message = frame.message)
                                            if (isResumeAttempt && isCurrentlyReconnecting && !wasReady) {
                                                val verdict = classifyDictationResumeError(frame.code.wireCode, frame.why)
                                                if (verdict == DictationResumeErrorVerdict.Hard) {
                                                    settle(DialAttemptOutcome.ResumeRefusedHard(err))
                                                } else {
                                                    settle(DialAttemptOutcome.ResumeRefusedRetryable(err))
                                                }
                                            }
                                            if (
                                                !isResumeAttempt &&
                                                attemptCodec == DictationAudioCodec.Opus &&
                                                frame.code == DictationV2ErrorCode.ProtocolError &&
                                                !wasReady
                                            ) {
                                                // D4 + D2: only pre-ready protocol_error marks the origin Opus-unsupported
                                                // (10 min TTL, D5) and redials PCM16 with a fresh permit. Post-ready
                                                // protocol_error fails closed without poisoning future Opus sessions.
                                                attemptOrigin?.let(deps.opusCapabilityCache::recordRefused)
                                                synchronized(stateLock) {
                                                    session.codecLockedPcm = true
                                                }
                                                runCatching {
                                                    deps.logger.log(
                                                        "voice_dictation_codec_fallback",
                                                        linkedMapOf("reason" to DictationCodecFallbackReason.StartRefused.wire),
                                                    )
                                                }
                                                settle(DialAttemptOutcome.RetryWithPcm)
                                            }
                                            if (hasResumeRing && wasReady) {
                                                val verdict = classifyDictationResumeError(frame.code.wireCode, frame.why)
                                                if (verdict == DictationResumeErrorVerdict.Hard) {
                                                    synchronized(stateLock) {
                                                        session.hardErrorAfterReady = true
                                                        session.metrics.resumeOutcome = DictationResumeOutcome.HardError
                                                    }
                                                    settle(DialAttemptOutcome.TerminalError(err))
                                                } else {
                                                    settle(DialAttemptOutcome.TransportFailure(err, wsOpened = wsOpened))
                                                }
                                            }
                                            // D6: recoverable upstream errors (unavailable, upstream_failed,
                                            // unknown/null code) can switch to fallbackUrl pre-ready and hand off
                                            // to HTTP fallback post-ready (recording or draining) instead of
                                            // dropping the recording.
                                            if (isRecoverableWsError(err.code)) {
                                                settle(DialAttemptOutcome.TransportFailure(err, wsOpened = wsOpened))
                                            }
                                            settle(DialAttemptOutcome.TerminalError(err))
                                        }
                                    }
                                }
                                is DictationSocketEvent.Closed -> {
                                    var droppedWhileDraining = false
                                    var shouldFallbackOpusToPcm = false
                                    val shouldFail =
                                        synchronized(stateLock) {
                                            if (session.aborted || !isLiveLocked(session) || session.activeAttemptId != attemptId) {
                                                return@collect
                                            }
                                            val unexpected = event.unexpected ?: !(session.connectionClosed || sawTerminalFrame)
                                            if (
                                                unexpected &&
                                                !isResumeAttempt &&
                                                !session.transportReady &&
                                                event.code == DICTATION_WS_CLOSE_PROTOCOL_ERROR &&
                                                attemptCodec == DictationAudioCodec.Opus &&
                                                !session.codecLockedPcm
                                            ) {
                                                session.codecLockedPcm = true
                                                shouldFallbackOpusToPcm = true
                                            }
                                            droppedWhileDraining =
                                                backgroundSession === session && unexpected && session.transportReady
                                            when {
                                                activeSession === session -> unexpected
                                                backgroundSession === session -> unexpected && !session.transportReady
                                                else -> false
                                            }
                                        }
                                    if (shouldFallbackOpusToPcm) {
                                        // D3 + D2: pre-ready WS close 4003 after sending codec="opus" caches origin
                                        // Opus-unsupported and redials in PCM16 with a fresh WS permit.
                                        attemptOrigin?.let(deps.opusCapabilityCache::recordRefused)
                                        runCatching {
                                            deps.logger.log(
                                                "voice_dictation_codec_fallback",
                                                linkedMapOf("reason" to DictationCodecFallbackReason.StartRefused.wire),
                                            )
                                        }
                                        settle(DialAttemptOutcome.RetryWithPcm)
                                    }
                                    if (droppedWhileDraining && enterHttpFallback(session, DictationFallbackReason.MidStreamDrop)) {
                                        settle(DialAttemptOutcome.Completed)
                                    }
                                    if (shouldFail) {
                                        settle(
                                            DialAttemptOutcome.TransportFailure(
                                                DictationError(
                                                    code = DictationErrorCode.ConnectionLost,
                                                    reason = event.causeMessage,
                                                    isNetworkFailure = true,
                                                ),
                                                wsOpened = wsOpened,
                                            ),
                                        )
                                    }
                                    completeSession(session, closeReason = DICTATION_CLOSE_REASON_DONE)
                                    settle(DialAttemptOutcome.Completed)
                                }
                            }
                        }
                    } catch (settled: AttemptSettledCancellation) {
                        attemptOutcome = settled.outcome
                    }
                }

            val timerJob =
                launch {
                    delay(dialTimeoutMs)
                    val shouldTimeout =
                        synchronized(stateLock) {
                            if (
                                !resumeStartSent &&
                                !session.aborted &&
                                isLiveLocked(session) &&
                                !session.transportReady &&
                                session.activeAttemptId == attemptId
                            ) {
                                session.timedOutAttemptId = attemptId
                                timedOut = true
                                true
                            } else {
                                false
                            }
                        }
                    if (shouldTimeout) {
                        attemptJob.cancel(CancellationException("voice_dictation_dial_timeout"))
                    }
                }
            synchronized(stateLock) {
                if (
                    resumeStartSent ||
                    session.aborted ||
                    !isLiveLocked(session) ||
                    session.transportReady ||
                    session.activeAttemptId != attemptId
                ) {
                    timerJob.cancel()
                } else {
                    dialTimerJob = timerJob
                    session.handshakeTimeoutJob = timerJob
                }
            }

            try {
                attemptJob.join()
            } finally {
                timerJob.cancel()
                resumeReadyTimerJob?.cancel()
                synchronized(stateLock) {
                    if (session.handshakeTimeoutJob === timerJob || session.handshakeTimeoutJob === resumeReadyTimerJob) {
                        session.handshakeTimeoutJob = null
                    }
                }
                attemptEncoder?.let { unused ->
                    attemptEncoder = null
                    runCatching { unused.release() }
                }
            }

            val didTimeOut = synchronized(stateLock) { timedOut }
            val stillLiveAttempt = isLiveAttempt(session, attemptId)
            val resolvedOutcome =
                attemptOutcome
                    ?: when {
                        didTimeOut ->
                            DialAttemptOutcome.TransportFailure(
                                DictationError(
                                    code = DictationErrorCode.ConnectionLost,
                                    reason = "Timed out waiting for voice dictation ready",
                                    isNetworkFailure = true,
                                ),
                                wsOpened = wsOpened,
                            )
                        stillLiveAttempt ->
                            DialAttemptOutcome.TransportFailure(
                                DictationError(
                                    code = DictationErrorCode.ConnectionLost,
                                    reason = "Voice dictation stream ended unexpectedly",
                                    isNetworkFailure = true,
                                ),
                                wsOpened = wsOpened,
                            )
                        else -> DialAttemptOutcome.Completed
                    }

            if (resolvedOutcome !is DialAttemptOutcome.Completed) {
                attemptSenderJob?.let { sender ->
                    sender.cancel()
                    synchronized(stateLock) {
                        if (session.senderJob === sender) {
                            session.senderJob = null
                        }
                    }
                }
                val sock = attemptSocket
                val reachedReady = synchronized(stateLock) { session.transportReady }
                val redial =
                    resolvedOutcome is DialAttemptOutcome.TransportFailure ||
                        resolvedOutcome is DialAttemptOutcome.RetryWithPcm ||
                        resolvedOutcome is DialAttemptOutcome.ResumeRefusedHard ||
                        resolvedOutcome is DialAttemptOutcome.ResumeRefusedRetryable
                if (sock != null && (!reachedReady || isResumeAttempt) && redial) {
                    val detached = synchronized(stateLock) { session.detachSocketLocked(sock) }
                    if (detached) {
                        val silentReason =
                            when {
                                isResumeAttempt -> DICTATION_CLOSE_REASON_RESUME_FAILED
                                resolvedOutcome is DialAttemptOutcome.RetryWithPcm -> DICTATION_CLOSE_REASON_CODEC_FALLBACK
                                canSwitchOnPreReadyFailure -> DICTATION_CLOSE_REASON_FALLBACK
                                didTimeOut -> DICTATION_CLOSE_REASON_CONNECT_TIMEOUT
                                else -> DICTATION_CLOSE_REASON_ERROR
                            }
                        withContext(NonCancellable) {
                            runCatching {
                                sock.close(
                                    code = DICTATION_WS_NORMAL_CLOSURE,
                                    reason = silentReason,
                                )
                            }
                        }
                    }
                }
            }

            resolvedOutcome
        }

    private suspend fun resolveAttemptCodec(
        session: Session,
        attemptUrl: String,
        inputSampleRateHz: Int,
    ): Pair<DictationOpusEncoder?, DictationCodecFallbackReason?> {
        val (wanted, lockedPcm) = synchronized(stateLock) { session.opusWanted to session.codecLockedPcm }
        if (!wanted) return null to null
        if (lockedPcm) return null to DictationCodecFallbackReason.StartRefused
        val factory = deps.opusEncoderFactoryProvider()
        if (factory == null || deps.opusCapabilityCache.encoderFailed()) {
            return null to DictationCodecFallbackReason.EncoderUnavailable
        }
        val origin = dictationStreamOrigin(attemptUrl) ?: return null to DictationCodecFallbackReason.HealthUnknown
        var status = deps.opusCapabilityCache.status(origin)
        if (status == DictationOpusHostStatus.Unknown) {
            val probe = ensureCodecProbe(attemptUrl)
            if (probe != null) {
                withTimeoutOrNull(config.codecProbeWaitMs.coerceAtLeast(0L)) { probe.join() }
            }
            status = deps.opusCapabilityCache.status(origin)
        }
        return when (status) {
            DictationOpusHostStatus.Refused -> null to DictationCodecFallbackReason.StartRefused
            DictationOpusHostStatus.NoOpus -> null to DictationCodecFallbackReason.HealthNoOpus
            DictationOpusHostStatus.Unknown -> null to DictationCodecFallbackReason.HealthUnknown
            DictationOpusHostStatus.Supported -> {
                val encoder =
                    runCatching {
                        val dispatcher = deps.encoderDispatcher
                        if (dispatcher == null) {
                            factory.createOpusEncoder(inputSampleRateHz)
                        } else {
                            withContext(dispatcher + NonCancellable) { factory.createOpusEncoder(inputSampleRateHz) }
                        }
                    }.getOrNull()
                when {
                    encoder == null -> null to DictationCodecFallbackReason.EncoderUnavailable
                    encoder.codec != DictationAudioCodec.Opus ||
                        encoder.wireSampleRateHz !in DICTATION_OPUS_SAMPLE_RATES_HZ -> {
                        runCatching { encoder.release() }
                        null to DictationCodecFallbackReason.EncoderUnavailable
                    }
                    else -> encoder to null
                }
            }
        }
    }

    private fun ensureCodecProbe(streamUrl: String): Job? {
        val transport = healthProbeTransportOrNull() ?: return null
        val origin = dictationStreamOrigin(streamUrl) ?: return null
        val healthUrl = dictationHealthUrlForStreamUrl(streamUrl) ?: return null
        if (deps.opusCapabilityCache.status(origin) != DictationOpusHostStatus.Unknown) return null
        synchronized(stateLock) {
            codecProbeJobs[origin]?.takeIf { it.isActive }?.let { return it }
            val job =
                scope.launch {
                    try {
                        val response = runCatching { transport.get(healthUrl, config.codecHealthTimeoutMs) }.getOrNull()
                        val body = if (response != null && response.status == 200) response.bodyText else null
                        deps.opusCapabilityCache.recordHealth(origin, parseDictationHealthCodecs(body))
                    } finally {
                        synchronized(stateLock) {
                            if (codecProbeJobs[origin] === coroutineContext[Job]) {
                                codecProbeJobs.remove(origin)
                            }
                        }
                    }
                }
            codecProbeJobs[origin] = job
            return job
        }
    }

    private suspend fun runEncoder(
        session: Session,
        encoder: DictationOpusEncoder,
        block: (DictationOpusEncoder) -> List<ByteArray>,
    ): List<ByteArray>? {
        val result =
            try {
                val dispatcher = deps.encoderDispatcher
                if (dispatcher == null) block(encoder) else withContext(dispatcher) { block(encoder) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        if (result == null) {
            deps.opusCapabilityCache.recordEncoderFailure()
            runCatching {
                deps.logger.log("voice_dictation_codec_encoder_failed", linkedMapOf("codec" to encoder.codec.wire))
            }
            failSession(
                session,
                error =
                    DictationError(
                        code = DictationErrorCode.Failed,
                        reason = "Audio encoder failed",
                        isNetworkFailure = false,
                        fromAudioCapture = true,
                    ),
                closeReason = DICTATION_CLOSE_REASON_ERROR,
            )
        }
        return result
    }

    private suspend fun sendAudioPayloads(
        session: Session,
        socket: DictationStreamSocket,
        payloads: List<ByteArray>,
    ): Boolean {
        for (payload in payloads) {
            if (payload.isEmpty()) continue
            if (!socket.sendBinary(payload)) return false
            synchronized(stateLock) {
                session.metrics.wireAudioBytes += payload.size.toLong()
            }
        }
        return true
    }

    private fun isLiveAttempt(session: Session, attemptId: Int): Boolean =
        synchronized(stateLock) {
            !session.aborted && isLiveLocked(session) && session.activeAttemptId == attemptId
        }

    private fun handleServerFrame(
        session: Session,
        frame: DictationV2ServerFrame,
        attemptId: Int = session.activeAttemptId,
    ): Boolean {
        when (frame) {
            is DictationV2ServerFrame.Ready -> {
                var triggerStopSend = false
                var phaseEnteredListening = false
                var resolvedSessionId: String? = null
                var resolvedTraceId: String? = null
                var readySignalToComplete: CompletableDeferred<Unit>? = null
                var resumeBudgetToCancel: Job? = null
                var resumedEvent: DictationEvent.ResumeStateChanged? = null
                val readyAt = nowMillis()
                synchronized(stateLock) {
                    if (
                        session.aborted ||
                        !isLiveLocked(session) ||
                        session.transportReady ||
                        session.activeAttemptId != attemptId ||
                        session.timedOutAttemptId == attemptId
                    ) {
                        return false
                    }
                    if (session.reconnecting) {
                        session.reconnecting = false
                        session.transportReady = true
                        resumeBudgetToCancel = session.resumeBudgetJob
                        session.resumeBudgetJob = null
                        val gapMs = (readyAt - session.dropAtMs).coerceAtLeast(0L)
                        val baseSid =
                            frame.sessionId
                                ?: session.leaseId?.replace(Regex("\\.r\\d{1,2}$"), "")
                                ?: session.sessionId
                        if (frame.lease != null) {
                            session.leaseId = frame.lease
                        } else if (frame.seg != null && baseSid != null) {
                            session.leaseId = "$baseSid.r${frame.seg}"
                        }
                        session.handoffLease = session.leaseId
                        session.handoffToken = frame.rt
                        session.keptPrefix = session.dropKept
                        session.segText = ""
                        session.resumeToken = null
                        session.resumeTokenFinLen = 0
                        val ring = session.resumeRing
                        val sampleRateHz = ring?.sampleRateHz ?: session.audioSource.sampleRateHz
                        val fromByte = dictationResumeMsToByte(session.dropFromMs, sampleRateHz)
                        val replayedMs =
                            if (ring != null) {
                                // Enqueue unconfirmed audio from `fromByte` to `ring.endByte` in order before live audio.
                                var cursor = fromByte.coerceIn(ring.startByte, ring.endByte)
                                val replayBytes = (ring.endByte - cursor).coerceAtLeast(0L)
                                while (cursor < ring.endByte) {
                                    val chunk = ring.read(cursor, DICTATION_RESUME_PUMP_CHUNK_BYTES) ?: break
                                    session.liveAudioChannel.trySend(QueuedAudioChunk(chunk, preReady = false))
                                    cursor += chunk.size.toLong()
                                }
                                session.resumeSentByteOffset = ring.endByte
                                dictationResumeByteToMs(replayBytes, sampleRateHz)
                            } else {
                                0L
                            }
                        if (frame.wmMs != null) {
                            session.resumeTokenWmMs = frame.wmMs
                        }
                        if (frame.rt != null) {
                            acceptResumeTokenLocked(session, rt = frame.rt, wmMs = frame.wmMs, finLen = 0)
                        }
                        session.metrics.resumes += 1
                        session.metrics.resumeReplayedMs += replayedMs
                        session.metrics.resumeGapMsTotal += gapMs
                        session.metrics.resumeGapMsMax = maxOf(session.metrics.resumeGapMsMax, gapMs)
                        session.syncResumePeakLocked()
                        session.metrics.resumeOutcome = DictationResumeOutcome.Resumed
                        if (activeSession === session && stateFlow.value.reconnecting) {
                            stateFlow.value = stateFlow.value.copy(reconnecting = false)
                        }
                        if (session.micFlushed) {
                            session.liveAudioChannel.close()
                            if (backgroundSession === session && !session.stopDispatchStarted) {
                                session.stopDispatchStarted = true
                                triggerStopSend = true
                            }
                        }
                        readySignalToComplete = session.readyReceived
                        resumedEvent =
                            DictationEvent.ResumeStateChanged(
                                key = session.key,
                                state = DictationResumeState.Resumed,
                                attempt = session.dropAttempt.coerceAtLeast(1),
                                gapMs = gapMs,
                                replayedMs = replayedMs,
                            )
                    } else {
                        session.transportReady = true
                        session.wasEverReady = true
                        frame.sessionId?.let { session.sessionId = it }
                        frame.traceId?.let { session.traceId = it }
                        resolvedSessionId = session.sessionId
                        resolvedTraceId = session.traceId
                        if (session.connectedAtMs == null) {
                            session.connectedAtMs = readyAt
                        }
                        if (session.metrics.connectedAtMs == null) {
                            session.metrics.connectedAtMs = readyAt
                        }
                        val ring = session.resumeRing
                        if (ring != null) {
                            session.leaseId = frame.lease ?: frame.sessionId ?: session.sessionId
                            session.handoffLease = session.leaseId
                            session.handoffToken = null
                            session.resumeSentByteOffset = ring.endByte
                            if (frame.rt == null) {
                                ring.clear(forGood = true)
                            } else {
                                acceptResumeTokenLocked(session, rt = frame.rt, wmMs = frame.wmMs ?: 0L, finLen = 0)
                            }
                        }
                        while (session.preReadyQueue.isNotEmpty()) {
                            session.liveAudioChannel.trySend(
                                QueuedAudioChunk(session.preReadyQueue.removeFirst(), preReady = true),
                            )
                        }
                        if (session.micFlushed) {
                            session.liveAudioChannel.close()
                            if (backgroundSession === session && !session.stopDispatchStarted) {
                                session.stopDispatchStarted = true
                                triggerStopSend = true
                            }
                        }
                        if (activeSession === session && stateFlow.value.phase == DictationPhase.Connecting) {
                            stateFlow.value = stateFlow.value.copy(phase = DictationPhase.Listening)
                            phaseEnteredListening = true
                        }
                        readySignalToComplete = session.readyReceived
                    }
                }
                resumeBudgetToCancel?.cancel()
                readySignalToComplete?.complete(Unit)
                resumedEvent?.let { ev ->
                    emitEvent(ev)
                    if (triggerStopSend) {
                        val stopDispatchJob = scope.launch { sendStopAfterSenderDrains(session) }
                        synchronized(stateLock) {
                            if (session.aborted || backgroundSession !== session) {
                                stopDispatchJob.cancel()
                            } else {
                                session.stopJob = stopDispatchJob
                            }
                        }
                    }
                    return true
                }
                if (phaseEnteredListening) {
                    emitEvent(DictationEvent.Phase(key = session.key, phase = DictationPhase.Listening))
                }
                emitEvent(
                    DictationEvent.Ready(
                        key = session.key,
                        connectedAtMs = readyAt,
                        sessionId = resolvedSessionId,
                        traceId = resolvedTraceId,
                    ),
                )
                if (triggerStopSend) {
                    val stopDispatchJob = scope.launch { sendStopAfterSenderDrains(session) }
                    synchronized(stateLock) {
                        if (session.aborted || backgroundSession !== session) {
                            stopDispatchJob.cancel()
                        } else {
                            session.stopJob = stopDispatchJob
                        }
                    }
                }
                return true
            }

            is DictationV2ServerFrame.Text -> {
                val textAt = nowMillis()
                var deliverTranscript: DictationTranscript? = null
                var firstMetricsToSend: Pair<DictationStreamSocket, String>? = null
                var effectiveText = frame.text
                var effectiveStableLen = frame.stableLen
                synchronized(stateLock) {
                    if (session.aborted || !isLiveLocked(session) || session.activeAttemptId != attemptId) {
                        return false
                    }
                    if (session.resumeRing != null) {
                        if (frame.rt != null) {
                            acceptResumeTokenLocked(
                                session = session,
                                rt = frame.rt,
                                wmMs = frame.wmMs,
                                finLen = frame.finLen ?: 0,
                            )
                        }
                        // Protocol §2/§3: token refresh frame with empty text before segment said anything
                        // is NOT a transcript change; keep showing the last snapshot.
                        if (frame.text.isEmpty() && session.segText.isEmpty()) {
                            return false
                        }
                        session.segText = frame.text
                        val stitched = session.keptPrefix + frame.text
                        val stitchedStable = (session.keptPrefix.length + frame.stableLen).coerceIn(0, stitched.length)
                        if (stitched == session.shownText && stitchedStable == session.shownStableLen && !frame.refined) {
                            return false
                        }
                        session.shownText = stitched
                        session.shownStableLen = stitchedStable
                        effectiveText = stitched
                        effectiveStableLen = stitchedStable
                    }
                    if (effectiveText.isNotBlank()) {
                        session.heardNonZeroAudio = true
                        session.hasNonBlankTranscript = true
                        if (session.firstPartialAtMs == null) {
                            session.firstPartialAtMs = textAt
                        }
                    }
                    session.metrics.recordSnapshot(
                        text = effectiveText,
                        stableLen = effectiveStableLen,
                        refined = frame.refined,
                        timestampMs = textAt,
                        isActiveSession = activeSession === session,
                    )
                    if (session.reusableActive && !session.firstMetricsSent && effectiveText.isNotBlank()) {
                        val sock = session.socket
                        val metricsJson =
                            if (sock != null) {
                                buildReusableMetricsFrameLocked(session, nowMs = textAt, includeFinishing = false)
                            } else {
                                null
                            }
                        if (sock != null && metricsJson != null) {
                            session.firstMetricsSent = true
                            firstMetricsToSend = sock to metricsJson
                        }
                    }
                    if (!session.ignoredFurtherText) {
                        deliverTranscript =
                            DictationTranscript(
                                key = session.key,
                                text = effectiveText,
                                stableLen = effectiveStableLen,
                                refined = frame.refined,
                                source = DictationTranscriptSource.Stream,
                                background = backgroundSession === session,
                            )
                    }
                }
                firstMetricsToSend?.let { (sock, json) ->
                    scope.launch { runCatching { sock.sendText(json) } }
                }
                val transcript = deliverTranscript ?: return false
                // NEVER hold stateLock while invoking TranscriptSink (Tenny decision #5).
                val applied = session.sink.onTranscript(transcript) == DictationApplyResult.Applied
                if (applied) {
                    synchronized(stateLock) {
                        if (!session.aborted && isLiveLocked(session) && session.activeAttemptId == attemptId) {
                            val clampedStable = effectiveStableLen.coerceIn(0, effectiveText.length)
                            session.hasProvisionalText =
                                clampedStable < effectiveText.length && effectiveText.substring(clampedStable).isNotBlank()
                            if (effectiveText != session.lastEffectiveTranscriptText) {
                                session.lastEffectiveTranscriptText = effectiveText
                                session.lastEffectiveTranscriptAtMs = textAt
                            }
                        }
                    }
                }
                return applied
            }

            DictationV2ServerFrame.Done -> {
                completeSession(session, closeReason = DICTATION_CLOSE_REASON_DONE)
                return true
            }

            is DictationV2ServerFrame.Error -> {
                failSession(
                    session,
                    error = DictationError.fromStreamError(code = frame.code, message = frame.message),
                    closeReason = DICTATION_CLOSE_REASON_ERROR,
                )
                return true
            }
        }
    }

    private suspend fun sendStopAfterSenderDrains(session: Session) {
        val sender = synchronized(stateLock) { session.senderJob }
        runCatching { sender?.join() }
        val now = nowMillis()
        var finalMetricsJson: String? = null
        val sock =
            synchronized(stateLock) {
                if (!isLiveLocked(session)) return
                val current = session.socket ?: return
                if (session.reusableActive && !session.finalMetricsSent && session.transportReady) {
                    finalMetricsJson = buildReusableMetricsFrameLocked(session, nowMs = now, includeFinishing = true)
                    if (finalMetricsJson != null) {
                        session.finalMetricsSent = true
                    }
                }
                session.stopFrameSent = true
                current
            }
        finalMetricsJson?.let { json ->
            runCatching { sock.sendText(json) }
        }
        runCatching { sock.sendText(buildDictationV2StopFrame()) }
    }

    private fun buildReusableMetricsFrameLocked(
        session: Session,
        nowMs: Long,
        includeFinishing: Boolean,
    ): String? {
        val timing = session.timingSnapshotLocked()
        val micStartMs = session.metrics.micReadyAtMs?.let { (it - session.startedAtMs).coerceAtLeast(0L) }
        val connectMs = session.metrics.connectedAtMs?.let { (it - session.startedAtMs).coerceAtLeast(0L) }
        val firstPartialMs = session.firstPartialAtMs?.let { (it - session.startedAtMs).coerceAtLeast(0L) }
        val finishingMs =
            if (includeFinishing) {
                session.metrics.stopRequestedAtMs?.let { (nowMs - it).coerceAtLeast(0L) }
            } else {
                null
            }
        return buildDictationV2MetricsFrame(
            DictationClientMetricsPayload(
                clientPermitMs = timing.permitMs,
                clientConnectMs = connectMs,
                clientMicStartMs = micStartMs,
                clientFirstPartialMs = firstPartialMs,
                clientFinishingMs = finishingMs,
            ),
        )
    }

    private fun updateAudioLevel(session: Session, level: Float) {
        val clamped = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
        val updated =
            synchronized(stateLock) {
                if (session.aborted || session.stopping || activeSession !== session) return
                val current = stateFlow.value
                if (current.phase == DictationPhase.Connecting || current.phase == DictationPhase.Listening) {
                    stateFlow.value = current.copy(audioLevel = clamped)
                    true
                } else {
                    false
                }
            }
        if (updated) {
            runCatching { deps.onAudioLevelChanged?.invoke(clamped) }
        }
    }

    private fun isLiveLocked(session: Session): Boolean =
        !session.aborted && (activeSession === session || backgroundSession === session)

    private fun isLive(session: Session): Boolean = synchronized(stateLock) { isLiveLocked(session) }

    private fun isActiveForeground(session: Session): Boolean =
        synchronized(stateLock) { !session.aborted && activeSession === session }

    private fun completeSession(
        session: Session,
        closeReason: String = DICTATION_CLOSE_REASON_DONE,
    ) {
        var summary: DictationSessionSummary? = null
        var timing = DictationSessionTiming()
        var wasActive = false
        var wasBackground = false
        var wasSubmitFlush = false
        var usedFallback = false
        var sessionId: String? = null
        var connectedAtMs: Long? = null
        var firstPartialAtMs: Long? = null
        var captureProfile: DictationCaptureProfile? = null
        var deferTelemetry = false
        var submitFlushDeferred: CompletableDeferred<Boolean>? = null
        val completedAt = nowMillis()
        val termination =
            synchronized(stateLock) {
                if (session.aborted) return
                session.recordCloseReasonLocked(closeReason)
                session.aborted = true
                session.stopFallbackPending = false
                session.syncResumePeakLocked()
                usedFallback = session.usedFallback
                sessionId = session.sessionId
                connectedAtMs = session.connectedAtMs
                firstPartialAtMs = session.firstPartialAtMs
                captureProfile = session.captureProfile
                deferTelemetry = session.deferTelemetry
                when {
                    activeSession === session -> {
                        wasActive = true
                        activeSession = null
                        session.metrics.freezeStop(DictationStopReason.Server, completedAt)
                        summary =
                            session.metrics.buildSummary(
                                stoppedBy = DictationStopReason.Server,
                                finishingMs = 0L,
                                errorCode = null,
                                nowMs = completedAt,
                            )
                        timing = session.timingSnapshotLocked()
                        stateFlow.value =
                            stateFlow.value.copy(
                                phase = DictationPhase.Idle,
                                audioLevel = 0f,
                                error = null,
                                durationWarning = null,
                                reconnecting = false,
                                keptRecordings = stateFlow.value.keptRecordings + 1,
                            )
                    }
                    backgroundSession === session -> {
                        wasBackground = true
                        wasSubmitFlush = session.submitFlush
                        submitFlushDeferred = session.submitFlushDeferred
                        session.submitFlushDeferred = null
                        backgroundSession = null
                        val reason = session.metrics.stoppedBy ?: DictationStopReason.Button
                        val finishingMs = session.metrics.stopRequestedAtMs?.let { (completedAt - it).coerceAtLeast(0L) }
                        summary =
                            session.metrics.buildSummary(
                                stoppedBy = reason,
                                finishingMs = finishingMs,
                                errorCode = null,
                                nowMs = completedAt,
                            )
                        timing = session.timingSnapshotLocked()
                        stateFlow.value =
                            stateFlow.value.copy(
                                hasBackgroundDrain = false,
                                awaitingSubmitFlush = false,
                            )
                    }
                }
                session.emittedSummary = summary
                session.deferredTiming = timing
                session.releaseRetentionLocked()
                val jobs = collectHelperJobsLocked(session)
                session.releaseResumeLocked()
                Triple(jobs, session.runJob, session.socket != null)
            }
        if (wasSubmitFlush) {
            clearFallbackEntries(DictationFallbackResult.DiscardedUserEdited)
        }
        emitEvent(
            DictationEvent.SessionCompleted(
                key = session.key,
                wasActive = wasActive,
                wasBackground = wasBackground,
                usedFallback = usedFallback,
                sessionId = sessionId,
                connectedAtMs = connectedAtMs,
                firstPartialAtMs = firstPartialAtMs,
                handedOffToFallback = deferTelemetry,
                captureProfile = captureProfile,
            ),
        )
        if (!deferTelemetry) {
            emitSessionTelemetrySafely(session.key, session.scopeKey, summary, timing)
        }
        submitFlushDeferred?.complete(true)
        val (helperJobs, runJob, hasSocket) = termination
        session.liveAudioChannel.close()
        helperJobs.forEach { it.cancel() }
        if (!hasSocket) {
            runJob?.cancel()
        }
        scheduleCleanup(
            session = session,
            runJob = runJob,
            cancelRunJobAfterClose = hasSocket,
            trackRecorderCleanup = !session.recorderReleased.isCompleted,
        )
    }

    private fun failSession(
        session: Session,
        error: DictationError,
        closeReason: String = DICTATION_CLOSE_REASON_ERROR,
    ) {
        var summary: DictationSessionSummary? = null
        var timing = DictationSessionTiming()
        var surfaceBanner = false
        var fromBackground = false
        var wasSubmitFlush = false
        var hasBackgroundDrain = false
        var usedFallback = false
        var captureProfile: DictationCaptureProfile? = null
        var submitFlushDeferred: CompletableDeferred<Boolean>? = null
        val failedAt = nowMillis()
        val termination =
            synchronized(stateLock) {
                if (session.aborted) return
                usedFallback = session.usedFallback
                captureProfile = session.captureProfile
                session.recordCloseReasonLocked(closeReason)
                session.aborted = true
                session.stopFallbackPending = false
                session.syncResumePeakLocked()
                val wasActive = activeSession === session
                val wasBackground = backgroundSession === session
                val wasReady = session.transportReady || session.wasEverReady
                if (wasActive) {
                    activeSession = null
                    session.metrics.freezeStop(DictationStopReason.Error, failedAt)
                    summary =
                        session.metrics.buildSummary(
                            stoppedBy = DictationStopReason.Error,
                            finishingMs = null,
                            errorCode = dictationSessionErrorCode(error),
                            nowMs = failedAt,
                        )
                    timing = session.timingSnapshotLocked()
                    surfaceBanner = true
                    hasBackgroundDrain = stateFlow.value.hasBackgroundDrain
                    stateFlow.value =
                        stateFlow.value.copy(
                            phase = DictationPhase.Idle,
                            audioLevel = 0f,
                            durationWarning = null,
                            reconnecting = false,
                            error = error,
                        )
                } else if (wasBackground) {
                    fromBackground = true
                    wasSubmitFlush = session.submitFlush
                    submitFlushDeferred = session.submitFlushDeferred
                    session.submitFlushDeferred = null
                    backgroundSession = null
                    summary =
                        if (!wasReady && !wasSubmitFlush) {
                            session.metrics.buildSummary(
                                stoppedBy = DictationStopReason.Error,
                                finishingMs = null,
                                errorCode = dictationSessionErrorCode(error),
                                nowMs = failedAt,
                            )
                        } else {
                            val reason = session.metrics.stoppedBy ?: if (wasSubmitFlush) DictationStopReason.Submit else DictationStopReason.Button
                            val finishingMs = session.metrics.stopRequestedAtMs?.let { (failedAt - it).coerceAtLeast(0L) }
                            session.metrics.buildSummary(
                                stoppedBy = reason,
                                finishingMs = finishingMs,
                                errorCode = null,
                                nowMs = failedAt,
                            )
                        }
                    timing = session.timingSnapshotLocked()
                    surfaceBanner = !wasSubmitFlush && !wasReady && activeSession == null
                    hasBackgroundDrain = false
                    stateFlow.value =
                        stateFlow.value.copy(
                            hasBackgroundDrain = false,
                            awaitingSubmitFlush = false,
                            error = if (surfaceBanner) error else stateFlow.value.error,
                        )
                }
                session.releaseRetentionLocked()
                val jobs = collectHelperJobsLocked(session)
                session.releaseResumeLocked()
                Triple(jobs, session.runJob, session.socket != null)
            }
        if (wasSubmitFlush) {
            clearFallbackEntries(DictationFallbackResult.DiscardedUserEdited)
        }
        emitEvent(
            DictationEvent.Failed(
                key = session.key,
                error = error,
                surface = surfaceBanner,
                fromBackground = fromBackground,
                fromFallback = false,
                hasBackgroundDrain = hasBackgroundDrain,
                usedFallback = usedFallback,
                captureProfile = captureProfile,
            ),
        )
        emitSessionTelemetrySafely(session.key, session.scopeKey, summary, timing)
        submitFlushDeferred?.complete(true)
        val (helperJobs, runJob, hasSocket) = termination
        session.liveAudioChannel.close()
        helperJobs.forEach { it.cancel() }
        if (!hasSocket) {
            runJob?.cancel()
        }
        scheduleCleanup(
            session = session,
            runJob = runJob,
            cancelRunJobAfterClose = hasSocket,
            trackRecorderCleanup = !session.recorderReleased.isCompleted,
        )
    }

    private fun abortAllSessionsLocked(
        resetState: Boolean,
        closeReason: String = DICTATION_CLOSE_REASON_USER_CANCEL,
        activeStopReason: DictationStopReason = DictationStopReason.Reset,
        submitFlushResult: Boolean = false,
    ): Job? {
        val sessionsToClean = mutableListOf<Triple<Session, Job?, Boolean>>()
        val helperJobsToCancel = mutableListOf<Job>()
        val immediateRunJobsToCancel = mutableListOf<Job>()
        val telemetryToEmit = mutableListOf<Triple<Session, DictationSessionSummary, DictationSessionTiming>>()
        val abortedSessions = mutableListOf<Triple<DictationSessionKey, Boolean, DictationCaptureProfile?>>()
        var existingRecorderCleanup: Job? = null
        var fallbackEvent: DictationEvent.FallbackChanged? = null
        var bgSubmitFlushDeferred: CompletableDeferred<Boolean>? = null

        synchronized(stateLock) {
            val abortAt = if (activeSession != null || backgroundSession != null) nowMillis() else 0L
            val active = activeSession
            if (active != null) {
                if (!active.aborted) {
                    markFallbackAbortedLocked(active, closeReason)
                    if (active.reconnecting) {
                        active.metrics.resumeOutcome = DictationResumeOutcome.UserStopped
                    }
                    active.syncResumePeakLocked()
                    active.metrics.freezeStop(activeStopReason, abortAt)
                    active.metrics.buildSummary(
                        stoppedBy = activeStopReason,
                        finishingMs = null,
                        errorCode = null,
                        nowMs = abortAt,
                    )?.let { summary ->
                        telemetryToEmit += Triple(active, summary, active.timingSnapshotLocked())
                    }
                    abortedSessions += Triple(active.key, active.usedFallback, active.captureProfile)
                }
                active.recordCloseReasonLocked(closeReason)
                active.aborted = true
                active.stopFallbackPending = false
                active.releaseRetentionLocked()
                activeSession = null
                helperJobsToCancel += collectHelperJobsLocked(active)
                active.releaseResumeLocked()
                val hasSocket = active.socket != null
                if (!hasSocket) {
                    active.runJob?.let { immediateRunJobsToCancel += it }
                }
                sessionsToClean += Triple(active, active.runJob, hasSocket)
            }
            val bg = backgroundSession
            if (bg != null) {
                if (!bg.aborted) {
                    markFallbackAbortedLocked(bg, closeReason)
                    val bgReason = bg.metrics.stoppedBy ?: DictationStopReason.Button
                    val bgFinishingMs = bg.metrics.stopRequestedAtMs?.let { (abortAt - it).coerceAtLeast(0L) }
                    bg.metrics.buildSummary(
                        stoppedBy = bgReason,
                        finishingMs = bgFinishingMs,
                        errorCode = null,
                        nowMs = abortAt,
                    )?.let { summary ->
                        telemetryToEmit += Triple(bg, summary, bg.timingSnapshotLocked())
                    }
                    abortedSessions += Triple(bg.key, bg.usedFallback, bg.captureProfile)
                }
                bg.recordCloseReasonLocked(closeReason)
                bg.aborted = true
                bg.stopFallbackPending = false
                bg.releaseRetentionLocked()
                bgSubmitFlushDeferred = bg.submitFlushDeferred
                bg.submitFlushDeferred = null
                backgroundSession = null
                helperJobsToCancel += collectHelperJobsLocked(bg)
                val hasSocket = bg.socket != null
                if (!hasSocket) {
                    bg.runJob?.let { immediateRunJobsToCancel += it }
                }
                sessionsToClean += Triple(bg, bg.runJob, hasSocket)
            }

            if (resetState) {
                stateFlow.value =
                    stateFlow.value.copy(
                        phase = DictationPhase.Idle,
                        audioLevel = 0f,
                        error = null,
                        durationWarning = null,
                        reconnecting = false,
                        hasBackgroundDrain = false,
                        awaitingSubmitFlush = false,
                    )
            } else if (stateFlow.value.hasBackgroundDrain || stateFlow.value.awaitingSubmitFlush || stateFlow.value.reconnecting) {
                stateFlow.value =
                    stateFlow.value.copy(
                        reconnecting = false,
                        hasBackgroundDrain = false,
                        awaitingSubmitFlush = false,
                    )
            }
            fallbackEvent = publishFallbackUiLocked(abortedSessions.firstOrNull()?.first ?: DictationSessionKey.None)
            existingRecorderCleanup = pendingRecorderCleanupJob
        }

        fallbackEvent?.let(::emitEvent)
        abortedSessions.forEach { (key, usedFallback, captureProfile) ->
            emitEvent(
                DictationEvent.SessionAborted(
                    key = key,
                    closeReason = closeReason,
                    usedFallback = usedFallback,
                    captureProfile = captureProfile,
                ),
            )
        }
        telemetryToEmit.forEach { (session, summary, timing) ->
            emitSessionTelemetrySafely(session.key, session.scopeKey, summary, timing)
        }
        bgSubmitFlushDeferred?.complete(submitFlushResult)
        if (sessionsToClean.isEmpty()) {
            return existingRecorderCleanup
        }
        sessionsToClean.forEach { (session, _, _) -> session.liveAudioChannel.close() }
        helperJobsToCancel.forEach { it.cancel() }
        immediateRunJobsToCancel.forEach { it.cancel() }

        var lastRecorderCleanup: Job? = existingRecorderCleanup
        sessionsToClean.forEach { (session, runJob, hasSocket) ->
            val needsRecorderWait = !session.recorderReleased.isCompleted
            val cleanup =
                scheduleCleanup(
                    session = session,
                    runJob = runJob,
                    cancelRunJobAfterClose = hasSocket,
                    trackRecorderCleanup = needsRecorderWait,
                )
            if (needsRecorderWait) {
                lastRecorderCleanup = cleanup
            }
        }
        return lastRecorderCleanup
    }

    private suspend fun mintFreshWsPermitOrTerminate(
        session: Session,
        purpose: DictationPermitPurpose,
    ): DictationPermit? {
        val result = requestPermitSafely(session, purpose = purpose)
        if (!isLive(session)) return null
        val freshPermit =
            when (result) {
                is DictationPermitResult.Issued -> result.permit
                is DictationPermitResult.Refused -> {
                    if (enterHttpFallbackAfterPermitFailure(session, result)) return null
                    failSession(
                        session,
                        error =
                            result.error.copy(
                                fromPermit = true,
                                isNetworkFailure = result.networkFailure,
                                opaqueCause = result.opaqueRefusal ?: result.error.opaqueCause,
                            ),
                    )
                    return null
                }
            }
        var isCurrentDisplaySession = false
        val updated =
            synchronized(stateLock) {
                if (session.aborted || !isLiveLocked(session)) {
                    false
                } else {
                    session.sessionId = freshPermit.sessionId
                    session.traceId = freshPermit.traceId
                    session.streamUrlSource = freshPermit.streamUrlSource
                    session.metrics.streamUrlSource = freshPermit.streamUrlSource
                    isCurrentDisplaySession =
                        activeSession === session || (activeSession == null && backgroundSession === session)
                    true
                }
            }
        if (!updated) return null
        emitEvent(
            DictationEvent.PermitApplied(
                key = session.key,
                permit = freshPermit,
                isCurrentDisplaySession = isCurrentDisplaySession,
            ),
        )
        return freshPermit
    }

    private suspend fun acquireInitialPermitSafely(session: Session): DictationPermitResult {
        val pool = deps.reusablePool
        val rScope = session.reusableScopeKey
        if (pool == null || rScope == null) {
            return requestPermitSafely(session)
        }
        val startedAt = nowMillis()
        val acquired =
            pool.acquireReusablePermit(
                scopeKey = rScope,
                serverScopeKey = session.scopeKey,
                permitProvider = deps.permitProvider,
            )
        return when (acquired) {
            is DictationReusablePermitAcquireResult.Ready -> {
                val finishedAt = nowMillis()
                synchronized(stateLock) {
                    session.reusableActive = true
                    if (acquired.fromCache) {
                        session.permitStartedAtMs = finishedAt
                        session.permitFinishedAtMs = finishedAt
                    } else {
                        session.permitStartedAtMs = startedAt
                        session.permitFinishedAtMs = finishedAt
                    }
                }
                DictationPermitResult.Issued(permit = acquired.permit)
            }
            is DictationReusablePermitAcquireResult.FallbackToSingleUse -> {
                synchronized(stateLock) {
                    session.reusableActive = false
                }
                requestPermitSafely(session)
            }
            is DictationReusablePermitAcquireResult.Refused -> {
                val finishedAt = nowMillis()
                synchronized(stateLock) {
                    session.reusableActive = false
                    if (session.permitStartedAtMs == null) session.permitStartedAtMs = startedAt
                    if (session.permitFinishedAtMs == null) session.permitFinishedAtMs = finishedAt
                }
                acquired.result
            }
        }
    }

    private suspend fun requestPermitSafely(
        session: Session,
        purpose: DictationPermitPurpose = DictationPermitPurpose.Initial,
        resumeToken: String? = null,
    ): DictationPermitResult {
        val startedAt = nowMillis()
        synchronized(stateLock) {
            if (session.permitStartedAtMs == null) {
                session.permitStartedAtMs = startedAt
            }
        }
        val result =
            try {
                deps.permitProvider.requestPermit(
                    DictationPermitRequest(
                        mode = DictationPermitMode.Ws,
                        purpose = purpose,
                        scopeKey = session.scopeKey,
                        language = session.language,
                        supersedesSessionId = null,
                        sessionTag = session.sessionTag,
                        resumeToken = resumeToken,
                    ),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                DictationPermitResult.Refused(
                    error =
                        DictationError(
                            code = DictationErrorCode.Failed,
                            reason = sanitizeDictationResumeSecrets(error.message),
                            isNetworkFailure = true,
                            fromPermit = true,
                        ),
                    networkFailure = true,
                )
            }
        val finishedAt = nowMillis()
        synchronized(stateLock) {
            if (session.permitFinishedAtMs == null) {
                session.permitFinishedAtMs = finishedAt
            }
            if (result is DictationPermitResult.Issued && result.usedCallerContextFallback) {
                session.callerContextFallback = true
            }
        }
        return result
    }

    /**
     * Idle/composer prewarm (#wg-live:#62 Phase 1): warms platform Opus encoder discovery off the
     * hot path and, when a previously observed stream URL is supplied, populates the `/health`
     * codec cache and warms the HTTP/TLS connection pool without minting a permit or dialing a WS.
     */
    fun prewarm(streamUrl: String? = null) {
        val factory = runCatching { deps.opusEncoderFactoryProvider() }.getOrNull()
        if (factory != null && !deps.opusCapabilityCache.encoderFailed()) {
            val dispatcher = deps.encoderDispatcher
            scope.launch {
                runCatching {
                    if (dispatcher == null) {
                        factory.prewarm()
                    } else {
                        withContext(dispatcher) { factory.prewarm() }
                    }
                }
            }
        }
        val url = streamUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (isValidDictationStreamUrl(url, allowInsecureLocalhost = config.allowInsecureLocalhost)) {
            ensureCodecProbe(url)
        }
    }

    /**
     * Dictation v3 reusable prewarm (#wg-live:#62 Phase 2): warms Opus encoder discovery and mints /
     * opens a standby warm WebSocket in [DictationDeps.reusablePool] for `(reusableScopeKey, serverScopeKey)`.
     * Never throws; returns `true` when ready.
     */
    suspend fun prewarmReusable(
        reusableScopeKey: String,
        serverScopeKey: String,
        openWarmStream: Boolean = true,
    ): Boolean {
        prewarm(streamUrl = null)
        val pool = deps.reusablePool ?: return false
        val ready =
            pool.prewarm(
                scopeKey = reusableScopeKey,
                serverScopeKey = serverScopeKey,
                permitProvider = deps.permitProvider,
                streamTransport = deps.streamTransport,
                openWarmStream = openWarmStream,
            )
        if (ready) {
            pool.peekCachedPermit(reusableScopeKey)?.url?.let { url ->
                if (isValidDictationStreamUrl(url, allowInsecureLocalhost = config.allowInsecureLocalhost)) {
                    ensureCodecProbe(url)
                }
            }
        }
        return ready
    }

    private fun emitImmediateStartFailureTelemetry(
        scopeKey: String,
        mode: DictationSessionMode,
        startedAtMs: Long,
        errorCode: DictationSessionErrorCode,
    ) {
        val seq =
            synchronized(stateLock) {
                nextSessionId += 1L
                runCatching { deps.nextSessionSeq?.invoke() }
                    .getOrNull()
                    ?.takeIf { it > 0 }
                    ?: nextSessionId.toInt().coerceAtLeast(1)
            }
        val preloaded = runCatching { deps.isEnginePreloaded() }.getOrDefault(false)
        val micWarmed = runCatching { deps.isMicWarmed() }.getOrNull()
        val metrics = DictationSessionMetrics(mode = mode, startedAtMs = startedAtMs)
        metrics.freezeStop(stoppedBy = DictationStopReason.Error, stopAtMs = startedAtMs)
        val summary =
            metrics.buildSummary(
                stoppedBy = DictationStopReason.Error,
                finishingMs = null,
                errorCode = errorCode,
                nowMs = startedAtMs,
            )
        emitSessionTelemetrySafely(
            key = DictationSessionKey.None,
            scopeKey = scopeKey,
            summary = summary,
            timing =
                DictationSessionTiming(
                    sessionSeq = seq,
                    enginePreloaded = preloaded,
                    micWarmed = micWarmed,
                ),
        )
    }

    private fun emitSessionTelemetrySafely(
        key: DictationSessionKey,
        scopeKey: String,
        summary: DictationSessionSummary?,
        timing: DictationSessionTiming = DictationSessionTiming(),
    ) {
        if (summary == null) return
        val resolvedPermitMs = summary.permitMs ?: timing.permitMs
        val resolvedConnectMode =
            summary.connectMode ?: when {
                timing.parallelPermit -> "parallel"
                resolvedPermitMs != null -> "serial"
                else -> null
            }
        val enrichedSummary =
            summary.copy(
                permitMs = resolvedPermitMs,
                wsConnectMs = summary.wsConnectMs ?: timing.wsConnectMs,
                readyWaitMs = summary.readyWaitMs ?: timing.readyWaitMs,
                sessionSeq = summary.sessionSeq ?: timing.sessionSeq,
                enginePreloaded = summary.enginePreloaded ?: timing.enginePreloaded,
                micWarmed = summary.micWarmed ?: timing.micWarmed,
                micPermissionState = summary.micPermissionState ?: timing.micPermissionState,
                captureProfile = summary.captureProfile ?: timing.captureProfile,
                connectMode = resolvedConnectMode,
            )
        runCatching {
            deps.logger.log(
                "voice_dictation_session_timing",
                formatDictationSessionTimingLogFields(summary = enrichedSummary, timing = timing),
            )
        }
        emitEvent(
            DictationEvent.SessionFinished(
                key = key,
                scopeKey = scopeKey,
                summary = enrichedSummary,
                timing = timing,
            ),
        )
    }

    private fun collectHelperJobsLocked(session: Session): List<Job> =
        listOfNotNull(
            session.drainTimeoutJob,
            session.stopJob,
            session.senderJob,
            session.handshakeTimeoutJob,
            session.durationWarningJob,
            session.audioStallWatchdogJob,
            session.resumeBudgetJob,
            session.resumeLoopJob,
        )

    // ---- Mid-stream WebSocket disconnect-resume (`#wg-live:#85`, `@holtjs/live@0.7.1`) ----

    private fun initStreamResumeLocked(
        session: Session,
        policy: DictationClientPolicy,
        sampleRateHz: Int,
    ) {
        if (!config.enableStreamResume || !policy.streamResume) return
        if (session.resumeRing != null) return
        val maxBufMs =
            config.resumeMaxBufferMs.coerceIn(
                DICTATION_RESUME_MIN_BUFFER_MS,
                DICTATION_RESUME_MAX_BUFFER_MS,
            )
        val ring = DictationResumeBuffer(maxMs = maxBufMs, sampleRateHz = sampleRateHz)
        for (chunk in session.preReadyQueue) {
            if (!ring.push(chunk)) {
                ring.clear(forGood = true)
                break
            }
        }
        session.resumeRing = ring
        session.metrics.resumeOutcome = DictationResumeOutcome.None
        session.syncResumePeakLocked()
    }

    private fun acceptResumeTokenLocked(
        session: Session,
        rt: String,
        wmMs: Long?,
        finLen: Int,
    ) {
        val ring = session.resumeRing ?: return
        session.resumeToken = rt
        session.handoffToken = rt
        session.handoffLease = session.leaseId
        if (wmMs != null) {
            session.resumeTokenWmMs = wmMs
        }
        session.resumeTokenFinLen = finLen
        if (!ring.overflowed) {
            val keepFromMs = (session.resumeTokenWmMs - DICTATION_RESUME_FROM_OVERLAP_MS).coerceAtLeast(0L)
            val keepFromByte = dictationResumeMsToByte(keepFromMs, ring.sampleRateHz)
            ring.trimTo(minOf(session.resumeSentByteOffset, keepFromByte))
        }
    }

    private fun emitKeptSnapshotOnEmptyResumedDoneIfNeeded(
        session: Session,
        attemptId: Int,
    ) {
        val transcript =
            synchronized(stateLock) {
                if (session.aborted || !isLiveLocked(session) || session.activeAttemptId != attemptId) return
                val ring = session.resumeRing ?: return
                if (ring.overflowed && session.metrics.resumes <= 0) return
                if (
                    session.metrics.resumes > 0 &&
                    session.segText.isEmpty() &&
                    session.shownText != null &&
                    session.shownText != session.keptPrefix
                ) {
                    session.shownText = session.keptPrefix
                    session.shownStableLen = session.keptPrefix.length
                    if (session.ignoredFurtherText) {
                        null
                    } else {
                        DictationTranscript(
                            key = session.key,
                            text = session.keptPrefix,
                            stableLen = session.keptPrefix.length,
                            refined = false,
                            source = DictationTranscriptSource.Stream,
                            background = backgroundSession === session,
                        )
                    }
                } else {
                    null
                }
            }
        if (transcript != null) {
            session.sink.onTranscript(transcript)
        }
    }

    private fun buildResumeStartPayloadLocked(
        session: Session,
        sampleRateHz: Int,
    ): DictationResumeStartPayload? {
        val token = session.resumeToken ?: return null
        val ring = session.resumeRing ?: return null
        if (ring.overflowed) return null
        val fromByte = dictationResumeMsToByte(session.dropFromMs, ring.sampleRateHz)
        if (fromByte < ring.startByte || fromByte > ring.endByte) return null
        val replayMs =
            dictationResumeByteToMs((ring.endByte - fromByte).coerceAtLeast(0L), sampleRateHz)
                .coerceIn(0L, DICTATION_RESUME_TELEMETRY_MAX_MS)
        val gapMs = (nowMillis() - session.dropAtMs).coerceIn(0L, DICTATION_RESUME_TELEMETRY_MAX_MS)
        val priorTail = dictationResumePriorTail(session.dropKept, DICTATION_RESUME_PRIOR_TAIL_MAX_CODE_POINTS)
        return DictationResumeStartPayload(
            rt = token,
            fromMs = session.dropFromMs.coerceIn(0L, DICTATION_RESUME_MAX_FROM_MS),
            replayMs = replayMs,
            gapMs = gapMs,
            attempt = session.dropAttempt.coerceIn(1, DICTATION_RESUME_MAX_ATTEMPT),
            priorChars = session.dropKept.length.coerceIn(0, DICTATION_RESUME_MAX_PRIOR_CHARS),
            priorTail = priorTail,
        )
    }

    private fun isRetryableResumePermitFailure(result: DictationPermitResult.Refused): Boolean {
        if (result.networkFailure) return true
        return when (result.error.code) {
            DictationErrorCode.ConnectionLost,
            DictationErrorCode.Unavailable,
            DictationErrorCode.Timeout,
            -> true
            else -> false
        }
    }

    private suspend fun runStreamResumeLoop(
        session: Session,
        initialPermit: DictationPermit,
        sampleRateHz: Int,
        connectTimeoutMs: Long,
        fallbackAfterMs: Long,
    ): ResumeLoopResult {
        var prevSocketToClose: DictationStreamSocket? = null
        var prevChannelToClose: Channel<QueuedAudioChunk>? = null
        var prevSenderToCancel: Job? = null
        var prevHandshakeToCancel: Job? = null
        val dropAt = nowMillis()
        val eligible =
            synchronized(stateLock) {
                val ring = session.resumeRing
                if (
                    ring == null ||
                    session.aborted ||
                    session.stopping ||
                    session.submitFlush ||
                    !session.transportReady ||
                    session.reconnecting ||
                    session.hardErrorAfterReady ||
                    !isLiveLocked(session)
                ) {
                    false
                } else if (ring.overflowed) {
                    if (session.resumeToken != null) {
                        session.metrics.resumeOutcome = DictationResumeOutcome.Overflow
                    }
                    false
                } else if (session.resumeToken == null || !session.resolvedPolicy.streamResume) {
                    false
                } else {
                    val fromMs = (session.resumeTokenWmMs - DICTATION_RESUME_FROM_OVERLAP_MS).coerceAtLeast(0L)
                    val fromByte = dictationResumeMsToByte(fromMs, ring.sampleRateHz)
                    if (fromByte < ring.startByte || fromByte > ring.endByte) {
                        false
                    } else {
                        session.reconnecting = true
                        session.transportReady = false
                        session.dropAtMs = dropAt
                        session.dropAttempt = 0
                        session.dropFromMs = fromMs
                        val finLen = session.resumeTokenFinLen.coerceIn(0, session.segText.length)
                        session.dropKept = session.keptPrefix + session.segText.substring(0, finLen)
                        prevSenderToCancel = session.senderJob
                        session.senderJob = null
                        prevHandshakeToCancel = session.handshakeTimeoutJob
                        session.handshakeTimeoutJob = null
                        prevChannelToClose = session.liveAudioChannel
                        session.liveAudioChannel = Channel(Channel.UNLIMITED)
                        session.readyReceived = CompletableDeferred()
                        val oldSock = session.socket
                        if (oldSock != null) {
                            session.detachSocketLocked(oldSock)
                            prevSocketToClose = oldSock
                        }
                        if (activeSession === session) {
                            stateFlow.value = stateFlow.value.copy(reconnecting = true)
                        }
                        true
                    }
                }
            }
        if (!eligible) return ResumeLoopResult.NotEligible

        prevSenderToCancel?.cancel()
        prevHandshakeToCancel?.cancel()
        prevChannelToClose?.close()
        prevSocketToClose?.let { sock ->
            withContext(NonCancellable) {
                runCatching { sock.close(code = DICTATION_WS_NORMAL_CLOSURE, reason = DICTATION_CLOSE_REASON_RESUME) }
            }
        }
        emitEvent(
            DictationEvent.ResumeStateChanged(
                key = session.key,
                state = DictationResumeState.Reconnecting,
                attempt = 1,
                gapMs = 0L,
            ),
        )

        val budgetMs =
            config.resumeBudgetMs.coerceIn(
                DICTATION_RESUME_MIN_BUDGET_MS,
                DICTATION_RESUME_MAX_BUDGET_MS,
            )
        var currentPermit = initialPermit
        var loopResult: ResumeLoopResult? = null
        var giveUpOutcome: DictationResumeOutcome? = null

        coroutineScope {
            val attemptLoopJob =
                launch {
                    try {
                        for (attemptIndex in 0..DICTATION_RESUME_MAX_RETRIES) {
                            val delayMs = dictationResumeBackoffMs(attemptIndex, deps.resumeRandom())
                            if (delayMs > 0L) {
                                delay(delayMs)
                            }
                            val (stillReconnecting, attemptNumber, currentToken) =
                                synchronized(stateLock) {
                                    if (session.aborted || !session.reconnecting || !isLiveLocked(session)) {
                                        Triple(false, 0, null)
                                    } else {
                                        session.dropAttempt += 1
                                        session.metrics.resumeAttempts += 1
                                        Triple(true, session.dropAttempt, session.resumeToken)
                                    }
                                }
                            if (!stillReconnecting) return@launch
                            if (currentToken == null) {
                                giveUpOutcome = DictationResumeOutcome.GaveUpRefused
                                return@launch
                            }
                            if (attemptNumber > 1) {
                                emitEvent(
                                    DictationEvent.ResumeStateChanged(
                                        key = session.key,
                                        state = DictationResumeState.Reconnecting,
                                        attempt = attemptNumber,
                                        gapMs = (nowMillis() - dropAt).coerceAtLeast(0L),
                                    ),
                                )
                            }

                            if (!currentPermit.reusable) {
                                val permitResult =
                                    requestPermitSafely(
                                        session = session,
                                        purpose = DictationPermitPurpose.Resume,
                                        resumeToken = currentToken,
                                    )
                                if (synchronized(stateLock) { session.aborted || !session.reconnecting || !isLiveLocked(session) }) {
                                    return@launch
                                }
                                when (permitResult) {
                                    is DictationPermitResult.Issued -> {
                                        val issued = permitResult.permit
                                        val isCurrentDisplay =
                                            synchronized(stateLock) {
                                                session.resolvedPolicy = issued.policy
                                                activeSession === session || (activeSession == null && backgroundSession === session)
                                            }
                                        emitEvent(
                                            DictationEvent.PermitApplied(
                                                key = session.key,
                                                permit = issued,
                                                isCurrentDisplaySession = isCurrentDisplay,
                                            ),
                                        )
                                        if (
                                            !issued.policy.streamResume ||
                                            !isValidDictationStreamUrl(issued.url, allowInsecureLocalhost = config.allowInsecureLocalhost)
                                        ) {
                                            giveUpOutcome = DictationResumeOutcome.GaveUpRefused
                                            return@launch
                                        }
                                        currentPermit = issued
                                    }
                                    is DictationPermitResult.Refused -> {
                                        if (isRetryableResumePermitFailure(permitResult)) {
                                            continue
                                        }
                                        giveUpOutcome = DictationResumeOutcome.GaveUpRefused
                                        return@launch
                                    }
                                }
                            }

                            val dialResult =
                                runResumeDialWithFallback(
                                    session = session,
                                    permit = currentPermit,
                                    resumeToken = currentToken,
                                    sampleRateHz = sampleRateHz,
                                    connectTimeoutMs = connectTimeoutMs,
                                    fallbackAfterMs = fallbackAfterMs,
                                )
                            currentPermit = dialResult.second
                            when (val attemptOutcome = dialResult.first) {
                                DialAttemptOutcome.Completed -> {
                                    loopResult = ResumeLoopResult.Completed
                                    return@launch
                                }
                                is DialAttemptOutcome.TerminalError -> {
                                    loopResult = ResumeLoopResult.TerminalError(attemptOutcome.error)
                                    return@launch
                                }
                                is DialAttemptOutcome.ResumeRefusedHard -> {
                                    giveUpOutcome = DictationResumeOutcome.GaveUpRefused
                                    return@launch
                                }
                                is DialAttemptOutcome.ResumeRefusedRetryable -> {
                                    continue
                                }
                                is DialAttemptOutcome.TransportFailure -> {
                                    val reachedReadyOnResumed = synchronized(stateLock) { session.transportReady && !session.reconnecting }
                                    if (reachedReadyOnResumed) {
                                        loopResult = ResumeLoopResult.DroppedAgain(currentPermit)
                                        return@launch
                                    }
                                    continue
                                }
                                DialAttemptOutcome.RetryWithPcm -> continue
                            }
                        }
                        giveUpOutcome = DictationResumeOutcome.GaveUpBudget
                    } catch (giveUp: ResumeGiveUpCancellation) {
                        giveUpOutcome = giveUp.outcome
                    }
                }

            val budgetJob =
                launch {
                    delay(budgetMs)
                    val stillReconnecting = synchronized(stateLock) { !session.aborted && session.reconnecting && isLiveLocked(session) }
                    if (stillReconnecting) {
                        attemptLoopJob.cancel(ResumeGiveUpCancellation(DictationResumeOutcome.GaveUpBudget))
                    }
                }

            synchronized(stateLock) {
                if (session.aborted || !session.reconnecting || !isLiveLocked(session)) {
                    budgetJob.cancel()
                    attemptLoopJob.cancel()
                } else {
                    session.resumeBudgetJob = budgetJob
                    session.resumeLoopJob = attemptLoopJob
                }
            }

            try {
                attemptLoopJob.join()
            } finally {
                budgetJob.cancel()
                synchronized(stateLock) {
                    if (session.resumeBudgetJob === budgetJob) session.resumeBudgetJob = null
                    if (session.resumeLoopJob === attemptLoopJob) session.resumeLoopJob = null
                }
            }
        }

        loopResult?.let { return it }

        val finalOutcome = giveUpOutcome ?: return ResumeLoopResult.HandedOff
        var emittedAttempt = 1
        var emittedGapMs = 0L
        val didGiveUp =
            synchronized(stateLock) {
                if (session.aborted || session.stopping || !session.reconnecting || !isLiveLocked(session)) {
                    false
                } else {
                    session.reconnecting = false
                    session.metrics.resumeOutcome = finalOutcome
                    session.syncResumePeakLocked()
                    emittedAttempt = session.dropAttempt.coerceAtLeast(1)
                    emittedGapMs = (nowMillis() - session.dropAtMs).coerceAtLeast(0L)
                    if (activeSession === session && stateFlow.value.reconnecting) {
                        stateFlow.value = stateFlow.value.copy(reconnecting = false)
                    }
                    true
                }
            }
        if (!didGiveUp) {
            return ResumeLoopResult.HandedOff
        }
        emitEvent(
            DictationEvent.ResumeStateChanged(
                key = session.key,
                state = DictationResumeState.GaveUp,
                attempt = emittedAttempt,
                gapMs = emittedGapMs,
            ),
        )
        return ResumeLoopResult.GaveUp(
            error = DictationError(code = DictationErrorCode.ConnectionLost, isNetworkFailure = true),
            isNetworkFailure = true,
        )
    }

    private suspend fun runResumeDialWithFallback(
        session: Session,
        permit: DictationPermit,
        resumeToken: String,
        sampleRateHz: Int,
        connectTimeoutMs: Long,
        fallbackAfterMs: Long,
    ): Pair<DialAttemptOutcome, DictationPermit> {
        var activePermit = permit
        val fallbackUrl =
            activePermit.fallbackUrl?.takeIf {
                isValidDictationStreamUrl(it, allowInsecureLocalhost = config.allowInsecureLocalhost)
            }
        val primaryAttemptId =
            synchronized(stateLock) {
                if (session.aborted || !session.reconnecting || !isLiveLocked(session)) {
                    -1
                } else {
                    session.activeAttemptId += 1
                    session.activeAttemptId
                }
            }
        if (primaryAttemptId < 0) return DialAttemptOutcome.Completed to activePermit

        val primaryDialTimeoutMs = if (fallbackUrl != null) fallbackAfterMs else connectTimeoutMs
        val primaryOutcome =
            runDialAndCollectAttempt(
                session = session,
                attemptId = primaryAttemptId,
                attemptUrl = activePermit.url,
                permit = activePermit,
                sampleRateHz = sampleRateHz,
                dialTimeoutMs = primaryDialTimeoutMs,
                canSwitchOnPreReadyFailure = fallbackUrl != null,
                isResumeAttempt = true,
                resumePayloadProvider = { synchronized(stateLock) { buildResumeStartPayloadLocked(session, sampleRateHz) } },
                resumeReadyWaitMs = maxOf(DICTATION_RESUME_READY_WAIT_MS, connectTimeoutMs),
            )
        if (
            primaryOutcome !is DialAttemptOutcome.TransportFailure ||
            fallbackUrl == null ||
            synchronized(stateLock) { session.transportReady || !session.reconnecting || session.aborted }
        ) {
            return primaryOutcome to activePermit
        }

        // Primary failed before `ready`: try `fallbackUrl` once; if single-use permit was spent on 101 upgrade, mint another.
        var fallbackTargetUrl = fallbackUrl
        if (!activePermit.reusable && primaryOutcome.wsOpened) {
            val freshResult =
                requestPermitSafely(
                    session = session,
                    purpose = DictationPermitPurpose.Resume,
                    resumeToken = resumeToken,
                )
            when (freshResult) {
                is DictationPermitResult.Issued -> {
                    val fresh = freshResult.permit
                    if (!fresh.policy.streamResume) {
                        return DialAttemptOutcome.ResumeRefusedHard(
                            DictationError(code = DictationErrorCode.ConnectionLost, isNetworkFailure = false),
                        ) to activePermit
                    }
                    activePermit = fresh
                    fallbackTargetUrl =
                        fresh.fallbackUrl?.takeIf {
                            isValidDictationStreamUrl(it, allowInsecureLocalhost = config.allowInsecureLocalhost)
                        } ?: fallbackUrl
                }
                is DictationPermitResult.Refused -> {
                    return if (isRetryableResumePermitFailure(freshResult)) {
                        DialAttemptOutcome.ResumeRefusedRetryable(freshResult.error) to activePermit
                    } else {
                        DialAttemptOutcome.ResumeRefusedHard(freshResult.error) to activePermit
                    }
                }
            }
        }

        val fallbackAttemptId =
            synchronized(stateLock) {
                if (session.aborted || !session.reconnecting || !isLiveLocked(session)) {
                    -1
                } else {
                    session.activeAttemptId += 1
                    session.activeAttemptId
                }
            }
        if (fallbackAttemptId < 0) return DialAttemptOutcome.Completed to activePermit

        val fallbackOutcome =
            runDialAndCollectAttempt(
                session = session,
                attemptId = fallbackAttemptId,
                attemptUrl = fallbackTargetUrl,
                permit = activePermit,
                sampleRateHz = sampleRateHz,
                dialTimeoutMs = connectTimeoutMs,
                canSwitchOnPreReadyFailure = false,
                isResumeAttempt = true,
                resumePayloadProvider = { synchronized(stateLock) { buildResumeStartPayloadLocked(session, sampleRateHz) } },
                resumeReadyWaitMs = maxOf(DICTATION_RESUME_READY_WAIT_MS, connectTimeoutMs),
            )
        return fallbackOutcome to activePermit
    }

    private fun scheduleCleanup(
        session: Session,
        runJob: Job?,
        cancelRunJobAfterClose: Boolean,
        trackRecorderCleanup: Boolean,
    ): Job {
        val cleanupBody: suspend CoroutineScope.() -> Unit = {
            withContext(NonCancellable) {
                session.stopRecorderOnce()
                session.closeSocketOnce()
                if (cancelRunJobAfterClose) {
                    runJob?.cancel()
                }
                runCatching { runJob?.join() }
                session.cleanupResources()
            }
        }
        // Start UNDISPATCHED so `withContext(NonCancellable)` is entered synchronously before
        // `finishForSubmit()` / `cancel()` returns; otherwise disposing a composable scope on the
        // same frame cancels `cleanupJob` before `closeSocketOnce()` runs (#wg-live:#102). When
        // `scope` is already inactive, run teardown on a detached one-shot scope inheriting the
        // dispatcher so the WebSocket and recorder are still closed reliably.
        val cleanupJob =
            if (scope.isActive) {
                scope.launch(start = CoroutineStart.UNDISPATCHED, block = cleanupBody)
            } else {
                val detachedJob = SupervisorJob()
                CoroutineScope(scope.coroutineContext.minusKey(Job) + detachedJob)
                    .launch(start = CoroutineStart.UNDISPATCHED, block = cleanupBody)
                    .also { job -> job.invokeOnCompletion { detachedJob.cancel() } }
            }
        if (cancelRunJobAfterClose && cleanupJob.isCancelled) {
            runJob?.cancel()
        }
        if (trackRecorderCleanup) {
            synchronized(stateLock) {
                pendingRecorderCleanupJob = cleanupJob
            }
        }
        return cleanupJob
    }
}
