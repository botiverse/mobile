@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.raftEpochMillisUtcIso
import build.raft.app.network.HEADER_SERVER_ID
import build.raft.app.network.RAFT_OS_SLEEP_DETECTION_MIN_MS
import build.raft.app.network.RaftDeviceMonotonicClockSnapshot
import build.raft.app.network.RaftProcessVisibilitySnapshot
import build.raft.app.network.raftIsTelemetrySelfApiRoute
import build.raft.app.network.raftMobileApiRouteTemplate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

class MobileHttpClientErrorTraceTest {
    private val sentTraceId = "4bf92f3577b34da6a3ce929d0e0e4736"
    private val fallbackTraceId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val spanId = "00f067aa0ba902b7"
    private val baseEpochMs = 1_795_500_000_000L

    private fun RaftWebSpanRecord.str(key: String): String? = attrs[key]?.jsonPrimitive?.content

    @Test
    fun routeTemplateMatchesAllowlistAndCollapsesDynamicSegmentsAndNonApiUrls() {
        assertEquals(
            "/api/channels/:id/messages",
            raftMobileApiRouteTemplate("https://api.raft.build/api/channels/ch_019abc/messages?limit=50#top"),
        )
        assertEquals(
            "/api/messages/channel/:id/threads/:id",
            raftMobileApiRouteTemplate("https://api.raft.build/api/messages/channel/c1/threads/t2"),
        )
        assertEquals(
            "/api/invites/:id/accept",
            raftMobileApiRouteTemplate("https://api.raft.build/api/invites/secret-token-xyz/accept"),
        )
        assertEquals(
            "/api/servers/:id/scope-attestation",
            raftMobileApiRouteTemplate("https://api.raft.build/api/servers/srv-99/scope-attestation"),
        )
        assertEquals(
            "/api/attachments/:id/draft",
            raftMobileApiRouteTemplate("https://api.raft.build/api/attachments/att_123/draft"),
        )
        assertEquals(
            "/api/tasks/channel/:id/reply-counts",
            raftMobileApiRouteTemplate("https://api.raft.build/api/tasks/channel/ch_019abc/reply-counts?taskIds=t1,t2"),
        )
        assertEquals(
            "/api/agents/:id/skills",
            raftMobileApiRouteTemplate("https://api.raft.build/api/agents/00000000-0000-4000-8000-000000000001/skills"),
        )
        assertEquals(
            "/api/servers/:id/machines/:id/runtime-account-usage/:id",
            raftMobileApiRouteTemplate("https://api.raft.build/api/servers/srv-1/machines/m-1/runtime-account-usage/claude"),
        )
        assertEquals(
            "/api/servers/:id/machines/:id/runtime-account-usage/:id/limit-resets/read",
            raftMobileApiRouteTemplate("https://api.raft.build/api/servers/srv-1/machines/m-1/runtime-account-usage/claude/limit-resets/read"),
        )
        assertEquals(
            "/api/servers/:id/machines/:id/runtime-auth/:id/connect-provider",
            raftMobileApiRouteTemplate("https://api.raft.build/api/servers/srv-1/machines/m-1/runtime-auth/codex/connect-provider"),
        )
        assertEquals(
            "/api/servers/:id/machines/:id/worker-runtimes",
            raftMobileApiRouteTemplate("https://api.raft.build/api/servers/srv-1/machines/m-1/worker-runtimes"),
        )
        assertEquals(
            "/api/agents/:id/workers/recent",
            raftMobileApiRouteTemplate("https://api.raft.build/api/agents/ag-1/workers/recent"),
        )
        assertEquals(
            "/api/agents/:id/workers/:id/timeline",
            raftMobileApiRouteTemplate("https://api.raft.build/api/agents/ag-1/workers/launch-99/timeline"),
        )
        assertEquals(
            "/api/agents/:id/failed-turns/:id/detail",
            raftMobileApiRouteTemplate("https://api.raft.build/api/agents/ag-1/failed-turns/turn-1/detail"),
        )
        assertEquals(
            "/api/product-events/config",
            raftMobileApiRouteTemplate("https://api.raft.build/api/product-events/config"),
        )
        assertEquals(
            "/api/servers/unread-summary",
            raftMobileApiRouteTemplate("https://api.raft.build/api/servers/unread-summary"),
        )
        assertEquals(
            "/api/channels/threads/followed",
            raftMobileApiRouteTemplate("https://api.raft.build/api/channels/threads/followed"),
        )
        assertEquals(
            "/api/me/badge",
            raftMobileApiRouteTemplate("https://api.raft.build/api/me/badge"),
        )
        assertEquals(
            "/api/servers/:id/agent-state-history/reads",
            raftMobileApiRouteTemplate("https://api.raft.build/api/servers/srv-1/agent-state-history/reads"),
        )
        assertEquals(
            "/api/channels/:id/im-bridge/pause",
            raftMobileApiRouteTemplate("https://api.raft.build/api/channels/ch-1/im-bridge/pause"),
        )
        assertEquals(
            "/api/objects/activity/done",
            raftMobileApiRouteTemplate("https://api.raft.build/api/objects/activity/done"),
        )
        assertEquals(
            "/api/activity/pins",
            raftMobileApiRouteTemplate("https://api.raft.build/api/activity/pins"),
        )
        assertEquals(
            "/api/activity/pins/conversation/:id",
            raftMobileApiRouteTemplate("https://api.raft.build/api/activity/pins/conversation/ch-1"),
        )
        assertEquals(
            "/api/activity/pins/order",
            raftMobileApiRouteTemplate("https://api.raft.build/api/activity/pins/order"),
        )
        assertEquals(
            "/api/voice/dictation/permits",
            raftMobileApiRouteTemplate("https://api.raft.build/api/voice/dictation/permits"),
        )
        assertEquals(
            "/api/slack-bridge/provisioning/channel-pairs",
            raftMobileApiRouteTemplate("https://api.raft.build/api/slack-bridge/provisioning/channel-pairs"),
        )
        assertEquals(
            "/api/slack-bridge/provisioning/preflight",
            raftMobileApiRouteTemplate("https://api.raft.build/api/slack-bridge/provisioning/preflight"),
        )
        assertEquals(
            "/api/slack-bridge/provisioning/enable",
            raftMobileApiRouteTemplate("https://api.raft.build/api/slack-bridge/provisioning/enable"),
        )
        assertEquals(
            "/api/qa/session-bootstrap/tickets/:id/ready",
            raftMobileApiRouteTemplate("https://api.raft.build/api/qa/session-bootstrap/tickets/abc123/ready"),
        )
        assertEquals(
            "/api/auth/mobile/oauth/:id/link/start",
            raftMobileApiRouteTemplate("https://api.raft.build/api/auth/mobile/oauth/apple/link/start"),
        )
        assertEquals(
            ":other",
            raftMobileApiRouteTemplate("https://bucket.r2.test/obj/key?X-Amz-Signature=secret"),
        )
        assertEquals(":other", raftMobileApiRouteTemplate(""))
        assertEquals(":other", raftMobileApiRouteTemplate(null))
    }

