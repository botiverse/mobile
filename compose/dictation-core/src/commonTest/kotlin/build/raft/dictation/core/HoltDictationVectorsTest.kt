@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.dictation.core

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/*
 * Replays botiverse-play/holt-live's shared voice dictation vectors (the `vectors/dictation` JSON files,
 * vendored at HOLT_DICTATION_VECTORS_SHA) against :dictation-core on every target.
 *
 * Every client-side case group runs here (pure protocol helpers + DictationEngine with fakes and
 * deterministic TestScope virtual time). Only the server-side parser group stays in SKIPPED_GROUPS.
 * Inside a run group, a case whose expectation differs from today's mobile behaviour is listed in
 * KNOWN_DIFFS with the D-number of the dictation-core design's difference table; such a case must
 * fail, and the run fails when it starts passing, so the list only shrinks as each difference is
 * fixed in follow-up PRs.
 */

/** Vector case id -> design difference id. Each of these cases must currently FAIL. */
internal val KNOWN_DIFFS: Map<String, String> =
    mapOf(
        // ws-v2-protocol
        "ready-with-valid-meta-normalizes-trace-id" to "D22", // ready's session_id / trace_id are dropped
        "before-ready-close-after-open-mints-fresh-v2-permit" to "D1", // the switch reuses the consumed permit
        "v2-invalid-permit" to "D6", // maps to connection_lost instead of failed
        "v2-protocol-error" to "D6", // maps to connection_lost instead of failed
        "v2-unavailable" to "D6", // post-ready unavailable is terminal, no HTTP fallback
        "upstream-failed" to "D6", // unknown wire code: no pre-ready switch, no HTTP fallback
        "unknown-code-maps-to-connection-lost" to "D6", // terminal, no pre-ready switch, no HTTP fallback
        "null-code-maps-to-connection-lost" to "D6", // missing code ignored by parser
        "pre-ready-4003-with-opus-falls-back-to-pcm16" to "D3", // close code 4003 not handled for Opus fallback
        "pre-ready-protocol-error-frame-with-opus-falls-back-to-pcm16" to "D2", // PCM16 redial reuses spent permit
        "post-ready-protocol-error-fails-closed" to "D4", // marks origin unsupported even after ready (and D6 error code)
        // policy-and-urls
        "three-letter-iso639" to "D7", // the Raft 9-language allowlist drops `yue`
        "v2-http-permit-valid" to "D11", // HTTP mode drops fallbackUrl
        // opus-frames
        "empty-packet-list" to "D19", // pack([]) has nothing to pack instead of an empty body
        "ogg-container-header-rejected" to "D19",
        "opus-head-header-rejected" to "D19",
        "opus-tags-header-rejected" to "D19",
        // http-fallback
        "opus-mid-stream-drop-with-supersede-and-trace" to "D12", // no traceparent on /v1/dictate
        "missing-session-id-rejected" to "D14",
        "non-boolean-refined-rejected" to "D14",
        "non-number-duration-ms-rejected" to "D14",
        "http-fallback-disabled-refusal-distinct-from-disabled" to "D15",
        "status-404-in-http-fallback-context" to "D15",
        "e-unsupported-media-type-415" to "D15",
        "e-invalid-400" to "D15",
        "e-busy-429-with-retry-after-header" to "D15",
        "dictation-rate-limited-with-retry-after-header" to "D15",
        "status-504-without-code-maps-to-timeout" to "D15",
        "status-500-maps-to-failed" to "D15",
        "primary-network-failure-retries-once-on-distinct-valid-fallback" to "D11", // no fallbackUrl retry on /v1/dictate
        "primary-network-drop-fallback-401-permit-used-retains-audio" to "D11", // no fallbackUrl retry on /v1/dictate
        // retention-buffer
        "ttl-strict-180s-boundary-and-non-extendable" to "D18", // DictationRetainedAudio has no clock expiry callback / wipe on expiry
        "ttl-zero-expires-immediately" to "D18",
        "opus-wire-cap-exact-boundary-and-overflow" to "D18", // fixed 2 MiB cap, no wipe on push overflow
        "opus-duration-cap-10min-boundary-and-overflow" to "D18", // duration tracked via PCM bytes, no recordOpusDurationMs
        "opus-packet-duration-accumulation-overflow" to "D18",
        "opus-empty-packet-noop-and-container-header-overflow" to "D18", // appendOpusPackets doesn't check OggS container header
        "pcm16-exact-cap-odd-byte-truncation-and-overflow" to "D18", // no odd-byte truncation, fixed 6 MiB cap
        "clear-resets-state-and-cancels-ttl" to "D18", // release() is terminal rather than reusable clear()
        "codec-mismatch-rejected-without-overflow" to "D18", // appendPcm in Opus mode counts PCM length instead of returning false
        // capture-guards
        "non-zero-rms-disables-dead-mic" to "D20", // dead-mic checks PCM bytes only, ignores rms > 0
    )

/** `file:group` -> why the group does not run against :dictation-core. */
internal val SKIPPED_GROUPS: Map<String, String> =
    mapOf(
        "ws-v2-protocol:clientFrameServerParseCases" to
            "server-side parser; the client side is covered by clientStartFrameCases' expectedFrame",
    )

/** Single cases of a run group that belong to another layer. */
internal val SKIPPED_CASES: Map<String, String> =
    mapOf(
        "ws-dictation-disabled-refusal" to "ws context: Raft permit refusal parsing stays in :shared-data",
        "status-404-in-ws-context" to "ws context: Raft permit refusal parsing stays in :shared-data",
        "dictation-quota-exceeded-with-v2-details-and-retry-after" to
            "ws context: Raft permit refusal parsing stays in :shared-data",
    )

private const val SCHEMA_VERSION = 1

private val vectorJson = Json { }

internal fun holtVectorFile(name: String): JsonObject =
    vectorJson.parseToJsonElement(checkNotNull(HOLT_DICTATION_VECTOR_FILES[name]) { "$name is not vendored" }).jsonObject

private fun JsonObject.cases(group: String): List<JsonObject> = getValue(group).jsonArray.map { it.jsonObject }

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.id(): String = getValue("id").jsonPrimitive.content

private fun b64(value: String): ByteArray = Base64.decode(value)

private fun b64(bytes: ByteArray): String = Base64.encode(bytes)

/** Outcome of one case: `null` passes, otherwise what differs. */
private typealias CaseCheck = (JsonObject) -> String?

/** Tally of one run group, for the summary. */
internal data class GroupResult(
    val key: String,
    val passed: List<String>,
    val knownDiffs: List<String>,
    val skipped: List<String>,
    val unexpectedFailures: List<String>,
    val unexpectedPasses: List<String>,
)

