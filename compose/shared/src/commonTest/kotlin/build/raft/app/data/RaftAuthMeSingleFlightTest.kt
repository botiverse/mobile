package build.raft.app.data

import build.raft.app.network.MultipartFile
import build.raft.app.network.RAFT_AUTH_ME_SUCCESS_REUSE_MILLIS
import build.raft.app.network.RaftAuthMeSingleFlight
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftWireTransferProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Hands 6134cf15 (artin, 1.33.0, 12-01): a cold start sent `GET auth/me` five times, and the one that
 * gates Home taps (the session restore, on its own auth transport) was the slowest. Every reader of
 * one session now shares one request.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftAuthMeSingleFlightTest {
    @Test
    fun coldStartPrewarmRestoreAndAccountReadersSendOneAuthMe() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        // Production: the app's network client and the auth restore each own an executor.
        val networkExecutor = HeldExecutor()
        val authExecutor = HeldExecutor()
        val client = client(networkExecutor, flight)
        val restoreTransport = SharedRaftAuthTransport(baseUrlProvider = { BASE }, executor = authExecutor, authMeFlight = flight)

        // The order and spacing of artin's 21:50:44 launch: prewarm, restore, then three readers.
        val prewarm =
            async {
                client.requestRawAbsoluteUrl(
                    priority = DataRequestPriority.Background,
                    url = "$BASE/auth/me",
                    headers = mapOf("Authorization" to "Bearer access-token", "X-Server-Id" to "server-1"),
                )
            }
        advanceTimeBy(115L)
        runCurrent()
        val restore = async { restoreTransport.currentUser("Bearer access-token") }
        advanceTimeBy(1_000L)
        runCurrent()
        val railOrder = async { client.request(DataRequestPriority.Visible, "auth/me") }
        runCurrent()

        assertEquals(1, networkExecutor.authMeCalls + authExecutor.authMeCalls, "one request on the wire while it is pending")
        networkExecutor.release.complete(Unit)
        authExecutor.release.complete(Unit)
        assertEquals(200, prewarm.await().code)
        assertEquals(200, restore.await().code, "the restore takes the prewarm's answer instead of a cold request")
        assertEquals(200, railOrder.await().code)

        // The other readers land within the next few seconds and reuse the answer.
        advanceTimeBy(1_000L)
        assertEquals(200, client.request(DataRequestPriority.Visible, "auth/me").code)
        advanceTimeBy(1_000L)
        assertEquals(200, client.request(DataRequestPriority.Background, "auth/me").code)

        assertEquals(1, networkExecutor.authMeCalls + authExecutor.authMeCalls, "before: 5 auth/me at cold start")
        assertEquals(1L, flight.sent)
        assertEquals(4L, flight.shared)
    }

    @Test
    fun aSuccessIsReusedOnlyInsideTheWindowAndOnlyForTheSameToken() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            RaftHttpExecutorResponse(code = 200, bodyText = """{"id":"user-1"}""", errorBodyText = null)
        }

        flight.execute("GET", "$BASE/auth/me", bearer("a"), send)
        advanceTimeBy(RAFT_AUTH_ME_SUCCESS_REUSE_MILLIS - 1L)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send)
        assertEquals(1, calls)

        flight.execute("GET", "$BASE/auth/me", bearer("b"), send)
        assertEquals(2, calls, "a refreshed token is never answered with the old session's user")

        advanceTimeBy(2L)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send)
        assertEquals(3, calls, "past the window the account is read again (foreground return)")

        flight.execute("GET", "https://api-aws-staging.botiverse.dev/api/auth/me", bearer("a"), send)
        assertEquals(4, calls, "another environment is its own request")
    }

    @Test
    fun aWriteToTheAccountDropsTheReusedAnswer() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        var reads = 0
        val read: suspend () -> RaftHttpExecutorResponse = {
            reads += 1
            RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }
        val write: suspend () -> RaftHttpExecutorResponse = { RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null) }

        flight.execute("GET", "$BASE/auth/me", bearer("a"), read)
        flight.execute("PATCH", "$BASE/auth/me", bearer("a"), write)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), read)
        assertEquals(2, reads, "PATCH auth/me (rail order, otter, send key) is read back fresh")

        flight.execute("PUT", "$BASE/auth/me/avatar-recipe", bearer("a"), write)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), read)
        assertEquals(3, reads)

        flight.execute("POST", "$BASE/auth/refresh", emptyMap(), write)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), read)
        assertEquals(3, reads, "other routes do not touch it")
    }

    @Test
    fun aFailureIsSharedWhilePendingButNeverReused() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            gate.await()
            RaftHttpExecutorResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
        }

        val first = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), send) }
        val second = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), send) }
        runCurrent()
        gate.complete(Unit)
        assertEquals(401, first.await().code)
        assertEquals(401, second.await().code)
        assertEquals(1, calls)

        flight.execute("GET", "$BASE/auth/me", bearer("a"), send)
        assertEquals(2, calls, "a 401 or a network error is asked again, not replayed")
    }

    @Test
    fun aCancelledSenderLeavesTheWaiterToSendItself() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            gate.await()
            RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }

        // The prewarm is cancelled when the app goes to the background; the restore must not inherit it.
        val prewarm = launch { flight.execute("GET", "$BASE/auth/me", bearer("a"), send) }
        runCurrent()
        val restore = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), send) }
        runCurrent()
        prewarm.cancel()
        runCurrent()
        assertEquals(2, calls)
        gate.complete(Unit)
        assertEquals(200, restore.await().code)
    }

    @Test
    fun queriesAndSubPathsAreNotShared() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }
        repeat(2) { flight.execute("GET", "$BASE/auth/me?fields=all", bearer("a"), send) }
        repeat(2) { flight.execute("GET", "$BASE/auth/me/sessions", bearer("a"), send) }
        repeat(2) { flight.execute("GET", "$BASE/auth/mentions", bearer("a"), send) }
        repeat(2) { flight.execute("GET", "$BASE/oauth/me", bearer("a"), send) }
        assertEquals(8, calls)
    }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun TestScope.client(executor: RaftHttpExecutor, flight: RaftAuthMeSingleFlight): SharedRaftNetworkClient =
        SharedRaftNetworkClient(
            sessionStore =
                InMemoryRaftAuthSessionStore(
                    StoredAuthSession(
                        user = StoredAuthUser(id = "user-1", email = "user@raft.build"),
                        accessToken = "access-token",
                        refreshToken = "refresh-token",
                        selectedServerId = "server-1",
                        servers = listOf(StoredAuthServer(id = "server-1", name = "Raft")),
                    )
                ),
            baseUrlProvider = { BASE },
            executor = executor,
            inFlightGets = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime }),
            authMeFlight = flight,
        )

    /** Holds every request until [release]; counts the `auth/me` reads that reached the wire. */
    private class HeldExecutor : RaftHttpExecutor {
        var authMeCalls = 0
        val release = CompletableDeferred<Unit>()

        override suspend fun execute(
            priority: RaftRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?,
            jsonBody: Boolean
        ): RaftHttpExecutorResponse {
            if (method == "GET" && url.substringBefore('?').endsWith("/auth/me")) authMeCalls += 1
            release.await()
            return RaftHttpExecutorResponse(
                code = 200,
                bodyText = """{"id":"user-1","email":"user@raft.build","name":"artin"}""",
                errorBodyText = null,
            )
        }

        override suspend fun executeMultipart(
            priority: RaftRequestPriority,
            url: String,
            fields: Map<String, String>,
            files: List<MultipartFile>,
            headers: Map<String, String>,
            onUploadProgress: ((RaftWireTransferProgress) -> Unit)?
        ): RaftHttpExecutorResponse = error("unused")
    }

    private companion object {
        const val BASE = "https://api.raft.build/api"
    }
}
