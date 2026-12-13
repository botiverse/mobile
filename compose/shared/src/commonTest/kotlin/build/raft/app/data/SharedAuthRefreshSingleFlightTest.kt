package build.raft.app.data

import build.raft.app.network.RAFT_KTOR_CONNECT_TIMEOUT_MILLIS
import build.raft.app.network.RAFT_KTOR_REQUEST_TIMEOUT_MILLIS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #proj-mobile:#507: after a long time in the background the first requests get 401 and each used to
 * be able to start a token refresh (7 refreshes in a minute on 11-30). Concurrent 401s wait on one
 * refresh, and a refresh that failed in transport answers the queued burst instead of a new attempt
 * per request.
 */
class SharedAuthRefreshSingleFlightTest {
    @Test
    fun concurrent401sWaitOnOneRefreshAndRetryWithTheNewToken() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("sf-old-access", "sf-old-refresh"))
        val refreshStarted = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "sf-old-refresh",
                responses = listOf(AuthApiResult.Success(AuthRefreshResponse("sf-new-access", "sf-new-refresh"))),
                beforeResponse = {
                    refreshStarted.complete(Unit)
                    releaseRefresh.await()
                },
            )
        val retriedWith = mutableListOf<String>()

        // Each request builds its own middleware, as SharedRaftNetworkClient does.
        val requests =
            (1..5).map { index ->
                async {
                    RaftNetworkAuthMiddleware(store, api).request(caller = "resume_$index") { auth ->
                        if (auth.accessToken == "sf-old-access") {
                            HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
                        } else {
                            retriedWith += auth.accessToken
                            HomeNetworkResponse(code = 200, bodyText = "{}")
                        }
                    }
                }
            }
        refreshStarted.await()
        releaseRefresh.complete(Unit)
        val responses = requests.awaitAll()

        assertEquals(List(5) { 200 }, responses.map { it.code })
        assertEquals(1, api.refreshCalls, "before the coordinator was single-flight: one refresh per 401")
        assertEquals(List(5) { "sf-new-access" }, retriedWith)
        assertEquals("sf-new-refresh", store.readSession()?.refreshToken)
    }

    @Test
    fun aRefreshThatFailedInTransportAnswersTheQueuedBurst() = runBlocking {
        var now = 1_000_000L
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("burst-access", "burst-refresh"))
        val offline = AuthApiResult.Failure(code = 0, errorBodyText = """{"error":"network_error"}""")
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "burst-refresh",
                responses =
                    listOf(
                        offline,
                        offline,
                        AuthApiResult.Success(AuthRefreshResponse("burst-new-access", "burst-new-refresh")),
                    ),
            )
        val logs = mutableListOf<String>()
        val coordinator =
            SharedAuthRefreshCoordinator(
                sessionStore = store,
                authApi = api,
                clockMillis = { now },
                logger = logs::add,
                criticalLogger = logs::add,
            )
        val callers =
            listOf(
                "integrations/permission-updates",
                "auth/second-factor/recovery",
                "agents",
                "servers/machines",
                "channels/threads",
                "channels/inbox",
                "tasks/channel",
            )

        // 11-30 22:10:15: one after the other, each as the previous one failed.
        val results =
            callers.map { caller ->
                now += 10L
                coordinator.refreshSession(
                    failedAccessToken = "burst-access",
                    failedRefreshToken = "burst-refresh",
                    clearOnUnauthorized = false,
                    reason = "proactive_expired",
                    caller = "shared_network:$caller",
                )
            }

        assertTrue(results.all { it is SharedAuthRefreshResult.Failure && it.response.code == 0 }, results.toString())
        // One flight: the first attempt and its same-token replay. Before: two per caller (14).
        assertEquals(2, api.refreshCalls)
        assertEquals(callers.size - 1, logs.count { it.startsWith("refresh_skip reason=recent_transient_failure") })
        assertEquals("burst-access", store.readSession()?.accessToken, "a transport failure never touches the session")

        // Past the window the network may be back: the next caller refreshes.
        now += AUTH_REFRESH_TRANSIENT_FAILURE_REUSE_MILLIS + 1L
        val recovered =
            coordinator.refreshSession(
                failedAccessToken = "burst-access",
                failedRefreshToken = "burst-refresh",
                clearOnUnauthorized = false,
                reason = "network_recovered",
                caller = "shared_network:channels/inbox",
            )
        assertEquals("burst-new-access", (recovered as SharedAuthRefreshResult.Success).session.accessToken)
        assertEquals(3, api.refreshCalls)
    }

    @Test
    fun theNetworkComingBackForgetsATransportFailure() = runBlocking {
        val now = 3_000_000L
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("online-access", "online-refresh"))
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "online-refresh",
                responses =
                    listOf(
                        AuthApiResult.Failure(code = 0, errorBodyText = """{"error":"network_error"}"""),
                        AuthApiResult.Failure(code = 0, errorBodyText = """{"error":"network_error"}"""),
                        AuthApiResult.Success(AuthRefreshResponse("online-new-access", "online-new-refresh")),
                    ),
            )
        val coordinator = SharedAuthRefreshCoordinator(sessionStore = store, authApi = api, clockMillis = { now })
        coordinator.refreshSession(failedAccessToken = "online-access", clearOnUnauthorized = false, reason = "http_401", caller = "a")
        val callsWhileOffline = api.refreshCalls

        // Review of #6293: inside the 5 s window, but the platform says the network is back.
        SharedAuthRefreshCoordinator.forgetTransientFailures()
        val result =
            coordinator.refreshSession(failedAccessToken = "online-access", clearOnUnauthorized = false, reason = "http_401", caller = "b")

        assertEquals("online-new-access", (result as SharedAuthRefreshResult.Success).session.accessToken)
        assertEquals(callsWhileOffline + 1, api.refreshCalls)
    }

    @Test
    fun aTransportFailureIsNotSharedWithAnotherSessionHolder() = runBlocking {
        val now = 2_000_000L
        val offline = AuthApiResult.Failure(code = 0, errorBodyText = """{"error":"network_error"}""")
        val firstStore = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("holder-access", "holder-refresh"))
        val firstApi = FakeRefreshAuthApi(refreshTokenAssertion = "holder-refresh", responses = listOf(offline))
        SharedAuthRefreshCoordinator(sessionStore = firstStore, authApi = firstApi, clockMillis = { now })
            .refreshSession(failedAccessToken = "holder-access", clearOnUnauthorized = false, reason = "http_401", caller = "a")

        val otherStore = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("holder-access", "holder-refresh"))
        val otherApi =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "holder-refresh",
                responses = listOf(AuthApiResult.Success(AuthRefreshResponse("holder-new-access", "holder-new-refresh"))),
            )
        val result =
            SharedAuthRefreshCoordinator(sessionStore = otherStore, authApi = otherApi, clockMillis = { now })
                .refreshSession(failedAccessToken = "holder-access", clearOnUnauthorized = false, reason = "http_401", caller = "b")

        assertEquals("holder-new-access", (result as SharedAuthRefreshResult.Success).session.accessToken)
        assertEquals(1, otherApi.refreshCalls)
    }

    @Test
    fun anAmbiguousRefreshKeepsTheFirstAttemptsTransportDiagnostics() = runBlocking {
        // #proj-mobile:#602: a slow refresh whose connection was reset is reported as reset, not as a
        // bare timeout: the replay-window answer carries the first attempt's diagnostics.
        var now = 4_000_000L
        val diagnostics = "engine=ktor_darwin status=none kind=UNKNOWN rawCode=none detail=reason=DarwinHttpRequestException_detail=Error_Domain=NSURLErrorDomain_Code=-1005 reusedConnection=true"
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("slow-access", "slow-refresh"))
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "slow-refresh",
                responses =
                    listOf(
                        AuthApiResult.Failure(
                            code = 0,
                            errorBodyText = "network_error: The network connection was lost.",
                            transportDiagnostics = diagnostics,
                        )
                    ),
                beforeResponse = { now += AUTH_REFRESH_REPLAY_RETRY_WINDOW_MILLIS + 1_000L },
            )
        val result =
            SharedAuthRefreshCoordinator(sessionStore = store, authApi = api, clockMillis = { now })
                .refreshSession(failedAccessToken = "slow-access", clearOnUnauthorized = false, reason = "proactive_expired", caller = "sync")

        val failure = (result as SharedAuthRefreshResult.Failure).response
        assertEquals(1, api.refreshCalls, "past the replay window: no second attempt")
        assertEquals("refresh_replay_window_elapsed", failure.contractCode)
        assertEquals(diagnostics, failure.transportDiagnostics)
    }

    @Test
    fun refreshTimeoutOutlivesConnectAndStaysUnderRequestBudget() {
        assertTrue(
            AUTH_REFRESH_ATTEMPT_TIMEOUT_MILLIS > RAFT_KTOR_CONNECT_TIMEOUT_MILLIS,
            "a single refresh attempt must outlive a 5 s cold connect / slow TLS handshake",
        )
        assertTrue(
            AUTH_REFRESH_MAX_ATTEMPTS * AUTH_REFRESH_ATTEMPT_TIMEOUT_MILLIS < RAFT_KTOR_REQUEST_TIMEOUT_MILLIS,
            "the worst-case refresh flight must stay strictly under the 30 s caller request budget",
        )
        assertEquals(
            AUTH_REFRESH_MAX_ATTEMPTS * AUTH_REFRESH_ATTEMPT_TIMEOUT_MILLIS,
            AUTH_REFRESH_REPLAY_RETRY_WINDOW_MILLIS,
        )
        assertEquals(399_000L, RAFT_UPLOAD_SCHEDULER_BACKSTOP_MILLIS)
    }

    @Test
    fun slowFirstAttemptWithinReplayWindowStillGetsItsSingleReplayRetry() = runBlocking {
        // #proj-mobile:#650 (Hands c6fbb4bd): a cold TLS handshake taking > 4 s (and up to the
        // 12 s attempt budget) still fits inside AUTH_REFRESH_REPLAY_RETRY_WINDOW_MILLIS so one
        // transport failure gets its single same-token replay instead of failing on attempt 1.
        var now = 5_000_000L
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("cold-access", "cold-refresh"))
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "cold-refresh",
                responses =
                    listOf(
                        AuthApiResult.Failure(code = 0, errorBodyText = """{"error":"network_error"}"""),
                        AuthApiResult.Success(AuthRefreshResponse("cold-new-access", "cold-new-refresh")),
                    ),
                beforeResponse = {
                    if (now == 5_000_000L) now += AUTH_REFRESH_ATTEMPT_TIMEOUT_MILLIS
                },
            )

        val result =
            SharedAuthRefreshCoordinator(sessionStore = store, authApi = api, clockMillis = { now })
                .refreshSession(failedAccessToken = "cold-access", clearOnUnauthorized = false, reason = "proactive_expired", caller = "inbox")

        assertEquals(2, api.refreshCalls)
        assertEquals("cold-new-access", (result as SharedAuthRefreshResult.Success).session.accessToken)
        assertEquals("cold-new-refresh", store.readSession()?.refreshToken)
    }
}