internal fun runVectorGroup(file: String, group: String, check: CaseCheck): GroupResult {
    val passed = mutableListOf<String>()
    val known = mutableListOf<String>()
    val skipped = mutableListOf<String>()
    val failures = mutableListOf<String>()
    val unexpectedPasses = mutableListOf<String>()
    for (case in holtVectorFile(file).cases(group)) {
        val id = case.id()
        if (id in SKIPPED_CASES) {
            skipped += id
            continue
        }
        val failure =
            try {
                check(case)
            } catch (error: Throwable) {
                "threw $error"
            }
        val diff = KNOWN_DIFFS[id]
        when {
            failure == null && diff == null -> passed += id
            failure == null -> unexpectedPasses += "$id now passes: remove it ($diff) from KNOWN_DIFFS"
            diff != null -> known += id
            else -> failures += "$id: $failure"
        }
    }
    return GroupResult("${file.removeSuffix(".vectors.json")}:$group", passed, known, skipped, failures, unexpectedPasses)
}

private fun eq(name: String, expected: Any?, actual: Any?): String? =
    if (expected == actual) null else "$name expected <$expected> got <$actual>"

private fun firstFailure(vararg checks: String?): String? = checks.firstOrNull { it != null }

private fun runGroup(file: String, group: String, check: CaseCheck): Triple<String, String, CaseCheck> = Triple(file, group, check)

/** Every run group with its case check. */
internal val RUN_GROUPS: List<Triple<String, String, CaseCheck>> =
    listOf(
        // ---- ws-v2-protocol ----
        runGroup("ws-v2-protocol", "clientStartFrameCases") { case ->
            val input = case.getValue("input").jsonObject
            val mode = input.str("mode")?.let { m -> DictationSessionMode.entries.first { it.wire == m } } ?: DictationSessionMode.Tap
            val codec = DictationAudioCodec.entries.first { it.wire == input.str("codec") }
            val frame = buildDictationV2StartFrame(sampleRateHz = input.getValue("sampleRate").jsonPrimitive.int, mode = mode, codec = codec)
            eq("frame", case.getValue("expectedFrame"), vectorJson.parseToJsonElement(frame))
        },
        runGroup("ws-v2-protocol", "serverFrameParseCases") { case ->
            val expected = case["expected"]?.takeUnless { it is JsonNull }?.jsonObject
            val actual = parseDictationV2ServerFrame(case.getValue("raw").jsonPrimitive.content)
            eq("frame", expected, actual?.toVectorJson())
        },
        runGroup("ws-v2-protocol", "upstreamErrorClassificationCases") { case -> checkUpstreamErrorClassification(case) },
        runGroup("ws-v2-protocol", "fallbackUrlSwitchCases") { case -> checkFallbackUrlSwitch(case) },
        runGroup("ws-v2-protocol", "opus4003FallbackCases") { case -> checkOpus4003Fallback(case) },
        // ---- policy-and-urls ----
        runGroup("policy-and-urls", "policyCases") { case ->
            val policy =
                resolveDictationClientPolicy(
                    input = parseDictationClientPolicyInput(case["input"]),
                    hasFallbackUrl = case.getValue("hasFallbackUrl").jsonPrimitive.boolean,
                )
            firstFailure(
                eq("policy", case.getValue("expected"), policy.toVectorJson()),
                eq("opusAllowed", case.getValue("expectedOpusAllowed").jsonPrimitive.boolean, policy.opusAllowed),
                eq("httpFallback", case.getValue("expectedHttpFallbackAllowed").jsonPrimitive.boolean, policy.httpFallback),
            )
        },
        runGroup("policy-and-urls", "wsUrlCases") { case ->
            val allowInsecureLocalhost = case.getValue("allowInsecureLocalhost").jsonPrimitive.boolean
            eq("valid", case.getValue("expectedValid").jsonPrimitive.boolean, isValidDictationStreamUrl(case.str("url"), allowInsecureLocalhost))
        },
        runGroup("policy-and-urls", "httpDictateUrlCases") { case ->
            val allowInsecureLocalhost = case.getValue("allowInsecureLocalhost").jsonPrimitive.boolean
            eq("valid", case.getValue("expectedValid").jsonPrimitive.boolean, isValidDictationHttpUrl(case.str("url"), allowInsecureLocalhost))
        },
        runGroup("policy-and-urls", "permitTokenCases") { case ->
            eq("valid", case.getValue("expectedValid").jsonPrimitive.boolean, isValidDictationPermitToken(case.str("token")!!))
        },
        runGroup("policy-and-urls", "languageNormalizationCases") { case ->
            eq("language", case.str("expected"), normalizeDictationLanguage(case.str("input")))
        },
        runGroup("policy-and-urls", "permitParseCases") { case ->
            val mode = if (case.str("mode") == "http") DictationPermitMode.Http else DictationPermitMode.Ws
            val allowInsecureLocalhost = case.getValue("allowInsecureLocalhost").jsonPrimitive.boolean
            val parsed = parseDictationPermit(case.getValue("input").toString(), mode = mode, allowInsecureLocalhost = allowInsecureLocalhost)
            val expectedValid = case.getValue("expectedValid").jsonPrimitive.boolean
            if (!expectedValid) {
                if (parsed == null) null else "expected invalid permit, got $parsed"
            } else {
                if (parsed == null) {
                    "expected valid permit, got null"
                } else {
                    firstFailure(
                        eq("fallbackUrl", case.str("expectedFallbackUrl"), parsed.fallbackUrl),
                        eq("traceId", case.str("expectedTraceId"), parsed.traceId),
                    )
                }
            }
        },
        // ---- opus-frames ----
        runGroup("opus-frames", "roundTripCases") { case ->
            val packets = case.getValue("packetsBase64").jsonArray.map { b64(it.jsonPrimitive.content) }
            when (val packed = packDictationOpusFrames(packets)) {
                is DictationOpusPackResult.Packed ->
                    firstFailure(
                        eq("packed", case.str("expectedPackedBase64"), b64(packed.bytes)),
                        when (val back = unpackDictationOpusFrames(packed.bytes)) {
                            is DictationOpusUnpackResult.Unpacked -> eq("unpacked", packets.map(::b64), back.packets.map(::b64))
                            is DictationOpusUnpackResult.Rejected -> "unpack rejected ${back.error}"
                        },
                    )
                else -> "pack returned $packed"
            }
        },
        runGroup("opus-frames", "packRejectCases") { case ->
            val packets = case.getValue("packetsBase64").jsonArray.map { b64(it.jsonPrimitive.content) }
            val result = packDictationOpusFrames(packets, maxPacketBytes = case.getValue("maxPacketBytes").jsonPrimitive.int)
            eq("error", case.getValue("expectedErrorCode").jsonPrimitive.int, (result as? DictationOpusPackResult.Rejected)?.error?.opusErrorCode)
        },
        runGroup("opus-frames", "unpackRejectCases") { case ->
            val result =
                unpackDictationOpusFrames(
                    framed = b64(case.str("framedBase64")!!),
                    maxPacketBytes = case.getValue("maxPacketBytes").jsonPrimitive.int,
                    maxPackets = case["maxPackets"]?.jsonPrimitive?.intOrNull,
                )
            eq("error", case.getValue("expectedErrorCode").jsonPrimitive.int, (result as? DictationOpusUnpackResult.Rejected)?.error?.opusErrorCode)
        },
        runGroup("opus-frames", "packetClassificationCases") { case ->
            val actual = classifyDictationOpusPacket(b64(case.str("packetBase64")!!), case.getValue("maxPacketBytes").jsonPrimitive.int)
            eq("class", case.str("expected"), actual.wire)
        },
        // ---- http-fallback ----
        runGroup("http-fallback", "requestHeaderCases") { case -> checkRequestHeaders(case) },
        runGroup("http-fallback", "responseParseCases") { case ->
            val body = case.str("bodyText")
            val parsed = parseDictationHttpTranscript(body)
            if (case.getValue("expectedOk").jsonPrimitive.boolean) {
                eq("result", case.getValue("expectedResult"), parsed?.toVectorJson())
            } else {
                firstFailure(
                    if (parsed != null) "accepted as $parsed" else null,
                    eq(
                        "retainAudio",
                        case["expectedRetainAudio"]?.jsonPrimitive?.booleanOrNull ?: true,
                        classifyDictationHttpUpload(DictationHttpUploadResponse(200, body)) is DictationHttpUploadOutcome.Retryable,
                    ),
                )
            }
        },
        runGroup("http-fallback", "httpErrorClassificationCases") { case -> checkHttpErrorClassification(case) },
        runGroup("http-fallback", "fallbackUrlRetryCases") { case -> checkFallbackUrlRetry(case) },
        // ---- retention-buffer ----
        runGroup("retention-buffer", "sequenceCases") { case -> checkRetentionSequence(case) },
        // ---- capture-guards ----
        runGroup("capture-guards", "deadMicCases") { case -> checkDeadMic(case) },
        runGroup("capture-guards", "shortTapCases") { case -> checkShortTap(case) },
        runGroup("capture-guards", "durationCapResolutionCases") { case -> checkDurationCapResolution(case) },
    )

