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
}
