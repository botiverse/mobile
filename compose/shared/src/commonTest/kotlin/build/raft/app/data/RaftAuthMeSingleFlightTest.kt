package build.raft.app.data

import build.raft.app.network.MultipartFile
import build.raft.app.network.RAFT_AUTH_ME_FOREGROUND_JOIN_WAIT_MILLIS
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send)
        advanceTimeBy(RAFT_AUTH_ME_SUCCESS_REUSE_MILLIS - 1L)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send)
        assertEquals(1, calls)

        flight.execute("GET", "$BASE/auth/me", bearer("b"), send = send)
        assertEquals(2, calls, "a refreshed token is never answered with the old session's user")

        advanceTimeBy(2L)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send)
        assertEquals(3, calls, "past the window the account is read again (foreground return)")

        flight.execute("GET", "https://api-aws-staging.botiverse.dev/api/auth/me", bearer("a"), send = send)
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

        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = read)
        flight.execute("PATCH", "$BASE/auth/me", bearer("a"), send = write)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = read)
        assertEquals(2, reads, "PATCH auth/me (rail order, otter, send key) is read back fresh")

        flight.execute("POST", "$BASE/auth/me/complete-profile", bearer("a"), send = write)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = read)
        assertEquals(3, reads)

        flight.execute("POST", "$BASE/auth/refresh", emptyMap(), send = write)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = read)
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

        val first = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send) }
        val second = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send) }
        runCurrent()
        gate.complete(Unit)
        assertEquals(401, first.await().code)
        assertEquals(401, second.await().code)
        assertEquals(1, calls)

        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send)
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
        val prewarm = launch { flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send) }
        runCurrent()
        val restore = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send) }
        runCurrent()
        prewarm.cancel()
        runCurrent()
        assertEquals(2, calls)
        gate.complete(Unit)
        assertEquals(200, restore.await().code)
    }

    @Test
    fun aHungBackgroundPrewarmDoesNotHoldTheForegroundRestore() = runTest {
        // Review of #6293: the restore that gates Home taps joined a hung prewarm, and so did the
        // gate's +2 s and +5 s retries, so confirmation waited for the transport timeout (30 s+).
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        val hung = CompletableDeferred<RaftHttpExecutorResponse>()
        var calls = 0
        val hungSend: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            hung.await()
        }
        val okSend: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }

        val prewarm = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Background, hungSend) }
        runCurrent()
        val restore = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Foreground, okSend) }
        runCurrent()
        assertEquals(1, calls, "the restore waits on the prewarm first")

        advanceTimeBy(RAFT_AUTH_ME_FOREGROUND_JOIN_WAIT_MILLIS - 1L)
        runCurrent()
        assertFalse(restore.isCompleted, "a prewarm that answers within the bound is still shared")
        advanceTimeBy(2L)
        runCurrent()
        assertTrue(restore.isCompleted, "2 s after it started, not at the prewarm's transport timeout")
        assertEquals(200, restore.await().code)
        assertEquals(2, calls, "after its bound the restore sent its own request")
        assertEquals(1L, flight.outwaitedJoins)

        // The gate's retry and later readers take the restore's answer, not the hung prewarm.
        assertEquals(200, flight.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Foreground, okSend).code)
        assertEquals(200, flight.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Visible, okSend).code)
        assertEquals(2, calls)
        assertTrue(prewarm.isActive, "the prewarm itself is left to its own transport timeout")
        prewarm.cancel()
    }

    @Test
    fun aDeadlineBoundForegroundWaiterOnAHungSenderSendsItsOwn() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        val hung = CompletableDeferred<RaftHttpExecutorResponse>()
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            if (calls == 1) hung.await() else RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }

        // A first Foreground attempt hangs; the gate's retry comes 2 s later with an 8 s deadline.
        val first = async { flight.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Foreground, send) }
        advanceTimeBy(2_000L)
        runCurrent()
        val retry =
            async {
                withTimeoutOrNull(8_000L) {
                    flight.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Foreground, send)
                }
            }
        runCurrent()
        assertEquals(1, calls)
        advanceTimeBy(RAFT_AUTH_ME_FOREGROUND_JOIN_WAIT_MILLIS + 1L)
        runCurrent()
        assertEquals(200, retry.await()?.code, "answered inside its deadline, not after the hung request")
        assertEquals(2, calls)

        // A Visible or Background reader has no deadline of its own and keeps waiting on the flight it joined.
        val hungAgain = CompletableDeferred<RaftHttpExecutorResponse>()
        val other = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        var otherCalls = 0
        val slow: suspend () -> RaftHttpExecutorResponse = {
            otherCalls += 1
            hungAgain.await()
        }
        val a = async { other.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Background, slow) }
        val b = async { other.execute("GET", "$BASE/auth/me", bearer("a"), RaftRequestPriority.Visible, slow) }
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, otherCalls)
        hungAgain.complete(RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null))
        assertEquals(200, a.await().code)
        assertEquals(200, b.await().code)
        first.cancel()
    }

    @Test
    fun anAvatarUploadDropsTheReusedAnswer() = runTest {
        // Review of #6293: `uploadAccountAvatar` (multipart `auth/me/avatar`) bypassed the flight, so
        // for 10 s auth/me showed the old avatar.
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        val executor = HeldExecutor().also { it.release.complete(Unit) }
        val client = client(executor, flight)

        assertEquals(200, client.request(DataRequestPriority.Visible, "auth/me").code)
        assertEquals(200, client.request(DataRequestPriority.Visible, "auth/me").code)
        assertEquals(1, executor.authMeCalls)

        val upload =
            client.uploadAccountAvatar(
                DataRequestPriority.Foreground,
                MultipartFile(name = "avatar", fileName = "a.png", mimeType = "image/png", bytes = byteArrayOf(1, 2, 3)),
            )
        assertEquals(200, upload.code)
        assertEquals(listOf("$BASE/auth/me/avatar"), executor.multipartUrls)

        assertEquals(200, client.request(DataRequestPriority.Visible, "auth/me").code)
        assertEquals(2, executor.authMeCalls, "the new avatar is read back, not the cached account")
    }

    @Test
    fun clearDropsTheReusedAnswer() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send)
        flight.clear() // sign-out, environment switch
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send)
        assertEquals(2, calls)
    }

    @Test
    fun theServerIdDoesNotSplitTheAccountRead() = runTest {
        // The server answers GET auth/me for the account alone (X-Server-Id is not read).
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }
        flight.execute("GET", "$BASE/auth/me", bearer("a") + ("X-Server-Id" to "server-1"), send = send)
        flight.execute("GET", "$BASE/auth/me", bearer("a") + ("X-Server-Id" to "server-2"), send = send)
        flight.execute("GET", "$BASE/auth/me", bearer("a"), send = send)
        assertEquals(1, calls)
    }

    @Test
    fun queriesAndSubPathsAreNotShared() = runTest {
        val flight = RaftAuthMeSingleFlight(nowMillis = { testScheduler.currentTime })
        var calls = 0
        val send: suspend () -> RaftHttpExecutorResponse = {
            calls += 1
            RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }
        repeat(2) { flight.execute("GET", "$BASE/auth/me?fields=all", bearer("a"), send = send) }
        repeat(2) { flight.execute("GET", "$BASE/auth/me/sessions", bearer("a"), send = send) }
        repeat(2) { flight.execute("GET", "$BASE/auth/mentions", bearer("a"), send = send) }
        repeat(2) { flight.execute("GET", "$BASE/oauth/me", bearer("a"), send = send) }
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
        val multipartUrls = mutableListOf<String>()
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
        ): RaftHttpExecutorResponse {
            multipartUrls += url
            return RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }
    }

    private companion object {
        const val BASE = "https://api.raft.build/api"
    }
}