// ---- Engine-driven vector runners ----

private class VectorFakeSocket : DictationStreamSocket {
    private val channel = Channel<DictationSocketEvent>(Channel.UNLIMITED)
    override val events: Flow<DictationSocketEvent> = channel.receiveAsFlow()
    val sentTexts = mutableListOf<String>()
    val sentBinaries = mutableListOf<ByteArray>()
    var closed = false

    fun pushText(text: String) {
        channel.trySend(DictationSocketEvent.Text(text))
    }

    fun closeFromServer(code: Int? = 1006, unexpected: Boolean? = true) {
        channel.trySend(DictationSocketEvent.Closed(code = code, unexpected = unexpected))
        channel.close()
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
        channel.close()
    }
}

private class VectorFakeAudioSource(
    override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ,
) : DictationAudioSource {
    private var chunkHandler: ((ByteArray, Float?) -> Unit)? = null
    var stopCalls = 0

    override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult {
        chunkHandler = onChunk
        return DictationAudioStartResult.Started
    }

    override suspend fun stop() {
        stopCalls += 1
        chunkHandler = null
    }

    fun emit(pcm16: ByteArray, level: Float? = null) {
        chunkHandler?.invoke(pcm16, level)
    }
}

private class VectorFakeOpusEncoder : DictationOpusEncoder {
    override val wireSampleRateHz: Int = 16_000
    override fun encode(pcm16LeMono: ByteArray): List<ByteArray> = listOf(byteArrayOf(0x78, 0x01, 0x02))
    override fun flush(): List<ByteArray> = emptyList()
    override fun release() = Unit
}

private fun vectorErrorFrameJson(codeRaw: String?): String =
    if (codeRaw == null) {
        """{"deck":"error"}"""
    } else {
        JsonObject(mapOf("deck" to JsonPrimitive("error"), "code" to JsonPrimitive(codeRaw))).toString()
    }

private fun checkUpstreamErrorClassification(case: JsonObject): String? {
    val codeRaw = case.str("codeRaw")
    val expectedErrorCode = case.str("expectedErrorCode")
    val expectedRecoverable = case.getValue("recoverableForHttpFallback").jsonPrimitive.boolean
    val expectedPreReadySwitch = case.getValue("preReadyCanSwitchFallbackUrl").jsonPrimitive.boolean
    val expectedFinishing = case.str("finishingBehavior")

    // Run A: pre-ready error with fallbackUrl present
    val preReadySwitched: Boolean
    val preReadyErrorCode: String?
    run {
        val ts = TestScope()
        val sockets = mutableListOf<VectorFakeSocket>()
        val audio = VectorFakeAudioSource()
        val failedEvents = mutableListOf<DictationEvent.Failed>()
        val permit =
            DictationPermit(
                token = "hv2.k1.ws.sig",
                url = "wss://primary.example.test/v1/stream",
                fallbackUrl = "wss://fallback.example.test/v1/stream",
                expiresAtMs = 1_000_000L,
                maxDurationSeconds = 600,
                policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = false), hasFallbackUrl = true),
            )
        val engine =
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = { DictationPermitResult.Issued(permit) },
                        streamTransport = { _, _ -> VectorFakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        clock = { ts.testScheduler.currentTime },
                        encoderDispatcher = null,
                        onEvent = { if (it is DictationEvent.Failed) failedEvents += it },
                    ),
                config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, deadMicSilenceMs = 0L),
                scope = ts.backgroundScope,
            )
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        ts.testScheduler.runCurrent()
        sockets[0].pushText(vectorErrorFrameJson(codeRaw))
        ts.testScheduler.runCurrent()
        preReadySwitched = sockets.size >= 2
        if (preReadySwitched) {
            sockets[1].pushText(vectorErrorFrameJson(codeRaw))
            ts.testScheduler.runCurrent()
        }
        preReadyErrorCode = failedEvents.lastOrNull()?.error?.code?.wire
        engine.dispose()
        ts.backgroundScope.cancel()
    }

    // Run B: post-ready error during finishing (background drain) with httpFallback=true
    val finishingUploaded: Boolean
    run {
        val ts = TestScope()
        val sockets = mutableListOf<VectorFakeSocket>()
        val audio = VectorFakeAudioSource()
        val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        var httpUploads = 0
        val httpTransport =
            object : DictationHttpTransport {
                override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                    httpUploads += 1
                    return DictationHttpResponse(200, bodyText = """{"text":"ok","duration_ms":100,"refined":true,"session_id":"sess_123456789012"}""")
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
                                DictationPermitResult.Issued(
                                    DictationPermit(
                                        token = "hv2.k1.ws.sig",
                                        url = "wss://primary.example.test/v1/stream",
                                        expiresAtMs = 1_000_000L,
                                        maxDurationSeconds = 600,
                                        policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = true)),
                                    ),
                                )
                            }
                        },
                        streamTransport = { _, _ -> VectorFakeSocket().also { sockets += it } },
                        audioSourceProvider = { audio },
                        httpTransport = httpTransport,
                        httpFallbackGateCache = gate,
                        clock = { ts.testScheduler.currentTime },
                        encoderDispatcher = null,
                    ),
                config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
                scope = ts.backgroundScope,
            )
        engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
        ts.testScheduler.runCurrent()
        sockets[0].pushText("""{"deck":"ready"}""")
        ts.testScheduler.runCurrent()
        audio.emit(ByteArray(3_200) { 3 })
        engine.stop(DictationStopReason.Button)
        ts.testScheduler.runCurrent()
        sockets[0].pushText(vectorErrorFrameJson(codeRaw))
        ts.testScheduler.runCurrent()
        finishingUploaded = httpUploads > 0
        engine.dispose()
        ts.backgroundScope.cancel()
    }

    val actualFinishing = if (finishingUploaded) "stop_disconnected" else "fail_stream"
    return firstFailure(
        eq("errorCode", expectedErrorCode, preReadyErrorCode),
        eq("preReadyCanSwitchFallbackUrl", expectedPreReadySwitch, preReadySwitched),
        eq("recoverableForHttpFallback", expectedRecoverable, finishingUploaded),
        eq("finishingBehavior", expectedFinishing, actualFinishing),
    )
}

