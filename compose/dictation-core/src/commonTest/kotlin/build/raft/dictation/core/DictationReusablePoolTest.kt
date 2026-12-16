@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.dictation.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Unit tests for Dictation v3 reusable 1-hour WebSocket token & warm-stream pool
 * (`#wg-live:#62`, `#wg-live:#63`, `holt-live#50`):
 * - Memory-only pool caching, 5-minute refresh margin, 50-second idle warm recycle with zero churn,
 *   10-minute `ReusableDisabled` cooldown, single-flight dedupe, and generation-fenced invalidation.
 * - `DictationEngine` warm-stream consumption, `{deck:"start"}` per-utterance `language` + `context`,
 *   `{deck:"metrics"}` whitelisted timing frames (strictly no-op on single-use `v: 2`), `ready.trace_id`,
 *   smooth `ReusableDisabled` fallback, pre-ready warm-socket redial, and `invalid_permit` recovery.
 */
class DictationReusablePoolTest {
    private class FakeSocket : DictationStreamSocket {
        private val incoming = Channel<DictationSocketEvent>(Channel.UNLIMITED)
        override val events: Flow<DictationSocketEvent> = incoming.receiveAsFlow()
        val sentTexts = mutableListOf<String>()
        val sentBinaries = mutableListOf<ByteArray>()
        var closed = false
        var closeReason: String? = null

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
        private val preAuthorized: Boolean = true,
    ) : DictationAudioSource {
        private var handler: ((ByteArray, Float?) -> Unit)? = null
        override fun hasPermission(): Boolean = preAuthorized
        override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult {
            handler = onChunk
            return DictationAudioStartResult.Started
        }

        override suspend fun stop() {
            handler = null
        }

        fun emit(pcm16: ByteArray, level: Float? = null) {
            handler?.invoke(pcm16, level)
        }
    }

    private fun reusablePermit(
        nowMs: Long = 0L,
        ttlMs: Long = 3_600_000L,
        token: String = "hv2.k1.reusable.secret_tok_999",
        url: String = "wss://live.example.test/v1/stream",
        traceId: String? = "0123456789abcdef0123456789abcdef",
        reusable: Boolean = true,
        audioCodecs: List<String> = listOf("pcm16"),
    ): DictationPermit =
        DictationPermit(
            token = token,
            url = url,
            expiresAtMs = nowMs + ttlMs,
            maxDurationSeconds = 600,
            traceId = traceId,
            policy =
                resolveDictationClientPolicy(
                    DictationClientPolicyInput(
                        audioCodecs = audioCodecs,
                        reusablePermit = reusable,
                    ),
                ),
            reusable = reusable,
            ttlMs = ttlMs,
        )

    private fun singleUsePermit(
        nowMs: Long = 0L,
        token: String = "hv2.k1.singleuse.sig",
        url: String = "wss://live.example.test/v1/stream",
    ): DictationPermit =
        DictationPermit(
            token = token,
            url = url,
            expiresAtMs = nowMs + 60_000L,
            maxDurationSeconds = 600,
            policy = resolveDictationClientPolicy(null),
            reusable = false,
            ttlMs = null,
        )

    // -------------------------------------------------------------------------
    // 1. Wire protocol & redaction
    // -------------------------------------------------------------------------

