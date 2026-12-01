package build.raft.app.data

import build.raft.app.data.generated.VoiceDictationClientPolicyDto
import build.raft.app.data.generated.VoiceDictationPermitModeDto
import build.raft.realtime.socket.RaftWebSocketFrame
import build.raft.realtime.socket.RaftWebSocketSession
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Weak-network whole-utterance HTTP fallback (`#wg-live:#42`, slock #17767, raft-deck #2722). */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceDictationHttpFallbackTest {
    // ---------------------------------------------------------------------
    // Framing
    // ---------------------------------------------------------------------

    @Test
    fun opusFramesAreU16BigEndianLengthPrefixedAndRejectOversizedPackets() {
        val small = byteArrayOf(1, 2, 3)
        val big = ByteArray(300) { (it % 7).toByte() }
        val packed = assertNotNull(packVoiceDictationOpusFrames(listOf(small, big)))
        assertEquals(2 + 3 + 2 + 300, packed.size)
        assertContentEquals(byteArrayOf(0x00, 0x03, 1, 2, 3), packed.copyOfRange(0, 5))
        // 300 = 0x012C, big-endian.
        assertEquals(0x01.toByte(), packed[5])
        assertEquals(0x2C.toByte(), packed[6])
        assertContentEquals(big, packed.copyOfRange(7, packed.size))

        assertNull(packVoiceDictationOpusFrames(emptyList()))
        assertNull(packVoiceDictationOpusFrames(listOf(ByteArray(0))))
        assertNull(packVoiceDictationOpusFrames(listOf(ByteArray(VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES + 1))))
        assertNotNull(packVoiceDictationOpusFrames(listOf(ByteArray(VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES))))
    }

    @Test
    fun opusRetentionBuildsFramedBodyWithoutSampleRateHeader() {
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Opus, inputSampleRateHz = 16_000)
        assertTrue(retained.appendPcm(ByteArray(3_200)))
        assertTrue(retained.appendOpusPackets(listOf(byteArrayOf(9, 9), byteArrayOf(8))))
        val request = assertNotNull(retained.buildRequest(VoiceDictationFallbackReason.StopTimeout, supersedesSessionId = "ws-1"))
        assertEquals(VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES, request.contentType)
        assertContentEquals(byteArrayOf(0, 2, 9, 9, 0, 1, 8), request.body)
        assertEquals(
            listOf(
                VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to "stop_timeout",
                VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION to "ws-1",
            ),
            request.headers,
        )
        assertEquals(100L, retained.bufferedMs)
        // A packet the endpoint would refuse makes the segment unusable instead of silently cutting it.
        assertFalse(retained.appendOpusPackets(listOf(ByteArray(VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES + 1))))
        assertTrue(retained.failed)
        assertNull(retained.buildRequest(VoiceDictationFallbackReason.StopTimeout, supersedesSessionId = null))
    }

    // ---------------------------------------------------------------------
    // Header selection per reason
    // ---------------------------------------------------------------------

    @Test
    fun supersedesHeaderOnlyForEstablishedWebSocketSessions() {
        val ws = "abcdefghijklmnopqrstuv"
        assertEquals(ws, voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, ws))
        assertEquals(ws, voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.StopTimeout, VoiceDictationFallbackReason.StopTimeout, ws))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.ConnectFailed, VoiceDictationFallbackReason.ConnectFailed, ws))
        // A manual retry follows the original failure.
        assertEquals(ws, voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.ManualRetry, VoiceDictationFallbackReason.MidStreamDrop, ws))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.ManualRetry, VoiceDictationFallbackReason.ConnectFailed, ws))
        // No id, blank id, or an id that cannot be a header value: no header.
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, null))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, "  "))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, "a\nb"))
    }

    @Test
    fun headersCarryReasonAndSampleRateOnlyForPcm() {
        assertEquals(
            listOf(
                VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to "connect_failed",
                VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE to "16000",
            ),
            buildVoiceDictationHttpFallbackHeaders(VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM, VoiceDictationFallbackReason.ConnectFailed, null, 16_000),
        )
        assertEquals(
            listOf(
                VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to "manual_retry",
                VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION to "s1",
            ),
            buildVoiceDictationHttpFallbackHeaders(VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES, VoiceDictationFallbackReason.ManualRetry, "s1", 16_000),
        )
        assertEquals(
            listOf("connect_failed", "mid_stream_drop", "stop_timeout", "manual_retry"),
            VoiceDictationFallbackReason.entries.map { it.wire },
        )
    }

    // ---------------------------------------------------------------------
    // Gating
    // ---------------------------------------------------------------------

    @Test
    fun httpFallbackGateFailsClosedWhenMissingOrMalformed() {
        val json = Json { ignoreUnknownKeys = true }
        fun policyOf(raw: String) =
            resolveVoiceDictationClientPolicy(json.decodeFromString(VoiceDictationClientPolicyDto.serializer(), raw))
        assertTrue(policyOf("""{"httpFallback":true}""").httpFallback)
        assertFalse(policyOf("""{"httpFallback":false}""").httpFallback)
        assertFalse(policyOf("""{}""").httpFallback)
        assertFalse(policyOf("""{"httpFallback":"true"}""").httpFallback)
        assertFalse(policyOf("""{"httpFallback":1}""").httpFallback)
        assertFalse(resolveVoiceDictationClientPolicy(dto = null).httpFallback)

        val cache = VoiceDictationHttpFallbackGateCache()
        assertFalse(cache.lastKnown("srv"))
        cache.record("srv", httpFallback = true, opusAllowed = true)
        assertTrue(cache.lastKnown("srv"))
        assertTrue(cache.lastKnownOpusAllowed("srv"))
        cache.recordDisabled("srv")
        assertFalse(cache.lastKnown("srv"))
    }

    @Test
    fun httpPermitRequestAndParseUseModeHttpAndHttpsUrlOnly() {
        val body = buildVoiceDictationV2PermitRequestBody(language = "zh", mode = VoiceDictationPermitModeDto.Http)
        val obj = Json.parseToJsonElement(body).jsonObject
        assertEquals("http", obj["mode"]?.jsonPrimitive?.content)
        assertEquals("2", obj["v"]?.jsonPrimitive?.content)
        assertNull(Json.parseToJsonElement(buildVoiceDictationV2PermitRequestBody()).jsonObject["mode"])

        fun permitJson(url: String) =
            """
            {"permit":"hv2.k1.p.s","url":"$url","expiresAt":"2026-11-26T20:01:00.000Z","maxDurationSeconds":180,
             "quota":{"usedSeconds":1,"limitSeconds":7200,"remainingSeconds":7199,"resetsAt":"2026-11-27T00:00:00.000Z"},
             "fallbackUrl":"https://direct.example/v1/dictate","clientPolicy":{"httpFallback":true}}
            """.trimIndent()
        val http = assertNotNull(parseVoiceDictationV2Permit(permitJson("https://live.example/v1/dictate"), mode = VoiceDictationPermitModeDto.Http))
        assertEquals("https://live.example/v1/dictate", http.url)
        assertNull(http.fallbackUrl)
        assertTrue(http.clientPolicy.httpFallback)
        assertNull(parseVoiceDictationV2Permit(permitJson("wss://live.example/v1/stream"), mode = VoiceDictationPermitModeDto.Http))
        assertNull(parseVoiceDictationV2Permit(permitJson("https://live.example/v1/dictate")))
        assertFalse(isValidVoiceDictationHttpUrl("https://user:pw@live.example/v1/dictate"))
        assertFalse(isValidVoiceDictationHttpUrl("https://live.example/v1/dictate\n"))

        assertTrue(
            isVoiceDictationHttpFallbackDisabled(
                parseVoiceDictationV2PermitRefusal(
                    HomeNetworkResponse(
                        code = 404,
                        bodyText = """{"error":"off","code":"voice_dictation_http_fallback_disabled"}""",
                    ),
                ),
            ),
        )
    }

    // ---------------------------------------------------------------------
    // Retention caps and expiry
    // ---------------------------------------------------------------------

    @Test
    fun pcmRetentionCapsAtThreeMinutesAndReleaseZeroesTheAudio() {
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Pcm16, inputSampleRateHz = 16_000, ttlMs = 180_000L)
        val second = ByteArray(32_000) { 7 }
        repeat(180) { assertTrue(retained.appendPcm(second)) }
        assertEquals(180_000L, retained.bufferedMs)
        assertFalse(retained.appendPcm(ByteArray(2)))
        assertTrue(retained.capped)
        assertTrue(retained.uploadable)
        val request = assertNotNull(retained.buildRequest(VoiceDictationFallbackReason.ConnectFailed, supersedesSessionId = null))
        assertEquals(180 * 32_000, request.body.size)
        assertTrue(request.body.size <= VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES)
        request.wipe()
        assertTrue(request.body.all { it == 0.toByte() })

        retained.release()
        assertTrue(retained.released)
        assertFalse(retained.uploadable)
        assertEquals(0, retained.keptByteCount)
        assertNull(retained.buildRequest(VoiceDictationFallbackReason.ConnectFailed, supersedesSessionId = null))
        assertFalse(retained.appendPcm(second))
    }

    @Test
    fun pcmRetentionAtHighRatesCapsAtTheWireLimit() {
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Pcm16, inputSampleRateHz = 48_000)
        val chunk = ByteArray(96_000)
        var kept = 0
        while (retained.appendPcm(chunk)) kept += 1
        assertTrue(retained.capped)
        assertTrue(kept * chunk.size <= VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES)
    }

    @Test
    fun retentionTtlStartsAtEndOfRecordingAndIsNeverExtended() {
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Pcm16, inputSampleRateHz = 16_000, ttlMs = 180_000L)
        assertFalse(retained.isExpired(Long.MAX_VALUE - 1))
        retained.markEnded(1_000L)
        retained.markEnded(100_000L)
        assertEquals(181_000L, retained.expiresAtMs)
        assertFalse(retained.isExpired(180_999L))
        assertTrue(retained.isExpired(181_000L))
    }

    // ---------------------------------------------------------------------
    // Response classification
    // ---------------------------------------------------------------------

    @Test
    fun uploadAnswersAreClassified() {
        val ok =
            classifyVoiceDictationHttpUpload(
                VoiceDictationHttpUploadResponse(
                    200,
                    """{"text":"你好世界","raw_text":"你好 世界","duration_ms":14200,"refined":true,"session_id":"abcdefghijklmnopqrstuv"}""",
                ),
            )
        val transcript = assertIs<VoiceDictationHttpUploadOutcome.Ok>(ok).transcript
        assertEquals("你好世界", transcript.text)
        assertEquals("你好 世界", transcript.rawText)
        assertEquals(14_200L, transcript.durationMs)
        assertTrue(transcript.refined)

        fun err(status: Int, code: String) =
            classifyVoiceDictationHttpUpload(VoiceDictationHttpUploadResponse(status, """{"error":{"code":"$code","message":"x"}}"""))
        assertIs<VoiceDictationHttpUploadOutcome.TooLong>(err(413, "E_TOO_LARGE"))
        assertIs<VoiceDictationHttpUploadOutcome.TooLong>(err(400, "E_DURATION_EXCEEDED"))
        assertIs<VoiceDictationHttpUploadOutcome.QuotaExceeded>(err(429, "E_QUOTA"))
        assertIs<VoiceDictationHttpUploadOutcome.Retryable>(err(429, "E_BUSY"))
        assertIs<VoiceDictationHttpUploadOutcome.Retryable>(err(504, "E_TIMEOUT"))
        assertIs<VoiceDictationHttpUploadOutcome.Retryable>(err(502, "E_UPSTREAM"))
        assertIs<VoiceDictationHttpUploadOutcome.Rejected>(err(401, "E_PERMIT"))
        assertIs<VoiceDictationHttpUploadOutcome.Rejected>(err(400, "E_INVALID"))
        // A 200 without text is not a transcript.
        assertIs<VoiceDictationHttpUploadOutcome.Retryable>(
            classifyVoiceDictationHttpUpload(VoiceDictationHttpUploadResponse(200, """{"duration_ms":1}""")),
        )
    }

    @Test
    fun telemetryAttrsCarryFallbackFieldsOnlyWhenTheFallbackRan() {
        val base =
            VoiceDictationSessionMetrics(mode = VoiceDictationSessionMode.Hold, startedAtMs = 0L)
                .buildSummary(VoiceDictationStopReason.Button, finishingMs = 10L, errorCode = null, nowMs = 100L)
        val wsAttrs = voiceDictationSessionTraceAttrs(assertNotNull(base))
        assertEquals("ws", wsAttrs["transport"]?.jsonPrimitive?.content)
        assertNull(wsAttrs["fallback_reason"])
        assertNull(wsAttrs["fallback_result"])

        val fallback =
            base.copy(
                transport = VoiceDictationTransport.HttpFallback,
                fallbackReason = VoiceDictationFallbackReason.MidStreamDrop,
                fallbackAttempt = VoiceDictationFallbackAttempt.Auto,
                fallbackResult = VoiceDictationFallbackResult.DiscardedUserEdited,
                releaseToTextMs = 1_500L,
                bufferedMs = 42_000L,
            )
        val attrs = voiceDictationSessionTraceAttrs(fallback)
        assertEquals("http_fallback", attrs["transport"]?.jsonPrimitive?.content)
        assertEquals("mid_stream_drop", attrs["fallback_reason"]?.jsonPrimitive?.content)
        assertEquals("auto", attrs["fallback_attempt"]?.jsonPrimitive?.content)
        assertEquals("discarded_user_edited", attrs["fallback_result"]?.jsonPrimitive?.content)
        assertEquals("1500", attrs["release_to_text_ms"]?.jsonPrimitive?.content)
        assertEquals("42000", attrs["buffered_ms"]?.jsonPrimitive?.content)
    }

    // ---------------------------------------------------------------------
    // Controller: triggers, user-edited guard, retry entry expiry
    // ---------------------------------------------------------------------

    @Test
    fun midStreamDropKeepsRecordingAndUploadsTheWholeSegmentOnRelease() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", baseText = "Note: ", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 1 })
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"hello","stable_len":5}""")
        runCurrent()
        assertEquals("Note: hello", h.composer)

        // The WebSocket drops while the user is still talking: no forced stop.
        h.ws.closeFromServer()
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)
        assertNull(h.controller.state.value.error)
        assertEquals(0, h.recorder.stopCalls)
        h.recorder.emitChunk(ByteArray(3_200) { 2 })
        assertTrue(h.uploads.isEmpty())

        h.controller.stop()
        runCurrent()
        val upload = h.uploads.single()
        assertEquals("https://live.holt.botiverse.build/v1/dictate", upload.url)
        assertEquals("hv2.http.permit", upload.permit)
        assertEquals(VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM, upload.contentType)
        assertEquals("mid_stream_drop", upload.headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("ws-session-1", upload.headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals("16000", upload.headers[VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE])
        assertEquals(6_400, upload.bodySize)
        assertTrue(h.controller.state.value.fallbackUploading)

        h.answer(200, """{"text":"hello world","duration_ms":400,"refined":true,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("Note: hello world", h.composer)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        val summary = h.summaries.single()
        assertEquals(VoiceDictationTransport.HttpFallback, summary.transport)
        assertEquals(VoiceDictationFallbackReason.MidStreamDrop, summary.fallbackReason)
        assertEquals(VoiceDictationFallbackAttempt.Auto, summary.fallbackAttempt)
        assertEquals(VoiceDictationFallbackResult.Ok, summary.fallbackResult)
        assertEquals(200L, summary.bufferedMs)
        assertNotNull(summary.releaseToTextMs)
    }

    @Test
    fun connectFailureUsesLastKnownGateAndSendsNoSupersedeHeader() = runTest {
        val gate = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false) }
        val h =
            Harness(
                this,
                gateCache = gate,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error")),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)
        h.controller.stop()
        runCurrent()
        val upload = h.uploads.single()
        assertEquals("connect_failed", upload.headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertNull(upload.headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        h.answer(200, """{"text":"hi","duration_ms":50,"refined":false,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("hi", h.composer)
    }

    @Test
    fun fallbackOffKeepsTheOldFailurePathAndNeverUploads() = runTest {
        val h = Harness(this, httpFallbackPolicy = false)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertTrue(h.uploads.isEmpty())
        assertEquals(0, h.permitApi.httpPermitCalls)
        assertEquals(VoiceDictationTransport.Ws, h.summaries.single().transport)
    }

    @Test
    fun stopTimeoutUploadsTheWholeSegment() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200))
        runCurrent()
        h.controller.stop()
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        advanceTimeBy(VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS + 1L)
        runCurrent()
        val upload = h.uploads.single()
        assertEquals("stop_timeout", upload.headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("ws-session-1", upload.headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals(VOICE_DICTATION_CLOSE_REASON_FALLBACK, h.ws.lastCloseReason)
    }

    @Test
    fun lateAnswerNeverOverwritesAUserEditedDraft() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"half","stable_len":4}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        assertEquals(1, h.uploads.size)
        h.controller.onUserEditedComposer("half, and my own words")
        h.answer(200, """{"text":"the whole utterance","duration_ms":900,"refined":true,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("half", h.composer)
        assertEquals(VoiceDictationFallbackResult.DiscardedUserEdited, h.summaries.single().fallbackResult)
    }

    @Test
    fun failedAutoUploadShowsRetryEntryThatExpiresWithoutExtension() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"partial","stable_len":7}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        val releasedAt = testScheduler.currentTime
        h.controller.stop()
        runCurrent()
        // Known holt-live-dev 504 E_TIMEOUT: a failed attempt, never an automatic loop.
        h.answer(504, """{"error":{"code":"E_TIMEOUT","message":"timed out"}}""")
        runCurrent()
        val retry = assertNotNull(h.controller.state.value.fallbackRetry)
        assertEquals(releasedAt + VOICE_DICTATION_FALLBACK_RETENTION_TTL_MS, retry.expiresAtEpochMs)
        assertEquals("partial", h.composer)
        assertNull(h.controller.state.value.error)
        assertEquals(1, h.uploads.size)
        assertEquals(VoiceDictationFallbackResult.Failed, h.summaries.single().fallbackResult)

        // A manual retry two minutes later fails again: the entry stays, its expiry does not move.
        advanceTimeBy(120_000L)
        runCurrent()
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals("manual_retry", h.uploads[1].headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("ws-session-1", h.uploads[1].headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        h.answer(504, """{"error":{"code":"E_TIMEOUT","message":"timed out"}}""")
        runCurrent()
        assertEquals(retry, h.controller.state.value.fallbackRetry)

        advanceTimeBy(60_001L)
        runCurrent()
        assertNull(h.controller.state.value.fallbackRetry)
        assertEquals(VoiceDictationFallbackResult.Expired, h.summaries.last().fallbackResult)
        // Gone for good: a retry tap after expiry does nothing.
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals(2, h.uploads.size)
    }

    @Test
    fun manualRetryAppliesTextAndSendReleasesTheEntry() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        h.answer(503, """{"error":{"code":"E_NOT_CONFIGURED","message":"x"}}""")
        runCurrent()
        assertNotNull(h.controller.state.value.fallbackRetry)
        h.controller.retryFallbackTranscription()
        runCurrent()
        h.answer(200, """{"text":"done now","duration_ms":50,"refined":false,"session_id":"http-2"}""")
        runCurrent()
        assertEquals("done now", h.composer)
        assertNull(h.controller.state.value.fallbackRetry)
        val last = h.summaries.last()
        assertEquals(VoiceDictationFallbackAttempt.Manual, last.fallbackAttempt)
        assertEquals(VoiceDictationFallbackReason.ManualRetry, last.fallbackReason)
        assertEquals(VoiceDictationFallbackResult.Ok, last.fallbackResult)

        // Another failure, then Send: the entry and its audio go away at once.
        val h2 = Harness(this)
        h2.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h2.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h2.ws.closeFromServer()
        runCurrent()
        h2.recorder.emitChunk(ByteArray(1_600))
        h2.controller.stop()
        runCurrent()
        h2.answer(502, """{"error":{"code":"E_UPSTREAM","message":"x"}}""")
        runCurrent()
        assertNotNull(h2.controller.state.value.fallbackRetry)
        h2.controller.finishForSubmit()
        assertNull(h2.controller.state.value.fallbackRetry)
        assertEquals(VoiceDictationFallbackResult.DiscardedUserEdited, h2.summaries.last().fallbackResult)
    }

    @Test
    fun fallbackDisabledRefusalGivesUpOnlyTheUpload() = runTest {
        val h =
            Harness(
                this,
                httpPermit =
                    VoiceDictationV2PermitOutcome.Refused(
                        VoiceDictationV2PermitFailure.Failed(statusCode = 404, code = VOICE_DICTATION_HTTP_FALLBACK_DISABLED_CODE),
                    ),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"kept","stable_len":4}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        assertEquals("kept", h.composer)
        assertNull(h.controller.state.value.fallbackRetry)
        assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertFalse(h.gateCache.lastKnown("srv-1"))
        assertEquals(VoiceDictationFallbackResult.Failed, h.summaries.single().fallbackResult)
    }

    // ---------------------------------------------------------------------
    // Fakes
    // ---------------------------------------------------------------------

    private class RecordedUpload(
        val url: String,
        val permit: String,
        val contentType: String,
        val headers: Map<String, String>,
        val bodySize: Int,
        val answer: CompletableDeferred<VoiceDictationHttpUploadResponse>,
    )

    private class Harness(
        scope: TestScope,
        httpFallbackPolicy: Boolean = true,
        val gateCache: VoiceDictationHttpFallbackGateCache = VoiceDictationHttpFallbackGateCache(),
        wsPermit: VoiceDictationV2PermitOutcome? = null,
        httpPermit: VoiceDictationV2PermitOutcome? = null,
    ) {
        val ws = FakeWebSocketSession()
        val recorder = FakeRecorder()
        val uploads = mutableListOf<RecordedUpload>()
        val summaries = mutableListOf<VoiceDictationSessionSummary>()
        var composer: String? = null
        val permitApi =
            FakePermitApi(
                wsOutcome = wsPermit ?: permitOutcome("wss://live.holt.botiverse.build/v1/stream", httpFallbackPolicy, sessionId = "ws-session-1"),
                httpOutcome = httpPermit ?: permitOutcome("https://live.holt.botiverse.build/v1/dictate", httpFallback = true, sessionId = null, permit = "hv2.http.permit"),
            )
        val controller =
            VoiceDictationV2Controller(
                permitApi = permitApi,
                streamConnector = VoiceDictationV2StreamClient { _, _ -> ws },
                scope = scope.backgroundScope,
                audioRecorderProvider = { recorder },
                stopPostRollMs = 0L,
                nowMillis = { scope.testScheduler.currentTime },
                onSessionTelemetry = { _, s -> summaries += s },
                onDiagnosticLog = { _, _ -> },
                audioEncoderFactoryProvider = { null },
                encoderDispatcher = null,
                httpUploader =
                    VoiceDictationHttpUploader { url, permit, request ->
                        val answer = CompletableDeferred<VoiceDictationHttpUploadResponse>()
                        uploads +=
                            RecordedUpload(
                                url = url,
                                permit = permit,
                                contentType = request.contentType,
                                headers = request.headers.toMap(),
                                bodySize = request.body.size,
                                answer = answer,
                            )
                        answer.await()
                    },
                httpFallbackGateCache = gateCache,
            )

        fun answer(status: Int, body: String) {
            uploads.last().answer.complete(VoiceDictationHttpUploadResponse(status, body))
        }
    }

    private class FakePermitApi(
        val wsOutcome: VoiceDictationV2PermitOutcome,
        val httpOutcome: VoiceDictationV2PermitOutcome,
    ) : VoiceDictationV2PermitApi {
        var httpPermitCalls = 0

        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome = wsOutcome

        override suspend fun requestHttpFallbackPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome {
            httpPermitCalls += 1
            return httpOutcome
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
        var lastCloseReason: String? = null

        override suspend fun send(text: String) = Unit

        override suspend fun sendBinary(bytes: ByteArray) = Unit

        override suspend fun close(code: Int, reason: String) {
            lastCloseReason = reason
            toClient.close()
        }

        fun pushText(text: String) {
            toClient.trySend(RaftWebSocketFrame.Text(text))
        }

        fun closeFromServer() {
            toClient.close()
        }
    }

    private companion object {
        fun permitOutcome(
            url: String,
            httpFallback: Boolean,
            sessionId: String?,
            permit: String = "hv2.ws.permit",
        ): VoiceDictationV2PermitOutcome =
            VoiceDictationV2PermitOutcome.Issued(
                permit =
                    VoiceDictationV2Permit(
                        permit = permit,
                        url = url,
                        expiresAtIso = "2026-11-26T20:01:00.000Z",
                        expiresAtEpochMs = 1_795_723_260_000L,
                        maxDurationSeconds = 600,
                        quota =
                            VoiceDictationV2Quota(
                                usedSeconds = 120,
                                limitSeconds = 7200,
                                remainingSeconds = 7080,
                                resetsAtIso = "2026-11-27T00:00:00.000Z",
                            ),
                        sessionId = sessionId,
                        clientPolicy = ResolvedVoiceDictationClientPolicy(stopPostRollMs = 0L, httpFallback = httpFallback),
                    ),
            )
    }
}