private fun checkFallbackUrlSwitch(case: JsonObject): String? {
    val hasFallbackUrl = case.getValue("hasFallbackUrl").jsonPrimitive.boolean
    val reachedReady = case.getValue("reachedReady").jsonPrimitive.boolean
    val alreadySwitched = case.getValue("alreadySwitched").jsonPrimitive.boolean
    val wsOpened = case.getValue("wsOpened").jsonPrimitive.boolean

    val decision =
        decideDictationFallbackSwitch(
            hasFallbackUrl = hasFallbackUrl,
            reachedReady = reachedReady,
            alreadySwitched = alreadySwitched,
        )
    val decisionAction =
        when (decision.action) {
            DictationFallbackSwitchAction.SwitchToFallback -> "switch_to_fallback"
            DictationFallbackSwitchAction.FailConnectionLost -> "fail_connection_lost"
        }

    // Verify engine permit-minting count when switching after HTTP 101 open (D1).
    val ts = TestScope()
    var wsPermitsMinted = 0
    val sockets = mutableListOf<VectorFakeSocket>()
    val dialedUrls = mutableListOf<String>()
    val audio = VectorFakeAudioSource()
    val permit =
        DictationPermit(
            token = "hv2.k1.ws.sig",
            url = "wss://primary.example.test/v1/stream",
            fallbackUrl = if (hasFallbackUrl) "wss://fallback.example.test/v1/stream" else null,
            expiresAtMs = 1_000_000L,
            maxDurationSeconds = 600,
            policy = resolveDictationClientPolicy(DictationClientPolicyInput(connectTimeoutMs = 2_000L, fallbackAfterMs = 1_000L), hasFallbackUrl = hasFallbackUrl),
        )
    val engine =
        DictationEngine(
            deps =
                DictationDeps(
                    permitProvider = {
                        wsPermitsMinted += 1
                        DictationPermitResult.Issued(permit)
                    },
                    streamTransport = { url, _ ->
                        dialedUrls += url
                        if (dialedUrls.size == 1 && !wsOpened) {
                            throw RuntimeException("connect failed before 101")
                        }
                        VectorFakeSocket().also { sockets += it }
                    },
                    audioSourceProvider = { audio },
                    clock = { ts.testScheduler.currentTime },
                    encoderDispatcher = null,
                ),
            config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, deadMicSilenceMs = 0L),
            scope = ts.backgroundScope,
        )
    engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
    ts.testScheduler.runCurrent()
    if (wsOpened && !alreadySwitched) {
        if (reachedReady) {
            sockets[0].pushText("""{"deck":"ready"}""")
            ts.testScheduler.runCurrent()
        }
        sockets[0].closeFromServer(code = 1006, unexpected = true)
        ts.testScheduler.runCurrent()
    }
    val mintedFreshPermit = wsPermitsMinted > 1
    engine.dispose()
    ts.backgroundScope.cancel()

    return firstFailure(
        eq("action", case.str("expectedAction"), decisionAction),
        eq("usedFallback", case.getValue("expectedUsedFallback").jsonPrimitive.boolean, decision.usedFallback),
        eq("requiresFreshV2Permit", case.getValue("requiresFreshV2Permit").jsonPrimitive.boolean, mintedFreshPermit),
    )
}

private fun checkOpus4003Fallback(case: JsonObject): String? {
    val state = case.getValue("state").jsonObject
    val ready = state.getValue("ready").jsonPrimitive.boolean
    val finishing = state.getValue("finishing").jsonPrimitive.boolean
    val activeCodec = state.str("activeCodec")!!
    val event = case.getValue("event").jsonObject
    val eventKind = event.str("kind")!!

    val ts = TestScope()
    val streamUrl = "wss://live.example.test/v1/stream"
    val origin = dictationStreamOrigin(streamUrl)!!
    val opusCache = DictationOpusCapabilityCache(nowMillis = { ts.testScheduler.currentTime })
    if (activeCodec == "opus") {
        opusCache.recordHealth(origin, setOf("pcm16", "opus"))
    }
    var wsPermitCalls = 0
    val sockets = mutableListOf<VectorFakeSocket>()
    val failedEvents = mutableListOf<DictationEvent.Failed>()
    val audio = VectorFakeAudioSource()
    val permit =
        DictationPermit(
            token = "hv2.k1.ws.sig",
            url = streamUrl,
            expiresAtMs = 1_000_000L,
            maxDurationSeconds = 600,
            policy =
                resolveDictationClientPolicy(
                    DictationClientPolicyInput(
                        audioCodecs = if (activeCodec == "opus") listOf("opus", "pcm16") else listOf("pcm16"),
                        httpFallback = false,
                    ),
                ),
        )
    val engine =
        DictationEngine(
            deps =
                DictationDeps(
                    permitProvider = {
                        wsPermitCalls += 1
                        DictationPermitResult.Issued(permit)
                    },
                    streamTransport = { _, _ -> VectorFakeSocket().also { sockets += it } },
                    audioSourceProvider = { audio },
                    opusEncoderFactoryProvider = { DictationOpusEncoderFactory { VectorFakeOpusEncoder() } },
                    opusCapabilityCache = opusCache,
                    clock = { ts.testScheduler.currentTime },
                    encoderDispatcher = null,
                    onEvent = { if (it is DictationEvent.Failed) failedEvents += it },
                ),
            config = DictationConfig(enableHttpFallback = false, enableCodecProbe = false, minRecordingMs = 0L, deadMicSilenceMs = 0L, stopPostRollMs = 0L),
            scope = ts.backgroundScope,
        )
    engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
    ts.testScheduler.runCurrent()
    if (ready) {
        sockets[0].pushText("""{"deck":"ready"}""")
        ts.testScheduler.runCurrent()
    }
    if (finishing) {
        engine.stop(DictationStopReason.Button)
        ts.testScheduler.runCurrent()
    }
    when (eventKind) {
        "close" -> sockets[0].closeFromServer(code = event.getValue("closeCode").jsonPrimitive.int, unexpected = true)
        "error_frame" -> sockets[0].pushText(vectorErrorFrameJson(event.str("code")))
        else -> return "unknown event kind $eventKind"
    }
    ts.testScheduler.runCurrent()

    val markedUnsupported = opusCache.status(origin) == DictationOpusHostStatus.Refused
    val reconnected = sockets.size >= 2
    val reconnectCodec =
        if (reconnected) {
            val startJson = sockets[1].sentTexts.firstOrNull()?.let { vectorJson.parseToJsonElement(it).jsonObject }
            startJson?.str("codec") ?: "pcm16"
        } else {
            null
        }
    val failedError = failedEvents.lastOrNull()?.error
    val actualAction =
        when {
            reconnected && reconnectCodec == "pcm16" ->
                if (wsPermitCalls >= 2) "fallback_opus_to_pcm16_with_fresh_permit" else "fallback_opus_to_pcm16_reusing_permit"
            failedError != null && failedError.streamErrorCode != null -> "fail_closed"
            failedError?.code == DictationErrorCode.ConnectionLost -> "fail_connection_lost"
            else -> "none"
        }
    engine.dispose()
    ts.backgroundScope.cancel()

    val expectedErrorCode = case.str("expectedErrorCode")
    return firstFailure(
        eq("action", case.str("expectedAction"), actualAction),
        eq("markOriginUnsupported", case.getValue("expectedMarkOriginUnsupported").jsonPrimitive.boolean, markedUnsupported),
        eq("reconnectCodec", case.str("expectedReconnectCodec"), reconnectCodec),
        if (expectedErrorCode != null) eq("errorCode", expectedErrorCode, failedError?.code?.wire) else null,
    )
}