    @Test
    fun startFrameIncludesLanguageAndContextOnlyForReusableStreams() {
        val ctx =
            DictationStartContext(
                text = "Alice: 今天下午看下发布单\nBob: 好的",
                draftBefore = "Hello",
                draftAfter = "world",
                contactHints = listOf("Tenny", "Kate"),
            )
        val singleUse =
            Json.parseToJsonElement(
                buildDictationV2StartFrame(
                    sampleRateHz = 16_000,
                    mode = DictationSessionMode.Tap,
                    reusable = false,
                    language = "zh-Hans-CN",
                    context = ctx,
                ),
            ).jsonObject
        assertFalse("language" in singleUse, "single-use start frame must omit language")
        assertFalse("context" in singleUse, "single-use start frame must omit context")

        val reusable =
            Json.parseToJsonElement(
                buildDictationV2StartFrame(
                    sampleRateHz = 16_000,
                    mode = DictationSessionMode.Hold,
                    codec = DictationAudioCodec.Opus,
                    reusable = true,
                    language = "zh-CN",
                    context = ctx,
                ),
            ).jsonObject
        assertEquals("start", reusable["deck"]?.jsonPrimitive?.content)
        assertEquals("opus", reusable["codec"]?.jsonPrimitive?.content)
        assertEquals("zh", reusable["language"]?.jsonPrimitive?.content)
        val contextObj = assertNotNull(reusable["context"]?.jsonObject)
        assertEquals("Alice: 今天下午看下发布单\nBob: 好的", contextObj["text"]?.jsonPrimitive?.content)
        assertEquals("Hello", contextObj["draft_before"]?.jsonPrimitive?.content)
        assertEquals("world", contextObj["draft_after"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("Tenny", "Kate"),
            contextObj["contact_hints"]?.jsonArray?.map { it.jsonPrimitive.content },
        )

        // Text-only context is non-empty and serialized cleanly on reusable start frames.
        val textOnly =
            Json.parseToJsonElement(
                buildDictationV2StartFrame(
                    sampleRateHz = 16_000,
                    reusable = true,
                    context = DictationStartContext(text = "Artin: 检查下语音转写"),
                ),
            ).jsonObject
        val textOnlyCtx = assertNotNull(textOnly["context"]?.jsonObject)
        assertEquals(setOf("text"), textOnlyCtx.keys)
        assertEquals("Artin: 检查下语音转写", textOnlyCtx["text"]?.jsonPrimitive?.content)
    }

    @Test
    fun metricsFrameClampsValuesAndOmitsWhenAllNull() {
        assertNull(buildDictationV2MetricsFrame(DictationClientMetricsPayload()))
        val raw =
            assertNotNull(
                buildDictationV2MetricsFrame(
                    DictationClientMetricsPayload(
                        clientPermitMs = -50L,
                        clientConnectMs = 12L,
                        clientMicStartMs = 45L,
                        clientFirstPartialMs = 999_999L,
                        clientFinishingMs = 310L,
                    ),
                ),
            )
        val obj = Json.parseToJsonElement(raw).jsonObject
        assertEquals("metrics", obj["deck"]?.jsonPrimitive?.content)
        assertEquals(0L, obj["client_permit_ms"]?.jsonPrimitive?.long)
        assertEquals(12L, obj["client_connect_ms"]?.jsonPrimitive?.long)
        assertEquals(45L, obj["client_mic_start_ms"]?.jsonPrimitive?.long)
        assertEquals(DICTATION_CLIENT_METRICS_MAX_MS, obj["client_first_partial_ms"]?.jsonPrimitive?.long)
        assertEquals(310L, obj["client_finishing_ms"]?.jsonPrimitive?.long)
    }

    @Test
    fun permitToStringNeverLeaksRawTokenAndPolicyParsesReusableFlagLeniently() {
        val secret = "hv2.k1.super_secret_token_do_not_log"
        val permit = reusablePermit(token = secret)
        assertFalse(secret in permit.toString(), "DictationPermit.toString() must redact raw token")

        val parsedTrue =
            parseDictationClientPolicyInput(Json.parseToJsonElement("""{"reusablePermit":true}"""))
        assertEquals(true, parsedTrue?.reusablePermit)
        assertTrue(resolveDictationClientPolicy(parsedTrue).reusablePermit)

        val parsedMalformed =
            parseDictationClientPolicyInput(Json.parseToJsonElement("""{"reusablePermit":"true"}"""))
        assertNull(parsedMalformed?.reusablePermit)
        assertFalse(resolveDictationClientPolicy(parsedMalformed).reusablePermit)
    }

    // -------------------------------------------------------------------------
    // 2. DictationReusablePool lifecycle, timings & security invariants
    // -------------------------------------------------------------------------

    @Test
    fun poolPrewarmSingleFlightWarmRecycleAndRefreshMargin() = runTest {
        val pool =
            DictationReusablePool(
                clock = { testScheduler.currentTime },
                scope = backgroundScope,
            )
        var permitCalls = 0
        val dialedUrls = mutableListOf<String>()
        val dialedAuthHeaders = mutableListOf<String?>()
        val openedSockets = mutableListOf<FakeSocket>()

        val permitGate = CompletableDeferred<Unit>()
        val permitProvider =
            DictationPermitProvider { request ->
                assertTrue(request.reusable)
                permitCalls += 1
                permitGate.await()
                DictationPermitResult.Issued(reusablePermit(nowMs = testScheduler.currentTime))
            }
        val transport =
            DictationStreamTransport { url, headers ->
                dialedUrls += url
                dialedAuthHeaders += headers["Authorization"]
                FakeSocket().also { openedSockets += it }
            }

        // Concurrent acquires share a single in-flight mint.
        val first = async { pool.acquireReusablePermit("srv-1:u-1", "srv-1", permitProvider) }
        val second = async { pool.acquireReusablePermit("srv-1:u-1", "srv-1", permitProvider) }
        runCurrent()
        assertEquals(1, permitCalls)
        permitGate.complete(Unit)
        assertIs<DictationReusablePermitAcquireResult.Ready>(first.await())
        assertIs<DictationReusablePermitAcquireResult.Ready>(second.await())
        assertEquals(1, permitCalls)
        assertTrue(pool.hasCachedPermit("srv-1:u-1"))

        // Prewarm opens 1 warm WS using Bearer auth and omits ?tp=.
        val prewarmed = pool.prewarm("srv-1:u-1", "srv-1", permitProvider, transport, openWarmStream = true)
        assertTrue(prewarmed)
        assertEquals(1, permitCalls, "prewarm reuses cached 1h token")
        assertEquals(1, openedSockets.size)
        assertEquals("wss://live.example.test/v1/stream", dialedUrls.single())
        assertFalse("tp=" in dialedUrls.single(), "reusable WS dial must omit ?tp=")
        assertEquals("Bearer hv2.k1.reusable.secret_tok_999", dialedAuthHeaders.single())
        assertTrue(pool.hasWarmStream("srv-1:u-1"))

        // After 50 s idle, warm socket is recycled cleanly with zero automatic reconnect churn.
        advanceTimeBy(DICTATION_REUSABLE_WARM_MAX_AGE_MS + 1L)
        runCurrent()
        assertTrue(openedSockets.single().closed)
        assertEquals(DICTATION_CLOSE_REASON_WARM_RECYCLED, openedSockets.single().closeReason)
        assertFalse(pool.hasWarmStream("srv-1:u-1"))
        assertEquals(1, openedSockets.size, "idle recycle must not churn reconnects")
        assertTrue(pool.hasCachedPermit("srv-1:u-1"), "1h token stays valid in memory")

        // Within 5 min of expiry, cached token expires early and triggers a fresh mint.
        advanceTimeBy(3_600_000L - DICTATION_REUSABLE_REFRESH_MARGIN_MS)
        runCurrent()
        assertFalse(pool.hasCachedPermit("srv-1:u-1"))
        val refreshed = pool.acquireReusablePermit("srv-1:u-1", "srv-1", permitProvider)
        assertIs<DictationReusablePermitAcquireResult.Ready>(refreshed)
        assertFalse(refreshed.fromCache)
        assertEquals(2, permitCalls)
    }

    @Test
    fun poolInvalidationIsGenerationFencedAndSeparatesWarmCloseFromClearAll() = runTest {
        val pool =
            DictationReusablePool(
                clock = { testScheduler.currentTime },
                scope = backgroundScope,
            )
        val mintGate = CompletableDeferred<Unit>()
        var mintCount = 0
        val slowProvider =
            DictationPermitProvider {
                mintCount += 1
                if (mintCount == 1) mintGate.await()
                DictationPermitResult.Issued(reusablePermit(nowMs = testScheduler.currentTime, token = "hv2.k1.tok.$mintCount"))
            }
        val sockets = mutableListOf<FakeSocket>()
        val transport = DictationStreamTransport { _, _ -> FakeSocket().also { sockets += it } }

        // Start a slow mint, then invalidateScope BEFORE it completes; its result must NOT populate the cache.
        val staleMint = async { pool.acquireReusablePermit("srv-1:u-1", "srv-1", slowProvider) }
        runCurrent()
        pool.invalidateScope("srv-1:u-1", "dictionary_updated")
        mintGate.complete(Unit)
        staleMint.await()
        assertFalse(pool.hasCachedPermit("srv-1:u-1"), "stale mint after invalidateScope must be discarded")

        // Now populate 2 scopes with warm streams.
        assertTrue(pool.prewarm("srv-1:u-1", "srv-1", slowProvider, transport, openWarmStream = true))
        assertTrue(pool.prewarm("srv-2:u-1", "srv-2", slowProvider, transport, openWarmStream = true))
        assertEquals(2, sockets.size)

        // closeWarmStreams closes warm sockets while preserving valid 1h tokens.
        pool.closeWarmStreams("app_background")
        runCurrent()
        assertTrue(sockets.all { it.closed })
        assertFalse(pool.hasWarmStream("srv-1:u-1"))
        assertFalse(pool.hasWarmStream("srv-2:u-1"))
        assertTrue(pool.hasCachedPermit("srv-1:u-1"))
        assertTrue(pool.hasCachedPermit("srv-2:u-1"))

        // clearAll wipes everything immediately.
        pool.clearAll("signed_out")
        assertFalse(pool.hasCachedPermit("srv-1:u-1"))
        assertFalse(pool.hasCachedPermit("srv-2:u-1"))
    }

    @Test
    fun poolEntersCooldownOnReusableDisabledAndFailsClosedWithoutReusableTrue() = runTest {
        val pool =
            DictationReusablePool(
                clock = { testScheduler.currentTime },
                scope = backgroundScope,
            )
        var calls = 0
        val disabledProvider =
            DictationPermitProvider {
                calls += 1
                DictationPermitResult.Refused(
                    error = DictationError(code = DictationErrorCode.ReusableDisabled, isNetworkFailure = false, fromPermit = true),
                    networkFailure = false,
                )
            }

        val first = pool.acquireReusablePermit("srv-off:u-1", "srv-off", disabledProvider)
        assertEquals(DictationReusablePermitAcquireResult.FallbackToSingleUse(reusableDisabled = true), first)
        assertTrue(pool.isInDisabledCooldown("srv-off:u-1"))
        assertEquals(1, calls)

        // Second call during 10m cooldown skips HTTP entirely.
        val second = pool.acquireReusablePermit("srv-off:u-1", "srv-off", disabledProvider)
        assertEquals(DictationReusablePermitAcquireResult.FallbackToSingleUse(reusableDisabled = true), second)
        assertEquals(1, calls)

        // Fail-closed: response missing `reusable: true` is never cached.
        val nonReusableProvider = DictationPermitProvider { DictationPermitResult.Issued(singleUsePermit(testScheduler.currentTime)) }
        val nonReusable = pool.acquireReusablePermit("srv-old:u-1", "srv-old", nonReusableProvider)
        assertEquals(DictationReusablePermitAcquireResult.FallbackToSingleUse(reusableDisabled = false), nonReusable)
        assertFalse(pool.hasCachedPermit("srv-old:u-1"))
    }

    // -------------------------------------------------------------------------
    // 3. DictationEngine end-to-end reusable, metrics & fallback behaviors
    // -------------------------------------------------------------------------

    @Test
    fun engineConsumesWarmStreamSendsContextAndMetricsAndRefillsWarmSlot() = runTest {
        val pool =
            DictationReusablePool(
                clock = { testScheduler.currentTime },
                scope = backgroundScope,
            )
        val sockets = mutableListOf<FakeSocket>()
        var permitCalls = 0
        val audio = FakeAudioSource()
        val events = mutableListOf<DictationEvent>()

        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            permitCalls += 1
                            assertTrue(req.reusable)
                            DictationPermitResult.Issued(reusablePermit(nowMs = testScheduler.currentTime))
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        reusablePool = pool,
                        onEvent = { events += it },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        assertTrue(engine.prewarmReusable(reusableScopeKey = "srv-1:u-1", serverScopeKey = "srv-1", openWarmStream = true))
        assertEquals(1, permitCalls)
        assertEquals(1, sockets.size)
        val warmSocket = sockets[0]

        val transcripts = mutableListOf<String>()
        engine.start(
            request =
                DictationStartRequest(
                    scopeKey = "srv-1",
                    reusableScopeKey = "srv-1:u-1",
                    reusablePermitEnabled = true,
                    language = "zh-CN",
                    startContext =
                        DictationStartContext(
                            text = "Kate: 看下听写上下文",
                            draftBefore = "Hi",
                            contactHints = listOf("Tenny"),
                        ),
                ),
            sink = DictationTranscriptSink { transcripts += it.text; DictationApplyResult.Applied },
        )
        runCurrent()

        // Consumed warm socket with 0 extra permit mints, sent start with language + context, and refilled a standby warm socket.
        assertEquals(1, permitCalls)
        assertEquals(2, sockets.size, "background warm refill should open a fresh standby warm socket")
        assertTrue(pool.hasWarmStream("srv-1:u-1"))

        val startObj = Json.parseToJsonElement(warmSocket.sentTexts.first()).jsonObject
        assertEquals("start", startObj["deck"]?.jsonPrimitive?.content)
        assertEquals("zh", startObj["language"]?.jsonPrimitive?.content)
        assertEquals("Kate: 看下听写上下文", startObj["context"]?.jsonObject?.get("text")?.jsonPrimitive?.content)
        assertEquals("Hi", startObj["context"]?.jsonObject?.get("draft_before")?.jsonPrimitive?.content)

        val freshTraceId = "fedcba9876543210fedcba9876543210"
        warmSocket.pushText("""{"deck":"ready","session_id":"utterance_1","trace_id":"$freshTraceId"}""")
        warmSocket.pushText("""{"deck":"text","text":"你好","stable_len":2}""")
        runCurrent()

        val readyEvent = events.filterIsInstance<DictationEvent.Ready>().single()
        assertEquals(freshTraceId, readyEvent.traceId)
        assertEquals(listOf("你好"), transcripts)
        assertTrue(
            warmSocket.sentTexts.any { Json.parseToJsonElement(it).jsonObject["deck"]?.jsonPrimitive?.content == "metrics" },
            "reusable stream must emit {deck:metrics} on first partial",
        )

        engine.stop(DictationStopReason.Button)
        runCurrent()
        val decks = warmSocket.sentTexts.map { Json.parseToJsonElement(it).jsonObject["deck"]?.jsonPrimitive?.content }
        assertEquals("stop", decks.last())
        assertTrue(decks.count { it == "metrics" } >= 2, "final {deck:metrics} should be sent before stop")

        warmSocket.pushText("""{"deck":"done"}""")
        runCurrent()
        engine.dispose()
    }

    @Test
    fun engineFallsBackSmoothlyOnReusableDisabledAndRecoversDeadWarmSocketAndInvalidPermit() = runTest {
        // 1. ReusableDisabled -> falls back smoothly to single-use v2 (no metrics frame sent).
        run {
            val pool = DictationReusablePool(clock = { testScheduler.currentTime }, scope = backgroundScope)
            val sockets = mutableListOf<FakeSocket>()
            val requests = mutableListOf<Boolean>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { req ->
                                requests += req.reusable
                                if (req.reusable) {
                                    DictationPermitResult.Refused(
                                        DictationError(code = DictationErrorCode.ReusableDisabled, isNetworkFailure = false, fromPermit = true),
                                    )
                                } else {
                                    DictationPermitResult.Issued(singleUsePermit(testScheduler.currentTime))
                                }
                            },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { FakeAudioSource() },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            reusablePool = pool,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                    scope = backgroundScope,
                )
            engine.start(
                request =
                    DictationStartRequest(
                        scopeKey = "srv-off",
                        reusableScopeKey = "srv-off:u-1",
                        reusablePermitEnabled = true,
                        language = "en-US",
                        startContext = DictationStartContext(draftBefore = "Draft"),
                    ),
                sink = DictationTranscriptSink { DictationApplyResult.Applied },
            )
            runCurrent()
            assertEquals(listOf(true, false), requests)
            val sock = sockets.single()
            val startObj = Json.parseToJsonElement(sock.sentTexts.single()).jsonObject
            assertFalse("context" in startObj, "single-use fallback must omit context on start")
            sock.pushText("""{"deck":"ready"}""")
            sock.pushText("""{"deck":"text","text":"ok","stable_len":2}""")
            runCurrent()
            engine.stop(DictationStopReason.Button)
            runCurrent()
            assertTrue(
                sock.sentTexts.none { Json.parseToJsonElement(it).jsonObject["deck"]?.jsonPrimitive?.content == "metrics" },
                "non-reusable stream must never emit {deck:metrics}",
            )
            sock.pushText("""{"deck":"done"}""")
            runCurrent()
            engine.dispose()
        }

        // 2. Pre-ready warm socket death -> redials once with cached reusable token (0 extra mints).
        run {
            val pool = DictationReusablePool(clock = { testScheduler.currentTime }, scope = backgroundScope)
            val sockets = mutableListOf<FakeSocket>()
            var permitCalls = 0
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = {
                                permitCalls += 1
                                DictationPermitResult.Issued(reusablePermit(nowMs = testScheduler.currentTime))
                            },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { FakeAudioSource() },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            reusablePool = pool,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                    scope = backgroundScope,
                )
            assertTrue(engine.prewarmReusable("srv-2:u-1", "srv-2", openWarmStream = true))
            val deadWarm = sockets[0]
            engine.start(
                request = DictationStartRequest(scopeKey = "srv-2", reusableScopeKey = "srv-2:u-1", reusablePermitEnabled = true),
                sink = DictationTranscriptSink { DictationApplyResult.Applied },
            )
            runCurrent()
            deadWarm.closeFromServer(code = 1000, unexpected = true)
            runCurrent()
            assertEquals(1, permitCalls, "warm-socket pre-ready death redials with cached 1h token")
            val redialed = sockets.last { !it.closed && it.sentTexts.isNotEmpty() }
            redialed.pushText("""{"deck":"ready"}""")
            redialed.pushText("""{"deck":"done"}""")
            runCurrent()
            engine.dispose()
        }

