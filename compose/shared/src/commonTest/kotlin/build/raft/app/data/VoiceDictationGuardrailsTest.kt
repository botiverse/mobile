@file:OptIn(RaftCoreInternalApi::class, ExperimentalCoroutinesApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.realtime.socket.RaftWebSocketFrame
import build.raft.realtime.socket.RaftWebSocketSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Unit tests for voice dictation web parity guardrails (`slock#17797` / `#proj-mobile:#516`):
 * 1. `< 0.5 s` textless accidental short-tap ignore.
 * 2. Leading all-zero dead-mic detection (`VoiceDictationV2Error.MicrophoneSilent`).
 * 3. Final-60s duration countdown before session or daily quota cap.
 */
class VoiceDictationGuardrailsTest {
    @Test
    fun isVoiceDictationPcm16LeAllZeroChecksCompleteSamplesAccurately() {
        assertFalse(isVoiceDictationPcm16LeAllZero(ByteArray(0)))
        assertFalse(isVoiceDictationPcm16LeAllZero(byteArrayOf(0)))
        assertTrue(isVoiceDictationPcm16LeAllZero(ByteArray(3_200)))
        // Trailing odd byte is ignored just like RMS calculation.
        assertTrue(isVoiceDictationPcm16LeAllZero(byteArrayOf(0, 0, 7)))
        // Any non-zero low or high byte in a complete sample breaks all-zero.
        assertFalse(isVoiceDictationPcm16LeAllZero(byteArrayOf(0, 0, 1, 0)))
        assertFalse(isVoiceDictationPcm16LeAllZero(byteArrayOf(0, 0, 0, -1)))
    }

    @Test
    fun deadMicStopsAfterThreePointFiveSecondsOfLeadingAllZeroPcmAndAutoDismissesOnNextStart() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)

        // 34 chunks * 100 ms = 3,400 ms (< 3,500 ms) -> still listening.
        repeat(34) { h.recorder.emitChunk(ByteArray(3_200)) }
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)
        assertNull(h.controller.state.value.error)

        // 35th chunk reaches 3,500 ms -> stops mic, emits MicrophoneSilent (mic_silent), never runs HTTP fallback.
        h.recorder.emitChunk(ByteArray(3_200))
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertEquals(VoiceDictationV2Error.MicrophoneSilent, h.controller.state.value.error)
        assertNull(h.controller.state.value.durationWarning)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        assertEquals(0, h.uploads.size)
        assertEquals(1, h.recorder.stopCalls)
        val summary = h.summaries.single()
        assertEquals(VoiceDictationStopReason.Error, summary.stoppedBy)
        assertEquals(VoiceDictationSessionErrorCode.MicSilent, summary.errorCode)

        // Next start clears MicrophoneSilent immediately.
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertNull(h.controller.state.value.error)
        h.controller.cancel()
    }

    @Test
    fun deadMicLatchAllowsLongSilentPausesAfterAnyNonZeroAudioOrTranscript() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()

        // Even a single quiet non-zero room-noise sample (LSB = 1) proves the mic is live.
        h.recorder.emitChunk(ByteArray(3_200).also { it[0] = 1 })
        repeat(50) { h.recorder.emitChunk(ByteArray(3_200)) } // 5 s of silence mid-utterance
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)
        assertNull(h.controller.state.value.error)
        h.controller.cancel()

        // Non-blank server text also latches non-zero audio.
        val h2 = Harness(this)
        h2.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h2.ws.pushText("""{"deck":"ready"}""")
        h2.ws.pushText("""{"deck":"text","text":"hello","stable_len":5}""")
        runCurrent()
        repeat(50) { h2.recorder.emitChunk(ByteArray(3_200)) }
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h2.controller.state.value.phase)
        assertNull(h2.controller.state.value.error)
        h2.controller.cancel()
    }

    @Test
    fun deadMicWorksAccuratelyWithNon100MsIosTapBufferSizes() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()

        // 512 samples (1,024 bytes = 32 ms at 16 kHz): 109 chunks = 3,488 ms (< 3,500 ms), 110th = 3,520 ms.
        repeat(109) { h.recorder.emitChunk(ByteArray(1_024)) }
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)

        h.recorder.emitChunk(ByteArray(1_024))
        runCurrent()
        assertEquals(VoiceDictationV2Error.MicrophoneSilent, h.controller.state.value.error)
    }

    @Test
    fun accidentalShortTapUnder500MsWithNoTextIgnoresSilentlyWithoutErrorOrFallbackUpload() = runTest {
        val gate =
            VoiceDictationHttpFallbackGateCache().apply {
                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L)
            }
        val h =
            Harness(
                this,
                gateCache = gate,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error")),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 2 })
        advanceTimeBy(200L) // < 500 ms
        h.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()

        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertNull(h.controller.state.value.error)
        assertFalse(h.controller.state.value.hasBackgroundDrain)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        assertTrue(h.uploads.isEmpty(), "short tap must never trigger HTTP fallback upload")
        assertEquals(1, h.recorder.stopCalls)
    }

    @Test
    fun shortTapWithTranscriptOrHoldingAtLeast500MsDrainsNormally() = runTest {
        // Case 1: < 500 ms WITH transcript -> drains normally and sends stop.
        val h1 = Harness(this)
        h1.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h1.ws.pushText("""{"deck":"ready"}""")
        h1.ws.pushText("""{"deck":"text","text":"ok","stable_len":0}""")
        runCurrent()
        advanceTimeBy(150L)
        h1.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        assertTrue(h1.controller.state.value.hasBackgroundDrain)
        assertTrue(h1.ws.sentTexts.any { "\"deck\":\"stop\"" in it })
        h1.ws.pushText("""{"deck":"done"}""")
        runCurrent()

        // Case 2: >= 500 ms with no transcript -> drains normally and sends stop.
        val h2 = Harness(this)
        h2.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h2.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h2.recorder.emitChunk(ByteArray(3_200) { 3 })
        advanceTimeBy(500L)
        h2.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        assertTrue(h2.controller.state.value.hasBackgroundDrain)
        assertTrue(h2.ws.sentTexts.any { "\"deck\":\"stop\"" in it })
        h2.ws.pushText("""{"deck":"done"}""")
        runCurrent()
    }

    @Test
    fun deadMicWhileInLocalHttpFallbackStillStopsWithMicrophoneSilentAndZeroUploads() = runTest {
        val gate =
            VoiceDictationHttpFallbackGateCache().apply {
                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L)
            }
        val h =
            Harness(
                this,
                gateCache = gate,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error")),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)

        repeat(35) { h.recorder.emitChunk(ByteArray(3_200)) }
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertEquals(VoiceDictationV2Error.MicrophoneSilent, h.controller.state.value.error)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        assertTrue(h.uploads.isEmpty())
    }

    @Test
    fun shortTapDuringPendingHttpFallbackUploadEndsComposingAndKeepsTheText() = runTest {
        val uploadGate = CompletableDeferred<VoiceDictationHttpUploadResponse>()
        val h = Harness(this, uploadAnswer = uploadGate)
        var composerText = ""
        // Utterance 1 drops mid-stream and starts an HTTP fallback upload on release.
        h.controller.start(serverId = "srv-1", onComposerUpdate = { composerText = it.composerText })
        runCurrent()
        val ws1 = h.ws
        ws1.pushText("""{"deck":"ready"}""")
        ws1.pushText("""{"deck":"text","text":"first","stable_len":5}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 4 })
        ws1.closeFromServer()
        runCurrent()
        advanceTimeBy(600L)
        h.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        assertTrue(h.controller.state.value.fallbackUploading)
        assertEquals(1, h.uploads.size)

        // Tapping the voice button while utterance 1 is still composing ends composing at once and
        // cancels its upload (artin 12-02, web `start` -> `abortBackground("restarted")`); the 100 ms
        // accidental tap itself is still ignored without an error.
        h.controller.start(serverId = "srv-1", baseText = composerText, onComposerUpdate = { composerText = it.composerText })
        assertFalse(h.controller.state.value.fallbackUploading)
        runCurrent()
        advanceTimeBy(100L)
        h.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertNull(h.controller.state.value.error)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        assertEquals(1, h.uploads.size)

        // Utterance 1's late answer never overwrites the composer: the half draft stays as typed text.
        uploadGate.complete(
            VoiceDictationHttpUploadResponse(
                200,
                """{"text":"first complete","duration_ms":600,"refined":true,"session_id":"http-1"}""",
            ),
        )
        runCurrent()
        assertFalse(h.controller.state.value.fallbackUploading)
        assertEquals("first", composerText)
    }

    @Test
    fun durationCountdownAppearsInFinal60SecondsForSessionLimitAndClearsOnStop() = runTest {
        val h = Harness(this, maxDurationSeconds = 120, quotaRemainingSeconds = 7_200, audioStallTimeoutMs = 0L)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertNull(h.controller.state.value.durationWarning)

        // 59 s elapsed -> 61 s left (> 60 s threshold) -> still hidden.
        advanceTimeBy(59_000L)
        runCurrent()
        assertNull(h.controller.state.value.durationWarning)

        // 60 s elapsed -> 60 s left -> warning appears with SessionLimit cap reason.
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(
            VoiceDictationDurationWarning(
                remainingSeconds = 60,
                maxDurationSeconds = 120,
                capReason = VoiceDictationDurationCapReason.SessionLimit,
            ),
            h.controller.state.value.durationWarning,
        )

        // 50 s later -> 10 s left.
        advanceTimeBy(50_000L)
        runCurrent()
        assertEquals(
            VoiceDictationDurationWarning(
                remainingSeconds = 10,
                maxDurationSeconds = 120,
                capReason = VoiceDictationDurationCapReason.SessionLimit,
            ),
            h.controller.state.value.durationWarning,
        )

        // Stopping clears durationWarning immediately.
        h.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        assertNull(h.controller.state.value.durationWarning)
        h.controller.cancel()
    }

    @Test
    fun durationCountdownUsesQuotaCapImmediatelyWhenRemainingQuotaIsUnder60SecondsAndIgnoresDegradedQuota() = runTest {
        // Non-degraded quota with 45 s left (< 600 s session cap) -> immediate Quota countdown at 45 s.
        val hQuota = Harness(this, maxDurationSeconds = 600, quotaRemainingSeconds = 45, quotaDegraded = false, audioStallTimeoutMs = 0L)
        hQuota.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertEquals(
            VoiceDictationDurationWarning(
                remainingSeconds = 45,
                maxDurationSeconds = 45,
                capReason = VoiceDictationDurationCapReason.Quota,
            ),
            hQuota.controller.state.value.durationWarning,
        )
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(40, hQuota.controller.state.value.durationWarning?.remainingSeconds)
        hQuota.controller.cancel()
        assertNull(hQuota.controller.state.value.durationWarning)

        // Degraded quota (quotaDegraded = true) ignores quotaRemainingSeconds and uses SessionLimit instead.
        val hDegraded = Harness(this, maxDurationSeconds = 180, quotaRemainingSeconds = 30, quotaDegraded = true, audioStallTimeoutMs = 0L)
        hDegraded.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertNull(hDegraded.controller.state.value.durationWarning)
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(
            VoiceDictationDurationWarning(
                remainingSeconds = 60,
                maxDurationSeconds = 180,
                capReason = VoiceDictationDurationCapReason.SessionLimit,
            ),
            hDegraded.controller.state.value.durationWarning,
        )
        hDegraded.controller.cancel()
    }

    @Test
    fun audioStallWatchdogGracefullyStopsControllerPreservingComposerTextAndEmitsAudioStallTelemetry() = runTest {
        val h = Harness(this, audioStallTimeoutMs = 6_000L)
        var composerText = ""
        h.controller.start(
            serverId = "srv-1",
            onComposerUpdate = { composerText = it.composerText },
        )
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 10 })
        h.ws.pushText("""{"deck":"text","text":"spoken before stall","stable_len":19}""")
        runCurrent()
        assertEquals("spoken before stall", composerText)

        advanceTimeBy(5_999L)
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertNull(h.controller.state.value.error)
        assertTrue(h.ws.sentTexts.any { """"deck":"stop"""" in it })
        h.ws.pushText("""{"deck":"text","text":"Spoken before stall.","stable_len":20,"refined":true}""")
        h.ws.pushText("""{"deck":"done"}""")
        runCurrent()

        assertEquals("Spoken before stall.", composerText)
        assertEquals(VoiceDictationStopReason.AudioStall, h.summaries.single().stoppedBy)
        assertNull(h.summaries.single().errorCode)
    }

    // ---------------------------------------------------------------------
    // Fakes
    // ---------------------------------------------------------------------

    private class Harness(
        scope: TestScope,
        maxDurationSeconds: Int = 600,
        quotaRemainingSeconds: Int = 7_080,
        quotaDegraded: Boolean = false,
        gateCache: VoiceDictationHttpFallbackGateCache? = null,
        wsPermit: VoiceDictationV2PermitOutcome? = null,
        uploadAnswer: CompletableDeferred<VoiceDictationHttpUploadResponse>? = null,
        audioStallTimeoutMs: Long = VOICE_DICTATION_DEFAULT_AUDIO_STALL_MS,
    ) {
        val sockets = mutableListOf<FakeWebSocketSession>()
        val ws: FakeWebSocketSession get() = sockets.last()
        val recorder = FakeRecorder()
        val uploads = mutableListOf<String>()
        val summaries = mutableListOf<VoiceDictationSessionSummary>()
        val controller =
            VoiceDictationV2Controller(
                permitApi =
                    FakePermitApi(
                        wsPermit ?: VoiceDictationV2PermitOutcome.Issued(
                            VoiceDictationV2Permit(
                                permit = "hv2.ws.permit",
                                url = "wss://live.holt.botiverse.build/v1/stream",
                                expiresAtIso = "2026-11-26T20:01:00.000Z",
                                expiresAtEpochMs = 1_795_723_260_000L,
                                maxDurationSeconds = maxDurationSeconds,
                                quota =
                                    VoiceDictationV2Quota(
                                        usedSeconds = (7_200 - quotaRemainingSeconds).coerceAtLeast(0),
                                        limitSeconds = 7_200,
                                        remainingSeconds = quotaRemainingSeconds,
                                        resetsAtIso = "2026-11-27T00:00:00.000Z",
                                    ),
                                quotaDegraded = quotaDegraded,
                                sessionId = "ws-session-guardrails",
                                clientPolicy =
                                    ResolvedVoiceDictationClientPolicy(
                                        stopPostRollMs = 0L,
                                        httpFallback = true,
                                    ),
                            ),
                        ),
                    ),
                streamConnector = VoiceDictationV2StreamClient { _, _ -> FakeWebSocketSession().also { sockets += it } },
                scope = scope.backgroundScope,
                audioRecorderProvider = { recorder },
                stopPostRollMs = 0L,
                audioStallTimeoutMs = audioStallTimeoutMs,
                nowMillis = { scope.testScheduler.currentTime },
                onSessionTelemetry = { _, summary -> summaries += summary },
                onDiagnosticLog = { _, _ -> },
                encoderDispatcher = null,
                httpUploader =
                    VoiceDictationHttpUploader { url, _, _ ->
                        uploads += url
                        uploadAnswer?.await() ?: VoiceDictationHttpUploadResponse(503, "{}")
                    },
                httpFallbackGateCache =
                    gateCache ?: VoiceDictationHttpFallbackGateCache().apply {
                        record("srv-1", httpFallback = true, opusAllowed = false, nowMs = scope.testScheduler.currentTime)
                    },
            )
    }

    private class FakePermitApi(
        private val wsOutcome: VoiceDictationV2PermitOutcome,
    ) : VoiceDictationV2PermitApi {
        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome = wsOutcome

        override suspend fun requestHttpFallbackPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome =
            when (val outcome = wsOutcome) {
                is VoiceDictationV2PermitOutcome.Issued ->
                    VoiceDictationV2PermitOutcome.Issued(
                        outcome.permit.copy(
                            permit = "hv2.http.permit",
                            url = "https://live.holt.botiverse.build/v1/dictate",
                            sessionId = null,
                        ),
                    )
                is VoiceDictationV2PermitOutcome.Refused -> outcome
            }
    }

    private class FakeRecorder : RaftVoiceDictationAudioRecorder {
        var stopCalls = 0
        private var chunkCallback: ((ByteArray) -> Unit)? = null

        override suspend fun start(
            onPcmChunk: (ByteArray) -> Unit,
            onAudioLevel: (Float) -> Unit,
        ): VoiceDictationAudioStartResult {
            chunkCallback = onPcmChunk
            return VoiceDictationAudioStartResult.Started
        }

        override suspend fun stop() {
            stopCalls += 1
            chunkCallback = null
        }

        fun emitChunk(bytes: ByteArray) {
            chunkCallback?.invoke(bytes)
        }
    }

    private class FakeWebSocketSession : RaftWebSocketSession {
        private val toClient = Channel<RaftWebSocketFrame>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<RaftWebSocketFrame> = toClient
        val sentTexts = mutableListOf<String>()

        override suspend fun send(text: String) {
            sentTexts += text
        }

        override suspend fun sendBinary(bytes: ByteArray) = Unit

        override suspend fun close(code: Int, reason: String) {
            toClient.close()
        }

        fun pushText(text: String) {
            toClient.trySend(RaftWebSocketFrame.Text(text))
        }

        fun closeFromServer() {
            toClient.close()
        }
    }
}