private fun checkFallbackUrlRetry(case: JsonObject): String? {
    val primaryUrl = case.str("url")!!
    val fallbackUrl = case.str("fallbackUrl")
    val primaryOutcome = case["primaryOutcome"]?.takeUnless { it is JsonNull }?.jsonObject
    val fallbackOutcome = case["fallbackOutcome"]?.takeUnless { it is JsonNull }?.jsonObject

    val ts = TestScope()
    val fetchedUrls = mutableListOf<String>()
    val failedEvents = mutableListOf<DictationEvent.Failed>()
    val resolvedResults = mutableListOf<DictationFallbackResult>()
    var transcriptCount = 0
    val audio = VectorFakeAudioSource()
    val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }

    fun executeOutcome(outcome: JsonObject?): DictationHttpResponse {
        val obj = outcome ?: throw RuntimeException("unexpected fetch")
        return when (obj.str("kind")) {
            "network_error" -> throw RuntimeException("simulated_network_error")
            "http_response" ->
                DictationHttpResponse(
                    status = obj.getValue("status").jsonPrimitive.int,
                    bodyText = obj.str("bodyText"),
                )
            else -> throw RuntimeException("unknown outcome kind")
        }
    }

    val httpTransport =
        object : DictationHttpTransport {
            override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                fetchedUrls += url
                return if (fetchedUrls.size == 1) executeOutcome(primaryOutcome) else executeOutcome(fallbackOutcome)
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
                            DictationPermitResult.Issued(
                                DictationPermit(
                                    token = "hv2.k1.http.sig",
                                    url = primaryUrl,
                                    fallbackUrl = fallbackUrl,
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
                    clock = { ts.testScheduler.currentTime },
                    encoderDispatcher = null,
                    onEvent = { ev ->
                        when (ev) {
                            is DictationEvent.Failed -> failedEvents += ev
                            is DictationEvent.FallbackEntryResolved -> resolvedResults += ev.result
                            else -> Unit
                        }
                    },
                ),
            config = DictationConfig(stopPostRollMs = 0L, minRecordingMs = 0L, deadMicSilenceMs = 0L, enableCodecProbe = false),
            scope = ts.backgroundScope,
        )
    engine.start(
        DictationStartRequest(scopeKey = "srv-1"),
        DictationTranscriptSink {
            transcriptCount += 1
            DictationApplyResult.Applied
        },
    )
    ts.testScheduler.runCurrent()
    audio.emit(ByteArray(3_200) { 5 })
    engine.stop(DictationStopReason.Button)
    ts.testScheduler.runCurrent()

    val expectedFetchUrls = case.getValue("expectedFetchUrls").jsonArray.map { it.jsonPrimitive.content }
    val succeeded = transcriptCount > 0 && DictationFallbackResult.Ok in resolvedResults
    val usedFallbackUrl = fetchedUrls.size >= 2
    val retainAudio = engine.state.value.fallbackRetry != null
    val actualErrorCode =
        when {
            succeeded -> null
            failedEvents.isNotEmpty() -> failedEvents.last().error.code.wire
            else -> {
                val lastOutcome = if (fetchedUrls.size >= 2) fallbackOutcome else primaryOutcome
                when (lastOutcome?.str("kind")) {
                    "network_error" -> "connection_lost"
                    "http_response" -> {
                        val st = lastOutcome.getValue("status").jsonPrimitive.int
                        when (val c = classifyDictationHttpUpload(DictationHttpUploadResponse(st, lastOutcome.str("bodyText")))) {
                            is DictationHttpUploadOutcome.TooLong -> if (c.statusCode == 413) "too_large" else "duration_exceeded"
                            DictationHttpUploadOutcome.QuotaExceeded -> "quota_exceeded"
                            is DictationHttpUploadOutcome.Retryable ->
                                when {
                                    c.serverTimeout -> "timeout"
                                    c.statusCode == null -> "connection_lost"
                                    c.statusCode == 429 -> "rate_limited"
                                    else -> "unavailable"
                                }
                            is DictationHttpUploadOutcome.Rejected -> "unavailable"
                            is DictationHttpUploadOutcome.Ok -> null
                        }
                    }
                    else -> null
                }
            }
        }
    engine.dispose()
    ts.backgroundScope.cancel()

    val expectedRetain = case["expectedRetainAudioForManualRetry"]?.jsonPrimitive?.booleanOrNull
    return firstFailure(
        eq("fetchUrls", expectedFetchUrls, fetchedUrls),
        eq("success", case.getValue("expectedSuccess").jsonPrimitive.boolean, succeeded),
        eq("usedFallbackUrl", case.getValue("expectedUsedFallbackUrl").jsonPrimitive.boolean, usedFallbackUrl),
        eq("errorCode", case.str("expectedErrorCode"), actualErrorCode),
        if (expectedRetain != null) eq("retainAudioForManualRetry", expectedRetain, retainAudio) else null,
    )
}