    @Test
    fun selfTelemetryRoutesAreExcludedToPreventRecursiveEmission() {
        assertTrue(raftIsTelemetrySelfApiRoute("/api/web-traces"))
        assertTrue(raftIsTelemetrySelfApiRoute("/api/web-traces/batch"))
        assertTrue(raftIsTelemetrySelfApiRoute("/api/scope-attestation"))
        assertTrue(raftIsTelemetrySelfApiRoute("/api/auth/scope-attestation"))
        assertTrue(raftIsTelemetrySelfApiRoute("/api/servers/:id/scope-attestation"))
        assertFalse(raftIsTelemetrySelfApiRoute("/api/messages"))
        assertFalse(raftIsTelemetrySelfApiRoute("/api/channels/:id/messages"))

        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs },
                nowMonotonicMs = { 1_000L },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { 1.0 },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )
        assertFalse(
            recorder.recordFailure(
                method = "POST",
                url = "https://traces.raft.build/api/web-traces",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 500,
                errorBodyText = """{"error":"boom"}""",
                transportDiagnostics = null,
                durationMs = 45L,
                redactSensitive = false,
            ),
        )
        assertFalse(
            recorder.recordFailure(
                method = "POST",
                url = "https://api-aws-staging.botiverse.dev/__trace/api/web-traces",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 401,
                errorBodyText = """{"error":"unauthorized"}""",
                transportDiagnostics = null,
                durationMs = 30L,
                redactSensitive = false,
            ),
        )
        assertFalse(
            recorder.recordFailure(
                method = "POST",
                url = "https://api.raft.build/api/servers/srv-1/scope-attestation",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 503,
                errorBodyText = """{"error":"unavailable"}""",
                transportDiagnostics = null,
                durationMs = 20L,
                redactSensitive = false,
            ),
        )
        assertTrue(emitted.isEmpty())
    }

    @Test
    fun darwinNsUrlErrorDescriptionsClassifyAsResetAndOffline() {
        // #proj-mobile:#602: Ktor's DarwinHttpRequestException carries the NSError description, no class name.
        fun code(body: String, diag: String) = classifyMobileHttpFailure(0, body, diag)?.errorCode
        assertEquals(
            MobileHttpErrorCode.Reset,
            code(
                "network_error: Exception in http request: Error Domain=NSURLErrorDomain Code=-1005 \"The network connection was lost.\"",
                "engine=ktor_darwin status=none kind=UNKNOWN rawCode=none detail=reason=DarwinHttpRequestException",
            ),
        )
        assertEquals(
            MobileHttpErrorCode.Reset,
            code("network_error", "engine=ktor_darwin status=none kind=UNKNOWN detail=Error_Domain=NSURLErrorDomain_Code=-1005"),
        )
        assertEquals(
            MobileHttpErrorCode.Offline,
            code("network_connect: Error Domain=NSURLErrorDomain Code=-1009", "engine=ktor_darwin status=none kind=CONNECT"),
        )
        // -10050 is not -1005.
        assertEquals(
            MobileHttpErrorCode.Other,
            code("network_error: Error Domain=NSURLErrorDomain Code=-10050", "engine=ktor_darwin status=none kind=UNKNOWN"),
        )
    }

    @Test
    fun successesCancellationsAndRedactSensitiveRequestsAreSkipped() {
        assertNull(classifyMobileHttpFailure(200, null, null))
        assertNull(classifyMobileHttpFailure(204, null, null))
        assertNull(classifyMobileHttpFailure(304, null, null))
        assertNull(classifyMobileHttpFailure(0, null, "engine=ktor status=none kind=CANCELLED detail=caller_cancelled"))
        assertNull(classifyMobileHttpFailure(0, "network_request_lifecycle_retired", "detail=lifecycle_retired"))
        assertNull(classifyMobileHttpFailure(0, "network_request_mutation_outcome_unknown", "detail=mutation_outcome_unknown"))

        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs },
                nowMonotonicMs = { 1_000L },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { 1.0 },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )
        assertFalse(
            recorder.recordFailure(
                method = "PUT",
                url = "https://bucket.r2.test/obj/key?X-Amz-Signature=secret",
                requestHeaders = emptyMap(),
                sentTraceId = null,
                statusCode = 403,
                errorBodyText = "attachment_presigned_upload_http_403",
                transportDiagnostics = null,
                durationMs = 120L,
                redactSensitive = true,
            ),
        )
        assertTrue(emitted.isEmpty())
    }

    @Test
    fun edgeBlockedClassifiesAsNetworkErrorPreservingHttpStatusAndErrorCode() {
        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs },
                nowMonotonicMs = { 1_000L },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { 1.0 },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )
        assertTrue(
            recorder.recordFailure(
                method = "get",
                url = "https://api.raft.build/api/channels/ch-1/messages?limit=50",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 403,
                errorBodyText = """{"error":"edge_blocked"}""",
                transportDiagnostics = "engine=okhttp status=403 kind=none",
                durationMs = 85L,
                redactSensitive = false,
            ),
        )
        val span = emitted.single()
        assertEquals(MOBILE_HTTP_CLIENT_SPAN_NAME, span.name)
        assertEquals("error", span.status)
        assertEquals(sentTraceId, span.traceId)
        assertEquals(spanId, span.spanId)
        assertEquals("GET", span.str("method"))
        assertEquals("/api/channels/:id/messages", span.str("http.route"))
        assertEquals("network_error", span.str("status_bucket"))
        assertEquals(403, span.attrs.getValue("status_code").jsonPrimitive.int)
        assertEquals("edge_blocked", span.str("error_code"))
        assertEquals(0, span.attrs.getValue("suppressed_count").jsonPrimitive.int)
        assertEquals(1.0, span.attrs.getValue("sample_rate").jsonPrimitive.double)
        assertNull(span.attrs["trace_id"])
        assertEquals(raftEpochMillisUtcIso(baseEpochMs - 85L), span.startTime)
        assertEquals(raftEpochMillisUtcIso(baseEpochMs), span.endTime)

        val bareMarker = assertNotNull(classifyMobileHttpFailure(503, "edge_blocked", null))
        assertEquals(MobileHttpStatusBucket.NetworkError, bareMarker.statusBucket)
        assertEquals(503, bareMarker.statusCode)
        assertEquals(MobileHttpErrorCode.EdgeBlocked, bareMarker.errorCode)
    }

    @Test
    fun client4xxServer5xxAndTransportErrorCodesMatchSchema() {
        val c404 = assertNotNull(classifyMobileHttpFailure(404, """{"error":"not_found"}""", null))
        assertEquals(MobileHttpStatusBucket.Client4xx, c404.statusBucket)
        assertEquals(404, c404.statusCode)
        assertNull(c404.errorCode)

        val c502 = assertNotNull(classifyMobileHttpFailure(502, "bad gateway", null))
        assertEquals(MobileHttpStatusBucket.Server5xx, c502.statusBucket)
        assertEquals(502, c502.statusCode)
        assertNull(c502.errorCode)

        val transportCases =
            listOf(
                Triple("kind=DNS", null, MobileHttpErrorCode.Dns),
                Triple("kind=CONNECT", null, MobileHttpErrorCode.Connect),
                Triple("kind=TIMEOUT", null, MobileHttpErrorCode.Timeout),
                Triple("kind=TLS", null, MobileHttpErrorCode.Tls),
                Triple("stream_reset: PROTOCOL_ERROR", null, MobileHttpErrorCode.Reset),
                Triple("NSURLErrorNotConnectedToInternet", null, MobileHttpErrorCode.Offline),
                Triple("unexpected_engine_state", null, MobileHttpErrorCode.Other),
            )
        for ((diag, body, expectedCode) in transportCases) {
            val classified = assertNotNull(classifyMobileHttpFailure(0, body, diag), diag)
            assertEquals(MobileHttpStatusBucket.NetworkError, classified.statusBucket, diag)
            assertEquals(0, classified.statusCode, diag)
            assertEquals(expectedCode, classified.errorCode, diag)
        }

        // 4xx/5xx omit error_code from attrs and fall back to fresh traceId if sentTraceId is invalid.
        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs },
                nowMonotonicMs = { 1_000L },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { 1.0 },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )
        assertTrue(
            recorder.recordFailure(
                method = "POST",
                url = "https://api.raft.build/api/messages",
                requestHeaders = emptyMap(),
                sentTraceId = "not-valid-hex",
                statusCode = 500,
                errorBodyText = """{"error":"internal"}""",
                transportDiagnostics = null,
                durationMs = 200L,
                redactSensitive = false,
            ),
        )
        val span = emitted.single()
        assertEquals(fallbackTraceId, span.traceId)
        assertEquals("5xx", span.str("status_bucket"))
        assertEquals(500, span.attrs.getValue("status_code").jsonPrimitive.int)
        assertNull(span.attrs["error_code"])
    }

    @Test
    fun rollingSixtySecondThrottleCarriesSuppressedCountOnNextWindowEmission() {
        var nowMono = 1_000L
        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs + nowMono },
                nowMonotonicMs = { nowMono },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { 1.0 },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )

        fun fail(url: String = "https://api.raft.build/api/messages/channel/c1", code: Int = 500): Boolean =
            recorder.recordFailure(
                method = "GET",
                url = url,
                requestHeaders = emptyMap(),
                sentTraceId = sentTraceId,
                statusCode = code,
                errorBodyText = null,
                transportDiagnostics = null,
                durationMs = 50L,
                redactSensitive = false,
            )

        // First occurrence emits with suppressed_count = 0.
        assertTrue(fail())
        assertEquals(0, emitted.last().attrs.getValue("suppressed_count").jsonPrimitive.int)

        // Three same-signature repeats within 60 s are suppressed (no standalone flush).
        nowMono = 5_000L
        assertFalse(fail())
        nowMono = 30_000L
        assertFalse(fail())
        nowMono = 60_999L
        assertFalse(fail())
        assertEquals(1, emitted.size)

        // Different route signature emits independently without affecting the first bucket.
        nowMono = 15_000L
        assertTrue(fail(url = "https://api.raft.build/api/tasks", code = 500))
        assertEquals(0, emitted.last().attrs.getValue("suppressed_count").jsonPrimitive.int)

        // Next failure after 60 s carries suppressed_count = 3 and resets the counter.
        nowMono = 61_000L
        assertTrue(fail())
        assertEquals(3, emitted.last().attrs.getValue("suppressed_count").jsonPrimitive.int)

        // Subsequent window with no repeats emits suppressed_count = 0.
        nowMono = 121_000L
        assertTrue(fail())
        assertEquals(0, emitted.last().attrs.getValue("suppressed_count").jsonPrimitive.int)
    }

    @Test
    fun samplingHonorsFlagRateAndZeroKillSwitch() {
        var sampleRate = 0.0
        var draw = 0.0
        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs },
                nowMonotonicMs = { 1_000L },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { sampleRate },
                random = { draw },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )

        // Explicit 0 kill switch suppresses even when random draw is 0.0.
        assertFalse(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/tasks",
                requestHeaders = emptyMap(),
                sentTraceId = sentTraceId,
                statusCode = 500,
                errorBodyText = null,
                transportDiagnostics = null,
                durationMs = 10L,
                redactSensitive = false,
            ),
        )
        assertTrue(emitted.isEmpty())

        // Fractional rate drops draws >= rate and records sample_rate on draws < rate.
        sampleRate = 0.25
        draw = 0.5
        assertFalse(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/tasks",
                requestHeaders = emptyMap(),
                sentTraceId = sentTraceId,
                statusCode = 500,
                errorBodyText = null,
                transportDiagnostics = null,
                durationMs = 10L,
                redactSensitive = false,
            ),
        )
        draw = 0.1
        assertTrue(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/tasks",
                requestHeaders = emptyMap(),
                sentTraceId = sentTraceId,
                statusCode = 500,
                errorBodyText = null,
                transportDiagnostics = null,
                durationMs = 10L,
                redactSensitive = false,
            ),
        )
        assertEquals(0.25, emitted.single().attrs.getValue("sample_rate").jsonPrimitive.double)

        // Signed-out (no server id) never emits.
        val signedOut =
            MobileHttpClientErrorTraceRecorder(
                resolveServerId = { null },
                resolveSampleRate = { 1.0 },
                emitSpan = { _, span -> emitted += span },
            )
        assertFalse(
            signedOut.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/tasks",
                requestHeaders = emptyMap(),
                sentTraceId = sentTraceId,
                statusCode = 500,
                errorBodyText = null,
                transportDiagnostics = null,
                durationMs = 10L,
                redactSensitive = false,
            ),
        )
    }

    @Test
    fun recordsReusedConnectionAndTtfbMsAndClassifiesCallerTimeout() {
        val callerTimeout =
            classifyMobileHttpFailure(
                statusCode = 0,
                errorBodyText = "network_timeout: caller_timeout",
                transportDiagnostics =
                    "engine=ktor_okhttp status=none kind=TIMEOUT rawCode=CANCELED detail=caller_timeout reusedConnection=true",
            )
        assertNotNull(callerTimeout)
        assertEquals(MobileHttpStatusBucket.NetworkError, callerTimeout.statusBucket)
        assertEquals(MobileHttpErrorCode.Timeout, callerTimeout.errorCode)

        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs },
                nowMonotonicMs = { 5_000L },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { 1.0 },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )

        // Dead pooled connection timeout: reused_connection=true, no response headers -> ttfb_ms omitted.
        assertTrue(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/sync/changes?since=c1.1.1",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 0,
                errorBodyText = "network_timeout: Request timeout has expired",
                transportDiagnostics =
                    "engine=ktor_okhttp status=none kind=TIMEOUT rawCode=none detail=timeout reusedConnection=true connectionAttempts=0 dnsMs=0",
                durationMs = 5_004L,
                redactSensitive = false,
            ),
        )
        // Slow server 503 on a fresh connection: reused_connection=false and ttfb_ms=420 recorded.
        assertTrue(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/sync/changes?since=c1.1.1",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 503,
                errorBodyText = """{"error":"unavailable"}""",
                transportDiagnostics =
                    "engine=ktor_okhttp status=503 kind=none reusedConnection=false connectSetupMs=110 ttfbMs=420",
                durationMs = 540L,
                redactSensitive = false,
            ),
        )

        assertEquals(2, emitted.size)
        val timeoutSpan = emitted[0]
        assertEquals("timeout", timeoutSpan.str("error_code"))
        assertEquals(true, timeoutSpan.attrs.getValue("reused_connection").jsonPrimitive.boolean)
        assertNull(timeoutSpan.attrs["ttfb_ms"])

        val serverSpan = emitted[1]
        assertEquals("5xx", serverSpan.str("status_bucket"))
        assertEquals(false, serverSpan.attrs.getValue("reused_connection").jsonPrimitive.boolean)
        assertEquals(420L, serverSpan.attrs.getValue("ttfb_ms").jsonPrimitive.long)
    }

    @Test
    fun recordsLifecycleAndOsSleepAttributesAndSeparatesThrottleBuckets() {
        val emitted = mutableListOf<RaftWebSpanRecord>()
        val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { baseEpochMs },
                nowMonotonicMs = { 10_000L },
                resolveServerId = { "srv-1" },
                resolveSampleRate = { 1.0 },
                newSpanIds = { fallbackTraceId to spanId },
                emitSpan = { _, span -> emitted += span },
            )

        // 1. Suspended in-flight request that times out on resume (fg -> bg -> fg + 3,760 s OS sleep).
        val suspendedResume =
            MobileHttpRequestLifecycleContext.fromSnapshots(
                startVisibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 1L, backgroundEntryCount = 0L),
                endVisibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L),
                startDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 10_000L, boottimeMs = 50_000L),
                endDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 12_000L, boottimeMs = 3_812_000L),
            )
        assertTrue(suspendedResume.backgroundedDuringRequest)
        assertEquals(3_760_000L, suspendedResume.osSleepMs)
        assertTrue(suspendedResume.isBackgroundOrSuspended)

        assertTrue(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/sync/changes?since=c1.1.1",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 0,
                errorBodyText = "network_timeout: Request timeout has expired",
                transportDiagnostics = "engine=ktor_okhttp status=none kind=TIMEOUT detail=timeout",
                durationMs = 3_770_000L,
                redactSensitive = false,
                lifecycleContext = suspendedResume,
            ),
        )

        // 2. Active foreground timeout on the same route within the 60 s window must NOT be
        // suppressed by the suspended/background timeout bucket, and sub-threshold sleep skew
        // (< 1,000 ms) must omit os_sleep_ms.
        val activeForeground =
            MobileHttpRequestLifecycleContext.fromSnapshots(
                startVisibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L),
                endVisibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L),
                startDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 20_000L, boottimeMs = 3_820_000L),
                endDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 25_000L, boottimeMs = 3_825_250L),
            )
        assertFalse(activeForeground.backgroundedDuringRequest)
        assertNull(activeForeground.osSleepMs)
        assertFalse(activeForeground.isBackgroundOrSuspended)

        assertTrue(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/sync/changes?since=c1.1.1",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 0,
                errorBodyText = "network_timeout: Request timeout has expired",
                transportDiagnostics = "engine=ktor_okhttp status=none kind=TIMEOUT detail=timeout",
                durationMs = 5_000L,
                redactSensitive = false,
                lifecycleContext = activeForeground,
            ),
        )

        // 3. Unknown visibility + reversed clock delta safely emits "unknown" and omits os_sleep_ms.
        val unknownReversedClock =
            MobileHttpRequestLifecycleContext.fromSnapshots(
                startVisibility = RaftProcessVisibilitySnapshot(processForeground = null, generation = 1L, backgroundEntryCount = 0L),
                endVisibility = RaftProcessVisibilitySnapshot(processForeground = null, generation = 1L, backgroundEntryCount = 0L),
                startDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 5_000L, boottimeMs = 10_000L),
                endDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 4_000L, boottimeMs = 12_000L),
            )
        assertEquals(MobileHttpAppState.Unknown, unknownReversedClock.appStateAtStart)
        assertEquals(MobileHttpAppState.Unknown, unknownReversedClock.appStateAtEnd)
        assertFalse(unknownReversedClock.backgroundedDuringRequest)
        assertNull(unknownReversedClock.osSleepMs)

        // 4. OS sleep detected even without visibility callback lands in the bg throttle bucket:
        // throttled against Case 1 on `/api/sync/changes`, and emits independently on a fresh route
        // without suppressing a subsequent active foreground timeout on that route.
        val sleepOnly =
            MobileHttpRequestLifecycleContext.fromSnapshots(
                startVisibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L),
                endVisibility = RaftProcessVisibilitySnapshot(processForeground = true, generation = 3L, backgroundEntryCount = 1L),
                startDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_000L, boottimeMs = 1_000L),
                endDeviceClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_100L, boottimeMs = 1_100L + RAFT_OS_SLEEP_DETECTION_MIN_MS),
            )
        assertFalse(sleepOnly.backgroundedDuringRequest)
        assertEquals(RAFT_OS_SLEEP_DETECTION_MIN_MS, sleepOnly.osSleepMs)
        assertTrue(sleepOnly.isBackgroundOrSuspended)
        assertFalse(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/sync/changes?since=c1.1.1",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 0,
                errorBodyText = "network_timeout: Request timeout has expired",
                transportDiagnostics = "engine=ktor_okhttp status=none kind=TIMEOUT detail=timeout",
                durationMs = 2_000L,
                redactSensitive = false,
                lifecycleContext = sleepOnly,
            ),
        )
        assertTrue(
            recorder.recordFailure(
                method = "GET",
                url = "https://api.raft.build/api/agents",
                requestHeaders = mapOf(HEADER_SERVER_ID to "srv-1"),
                sentTraceId = sentTraceId,
                statusCode = 0,
                errorBodyText = "network_timeout: Request timeout has expired",
                transportDiagnostics = "engine=ktor_okhttp status=none kind=TIMEOUT detail=timeout",
                durationMs = 2_000L,
                redactSensitive = false,
                lifecycleContext = sleepOnly,
            ),
        )

        assertEquals(3, emitted.size)
        val suspendedSpan = emitted[0]
        assertEquals("foreground", suspendedSpan.str("app_state_at_start"))
        assertEquals("foreground", suspendedSpan.str("app_state_at_end"))
        assertEquals(true, suspendedSpan.attrs.getValue("backgrounded_during_request").jsonPrimitive.boolean)
        assertEquals(3_760_000L, suspendedSpan.attrs.getValue("os_sleep_ms").jsonPrimitive.long)

        val activeSpan = emitted[1]
        assertEquals("foreground", activeSpan.str("app_state_at_start"))
        assertEquals("foreground", activeSpan.str("app_state_at_end"))
        assertEquals(false, activeSpan.attrs.getValue("backgrounded_during_request").jsonPrimitive.boolean)
        assertNull(activeSpan.attrs["os_sleep_ms"])
        assertEquals(0, activeSpan.attrs.getValue("suppressed_count").jsonPrimitive.int)

        val sleepOnlySpan = emitted[2]
        assertEquals("foreground", sleepOnlySpan.str("app_state_at_start"))
        assertEquals("foreground", sleepOnlySpan.str("app_state_at_end"))
        assertEquals(false, sleepOnlySpan.attrs.getValue("backgrounded_during_request").jsonPrimitive.boolean)
        assertEquals(RAFT_OS_SLEEP_DETECTION_MIN_MS, sleepOnlySpan.attrs.getValue("os_sleep_ms").jsonPrimitive.long)
    }
}
