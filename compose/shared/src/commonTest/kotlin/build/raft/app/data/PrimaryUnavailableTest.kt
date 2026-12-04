package build.raft.app.data

import build.raft.app.RaftThreadComposerPayload
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProvenance
import build.raft.app.SharedThreadComposerDraftIntent
import build.raft.app.SharedThreadComposerDraftStore
import build.raft.app.ThreadRouteIdentity
import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.ThreadMessageDeliveryFailed
import build.raft.app.thread.ThreadUserFacingErrorReason
import build.raft.app.thread.threadUserFacingErrorCodeReason
import build.raft.app.threadSendShouldSilentlyRetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PrimaryUnavailableTest {

    private val outageBody =
        """{"code":"primary_unavailable","error":"Primary database is temporarily unavailable."}"""

    private val replicaConflictBody =
        """{"code":"primary_unavailable","reason":"replica_conflict","error":"Replica replay conflict."}"""

    private fun testSession(
        accessToken: String = "access-1",
        refreshToken: String = "refresh-1",
    ): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@raft.test"),
            accessToken = accessToken,
            refreshToken = refreshToken,
            selectedServerId = "server-1",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Raft")),
        )

    @Test
    fun detectsOnlyHttp503WithExactPrimaryUnavailableCode() {
        val outage = parsePrimaryUnavailableResponse(503, outageBody)
        assertNotNull(outage)
        assertFalse(outage.isReplicaConflict)

        val conflict = parsePrimaryUnavailableResponse(503, replicaConflictBody)
        assertNotNull(conflict)
        assertTrue(conflict.isReplicaConflict)
        assertTrue(isReplicaConflictResponse(503, replicaConflictBody))

        assertNull(parsePrimaryUnavailableResponse(503, """{"code":"rw_overloaded","retryable":true}"""))
        assertNull(parsePrimaryUnavailableResponse(503, """{"code":"rw_unconfigured"}"""))
        assertNull(parsePrimaryUnavailableResponse(503, """{"code":"computer_offline"}"""))
        assertNull(parsePrimaryUnavailableResponse(503, """{"error":"primary_unavailable"}"""))
        assertNull(parsePrimaryUnavailableResponse(503, "primary_unavailable"))
        assertNull(parsePrimaryUnavailableResponse(503, "<html>503 Service Unavailable</html>"))
        assertNull(parsePrimaryUnavailableResponse(500, outageBody))
        assertNull(parsePrimaryUnavailableResponse(401, outageBody))
        assertFalse(isPrimaryUnavailableResponse(503, null))
    }

    @Test
    fun parsesRetryAfterDeltaSecondsAndHttpDate() {
        assertEquals(5_000L, parseRetryAfterMillis(mapOf("Retry-After" to listOf("5"))))
        assertEquals(1_500L, parseRetryAfterMillis(mapOf("retry-after" to listOf("1.5"))))
        assertEquals(0L, parseRetryAfterMillis(mapOf("Retry-After" to listOf("0"))))
        assertNull(parseRetryAfterMillis(mapOf("Retry-After" to listOf("-3"))))
        assertNull(parseRetryAfterMillis(mapOf("Retry-After" to listOf("not-a-date"))))
        assertNull(parseRetryAfterMillis(emptyMap()))

        val futureDate = "Thu, 03 Dec 2026 12:00:10 GMT"
        val parsedFuture = parseRaftHttpDateMillis(futureDate)
        assertNotNull(parsedFuture)
        assertEquals(
            10_000L,
            parseRetryAfterMillis(
                headers = mapOf("Retry-After" to listOf(futureDate)),
                nowEpochMillis = { parsedFuture - 10_000L },
            ),
        )
        assertEquals(
            0L,
            parseRetryAfterMillis(
                headers = mapOf("Retry-After" to listOf(futureDate)),
                nowEpochMillis = { parsedFuture + 5_000L },
            ),
        )
    }

    @Test
    fun readRetryDelayRespectsRetryAfterJitterAndCaps() {
        // Default 3s + 500ms jitter when Retry-After missing.
        assertEquals(
            3_500L,
            primaryReadRetryDelayMillis(
                statusCode = 503,
                errorBodyText = outageBody,
                responseHeaders = emptyMap(),
                state = PrimaryReadRetryState(retries = 0, waitedMillis = 0L),
                random = { 0.5 },
            ),
        )
        // Clamps short Retry-After up to 1s and long Retry-After down to 10s before jitter.
        assertEquals(
            1_250L,
            primaryReadRetryDelayMillis(
                statusCode = 503,
                errorBodyText = outageBody,
                responseHeaders = mapOf("Retry-After" to listOf("0")),
                state = PrimaryReadRetryState(retries = 0, waitedMillis = 0L),
                random = { 0.25 },
            ),
        )
        assertEquals(
            10_000L,
            primaryReadRetryDelayMillis(
                statusCode = 503,
                errorBodyText = outageBody,
                responseHeaders = mapOf("Retry-After" to listOf("60")),
                state = PrimaryReadRetryState(retries = 0, waitedMillis = 0L),
                random = { 0.0 },
            ),
        )
        // General cap: max 3 retries.
        assertNull(
            primaryReadRetryDelayMillis(
                statusCode = 503,
                errorBodyText = outageBody,
                responseHeaders = mapOf("Retry-After" to listOf("1")),
                state = PrimaryReadRetryState(retries = 3, waitedMillis = 3_000L),
                random = { 0.0 },
            ),
        )
        // replica_conflict cap: max 1 retry.
        assertEquals(
            1_000L,
            primaryReadRetryDelayMillis(
                statusCode = 503,
                errorBodyText = replicaConflictBody,
                responseHeaders = mapOf("Retry-After" to listOf("1")),
                state = PrimaryReadRetryState(retries = 0, waitedMillis = 0L),
                random = { 0.0 },
            ),
        )
        assertNull(
            primaryReadRetryDelayMillis(
                statusCode = 503,
                errorBodyText = replicaConflictBody,
                responseHeaders = mapOf("Retry-After" to listOf("1")),
                state = PrimaryReadRetryState(retries = 1, waitedMillis = 1_000L),
                random = { 0.0 },
            ),
        )
        // Total wait cap: 20s.
        assertNull(
            primaryReadRetryDelayMillis(
                statusCode = 503,
                errorBodyText = outageBody,
                responseHeaders = mapOf("Retry-After" to listOf("5")),
                state = PrimaryReadRetryState(retries = 2, waitedMillis = 16_000L),
                random = { 0.0 },
            ),
        )
    }

    @Test
    fun replicaConflictOnGetResendsOnceSilentlyWithoutRaisingNotice() = runTest {
        val foreground = MutableStateFlow(true)
        val noticeStore =
            ServiceNoticeStore(
                scope = backgroundScope,
                foreground = foreground,
                clockMillis = { testScheduler.currentTime },
                random = { 0.0 },
                sleep = { delay(it) },
            )
        val sleeps = mutableListOf<Long>()
        val executor =
            ScriptedExecutor(
                ArrayDeque(
                    listOf(
                        RaftHttpExecutorResponse(
                            code = 503,
                            bodyText = null,
                            errorBodyText = replicaConflictBody,
                            responseHeaders = mapOf("Retry-After" to listOf("1")),
                        ),
                        RaftHttpExecutorResponse(code = 200, bodyText = """{"channels":[]}""", errorBodyText = null),
                    )
                )
            )
        val client =
            SharedRaftNetworkClient(
                sessionStore = InMemoryRaftAuthSessionStore(testSession()),
                baseUrlProvider = { "https://api.raft.test/api" },
                executor = executor,
                onBaselineHistoryRequestSent = {},
                accountDeletionPendingSignal = RaftAccountDeletionPendingSignal(),
                ssoRequiredSignal = RaftSsoRequiredSignal(),
                serviceNoticeStore = noticeStore,
                primaryRetrySleep = { sleeps += it },
                primaryRetryRandom = { 0.25 },
            )

        val response = client.request(DataRequestPriority.Visible, "channels", query = listOf("limit" to "20"))
        assertEquals(200, response.code)
        assertEquals(2, executor.calls.size)
        assertEquals(executor.calls[0].url, executor.calls[1].url)
        assertEquals(listOf(1_250L), sleeps)
        assertNull(noticeStore.kind.value, "replica_conflict must not raise the global outage banner")

        // Second consecutive replica_conflict surfaces 503 to caller after 1 resend, still no banner.
        val conflictExecutor =
            ScriptedExecutor(
                ArrayDeque(
                    listOf(
                        RaftHttpExecutorResponse(
                            code = 503,
                            bodyText = null,
                            errorBodyText = replicaConflictBody,
                            responseHeaders = mapOf("Retry-After" to listOf("1")),
                        ),
                        RaftHttpExecutorResponse(
                            code = 503,
                            bodyText = null,
                            errorBodyText = replicaConflictBody,
                            responseHeaders = mapOf("Retry-After" to listOf("1")),
                        ),
                    )
                )
            )
        val conflictClient =
            SharedRaftNetworkClient(
                sessionStore = InMemoryRaftAuthSessionStore(testSession()),
                baseUrlProvider = { "https://api.raft.test/api" },
                executor = conflictExecutor,
                onBaselineHistoryRequestSent = {},
                accountDeletionPendingSignal = RaftAccountDeletionPendingSignal(),
                ssoRequiredSignal = RaftSsoRequiredSignal(),
                serviceNoticeStore = noticeStore,
                primaryRetrySleep = {},
                primaryRetryRandom = { 0.0 },
            )
        val second = conflictClient.request(DataRequestPriority.Visible, "channels")
        assertEquals(503, second.code)
        assertEquals(2, conflictExecutor.calls.size)
        assertNull(noticeStore.kind.value)
    }

    @Test
    fun general503OnGetRetriesBoundedRaisesNoticeAndNeverTriggersRefreshOrLogout() = runTest {
        val foreground = MutableStateFlow(true)
        var now = 1_000L
        val noticeStore =
            ServiceNoticeStore(
                scope = backgroundScope,
                foreground = foreground,
                clockMillis = { now },
                random = { 0.0 },
                sleep = { ms ->
                    delay(ms)
                    now += ms
                },
            )
        val sessionStore =
            InMemoryRaftAuthSessionStore(
                testSession(
                    accessToken = "access-primary-refresh-test",
                    refreshToken = "refresh-primary-refresh-test",
                )
            )
        var terminalAuthLossCalls = 0
        val sleeps = mutableListOf<Long>()
        val executor =
            ScriptedExecutor(
                ArrayDeque(
                    listOf(
                        RaftHttpExecutorResponse(
                            code = 503,
                            bodyText = null,
                            errorBodyText = outageBody,
                            responseHeaders = mapOf("Retry-After" to listOf("2")),
                        ),
                        RaftHttpExecutorResponse(
                            code = 503,
                            bodyText = null,
                            errorBodyText = outageBody,
                            responseHeaders = mapOf("Retry-After" to listOf("3")),
                        ),
                        RaftHttpExecutorResponse(code = 200, bodyText = """{"ok":true}""", errorBodyText = null),
                    )
                )
            )
        val client =
            SharedRaftNetworkClient(
                sessionStore = sessionStore,
                baseUrlProvider = { "https://api.raft.test/api" },
                executor = executor,
                terminalAuthLossReporter = { _, _ -> terminalAuthLossCalls += 1 },
                onBaselineHistoryRequestSent = {},
                accountDeletionPendingSignal = RaftAccountDeletionPendingSignal(),
                ssoRequiredSignal = RaftSsoRequiredSignal(),
                serviceNoticeStore = noticeStore,
                nowMillis = { now },
                primaryRetrySleep = { ms ->
                    sleeps += ms
                    now += ms
                },
                primaryRetryRandom = { 0.5 },
            )

        val response = client.request(DataRequestPriority.Visible, "channels")
        assertEquals(200, response.code)
        assertEquals(3, executor.calls.size)
        assertTrue(executor.calls.none { it.url.endsWith("/auth/refresh") }, "503 must never trigger token refresh")
        assertEquals(0, terminalAuthLossCalls, "503 must never trigger terminal auth loss / logout")
        assertNotNull(sessionStore.readSession(), "session must remain intact on 503")
        assertEquals(listOf(2_500L, 3_500L), sleeps)
        // Elapsed wait was 6s >= MIN_SHOWN_MILLIS (5s), so the 200 clears the banner immediately.
        assertNull(noticeStore.kind.value)
    }

    @Test
    fun general503DuringTokenRefreshKeepsSessionAndRetriesRead() = runBlocking {
        // SharedAuthRefreshCoordinator dispatches onto Dispatchers.Default, so runBlocking avoids
        // TestScope's virtual-time scheduler expiring RaftRequestScheduler's timeout before refresh lands.
        val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var now = 1_000L
            val noticeStore =
                ServiceNoticeStore(
                    scope = noticeScope,
                    foreground = MutableStateFlow(true),
                    clockMillis = { now },
                    random = { 0.0 },
                    sleep = { ms -> now += ms },
                )
            val sessionStore =
                InMemoryRaftAuthSessionStore(
                    testSession(
                        accessToken = "access-primary-refresh-test",
                        refreshToken = "refresh-primary-refresh-test",
                    )
                )
            var terminalAuthLossCalls = 0
            val sleeps = mutableListOf<Long>()
            val executor =
                ScriptedExecutor(
                    ArrayDeque(
                        listOf(
                            // Attempt 1: GET /channels -> 401 triggers refresh
                            RaftHttpExecutorResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expired"}"""),
                            // Refresh hits 503 primary_unavailable (Retry-After: 2)
                            RaftHttpExecutorResponse(
                                code = 503,
                                bodyText = null,
                                errorBodyText = outageBody,
                                responseHeaders = mapOf("Retry-After" to listOf("2")),
                            ),
                            // Retry after Retry-After: GET /channels -> 401 triggers refresh again
                            RaftHttpExecutorResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expired"}"""),
                            // Refresh now succeeds
                            RaftHttpExecutorResponse(
                                code = 200,
                                bodyText = """{"accessToken":"access-2","refreshToken":"refresh-2"}""",
                                errorBodyText = null,
                            ),
                            // Retried GET /channels succeeds with new access token
                            RaftHttpExecutorResponse(code = 200, bodyText = """{"channels":[]}""", errorBodyText = null),
                        )
                    )
                )
            val client =
                SharedRaftNetworkClient(
                    sessionStore = sessionStore,
                    baseUrlProvider = { "https://api.raft.test/api" },
                    executor = executor,
                    terminalAuthLossReporter = { _, _ -> terminalAuthLossCalls += 1 },
                    onBaselineHistoryRequestSent = {},
                    accountDeletionPendingSignal = RaftAccountDeletionPendingSignal(),
                    ssoRequiredSignal = RaftSsoRequiredSignal(),
                    serviceNoticeStore = noticeStore,
                    nowMillis = { now },
                    primaryRetrySleep = { ms ->
                        sleeps += ms
                        now += ms
                    },
                    primaryRetryRandom = { 0.0 },
                )

            val response = client.request(DataRequestPriority.Visible, "channels")
            assertEquals(200, response.code)
            assertEquals(0, terminalAuthLossCalls, "503 on /auth/refresh must never log the user out")
            assertEquals("access-2", sessionStore.readSession()?.accessToken)
            assertEquals(listOf(2_000L), sleeps)
        } finally {
            noticeScope.cancel()
        }
    }

    @Test
    fun writesAreNeverRetriedOn503PrimaryUnavailable() = runTest {
        val noticeStore =
            ServiceNoticeStore(
                scope = backgroundScope,
                foreground = MutableStateFlow(true),
                clockMillis = { testScheduler.currentTime },
                random = { 0.0 },
                sleep = { delay(it) },
            )
        val sleeps = mutableListOf<Long>()
        for (method in listOf("POST", "PUT", "PATCH", "DELETE")) {
            val executor =
                ScriptedExecutor(
                    ArrayDeque(
                        listOf(
                            RaftHttpExecutorResponse(
                                code = 503,
                                bodyText = null,
                                errorBodyText = outageBody,
                                responseHeaders = mapOf("Retry-After" to listOf("1")),
                            )
                        )
                    )
                )
            val client =
                SharedRaftNetworkClient(
                    sessionStore = InMemoryRaftAuthSessionStore(testSession()),
                    baseUrlProvider = { "https://api.raft.test/api" },
                    executor = executor,
                    onBaselineHistoryRequestSent = {},
                    accountDeletionPendingSignal = RaftAccountDeletionPendingSignal(),
                    ssoRequiredSignal = RaftSsoRequiredSignal(),
                    serviceNoticeStore = noticeStore,
                    primaryRetrySleep = { sleeps += it },
                    primaryRetryRandom = { 0.0 },
                )
            val response =
                client.request(
                    priority = DataRequestPriority.Foreground,
                    path = "channels/c1/messages",
                    method = method,
                    bodyText = """{"content":"hello"}""",
                )
            assertEquals(503, response.code, "$method should surface 503 directly")
            assertEquals(1, executor.calls.size, "$method write must NEVER be retried")
        }
        assertTrue(sleeps.isEmpty(), "writes must never sleep for primary_unavailable retry")
        assertEquals(ServiceNoticeKind.PrimaryUnavailable, noticeStore.kind.value)
    }

    @Test
    fun singleProbeClearsNoticeOnRecoveryPausesInBackgroundAndProbesImmediatelyOnForeground() = runTest(StandardTestDispatcher()) {
        val foreground = MutableStateFlow(true)
        val store =
            ServiceNoticeStore(
                scope = backgroundScope,
                foreground = foreground,
                clockMillis = { testScheduler.currentTime },
                random = { 0.0 },
                sleep = { delay(it) },
            )
        val probeResults =
            ArrayDeque<ServiceProbeResult>(
                listOf(
                    ServiceProbeResult.Unavailable(retryAfterMillis = 2_000L),
                    ServiceProbeResult.Unavailable(retryAfterMillis = null),
                    ServiceProbeResult.Answered,
                )
            )
        var probeCalls = 0
        val uninstall =
            store.installProbe {
                probeCalls += 1
                probeResults.removeFirstOrNull() ?: ServiceProbeResult.Answered
            }
        try {
            // Outage begins with Retry-After: 2s -> probe 1 scheduled at t=2s.
            store.notePrimaryUnavailable(retryAfterMillis = 2_000L)
            assertEquals(ServiceNoticeKind.PrimaryUnavailable, store.kind.value)
            runCurrent()
            assertEquals(0, probeCalls)

            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(1, probeCalls)
            // Probe 1 got 503 with Retry-After 2s, doubling previous 2s -> next wait 4s (t=6s).

            advanceTimeBy(3_999L)
            runCurrent()
            assertEquals(1, probeCalls)

            // App goes to background before probe 2 fires: probe pauses completely!
            foreground.value = false
            runCurrent()
            advanceTimeBy(120_000L)
            runCurrent()
            assertEquals(1, probeCalls, "no probes may run while backgrounded")
            assertEquals(ServiceNoticeKind.PrimaryUnavailable, store.kind.value)

            // App resumes foreground -> probes immediately!
            foreground.value = true
            runCurrent()
            assertEquals(2, probeCalls, "foreground resume must probe immediately")
            assertEquals(ServiceNoticeKind.PrimaryUnavailable, store.kind.value)

            // Probe 2 got 503 with null Retry-After; previous base was 4s -> doubled to 8s.
            advanceTimeBy(8_000L)
            runCurrent()
            assertEquals(3, probeCalls)
            // Probe 3 answered non-503 (elapsed > 5s MIN_SHOWN_MILLIS) -> banner clears immediately!
            assertNull(store.kind.value)
        } finally {
            uninstall()
        }
    }

    @Test
    fun minShownHoldPreventsFlickerAndNew503CancelsPendingClear() = runTest(StandardTestDispatcher()) {
        val store =
            ServiceNoticeStore(
                scope = backgroundScope,
                foreground = MutableStateFlow(true),
                clockMillis = { testScheduler.currentTime },
                random = { 0.0 },
                sleep = { delay(it) },
            )
        store.notePrimaryUnavailable()
        assertEquals(ServiceNoticeKind.PrimaryUnavailable, store.kind.value)

        // Answered after 1s -> held for remaining 4s.
        advanceTimeBy(1_000L)
        store.noteServiceAnswered()
        runCurrent()
        assertEquals(ServiceNoticeKind.PrimaryUnavailable, store.kind.value)

        // New 503 at t=3s cancels pending clear.
        advanceTimeBy(2_000L)
        store.notePrimaryUnavailable()
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(ServiceNoticeKind.PrimaryUnavailable, store.kind.value)

        // Now elapsed is 6s >= 5s -> answered clears immediately.
        store.noteServiceAnswered()
        runCurrent()
        assertNull(store.kind.value)
    }

    @Test
    fun probePrimaryServersSendsSingleAccountScopedGetWithoutRetryLoop() = runTest {
        val executor =
            ScriptedExecutor(
                ArrayDeque(
                    listOf(
                        RaftHttpExecutorResponse(
                            code = 503,
                            bodyText = null,
                            errorBodyText = outageBody,
                            responseHeaders = mapOf("Retry-After" to listOf("2")),
                        )
                    )
                )
            )
        val client =
            SharedRaftNetworkClient(
                sessionStore = InMemoryRaftAuthSessionStore(testSession()),
                baseUrlProvider = { "https://api.raft.test/api" },
                executor = executor,
                onBaselineHistoryRequestSent = {},
                accountDeletionPendingSignal = RaftAccountDeletionPendingSignal(),
                ssoRequiredSignal = RaftSsoRequiredSignal(),
            )

        val response = client.probePrimaryServers()
        assertEquals(503, response.code)
        assertEquals(1, executor.calls.size, "probe must send exactly once without read-retry looping")
        assertEquals("GET", executor.calls.single().method)
        assertTrue(executor.calls.single().url.endsWith("/servers"))
        assertFalse(
            executor.calls.single().headers.keys.any { it.equals("X-Server-Id", ignoreCase = true) },
            "GET /servers probe is account-scoped and sends no X-Server-Id",
        )
    }

    @Test
    fun settingsLogoutOn503ClearsLocalSessionAndRetriesInMemoryWithoutBearer() = runTest(StandardTestDispatcher()) {
        val noticeStore =
            ServiceNoticeStore(
                scope = backgroundScope,
                foreground = MutableStateFlow(true),
                clockMillis = { testScheduler.currentTime },
                random = { 0.0 },
                sleep = { delay(it) },
            )
        val retryCalls = mutableListOf<Pair<String, String>>()
        val retryResponses =
            ArrayDeque(
                listOf(
                    AuthNetworkResponse(
                        code = 503,
                        bodyText = null,
                        errorBodyText = outageBody,
                        responseHeaders = mapOf("Retry-After" to listOf("3")),
                    ),
                    AuthNetworkResponse(code = 200, bodyText = """{"ok":true}""", errorBodyText = null),
                )
            )
        val retryCoordinator =
            ServerSignOutRetryCoordinator(
                scope = backgroundScope,
                sendLogout = { baseUrl, token ->
                    retryCalls += baseUrl to token
                    retryResponses.removeFirst()
                },
                serviceNoticeStore = noticeStore,
                clockMillis = { testScheduler.currentTime },
                random = { 0.0 },
                sleep = { delay(it) },
            )

        val sessionStore = InMemoryRaftAuthSessionStore(testSession(refreshToken = "secret-refresh-token"))
        val authExecutor =
            ScriptedExecutor(
                ArrayDeque(
                    listOf(
                        RaftHttpExecutorResponse(
                            code = 503,
                            bodyText = null,
                            errorBodyText = outageBody,
                            responseHeaders = mapOf("Retry-After" to listOf("2")),
                        )
                    )
                )
            )
        val transport =
            SharedRaftAuthTransport(
                baseUrlProvider = { "https://api.raft.test/api" },
                executor = authExecutor,
                serviceNoticeStore = noticeStore,
            )
        val authDataSource =
            SharedAuthDataSource(
                transport = transport,
                sessionStore = sessionStore,
            ).withPrimaryUnavailableSignOutHandling(
                serverSignOutRetry = retryCoordinator,
                serviceNoticeStore = noticeStore,
                apiBaseUrl = { "https://api.raft.test/api" },
            )

        val result = authDataSource.logout()
        assertTrue(result is SharedAuthResult.Success, "logout must succeed locally so user navigates to sign-in")
        assertNull(sessionStore.readSession(), "local session must be cleared immediately on 503")
        assertTrue(noticeStore.pendingSignedOutServerUnconfirmed.value)
        assertTrue(retryCoordinator.hasPendingRetry)
        assertEquals(ServiceNoticeKind.PrimaryUnavailable, noticeStore.kind.value)

        // First retry fires after Retry-After 2s, gets 503 with Retry-After 3s -> next delay max(3s, 2*2s) = 4s.
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(1, retryCalls.size)
        assertEquals("https://api.raft.test/api" to "secret-refresh-token", retryCalls[0])
        assertTrue(retryCoordinator.hasPendingRetry)

        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(2, retryCalls.size)
        assertFalse(retryCoordinator.hasPendingRetry, "token must be dropped once server confirms")
        // Total elapsed is 6s >= 5s MIN_SHOWN_MILLIS -> server answer also clears outage notice.
        assertNull(noticeStore.kind.value)
    }

    @Test
    fun serverSignOutRetryDropsTokenAtMaxAttemptsAndMaxTotalWindow() = runTest(StandardTestDispatcher()) {
        // 1) Bounded by maxAttempts = 10.
        var attempts = 0
        val byAttempts =
            ServerSignOutRetryCoordinator(
                scope = backgroundScope,
                sendLogout = { _, _ ->
                    attempts += 1
                    AuthNetworkResponse(code = 503, bodyText = null, errorBodyText = outageBody)
                },
                clockMillis = { testScheduler.currentTime },
                random = { 0.0 },
                sleep = { delay(it) },
            )
        byAttempts.schedule("https://api.raft.test/api", "token-a", firstRetryAfterMillis = 1_000L)
        advanceTimeBy(1_000_000L)
        runCurrent()
        assertEquals(ServerSignOutRetryPolicy.MAX_ATTEMPTS, attempts)
        assertFalse(byAttempts.hasPendingRetry, "token must be dropped after 10 attempts")

        // 2) Bounded by maxTotalMillis = 15 min: retries stop before crossing 900s and drop the token.
        var fakeClock = 0L
        var cappedAttempts = 0
        val byWindow =
            ServerSignOutRetryCoordinator(
                scope = backgroundScope,
                sendLogout = { _, _ ->
                    cappedAttempts += 1
                    fakeClock += 500_000L // 500s per attempt -> 3rd attempt would exceed 900s (15 min)
                    AuthNetworkResponse(code = 503, bodyText = null, errorBodyText = outageBody)
                },
                clockMillis = { fakeClock },
                random = { 0.0 },
                sleep = { ms ->
                    delay(ms)
                    fakeClock += ms
                },
            )
        byWindow.schedule("https://api.raft.test/api", "token-b", firstRetryAfterMillis = 5_000L)
        advanceTimeBy(1_000_000L)
        runCurrent()
        assertEquals(2, cappedAttempts, "retries must stop before crossing 15-minute window")
        assertFalse(byWindow.hasPendingRetry, "token must be dropped once 15-minute cap is hit")
    }

    @Test
    fun composerSendOn503PrimaryUnavailableDoesNotBlindRetryAndPreservesInput() = runTest {
        assertFalse(threadSendShouldSilentlyRetry(PRIMARY_UNAVAILABLE_CODE, httpCode = 503))
        assertEquals(
            ThreadUserFacingErrorReason.WriteUnconfirmed,
            threadUserFacingErrorCodeReason(PRIMARY_UNAVAILABLE_CODE),
        )

        // Drainer must NOT auto-retry a failed message row whose errorCode is primary_unavailable.
        val provenance =
            ReplyCacheProvenance(
                environmentId = "prod",
                principalId = "user-1",
                serverId = "server-1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val route =
            ThreadRouteIdentity(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "group",
                instanceKey = "instance-1",
                timelineKey = "channel-1",
                canRenderTimelineCandidates = true,
            )
        val failedRow =
            RaftThreadMessageItem(
                id = "local-1",
                authorId = "user-1",
                authorName = "Alice",
                deliveryState = ThreadMessageDeliveryFailed,
                pendingSendErrorCode = PRIMARY_UNAVAILABLE_CODE,
                pendingSendContext =
                    RaftThreadPendingSendContext(
                        channelId = "channel-1",
                        body = "unsent draft",
                        asTask = false,
                        randomId = "rand-1",
                    ),
            )
        var drainSendCalls = 0
        val drainerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val drainer =
                ThreadPendingSendDrainer(
                    drainStore =
                        object : ThreadPendingSendDrainStore {
                            override fun rowsForDrain(
                                provenance: ReplyCacheProvenance,
                                route: ThreadRouteIdentity,
                            ): List<RaftThreadMessageItem> = listOf(failedRow)

                            override fun markFailed(
                                provenance: ReplyCacheProvenance,
                                route: ThreadRouteIdentity,
                                localId: String,
                                errorCode: String?,
                                errorMessage: String?,
                            ): Boolean = true

                            override fun consumeByRandomId(
                                provenance: ReplyCacheProvenance,
                                route: ThreadRouteIdentity,
                                randomId: String,
                            ): Boolean = true
                        },
                    scope = drainerScope,
                    provenanceResolver = { provenance },
                    routeResolver = { route },
                    send = {
                        drainSendCalls += 1
                        ThreadApiResult.Failure(code = 503, errorBodyText = outageBody)
                    },
                    onSent = { _, _, _, _ -> },
                )
            drainer.drainOnceForTests("send_failed")
            drainer.drainOnceForTests("foreground")
            assertEquals(0, drainSendCalls, "drainer must never auto-retry 503 primary_unavailable writes")
        } finally {
            drainerScope.cancel()
        }

        // Composer draft store restores text, asTask, mentions, and unconfirmed label intact on 503 send failure.
        val draftStore = SharedThreadComposerDraftStore()
        val mention = ThreadSendMessageMention(type = "human", id = "u2", name = "bob")
        draftStore.dispatch(
            SharedThreadComposerDraftIntent.Start(
                RaftThreadComposerPayload(
                    instanceId = "inst-1",
                    seedText = "hey @bob still here",
                    seedAsTask = true,
                    syncNonce = 1,
                )
            )
        )
        draftStore.dispatch(SharedThreadComposerDraftIntent.SelectMention(mention))
        draftStore.dispatch(SharedThreadComposerDraftIntent.BeginSend)
        assertEquals("", draftStore.state.value.seedText)

        draftStore.dispatch(
            SharedThreadComposerDraftIntent.RestoreAfterFailure(
                seedText = "hey @bob still here",
                seedAsTask = true,
                failureLabel = "Couldn't confirm this was saved. Check, then try again in a moment.",
                structuredMentions = listOf(mention),
            )
        )
        assertEquals("hey @bob still here", draftStore.state.value.seedText)
        assertTrue(draftStore.state.value.seedAsTask)
        assertEquals(listOf(mention), draftStore.state.value.structuredMentions)
        assertEquals(
            "Couldn't confirm this was saved. Check, then try again in a moment.",
            draftStore.state.value.failureLabel,
        )
    }

    private data class RecordedCall(
        val url: String,
        val method: String,
        val headers: Map<String, String>,
        val bodyText: String?,
    )

    private class ScriptedExecutor(
        private val responses: ArrayDeque<RaftHttpExecutorResponse>,
    ) : RaftHttpExecutor {
        val calls = mutableListOf<RecordedCall>()

        override suspend fun execute(
            priority: RaftRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?,
            jsonBody: Boolean,
        ): RaftHttpExecutorResponse {
            calls += RecordedCall(url = url, method = method, headers = headers, bodyText = bodyText)
            return responses.removeFirstOrNull()
                ?: RaftHttpExecutorResponse(code = 500, bodyText = null, errorBodyText = "unexpected_call")
        }

        override suspend fun executeMultipart(
            priority: RaftRequestPriority,
            url: String,
            fields: Map<String, String>,
            files: List<MultipartFile>,
            headers: Map<String, String>,
            onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
        ): RaftHttpExecutorResponse =
            RaftHttpExecutorResponse(code = 500, bodyText = null, errorBodyText = "unused")
    }
}