private fun checkRetentionSequence(case: JsonObject): String? {
    val cfg = case.getValue("config").jsonObject
    val format = if (cfg.str("codec") == "opus") DictationRetainedAudioFormat.Opus else DictationRetainedAudioFormat.Pcm16
    val ttlMs = cfg["retentionTtlMs"]?.jsonPrimitive?.long ?: DICTATION_FALLBACK_RETENTION_TTL_MS
    var nowMs = cfg["initialClockMs"]?.jsonPrimitive?.long ?: 0L
    val retained = DictationRetainedAudio(format = format, inputSampleRateHz = 16_000, ttlMs = ttlMs)
    var chunkCount = 0
    val expireCallbacks = 0

    for (stepElem in case.getValue("steps").jsonArray) {
        val step = stepElem.jsonObject
        when (val op = step.str("op")) {
            "pushPcm16" -> {
                val bytes = b64(step.str("bytesBase64")!!)
                val actual = retained.appendPcm(bytes)
                if (actual && bytes.isNotEmpty()) chunkCount += 1
                eq("pushPcm16", step.getValue("expectedReturn").jsonPrimitive.boolean, actual)?.let { return it }
            }
            "pushOpusPacket" -> {
                val packet = b64(step.str("bytesBase64")!!)
                val actual = retained.appendOpusPackets(listOf(packet))
                if (actual && packet.isNotEmpty()) chunkCount += 1
                eq("pushOpusPacket", step.getValue("expectedReturn").jsonPrimitive.boolean, actual)?.let { return it }
            }
            "recordOpusDurationMs" -> {
                // DictationRetainedAudio tracks Opus duration via PCM input, not recordOpusDurationMs.
                val actual = false
                eq("recordOpusDurationMs", step.getValue("expectedReturn").jsonPrimitive.boolean, actual)?.let { return it }
            }
            "armRetentionTtl" -> {
                retained.markEnded(nowMs)
                eq("deadlineMs", step.getValue("expectedDeadlineMs").jsonPrimitive.long, retained.expiresAtMs)?.let { return it }
            }
            "setClock" -> {
                nowMs = step.getValue("nowMs").jsonPrimitive.long
            }
            "clear" -> {
                retained.release()
                chunkCount = 0
            }
            "assertState" -> {
                val exp = step.getValue("expected").jsonObject
                exp["expired"]?.jsonPrimitive?.booleanOrNull?.let {
                    eq("expired", it, retained.isExpired(nowMs))?.let { err -> return err }
                }
                exp["overflowed"]?.jsonPrimitive?.booleanOrNull?.let {
                    eq("overflowed", it, retained.capped || retained.failed)?.let { err -> return err }
                }
                exp["hasAudio"]?.jsonPrimitive?.booleanOrNull?.let {
                    eq("hasAudio", it, retained.uploadable && !retained.isExpired(nowMs))?.let { err -> return err }
                }
                exp["wireBytes"]?.jsonPrimitive?.intOrNull?.let {
                    eq("wireBytes", it, retained.keptByteCount)?.let { err -> return err }
                }
                exp["bufferedMs"]?.jsonPrimitive?.long?.let {
                    eq("bufferedMs", it, retained.bufferedMs)?.let { err -> return err }
                }
                exp["chunkCount"]?.jsonPrimitive?.intOrNull?.let {
                    eq("chunkCount", it, chunkCount)?.let { err -> return err }
                }
                if ("expiresAtMs" in exp) {
                    val expectedExp = exp["expiresAtMs"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.long
                    eq("expiresAtMs", expectedExp, retained.expiresAtMs)?.let { err -> return err }
                }
                exp["expireCallbacks"]?.jsonPrimitive?.intOrNull?.let {
                    eq("expireCallbacks", it, expireCallbacks)?.let { err -> return err }
                }
            }
            "buildPayload" -> {
                val req = if (retained.isExpired(nowMs)) null else retained.buildRequest(DictationFallbackReason.MidStreamDrop, null)
                val expectedOk = step.getValue("expectedOk").jsonPrimitive.boolean
                eq("buildPayload.ok", expectedOk, req != null)?.let { return it }
                if (expectedOk && req != null) {
                    step.str("expectedContentType")?.let { eq("contentType", it, req.contentType)?.let { err -> return err } }
                    step["expectedWireBytes"]?.jsonPrimitive?.intOrNull?.let { eq("wireBytes", it, req.body.size)?.let { err -> return err } }
                    step.str("expectedBodyBase64")?.let { eq("body", it, b64(req.body))?.let { err -> return err } }
                }
            }
            else -> return "unknown retention op $op"
        }
    }
    return null
}

private fun checkDeadMic(case: JsonObject): String? {
    val deadMicSilenceMs = case.getValue("deadMicSilenceMs").jsonPrimitive.long
    val httpFallback = case.getValue("httpFallback").jsonPrimitive.boolean

    val ts = TestScope()
    val sockets = mutableListOf<VectorFakeSocket>()
    val audio = VectorFakeAudioSource(sampleRateHz = 16_000)
    val failedEvents = mutableListOf<DictationEvent.Failed>()
    var httpUploads = 0
    val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = httpFallback, opusAllowed = false, nowMs = 0L) }
    val httpTransport =
        object : DictationHttpTransport {
            override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                httpUploads += 1
                return DictationHttpResponse(200, bodyText = """{"text":"x","duration_ms":100,"refined":true,"session_id":"sess_123456789012"}""")
            }
            override suspend fun get(url: String, timeoutMs: Long): DictationHttpResponse? = null
        }
    val engine =
        DictationEngine(
            deps =
                DictationDeps(
                    permitProvider = {
                        DictationPermitResult.Issued(
                            DictationPermit(
                                token = "hv2.k1.ws.sig",
                                url = "wss://live.example.test/v1/stream",
                                expiresAtMs = 1_000_000L,
                                maxDurationSeconds = 600,
                                policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = httpFallback)),
                            ),
                        )
                    },
                    streamTransport = { _, _ -> VectorFakeSocket().also { sockets += it } },
                    audioSourceProvider = { audio },
                    httpTransport = httpTransport,
                    httpFallbackGateCache = gate,
                    clock = { ts.testScheduler.currentTime },
                    encoderDispatcher = null,
                    onEvent = { if (it is DictationEvent.Failed) failedEvents += it },
                ),
            config =
                DictationConfig(
                    deadMicSilenceMs = deadMicSilenceMs,
                    minRecordingMs = 0L,
                    stopPostRollMs = 0L,
                    enableCodecProbe = false,
                ),
            scope = ts.backgroundScope,
        )
    engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
    ts.testScheduler.runCurrent()
    sockets[0].pushText("""{"deck":"ready"}""")
    ts.testScheduler.runCurrent()

    for (stepElem in case.getValue("steps").jsonArray) {
        val step = stepElem.jsonObject
        val snap = step.str("injectServerSnapshotText")
        if (snap != null) {
            sockets[0].pushText(JsonObject(mapOf("deck" to JsonPrimitive("text"), "text" to JsonPrimitive(snap), "stable_len" to JsonPrimitive(0))).toString())
            ts.testScheduler.runCurrent()
        } else {
            val bytes = b64(step.str("pcm16Base64")!!)
            val repeatCount = step.getValue("repeat").jsonPrimitive.int
            val rms = step["rms"]?.jsonPrimitive?.doubleOrNull?.toFloat()
            repeat(repeatCount) {
                audio.emit(bytes, level = rms)
            }
            ts.testScheduler.runCurrent()
        }
        val triggered = failedEvents.any { it.error.code == DictationErrorCode.MicSilent }
        val expectedTriggered = step.getValue("expectTriggeredAfter").jsonPrimitive.boolean
        eq("triggered", expectedTriggered, triggered)?.let {
            engine.dispose()
            ts.backgroundScope.cancel()
            return it
        }
    }

    val actualPhase = engine.state.value.phase.name.lowercase()
    val actualErrorCode = failedEvents.lastOrNull()?.error?.code?.wire
    engine.dispose()
    ts.backgroundScope.cancel()

    return firstFailure(
        eq("errorCode", case.str("expectedErrorCode"), actualErrorCode),
        eq("phase", case.str("expectedPhase"), actualPhase),
        eq("httpFallbackCalls", case.getValue("expectedHttpFallbackCalls").jsonPrimitive.int, httpUploads),
    )
}

