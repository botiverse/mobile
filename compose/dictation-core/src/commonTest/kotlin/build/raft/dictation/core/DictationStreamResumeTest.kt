@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.dictation.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Unit & virtual-time state machine tests for WS mid-stream disconnect-resume (`#wg-live:#85`,
 * `@holtjs/live@0.7.1`, `dictation-resume-protocol.md`).
 */
class DictationStreamResumeTest {
    private val testJson = Json { ignoreUnknownKeys = true }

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
        override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
        private val stopGate: CompletableDeferred<Unit>? = null,
    ) : DictationAudioSource {
        private var handler: ((ByteArray, Float?) -> Unit)? = null
        var stopCalls = 0

        override fun hasPermission(): Boolean = true

        override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult {
            handler = onChunk
            return DictationAudioStartResult.Started
        }

        override suspend fun stop() {
            stopCalls += 1
            stopGate?.await()
            handler = null
        }

        fun emit(pcm16: ByteArray, level: Float? = 0.5f) {
            handler?.invoke(pcm16, level)
        }
    }

    private class FakeHttpTransport(
        private val onPost: (url: String, headers: List<Pair<String, String>>, body: ByteArray) -> DictationHttpResponse,
    ) : DictationHttpTransport {
        val posts = mutableListOf<Triple<String, List<Pair<String, String>>, ByteArray>>()

        override suspend fun post(
            url: String,
            headers: List<Pair<String, String>>,
            body: ByteArray,
            timeoutMs: Long,
        ): DictationHttpResponse {
            posts += Triple(url, headers, body.copyOf())
            return onPost(url, headers, body)
        }

        override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
    }

    private fun pcmChunk(ms: Int = 100, tagByte: Byte = 1): ByteArray =
        ByteArray((ms * DICTATION_DEFAULT_SAMPLE_RATE_HZ * 2) / 1_000) { tagByte }

    private fun wsPermit(
        url: String = "wss://live.example.test/v1/stream",
        fallbackUrl: String? = null,
        streamResume: Boolean = true,
        httpFallback: Boolean = true,
        connectTimeoutMs: Long = 10_000L,
        fallbackAfterMs: Long = 4_000L,
        sessionId: String = "QmMIzPaI9yt4VZXTZXb_2Q",
        token: String = "hv2.k1.ws.sig",
    ): DictationPermit =
        DictationPermit(
            token = token,
            url = url,
            fallbackUrl = fallbackUrl,
            expiresAtMs = 1_000_000L,
            maxDurationSeconds = 600,
            sessionId = sessionId,
            policy =
                resolveDictationClientPolicy(
                    DictationClientPolicyInput(
                        connectTimeoutMs = connectTimeoutMs,
                        fallbackAfterMs = fallbackAfterMs,
                        httpFallback = httpFallback,
                        streamResume = streamResume,
                    ),
                    hasFallbackUrl = fallbackUrl != null,
                ),
        )

    private fun httpPermit(
        url: String = "https://live.example.test/v1/dictate",
        token: String = "hv2.k1.http.sig",
    ): DictationPermit =
        DictationPermit(
            token = token,
            url = url,
            expiresAtMs = 1_000_000L,
            maxDurationSeconds = 600,
            policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = true)),
        )

    // ---- Pure protocol, buffer & security tests ----

    @Test
    fun clientPolicyStreamResumeFailsClosedOnMissingNullAndNonBooleans() {
        assertFalse(resolveDictationClientPolicy(null).streamResume)
        assertFalse(resolveDictationClientPolicy(parseDictationClientPolicyInput(testJson.parseToJsonElement("{}"))).streamResume)
        assertFalse(resolveDictationClientPolicy(parseDictationClientPolicyInput(testJson.parseToJsonElement("""{"streamResume":false}"""))).streamResume)
        assertFalse(resolveDictationClientPolicy(parseDictationClientPolicyInput(testJson.parseToJsonElement("""{"streamResume":null}"""))).streamResume)
        assertFalse(resolveDictationClientPolicy(parseDictationClientPolicyInput(testJson.parseToJsonElement("""{"streamResume":"true"}"""))).streamResume)
        assertFalse(resolveDictationClientPolicy(parseDictationClientPolicyInput(testJson.parseToJsonElement("""{"streamResume":1}"""))).streamResume)
        assertTrue(resolveDictationClientPolicy(parseDictationClientPolicyInput(testJson.parseToJsonElement("""{"streamResume":true}"""))).streamResume)
    }

    @Test
    fun resumeBufferTracksTimelineTrimsZeroesReadsAndDetectsOverflow() {
        val buf = DictationResumeBuffer(maxMs = 10_000L, sampleRateHz = 16_000)
        val c1 = pcmChunk(ms = 100, tagByte = 11) // bytes 0..3199
        val c2 = pcmChunk(ms = 100, tagByte = 22) // bytes 3200..6399
        val c3 = pcmChunk(ms = 100, tagByte = 33) // bytes 6400..9599
        assertTrue(buf.push(c1))
        assertTrue(buf.push(c2))
        assertTrue(buf.push(c3))
        assertEquals(0L, buf.startByte)
        assertEquals(9_600L, buf.endByte)
        assertEquals(300L, buf.bufferedMs)
        assertEquals(300L, buf.peakMs)

        // Trim first 150 ms (4800 bytes): drops c1 and half of c2.
        buf.trimTo(4_800L)
        assertEquals(4_800L, buf.startByte)
        assertEquals(150L, buf.bufferedMs)
        assertEquals(300L, buf.peakMs)
        assertNull(buf.read(0L, 100))
        val slice = assertNotNull(buf.read(4_800L, 4_800))
        assertEquals(4_800, slice.size)
        assertEquals(22.toByte(), slice[0])
        assertEquals(22.toByte(), slice[1_599])
        assertEquals(33.toByte(), slice[1_600])
        assertEquals(33.toByte(), slice[4_799])

        // Fill up to 10_000 ms (320_000 bytes) then overflow.
        repeat(98) { assertTrue(buf.push(pcmChunk(ms = 100, tagByte = 44))) }
        assertFalse(buf.push(pcmChunk(ms = 100, tagByte = 55)))
        assertFalse(buf.overflowed)
        buf.clear(forGood = true)
        assertTrue(buf.overflowed)
        assertFalse(buf.push(pcmChunk(ms = 100, tagByte = 66)))
    }

    @Test
    fun priorTailRespects500CodePointsWithoutSplittingSurrogatePairs() {
        val emoji = "\uD83D\uDE00" // 1 code point, 2 UTF-16 code units
        val input = "A" + emoji.repeat(500)
        val tail = assertNotNull(dictationResumePriorTail(input, 500))
        assertEquals(emoji.repeat(500), tail)
        assertEquals(500, countDictationUnicodeCodePoints(tail))
        assertEquals(1_000, tail.length)
        assertNull(dictationResumePriorTail(""))
    }

    @Test
    fun backoffScheduleAndErrorClassificationMatchProtocol() {
        assertEquals(0L, dictationResumeBackoffMs(0, 0.0))
        assertEquals(0L, dictationResumeBackoffMs(0, 0.99))
        assertEquals(200L, dictationResumeBackoffMs(1, 0.0))
        assertEquals(250L, dictationResumeBackoffMs(1, 0.5))
        assertEquals(300L, dictationResumeBackoffMs(1, 1.0))
        assertEquals(1_000L, dictationResumeBackoffMs(2, 0.5))
        assertEquals(2_000L, dictationResumeBackoffMs(3, 0.5))
        assertEquals(4_000L, dictationResumeBackoffMs(4, 0.5))

        assertEquals(DictationResumeErrorVerdict.Retry, classifyDictationResumeError("resume_refused", DictationResumeRefusalReason.Store))
        assertEquals(DictationResumeErrorVerdict.Retry, classifyDictationResumeError("resume_refused", DictationResumeRefusalReason.PrevBusy))
        for (terminalWhy in listOf(
            DictationResumeRefusalReason.Disabled,
            DictationResumeRefusalReason.Token,
            DictationResumeRefusalReason.Expired,
            DictationResumeRefusalReason.Mismatch,
            DictationResumeRefusalReason.Max,
            DictationResumeRefusalReason.Replayed,
            DictationResumeRefusalReason.Overlap,
            null,
        )) {
            assertEquals(DictationResumeErrorVerdict.Hard, classifyDictationResumeError("resume_refused", terminalWhy), "why=$terminalWhy")
        }
        assertEquals(DictationResumeErrorVerdict.Hard, classifyDictationResumeError("quota_exceeded"))
        assertEquals(DictationResumeErrorVerdict.Hard, classifyDictationResumeError("session_limit_reached"))
        assertEquals(DictationResumeErrorVerdict.Hard, classifyDictationResumeError("protocol_error"))
        assertEquals(DictationResumeErrorVerdict.Resumable, classifyDictationResumeError("unavailable"))
        assertEquals(DictationResumeErrorVerdict.Resumable, classifyDictationResumeError("upstream_reset"))
    }

    @Test
    fun resumeTokenNeverLeaksIntoToStringOrSanitizedErrors() {
        val secret = "hrt1.k1.eyJzZWNyZXQiOjF9.c2lnbmF0dXJlU2VjcmV0"
        val req =
            DictationPermitRequest(
                mode = DictationPermitMode.Ws,
                purpose = DictationPermitPurpose.Resume,
                scopeKey = "srv-1",
                language = "en",
                resumeToken = secret,
            )
        val ready = DictationV2ServerFrame.Ready(sessionId = "QmMIzPaI9yt4VZXTZXb_2Q", wmMs = 100, rt = secret)
        val text = DictationV2ServerFrame.Text(text = "private speech", stableLen = 7, refined = false, finLen = 7, wmMs = 100, rt = secret)
        val startPayload = DictationResumeStartPayload(rt = secret, fromMs = 0, replayMs = 100, gapMs = 50, attempt = 1, priorChars = 14, priorTail = "private speech")
        val handoff = DictationResumeHandoff(lease = "QmMIzPaI9yt4VZXTZXb_2Q.r1", resumeToken = secret, attempts = 2)
        val httpReq =
            DictationHttpFallbackRequest(
                contentType = DICTATION_HTTP_CONTENT_TYPE_PCM,
                headers =
                    buildDictationHttpFallbackHeaders(
                        contentType = DICTATION_HTTP_CONTENT_TYPE_PCM,
                        reason = DictationFallbackReason.MidStreamDrop,
                        supersedesSessionId = "QmMIzPaI9yt4VZXTZXb_2Q.r1",
                        pcmSampleRateHz = 16_000,
                        resumeToken = secret,
                        resumeAttempts = 2,
                    ),
                body = ByteArray(4),
            )
        for (rendered in listOf(req.toString(), ready.toString(), text.toString(), startPayload.toString(), handoff.toString(), httpReq.toString())) {
            assertFalse(secret in rendered, "resumeToken leaked in: $rendered")
            assertFalse("hrt1." in rendered, "hrt1 prefix leaked in: $rendered")
            assertFalse("private speech" in rendered, "transcript leaked in: $rendered")
        }
        val sanitized = sanitizeDictationResumeSecrets("""Failed with resumeToken="$secret" and $secret""")
        assertNotNull(sanitized)
        assertFalse(secret in sanitized)
        assertFalse("hrt1." in sanitized)
    }

    // ---- Engine state machine tests ----

    @Test
    fun streamResumeDisabledByPolicyHasZeroBehaviorChangeAndNullOutcome() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val resumeEvents = mutableListOf<DictationEvent.ResumeStateChanged>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit(streamResume = false, httpFallback = false)) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev ->
                            if (ev is DictationEvent.SessionFinished) summaries += ev.summary
                            if (ev is DictationEvent.ResumeStateChanged) resumeEvents += ev
                        },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertEquals(1, sockets.size)
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"hrt1.k1.eyJ2IjoxfQ.c2ln"}""")
        runCurrent()
        audio.emit(pcmChunk(100, 1))
        runCurrent()
        // Drop WS: because clientPolicy.streamResume is false, zero resume attempt occurs.
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()

        assertEquals(1, sockets.size)
        assertTrue(resumeEvents.isEmpty())
        assertFalse(engine.state.value.reconnecting)
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        val summary = assertNotNull(summaries.singleOrNull())
        assertEquals(0, summary.resumes)
        assertEquals(0, summary.resumeAttempts)
        assertEquals(0L, summary.resumeReplayedMs)
        assertEquals(0L, summary.resumeBufferPeakMs)
        assertNull(summary.resumeOutcome)
    }

    @Test
    fun midStreamDropResumesReplaysFromWatermarkStitchesTextAndEmits7TraceFieldsWithZeroTokenLogging() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sig0"
        val rt1 = "hrt1.k1.eyJzZWciOjAsIndtIjo1MDB9.sig1"
        val rt2 = "hrt1.k1.eyJzZWciOjEsIndtIjo1MDB9.sig2"
        val sockets = mutableListOf<FakeSocket>()
        val permitRequests = mutableListOf<DictationPermitRequest>()
        val logs = mutableListOf<Pair<String, Map<String, Any?>>>()
        val delivered = mutableListOf<DictationTranscript>()
        val resumeEvents = mutableListOf<DictationEvent.ResumeStateChanged>()
        val summaries = mutableListOf<DictationSessionSummary>()
        val audio = FakeAudioSource()

        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            permitRequests += req
                            DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = true))
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        logger = DictationLogger { ev, fields -> logs += ev to fields },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev ->
                            if (ev is DictationEvent.ResumeStateChanged) resumeEvents += ev
                            if (ev is DictationEvent.SessionFinished) summaries += ev.summary
                        },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink { t ->
                delivered += t
                DictationApplyResult.Applied
            },
        )
        runCurrent()
        assertEquals(1, sockets.size)
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()

        // Emit 700 ms of PCM (chunks tagged 1..7, each 100 ms = 3200 bytes).
        for (i in 1..7) {
            audio.emit(pcmChunk(100, i.toByte()))
        }
        runCurrent()
        // Server commits up to wm_ms=500 ("hello", fin_len=5), partial tail " wor".
        sockets[0].pushText("""{"deck":"text","text":"hello wor","stable_len":5,"fin_len":5,"wm_ms":500,"rt":"$rt1"}""")
        runCurrent()
        assertEquals("hello wor", delivered.last().text)
        assertEquals(5, delivered.last().stableLen)

        // Unexpected WS drop! Mic stays alive, engine emits reconnecting and mints fresh permit with rt1.
        advanceTimeBy(100L)
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()

        assertEquals(0, audio.stopCalls, "mic must stay alive while reconnecting")
        assertTrue(engine.state.value.reconnecting)
        assertEquals(DictationResumeState.Reconnecting, resumeEvents.last().state)
        assertEquals(2, permitRequests.size)
        assertEquals(DictationPermitPurpose.Resume, permitRequests[1].purpose)
        assertEquals(rt1, permitRequests[1].resumeToken)
        assertEquals(2, sockets.size)

        // Check resume start frame sent on socket[1]: from_ms = max(0, 500 - 300) = 200, prior_chars=5, prior_tail="hello".
        val resumeStartJson = testJson.parseToJsonElement(sockets[1].sentTexts.single()).jsonObject
        val resumeObj = resumeStartJson.getValue("resume").jsonObject
        assertEquals(rt1, resumeObj.getValue("rt").jsonPrimitive.content)
        assertEquals(200L, resumeObj.getValue("from_ms").jsonPrimitive.long)
        assertEquals(500L, resumeObj.getValue("replay_ms").jsonPrimitive.long)
        assertEquals(1, resumeObj.getValue("attempt").jsonPrimitive.int)
        assertEquals(5, resumeObj.getValue("prior_chars").jsonPrimitive.int)
        assertEquals("hello", resumeObj.getValue("prior_tail").jsonPrimitive.content)

        // User keeps speaking 100 ms (tag 8) while reconnecting; must NOT be sent before ready!
        audio.emit(pcmChunk(100, 8.toByte()))
        runCurrent()
        assertTrue(sockets[1].sentBinaries.isEmpty(), "must not send audio before resumed ready")

        // Resumed `ready` arrives after 400 ms gap.
        advanceTimeBy(400L)
        sockets[1].pushText(
            """{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","seg":1,"lease":"QmMIzPaI9yt4VZXTZXb_2Q.r1","wm_ms":500,"rt":"$rt2"}""",
        )
        runCurrent()

        assertFalse(engine.state.value.reconnecting)
        assertEquals(DictationResumeState.Resumed, resumeEvents.last().state)
        assertEquals(400L, resumeEvents.last().gapMs)
        assertEquals(600L, resumeEvents.last().replayedMs) // 200..800 ms (chunks 3..8)

        // Verify replayed audio starts at byte 6400 (tag 3) through chunk 8 in order!
        val replayedTags = sockets[1].sentBinaries.map { it[0].toInt() }
        assertEquals(listOf(3, 4, 5, 6, 7, 8), replayedTags)

        // Token refresh frame with empty text must NOT clobber transcript.
        val deliveredCountBeforeRefresh = delivered.size
        sockets[1].pushText("""{"deck":"text","text":"","stable_len":0,"fin_len":0,"wm_ms":500,"rt":"$rt2"}""")
        runCurrent()
        assertEquals(deliveredCountBeforeRefresh, delivered.size)

        // Resumed segment text stitches onto keptPrefix ("hello") with offset stableLen!
        sockets[1].pushText("""{"deck":"text","text":" world","stable_len":6,"fin_len":6,"wm_ms":800}""")
        runCurrent()
        assertEquals("hello world", delivered.last().text)
        assertEquals(11, delivered.last().stableLen)

        // Finish cleanly.
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets[1].pushText("""{"deck":"done"}""")
        runCurrent()

        val summary = assertNotNull(summaries.singleOrNull())
        assertEquals(1, summary.resumes)
        assertEquals(1, summary.resumeAttempts)
        assertEquals(600L, summary.resumeReplayedMs)
        assertEquals(400L, summary.resumeGapMsTotal)
        assertEquals(400L, summary.resumeGapMsMax)
        assertTrue(summary.resumeBufferPeakMs >= 600L)
        assertEquals(DictationResumeOutcome.Resumed, summary.resumeOutcome)

        // Security invariant: zero logs contain any `hrt1.` resume token!
        for ((ev, fields) in logs) {
            val serialized = "$ev $fields"
            assertFalse("hrt1." in serialized, "resumeToken leaked in log: $serialized")
        }
    }

    @Test
    fun resumeWaitsAtLeast5SecondsForReadyEvenWhenConnectTimeoutIsShorter() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sig5s"
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = {
                            DictationPermitResult.Issued(
                                wsPermit(streamResume = true, connectTimeoutMs = 2_000L, fallbackAfterMs = 1_500L),
                            )
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev -> if (ev is DictationEvent.SessionFinished) summaries += ev.summary },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        audio.emit(pcmChunk(100, 1))
        runCurrent()
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()
        assertEquals(2, sockets.size)

        // Advance 4,200 ms (> 2,000 ms connectTimeoutMs, < 5,000 ms minimum resume ready wait).
        advanceTimeBy(4_200L)
        runCurrent()
        assertFalse(sockets[1].closed, "resume attempt must wait >= 5s for ready")
        assertEquals(2, sockets.size)

        sockets[1].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","seg":1,"lease":"QmMIzPaI9yt4VZXTZXb_2Q.r1","wm_ms":0}""")
        runCurrent()
        assertFalse(engine.state.value.reconnecting)
        engine.stop()
        runCurrent()
        sockets[1].pushText("""{"deck":"done"}""")
        runCurrent()
        assertEquals(DictationResumeOutcome.Resumed, summaries.single().resumeOutcome)
        assertEquals(1, summaries.single().resumes)
    }

    @Test
    fun retryableRefusalsBackoffAndSucceedWhileTerminalMaxGivesUpToHttpFallbackWithResumeHeaders() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigRetry"
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val httpTransport =
            FakeHttpTransport { _, _, _ ->
                DictationHttpResponse(
                    status = 200,
                    bodyText = """{"text":"fallback text","duration_ms":200,"refined":false,"session_id":"http_sess_00000001"}""",
                )
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                DictationPermitResult.Issued(httpPermit())
                            } else {
                                DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = true))
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache =
                            DictationHttpFallbackGateCache().apply {
                                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = testScheduler.currentTime)
                            },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev -> if (ev is DictationEvent.SessionFinished) summaries += ev.summary },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = true, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        audio.emit(pcmChunk(100, 1))
        runCurrent()
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()

        // Attempt 1: retryable `prev_busy`.
        assertEquals(2, sockets.size)
        sockets[1].pushText("""{"deck":"error","code":"resume_refused","why":"prev_busy","message":"the previous stream is still ending: try again"}""")
        runCurrent()
        assertTrue(engine.state.value.reconnecting)

        // Backoff 250 ms -> Attempt 2: retryable `store`.
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(3, sockets.size)
        sockets[2].pushText("""{"deck":"error","code":"resume_refused","why":"store","message":"try again"}""")
        runCurrent()
        assertTrue(engine.state.value.reconnecting)

        // Backoff 1000 ms -> Attempt 3: terminal `max` -> gives up immediately!
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(4, sockets.size)
        sockets[3].pushText("""{"deck":"error","code":"resume_refused","why":"max","message":"too many resumes for this session"}""")
        runCurrent()

        assertFalse(engine.state.value.reconnecting)
        // Terminal `max` gives up WS resume and keeps recording locally for HTTP fallback until stop.
        assertEquals(0, audio.stopCalls)
        engine.stop(DictationStopReason.Button)
        runCurrent()
        assertEquals(1, audio.stopCalls)

        assertEquals(1, httpTransport.posts.size)
        val headers = httpTransport.posts[0].second.toMap()
        assertEquals("mid_stream_drop", headers[DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("QmMIzPaI9yt4VZXTZXb_2Q", headers[DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals(rt0, headers[DICTATION_HTTP_HEADER_RESUME_TOKEN])
        assertEquals("3", headers[DICTATION_HTTP_HEADER_RESUME_ATTEMPTS])

        val summary = assertNotNull(summaries.lastOrNull())
        assertEquals(3, summary.resumeAttempts)
        assertEquals(DictationResumeOutcome.GaveUpRefused, summary.resumeOutcome)
    }

    @Test
    fun stopWhileReconnectingImmediatelyHandsOffToHttpFallbackWithLeaseTokenAndAttempts() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigStop0"
        val rt1 = "hrt1.k1.eyJzZWciOjEsIndtIjo1MDB9.sigStop1"
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val httpTransport =
            FakeHttpTransport { _, _, _ ->
                DictationHttpResponse(
                    status = 200,
                    bodyText = """{"text":"stopped while reconnecting","duration_ms":300,"refined":false,"session_id":"http_sess_00000002"}""",
                )
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                DictationPermitResult.Issued(httpPermit())
                            } else {
                                DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = true))
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache =
                            DictationHttpFallbackGateCache().apply {
                                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = testScheduler.currentTime)
                            },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev -> if (ev is DictationEvent.SessionFinished) summaries += ev.summary },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = true, enableCodecProbe = false, stopPostRollMs = 300L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        audio.emit(pcmChunk(100, 1))
        runCurrent()

        // First drop resumes cleanly to segment 1 (lease = QmMIzPaI9yt4VZXTZXb_2Q.r1, token = rt1).
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()
        sockets[1].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","seg":1,"lease":"QmMIzPaI9yt4VZXTZXb_2Q.r1","wm_ms":0,"rt":"$rt1"}""")
        runCurrent()

        // Second drop enters reconnecting; attempt 1 (total attempts = 2) is waiting for ready.
        sockets[1].closeFromServer(1006, unexpected = true)
        runCurrent()
        assertTrue(engine.state.value.reconnecting)
        assertEquals(3, sockets.size)

        // User taps Stop while reconnecting: must NOT wait for 12s budget or 300ms post-roll!
        val stopAt = testScheduler.currentTime
        engine.stop(DictationStopReason.Button)
        runCurrent()

        assertEquals(stopAt, testScheduler.currentTime, "stop while reconnecting must hand off immediately")
        assertFalse(engine.state.value.reconnecting)
        assertEquals(1, httpTransport.posts.size)
        val headers = httpTransport.posts[0].second.toMap()
        assertEquals("mid_stream_drop", headers[DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("QmMIzPaI9yt4VZXTZXb_2Q.r1", headers[DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals(rt1, headers[DICTATION_HTTP_HEADER_RESUME_TOKEN])
        assertEquals("2", headers[DICTATION_HTTP_HEADER_RESUME_ATTEMPTS])
        assertEquals(DictationResumeOutcome.UserStopped, summaries.last().resumeOutcome)
    }

    @Test
    fun budgetExhaustionOverflowAndPostReadyHardErrorRecordExactResumeOutcomes() = runTest {
        // 1. Budget exhaustion -> gave_up_budget.
        run {
            val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigBudget"
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = false)) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            clock = DictationClock { testScheduler.currentTime },
                            onEvent = { ev -> if (ev is DictationEvent.SessionFinished) summaries += ev.summary },
                            resumeRandom = { 0.5 },
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, resumeBudgetMs = 1_500L),
                    scope = backgroundScope,
                )
            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
            runCurrent()
            audio.emit(pcmChunk(100, 1))
            runCurrent()
            sockets[0].closeFromServer(1006, unexpected = true)
            runCurrent()
            assertTrue(engine.state.value.reconnecting)
            advanceTimeBy(1_500L)
            runCurrent()
            assertFalse(engine.state.value.reconnecting)
            assertEquals(DictationResumeOutcome.GaveUpBudget, summaries.single().resumeOutcome)
        }

        // 2. Buffer overflow while reconnecting -> overflow.
        run {
            val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigOverflow"
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = false)) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            clock = DictationClock { testScheduler.currentTime },
                            onEvent = { ev -> if (ev is DictationEvent.SessionFinished) summaries += ev.summary },
                            resumeRandom = { 0.5 },
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, resumeMaxBufferMs = 10_000L),
                    scope = backgroundScope,
                )
            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
            runCurrent()
            audio.emit(pcmChunk(100, 1))
            runCurrent()
            sockets[0].closeFromServer(1006, unexpected = true)
            runCurrent()
            assertTrue(engine.state.value.reconnecting)
            // Push > 10_000 ms while reconnecting to trigger overflow.
            repeat(101) { audio.emit(pcmChunk(100, 2)) }
            runCurrent()
            assertFalse(engine.state.value.reconnecting)
            assertEquals(DictationResumeOutcome.Overflow, summaries.single().resumeOutcome)
        }

        // 3. Post-ready hard error (`quota_exceeded`) -> hard_error (zero resume attempts).
        run {
            val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigHard"
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val summaries = mutableListOf<DictationSessionSummary>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = true)) },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            clock = DictationClock { testScheduler.currentTime },
                            onEvent = { ev -> if (ev is DictationEvent.SessionFinished) summaries += ev.summary },
                            resumeRandom = { 0.5 },
                        ),
                    config = DictationConfig(enableHttpFallback = true, enableCodecProbe = false),
                    scope = backgroundScope,
                )
            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
            runCurrent()
            sockets[0].pushText("""{"deck":"error","code":"quota_exceeded","message":"daily quota exceeded"}""")
            runCurrent()
            assertEquals(1, sockets.size)
            assertEquals(DictationResumeOutcome.HardError, summaries.single().resumeOutcome)
            assertEquals(0, summaries.single().resumeAttempts)
        }
    }

    @Test
    fun resumedSegmentDoneWithoutTextDropsOldPartialTailAndKeepsCommittedPrefix() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigTail0"
        val rt1 = "hrt1.k1.eyJzZWciOjAsIndtIjo1MDB9.sigTail1"
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val delivered = mutableListOf<DictationTranscript>()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = false)) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = DictationClock { testScheduler.currentTime },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink { t ->
                delivered += t
                DictationApplyResult.Applied
            },
        )
        runCurrent()
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        repeat(6) { audio.emit(pcmChunk(100, 1)) }
        runCurrent()
        sockets[0].pushText("""{"deck":"text","text":"kept partial","stable_len":4,"fin_len":4,"wm_ms":500,"rt":"$rt1"}""")
        runCurrent()
        assertEquals("kept partial", delivered.last().text)

        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()
        sockets[1].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","seg":1,"lease":"QmMIzPaI9yt4VZXTZXb_2Q.r1","wm_ms":500}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets[1].pushText("""{"deck":"done"}""")
        runCurrent()

        assertEquals("kept", delivered.last().text)
        assertEquals(4, delivered.last().stableLen)
    }

    @Test
    fun parseServerFrameRejectsWmMsAboveMaxFromMsCapAndPreventsByteOverflow() = runTest {
        val validReady =
            parseDictationV2ServerFrame(
                """{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":$DICTATION_RESUME_MAX_FROM_MS}""",
            ) as? DictationV2ServerFrame.Ready
        assertEquals(DICTATION_RESUME_MAX_FROM_MS, assertNotNull(validReady).wmMs)

        val validText =
            parseDictationV2ServerFrame(
                """{"deck":"text","text":"ok","stable_len":2,"wm_ms":$DICTATION_RESUME_MAX_FROM_MS}""",
            ) as? DictationV2ServerFrame.Text
        assertEquals(DICTATION_RESUME_MAX_FROM_MS, assertNotNull(validText).wmMs)

        val invalidWmValues =
            listOf(
                "${DICTATION_RESUME_MAX_FROM_MS + 1L}",
                "${Long.MAX_VALUE}",
                "99999999999999999999999",
                "-1",
                "12.5",
                "\"500\"",
            )
        for (rawWm in invalidWmValues) {
            val ready =
                parseDictationV2ServerFrame(
                    """{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":$rawWm}""",
                ) as? DictationV2ServerFrame.Ready
            assertNull(assertNotNull(ready).wmMs, "ready wm_ms=$rawWm must be rejected")

            val text =
                parseDictationV2ServerFrame(
                    """{"deck":"text","text":"ok","stable_len":2,"wm_ms":$rawWm}""",
                ) as? DictationV2ServerFrame.Text
            assertNull(assertNotNull(text).wmMs, "text wm_ms=$rawWm must be rejected")
        }

        // Direct ms->byte helper also saturates cleanly without signed Long overflow/wrap.
        val hugeBytes = dictationResumeMsToByte(Long.MAX_VALUE, sampleRateHz = 48_000)
        assertTrue(hugeBytes >= 0L, "ms->byte must never wrap negative: $hugeBytes")
        assertEquals(0L, hugeBytes % DICTATION_PCM16_BYTES_PER_SAMPLE)

        // End-to-end: a text frame with huge overflow wm_ms must not corrupt the stored watermark.
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigWm0"
        val rt1 = "hrt1.k1.eyJzZWciOjAsIndtIjo1MDB9.sigWm1"
        val rt2 = "hrt1.k1.eyJzZWciOjAsIndtIjo5OTl9.sigWm2"
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = false)) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = DictationClock { testScheduler.currentTime },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        repeat(6) { audio.emit(pcmChunk(100, 1)) }
        runCurrent()
        sockets[0].pushText("""{"deck":"text","text":"hello","stable_len":5,"fin_len":5,"wm_ms":500,"rt":"$rt1"}""")
        runCurrent()
        // Huge wm_ms is rejected at parse (wmMs == null), so watermark stays at 500 ms.
        sockets[0].pushText("""{"deck":"text","text":"hello there","stable_len":5,"fin_len":5,"wm_ms":${Long.MAX_VALUE},"rt":"$rt2"}""")
        runCurrent()
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()

        assertEquals(2, sockets.size)
        val resumeObj = testJson.parseToJsonElement(sockets[1].sentTexts.single()).jsonObject.getValue("resume").jsonObject
        assertEquals(200L, resumeObj.getValue("from_ms").jsonPrimitive.long)
    }

    @Test
    fun fallbackAfterResumedReadyWithoutTokenSupersedesResumedLeaseWithoutSpentToken() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigNoRt0"
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val httpTransport =
            FakeHttpTransport { _, _, _ ->
                DictationHttpResponse(
                    status = 200,
                    bodyText = """{"text":"final segment fallback","duration_ms":300,"refined":false,"session_id":"http_sess_00000011"}""",
                )
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                DictationPermitResult.Issued(httpPermit())
                            } else {
                                DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = true))
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache =
                            DictationHttpFallbackGateCache().apply {
                                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = testScheduler.currentTime)
                            },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev -> if (ev is DictationEvent.SessionFinished) summaries += ev.summary },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = true, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        audio.emit(pcmChunk(100, 1))
        runCurrent()

        // First drop resumes cleanly to segment 1, whose `ready` carries NO `rt` (e.g. final allowed segment).
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()
        assertEquals(2, sockets.size)
        sockets[1].pushText(
            """{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","seg":1,"lease":"QmMIzPaI9yt4VZXTZXb_2Q.r1","wm_ms":100}""",
        )
        runCurrent()
        assertFalse(engine.state.value.reconnecting)

        // Segment 1 receives more audio, then drops -> cannot resume again (rt is null), enters HTTP fallback.
        advanceTimeBy(600L)
        audio.emit(pcmChunk(100, 2))
        runCurrent()
        sockets[1].closeFromServer(1006, unexpected = true)
        runCurrent()
        assertEquals(2, sockets.size, "no extra WS resume attempt when resumed ready carried no rt")

        engine.stop(DictationStopReason.Button)
        runCurrent()

        assertEquals(1, httpTransport.posts.size)
        val headers = httpTransport.posts[0].second.toMap()
        assertEquals("mid_stream_drop", headers[DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("QmMIzPaI9yt4VZXTZXb_2Q.r1", headers[DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertFalse(
            DICTATION_HTTP_HEADER_RESUME_TOKEN in headers,
            "spent segment-0 token must not be carried into fallback after resumed ready without rt",
        )
        assertEquals("1", headers[DICTATION_HTTP_HEADER_RESUME_ATTEMPTS])

        val summary = assertNotNull(summaries.singleOrNull())
        assertEquals(1, summary.resumes)
        assertEquals(1, summary.resumeAttempts)
        assertEquals(DictationResumeOutcome.Resumed, summary.resumeOutcome)
        assertTrue(summary.resumeBufferPeakMs > 0L, "peak ms must be preserved when ring is cleared on enterHttpFallback")
    }

    @Test
    fun stopWhileReconnectingWithSuspendingRecorderStopStartsSingleFallbackWithoutUserCancelRace() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigRace0"
        val sockets = mutableListOf<FakeSocket>()
        val stopGate = CompletableDeferred<Unit>()
        val audio = FakeAudioSource(stopGate = stopGate)
        val delivered = mutableListOf<DictationTranscript>()
        val completedEvents = mutableListOf<DictationEvent.SessionCompleted>()
        val failedEvents = mutableListOf<DictationEvent.Failed>()
        val summaries = mutableListOf<DictationSessionSummary>()
        val httpTransport =
            FakeHttpTransport { _, _, _ ->
                DictationHttpResponse(
                    status = 200,
                    bodyText = """{"text":"stopped race free","duration_ms":200,"refined":false,"session_id":"http_sess_00000012"}""",
                )
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                DictationPermitResult.Issued(httpPermit())
                            } else {
                                DictationPermitResult.Issued(wsPermit(streamResume = true, httpFallback = true))
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache =
                            DictationHttpFallbackGateCache().apply {
                                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = testScheduler.currentTime)
                            },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev ->
                            when (ev) {
                                is DictationEvent.SessionCompleted -> completedEvents += ev
                                is DictationEvent.Failed -> failedEvents += ev
                                is DictationEvent.SessionFinished -> summaries += ev.summary
                                else -> Unit
                            }
                        },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = true, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink { t ->
                delivered += t
                DictationApplyResult.Applied
            },
        )
        runCurrent()
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        audio.emit(pcmChunk(100, 7))
        runCurrent()

        // Drop WS -> enters reconnecting and awaits resumed `ready` on socket[1].
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()
        assertTrue(engine.state.value.reconnecting)
        assertEquals(2, sockets.size)

        // Tap Stop while reconnecting; `stopRecorderOnce()` suspends on `stopGate`, allowing `runJob`
        // (woken from `resumeLoopJob` cancellation) to run to completion BEFORE `stop()` resumes!
        engine.stop(DictationStopReason.Button)
        runCurrent()

        assertEquals(1, audio.stopCalls)
        assertTrue(httpTransport.posts.isEmpty(), "runJob must not race stop() to start HTTP fallback")
        assertTrue(completedEvents.isEmpty(), "runJob must not complete session while stop() owns fallback handoff")
        assertTrue(failedEvents.isEmpty(), "runJob must not fail session while stop() owns fallback handoff")

        // Now let `stopRecorderOnce()` finish so `stop()` completes the single HTTP fallback handoff.
        stopGate.complete(Unit)
        runCurrent()

        assertEquals(1, httpTransport.posts.size, "exactly one HTTP fallback upload must start")
        assertTrue(httpTransport.posts[0].third.isNotEmpty(), "retained audio must not be wiped before stop() hands off")
        val headers = httpTransport.posts[0].second.toMap()
        assertEquals("mid_stream_drop", headers[DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("QmMIzPaI9yt4VZXTZXb_2Q", headers[DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals(rt0, headers[DICTATION_HTTP_HEADER_RESUME_TOKEN])
        assertEquals("1", headers[DICTATION_HTTP_HEADER_RESUME_ATTEMPTS])

        assertEquals(1, completedEvents.size, "completeSession must only fire once (for fallback handoff, never USER_CANCEL)")
        assertTrue(completedEvents.single().handedOffToFallback)
        assertTrue(failedEvents.isEmpty())
        assertEquals("stopped race free", delivered.last().text)

        val summary = assertNotNull(summaries.singleOrNull())
        assertEquals(DictationResumeOutcome.UserStopped, summary.resumeOutcome)
        assertEquals(DictationFallbackResult.Ok, summary.fallbackResult)
    }

    @Test
    fun streamResumeDisabledWithHttpFallbackEnabledDropsPostReadyWithPrePrBehavior() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.sigOff"
        val sockets = mutableListOf<FakeSocket>()
        val wsPermitRequests = mutableListOf<DictationPermitRequest>()
        val audio = FakeAudioSource()
        val summaries = mutableListOf<DictationSessionSummary>()
        val resumeEvents = mutableListOf<DictationEvent.ResumeStateChanged>()
        val httpTransport =
            FakeHttpTransport { _, _, _ ->
                DictationHttpResponse(
                    status = 200,
                    bodyText = """{"text":"flag off fallback","duration_ms":200,"refined":false,"session_id":"http_sess_00000013"}""",
                )
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                DictationPermitResult.Issued(httpPermit())
                            } else {
                                wsPermitRequests += req
                                DictationPermitResult.Issued(wsPermit(streamResume = false, httpFallback = true))
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache =
                            DictationHttpFallbackGateCache().apply {
                                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = testScheduler.currentTime)
                            },
                        clock = DictationClock { testScheduler.currentTime },
                        onEvent = { ev ->
                            if (ev is DictationEvent.SessionFinished) summaries += ev.summary
                            if (ev is DictationEvent.ResumeStateChanged) resumeEvents += ev
                        },
                        resumeRandom = { 0.5 },
                    ),
                config = DictationConfig(enableHttpFallback = true, enableCodecProbe = false, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertEquals(1, sockets.size)
        // Even if the server frame carries wm_ms/rt, streamResume=false must ignore them completely.
        sockets[0].pushText("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}""")
        runCurrent()
        audio.emit(pcmChunk(100, 3))
        runCurrent()

        // Drop WS after ready: zero resume attempts, routes directly to pre-PR HTTP fallback local recording.
        advanceTimeBy(600L)
        sockets[0].closeFromServer(1006, unexpected = true)
        runCurrent()

        assertEquals(1, sockets.size)
        assertEquals(1, wsPermitRequests.size)
        assertTrue(resumeEvents.isEmpty())
        assertFalse(engine.state.value.reconnecting)
        assertEquals(0, audio.stopCalls)

        engine.stop(DictationStopReason.Button)
        runCurrent()

        assertEquals(1, httpTransport.posts.size)
        val headers = httpTransport.posts[0].second.toMap()
        assertEquals("mid_stream_drop", headers[DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("QmMIzPaI9yt4VZXTZXb_2Q", headers[DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertFalse(DICTATION_HTTP_HEADER_RESUME_TOKEN in headers, "flag-off fallback must not send X-Holt-Resume-Token")
        assertFalse(DICTATION_HTTP_HEADER_RESUME_ATTEMPTS in headers, "flag-off fallback must not send X-Holt-Resume-Attempts")

        val summary = assertNotNull(summaries.singleOrNull())
        assertEquals(DictationFallbackReason.MidStreamDrop, summary.fallbackReason)
        assertEquals(DictationFallbackResult.Ok, summary.fallbackResult)
        assertEquals(0, summary.resumes)
        assertEquals(0, summary.resumeAttempts)
        assertEquals(0L, summary.resumeReplayedMs)
        assertEquals(0L, summary.resumeBufferPeakMs)
        assertNull(summary.resumeOutcome)
    }
}
