@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import build.raft.realtime.socket.RaftWebSocketFrame
import build.raft.realtime.socket.RaftWebSocketSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Controller-level unit tests for Option A conditional short-wait submit flush (`#wg-live:#71`)
 * on [VoiceDictationV2Controller]:
 * - Settled vs in-flight detection (`shouldWaitForSubmitFlush`), including manual-edit detachment.
 * - `state.isFinishing` and `state.awaitingSubmitFinal` driving the mic spinner ring and Send button
 *   micro-interaction even when `provisionalRange == null` (RMS / recent-text triggers).
 * - Tail words delivered into composer during the `<= 700 ms` window, `done` early release,
 *   700 ms ceiling, WS error suppression, telemetry (`stopped_by = "submit"`), and outcome tracking.
 * - Cancel boundaries (`shouldSend = false`) on Esc, mic re-tap, manual edit, and owner switch.
 */
class VoiceDictationSubmitFlushTest {
    private class FakePermitApi(
        private val outcome: VoiceDictationV2PermitOutcome,
    ) : VoiceDictationV2PermitApi {
        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome = outcome
    }

    private class FakeRecorder(
        private val startGate: CompletableDeferred<VoiceDictationAudioStartResult>? = null,
        private val onStopTailChunks: List<ByteArray> = emptyList(),
    ) : RaftVoiceDictationAudioRecorder {
        var stopCalls: Int = 0
        private var chunkCallback: ((ByteArray) -> Unit)? = null

        override suspend fun start(
            onPcmChunk: (ByteArray) -> Unit,
            onAudioLevel: (Float) -> Unit,
        ): VoiceDictationAudioStartResult {
            val resolved = startGate?.await() ?: VoiceDictationAudioStartResult.Started
            if (resolved is VoiceDictationAudioStartResult.Started) {
                chunkCallback = onPcmChunk
            }
            return resolved
        }

        override suspend fun stop() {
            stopCalls += 1
            onStopTailChunks.forEach { tail -> chunkCallback?.invoke(tail) }
            chunkCallback = null
        }

        fun emitChunk(bytes: ByteArray) {
            chunkCallback?.invoke(bytes)
        }
    }

    private class FakeSocket : RaftWebSocketSession {
        private val toClient = Channel<RaftWebSocketFrame>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<RaftWebSocketFrame> = toClient
        val sentText = mutableListOf<String>()
        val sentBinary = mutableListOf<ByteArray>()
        val closeEvents = mutableListOf<Pair<Int, String>>()

        override suspend fun send(text: String) {
            sentText += text
        }

        override suspend fun sendBinary(bytes: ByteArray) {
            sentBinary += bytes.copyOf()
        }

        override suspend fun close(code: Int, reason: String) {
            closeEvents += code to reason
            toClient.close()
        }

        fun pushText(text: String) {
            toClient.trySend(RaftWebSocketFrame.Text(text))
        }
    }

