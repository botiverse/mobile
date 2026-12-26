@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.dictation.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Deterministic unit tests for `#wg-live:#95` mobile voice dictation auto-stop safeguards:
 * - Mid-session and initial zero-PCM-callback audio stall watchdog (`audio_stall`).
 * - Platform audio interruption (`interruption`) and unrecoverable route change (`route_change`).
 * - App background graceful stop (`app_background`) while Listening and while Connecting.
 */
class DictationEngineAutoStopTest {
    private class FakeSocket : DictationStreamSocket {
        private val incoming = Channel<DictationSocketEvent>(Channel.UNLIMITED)
        override val events: Flow<DictationSocketEvent> = incoming.receiveAsFlow()
        val sentTexts = mutableListOf<String>()
        val sentBinaries = mutableListOf<ByteArray>()
        var closed = false

        fun pushText(raw: String) {
            incoming.trySend(DictationSocketEvent.Text(raw))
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
            incoming.close()
        }
    }

    private class InterruptibleAudioSource(
        private val startGate: CompletableDeferred<DictationAudioStartResult>? = null,
    ) : DictationAudioSource {
        override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ
        private var chunkHandler: ((ByteArray, Float?) -> Unit)? = null
        private var interruptHandler: ((DictationStopReason) -> Unit)? = null
        var stopCalls = 0
        val capturedInterruptHandlers = mutableListOf<(DictationStopReason) -> Unit>()

        override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult =
            start(DictationCaptureProfile.Raw, onChunk) {}

        override suspend fun start(
            captureProfile: DictationCaptureProfile,
            onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
            onInterrupted: (DictationStopReason) -> Unit,
        ): DictationAudioStartResult {
            chunkHandler = onChunk
            interruptHandler = onInterrupted
            capturedInterruptHandlers += onInterrupted
            return startGate?.await() ?: DictationAudioStartResult.Started
        }

        override suspend fun stop() {
            stopCalls += 1
            chunkHandler = null
            interruptHandler = null
        }

        fun emitNonSilentChunk() {
            chunkHandler?.invoke(ByteArray(3_200) { 12 }, 0.4f)
        }

        fun triggerInterrupted(reason: DictationStopReason) {
            interruptHandler?.invoke(reason)
        }
    }

