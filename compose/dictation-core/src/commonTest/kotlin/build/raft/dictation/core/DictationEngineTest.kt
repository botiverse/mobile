@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.dictation.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Direct unit tests for [DictationEngine] with injected fakes and deterministic virtual time:
 * - Happy-path streaming, pre-ready buffering, stop drain, and ordered event Flow.
 * - Tenny Decision #5: calling [DictationEngine.ignoreFurtherText] inside [DictationTranscriptSink.onTranscript]
 *   never deadlocks (engine lock is never held during sink invocation) and suppresses later text.
 * - Tenny Decision #6: injected external storage for [DictationOpusCapabilityCache] and
 *   [DictationHttpFallbackGateCache].
 * - Privacy invariant: every [DictationLogger.log] call carries only numbers, booleans, and closed-set enums.
 * - #6346: tapping the mic while composing ends active uploads while preserving idle retry offers.
 */
class DictationEngineTest {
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
    ) : DictationAudioSource {
        private var handler: ((ByteArray, Float?) -> Unit)? = null
        var stopCalls = 0

        override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult {
            handler = onChunk
            return DictationAudioStartResult.Started
        }

        override suspend fun stop() {
            stopCalls += 1
            handler = null
        }

        fun emit(pcm16: ByteArray, level: Float? = null) {
            handler?.invoke(pcm16, level)
        }
    }

    private fun wsPermit(
        url: String = "wss://live.example.test/v1/stream",
        httpFallback: Boolean = false,
        sessionId: String = "ws_session_1234567890",
        token: String = "hv2.k1.ws.sig",
    ): DictationPermit =
        DictationPermit(
            token = token,
            url = url,
            expiresAtMs = 1_000_000L,
            maxDurationSeconds = 600,
            sessionId = sessionId,
            policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = httpFallback)),
        )

    @Test
    fun callingIgnoreFurtherTextInsideTranscriptSinkDoesNotDeadlockAndBlocksSubsequentText() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val delivered = mutableListOf<String>()
        lateinit var engine: DictationEngine
        engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(wsPermit()) },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        val key =
            engine.start(
                request = DictationStartRequest(scopeKey = "srv-1"),
                sink =
                    DictationTranscriptSink { transcript ->
                        delivered += transcript.text
                        // Tenny Decision #5: engine MUST NOT hold its lock while calling the sink.
                        engine.ignoreFurtherText(transcript.key)
                        DictationApplyResult.Applied
                    },
            )
        runCurrent()
        assertEquals(DictationPhase.Listening, engine.state.value.phase)
        sockets.single().pushText("""{"deck":"ready"}""")
        sockets.single().pushText("""{"deck":"text","text":"first","stable_len":5}""")
        sockets.single().pushText("""{"deck":"text","text":"second must be ignored","stable_len":22}""")
        sockets.single().pushText("""{"deck":"done"}""")
        runCurrent()

        assertEquals(listOf("first"), delivered)
        assertEquals(DictationPhase.Idle, engine.state.value.phase)
        assertTrue(key.id > 0L)
        engine.dispose()
    }

    @Test
    fun eventsFlowEmitsOrderedLifecycleEventsWithoutDrops() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val collected = mutableListOf<DictationEvent>()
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
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                scope = backgroundScope,
            )
        val collectJob = backgroundScope.launch { engine.events.collect { collected += it } }

        val transcripts = mutableListOf<DictationTranscript>()
        engine.start(
            request = DictationStartRequest(scopeKey = "srv-1"),
            sink =
                DictationTranscriptSink {
                    transcripts += it
                    DictationApplyResult.Applied
                },
        )
        runCurrent()
        sockets.single().pushText("""{"deck":"ready"}""")
        sockets.single().pushText("""{"deck":"text","text":"hello world","stable_len":5}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets.single().pushText("""{"deck":"text","text":"Hello world.","stable_len":12,"refined":true}""")
        sockets.single().pushText("""{"deck":"done"}""")
        runCurrent()

        assertEquals(2, transcripts.size)
        assertFalse(transcripts[0].background)
        assertTrue(transcripts[1].background)
        assertTrue(collected.any { it is DictationEvent.Phase && it.phase == DictationPhase.Connecting })
        assertTrue(collected.any { it is DictationEvent.Phase && it.phase == DictationPhase.Listening })
        assertTrue(collected.any { it is DictationEvent.PermitApplied })
        assertTrue(collected.any { it is DictationEvent.Ready })
        assertTrue(collected.any { it is DictationEvent.Stopped && it.kept })
        assertTrue(collected.any { it is DictationEvent.SessionCompleted })
        assertTrue(collected.any { it is DictationEvent.SessionFinished })
        collectJob.cancel()
        engine.dispose()
    }

    @Test
    fun gateCachesDelegateToInjectedExternalStorage() {
        val opusBacking = mutableMapOf<String, DictationOpusCapabilityEntry>()
        val opusStorage =
            object : DictationOpusCapabilityStorage {
                override fun get(origin: String): DictationOpusCapabilityEntry? = opusBacking[origin]
                override fun put(origin: String, entry: DictationOpusCapabilityEntry) {
                    opusBacking[origin] = entry
                }
                override fun remove(origin: String) {
                    opusBacking.remove(origin)
                }
                override fun clear() {
                    opusBacking.clear()
                }
            }
        var now = 1_000L
        val opusCache = DictationOpusCapabilityCache(nowMillis = { now }, healthTtlMs = 5_000L, storage = opusStorage)
        opusCache.recordHealth("wss://live.example.test", setOf("pcm16", "opus"))
        assertEquals(DictationOpusHostStatus.Supported, opusCache.status("wss://live.example.test"))
        assertEquals(1, opusBacking.size)
        now += 5_000L
        assertEquals(DictationOpusHostStatus.Unknown, opusCache.status("wss://live.example.test"))
        assertTrue(opusBacking.isEmpty())

        val gateBacking = mutableMapOf<String, DictationHttpFallbackGateEntry>()
        val gateStorage =
            object : DictationHttpFallbackGateStorage {
                override fun get(scopeKey: String): DictationHttpFallbackGateEntry? = gateBacking[scopeKey]
                override fun put(scopeKey: String, entry: DictationHttpFallbackGateEntry) {
                    gateBacking[scopeKey] = entry
                }
                override fun clear() {
                    gateBacking.clear()
                }
            }
        val gateCache = DictationHttpFallbackGateCache(storage = gateStorage)
        gateCache.record("srv-1", httpFallback = true, opusAllowed = true, nowMs = 1_000L)
        assertTrue(gateCache.lastKnown("srv-1", nowMs = 1_000L))
        assertTrue(gateCache.lastKnownOpusAllowed("srv-1", nowMs = 1_000L))
        assertEquals(1, gateBacking.size)
        gateCache.recordDisabled("srv-1", nowMs = 2_000L)
        assertFalse(gateCache.lastKnown("srv-1", nowMs = 2_000L))
        gateCache.clear()
        assertTrue(gateBacking.isEmpty())
    }

    @Test
    fun coreDiagnosticLoggerReceivesOnlyEnumsBooleansAndNumbers() = runTest {
        val secretWsPermit = "hv2.k1.CORE_SECRET_WS_PERMIT.sig"
        val secretHttpPermit = "hv2.k1.CORE_SECRET_HTTP_PERMIT.sig"
        val secretText = "Core secret spoken sentence"
        val logs = mutableListOf<Pair<String, Map<String, Any?>>>()
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val gate = DictationHttpFallbackGateCache().apply { record("srv-secret", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse =
                    DictationHttpResponse(
                        status = 200,
                        bodyText = """{"text":"$secretText","duration_ms":300,"refined":true,"session_id":"http_secret_session_01"}""",
                    )
                override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = secretHttpPermit,
                                        url = "https://secret.example.test/v1/dictate",
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                    ),
                                )
                            } else {
                                DictationPermitResult.Issued(
                                    wsPermit(
                                        url = "wss://secret.example.test/v1/stream",
                                        httpFallback = true,
                                        sessionId = "ws_secret_session_01",
                                        token = secretWsPermit,
                                    ),
                                )
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache = gate,
                        logger = { event, fields -> logs += event to fields },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-secret"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets.single().pushText("""{"deck":"ready"}""")
        runCurrent()
        audio.emit(ByteArray(3_200) { 9 })
        sockets.single().closeFromServer()
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()

        val allowedTokens =
            buildSet {
                DictationSessionMode.entries.mapTo(this) { it.wire }
                DictationStopReason.entries.mapTo(this) { it.wire }
                DictationSessionErrorCode.entries.mapTo(this) { it.wire }
                DictationAudioCodec.entries.mapTo(this) { it.wire }
                DictationCodecFallbackReason.entries.mapTo(this) { it.wire }
                DictationFallbackReason.entries.mapTo(this) { it.wire }
                DictationCaptureProfile.entries.mapTo(this) { it.wire }
                addAll(listOf("none", DICTATION_STREAM_URL_SOURCE_UNKNOWN))
            }
        assertTrue(logs.isNotEmpty())
        for ((event, fields) in logs) {
            assertTrue(Regex("^voice_dictation_[a-z_]+$").matches(event), "unexpected event name: $event")
            for ((key, value) in fields) {
                val allowed =
                    value is Number ||
                        value is Boolean ||
                        (value is String && (value in allowedTokens || (key == "streamSource" && sanitizeDictationStreamUrlSource(value) == value)))
                assertTrue(allowed, "disallowed log field $key=$value in $event")
            }
        }
        engine.dispose()
    }

    @Test
    fun tappingMicWhileComposingDropsInFlightUploadButKeepsIdleRetryInSameConversation() = runTest {
        val uploadGate = CompletableDeferred<DictationHttpResponse>()
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        var uploadAttempt = 0
        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                    uploadAttempt += 1
                    return if (uploadAttempt == 1) {
                        DictationHttpResponse(503, bodyText = """{"error":{"code":"E_UPSTREAM"}}""")
                    } else {
                        uploadGate.await()
                    }
                }
                override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.http.sig",
                                        url = "https://live.example.test/v1/dictate",
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                    ),
                                )
                            } else {
                                DictationPermitResult.Issued(wsPermit(httpFallback = true))
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache = gate,
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
                scope = backgroundScope,
            )

        // Utterance 1 fails HTTP fallback -> offers idle Retry transcription.
        engine.start(DictationStartRequest(scopeKey = "srv-1", conversationKey = "conv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets.last().pushText("""{"deck":"ready"}""")
        runCurrent()
        audio.emit(ByteArray(3_200) { 3 })
        sockets.last().closeFromServer()
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        assertNotNull(engine.state.value.fallbackRetry)
        assertFalse(engine.state.value.fallbackUploading)

        // Utterance 2 in the SAME conversation keeps utterance 1's idle retry offer (#6346).
        engine.start(DictationStartRequest(scopeKey = "srv-1", conversationKey = "conv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertNotNull(engine.state.value.fallbackRetry)
        sockets.last().pushText("""{"deck":"ready"}""")
        runCurrent()
        audio.emit(ByteArray(3_200) { 4 })
        sockets.last().closeFromServer()
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        assertTrue(engine.state.value.fallbackUploading)

        // Starting utterance 3 while utterance 2 is uploading drops utterance 2's active upload,
        // while still keeping utterance 1's idle retry offer (#6346).
        engine.start(DictationStartRequest(scopeKey = "srv-1", conversationKey = "conv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertFalse(engine.state.value.fallbackUploading)
        assertNotNull(engine.state.value.fallbackRetry)

        // Starting in ANOTHER conversation drops even the idle retry offer.
        engine.start(DictationStartRequest(scopeKey = "srv-1", conversationKey = "conv-2"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        assertNull(engine.state.value.fallbackRetry)
        advanceTimeBy(1L)
        engine.dispose()
    }

    @Test
    fun d1FallbackSwitchMintsFreshPermitAfter101OpenAndReusesBeforeOpen() = runTest {
        val primaryUrl = "wss://accel.example.test/v1/stream"
        val fallbackUrl = "wss://direct.example.test/v1/stream"
        val policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = false), hasFallbackUrl = true)

        // Case A: primary completes 101 open, then closes before ready -> mints FreshAfterOpen permit with new token.
        run {
            val permitRequests = mutableListOf<DictationPermitPurpose>()
            val dialedHeaders = mutableListOf<Pair<String, String>>()
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { req ->
                                permitRequests += req.purpose
                                val idx = permitRequests.size
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.ws_$idx.sig",
                                        url = primaryUrl,
                                        fallbackUrl = fallbackUrl,
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                        sessionId = "ws_session_00000000000$idx",
                                        policy = policy,
                                    ),
                                )
                            },
                            streamTransport = { url, headers ->
                                dialedHeaders += url to (headers["Authorization"] ?: "<missing>")
                                FakeSocket().also { sockets += it }
                            },
                            audioSourceProvider = { audio },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                    scope = backgroundScope,
                )
            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets[0].closeFromServer(code = 1006, unexpected = true)
            runCurrent()

            assertEquals(listOf(DictationPermitPurpose.Initial, DictationPermitPurpose.FreshAfterOpen), permitRequests)
            assertEquals(
                listOf(
                    primaryUrl to "Bearer hv2.k1.ws_1.sig",
                    fallbackUrl to "Bearer hv2.k1.ws_2.sig",
                ),
                dialedHeaders,
            )
            sockets[1].pushText("""{"deck":"ready"}""")
            sockets[1].pushText("""{"deck":"done"}""")
            runCurrent()
            assertEquals(DictationPhase.Idle, engine.state.value.phase)
            engine.dispose()
        }

        // Case B: primary fails BEFORE 101 open -> reuses the unspent initial permit on fallbackUrl.
        run {
            val permitRequests = mutableListOf<DictationPermitPurpose>()
            val dialedHeaders = mutableListOf<Pair<String, String>>()
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { req ->
                                permitRequests += req.purpose
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.ws_unspent.sig",
                                        url = primaryUrl,
                                        fallbackUrl = fallbackUrl,
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                        policy = policy,
                                    ),
                                )
                            },
                            streamTransport = { url, headers ->
                                dialedHeaders += url to (headers["Authorization"] ?: "<missing>")
                                if (dialedHeaders.size == 1) throw RuntimeException("tcp connect refused")
                                FakeSocket().also { sockets += it }
                            },
                            audioSourceProvider = { audio },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                    scope = backgroundScope,
                )
            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()

            assertEquals(listOf(DictationPermitPurpose.Initial), permitRequests)
            assertEquals(
                listOf(
                    primaryUrl to "Bearer hv2.k1.ws_unspent.sig",
                    fallbackUrl to "Bearer hv2.k1.ws_unspent.sig",
                ),
                dialedHeaders,
            )
            sockets.single().pushText("""{"deck":"ready"}""")
            sockets.single().pushText("""{"deck":"done"}""")
            runCurrent()
            engine.dispose()
        }
    }

    @Test
    fun d2AndD3PreReady4003MintsFreshPermitAndRedialsPcm16WhilePostReady4003DoesNotMarkOriginRefused() = runTest {
        val streamUrl = "wss://opus.example.test/v1/stream"
        val origin = dictationStreamOrigin(streamUrl)!!
        val opusEncoder =
            object : DictationOpusEncoder {
                override val wireSampleRateHz: Int = 16_000
                override fun encode(pcm16LeMono: ByteArray): List<ByteArray> = listOf(byteArrayOf(0x78, 0x01, 0x02))
                override fun flush(): List<ByteArray> = emptyList()
                override fun release() = Unit
            }
        val opusPolicy =
            resolveDictationClientPolicy(DictationClientPolicyInput(audioCodecs = listOf("opus", "pcm16"), httpFallback = false))

        // Pre-ready 4003 -> CodecFallback fresh permit, PCM16 redial, origin cached as Refused.
        run {
            val opusCache = DictationOpusCapabilityCache(nowMillis = { testScheduler.currentTime })
            opusCache.recordHealth(origin, setOf("pcm16", "opus"))
            val permitPurposes = mutableListOf<DictationPermitPurpose>()
            val authHeaders = mutableListOf<String>()
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { req ->
                                permitPurposes += req.purpose
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.opus_${permitPurposes.size}.sig",
                                        url = streamUrl,
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                        policy = opusPolicy,
                                    ),
                                )
                            },
                            streamTransport = { _, headers ->
                                authHeaders += headers["Authorization"] ?: "<missing>"
                                FakeSocket().also { sockets += it }
                            },
                            audioSourceProvider = { audio },
                            opusEncoderFactoryProvider = { DictationOpusEncoderFactory { opusEncoder } },
                            opusCapabilityCache = opusCache,
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                    scope = backgroundScope,
                )
            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            assertTrue(sockets[0].sentTexts.single().contains("\"codec\":\"opus\""))
            sockets[0].closeFromServer(code = 4003, unexpected = true)
            runCurrent()

            assertEquals(listOf(DictationPermitPurpose.Initial, DictationPermitPurpose.CodecFallback), permitPurposes)
            assertEquals(listOf("Bearer hv2.k1.opus_1.sig", "Bearer hv2.k1.opus_2.sig"), authHeaders)
            assertEquals(2, sockets.size)
            assertFalse(sockets[1].sentTexts.single().contains("\"codec\""))
            assertEquals(DictationOpusHostStatus.Refused, opusCache.status(origin))
            sockets[1].pushText("""{"deck":"ready"}""")
            sockets[1].pushText("""{"deck":"done"}""")
            runCurrent()
            engine.dispose()
        }

        // Post-ready 4003 -> does NOT redial PCM16 and does NOT mark origin Refused.
        run {
            val opusCache = DictationOpusCapabilityCache(nowMillis = { testScheduler.currentTime })
            opusCache.recordHealth(origin, setOf("pcm16", "opus"))
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = {
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.opus_post.sig",
                                        url = streamUrl,
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                        policy = opusPolicy,
                                    ),
                                )
                            },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            opusEncoderFactoryProvider = { DictationOpusEncoderFactory { opusEncoder } },
                            opusCapabilityCache = opusCache,
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                    scope = backgroundScope,
                )
            engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            runCurrent()
            sockets.single().closeFromServer(code = 4003, unexpected = true)
            runCurrent()

            assertEquals(1, sockets.size)
            assertEquals(DictationOpusHostStatus.Supported, opusCache.status(origin))
            assertEquals(DictationErrorCode.ConnectionLost, engine.state.value.error?.code)
            engine.dispose()
        }
    }

    @Test
    fun d6PostReadyRecoverableErrorFramesKeepRecordingAndHandOffToHttpFallback() = runTest {
        for (rawErrorFrame in listOf(
            """{"deck":"error","code":"unavailable"}""",
            """{"deck":"error","code":"upstream_failed"}""",
            """{"deck":"error","code":"unknown_transient"}""",
            """{"deck":"error"}""",
        )) {
            val sockets = mutableListOf<FakeSocket>()
            val audio = FakeAudioSource()
            val transcripts = mutableListOf<DictationTranscript>()
            val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
            var httpUploads = 0
            val httpTransport =
                object : DictationHttpTransport {
                    override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                        httpUploads += 1
                        return DictationHttpResponse(200, bodyText = """{"text":"saved recording","duration_ms":200,"refined":true,"session_id":"http_sess_1234567890"}""")
                    }
                    override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
                }
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { req ->
                                if (req.mode == DictationPermitMode.Http) {
                                    DictationPermitResult.Issued(
                                        DictationPermit(
                                            token = "hv2.k1.http.sig",
                                            url = "https://live.example.test/v1/dictate",
                                            expiresAtMs = 1_000_000L,
                                            maxDurationSeconds = 600,
                                        ),
                                    )
                                } else {
                                    DictationPermitResult.Issued(wsPermit(httpFallback = true))
                                }
                            },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { audio },
                            httpTransport = httpTransport,
                            httpFallbackGateCache = gate,
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                        ),
                    config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
                    scope = backgroundScope,
                )

            engine.start(
                DictationStartRequest(scopeKey = "srv-1"),
                DictationTranscriptSink {
                    transcripts += it
                    DictationApplyResult.Applied
                },
            )
            runCurrent()
            sockets.single().pushText("""{"deck":"ready"}""")
            runCurrent()
            audio.emit(ByteArray(3_200) { 7 })
            sockets.single().pushText(rawErrorFrame)
            runCurrent()
            // Still recording locally after post-ready recoverable error frame (never dropped!).
            assertEquals(DictationPhase.Listening, engine.state.value.phase, rawErrorFrame)
            audio.emit(ByteArray(3_200) { 8 })
            engine.stop(DictationStopReason.Button)
            runCurrent()

            assertEquals(1, httpUploads, rawErrorFrame)
            assertEquals("saved recording", transcripts.single().text, rawErrorFrame)
            assertEquals(DictationTranscriptSource.HttpFallback, transcripts.single().source, rawErrorFrame)
            engine.dispose()
        }
    }

    @Test
    fun d11FallbackUrl401PermitUsedRetainsAudioAndManualRetryMintsFreshPermit() = runTest {
        val primaryHttpUrl = "https://accel.example.test/v1/dictate"
        val fallbackHttpUrl = "https://direct.example.test/v1/dictate"
        val fetched = mutableListOf<Pair<String, String>>()
        val httpPermits = mutableListOf<DictationPermitPurpose>()
        val transcripts = mutableListOf<String>()
        val audio = FakeAudioSource()
        val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                    val auth = headers.firstOrNull { it.first == "Authorization" }?.second ?: "<missing>"
                    fetched += url to auth
                    return when (fetched.size) {
                        1 -> throw RuntimeException("primary network drop after request reached origin")
                        2 -> DictationHttpResponse(401, bodyText = """{"error":{"code":"E_PERMIT","message":"this permit has already been used"}}""")
                        else -> DictationHttpResponse(200, bodyText = """{"text":"recovered on manual retry","duration_ms":300,"refined":true,"session_id":"http_sess_retry_1234"}""")
                    }
                }
                override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Ws) {
                                DictationPermitResult.Refused(
                                    error = DictationError(DictationErrorCode.Failed, isNetworkFailure = true, fromPermit = true),
                                    networkFailure = true,
                                )
                            } else {
                                httpPermits += req.purpose
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.http_${httpPermits.size}.sig",
                                        url = primaryHttpUrl,
                                        fallbackUrl = fallbackHttpUrl,
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                    ),
                                )
                            }
                        },
                        streamTransport = { _, _ -> throw RuntimeException("ws unused") },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache = gate,
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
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
        audio.emit(ByteArray(3_200) { 6 })
        engine.stop(DictationStopReason.Button)
        runCurrent()

        // Primary dropped -> retried once on fallbackUrl -> 401 E_PERMIT retained audio for manual retry.
        assertEquals(
            listOf(
                primaryHttpUrl to "Bearer hv2.k1.http_1.sig",
                fallbackHttpUrl to "Bearer hv2.k1.http_1.sig",
            ),
            fetched,
        )
        assertNotNull(engine.state.value.fallbackRetry, "401 E_PERMIT must keep audio for manual retry")
        assertTrue(transcripts.isEmpty())

        // Manual retry mints a fresh HTTP permit and delivers the retained recording.
        engine.retryFallback()
        runCurrent()

        assertEquals(listOf(DictationPermitPurpose.HttpFallback, DictationPermitPurpose.ManualRetry), httpPermits)
        assertEquals(primaryHttpUrl to "Bearer hv2.k1.http_2.sig", fetched[2])
        assertEquals(listOf("recovered on manual retry"), transcripts)
        assertNull(engine.state.value.fallbackRetry)
        engine.dispose()
    }

    @Test
    fun d4AndD5PostReadyProtocolErrorDoesNotPoisonOriginAndPreReadyRefusalExpiresAfter10Min() = runTest {
        val streamUrl = "wss://opus-ttl.example.test/v1/stream"
        val origin = dictationStreamOrigin(streamUrl)!!
        val opusCache = DictationOpusCapabilityCache(nowMillis = { testScheduler.currentTime })
        opusCache.recordHealth(origin, setOf("pcm16", "opus"))
        val opusPolicy =
            resolveDictationClientPolicy(DictationClientPolicyInput(audioCodecs = listOf("opus", "pcm16"), httpFallback = false))
        val opusEncoder =
            object : DictationOpusEncoder {
                override val wireSampleRateHz: Int = 16_000
                override fun encode(pcm16LeMono: ByteArray): List<ByteArray> = listOf(byteArrayOf(0x78, 0x01, 0x02))
                override fun flush(): List<ByteArray> = emptyList()
                override fun release() = Unit
            }
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = {
                            DictationPermitResult.Issued(
                                DictationPermit(
                                    token = "hv2.k1.opus_d4.sig",
                                    url = streamUrl,
                                    expiresAtMs = 10_000_000L,
                                    maxDurationSeconds = 600,
                                    policy = opusPolicy,
                                ),
                            )
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        opusEncoderFactoryProvider = { DictationOpusEncoderFactory { opusEncoder } },
                        opusCapabilityCache = opusCache,
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        // D4: post-ready protocol_error fails closed without marking origin Refused.
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        sockets.last().pushText("""{"deck":"ready"}""")
        runCurrent()
        sockets.last().pushText("""{"deck":"error","code":"protocol_error","message":"bad frame"}""")
        runCurrent()
        assertEquals(1, sockets.size)
        assertEquals(DictationOpusHostStatus.Supported, opusCache.status(origin))
        assertEquals(DictationErrorCode.Failed, engine.state.value.error?.code)

        // D5: pre-ready refusal caches origin as Refused for 10 min (600,000 ms), then expires back to Unknown.
        opusCache.recordRefused(origin)
        assertEquals(DictationOpusHostStatus.Refused, opusCache.status(origin))
        opusCache.recordHealth(origin, setOf("pcm16", "opus"))
        assertEquals(DictationOpusHostStatus.Refused, opusCache.status(origin))
        advanceTimeBy(DICTATION_OPUS_UNSUPPORTED_ORIGIN_TTL_MS - 1L)
        assertEquals(DictationOpusHostStatus.Refused, opusCache.status(origin))
        advanceTimeBy(1L)
        assertEquals(DictationOpusHostStatus.Unknown, opusCache.status(origin))
        opusCache.recordHealth(origin, setOf("pcm16", "opus"))
        assertEquals(DictationOpusHostStatus.Supported, opusCache.status(origin))
        engine.dispose()
    }

    @Test
    fun d7AndD19LanguageNormalizationAndOpusFramePackingFollowVectors() {
        // D7: core normalizes any valid 2- or 3-letter BCP-47 primary language subtag.
        assertEquals("yue", normalizeDictationLanguage("yue-HK"))
        assertEquals("zh", normalizeDictationLanguage("zh-Hans-CN"))
        assertEquals("en", normalizeDictationLanguage("  en_US  "))
        assertNull(normalizeDictationLanguage("invalid tag!"))
        assertNull(normalizeDictationLanguage(""))

        // D19: empty list packs to empty ByteArray; container headers are rejected with -4.
        val emptyPacked = packDictationOpusFrames(emptyList())
        assertTrue(emptyPacked is DictationOpusPackResult.Packed && emptyPacked.bytes.isEmpty())
        for (header in listOf("OggS\u0000\u0002", "OpusHead\u0001", "OpusTags\u0004")) {
            val res = packDictationOpusFrames(listOf(header.encodeToByteArray()))
            assertEquals(DictationOpusPackResult.Rejected(DictationOpusFramingError.InvalidPacket), res)
        }
    }

    @Test
    fun d12D14D15D22HttpUploadSendsTraceparentHandlesCaptivePortalAndPermanentErrorsAndAppliesReadyMeta() = runTest {
        val wsTraceId = "0123456789ABCDEF0123456789ABCDEF"
        val readySessionId = "ready_jti_123456789012"
        val uploadedHeaders = mutableListOf<Map<String, String>>()
        val httpPermitSupersedes = mutableListOf<String?>()
        val responses =
            ArrayDeque(
                listOf(
                    // D14: 200 HTML captive portal -> keeps audio retryable.
                    DictationHttpResponse(200, bodyText = "<!doctype html><html><body>Sign in</body></html>"),
                    // D14: 200 malformed JSON schema (missing session_id) -> keeps audio retryable.
                    DictationHttpResponse(200, bodyText = """{"text":"hi","duration_ms":100,"refined":false,"session_id":""}"""),
                    // D15: 404 http_fallback_disabled -> permanent failure, no retry offered, disables gate.
                    DictationHttpResponse(404, bodyText = """{"code":"voice_dictation_http_fallback_disabled"}"""),
                ),
            )
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource()
        val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                    uploadedHeaders += headers.associate { (k, v) -> k.lowercase() to v }
                    return responses.removeFirst()
                }
                override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Http) {
                                httpPermitSupersedes += req.supersedesSessionId
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.http.sig",
                                        url = "https://live.example.test/v1/dictate",
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                    ),
                                )
                            } else {
                                DictationPermitResult.Issued(wsPermit(httpFallback = true, sessionId = "ws_permit_jti_00000001"))
                            }
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache = gate,
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        // D22: ready frame overrides session_id & normalized lowercase trace_id.
        sockets.single().pushText("""{"deck":"ready","session_id":"$readySessionId","trace_id":"$wsTraceId"}""")
        runCurrent()
        audio.emit(ByteArray(3_200) { 4 })
        sockets.single().closeFromServer()
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()

        // First upload: got captive-portal HTML 200 -> audio retained for retry, traceparent + supersedes sent.
        assertEquals(listOf<String?>(readySessionId), httpPermitSupersedes)
        assertEquals(readySessionId, uploadedHeaders[0]["x-holt-supersedes-session"])
        assertTrue(
            Regex("^00-0123456789abcdef0123456789abcdef-[0-9a-f]{16}-01$").matches(uploadedHeaders[0]["traceparent"].orEmpty()),
            "expected W3C traceparent header, got ${uploadedHeaders[0]}",
        )
        assertNotNull(engine.state.value.fallbackRetry, "captive portal 200 must keep audio retryable")

        // Second upload (manual retry): malformed 200 JSON schema -> still retryable.
        engine.retryFallback()
        runCurrent()
        assertNotNull(engine.state.value.fallbackRetry, "malformed 200 JSON must keep audio retryable")

        // Third upload (manual retry): 404 http_fallback_disabled -> permanent failure, no retry offered, gate disabled.
        engine.retryFallback()
        runCurrent()
        assertNull(engine.state.value.fallbackRetry)
        assertEquals(DictationErrorCode.HttpFallbackDisabled, engine.state.value.error?.code)
        assertFalse(gate.lastKnown("srv-1", testScheduler.currentTime))

        // D15: Retry-After header parsing on 429 E_BUSY & dictation_rate_limited.
        val busy =
            classifyDictationHttpUpload(
                DictationHttpUploadResponse(429, """{"error":{"code":"E_BUSY"}}""", mapOf("Retry-After" to "5")),
            ) as DictationHttpUploadOutcome.Retryable
        assertEquals(DictationErrorCode.Busy, busy.errorCode)
        assertEquals(5, busy.retryAfterSeconds)
        val rateLimited =
            classifyDictationHttpUpload(
                DictationHttpUploadResponse(429, """{"code":"dictation_rate_limited"}""", mapOf("retry-after" to "10")),
            ) as DictationHttpUploadOutcome.Retryable
        assertEquals(DictationErrorCode.RateLimited, rateLimited.errorCode)
        assertEquals(10, rateLimited.retryAfterSeconds)
        engine.dispose()
    }

    @Test
    fun httpPermitMintOmitsSupersedesSessionIdOnConnectFailedAndMalformedSessionId() = runTest {
        val httpPermitSupersedes = mutableListOf<String?>()
        val audio = FakeAudioSource()
        val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse =
                    DictationHttpResponse(200, bodyText = """{"text":"offline ok","duration_ms":100,"refined":true,"session_id":"http_sess_offline_001"}""")
                override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            if (req.mode == DictationPermitMode.Ws) {
                                DictationPermitResult.Refused(
                                    error = DictationError(DictationErrorCode.Failed, isNetworkFailure = true, fromPermit = true),
                                    networkFailure = true,
                                )
                            } else {
                                httpPermitSupersedes += req.supersedesSessionId
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.http.sig",
                                        url = "https://live.example.test/v1/dictate",
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                    ),
                                )
                            }
                        },
                        streamTransport = { _, _ -> throw RuntimeException("ws unused") },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache = gate,
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        audio.emit(ByteArray(3_200) { 2 })
        engine.stop(DictationStopReason.Button)
        runCurrent()

        assertEquals(listOf<String?>(null), httpPermitSupersedes)
        engine.dispose()
    }

    @Test
    fun d18RecordingCapPreservesPartialPrefixWhileAbnormalOverflowWipesRetainedAudio() {
        // Recording cap with wipeOnCapOverflow=false (default mobile policy): keeps valid prefix uploadable.
        val pcmCap =
            DictationRetainedAudio(
                format = DictationRetainedAudioFormat.Pcm16,
                inputSampleRateHz = 16_000,
                maxPcmBodyBytes = 8,
                wipeOnCapOverflow = false,
            )
        // Odd byte (5 bytes) truncates to 4 bytes (2-byte PCM16 alignment).
        assertTrue(pcmCap.pushPcm16(byteArrayOf(1, 2, 3, 4, 5)))
        assertEquals(4, pcmCap.keptByteCount)
        assertTrue(pcmCap.pushPcm16(byteArrayOf(6, 7, 8, 9)))
        assertEquals(8, pcmCap.keptByteCount)
        assertFalse(pcmCap.pushPcm16(byteArrayOf(10, 11)))
        assertTrue(pcmCap.capped)
        assertFalse(pcmCap.failed)
        assertTrue(pcmCap.uploadable)
        val req = assertNotNull(pcmCap.buildRequest(DictationFallbackReason.ConnectFailed, null))
        assertEquals(8, req.body.size)

        // Abnormal overflow (OggS container header or >1500B packet) ALWAYS wipes even when wipeOnCapOverflow=false.
        val opusAbnormal =
            DictationRetainedAudio(
                format = DictationRetainedAudioFormat.Opus,
                inputSampleRateHz = 16_000,
                wipeOnCapOverflow = false,
            )
        assertTrue(opusAbnormal.pushOpusPacket(byteArrayOf(0x78, 0x01, 0x02), durationMs = 20L))
        assertEquals(5, opusAbnormal.keptByteCount)
        assertFalse(opusAbnormal.pushOpusPacket("OggS\u0000\u0002".encodeToByteArray(), durationMs = 20L))
        assertTrue(opusAbnormal.failed)
        assertFalse(opusAbnormal.uploadable)
        assertEquals(0, opusAbnormal.keptByteCount)
        assertEquals(0, opusAbnormal.chunkCount)
        assertNull(opusAbnormal.buildRequest(DictationFallbackReason.MidStreamDrop, null))
    }

    @Test
    fun d20PositiveRmsLevelDisablesDeadMicDetection() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val audio = FakeAudioSource(sampleRateHz = 16_000)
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
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, deadMicSilenceMs = 3_500L),
                scope = backgroundScope,
            )

        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        runCurrent()
        // All-zero PCM with positive finite level disables dead-mic detection for subsequent silence.
        audio.emit(ByteArray(3_200), level = 0.01f)
        repeat(50) { audio.emit(ByteArray(3_200), level = 0f) }
        runCurrent()

        assertEquals(DictationPhase.Listening, engine.state.value.phase)
        assertNull(engine.state.value.error)
        engine.dispose()
    }

    @Test
    fun prewarmWarmsOpusFactoryAndHealthCacheWithoutRequestingPermitAndEmitsWarmupTelemetry() = runTest {
        var permitCalls = 0
        var prewarmCalls = 0
        val healthUrls = mutableListOf<String>()
        val cache = DictationOpusCapabilityCache()
        var preloaded = false
        var granted = false
        val finished = mutableListOf<DictationSessionSummary>()
        val sockets = mutableListOf<FakeSocket>()

        val audio =
            object : DictationAudioSource {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ
                override fun hasPermission(): Boolean = granted
                override fun micPermissionState(): DictationMicPermissionState =
                    if (granted) DictationMicPermissionState.Granted else DictationMicPermissionState.Prompt
                override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult =
                    DictationAudioStartResult.Started
                override suspend fun stop() = Unit
            }

        val opusFactory =
            object : DictationOpusEncoderFactory {
                override fun createOpusEncoder(inputSampleRateHz: Int): DictationOpusEncoder? = null
                override fun prewarm(inputSampleRateHz: Int) {
                    prewarmCalls += 1
                }
            }

        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse {
                    healthUrls += url
                    return DictationHttpResponse(status = 200, bodyText = """{"codecs":["pcm16","opus"]}""")
                }

                override suspend fun post(
                    url: String,
                    headers: List<Pair<String, String>>,
                    body: ByteArray,
                    timeoutMs: Long,
                ): DictationHttpResponse = DictationHttpResponse(status = 200, bodyText = "{}")
            }

        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = {
                            permitCalls += 1
                            delay(120L)
                            DictationPermitResult.Issued(wsPermit())
                        },
                        streamTransport = { _, _ ->
                            delay(80L)
                            FakeSocket().also { sockets += it }
                        },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        opusEncoderFactoryProvider = { opusFactory },
                        opusCapabilityCache = cache,
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        isEnginePreloaded = { preloaded },
                        onEvent = { event ->
                            if (event is DictationEvent.SessionFinished) {
                                finished += event.summary
                            }
                        },
                    ),
                config = DictationConfig(enableHttpFallback = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        // Prewarm warms codec factory & /health cache without minting any permit.
        engine.prewarm(streamUrl = "wss://live.example.test/v1/stream")
        runCurrent()
        assertEquals(0, permitCalls)
        assertEquals(1, prewarmCalls)
        assertEquals(listOf("https://live.example.test/health"), healthUrls)
        assertEquals(DictationOpusHostStatus.Supported, cache.status("wss://live.example.test"))

        // Attempt 1: permission not pre-authorized -> serial connect_mode, session_seq = 1, engine_preloaded = false.
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        advanceTimeBy(200L)
        runCurrent()
        advanceTimeBy(55L)
        sockets.last().pushText("""{"deck":"ready","session_id":"s1"}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets.last().pushText("""{"deck":"done"}""")
        runCurrent()

        // Attempt 2: preloaded = true, permission granted -> parallel connect_mode, session_seq = 2.
        preloaded = true
        granted = true
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        advanceTimeBy(200L)
        runCurrent()
        advanceTimeBy(35L)
        sockets.last().pushText("""{"deck":"ready","session_id":"s2"}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets.last().pushText("""{"deck":"done"}""")
        runCurrent()

        assertEquals(2, finished.size)
        assertEquals(1, finished[0].sessionSeq)
        assertEquals(false, finished[0].enginePreloaded)
        assertNull(finished[0].micWarmed)
        assertEquals("serial", finished[0].connectMode)
        assertEquals(DictationMicPermissionState.Prompt, finished[0].micPermissionState)
        assertEquals(55L, finished[0].readyWaitMs)

        assertEquals(2, finished[1].sessionSeq)
        assertEquals(true, finished[1].enginePreloaded)
        assertEquals("parallel", finished[1].connectMode)
        assertEquals(DictationMicPermissionState.Granted, finished[1].micPermissionState)
        assertEquals(35L, finished[1].readyWaitMs)
        engine.dispose()
    }

    @Test
    fun forwardsRequestedCaptureProfileAndRecordsActiveCaptureProfileInSummaryAndTimingLog() = runTest {
        val sockets = mutableListOf<FakeSocket>()
        val requestedProfiles = mutableListOf<DictationCaptureProfile>()
        val finished = mutableListOf<DictationSessionSummary>()
        val timingLogs = mutableListOf<Map<String, Any?>>()
        var reportedProfile: DictationCaptureProfile? = DictationCaptureProfile.VoiceProcessing

        val audio =
            object : DictationAudioSource {
                override fun activeCaptureProfile(): DictationCaptureProfile? = reportedProfile

                override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult =
                    start(DictationCaptureProfile.Raw, onChunk)

                override suspend fun start(
                    captureProfile: DictationCaptureProfile,
                    onChunk: (pcm16: ByteArray, level: Float?) -> Unit,
                ): DictationAudioStartResult {
                    requestedProfiles += captureProfile
                    return DictationAudioStartResult.Started
                }

                override suspend fun stop() = Unit
            }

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
                                finished += event.summary
                            }
                        },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        // Session 1: requests VoiceProcessing, device activates VoiceProcessing.
        engine.start(
            DictationStartRequest(scopeKey = "srv-1", captureProfile = DictationCaptureProfile.VoiceProcessing),
            DictationTranscriptSink { DictationApplyResult.Applied },
        )
        runCurrent()
        sockets.last().pushText("""{"deck":"ready"}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets.last().pushText("""{"deck":"done"}""")
        runCurrent()

        // Session 2: requests VoiceProcessing, device falls back to Raw.
        reportedProfile = DictationCaptureProfile.Raw
        engine.start(
            DictationStartRequest(scopeKey = "srv-1", captureProfile = DictationCaptureProfile.VoiceProcessing),
            DictationTranscriptSink { DictationApplyResult.Applied },
        )
        runCurrent()
        sockets.last().pushText("""{"deck":"ready"}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets.last().pushText("""{"deck":"done"}""")
        runCurrent()

        // Session 3: default Raw request on a source reporting null (e.g. desktop) -> capture_profile omitted.
        reportedProfile = null
        engine.start(
            DictationStartRequest(scopeKey = "srv-1"),
            DictationTranscriptSink { DictationApplyResult.Applied },
        )
        runCurrent()
        sockets.last().pushText("""{"deck":"ready"}""")
        runCurrent()
        engine.stop(DictationStopReason.Button)
        runCurrent()
        sockets.last().pushText("""{"deck":"done"}""")
        runCurrent()

        assertEquals(
            listOf(
                DictationCaptureProfile.VoiceProcessing,
                DictationCaptureProfile.VoiceProcessing,
                DictationCaptureProfile.Raw,
            ),
            requestedProfiles,
        )
        assertEquals(3, finished.size)
        assertEquals(DictationCaptureProfile.VoiceProcessing, finished[0].captureProfile)
        assertEquals(DictationCaptureProfile.Raw, finished[1].captureProfile)
        assertNull(finished[2].captureProfile)

        assertEquals(3, timingLogs.size)
        assertEquals("voice_processing", timingLogs[0]["capture_profile"])
        assertEquals("raw", timingLogs[1]["capture_profile"])
        assertFalse("capture_profile" in timingLogs[2])
        engine.dispose()
    }
}
