@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package build.raft.dictation.core

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * Replays botiverse-play/holt-live's shared voice dictation vectors (the `vectors/dictation` JSON files,
 * vendored at HOLT_DICTATION_VECTORS_SHA) against :dictation-core on every target.
 *
 * Every case group is either run here or listed in SKIPPED_GROUPS with the reason (most need the
 * dictation engine, which moves into this module in the refactor's second step). Inside a run group,
 * a case whose expectation differs from today's mobile behaviour is listed in KNOWN_DIFFS with the
 * D-number of the dictation-core design's difference table; such a case must fail, and the run fails
 * when it starts passing, so the list only shrinks as each difference is decided and fixed.
 */

/** Vector case id -> design difference id. Each of these cases must currently FAIL. */
internal val KNOWN_DIFFS: Map<String, String> =
    mapOf(
        // ws-v2-protocol
        "ready-with-valid-meta-normalizes-trace-id" to "D22", // ready's session_id / trace_id are dropped
        "before-ready-close-after-open-mints-fresh-v2-permit" to "D1", // the switch reuses the consumed permit
        // policy-and-urls
        "ws-localhost-rejected-when-https-origin" to "D8",
        "ws-127-rejected-when-https-origin" to "D8",
        "ws-remote-host-always-rejected" to "D8",
        "wss-empty-at-authority-rejected" to "D8",
        "wss-fragment-rejected" to "D8",
        "wss-backslash-rejected" to "D8",
        "http-localhost-rejected-when-https-origin" to "D9",
        "http-127-rejected-when-https-origin" to "D9",
        "http-remote-host-always-rejected" to "D9",
        "http-localhost-wrong-path-rejected" to "D9",
        "wrong-path-stream-rejected" to "D9",
        "trailing-slash-rejected" to "D9",
        "extra-path-segment-rejected" to "D9",
        "suffix-mismatch-dictate2-rejected" to "D9",
        "glued-prefix-without-slash-rejected" to "D9",
        "root-path-rejected" to "D9",
        "query-permit-leak-rejected" to "D9",
        "empty-query-rejected" to "D9",
        "fragment-rejected" to "D9",
        "empty-fragment-rejected" to "D9",
        "dot-dot-traversal-rejected" to "D9",
        "encoded-dot-dot-traversal-rejected" to "D9",
        "mixed-encoded-dot-traversal-rejected" to "D9",
        "encoded-single-dot-rejected" to "D9",
        "encoded-slash-rejected" to "D9",
        "encoded-backslash-rejected" to "D9",
        "nul-in-token-rejected" to "D10",
        "three-letter-iso639" to "D7", // the Raft 9-language allowlist drops `yue`
        // opus-frames
        "empty-packet-list" to "D19", // pack([]) has nothing to pack instead of an empty body
        "ogg-container-header-rejected" to "D19",
        "opus-head-header-rejected" to "D19",
        "opus-tags-header-rejected" to "D19",
        // http-fallback
        "opus-mid-stream-drop-with-supersede-and-trace" to "D12", // no traceparent on /v1/dictate
        "stop-timeout-omits-malformed-supersede-and-invalid-trace" to "D13", // `short_id` is still sent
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
    )

/** `file:group` -> why the group does not run against :dictation-core yet. */
internal val SKIPPED_GROUPS: Map<String, String> =
    mapOf(
        "ws-v2-protocol:clientFrameServerParseCases" to
            "server-side parser; the client side is covered by clientStartFrameCases' expectedFrame",
        "ws-v2-protocol:upstreamErrorClassificationCases" to
            "requires engine (PR2): the error-frame handling lives in VoiceDictationV2Controller (D6)",
        "ws-v2-protocol:opus4003FallbackCases" to
            "requires engine (PR2): codec fallback on 4003 / protocol_error (D2, D3, D4)",
        "policy-and-urls:permitParseCases" to
            "app-owned until PR2: the permit parser reads the Raft permit DTO in :shared-data (D24, D11)",
        "http-fallback:fallbackUrlRetryCases" to
            "requires engine (PR2): primary -> fallbackUrl upload retry (D11)",
        "retention-buffer:sequenceCases" to
            "requires engine (PR2): RetentionBuffer with an injected clock and expiry callback; " +
            "VoiceDictationRetainedAudio has fixed caps and no timer (D18)",
        "capture-guards:deadMicCases" to "requires engine (PR2): dead-mic guard (D20)",
        "capture-guards:shortTapCases" to "requires engine (PR2): short-tap guard (D23)",
        "capture-guards:durationCapResolutionCases" to "requires engine (PR2): duration cap in the controller",
    )

/** Single cases of a run group that belong to another layer. */
internal val SKIPPED_CASES: Map<String, String> =
    mapOf(
        "ws-dictation-disabled-refusal" to "ws context: Raft permit refusal parsing stays in :shared-data until PR2",
        "status-404-in-ws-context" to "ws context: Raft permit refusal parsing stays in :shared-data until PR2",
        "dictation-quota-exceeded-with-v2-details-and-retry-after" to
            "ws context: Raft permit refusal parsing stays in :shared-data until PR2",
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
        runGroup("ws-v2-protocol", "fallbackUrlSwitchCases") { case ->
            val decision =
                decideDictationFallbackSwitch(
                    hasFallbackUrl = case.getValue("hasFallbackUrl").jsonPrimitive.boolean,
                    reachedReady = case.getValue("reachedReady").jsonPrimitive.boolean,
                    alreadySwitched = case.getValue("alreadySwitched").jsonPrimitive.boolean,
                )
            val action =
                when (decision.action) {
                    DictationFallbackSwitchAction.SwitchToFallback -> "switch_to_fallback"
                    DictationFallbackSwitchAction.FailConnectionLost -> "fail_connection_lost"
                }
            firstFailure(
                eq("action", case.str("expectedAction"), action),
                eq("usedFallback", case.getValue("expectedUsedFallback").jsonPrimitive.boolean, decision.usedFallback),
                // Today's controller always dials the fallbackUrl with the permit it already used.
                eq("requiresFreshV2Permit", case.getValue("requiresFreshV2Permit").jsonPrimitive.boolean, false),
            )
        },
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
            // allowInsecureLocalhost is not an input of today's check (D8).
            eq("valid", case.getValue("expectedValid").jsonPrimitive.boolean, isValidDictationStreamUrl(case.str("url")))
        },
        runGroup("policy-and-urls", "httpDictateUrlCases") { case ->
            eq("valid", case.getValue("expectedValid").jsonPrimitive.boolean, isValidDictationHttpUrl(case.str("url")))
        },
        runGroup("policy-and-urls", "permitTokenCases") { case ->
            eq("valid", case.getValue("expectedValid").jsonPrimitive.boolean, isValidDictationPermitToken(case.str("token")!!))
        },
        runGroup("policy-and-urls", "languageNormalizationCases") { case ->
            eq("language", case.str("expected"), normalizeDictationLanguage(case.str("input")))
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
                    // A rejected 200 keeps the audio for a retry (today: Retryable).
                    eq(
                        "retainAudio",
                        case["expectedRetainAudio"]?.jsonPrimitive?.booleanOrNull ?: true,
                        classifyDictationHttpUpload(DictationHttpUploadResponse(200, body)) is DictationHttpUploadOutcome.Retryable,
                    ),
                )
            }
        },
        runGroup("http-fallback", "httpErrorClassificationCases") { case -> checkHttpErrorClassification(case) },
    )

private fun checkRequestHeaders(case: JsonObject): String? {
    val input = case.getValue("input").jsonObject
    val reason = DictationFallbackReason.entries.first { it.wire == input.str("reason") }
    val contentType =
        if (input.str("codec") == "opus") DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES else DICTATION_HTTP_CONTENT_TYPE_PCM
    // A vector that hands a manual retry a supersede id describes a retry of a WebSocket session.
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
    // What the app's uploader sends: Authorization, the request's Content-Type, then its headers.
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

/**
 * Today's upload classification as a vector error: TooLong / QuotaExceeded end the fallback (permanent),
 * Retryable and Rejected keep the audio for a retry. Rejected reads as `unavailable` (a fresh permit may
 * work); a request without a response is the uploader throwing, i.e. Retryable(null).
 */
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
    // `retentionPolicy: host_defined` leaves keeping the audio to the host (mobile releases it on E_QUOTA).
    val hostDefined = case.str("retentionPolicy") == "host_defined"
    return firstFailure(
        eq("code", expectedError.str("code"), code),
        if (hostDefined) null else eq("permanent", case.getValue("expectedPermanentForHttpFallback").jsonPrimitive.boolean, permanent),
        // Retry-After is not read today.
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
