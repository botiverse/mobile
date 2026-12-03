@file:OptIn(RaftCoreInternalApi::class, ExperimentalEncodingApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.network.BodyWriterUploadProgressTracker
import build.raft.app.network.KtorRaftHttpExecutor
import build.raft.app.network.RaftKtorClientProvider
import build.raft.app.network.RaftNetworkRequestLifetimeCoordinator
import build.raft.app.network.RaftRecentFailedTraceId
import build.raft.app.network.RaftRequestScheduler
import build.raft.app.network.configureRaftKtorClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

class AuthProactiveRefreshAnd401TelemetryTest {
    private val baseUrl = "https://api.raft.test/api"
    private val nowMs = 1_800_000_000_000L

    @Test
    fun restoreSessionProactivelyRefreshesExpiredJwtBeforeCallingAuthMeOrServers() = runBlocking {
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)
        val freshJwt = testJwt(iatSec = nowMs / 1_000L, expSec = (nowMs / 1_000L) + 900L)
        val clock = RaftAccessTokenClock()
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-restore-proactive-ok"))
        val calls = mutableListOf<Pair<String, String?>>()

        val harness =
            HttpHarness { request ->
                val path = request.url.encodedPath
                val auth = request.headers[HttpHeaders.Authorization]
                calls += path to auth
                when (path) {
                    "/api/auth/refresh" ->
                        respondJson("""{"accessToken":"$freshJwt","refreshToken":"refresh-restore-proactive-ok-2"}""")
                    "/api/auth/me" -> {
                        assertEquals("Bearer $freshJwt", auth)
                        respondJson("""{"id":"user-1","email":"artin@raft.build","displayName":"Artin"}""")
                    }
                    "/api/servers" -> {
                        assertEquals("Bearer $freshJwt", auth)
                        respondJson("""[{"id":"server-1","name":"Raft","slug":"raft"}]""")
                    }
                    "/api/servers/order" -> {
                        assertEquals("Bearer $freshJwt", auth)
                        respondJson("""{"serverOrder":["server-1"]}""")
                    }
                    else -> error("unexpected path $path")
                }
            }
        val source = harness.authDataSource(store, clock, nowMs)

        val result = source.restoreSession()

        assertTrue(result is SharedAuthResult.Success)
        assertEquals(freshJwt, result.data.accessToken)
        assertEquals("refresh-restore-proactive-ok-2", result.data.refreshToken)
        assertEquals(freshJwt, store.readSession()?.accessToken)
        assertTrue(clock.offsetKnown, "clock should calibrate from freshly refreshed JWT")
        assertEquals(
            listOf(
                "/api/auth/refresh" to null,
                "/api/auth/me" to "Bearer $freshJwt",
                "/api/servers" to "Bearer $freshJwt",
                "/api/servers/order" to "Bearer $freshJwt",
            ),
            calls,
        )
        assertTrue(harness.emittedSpans.isEmpty(), "expected zero failure spans, got ${harness.emittedSpans}")
    }

    @Test
    fun loadServersProactivelyRefreshesExpiredJwtWithZero401RoundTrips() = runBlocking {
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 60L)
        val freshJwt = testJwt(iatSec = nowMs / 1_000L, expSec = (nowMs / 1_000L) + 900L)
        val clock = RaftAccessTokenClock().apply { learnFromFreshToken(expiredJwt, nowMs - 1_200_000L) }
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-servers-proactive-ok"))
        val calls = mutableListOf<Pair<String, String?>>()

        val harness =
            HttpHarness { request ->
                val path = request.url.encodedPath
                val auth = request.headers[HttpHeaders.Authorization]
                calls += path to auth
                when (path) {
                    "/api/auth/refresh" ->
                        respondJson("""{"accessToken":"$freshJwt","refreshToken":"refresh-servers-proactive-ok-2"}""")
                    "/api/servers" -> {
                        assertEquals("Bearer $freshJwt", auth)
                        respondJson("""[{"id":"server-1","name":"Raft","slug":"raft"}]""")
                    }
                    "/api/servers/order" -> {
                        assertEquals("Bearer $freshJwt", auth)
                        respondJson("""{"serverOrder":["server-1"]}""")
                    }
                    else -> error("unexpected path $path")
                }
            }
        val source = harness.authDataSource(store, clock, nowMs)

        val result = source.loadServers()

        assertTrue(result is SharedAuthResult.Success)
        assertEquals(freshJwt, result.data.accessToken)
        assertEquals(
            listOf(
                "/api/auth/refresh" to null,
                "/api/servers" to "Bearer $freshJwt",
                "/api/servers/order" to "Bearer $freshJwt",
            ),
            calls,
        )
        assertTrue(harness.emittedSpans.isEmpty(), "expected zero failure spans, got ${harness.emittedSpans}")
    }

    @Test
    fun restoreSessionAndLoadServersProactiveRefresh401ClearsSessionAndEmitsTerminalRefresh401() = runBlocking {
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)

        // 1. restoreSession -> proactive refresh returns 401 -> Unauthenticated + session cleared + /api/auth/refresh 401 span.
        val restoreStore =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-restore-proactive-401"))
        val restoreCalls = mutableListOf<String>()
        val restoreHarness =
            HttpHarness { request ->
                restoreCalls += request.url.encodedPath
                respondJson("""{"error":"invalid_refresh_token"}""", HttpStatusCode.Unauthorized)
            }
        val restoreResult = restoreHarness.authDataSource(restoreStore, RaftAccessTokenClock(), nowMs).restoreSession()

        assertEquals(SharedAuthResult.Unauthenticated, restoreResult)
        assertNull(restoreStore.readSession())
        assertEquals(listOf("/api/auth/refresh"), restoreCalls)
        assertEquals(
            listOf("/api/auth/refresh" to 401),
            restoreHarness.emittedSpans.map { it.route() to it.statusCode() },
        )

        // 2. loadServers -> proactive refresh returns 401 -> Unauthenticated + session cleared + /api/auth/refresh 401 span.
        val serversStore =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-servers-proactive-401"))
        val serversCalls = mutableListOf<String>()
        val serversHarness =
            HttpHarness { request ->
                serversCalls += request.url.encodedPath
                respondJson("""{"error":"invalid_refresh_token"}""", HttpStatusCode.Unauthorized)
            }
        val serversResult = serversHarness.authDataSource(serversStore, RaftAccessTokenClock(), nowMs).loadServers()

        assertEquals(SharedAuthResult.Unauthenticated, serversResult)
        assertNull(serversStore.readSession())
        assertEquals(listOf("/api/auth/refresh"), serversCalls)
        assertEquals(
            listOf("/api/auth/refresh" to 401),
            serversHarness.emittedSpans.map { it.route() to it.statusCode() },
        )
    }

    @Test
    fun proactiveRefresh403And503AndNetworkFailuresPreserveStoredSession() = runBlocking {
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)

        // 403 refusal on restoreSession preserves session (Refusal P3 B2 slock#16902) and surfaces failure.
        val store403 = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-proactive-403"))
        val clock403 = RaftAccessTokenClock().apply { learnFromFreshToken(expiredJwt, nowMs - 1_200_000L) }
        val calls403 = mutableListOf<String>()
        val harness403 =
            HttpHarness { request ->
                calls403 += request.url.encodedPath
                respondJson("""{"error":"Account access restricted","code":"account_restricted"}""", HttpStatusCode.Forbidden)
            }
        val result403 = harness403.authDataSource(store403, clock403, nowMs).restoreSession()

        assertTrue(result403 is SharedAuthResult.Failure)
        assertEquals(SharedAuthErrorCode.Unknown, result403.code)
        assertEquals(expiredJwt, store403.readSession()?.accessToken)
        assertEquals(listOf("/api/auth/refresh"), calls403)

        // 503 on proven-expired restoreSession preserves session and returns recoverable cached session.
        val store503 = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-proactive-503"))
        val clock503 = RaftAccessTokenClock().apply { learnFromFreshToken(expiredJwt, nowMs - 1_200_000L) }
        val calls503 = mutableListOf<String>()
        val harness503 =
            HttpHarness { request ->
                calls503 += request.url.encodedPath
                respondJson("""{"error":"service_unavailable"}""", HttpStatusCode.ServiceUnavailable)
            }
        val result503 = harness503.authDataSource(store503, clock503, nowMs).restoreSession()

        assertTrue(result503 is SharedAuthResult.Success)
        assertEquals(expiredJwt, result503.data.accessToken)
        assertEquals(expiredJwt, store503.readSession()?.accessToken)
        assertEquals(listOf("/api/auth/refresh"), calls503)

        // 503 on proven-expired loadServers preserves session and returns Server failure.
        val servers503 = harness503.authDataSource(store503, clock503, nowMs).loadServers()
        assertTrue(servers503 is SharedAuthResult.Failure)
        assertEquals(SharedAuthErrorCode.Server, servers503.code)
        assertEquals(expiredJwt, store503.readSession()?.accessToken)

        // Network failure (code = 0) on proven-expired loadServers preserves session and returns Network failure.
        val storeNet = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-proactive-net"))
        val clockNet = RaftAccessTokenClock().apply { learnFromFreshToken(expiredJwt, nowMs - 1_200_000L) }
        val harnessNet =
            HttpHarness {
                throw IllegalStateException("offline")
            }
        val resultNet = harnessNet.authDataSource(storeNet, clockNet, nowMs).loadServers()
        assertTrue(resultNet is SharedAuthResult.Failure)
        assertEquals(SharedAuthErrorCode.Network, resultNet.code)
        assertEquals(expiredJwt, storeNet.readSession()?.accessToken)
    }

    @Test
    fun refreshRecovered401EmitsZeroMobileHttpClientSpansAcrossSharedNetworkClientAndAuthDataSource() = runBlocking {
        // 1. SharedRaftNetworkClient: attempt 1 = 401 -> refresh 200 -> retry 200 => ZERO 401 spans.
        val netStore =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = "opaque-stale", refreshToken = "refresh-telemetry-recover-net"))
        var messagesAttempts = 0
        val netHarness =
            HttpHarness { request ->
                when (request.url.encodedPath) {
                    "/api/channels/ch-1/messages" -> {
                        messagesAttempts += 1
                        if (messagesAttempts == 1) {
                            respondJson("""{"error":"expiredToken"}""", HttpStatusCode.Unauthorized)
                        } else {
                            assertEquals("Bearer fresh-net-access", request.headers[HttpHeaders.Authorization])
                            respondJson("""{"messages":[]}""")
                        }
                    }
                    "/api/auth/refresh" ->
                        respondJson("""{"accessToken":"fresh-net-access","refreshToken":"refresh-telemetry-recover-net-2"}""")
                    else -> error("unexpected path ${request.url.encodedPath}")
                }
            }
        val netResponse =
            netHarness.networkClient(netStore).request(
                priority = DataRequestPriority.Foreground,
                path = "channels/ch-1/messages",
            )

        assertEquals(200, netResponse.code)
        assertEquals(2, messagesAttempts)
        assertTrue(netHarness.emittedSpans.isEmpty(), "refresh-recovered 401 must emit zero spans, got ${netHarness.emittedSpans}")

        // 2. SharedAuthDataSource.restoreSession: opaque token 401 -> refresh 200 -> retry 200 => ZERO 401 spans.
        val restoreStore =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = "opaque-restore", refreshToken = "refresh-telemetry-recover-restore"))
        var meAttempts = 0
        val restoreHarness =
            HttpHarness { request ->
                when (request.url.encodedPath) {
                    "/api/auth/me" -> {
                        meAttempts += 1
                        if (meAttempts == 1) {
                            respondJson("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized)
                        } else {
                            respondJson("""{"id":"user-1","email":"artin@raft.build","displayName":"Artin"}""")
                        }
                    }
                    "/api/auth/refresh" ->
                        respondJson("""{"accessToken":"fresh-restore-access","refreshToken":"refresh-telemetry-recover-restore-2"}""")
                    "/api/servers" -> respondJson("""[{"id":"server-1","name":"Raft","slug":"raft"}]""")
                    "/api/servers/order" -> respondJson("""{"serverOrder":["server-1"]}""")
                    else -> error("unexpected path ${request.url.encodedPath}")
                }
            }
        val restoreResult = restoreHarness.authDataSource(restoreStore, RaftAccessTokenClock(), nowMs).restoreSession()

        assertTrue(restoreResult is SharedAuthResult.Success)
        assertEquals(2, meAttempts)
        assertTrue(
            restoreHarness.emittedSpans.isEmpty(),
            "refresh-recovered auth/me 401 must emit zero spans, got ${restoreHarness.emittedSpans}",
        )
    }

    @Test
    fun terminal401sEmitMobileHttpClientSpansOnRetryFailureRefresh401AndNonRefreshableCalls() = runBlocking {
        // 1. Retry after successful refresh still returns 401 -> emits EXACTLY 1 span for the retry.
        val retryStore =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = "opaque-retry", refreshToken = "refresh-telemetry-retry-401"))
        var retryAttempts = 0
        val retryHarness =
            HttpHarness { request ->
                when (request.url.encodedPath) {
                    "/api/channels/ch-1/messages" -> {
                        retryAttempts += 1
                        respondJson("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized)
                    }
                    "/api/auth/refresh" ->
                        respondJson("""{"accessToken":"fresh-retry-access","refreshToken":"refresh-telemetry-retry-401-2"}""")
                    else -> error("unexpected path ${request.url.encodedPath}")
                }
            }
        val retryResponse =
            retryHarness.networkClient(retryStore).request(
                priority = DataRequestPriority.Foreground,
                path = "channels/ch-1/messages",
            )

        assertEquals(401, retryResponse.code)
        assertEquals(2, retryAttempts)
        assertEquals(
            listOf("/api/channels/:id/messages" to 401),
            retryHarness.emittedSpans.map { it.route() to it.statusCode() },
        )

        // 2. Refresh itself returns 401 -> emits 401 spans for /api/auth/refresh and the failed route.
        val refresh401Store =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = "opaque-ref401", refreshToken = "refresh-telemetry-ref-401"))
        val refresh401Harness =
            HttpHarness { request ->
                when (request.url.encodedPath) {
                    "/api/channels/ch-2/messages" ->
                        respondJson("""{"error":"expiredToken"}""", HttpStatusCode.Unauthorized)
                    "/api/auth/refresh" ->
                        respondJson("""{"error":"invalid_refresh_token"}""", HttpStatusCode.Unauthorized)
                    else -> error("unexpected path ${request.url.encodedPath}")
                }
            }
        val refresh401Response =
            refresh401Harness.networkClient(refresh401Store).request(
                priority = DataRequestPriority.Foreground,
                path = "channels/ch-2/messages",
            )

        assertEquals(401, refresh401Response.code)
        val refresh401Routes = refresh401Harness.emittedSpans.map { it.route() to it.statusCode() }
        assertTrue(("/api/auth/refresh" to 401) in refresh401Routes, "missing /api/auth/refresh 401 in $refresh401Routes")
        assertTrue(("/api/channels/:id/messages" to 401) in refresh401Routes, "missing route 401 in $refresh401Routes")

        // 3. Non-refreshable call (blank refreshToken or raw URL) returning 401 -> emits 401 span immediately.
        val noRefreshStore =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = "opaque-norefresh", refreshToken = ""))
        val noRefreshHarness =
            HttpHarness {
                respondJson("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized)
            }
        val noRefreshResponse =
            noRefreshHarness.networkClient(noRefreshStore).request(
                priority = DataRequestPriority.Foreground,
                path = "tasks",
            )

        assertEquals(401, noRefreshResponse.code)
        assertEquals(
            listOf("/api/tasks" to 401),
            noRefreshHarness.emittedSpans.map { it.route() to it.statusCode() },
        )

        // 4. Refresh returns 503 after attempt-1 401 -> emits 503 for /api/auth/refresh and ZERO 401 spans.
        val refresh503Store =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = "opaque-ref503", refreshToken = "refresh-telemetry-ref-503"))
        val refresh503Harness =
            HttpHarness { request ->
                when (request.url.encodedPath) {
                    "/api/channels/ch-3/messages" ->
                        respondJson("""{"error":"expiredToken"}""", HttpStatusCode.Unauthorized)
                    "/api/auth/refresh" ->
                        respondJson("""{"error":"temporarily_unavailable"}""", HttpStatusCode.ServiceUnavailable)
                    else -> error("unexpected path ${request.url.encodedPath}")
                }
            }
        val refresh503Response =
            refresh503Harness.networkClient(refresh503Store).request(
                priority = DataRequestPriority.Foreground,
                path = "channels/ch-3/messages",
            )

        assertEquals(503, refresh503Response.code)
        assertEquals(
            listOf("/api/auth/refresh" to 503),
            refresh503Harness.emittedSpans.map { it.route() to it.statusCode() },
        )

        // 5. AuthDataSource.restoreSession terminal 401 on post-refresh retry -> emits EXACTLY 1 span for /api/auth/me.
        val authMeRetryStore =
            InMemoryRaftAuthSessionStore(sampleSession(accessToken = "opaque-me-retry", refreshToken = "refresh-telemetry-me-retry-401"))
        val authMeRetryHarness =
            HttpHarness { request ->
                when (request.url.encodedPath) {
                    "/api/auth/me" -> respondJson("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized)
                    "/api/auth/refresh" ->
                        respondJson("""{"accessToken":"fresh-me-retry-access","refreshToken":"refresh-telemetry-me-retry-401-2"}""")
                    else -> error("unexpected path ${request.url.encodedPath}")
                }
            }
        val authMeRetryResult =
            authMeRetryHarness.authDataSource(authMeRetryStore, RaftAccessTokenClock(), nowMs).restoreSession()

        assertEquals(SharedAuthResult.Unauthenticated, authMeRetryResult)
        assertEquals(
            listOf("/api/auth/me" to 401),
            authMeRetryHarness.emittedSpans.map { it.route() to it.statusCode() },
        )
    }

    private inner class HttpHarness(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) {
        val emittedSpans = mutableListOf<RaftWebSpanRecord>()
        private var monotonicMs = 1_000L

        private val recorder =
            MobileHttpClientErrorTraceRecorder(
                nowEpochMs = { nowMs },
                nowMonotonicMs = {
                    monotonicMs += 1_000L
                    monotonicMs
                },
                resolveServerId = { "server-1" },
                resolveSampleRate = { 1.0 },
                random = { 0.0 },
                emitSpan = { _, span -> emittedSpans += span },
            )

        private val httpClient =
            HttpClient(MockEngine { request -> handler(request) }) { configureRaftKtorClient() }

        val executor =
            KtorRaftHttpExecutor(
                clients = RaftKtorClientProvider { _, _ -> httpClient },
                requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
                transportFacts = { null },
                engineLabel = "ktor_test",
                uploadProgress = BodyWriterUploadProgressTracker,
                failedTraceIds = RaftRecentFailedTraceId(),
                recordHttpFailureTrace = recorder::recordFailure,
            )

        fun authDataSource(
            store: RaftAuthSessionStore,
            clock: RaftAccessTokenClock,
            now: Long,
        ): SharedAuthDataSource =
            SharedAuthDataSource(
                transport =
                    SharedRaftAuthTransport(
                        baseUrlProvider = { baseUrl },
                        executor = executor,
                        requestScheduler = RaftRequestScheduler(),
                    ),
                sessionStore = store,
            ).apply {
                accessTokenClock = clock
                nowMillis = { now }
            }

        fun networkClient(
            store: RaftAuthSessionStore,
            clock: RaftAccessTokenClock = RaftAccessTokenClock(),
            now: Long = nowMs,
        ): SharedRaftNetworkClient =
            SharedRaftNetworkClient(
                sessionStore = store,
                baseUrlProvider = { baseUrl },
                requestScheduler = RaftRequestScheduler(),
                executor = executor,
                accessTokenClock = clock,
                nowMillis = { now },
            )
    }

    private fun MockRequestHandleScope.respondJson(
        body: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ): HttpResponseData =
        respond(
            content = body,
            status = status,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
        )

    private fun sampleSession(
        accessToken: String,
        refreshToken: String,
    ): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "artin@raft.build", displayName = "Artin"),
            accessToken = accessToken,
            refreshToken = refreshToken,
            selectedServerId = "server-1",
            selectedServerSlug = "raft",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Raft", slug = "raft")),
        )

    private fun testJwt(iatSec: Long, expSec: Long): String {
        val header = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode("""{"sub":"user-1","iat":$iatSec,"exp":$expSec}""".encodeToByteArray())
        return "$header.$payload.sig"
    }

    private fun RaftWebSpanRecord.route(): String =
        assertNotNull(attrs["http.route"]).jsonPrimitive.content

    private fun RaftWebSpanRecord.statusCode(): Int =
        assertNotNull(attrs["status_code"]).jsonPrimitive.int
}