        // 3. Pre-ready invalid_permit on reusable stream -> invalidates scope & recovers via fresh single-use permit.
        run {
            val pool = DictationReusablePool(clock = { testScheduler.currentTime }, scope = backgroundScope)
            val sockets = mutableListOf<FakeSocket>()
            val permitModes = mutableListOf<Boolean>()
            val engine =
                DictationEngine(
                    deps =
                        DictationDeps(
                            permitProvider = { req ->
                                permitModes += req.reusable
                                if (req.reusable) {
                                    DictationPermitResult.Issued(reusablePermit(nowMs = testScheduler.currentTime))
                                } else {
                                    DictationPermitResult.Issued(singleUsePermit(nowMs = testScheduler.currentTime))
                                }
                            },
                            streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                            audioSourceProvider = { FakeAudioSource() },
                            clock = { testScheduler.currentTime },
                            encoderDispatcher = null,
                            reusablePool = pool,
                        ),
                    config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                    scope = backgroundScope,
                )
            assertTrue(engine.prewarmReusable("srv-3:u-1", "srv-3", openWarmStream = true))
            val staleWarm = sockets[0]
            engine.start(
                request = DictationStartRequest(scopeKey = "srv-3", reusableScopeKey = "srv-3:u-1", reusablePermitEnabled = true),
                sink = DictationTranscriptSink { DictationApplyResult.Applied },
            )
            runCurrent()
            staleWarm.pushText("""{"deck":"error","code":"invalid_permit","message":"expired"}""")
            runCurrent()
            assertFalse(pool.hasCachedPermit("srv-3:u-1"), "invalid_permit must invalidate reusable scope")
            assertEquals(listOf(true, false), permitModes)
            val recovered = sockets.last { !it.closed && it.sentTexts.isNotEmpty() }
            recovered.pushText("""{"deck":"ready"}""")
            recovered.pushText("""{"deck":"done"}""")
            runCurrent()
            engine.dispose()
        }
    }

    @Test
    fun firstTimeStartConsumesWarmStreamOpenedDuringMicPermissionPrompt() = runTest {
        val pool = DictationReusablePool(clock = { testScheduler.currentTime }, scope = backgroundScope)
        val sockets = mutableListOf<FakeSocket>()
        val permitModes = mutableListOf<Boolean>()
        val permissionGate = CompletableDeferred<DictationAudioStartResult>()
        val gatedAudio =
            object : DictationAudioSource {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ
                override fun hasPermission(): Boolean = false
                override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult =
                    permissionGate.await()

                override suspend fun stop() = Unit
            }
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { req ->
                            permitModes += req.reusable
                            DictationPermitResult.Issued(reusablePermit(nowMs = testScheduler.currentTime))
                        },
                        streamTransport = { _, _ -> FakeSocket().also { sockets += it } },
                        audioSourceProvider = { gatedAudio },
                        clock = { testScheduler.currentTime },
                        encoderDispatcher = null,
                        reusablePool = pool,
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, stopPostRollMs = 0L),
                scope = backgroundScope,
            )

        // First-time mic tap starts dictation (suspended on OS permission prompt) while prewarmReusable runs in parallel.
        engine.start(
            request = DictationStartRequest(scopeKey = "srv-first", reusableScopeKey = "srv-first:u-1", reusablePermitEnabled = true),
            sink = DictationTranscriptSink { DictationApplyResult.Applied },
        )
        val prewarmJob = async { engine.prewarmReusable("srv-first:u-1", "srv-first", openWarmStream = true) }
        runCurrent()
        assertTrue(prewarmJob.await())
        assertEquals(listOf(true), permitModes, "exactly one reusable permit minted while permission prompt is open")
        assertEquals(1, sockets.size, "exactly one warm WebSocket opened while permission prompt is open")
        assertTrue(sockets[0].sentTexts.isEmpty(), "warm socket stays idle until mic starts")

        // User grants mic permission -> start() consumes the already-warm socket with 0 extra permits
        // and schedules a standby warm refill (2 total sockets, 1 permit).
        permissionGate.complete(DictationAudioStartResult.Started)
        runCurrent()
        assertEquals(listOf(true), permitModes, "must not mint a second permit after permission grant")
        assertTrue(sockets[0].sentTexts.any { it.contains(""""deck":"start"""") }, "must consume the warm socket opened during permission prompt")
        assertEquals(2, sockets.size, "background warm refill opens a fresh standby warm socket after consuming the first")
        assertTrue(sockets[1].sentTexts.isEmpty(), "refilled standby warm socket must stay idle")

        sockets[0].pushText("""{"deck":"ready"}""")
        sockets[0].pushText("""{"deck":"done"}""")
        runCurrent()
        engine.dispose()
    }

    @Test
    fun concurrentPrewarmCallsDeduplicateWarmSocketDialAndReprewarmAfter50sExpiry() = runTest {
        val pool =
            DictationReusablePool(
                clock = { testScheduler.currentTime },
                scope = backgroundScope,
            )
        var permitCalls = 0
        val dialGate = CompletableDeferred<Unit>()
        val sockets = mutableListOf<FakeSocket>()
        val permitProvider =
            DictationPermitProvider {
                permitCalls += 1
                DictationPermitResult.Issued(reusablePermit(nowMs = testScheduler.currentTime))
            }
        val transport =
            DictationStreamTransport { _, _ ->
                if (sockets.isEmpty()) {
                    dialGate.await()
                }
                FakeSocket().also { sockets += it }
            }

        // Two concurrent prewarm calls for the same scope (e.g. wide-screen main + side thread
        // returning to foreground together) share a single permit mint AND a single WS dial.
        val first = async { pool.prewarm("srv-1:u-1", "srv-1", permitProvider, transport, openWarmStream = true) }
        val second = async { pool.prewarm("srv-1:u-1", "srv-1", permitProvider, transport, openWarmStream = true) }
        runCurrent()
        dialGate.complete(Unit)
        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(1, permitCalls)
        assertEquals(1, sockets.size)
        assertTrue(sockets[0].sentTexts.isEmpty(), "prewarm must only open Raft WS and never send start")
        assertTrue(pool.hasWarmStream("srv-1:u-1"))

        // Calling prewarm again while the warm stream is still valid is a no-op.
        assertTrue(pool.prewarm("srv-1:u-1", "srv-1", permitProvider, transport, openWarmStream = true))
        assertEquals(1, permitCalls)
        assertEquals(1, sockets.size)

        // After 50 s idle expiry, the warm socket auto-closes with zero renewal churn; a subsequent
        // explicit prewarm opens 1 fresh Raft WS reusing the cached 1h permit.
        advanceTimeBy(DICTATION_REUSABLE_WARM_MAX_AGE_MS + 1L)
        runCurrent()
        assertTrue(sockets[0].closed)
        assertFalse(pool.hasWarmStream("srv-1:u-1"))
        assertEquals(1, sockets.size, "no background renewal loop after 50 s recycle")

        assertTrue(pool.prewarm("srv-1:u-1", "srv-1", permitProvider, transport, openWarmStream = true))
        assertEquals(1, permitCalls, "re-prewarm reuses cached 1h permit")
        assertEquals(2, sockets.size)
        assertTrue(sockets[1].sentTexts.isEmpty())
        assertTrue(pool.hasWarmStream("srv-1:u-1"))
    }
}
