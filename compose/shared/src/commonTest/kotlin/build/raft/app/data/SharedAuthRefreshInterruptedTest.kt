package build.raft.app.data

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * #proj-mobile:#602: on iOS, 35% of the fast `http_0` foreground syncs had a failed auth/refresh pending
 * (p50 275 s). The refresh POST was retired at the background edge (or its timer ran across the
 * suspension), the flight finished at the return with a status-0 failure, that failure was cached for
 * 5 s, and every request of the return was answered with it without being sent. A refresh interrupted
 * by a visibility edge is dropped in the background and re-issued once on resume.
 */
class SharedAuthRefreshInterruptedTest {
    private class Visibility {
        var generation = 1L
        var foreground = true

        fun edge(toForeground: Boolean) {
            generation += 1L
            foreground = toForeground
        }
    }

    private val retiredDiagnostics = "engine=ktor_darwin status=none kind=CANCELLED rawCode=none detail=lifecycle_retired"
    private val retired =
        AuthApiResult.Failure(code = 0, errorBodyText = "network_request_lifecycle_retired", transportDiagnostics = retiredDiagnostics)

    @Test
    fun aRefreshInterruptedByTheReturnIsReissuedAtOnceWithTheSameAttempt() = runBlocking {
        var now = 10_000_000L
        val visibility = Visibility()
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("resume-access", "resume-refresh"))
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "resume-refresh",
                responses = listOf(retired, AuthApiResult.Success(AuthRefreshResponse("resume-new-access", "resume-new-refresh"))),
                beforeResponse = { call ->
                    if (call == 1) {
                        // Suspended mid-refresh for 275 s, then back: past the 8 s replay window.
                        visibility.edge(toForeground = false)
                        now += 275_000L
                        visibility.edge(toForeground = true)
                    }
                },
            )
        val logs = mutableListOf<String>()
        val coordinator =
            SharedAuthRefreshCoordinator(
                sessionStore = store,
                authApi = api,
                clockMillis = { now },
                criticalLogger = logs::add,
                visibilityGeneration = { visibility.generation },
                processForeground = { visibility.foreground },
            )

        val result =
            coordinator.refreshSession(failedAccessToken = "resume-access", clearOnUnauthorized = false, reason = "proactive_expired", caller = "sync")

        assertEquals("resume-new-access", assertIs<SharedAuthRefreshResult.Success>(result).session.accessToken)
        assertEquals(2, api.refreshCalls)
        assertEquals(1, api.attempts.map { it.attemptId }.distinct().size, "the re-issue replays the same attempt id")
        assertTrue(logs.any { it.startsWith("refresh_attempt_interrupted action=reissue_on_resume") }, logs.toString())
        assertTrue(logs.none { it.contains("reason=replay_window_elapsed") }, logs.toString())
    }

    @Test
    fun theReissueOnResumeStaysWithinTheAttemptCeiling() = runBlocking {
        var now = 11_000_000L
        val visibility = Visibility()
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("ceiling-access", "ceiling-refresh"))
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "ceiling-refresh",
                responses =
                    listOf(
                        retired,
                        AuthApiResult.Failure(
                            code = 0,
                            errorBodyText = "network_error: The network connection was lost.",
                            transportDiagnostics = "engine=ktor_darwin status=none kind=UNKNOWN rawCode=none detail=NSURLErrorDomain_Code=-1005",
                        ),
                    ),
                beforeResponse = { call ->
                    if (call == 1) {
                        visibility.edge(toForeground = false)
                        now += 30_000L
                        visibility.edge(toForeground = true)
                    }
                },
            )
        val coordinator =
            SharedAuthRefreshCoordinator(
                sessionStore = store,
                authApi = api,
                clockMillis = { now },
                visibilityGeneration = { visibility.generation },
                processForeground = { visibility.foreground },
            )

        val result =
            coordinator.refreshSession(failedAccessToken = "ceiling-access", clearOnUnauthorized = false, reason = "http_401", caller = "sync")

        val response = assertIs<SharedAuthRefreshResult.Failure>(result).response
        assertEquals(0, response.code)
        assertEquals(AUTH_REFRESH_MAX_ATTEMPTS, api.refreshCalls)
        // Review of #6658: the re-issued answer keeps why the first attempt got stuck.
        assertEquals(retiredDiagnostics, response.transportDiagnostics)
    }

    @Test
    fun aRefreshInterruptedByLeavingIsDroppedAndTheReturnRefreshesAgain() = runBlocking {
        val now = 12_000_000L
        val visibility = Visibility()
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("leave-access", "leave-refresh"))
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "leave-refresh",
                responses = listOf(retired, AuthApiResult.Success(AuthRefreshResponse("leave-new-access", "leave-new-refresh"))),
                beforeResponse = { call -> if (call == 1) visibility.edge(toForeground = false) },
            )
        val coordinator =
            SharedAuthRefreshCoordinator(
                sessionStore = store,
                authApi = api,
                clockMillis = { now },
                visibilityGeneration = { visibility.generation },
                processForeground = { visibility.foreground },
            )

        val dropped =
            coordinator.refreshSession(failedAccessToken = "leave-access", clearOnUnauthorized = false, reason = "http_401", caller = "bg")
        val droppedResponse = assertIs<SharedAuthRefreshResult.Failure>(dropped).response
        assertEquals(0, droppedResponse.code)
        assertEquals(AUTH_REFRESH_INTERRUPTED_CODE, droppedResponse.contractCode)
        assertEquals(retiredDiagnostics, droppedResponse.transportDiagnostics)
        assertEquals(1, api.refreshCalls, "no second attempt while in the background")
        assertEquals("leave-access", store.readSession()?.accessToken, "an interrupted refresh never touches the session")

        // Back within the 5 s transient window: the dropped attempt was not cached, so the return refreshes.
        visibility.edge(toForeground = true)
        val resumed =
            coordinator.refreshSession(failedAccessToken = "leave-access", clearOnUnauthorized = false, reason = "proactive_expired", caller = "sync")

        assertEquals("leave-new-access", assertIs<SharedAuthRefreshResult.Success>(resumed).session.accessToken)
        assertEquals(2, api.refreshCalls)
    }

    @Test
    fun aTransportFailureFromBeforeTheAppLeftIsNotServedAfterItsReturn() = runBlocking {
        val now = 13_000_000L
        val visibility = Visibility()
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("edge-access", "edge-refresh"))
        val offline = AuthApiResult.Failure(code = 0, errorBodyText = """{"error":"network_error"}""")
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "edge-refresh",
                responses = listOf(offline, offline, AuthApiResult.Success(AuthRefreshResponse("edge-new-access", "edge-new-refresh"))),
            )
        val coordinator =
            SharedAuthRefreshCoordinator(
                sessionStore = store,
                authApi = api,
                clockMillis = { now },
                visibilityGeneration = { visibility.generation },
                processForeground = { visibility.foreground },
            )

        coordinator.refreshSession(failedAccessToken = "edge-access", clearOnUnauthorized = false, reason = "http_401", caller = "a")
        assertEquals(2, api.refreshCalls, "the first attempt and its same-token replay")
        // Same generation: the burst still shares it (#proj-mobile:#507).
        val shared =
            coordinator.refreshSession(failedAccessToken = "edge-access", clearOnUnauthorized = false, reason = "http_401", caller = "b")
        assertIs<SharedAuthRefreshResult.Failure>(shared)
        assertEquals(2, api.refreshCalls)

        visibility.edge(toForeground = false)
        visibility.edge(toForeground = true)
        val resumed =
            coordinator.refreshSession(failedAccessToken = "edge-access", clearOnUnauthorized = false, reason = "proactive_expired", caller = "sync")

        assertEquals("edge-new-access", assertIs<SharedAuthRefreshResult.Success>(resumed).session.accessToken)
        assertEquals(3, api.refreshCalls)
    }

    @Test
    fun aFlightWhoseSameTokenRetryRanAcrossTheReturnIsNotServedAfterIt() = runBlocking {
        // Review of #6658: the first attempt failed with no edge, its same-token retry (no interruption
        // check) failed after the app left and came back. The failure is cached under the generation the
        // flight started in, so the requests of the return refresh again instead of reusing it for 5 s.
        val now = 14_000_000L
        val visibility = Visibility()
        val store = InMemoryRaftAuthSessionStore(authRefreshFixtureSession("span-access", "span-refresh"))
        val offline = AuthApiResult.Failure(code = 0, errorBodyText = """{"error":"network_error"}""")
        val api =
            FakeRefreshAuthApi(
                refreshTokenAssertion = "span-refresh",
                responses = listOf(offline, offline, AuthApiResult.Success(AuthRefreshResponse("span-new-access", "span-new-refresh"))),
                beforeResponse = { call ->
                    if (call == 2) {
                        visibility.edge(toForeground = false)
                        visibility.edge(toForeground = true)
                    }
                },
            )
        val coordinator =
            SharedAuthRefreshCoordinator(
                sessionStore = store,
                authApi = api,
                clockMillis = { now },
                visibilityGeneration = { visibility.generation },
                processForeground = { visibility.foreground },
            )

        val failed =
            coordinator.refreshSession(failedAccessToken = "span-access", clearOnUnauthorized = false, reason = "http_401", caller = "a")
        assertIs<SharedAuthRefreshResult.Failure>(failed)
        assertEquals(2, api.refreshCalls)

        val resumed =
            coordinator.refreshSession(failedAccessToken = "span-access", clearOnUnauthorized = false, reason = "proactive_expired", caller = "sync")

        assertEquals("span-new-access", assertIs<SharedAuthRefreshResult.Success>(resumed).session.accessToken)
        assertEquals(3, api.refreshCalls)
    }
}
