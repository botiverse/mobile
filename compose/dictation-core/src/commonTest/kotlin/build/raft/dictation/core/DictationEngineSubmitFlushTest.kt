@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.dictation.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Unit tests for Option A conditional short-wait submit flush (`#wg-live:#71`) in [DictationEngine]:
 * - In-flight triggers: provisional text, raw RMS >= 0.022 within 800 ms, effective text change within 600 ms.
 * - 0 ms WYSIWYG settled/non-listening/not-micReady bypass.
 * - Immediate 0 ms post-roll mic stop + trailing packet flush + `stop` frame + `stopped_by = "submit"`.
 * - Early release on `done`, hard 700 ms ceiling (never extended by permit policy), and WS error / HTTP fallback suppression.
 * - Cancel boundaries (`shouldSend = false`) on Esc, mic re-start, `ignoreFurtherText`, conversation switch, and scope cancel.
 */
class DictationEngineSubmitFlushTest {
    private class FakeSocket : DictationStreamSocket {
        private val incoming = Channel<DictationSocketEvent>(Channel.UNLIMITED)
        override val events: Flow<DictationSocketEvent> = incoming.receiveAsFlow()
        val sentTexts = mutableListOf<String>()
        val sentBinaries = mutableListOf<ByteArray>()
        var closeReason: String? = null
        var closed = false

        fun pushText(raw: String) {
            incoming.trySend(DictationSocketEvent.Text(raw))
        }

        fun closeFromServer(code: Int? = 1006, unexpected: Boolean? = true) {
            incoming.trySend(DictationSocketEvent.Closed(code = code, unexpected = unexpected))
            incoming.close()
        }

        override suspend fun sendText(text: String): Boolean {
            if (closed) return false
            sentTexts += text
            return true
        }

        override suspend fun sendBinary(bytes: ByteArray): Boolean {
            if (closed) return false
            sentBinaries += bytes
            return true
        }

        override suspend fun close(code: Int, reason: String) {
            closed = true
            closeReason = reason
            incoming.close()
        }
    }

    private class FakeAudioSource(
        private val startGate: CompletableDeferred<DictationAudioStartResult>? = null,
        private val onStopTailChunks: List<ByteArray> = emptyList(),
        private val activeProfile: DictationCaptureProfile? = null,
        override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
    ) : DictationAudioSource {
        private var handler: ((ByteArray, Float?) -> Unit)? = null
        var stopCalls = 0

        override fun activeCaptureProfile(): DictationCaptureProfile? = activeProfile

        override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult {
            handler = onChunk
            return startGate?.await() ?: DictationAudioStartResult.Started
        }

        override suspend fun stop() {
            stopCalls += 1
            val currentHandler = handler
            onStopTailChunks.forEach { chunk -> currentHandler?.invoke(chunk, null) }
            handler = null
        }

        fun emit(pcm16: ByteArray, level: Float? = null) {
            handler?.invoke(pcm16, level)
        }
    }

    private fun pcm16ConstantSample(sample: Short, samples: Int = 160): ByteArray {
        val bytes = ByteArray(samples * 2)
        val lo = (sample.toInt() and 0xFF).toByte()
        val hi = ((sample.toInt() shr 8) and 0xFF).toByte()
        var i = 0
        while (i < bytes.size) {
            bytes[i] = lo
            bytes[i + 1] = hi
            i += 2
        }
        return bytes
    }

    private fun wsPermit(
        httpFallback: Boolean = false,
        stopPostRollMs: Long = 300L,
        stopDrainTimeoutMs: Long = 10_500L,
        fallbackUrl: String? = null,
    ): DictationPermit =
        DictationPermit(
            token = "hv2.k1.ws.sig",
            url = "wss://live.example.test/v1/stream",
            fallbackUrl = fallbackUrl,
            expiresAtMs = 1_000_000L,
            maxDurationSeconds = 600,
            sessionId = "ws_submit_flush_1",
            policy =
                resolveDictationClientPolicy(
                    DictationClientPolicyInput(
                        httpFallback = httpFallback,
                        stopPostRollMs = stopPostRollMs,
                        stopDrainTimeoutMs = stopDrainTimeoutMs,
                    ),
                    hasFallbackUrl = fallbackUrl != null,
                ),
        )