    private fun wsPermit(): DictationPermit =
        DictationPermit(
            token = "hv2.k1.auto-stop.sig",
            url = "wss://live.example.test/v1/stream",
            expiresAtMs = 1_000_000L,
            maxDurationSeconds = 600,
            sessionId = "ws_auto_stop_01",
            policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = false, stopPostRollMs = 350)),
        )

    @Test
    fun audioStallWatchdogGracefullyStopsMidSessionPreservesTranscriptAndEmitsAudioStall() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = InterruptibleAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val timingLogs = mutableListOf<Map<String, Any?>>()
        val delivered = mutableListOf<DictationTranscript>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        logger = { event, fields ->
                            if (event == "voice_dictation_session_timing") {
                                timingLogs += fields
                            }
                        },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        onEvent = { event ->
                            if (event is DictationEvent.SessionFinished) {
                                summaries += event.summary
                            }
                        },
                    ),
                config =
                    DictationConfig(
                        enableHttpFallback = false,
                        enableCodecProbe = false,
                        deadMicSilenceMs = 0L,
                        audioStallTimeoutMs = 6_000L,
                        minRecordingMs = 500L,
                    ),
                scope = backgroundScope,
            )

        engine.start(
            request = DictationStartRequest(scopeKey = "srv-1"),
            sink =
                DictationTranscriptSink { transcript ->
                    delivered += transcript
                    DictationApplyResult.Applied
                },
        )
        runCurrent()
        sockets.single().pushText("""{"deck":"ready"}""")
        runCurrent()

        // Steady PCM chunks keep resetting the watchdog deadline across 5s + 3s = 8s.
        advanceTimeBy(4_000L)
        audio.emitNonSilentChunk()
        sockets.single().pushText("""{"deck":"text","text":"hello world","stable_len":11}""")
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase)

        // 5,999 ms after the last PCM callback -> still actively listening.
        advanceTimeBy(5_999L)
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase)
        assertTrue(summaries.isEmpty())

        // At exact 6,000 ms with zero PCM callbacks -> graceful auto-stop with 0 ms post-roll.
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        assertNull(engine.state.value.error)
        assertTrue(engine.state.value.hasBackgroundDrain)
        assertEquals(1, audio.stopCalls)
        assertTrue(sockets.single().sentTexts.any { """"deck":"stop"""" in it })

        // Server finishes draining -> existing/refined text is preserved and telemetry records audio_stall.
        sockets.single().pushText("""{"deck":"text","text":"Hello world.","stable_len":12,"refined":true}""")
        sockets.single().pushText("""{"deck":"done"}""")
        runCurrent()

        assertEquals(listOf("hello world", "Hello world."), delivered.map { it.text })
        assertFalse(engine.state.value.hasBackgroundDrain)
        assertEquals(1, summaries.size)
        assertEquals(DictationStopReason.AudioStall, summaries.single().stoppedBy)
        assertNull(summaries.single().errorCode)
        assertEquals("audio_stall", timingLogs.single()["stoppedBy"])
        engine.dispose()
    }

    @Test
    fun audioStallWatchdogTriggersOnInitialSilenceCancelsOnManualStopAndRespectsZeroDisable() = runTest {
        // 1. Zero PCM callbacks ever arrive after Started -> triggers at exact timeout.
        run {
            val sockets = mutableListOf<FakeSocket>()
            val audio = InterruptibleAudioSource()
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                        ),
                    config =
                        DictationConfig(
                            enableHttpFallback = false,
                            enableCodecProbe = false,
                            audioStallTimeoutMs = 5_000L,
                            minRecordingMs = 0L,
                        ),
                    scope = backgroundScope,
                )

            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            runCurrent()

            advanceTimeBy(4_999L)
            runCurrent()
            assertEquals(DictationPhase.Listening, engine.state.value.phase)

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(DictationPhase.Idle, engine.state.value.phase)
            sockets.single().pushText("""{"deck":"done"}""")
            runCurrent()
            assertEquals(DictationStopReason.AudioStall, summaries.single().stoppedBy)
            engine.dispose()
        }

        // 2. Manual stop before stall cancels watchdog cleanly (never emits AudioStall later).
        run {
            val sockets = mutableListOf<FakeSocket>()
            val audio = InterruptibleAudioSource()
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                        ),
                    config =
                        DictationConfig(
                            enableHttpFallback = false,
                            enableCodecProbe = false,
                            audioStallTimeoutMs = 5_000L,
                            minRecordingMs = 0L,
                            stopPostRollMs = 0L,
                        ),
                    scope = backgroundScope,
                )

            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            runCurrent()
            advanceTimeBy(2_000L)
            engine.stop(DictationStopReason.Button)
            runCurrent()
            sockets.single().pushText("""{"deck":"done"}""")
            runCurrent()

            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(1, summaries.size)
            assertEquals(DictationStopReason.Button, summaries.single().stoppedBy)
            engine.dispose()
        }

        // 3. audioStallTimeoutMs <= 0 disables watchdog completely.
        run {
            val sockets = mutableListOf<FakeSocket>()
            val audio = InterruptibleAudioSource()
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
                    config =
                        DictationConfig(
                            enableHttpFallback = false,
                            enableCodecProbe = false,
                            audioStallTimeoutMs = 0L,
                            minRecordingMs = 0L,
                        ),
                    scope = backgroundScope,
                )

            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            runCurrent()
            advanceTimeBy(60_000L)
            runCurrent()
            assertEquals(DictationPhase.Listening, engine.state.value.phase)
            engine.dispose()
        }
    }

    @Test
    fun audioStallWatchdogStillSettlesCleanlyWhenClockDoesNotAdvanceWithDelay() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = InterruptibleAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { 10_000L },
                        encoderDispatcher = null,
                        onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                    ),
                config =
                    DictationConfig(
                        enableHttpFallback = false,
                        enableCodecProbe = false,
                        audioStallTimeoutMs = 5_000L,
                        minRecordingMs = 0L,
                    ),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets.single().pushText("""{"deck":"ready"}""")
        audio.emitNonSilentChunk()
        runCurrent()

        // Even with a frozen wall clock, two stall windows with zero new PCM callbacks must settle.
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        sockets.single().pushText("""{"deck":"done"}""")
        runCurrent()
        assertEquals(DictationStopReason.AudioStall, summaries.single().stoppedBy)
        engine.dispose()
    }

    @Test
    fun platformInterruptionAndRouteChangeGracefullyStopPreserveTranscriptAndIgnoreStaleSession() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = InterruptibleAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val transcripts = mutableListOf<String>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                    ),
                config =
                    DictationConfig(
                        enableHttpFallback = false,
                        enableCodecProbe = false,
                        audioStallTimeoutMs = 0L,
                        minRecordingMs = 500L,
                    ),
                scope = backgroundScope,
            )

        // Session 1: OS audio interruption -> graceful stop with 0 ms post-roll, preserves transcript.
        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink {
                transcripts += it.text
                DictationApplyResult.Applied
            },
        )
        runCurrent()
        sockets[0].pushText("""{"deck":"ready"}""")
        sockets[0].pushText("""{"deck":"text","text":"before phone call","stable_len":17}""")
        runCurrent()

        val staleSession1Handler = audio.capturedInterruptHandlers.first()
        audio.triggerInterrupted(DictationStopReason.Interruption)
        runCurrent()
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        assertNull(engine.state.value.error)
        assertTrue(sockets[0].sentTexts.any { """"deck":"stop"""" in it })
        sockets[0].pushText("""{"deck":"text","text":"Before phone call.","stable_len":18,"refined":true}""")
        sockets[0].pushText("""{"deck":"done"}""")
        runCurrent()
        assertEquals(DictationStopReason.Interruption, summaries[0].stoppedBy)
        assertNull(summaries[0].errorCode)

        // Session 2: stale interruption callback from session 1 must NOT stop session 2;
        // then session 2's own route_change callback gracefully stops session 2.
        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink {
                transcripts += it.text
                DictationApplyResult.Applied
            },
        )
        runCurrent()
        sockets[1].pushText("""{"deck":"ready"}""")
        sockets[1].pushText("""{"deck":"text","text":"bluetooth switch","stable_len":16}""")
        runCurrent()

        staleSession1Handler(DictationStopReason.Interruption)
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase, "stale session callback must be ignored")

        audio.triggerInterrupted(DictationStopReason.RouteChange)
        runCurrent()
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        assertNull(engine.state.value.error)
        assertTrue(sockets[1].sentTexts.any { """"deck":"stop"""" in it })
        sockets[1].pushText("""{"deck":"done"}""")
        runCurrent()
        assertEquals(DictationStopReason.RouteChange, summaries[1].stoppedBy)
        assertNull(summaries[1].errorCode)
        assertEquals(listOf("before phone call", "Before phone call.", "bluetooth switch"), transcripts)
        engine.dispose()
    }

    @Test
    fun appBackgroundStopDrainsWhenListeningAndAbortsCleanlyWhenConnecting() = runTest {
        // 1. Listening -> graceful stop with 0 ms post-roll & transcript preservation.
        run {
            val sockets = mutableListOf<FakeSocket>()
            val audio = InterruptibleAudioSource()
            val summaries = mutableListOf<DictationSessionSummary>()
            val transcripts = mutableListOf<String>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                        ),
                    config =
                        DictationConfig(
                            enableHttpFallback = false,
                            enableCodecProbe = false,
                            audioStallTimeoutMs = 0L,
                            minRecordingMs = 500L,
                        ),
                    scope = backgroundScope,
                )

            engine.start(
                DictationStartRequest(scopeKey = "srv-1"),
                DictationTranscriptSink {
                    transcripts += it.text
                    DictationApplyResult.Applied
                },
            )
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            sockets.single().pushText("""{"deck":"text","text":"kept before background","stable_len":22}""")
            runCurrent()

            engine.stop(DictationStopReason.AppBackground)
            runCurrent()
            assertEquals(DictationPhase.Idle, engine.state.value.phase)
            assertTrue(sockets.single().sentTexts.any { """"deck":"stop"""" in it })
            sockets.single().pushText("""{"deck":"done"}""")
            runCurrent()
            assertEquals(listOf("kept before background"), transcripts)
            assertEquals(DictationStopReason.AppBackground, summaries.single().stoppedBy)
            assertNull(summaries.single().errorCode)
            engine.dispose()
        }

        // 2. Connecting (mic still awaiting permission) -> aborts cleanly and records app_background.
        run {
            val startGate = CompletableDeferred<DictationAudioStartResult>()
            val audio = InterruptibleAudioSource(startGate = startGate)
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                            streamTransport = { _, _ -> FakeSocket() },
                            audioSourceProvider = { audio },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                        ),
                    config =
                        DictationConfig(
                            enableHttpFallback = false,
                            enableCodecProbe = false,
                            audioStallTimeoutMs = 0L,
                        ),
                    scope = backgroundScope,
                )

            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            assertEquals(DictationPhase.Connecting, engine.state.value.phase)

            engine.stop(DictationStopReason.AppBackground)
            runCurrent()
            assertEquals(DictationPhase.Idle, engine.state.value.phase)
            assertEquals(DictationStopReason.AppBackground, summaries.single().stoppedBy)
            assertNull(summaries.single().errorCode)
            engine.dispose()
        }
    }

    @Test
    fun audioStallWatchdogIgnoresForwardWallClockStepDuringHealthySpeechAndRespectsExactT0ChunkBoundary() = runTest {
        var wallClockOffsetMs = 0L
        val sockets = mutableListOf<FakeSocket>()
        val audio = InterruptibleAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime + wallClockOffsetMs },
                        encoderDispatcher = null,
                        onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                    ),
                config =
                    DictationConfig(
                        enableHttpFallback = false,
                        enableCodecProbe = false,
                        deadMicSilenceMs = 0L,
                        audioStallTimeoutMs = 6_000L,
                        minRecordingMs = 0L,
                    ),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets.single().pushText("""{"deck":"ready"}""")
        // Emit a chunk at exact t = 0L while wall clock is healthy.
        audio.emitNonSilentChunk()
        runCurrent()

        // Simulate an NTP +60s forward wall-clock step at t = 5,500 ms while healthy speech continues.
        advanceTimeBy(5_500L)
        audio.emitNonSilentChunk()
        wallClockOffsetMs = 60_000L
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase, "NTP forward jump must not false-trigger audio_stall")

        // Keep delivering PCM during the recovery window -> stays Listening.
        advanceTimeBy(2_000L)
        audio.emitNonSilentChunk()
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase)

        // Now truly stall for 6,000 ms after the last PCM callback -> triggers audio_stall cleanly.
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        sockets.single().pushText("""{"deck":"done"}""")
        runCurrent()
        assertEquals(DictationStopReason.AudioStall, summaries.single().stoppedBy)
        engine.dispose()
    }

    @Test
    fun preStartInterruptionAbortsOwnConnectingSessionAndIgnoresStaleCallbackAfterNewSessionStarts() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val startGate1 = CompletableDeferred<DictationAudioStartResult>()
        val startGate2 = CompletableDeferred<DictationAudioStartResult>()
        var starts = 0
        val handlers = mutableListOf<(DictationStopReason) -> Unit>()
        val audio =
            object : DictationAudioSource {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ
                override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult =
                    start(DictationCaptureProfile.Raw, onChunk) {}

                override suspend fun start(
                    captureProfile: DictationCaptureProfile,
                    onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
                    onInterrupted: (DictationStopReason) -> Unit,
                ): DictationAudioStartResult {
                    starts += 1
                    handlers += onInterrupted
                    return when (starts) {
                        1 -> startGate1.await()
                        2 -> startGate2.await()
                        else -> DictationAudioStartResult.Started
                    }
                }

                override suspend fun stop() = Unit
            }

        val summaries = mutableListOf<DictationSessionSummary>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        onEvent = { if (it is DictationEvent.SessionFinished) summaries += it.summary },
                    ),
                config =
                    DictationConfig(
                        enableHttpFallback = false,
                        enableCodecProbe = false,
                        audioStallTimeoutMs = 0L,
                        minRecordingMs = 0L,
                        stopPostRollMs = 0L,
                    ),
                scope = backgroundScope,
            )

        // 1. Session 1 interrupts while still Connecting (recorderNeedsStop == false) -> aborts with Interruption.
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertEquals(DictationPhase.Connecting, engine.state.value.phase)
        handlers[0].invoke(DictationStopReason.Interruption)
        runCurrent()
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        assertEquals(DictationStopReason.Interruption, summaries.single().stoppedBy)

        // 2. Session 2 starts (Connecting), is superseded by Session 3 (Listening); stale handler[1]
        // from Session 2 must NOT cancel Session 3.
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertEquals(DictationPhase.Connecting, engine.state.value.phase)
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase)
        handlers[1].invoke(DictationStopReason.Interruption)
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase, "stale pre-start interruption must not cancel active Session 3")
        engine.dispose()
    }
}