private fun checkShortTap(case: JsonObject): String? {
    val minRecordingMs = case.getValue("minRecordingMs").jsonPrimitive.long
    val elapsedMs = case.getValue("elapsedMs").jsonPrimitive.long
    val online = case.getValue("online").jsonPrimitive.boolean
    val httpFallback = case.getValue("httpFallback").jsonPrimitive.boolean
    val serverSnapshotText = case.str("serverSnapshotText")

    val ts = TestScope()
    val sockets = mutableListOf<VectorFakeSocket>()
    val audio = VectorFakeAudioSource(sampleRateHz = 16_000)
    val failedEvents = mutableListOf<DictationEvent.Failed>()
    var stoppedEvent: DictationEvent.Stopped? = null
    var httpUploads = 0
    // Per Tenny decision #3 (D23): runner seeds the gate cache when httpFallback is enabled.
    val gate = DictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = httpFallback, opusAllowed = false, nowMs = 0L) }
    val httpTransport =
        object : DictationHttpTransport {
            override suspend fun post(url: String, headers: List<Pair<String, String>>, body: ByteArray, timeoutMs: Long): DictationHttpResponse {
                httpUploads += 1
                return DictationHttpResponse(200, bodyText = """{"text":"recovered","duration_ms":500,"refined":true,"session_id":"sess_123456789012"}""")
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
                        } else if (!online) {
                            DictationPermitResult.Refused(
                                error = DictationError(DictationErrorCode.Failed, isNetworkFailure = true, fromPermit = true),
                                networkFailure = true,
                            )
                        } else {
                            DictationPermitResult.Issued(
                                DictationPermit(
                                    token = "hv2.k1.ws.sig",
                                    url = "wss://live.example.test/v1/stream",
                                    expiresAtMs = 1_000_000L,
                                    maxDurationSeconds = 600,
                                    policy = resolveDictationClientPolicy(DictationClientPolicyInput(httpFallback = httpFallback)),
                                ),
                            )
                        }
                    },
                    streamTransport = { _, _ -> VectorFakeSocket().also { sockets += it } },
                    audioSourceProvider = { audio },
                    httpTransport = httpTransport,
                    httpFallbackGateCache = gate,
                    clock = { ts.testScheduler.currentTime },
                    encoderDispatcher = null,
                    onEvent = { ev ->
                        when (ev) {
                            is DictationEvent.Failed -> failedEvents += ev
                            is DictationEvent.Stopped -> stoppedEvent = ev
                            else -> Unit
                        }
                    },
                ),
            config =
                DictationConfig(
                    minRecordingMs = minRecordingMs,
                    deadMicSilenceMs = 0L,
                    stopPostRollMs = 0L,
                    enableCodecProbe = false,
                ),
            scope = ts.backgroundScope,
        )
    engine.start(DictationStartRequest(scopeKey = "srv-1"), DictationTranscriptSink { DictationApplyResult.Applied })
    ts.testScheduler.runCurrent()
    if (online && sockets.isNotEmpty()) {
        sockets[0].pushText("""{"deck":"ready"}""")
        ts.testScheduler.runCurrent()
    }
    audio.emit(ByteArray(3_200) { 2 })
    if (serverSnapshotText != null && sockets.isNotEmpty()) {
        sockets[0].pushText(
            JsonObject(
                mapOf(
                    "deck" to JsonPrimitive("text"),
                    "text" to JsonPrimitive(serverSnapshotText),
                    "stable_len" to JsonPrimitive(0),
                ),
            ).toString(),
        )
        ts.testScheduler.runCurrent()
    }
    ts.testScheduler.advanceTimeBy(elapsedMs)
    ts.testScheduler.runCurrent()
    engine.stop(DictationStopReason.Button)
    ts.testScheduler.runCurrent()

    val ignoredShortTap = stoppedEvent?.kept == false
    val actualErrors = failedEvents.map { it.error.code.wire }
    val expectedErrors = case.getValue("expectedErrors").jsonArray.map { it.jsonPrimitive.content }
    engine.dispose()
    ts.backgroundScope.cancel()

    return firstFailure(
        eq("ignoredShortTap", case.getValue("expectedIgnoredShortTap").jsonPrimitive.boolean, ignoredShortTap),
        eq("errors", expectedErrors, actualErrors),
        eq("httpFallbackCalls", case.getValue("expectedHttpFallbackCalls").jsonPrimitive.int, httpUploads),
    )
}

