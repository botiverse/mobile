package build.raft.app.core.data.realtime

import build.raft.app.data.AuthApiResult
import build.raft.app.data.AuthLoginResponse
import build.raft.app.data.AuthMobileOAuthLinkCompleteResponse
import build.raft.app.data.AuthMobileOAuthStartResponse
import build.raft.app.data.AuthRefreshResponse
import build.raft.app.data.AuthSocialCompleteResponse
import build.raft.app.data.DataResult
import build.raft.app.data.RaftAuthApi
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.ServerSwitcherOrderPreference
import build.raft.app.data.SharedAuthTokenProvider
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.realtime.RaftKmpRealtimeSocketTransport
import build.raft.app.data.realtime.RaftSocketDowntimeTracker
import build.raft.app.data.realtime.RealtimeConnectionState
import build.raft.app.data.realtime.SessionRealtimeRepository
import build.raft.app.data.realtime.SocketIoRealtimeClient
import build.raft.app.model.ServerId
import build.raft.realtime.socket.RaftWebSocketConnector
import build.raft.realtime.socket.RaftWebSocketFrame
import build.raft.realtime.socket.RaftWebSocketSession
import build.raft.realtime.socket.RaftWebSocketUpgradeRejectedException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android/Desktop host counterpart of web `socketBusyRefusalSession.test.ts`
 * (`botiverse/slock#18100`, `#wg-mobile-sync:#439`):
 *
 * Drives the real [SessionRealtimeRepository] + [SocketIoRealtimeClient] +
 * [RaftKmpRealtimeSocketTransport] against repeated `503 Slock-Reason: server_busy` (`Retry-After:
 * 5`) and `503 Slock-Reason: server_draining` upgrade refusals. Pins that:
 * - JWT refresh (`authApi.refresh`) is NEVER called;
 * - the stored session is NEVER cleared (no sign-out);
 * - downtime is counted from the first refusal without resetting on retries and cleared on connect;
 * - once admitted, the socket connects cleanly with the original session token.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRealtimeServerBusyTest {
    private class ScriptedSession : RaftWebSocketSession {
        private val toClient = Channel<RaftWebSocketFrame>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<RaftWebSocketFrame> = toClient

        override suspend fun send(text: String) = Unit

        override suspend fun sendBinary(bytes: ByteArray) = Unit

        override suspend fun close(code: Int, reason: String) {
            toClient.close()
        }

        fun push(text: String) {
            toClient.trySend(RaftWebSocketFrame.Text(text))
        }
    }

    private class MemorySessionStore(var session: StoredAuthSession?) : RaftAuthSessionStore {
        var clearCalls = 0
            private set

        override suspend fun readSession(): StoredAuthSession? = session

        override suspend fun saveSession(session: StoredAuthSession) {
            this.session = session
        }

        override suspend fun updateTokens(accessToken: String, refreshToken: String) {
            session = session?.copy(accessToken = accessToken, refreshToken = refreshToken)
        }

        override suspend fun updateSelectedServer(serverId: String?, serverSlug: String?) {
            session = session?.copy(selectedServerId = serverId, selectedServerSlug = serverSlug)
        }

        override suspend fun clearSession(reason: String, source: String) {
            clearCalls += 1
            session = null
        }
    }

    private class CountingAuthApi : RaftAuthApi {
        var refreshCalls = 0
            private set
        var logoutCalls = 0
            private set

        override suspend fun login(email: String, password: String): AuthApiResult<AuthLoginResponse> = AuthApiResult.Failure(404)

        override suspend fun completeSocialLogin(provider: String, bodyText: String): AuthApiResult<AuthSocialCompleteResponse> =
            AuthApiResult.Failure(404)

        override suspend fun fetchSocialAuthProviders(platform: String): AuthApiResult<Set<String>> = AuthApiResult.Failure(404)

        override suspend fun startMobileOAuthLink(
            provider: String,
            returnUri: String,
            codeChallenge: String,
            authorization: String,
        ): AuthApiResult<AuthMobileOAuthStartResponse> = AuthApiResult.Failure(404)

        override suspend fun completeMobileOAuthLink(
            provider: String,
            code: String,
            codeVerifier: String,
            authorization: String,
        ): AuthApiResult<AuthMobileOAuthLinkCompleteResponse> = AuthApiResult.Failure(404)

        override suspend fun resendVerification(authorization: String): AuthApiResult<Unit> = AuthApiResult.Failure(404)

        override suspend fun verifyEmail(token: String): AuthApiResult<Unit> = AuthApiResult.Failure(404)

        override suspend fun currentUser(authorization: String): AuthApiResult<StoredAuthUser> = AuthApiResult.Failure(404)

        override suspend fun refresh(refreshToken: String): AuthApiResult<AuthRefreshResponse> {
            refreshCalls += 1
            return AuthApiResult.Success(AuthRefreshResponse("refreshed-access", "refreshed-refresh"))
        }

        override suspend fun logout(refreshToken: String, authorization: String?): AuthApiResult<Unit> {
            logoutCalls += 1
            return AuthApiResult.Success(Unit)
        }

        override suspend fun servers(authorization: String): AuthApiResult<List<StoredAuthServer>> = AuthApiResult.Failure(404)

        override suspend fun serverOrder(authorization: String): AuthApiResult<ServerSwitcherOrderPreference> =
            AuthApiResult.Failure(404)

        override suspend fun createServer(authorization: String, bodyText: String): AuthApiResult<StoredAuthServer> =
            AuthApiResult.Failure(404)
    }

    @Test
    fun serverBusy503RefusalsNeverRefreshJwtNeverSignOutAndReconnectCleanlyWhenAdmitted() = runTest {
        var now = 1_000_000L
        val downtime = RaftSocketDowntimeTracker(nowMillis = { now })
        val refusals =
            mutableListOf<Throwable>(
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_BUSY,
                    retryAfterMillis = 5_000L,
                ),
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_BUSY,
                    retryAfterMillis = 5_000L,
                ),
                RaftWebSocketUpgradeRejectedException(
                    statusCode = 503,
                    slockReason = RaftWebSocketUpgradeRejectedException.SLOCK_REASON_SERVER_DRAINING,
                    retryAfterMillis = 5_000L,
                ),
            )
        val sessions = mutableListOf<ScriptedSession>()
        val transport =
            RaftKmpRealtimeSocketTransport(
                socketUrl = "https://api.raft.build",
                clientKind = "mobile",
                connector =
                    RaftWebSocketConnector { _, _ ->
                        refusals.removeFirstOrNull()?.let { throw it }
                        ScriptedSession().also { sessions += it }
                    },
                parentScope = backgroundScope,
                dispatcherFactory = { StandardTestDispatcher(testScheduler) },
                logger = {},
                downtime = downtime,
            )
        val client =
            SocketIoRealtimeClient(
                transport = transport,
                clockMillis = { now },
                watchdogScheduler = { { } },
                authRefreshRunner = { task -> task() },
            )
        val store =
            MemorySessionStore(
                StoredAuthSession(
                    user = StoredAuthUser(id = "user-1", email = "user@raft.build"),
                    accessToken = "valid-access-token",
                    refreshToken = "valid-refresh-token",
                    selectedServerId = "server-1",
                ),
            )
        val authApi = CountingAuthApi()
        val tokenProvider =
            SharedAuthTokenProvider(
                sessionStore = store,
                authApi = authApi,
                clockMillis = { now },
                logger = {},
                warningLogger = {},
            )
        val repository =
            SessionRealtimeRepository(
                store = store,
                client = client,
                tokenProvider = tokenProvider,
            )

        val connectResult = repository.connect(ServerId("server-1"), lastSeq = 0L)
        assertTrue(connectResult is DataResult.Content)
        runCurrent()

        // First 3 attempts are refused with 503 server_busy / server_draining + Retry-After: 5s.
        // Advance virtual time in 100ms steps until admission on attempt 4.
        var elapsed = 0L
        while (sessions.isEmpty() && elapsed < 30_000L) {
            now += 100L
            elapsed += 100L
            advanceTimeBy(100L)
            runCurrent()
        }
        assertTrue("3 refusals with Retry-After: 5s must back off >= 15s, elapsed=$elapsed", elapsed >= 15_000L)

        // Hard rules: zero token refreshes, zero logouts, session intact, downtime tracked continuously.
        assertEquals("503 server_busy must NEVER trigger JWT refresh", 0, authApi.refreshCalls)
        assertEquals("503 server_busy must NEVER call logout", 0, authApi.logoutCalls)
        assertEquals("503 server_busy must NEVER clear the stored session", 0, store.clearCalls)
        assertNotNull(store.session)
        assertEquals("valid-access-token", store.session?.accessToken)
        assertEquals(elapsed, downtime.downForMillis("server-1"))

        // Attempt 4 is admitted: open + Socket.IO CONNECT clears downtime and marks Connected.
        assertEquals(1, sessions.size)
        val admitted = sessions.single()
        admitted.push("0{\"sid\":\"eio-1\",\"upgrades\":[],\"pingInterval\":60000,\"pingTimeout\":60000,\"maxPayload\":1000000}")
        runCurrent()
        admitted.push("40{\"sid\":\"sio-admitted\"}")
        runCurrent()

        assertEquals(RealtimeConnectionState.Connected, client.state)
        assertNull("reconnecting clears downtime", downtime.downForMillis("server-1"))
        assertEquals(0, authApi.refreshCalls)
        assertEquals(0, store.clearCalls)

        repository.disconnect()
        runCurrent()
    }
}