    private fun pcm16Sample(sample: Short, count: Int = 160): ByteArray {
        val bytes = ByteArray(count * 2)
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

    private fun samplePermitOutcome(sessionId: String = "jti_flush_1"): VoiceDictationV2PermitOutcome =
        VoiceDictationV2PermitOutcome.Issued(
            permit =
                VoiceDictationV2Permit(
                    permit = "hv2.k1.payload.sig",
                    url = "wss://live.holt.botiverse.build/v1/stream",
                    expiresAtIso = "2026-11-26T20:01:00.000Z",
                    expiresAtEpochMs = 1_795_723_260_000L,
                    maxDurationSeconds = 600,
                    quota =
                        VoiceDictationV2Quota(
                            usedSeconds = 120,
                            limitSeconds = 7200,
                            remainingSeconds = 7080,
                            resetsAtIso = "2026-11-27T00:00:00.000Z",
                            resetsAtEpochMs = 1_795_737_600_000L,
                        ),
                    sessionId = sessionId,
                    clientPolicy = resolveVoiceDictationClientPolicy(dto = null, hasFallbackUrl = false),
                ),
        )

    @Test
    fun settledAndDetachedSessionsUseZeroMsPathWhileInFlightFlushesTailWordsAndSetsFinishingState() = runTest {
        val ws = FakeSocket()
        val tailChunk = pcm16Sample(800, count = 80)
        val rec = FakeRecorder(onStopTailChunks = listOf(tailChunk))
        val updates = mutableListOf<VoiceDictationComposerUpdate>()
        val telemetry = mutableListOf<VoiceDictationSessionSummary>()
        val outcomes = mutableListOf<VoiceDictationOutcomeReport>()
        val controller =
            VoiceDictationV2Controller(
                permitApi = FakePermitApi(samplePermitOutcome("jti_flush_done")),
                streamConnector = VoiceDictationV2StreamClient { _, _ -> ws },
                scope = backgroundScope,
                audioRecorderProvider = { rec },
                nowMillis = { testScheduler.currentTime },
                onOutcomeReport = { outcomes += it },
                privacyModeProvider = { RaftPrivacyMode.Off },
                clientPlatformProvider = { VoiceFeedbackClientPlatform.Mobile },
                onSessionTelemetry = { _, summary -> telemetry += summary },
            )

        assertFalse(controller.shouldWaitForSubmitFlush())
        controller.start(serverId = "srv-1", channelId = "ch-1", baseText = "", onComposerUpdate = { updates += it })
        runCurrent()
        ws.pushText("""{"deck":"ready"}""")
        ws.pushText("""{"deck":"text","text":"Ship this","stable_len":9}""")
        runCurrent()

        // Immediately after text change (<= 600 ms) with provisionalRange == null: shouldWaitForSubmitFlush() == true!
        assertNull(controller.state.value.provisionalRange)
        assertTrue(controller.shouldWaitForSubmitFlush())

        // Wait 601 ms with quiet ambient audio -> settled -> 0 ms path.
        rec.emitChunk(pcm16Sample(650)) // RMS ~0.0198 < 0.022
        advanceTimeBy(601L)
        assertFalse(controller.shouldWaitForSubmitFlush())

        // Speech activity >= 0.022 re-arms short wait even while provisionalRange == null.
        rec.emitChunk(pcm16Sample(800)) // RMS ~0.0244 >= 0.022
        assertTrue(controller.shouldWaitForSubmitFlush())

        val flushJob = async { controller.awaitSubmitFlush() }
        runCurrent()
        // Mic exited Listening to neutral Finishing spinner ring even with provisionalRange == null!
        assertEquals(VoiceDictationV2Phase.Idle, controller.state.value.phase)
        assertTrue(controller.state.value.awaitingSubmitFinal)
        assertTrue(controller.state.value.isFinishing)
        assertTrue(controller.isAwaitingSubmitFinal())
        assertEquals(0, controller.state.value.keptRecordings)
        assertEquals(1, rec.stopCalls)
        // 2 earlier chunks (650, 800) + 1 flushed tailChunk on stop.
        assertEquals(3, ws.sentBinary.size)
        assertTrue(ws.sentBinary.last().contentEquals(tailChunk))
        assertTrue(ws.sentText.any { """"deck":"stop"""" in it })

        // Re-entrancy guard rejects duplicate submit while pending.
        assertFalse(controller.awaitSubmitFlush())

        // Tail words arrive and server finishes before 700 ms.
        advanceTimeBy(120L)
        ws.pushText("""{"deck":"text","text":"Ship this now.","stable_len":14,"refined":true}""")
        ws.pushText("""{"deck":"done"}""")
        runCurrent()

        assertTrue(flushJob.await())
        assertFalse(controller.state.value.awaitingSubmitFinal)
        assertFalse(controller.state.value.isFinishing)
        assertEquals("Ship this now.", updates.last().composerText)
        assertEquals(1, telemetry.size)
        assertEquals(VoiceDictationStopReason.Submit, telemetry.single().stoppedBy)

        controller.reportComposerSubmitted("Ship this now.")
        assertEquals(1, outcomes.size)
        assertEquals(false, outcomes.single().clientMetrics.sentBeforeRefineDone)
    }

    @Test
    fun timeoutAndWsErrorDuringSubmitFlushSuppressErrorBannerAndReportSentBeforeRefineDone() = runTest {
        // 1. 700 ms ceiling
        val ws1 = FakeSocket()
        val rec1 = FakeRecorder()
        val telemetry1 = mutableListOf<VoiceDictationSessionSummary>()
        val outcomes1 = mutableListOf<VoiceDictationOutcomeReport>()
        val c1 =
            VoiceDictationV2Controller(
                permitApi = FakePermitApi(samplePermitOutcome("jti_flush_timeout")),
                streamConnector = VoiceDictationV2StreamClient { _, _ -> ws1 },
                scope = backgroundScope,
                audioRecorderProvider = { rec1 },
                nowMillis = { testScheduler.currentTime },
                onOutcomeReport = { outcomes1 += it },
                privacyModeProvider = { RaftPrivacyMode.Off },
                clientPlatformProvider = { VoiceFeedbackClientPlatform.Mobile },
                onSessionTelemetry = { _, summary -> telemetry1 += summary },
            )
        c1.start(serverId = "srv-1", baseText = "", onComposerUpdate = {})
        runCurrent()
        ws1.pushText("""{"deck":"ready"}""")
        ws1.pushText("""{"deck":"text","text":"Pending tail","stable_len":0}""")
        runCurrent()

        val flush1 = async { c1.awaitSubmitFlush() }
        runCurrent()
        assertTrue(c1.state.value.awaitingSubmitFinal)
        advanceTimeBy(VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS)
        runCurrent()

        assertTrue(flush1.await())
        assertFalse(c1.state.value.awaitingSubmitFinal)
        assertNull(c1.state.value.error)
        assertEquals(listOf(1000 to VOICE_DICTATION_CLOSE_REASON_SUBMIT), ws1.closeEvents)
        assertEquals(VoiceDictationStopReason.Submit, telemetry1.single().stoppedBy)
        c1.reportComposerSubmitted("Pending tail")
        assertEquals(true, outcomes1.single().clientMetrics.sentBeforeRefineDone)

        // 2. WS error during submit flush suppresses error banner & releases with shouldSend = true
        val ws2 = FakeSocket()
        val rec2 = FakeRecorder()
        val telemetry2 = mutableListOf<VoiceDictationSessionSummary>()
        val outcomes2 = mutableListOf<VoiceDictationOutcomeReport>()
        val c2 =
            VoiceDictationV2Controller(
                permitApi = FakePermitApi(samplePermitOutcome("jti_flush_error")),
                streamConnector = VoiceDictationV2StreamClient { _, _ -> ws2 },
                scope = backgroundScope,
                audioRecorderProvider = { rec2 },
                nowMillis = { testScheduler.currentTime },
                onOutcomeReport = { outcomes2 += it },
                privacyModeProvider = { RaftPrivacyMode.Off },
                clientPlatformProvider = { VoiceFeedbackClientPlatform.Mobile },
                onSessionTelemetry = { _, summary -> telemetry2 += summary },
            )
        c2.start(serverId = "srv-1", baseText = "", onComposerUpdate = {})
        runCurrent()
        ws2.pushText("""{"deck":"ready"}""")
        ws2.pushText("""{"deck":"text","text":"Keep visible","stable_len":0}""")
        runCurrent()

        val flush2 = async { c2.awaitSubmitFlush() }
        runCurrent()
        ws2.pushText("""{"deck":"error","code":"unavailable","message":"boom"}""")
        runCurrent()

        assertTrue(flush2.await())
        assertNull(c2.state.value.error)
        assertFalse(c2.state.value.awaitingSubmitFinal)
        assertEquals(VoiceDictationStopReason.Submit, telemetry2.single().stoppedBy)
        c2.reportComposerSubmitted("Keep visible")
        assertEquals(true, outcomes2.single().clientMetrics.sentBeforeRefineDone)
    }

    @Test
    fun controllerCancelsSubmitFlushOnEscManualEditOwnerChangeAndMicRestart() = runTest {
        suspend fun createPendingController(
            updates: MutableList<VoiceDictationComposerUpdate> = mutableListOf(),
        ): Pair<VoiceDictationV2Controller, FakeSocket> {
            val ws = FakeSocket()
            val rec = FakeRecorder()
            val controller =
                VoiceDictationV2Controller(
                    permitApi = FakePermitApi(samplePermitOutcome()),
                    streamConnector = VoiceDictationV2StreamClient { _, _ -> ws },
                    scope = backgroundScope,
                    audioRecorderProvider = { rec },
                    nowMillis = { testScheduler.currentTime },
                )
            controller.start(serverId = "srv-1", channelId = "ch-1", baseText = "", onComposerUpdate = { updates += it })
            runCurrent()
            ws.pushText("""{"deck":"ready"}""")
            ws.pushText("""{"deck":"text","text":"Draft words","stable_len":0}""")
            runCurrent()
            return controller to ws
        }

        // 1. Esc cancels submit flush without losing composer text.
        val updatesEsc = mutableListOf<VoiceDictationComposerUpdate>()
        val (cEsc, _) = createPendingController(updatesEsc)
        val escJob = async { cEsc.awaitSubmitFlush() }
        runCurrent()
        assertTrue(cEsc.cancelSubmitFlush(VoiceDictationStopReason.Esc))
        assertFalse(escJob.await())
        assertFalse(cEsc.state.value.awaitingSubmitFinal)
        assertEquals(listOf("Draft words"), updatesEsc.map { it.composerText })

        // 2. Manual user edit cancels submit flush, while same-text echo does NOT cancel it.
        val updatesEdit = mutableListOf<VoiceDictationComposerUpdate>()
        val (cEdit, wsEdit) = createPendingController(updatesEdit)
        val editJob = async { cEdit.awaitSubmitFlush() }
        runCurrent()
        cEdit.onUserEditedComposer("Draft words") // identical text echo -> stays pending
        assertTrue(cEdit.isAwaitingSubmitFinal())
        cEdit.onUserEditedComposer("Draft words edited") // real manual edit -> cancels submit flush
        runCurrent()
        assertFalse(editJob.await())
        assertFalse(cEdit.state.value.awaitingSubmitFinal)
        wsEdit.pushText("""{"deck":"text","text":"Late overwrite","stable_len":14}""")
        runCurrent()
        assertEquals(listOf("Draft words"), updatesEdit.map { it.composerText })

        // 3. Owner change cancels submit flush.
        val (cOwner, _) = createPendingController()
        val ownerJob = async { cOwner.awaitSubmitFlush() }
        runCurrent()
        cOwner.onOwnerChanged(serverId = "srv-1", channelId = "ch-2")
        runCurrent()
        assertFalse(ownerJob.await())
        assertFalse(cOwner.state.value.awaitingSubmitFinal)

        // 4. Tapping mic again (start) cancels submit flush.
        val (cRestart, _) = createPendingController()
        val restartJob = async { cRestart.awaitSubmitFlush() }
        runCurrent()
        cRestart.start(serverId = "srv-1", channelId = "ch-1", baseText = "Draft words", onComposerUpdate = {})
        runCurrent()
        assertFalse(restartJob.await())
        assertFalse(cRestart.state.value.awaitingSubmitFinal)

        // 5. Already manually edited while Listening -> shouldWaitForSubmitFlush() is false (0 ms).
        val (cDetached, _) = createPendingController()
        cDetached.onUserEditedComposer("Draft words!")
        assertFalse(cDetached.shouldWaitForSubmitFlush())
    }
}