private fun checkDurationCapResolution(case: JsonObject): String? {
    val maxDurationSeconds = case.getValue("maxDurationSeconds").jsonPrimitive.int
    val quotaRemainingSeconds = case["quotaRemainingSeconds"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.doubleOrNull
    val explicitCapReason =
        case.str("explicitCapReason")?.let { raw ->
            DictationDurationCapReason.entries.first { it.wire == raw }
        }
    val resolved =
        resolveDictationDurationCap(
            maxDurationSeconds = maxDurationSeconds,
            quotaRemainingSeconds = quotaRemainingSeconds,
            explicitCapReason = explicitCapReason,
        )
    return firstFailure(
        eq("maxDurationSeconds", case.getValue("expectedMaxDurationSeconds").jsonPrimitive.int, resolved?.first),
        eq("capReason", case.str("expectedCapReason"), resolved?.second?.wire),
    )
}

private fun checkRequestHeaders(case: JsonObject): String? {
    val input = case.getValue("input").jsonObject
    val reason = DictationFallbackReason.entries.first { it.wire == input.str("reason") }
    val contentType =
        if (input.str("codec") == "opus") DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES else DICTATION_HTTP_CONTENT_TYPE_PCM
    val supersedes =
        dictationHttpFallbackSupersedesSession(
            reason = reason,
            originalReason = if (reason == DictationFallbackReason.ManualRetry) DictationFallbackReason.MidStreamDrop else reason,
            wsSessionId = input.str("supersedesSessionId"),
        )
    val extra =
        buildDictationHttpFallbackHeaders(
            contentType = contentType,
            reason = reason,
            supersedesSessionId = supersedes,
            pcmSampleRateHz = input["sampleRate"]?.jsonPrimitive?.intOrNull,
        )
    val sent =
        (listOf("Authorization" to "Bearer ${input.str("permit")}", "Content-Type" to contentType) + extra)
            .associate { (name, value) -> name.lowercase() to value }
    val expected = case.getValue("expectedHeaders").jsonObject.mapKeys { it.key.lowercase() }.mapValues { it.value.jsonPrimitive.content }
    val missingOrWrong = expected.filter { (name, value) -> sent[name] != value }
    val present = case.getValue("expectedAbsentHeaders").jsonArray.map { it.jsonPrimitive.content.lowercase() }.filter { it in sent }
    val traceparent = case.str("expectedTraceparentPattern")
    return firstFailure(
        if (missingOrWrong.isNotEmpty()) "headers $missingOrWrong not sent as expected (sent $sent)" else null,
        if (present.isNotEmpty()) "headers $present must be absent" else null,
        if (traceparent != null && sent["traceparent"]?.let { Regex(traceparent).matches(it) } != true) "no traceparent matching $traceparent" else null,
    )
}

private fun checkHttpErrorClassification(case: JsonObject): String? {
    val status = case["status"]?.jsonPrimitive?.intOrNull
    val body = case["body"]?.takeUnless { it is JsonNull }?.toString()
    val outcome =
        if (status == null) {
            DictationHttpUploadOutcome.Retryable(null)
        } else {
            classifyDictationHttpUpload(DictationHttpUploadResponse(status, body))
        }
    val (code, permanent) =
        when (outcome) {
            is DictationHttpUploadOutcome.Ok -> "ok" to false
            is DictationHttpUploadOutcome.TooLong -> (if (outcome.statusCode == 413) "too_large" else "duration_exceeded") to true
            DictationHttpUploadOutcome.QuotaExceeded -> "quota_exceeded" to true
            is DictationHttpUploadOutcome.Retryable ->
                when {
                    outcome.serverTimeout -> "timeout"
                    outcome.statusCode == null -> "connection_lost"
                    outcome.statusCode == 429 -> "rate_limited"
                    else -> "unavailable"
                } to false
            is DictationHttpUploadOutcome.Rejected -> "unavailable" to false
        }
    val expectedError = case.getValue("expectedError").jsonObject
    val hostDefined = case.str("retentionPolicy") == "host_defined"
    return firstFailure(
        eq("code", expectedError.str("code"), code),
        if (hostDefined) null else eq("permanent", case.getValue("expectedPermanentForHttpFallback").jsonPrimitive.boolean, permanent),
        eq("retryAfterSeconds", expectedError["retryAfterSeconds"]?.jsonPrimitive?.intOrNull, null),
    )
}

private fun DictationV2ServerFrame.toVectorJson(): JsonObject =
    when (this) {
        DictationV2ServerFrame.Ready -> JsonObject(mapOf("kind" to JsonPrimitive("ready")))
        is DictationV2ServerFrame.Text ->
            JsonObject(
                buildMap {
                    put("kind", JsonPrimitive("snapshot"))
                    put("text", JsonPrimitive(text))
                    put("stableLen", JsonPrimitive(stableLen))
                    if (refined) put("refined", JsonPrimitive(true))
                },
            )
        DictationV2ServerFrame.Done -> JsonObject(mapOf("kind" to JsonPrimitive("done")))
        is DictationV2ServerFrame.Error -> JsonObject(mapOf("kind" to JsonPrimitive("error"), "codeRaw" to JsonPrimitive(code.wireCode)))
    }

private fun DictationClientPolicy.toVectorJson(): JsonObject =
    JsonObject(
        mapOf(
            "connectTimeoutMs" to JsonPrimitive(connectTimeoutMs),
            "fallbackAfterMs" to JsonPrimitive(fallbackAfterMs),
            "stopDrainTimeoutMs" to JsonPrimitive(stopDrainTimeoutMs),
            "stopPostRollMs" to JsonPrimitive(stopPostRollMs),
            "preReadyBufferMs" to JsonPrimitive(preReadyBufferMs),
            "quotaWarning" to JsonPrimitive(quotaWarning.wire),
            "audioCodecs" to JsonArray(audioCodecs.map { JsonPrimitive(it.wire) }),
            "httpFallback" to JsonPrimitive(httpFallback),
        ),
    )

private fun DictationHttpTranscript.toVectorJson(): JsonObject =
    JsonObject(
        buildMap {
            put("text", JsonPrimitive(text))
            rawText?.let { put("rawText", JsonPrimitive(it)) }
            put("durationMs", JsonPrimitive(durationMs))
            put("refined", JsonPrimitive(refined))
            put("sessionId", sessionId?.let(::JsonPrimitive) ?: JsonNull)
        },
    )

/** Every vector case group of every vendored file (`file:group`). */
internal fun allVectorGroups(): List<String> =
    HOLT_DICTATION_VECTOR_FILES.keys.flatMap { name ->
        val file = name.removeSuffix(".vectors.json")
        holtVectorFile(name).filter { (key, value) -> key.endsWith("Cases") && value is JsonArray }.keys.map { "$file:$it" }
    }

internal fun runAllVectorGroups(): List<GroupResult> = RUN_GROUPS.map { (file, group, check) -> runVectorGroup("$file.vectors.json", group, check) }

/**
 * Open so that an `*IosTest` subclass could run it where a test task only picks those; :dictation-core's
 * iOS simulator task runs commonTest directly.
 */
open class HoltDictationVectorsTest {
    @Test
    fun everyVectorFileIsSchemaVersion1() {
        for (name in HOLT_DICTATION_VECTOR_FILES.keys) {
            assertEquals(SCHEMA_VERSION, holtVectorFile(name).getValue("schemaVersion").jsonPrimitive.int, name)
        }
        assertEquals(40, HOLT_DICTATION_VECTORS_SHA.length, "SOURCE_SHA must be a full commit")
    }

    @Test
    fun everyCaseGroupIsRunOrSkippedWithAReason() {
        val run = RUN_GROUPS.map { (file, group, _) -> "$file:$group" }.toSet()
        val all = allVectorGroups().toSet()
        assertEquals(emptySet(), all - run - SKIPPED_GROUPS.keys, "new vector groups: run them or skip them with a reason")
        assertEquals(emptySet(), (run + SKIPPED_GROUPS.keys) - all, "groups no longer in the vectors")
        assertEquals(emptySet(), run intersect SKIPPED_GROUPS.keys, "a group is both run and skipped")
    }

    @Test
    fun everyRunCaseMatchesTheVectorsOrIsAKnownDifference() {
        val results = runAllVectorGroups()
        val failures = results.flatMap { it.unexpectedFailures }
        val nowPassing = results.flatMap { it.unexpectedPasses }
        assertTrue(failures.isEmpty(), "cases that differ from the vectors without a KNOWN_DIFFS entry:\n" + failures.joinToString("\n"))
        assertTrue(nowPassing.isEmpty(), nowPassing.joinToString("\n"))
        val seen = results.flatMap { it.knownDiffs }.toSet()
        assertEquals(emptySet(), KNOWN_DIFFS.keys - seen, "KNOWN_DIFFS ids that are not a case of a run group")
        val skippedSeen = results.flatMap { it.skipped }.toSet()
        assertEquals(emptySet(), SKIPPED_CASES.keys - skippedSeen, "SKIPPED_CASES ids that are not a case of a run group")
        println(vectorSummary(results))
    }
}

internal fun vectorSummary(results: List<GroupResult>): String =
    buildString {
        appendLine("holt dictation vectors @ $HOLT_DICTATION_VECTORS_SHA")
        for (r in results) {
            appendLine("  ${r.key}: pass=${r.passed.size} knownDiff=${r.knownDiffs.size} skipped=${r.skipped.size}")
        }
        for ((key, reason) in SKIPPED_GROUPS) {
            val (file, group) = key.split(":")
            val count = holtVectorFile("$file.vectors.json").cases(group).size
            appendLine("  $key: skipped=$count ($reason)")
        }
        val byDiff = KNOWN_DIFFS.values.groupingBy { it }.eachCount().entries.sortedBy { it.key.removePrefix("D").toInt() }
        append("  known diffs by id: " + byDiff.joinToString { "${it.key}=${it.value}" })
    }