    @Test
    fun shouldWaitForSubmitFlushEnforcesPhaseMicReadyRmsThresholdAndRecencyWindows() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val micGate = CompletableDeferred<DictationAudioStartResult>()
        val audio = FakeAudioSource(startGate = micGate)
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                scope = backgroundScope,
            )

        // Idle -> never wait.
        assertFalse(engine.shouldWaitForSubmitFlush())

        // Connecting (mic not live yet) -> never wait.
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertEquals(DictationPhase.Connecting, engine.state.value.phase)
        assertFalse(engine.shouldWaitForSubmitFlush())

        // Mic starts -> Listening + micReady, but quiet and no text -> settled (0 ms).
        micGate.complete(DictationAudioStartResult.Started)
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase)
        sockets.single().pushText("""{"deck":"ready"}""")
        runCurrent()
        assertFalse(engine.shouldWaitForSubmitFlush())

        // Ambient noise below 0.022 (sample 700 => RMS ~0.02136) + high visual level on empty bytes must NOT trigger wait.
        audio.emit(pcm16ConstantSample(700), level = 0.45f)
        audio.emit(ByteArray(0), level = 0.80f)
        assertFalse(engine.shouldWaitForSubmitFlush())

        // Speech chunk at/above 0.022 (sample 725 => RMS ~0.02212) triggers wait for exactly 800 ms.
        audio.emit(pcm16ConstantSample(725), level = 0.50f)
        assertTrue(engine.shouldWaitForSubmitFlush())
        advanceTimeBy(DICTATION_SUBMIT_FLUSH_SPEECH_WINDOW_MS)
        assertTrue(engine.shouldWaitForSubmitFlush(), "at exactly 800 ms boundary speech is still in-flight")
        advanceTimeBy(1L)
        assertFalse(engine.shouldWaitForSubmitFlush(), "past 800 ms speech window session is settled")

        // Effective transcript update triggers wait for exactly 600 ms; duplicate no-op text does NOT refresh timer.
        sockets.single().pushText("""{"deck":"text","text":"Ship it","stable_len":7}""")
        runCurrent()
        assertTrue(engine.shouldWaitForSubmitFlush())
        advanceTimeBy(400L)
        sockets.single().pushText("""{"deck":"text","text":"Ship it","stable_len":7}""")
        runCurrent()
        advanceTimeBy(200L)
        assertTrue(engine.shouldWaitForSubmitFlush(), "at 600 ms after original effective text change")
        advanceTimeBy(1L)
        assertFalse(engine.shouldWaitForSubmitFlush(), "duplicate text must not extend the 600 ms window")

        // Provisional text keeps wait active even after > 1 s until confirmed without text change.
        sockets.single().pushText("""{"deck":"text","text":"Ship it soon","stable_len":7}""")
        runCurrent()
        advanceTimeBy(1_000L)
        assertTrue(engine.shouldWaitForSubmitFlush(), "provisional text keeps submit-flush active")
        assertFalse(engine.shouldWaitForSubmitFlush(hasProvisionalRange = false))
        // Confirm same text -> provisionalRange clears without refreshing 600 ms text-change window.
        sockets.single().pushText("""{"deck":"text","text":"Ship it soon","stable_len":12}""")
        runCurrent()
        assertFalse(engine.shouldWaitForSubmitFlush())

        // Already manually stopped (background drain) -> 0 ms WYSIWYG.
        sockets.single().pushText("""{"deck":"text","text":"Ship it soon please","stable_len":12}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        assertTrue(engine.state.value.hasBackgroundDrain)
        assertFalse(engine.shouldWaitForSubmitFlush())

        engine.dispose()
    }

    @Test
    fun awaitSubmitFlushSkipsPostRollFlushesTailPacketReceivesTailWordsAndReportsSubmitTelemetry() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val tailPacket = pcm16ConstantSample(800, samples = 80)
        val audio = FakeAudioSource(onStopTailChunks = listOf(tailPacket))
        val delivered = mutableListOf<String>()
        val summaries = mutableListOf<DictationSessionSummary>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit(stopPostRollMs = 300L)) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        onEvent = { event ->
                            if (event is DictationEvent.SessionFinished) summaries += event.summary
                        },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                scope = backgroundScope,
            )

        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink { transcript ->
                delivered += transcript.text
                DictationApplyResult.Applied
            },
        )
        runCurrent()
        sockets.single().pushText("""{"deck":"ready"}""")
        sockets.single().pushText("""{"deck":"text","text":"Please ship","stable_len":0}""")
        runCurrent()
        assertEquals(0, engine.state.value.keptRecordings)

        val flushJob = async { engine.awaitSubmitFlush() }
        runCurrent()

        // Immediately stopped mic with 0 ms post-roll (no 300 ms wait), flushed tail packet, sent stop frame.
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        assertTrue(engine.state.value.awaitingSubmitFlush)
        assertTrue(engine.isAwaitingSubmitFlush())
        assertEquals(0, engine.state.value.keptRecordings, "submit flush must not trigger manual-stop keptRecordings bump")
        assertEquals(1, audio.stopCalls)
        assertEquals(1, sockets.single().sentBinaries.size, "trailing <100 ms packet must flush before stop")
        assertTrue(sockets.single().sentTexts.any { """"deck":"stop"""" in it })

        // Duplicate send trigger while pending is ignored via re-entrancy guard.
        assertFalse(engine.awaitSubmitFlush())

        // Tail words arrive at 180 ms and server completes with done -> releases immediately with shouldSend = true.
        advanceTimeBy(180L)
        sockets.single().pushText("""{"deck":"text","text":"Please ship tonight","stable_len":19,"refined":true}""")
        sockets.single().pushText("""{"deck":"done"}""")
        runCurrent()

        assertTrue(flushJob.await())
        assertFalse(engine.state.value.awaitingSubmitFlush)
        assertFalse(engine.state.value.hasBackgroundDrain)
        assertEquals(listOf("Please ship", "Please ship tonight"), delivered)
        assertEquals(1, summaries.size)
        assertEquals(DictationStopReason.Submit, summaries.single().stoppedBy)
        assertEquals(180L, summaries.single().finishingMs)
        engine.dispose()
    }

    @Test
    fun awaitSubmitFlushRespects700MsCeilingSuppressesErrorsAndIgnoresLatePermitDrainExtension() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val permitGate = CompletableDeferred<DictationPermitResult>()
        val audio = FakeAudioSource()
        val delivered = mutableListOf<String>()
        val summaries = mutableListOf<DictationSessionSummary>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { permitGate.await() },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        onEvent = { event ->
                            if (event is DictationEvent.SessionFinished) summaries += event.summary
                        },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                scope = backgroundScope,
            )

        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink { transcript ->
                delivered += transcript.text
                DictationApplyResult.Applied
            },
        )
        runCurrent()
        // Speak while permit is still in flight so RMS triggers short-wait flush.
        audio.emit(pcm16ConstantSample(900))
        assertTrue(engine.shouldWaitForSubmitFlush())

        val flushJob = async { engine.awaitSubmitFlush() }
        runCurrent()
        assertTrue(engine.isAwaitingSubmitFlush())

        // Permit arrives mid-wait with a 10.5 s stopDrainTimeoutMs — must NOT override the 700 ms ceiling.
        advanceTimeBy(150L)
        permitGate.complete(DictationPermitResult.Issued(wsPermit(stopDrainTimeoutMs = 10_500L)))
        runCurrent()
        sockets.single().pushText("""{"deck":"ready"}""")
        sockets.single().pushText("""{"deck":"text","text":"Partial tail","stable_len":7}""")
        runCurrent()

        advanceTimeBy(549L) // total 699 ms
        runCurrent()
        assertFalse(flushJob.isCompleted)

        advanceTimeBy(1L) // total 700 ms ceiling
        runCurrent()
        assertTrue(flushJob.await(), "700 ms ceiling must release with shouldSend = true")
        assertFalse(engine.state.value.awaitingSubmitFlush)
        assertNull(engine.state.value.error)
        assertEquals(DICTATION_CLOSE_REASON_SUBMIT, sockets.single().closeReason)
        assertEquals(1, summaries.size)
        assertEquals(DictationStopReason.Submit, summaries.single().stoppedBy)

        // Late frame after ceiling is dropped.
        sockets.single().pushText("""{"deck":"text","text":"Late ignored","stable_len":12}""")
        runCurrent()
        assertEquals(listOf("Partial tail"), delivered)
        engine.dispose()
    }

    @Test
    fun wsErrorAndHttpFallbackAreSuppressedDuringSubmitFlushAndReleaseToSendImmediately() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        var httpPostCalls = 0
        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun post(
                    url: String,
                    headers: List<Pair<String, String>>,
                    body: ByteArray,
                    timeoutMs: Long,
                ): DictationHttpResponse {
                    httpPostCalls += 1
                    return DictationHttpResponse(status = 500, bodyText = """{"error":"fail"}""")
                }

                override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
            }
        val gateCache = DictationHttpFallbackGateCache()
        gateCache.record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L)
        val summaries = mutableListOf<DictationSessionSummary>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit(httpFallback = true)) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache = gateCache,
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        onEvent = { event ->
                            if (event is DictationEvent.SessionFinished) summaries += event.summary
                        },
                    ),
                config = DictationConfig(enableHttpFallback = true, enableCodecProbe = false, minRecordingMs = 0L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        audio.emit(pcm16ConstantSample(900))
        sockets.single().pushText("""{"deck":"ready"}""")
        sockets.single().pushText("""{"deck":"text","text":"Visible text","stable_len":0}""")
        runCurrent()

        val flushJob = async { engine.awaitSubmitFlush() }
        runCurrent()
        assertTrue(engine.isAwaitingSubmitFlush())

        // Recoverable WS error mid-flush would normally enter HTTP fallback or show an error banner.
        sockets.single().pushText("""{"deck":"error","code":"unavailable","message":"upstream down"}""")
        runCurrent()

        assertTrue(flushJob.await(), "WS error during submit flush must release immediately with shouldSend = true")
        assertEquals(0, httpPostCalls, "HTTP fallback must never run during submit flush")
        assertNull(engine.state.value.error, "error banner must be suppressed during submit flush")
        assertFalse(engine.state.value.fallbackUploading)
        assertNull(engine.state.value.fallbackRetry)
        assertFalse(engine.state.value.awaitingSubmitFlush)
        assertEquals(1, summaries.size)
        assertEquals(DictationStopReason.Submit, summaries.single().stoppedBy)
        engine.dispose()
    }

    @Test
    fun submitFlushCancelsWithoutSendingOnEscMicRestartManualEditConversationChangeAndScopeCancel() = runTest {
        suspend fun startInFlightFlush(
            conversationKey: String = "srv-1|ch-1|",
        ): Triple<DictationEngine, DictationSessionKey, FakeSocket> {
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                    scope = backgroundScope,
                )
            val key =
                engine.start(
                    DictationStartRequest(scopeKey = "srv-1", conversationKey = conversationKey),
                    DictationTranscriptSink { DictationApplyResult.Applied },
                )
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            sockets.single().pushText("""{"deck":"text","text":"Keep me","stable_len":0}""")
            runCurrent()
            return Triple(engine, key, sockets.single())
        }

        // 1. Esc cancels submit flush -> shouldSend = false.
        val (eEsc, _, _) = startInFlightFlush()
        val escJob = async { eEsc.awaitSubmitFlush() }
        runCurrent()
        assertTrue(eEsc.cancelSubmitFlush(DictationStopReason.Esc))
        assertFalse(escJob.await())
        assertFalse(eEsc.state.value.awaitingSubmitFlush)
        eEsc.dispose()

        // 2. Re-tapping mic (start) cancels submit flush -> shouldSend = false.
        val (eRestart, _, _) = startInFlightFlush()
        val restartJob = async { eRestart.awaitSubmitFlush() }
        runCurrent()
        eRestart.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertFalse(restartJob.await())
        assertFalse(eRestart.state.value.awaitingSubmitFlush)
        eRestart.dispose()

        // 3. Manual composer edit (ignoreFurtherText) cancels submit flush -> shouldSend = false.
        val (eEdit, keyEdit, _) = startInFlightFlush()
        val editJob = async { eEdit.awaitSubmitFlush() }
        runCurrent()
        eEdit.ignoreFurtherText(keyEdit)
        runCurrent()
        assertFalse(editJob.await())
        assertFalse(eEdit.state.value.awaitingSubmitFlush)
        eEdit.dispose()

        // 4. Switching channel/thread (onConversationChanged) cancels submit flush -> shouldSend = false.
        val (eSwitch, _, _) = startInFlightFlush(conversationKey = "srv-1|ch-1|")
        val switchJob = async { eSwitch.awaitSubmitFlush() }
        runCurrent()
        assertTrue(eSwitch.onConversationChanged("srv-1|ch-2|"))
        runCurrent()
        assertFalse(switchJob.await())
        assertFalse(eSwitch.state.value.awaitingSubmitFlush)
        eSwitch.dispose()

        // 5. Caller coroutine cancellation (composable unmount) aborts submit flush cleanly.
        val (eUnmount, _, _) = startInFlightFlush()
        val unmountJob = async { eUnmount.awaitSubmitFlush() }
        runCurrent()
        assertTrue(eUnmount.isAwaitingSubmitFlush())
        unmountJob.cancel()
        runCurrent()
        assertFalse(eUnmount.isAwaitingSubmitFlush())
        assertFalse(eUnmount.state.value.awaitingSubmitFlush)
        eUnmount.dispose()
    }

    @Test
    fun submitFlushAbortAndFailedEventsCarryCaptureProfileAndUsedFallbackAfterSessionCleared() = runTest {
        val fallbackUrl = "wss://fallback.example.test/v1/stream"

        // 1. submitFlush 700 ms timeout carries VoiceProcessing + usedFallback=true on SessionAborted
        //    even though engine session slots are cleared before emitting the event (#wg-live:#93).
        run {
            val sockets = mutableListOf<FakeSocket>()
            var dialCount = 0
            val abortedEvents = mutableListOf<DictationEvent.SessionAborted>()
            val summaries = mutableListOf<DictationSessionSummary>()
            var profileDuringCallback: DictationCaptureProfile? = DictationCaptureProfile.Raw
            var fallbackDuringCallback = true
            lateinit var engine: DictationEngine
            engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit(fallbackUrl = fallbackUrl)) },
                            streamTransport = { _, _ ->
                                dialCount += 1
                                if (dialCount == 1) throw RuntimeException("primary connect failed")
                                FakeSocket().also { sockets += it }
                            },
                            audioSourceProvider = { FakeAudioSource(activeProfile = DictationCaptureProfile.VoiceProcessing) },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { event ->
                                when (event) {
                                    is DictationEvent.SessionAborted -> {
                                        abortedEvents += event
                                        profileDuringCallback = engine.captureProfileFor(event.key)
                                        fallbackDuringCallback = engine.usedFallbackFor(event.key)
                                    }
                                    is DictationEvent.SessionFinished -> summaries += event.summary
                                    else -> Unit
                                }
                            },
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                    scope = backgroundScope,
                )

            val key =
                engine.start(
                    DictationStartRequest(scopeKey = "srv-1", captureProfile = DictationCaptureProfile.VoiceProcessing),
                    DictationTranscriptSink { DictationApplyResult.Applied },
                )
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            sockets.single().pushText("""{"deck":"text","text":"Tail words","stable_len":0}""")
            runCurrent()

            val flushJob = async { engine.awaitSubmitFlush() }
            runCurrent()
            advanceTimeBy(DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS)
            runCurrent()

            assertTrue(flushJob.await())
            assertNull(profileDuringCallback, "engine clears backgroundSession before emitting SessionAborted")
            assertFalse(fallbackDuringCallback, "engine clears backgroundSession before emitting SessionAborted")
            val aborted = abortedEvents.single()
            assertEquals(key, aborted.key)
            assertEquals(DICTATION_CLOSE_REASON_SUBMIT, aborted.closeReason)
            assertEquals(DictationCaptureProfile.VoiceProcessing, aborted.captureProfile)
            assertTrue(aborted.usedFallback)
            assertEquals(DictationCaptureProfile.VoiceProcessing, summaries.single().captureProfile)
            assertTrue(summaries.single().usedFallback)
            engine.dispose()
        }

        // 2. submitFlush WS error carries Raw fallback profile + usedFallback=true on Failed.
        run {
            val sockets = mutableListOf<FakeSocket>()
            var dialCount = 0
            val failedEvents = mutableListOf<DictationEvent.Failed>()
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit(fallbackUrl = fallbackUrl)) },
                            streamTransport = { _, _ ->
                                dialCount += 1
                                if (dialCount == 1) throw RuntimeException("primary connect failed")
                                FakeSocket().also { sockets += it }
                            },
                            audioSourceProvider = { FakeAudioSource(activeProfile = DictationCaptureProfile.Raw) },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { event ->
                                when (event) {
                                    is DictationEvent.Failed -> failedEvents += event
                                    is DictationEvent.SessionFinished -> summaries += event.summary
                                    else -> Unit
                                }
                            },
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                    scope = backgroundScope,
                )

            val key =
                engine.start(
                    DictationStartRequest(scopeKey = "srv-1", captureProfile = DictationCaptureProfile.VoiceProcessing),
                    DictationTranscriptSink { DictationApplyResult.Applied },
                )
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            sockets.single().pushText("""{"deck":"text","text":"Visible","stable_len":0}""")
            runCurrent()

            val flushJob = async { engine.awaitSubmitFlush() }
            runCurrent()
            sockets.single().pushText("""{"deck":"error","code":"unavailable","message":"boom"}""")
            runCurrent()

            assertTrue(flushJob.await())
            val failed = failedEvents.single()
            assertEquals(key, failed.key)
            assertTrue(failed.fromBackground)
            assertEquals(DictationCaptureProfile.Raw, failed.captureProfile)
            assertTrue(failed.usedFallback)
            assertEquals(DictationCaptureProfile.Raw, summaries.single().captureProfile)
            assertTrue(summaries.single().usedFallback)
            engine.dispose()
        }

        // 3. finishForSubmit() carries captureProfile + usedFallback on SessionAborted.
        run {
            val sockets = mutableListOf<FakeSocket>()
            val abortedEvents = mutableListOf<DictationEvent.SessionAborted>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { FakeAudioSource(activeProfile = DictationCaptureProfile.VoiceProcessing) },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { event ->
                                if (event is DictationEvent.SessionAborted) abortedEvents += event
                            },
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                    scope = backgroundScope,
                )

            val key =
                engine.start(
                    DictationStartRequest(scopeKey = "srv-1", captureProfile = DictationCaptureProfile.VoiceProcessing),
                    DictationTranscriptSink { DictationApplyResult.Applied },
                )
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            runCurrent()
            engine.finishForSubmit()
            runCurrent()

            val aborted = abortedEvents.single()
            assertEquals(key, aborted.key)
            assertEquals(DICTATION_CLOSE_REASON_SUBMIT, aborted.closeReason)
            assertEquals(DictationCaptureProfile.VoiceProcessing, aborted.captureProfile)
            assertFalse(aborted.usedFallback)
            engine.dispose()
        }
    }

    @Test
    fun failedEventPreservesCaptureProfileAfterStartAndLeavesNullBeforeCaptureStarts() = runTest {
        // 1. Pre-capture failure (mic permission denied) MUST leave captureProfile == null even if
        //    the audio source would report a non-null profile if mistakenly queried (#wg-live:#93).
        run {
            val failedEvents = mutableListOf<DictationEvent.Failed>()
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket() },
                            audioSourceProvider = {
                                FakeAudioSource(
                                    startGate = CompletableDeferred(DictationAudioStartResult.PermissionDenied),
                                    activeProfile = DictationCaptureProfile.VoiceProcessing,
                                )
                            },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { event ->
                                when (event) {
                                    is DictationEvent.Failed -> failedEvents += event
                                    is DictationEvent.SessionFinished -> summaries += event.summary
                                    else -> Unit
                                }
                            },
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                    scope = backgroundScope,
                )

            engine.start(
                DictationStartRequest(scopeKey = "srv-1", captureProfile = DictationCaptureProfile.VoiceProcessing),
                DictationTranscriptSink { DictationApplyResult.Applied },
            )
            runCurrent()

            val failed = failedEvents.single()
            assertEquals(DictationErrorCode.MicPermission, failed.error.code)
            assertNull(failed.captureProfile)
            assertFalse(failed.usedFallback)
            assertNull(summaries.single().captureProfile)
            engine.dispose()
        }

        // 2. Post-capture failure while Listening carries captureProfile on DictationEvent.Failed.
        run {
            val sockets = mutableListOf<FakeSocket>()
            val failedEvents = mutableListOf<DictationEvent.Failed>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { FakeAudioSource(activeProfile = DictationCaptureProfile.VoiceProcessing) },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { event ->
                                if (event is DictationEvent.Failed) failedEvents += event
                            },
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                    scope = backgroundScope,
                )

            engine.start(
                DictationStartRequest(scopeKey = "srv-1", captureProfile = DictationCaptureProfile.VoiceProcessing),
                DictationTranscriptSink { DictationApplyResult.Applied },
            )
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            sockets.single().pushText("""{"deck":"error","code":"unavailable","message":"boom"}""")
            runCurrent()

            val failed = failedEvents.single()
            assertFalse(failed.fromBackground)
            assertEquals(DictationCaptureProfile.VoiceProcessing, failed.captureProfile)
            assertFalse(failed.usedFallback)
            engine.dispose()
        }
    }

    @Test
    fun finishForSubmitStillClosesSocketAndStopsRecorderWhenComposerScopeCancelsImmediately() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val recorder = FakeAudioSource()
        val composerScope = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { recorder },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L),
                scope = composerScope,
            )

        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink { DictationApplyResult.Applied },
        )
        runCurrent()
        val socket = sockets.single()
        socket.pushText("""{"deck":"ready"}""")
        socket.pushText("""{"deck":"text","text":"hello","stable_len":5,"refined":true}""")
        runCurrent()

        // Mirror composer submit closing a sheet/route on the same frame: finishForSubmit() runs
        // immediately followed by cancelling the composable CoroutineScope (#wg-live:#102).
        engine.finishForSubmit()
        composerScope.cancel()
        runCurrent()

        assertTrue(recorder.stopCalls >= 1)
        assertTrue(socket.closed)
        assertEquals(DICTATION_CLOSE_REASON_SUBMIT, socket.closeReason)
    }
}
