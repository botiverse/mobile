package build.raft.app.data

import build.raft.app.model.ServerId
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RaftNetworkAuthMiddlewareTest {
    @Test
    fun expectedAuthorityMismatchRejectsBeforeNetworkBlock() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = "access-b", refreshToken = "refresh-b"))
        val middleware = RaftNetworkAuthMiddleware(store, FakeAuthApi(refreshResult = null))
        var calls = 0

        val response =
            middleware.request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority =
                    RaftExpectedAuthBinding(
                        accountId = "user-1",
                        accessToken = "access-a",
                        refreshToken = "refresh-a",
                        serverId = "server-1"
                    )
            ) {
                calls += 1
                HomeNetworkResponse(code = 200, bodyText = "{}")
            }

        assertEquals(409, response.code)
        assertEquals(0, calls)
        assertEquals(true, response.errorBodyText?.contains("auth_authority_changed"))
    }

    @Test
    fun expectedAuthorityNeverRetriesOldMutationAfterTokenRefresh() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = "access-a", refreshToken = "refresh-a"))
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(
                    refreshTokenAssertion = "refresh-a",
                    refreshResult = AuthApiResult.Success(AuthRefreshResponse("access-a-prime", "refresh-a-prime"))
                )
            )
        var calls = 0

        val response =
            middleware.request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority =
                    RaftExpectedAuthBinding(
                        accountId = "user-1",
                        accessToken = "access-a",
                        refreshToken = "refresh-a",
                        serverId = "server-1"
                    )
            ) {
                calls += 1
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(409, response.code)
        assertEquals(1, calls)
        assertEquals("access-a-prime", store.readSession()?.accessToken)
        assertEquals("refresh-a-prime", store.readSession()?.refreshToken)
        assertEquals(true, response.errorBodyText?.contains("auth_authority_changed"))
    }

    @Test
    fun expectedAuthorityDropsSuccessfulResponseWhenAccountChangesDuringTransport() = runBlocking {
        val original = sampleSession(accessToken = "access-a", refreshToken = "refresh-a")
        val store = InMemoryRaftAuthSessionStore(original)
        val middleware = RaftNetworkAuthMiddleware(store, FakeAuthApi(refreshResult = null))

        val response =
            middleware.request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority = original.expectedBinding(),
            ) {
                store.saveSession(
                    original.copy(user = StoredAuthUser(id = "user-2", email = "other@raft.build"))
                )
                HomeNetworkResponse(code = 200, bodyText = "{}")
            }

        assertEquals(409, response.code)
        assertEquals(true, response.errorBodyText?.contains("auth_authority_changed"))
    }

    @Test
    fun expectedAuthorityKeepsSuccessfulResponseWhenTokensRotateDuringTransport() = runBlocking {
        val original = sampleSession(accessToken = "access-a", refreshToken = "refresh-a")
        val store = InMemoryRaftAuthSessionStore(original)
        val middleware = RaftNetworkAuthMiddleware(store, FakeAuthApi(refreshResult = null))

        val response =
            middleware.request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority = original.expectedBinding(),
            ) {
                store.saveSession(
                    original.copy(accessToken = "rotated-access", refreshToken = "rotated-refresh")
                )
                HomeNetworkResponse(code = 200, bodyText = "{}")
            }

        assertEquals(200, response.code)
        assertEquals("{}", response.bodyText)
    }

    @Test
    fun retriesRequestWithRefreshedTokenAfterUnauthorized() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(sampleSession())
        val api = FakeAuthApi(refreshResult = AuthApiResult.Success(AuthRefreshResponse("fresh-access", "fresh-refresh")))
        val sent = mutableListOf<RaftAuthenticatedRequestContext>()
        val middleware = RaftNetworkAuthMiddleware(store, api)

        val response =
            middleware.request(serverIdOverride = ServerId("server-2")) { auth ->
                sent += auth
                if (sent.size == 1) {
                    HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
                } else {
                    HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                }
            }

        assertEquals(200, response.code)
        assertEquals(2, sent.size)
        assertEquals("Bearer expired-access", sent[0].authorization)
        assertEquals("server-2", sent[0].serverId)
        assertEquals("Bearer fresh-access", sent[1].authorization)
        assertEquals("server-2", sent[1].serverId)
        assertEquals("fresh-access", store.readSession()?.accessToken)
        assertEquals("fresh-refresh", store.readSession()?.refreshToken)
    }

    @Test
    fun reportsTerminalAuthLossWhenRefreshTokenIsUnauthorized() = runBlocking {
        val store =
            InMemoryRaftAuthSessionStore(
                sampleSession(accessToken = "preserve-access", refreshToken = "preserve-refresh")
            )
        val reported = mutableListOf<Pair<String, String>>()
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(
                    refreshTokenAssertion = "preserve-refresh",
                    refreshResult =
                        AuthApiResult.Failure(
                            code = 401,
                            errorBodyText = """{"error":"expiredToken"}"""
                        )
                ),
                terminalAuthLossReporter = { session, caller ->
                    reported += session.accessToken to caller
                }
            )

        val response =
            middleware.request(caller = "test_terminal_auth_loss") {
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(401, response.code)
        assertEquals("preserve-access", store.readSession()?.accessToken)
        assertEquals("preserve-refresh", store.readSession()?.refreshToken)
        assertEquals(listOf("preserve-access" to "test_terminal_auth_loss"), reported)
    }

    @Test
    fun preservesTransientRefreshFailureInsteadOfReclassifyingItAsAuthLoss() = runBlocking {
        val originalSession = sampleSession()
        val store = InMemoryRaftAuthSessionStore(originalSession)
        val reported = mutableListOf<String>()
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(
                    refreshResult =
                        AuthApiResult.Failure(
                            code = 503,
                            errorBodyText = """{"error":"temporarily_unavailable"}"""
                        )
                ),
                terminalAuthLossReporter = { _, caller -> reported += caller }
            )

        val response =
            middleware.request(caller = "test_transient_refresh") {
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(503, response.code)
        assertEquals("""{"error":"temporarily_unavailable"}""", response.errorBodyText)
        assertEquals(originalSession.accessToken, store.readSession()?.accessToken)
        assertEquals(originalSession.refreshToken, store.readSession()?.refreshToken)
        assertEquals(emptyList(), reported)
    }

    @Test
    fun preservesSessionAndDoesNotReportAuthLossWhenRefreshReturns403() = runBlocking {
        val originalSession = sampleSession(accessToken = "keep-access", refreshToken = "keep-refresh")
        val store = InMemoryRaftAuthSessionStore(originalSession)
        val reported = mutableListOf<String>()
        val forbiddenBody = """{"error":"Account access is restricted.","code":"account_restricted"}"""
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(
                    refreshTokenAssertion = "keep-refresh",
                    refreshResult =
                        AuthApiResult.Failure(
                            code = 403,
                            errorBodyText = forbiddenBody
                        )
                ),
                terminalAuthLossReporter = { _, caller -> reported += caller }
            )

        val response =
            middleware.request(caller = "test_forbidden_refresh") {
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(403, response.code)
        assertEquals(forbiddenBody, response.errorBodyText)
        assertEquals("keep-access", store.readSession()?.accessToken)
        assertEquals("keep-refresh", store.readSession()?.refreshToken)
        assertEquals(emptyList(), reported)
    }

    @Test
    fun terminalAuthLossEntersFunnelAndClearsUnauthenticatedSession() = runBlocking {
        val store =
            InMemoryRaftAuthSessionStore(
                sampleSession(accessToken = "funnel-access", refreshToken = "funnel-refresh")
            )
        val decisions = mutableListOf<AuthLossDecision>()
        val funnel =
            SharedAuthLossFunnel(
                restoreSession = { SharedAuthResult.Unauthenticated },
                clearSessionIfMatches = { session, reason, source ->
                    store.clearSessionIfMatchesOutcome(
                        expectedAccountId = session.user.id,
                        expectedAccessToken = session.accessToken,
                        expectedRefreshToken = session.refreshToken,
                        reason = reason,
                        source = source,
                    )
                },
                scope = this
            )
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(
                    refreshTokenAssertion = "funnel-refresh",
                    refreshResult =
                        AuthApiResult.Failure(
                            code = 401,
                            errorBodyText = """{"error":"invalid refresh"}"""
                        )
                ),
                terminalAuthLossReporter = { session, caller ->
                    decisions +=
                        funnel.report(
                            AuthLossSignal(
                                source = caller,
                                tokenFingerprint = session.accessToken.authLossTokenFingerprint(),
                                capturedSession = session,
                            )
                        ).await()
                }
            )

        val response =
            middleware.request(caller = "test_funnel") {
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(401, response.code)
        assertEquals(null, store.readSession())
        assertEquals(
            listOf<AuthLossDecision>(AuthLossDecision.AuthRequired("restore_unauthenticated")),
            decisions
        )
    }

    @Test
    fun terminalAuthLossPreservesSessionRotatedBeforeFunnelResolution() = runBlocking {
        val store =
            InMemoryRaftAuthSessionStore(
                sampleSession(accessToken = "old-rotated-access", refreshToken = "old-rotated-refresh")
            )
        val rotated = sampleSession(accessToken = "rotated-access", refreshToken = "rotated-refresh")
        val decisions = mutableListOf<AuthLossDecision>()
        val funnel =
            SharedAuthLossFunnel(
                restoreSession = {
                    store.readSession()
                        ?.let { SharedAuthResult.Success(it) }
                        ?: SharedAuthResult.Unauthenticated
                },
                clearSessionIfMatches = { session, reason, source ->
                    store.clearSessionIfMatchesOutcome(
                        expectedAccountId = session.user.id,
                        expectedAccessToken = session.accessToken,
                        expectedRefreshToken = session.refreshToken,
                        reason = reason,
                        source = source,
                    )
                },
                scope = this
            )
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(
                    refreshTokenAssertion = "old-rotated-refresh",
                    refreshResult =
                        AuthApiResult.Failure(
                            code = 401,
                            errorBodyText = """{"error":"invalid refresh"}"""
                        )
                ),
                terminalAuthLossReporter = { session, caller ->
                    store.saveSession(rotated)
                    decisions +=
                        funnel.report(
                            AuthLossSignal(
                                source = caller,
                                tokenFingerprint = session.accessToken.authLossTokenFingerprint(),
                                capturedSession = session,
                            )
                        ).await()
                }
            )

        val response =
            middleware.request(caller = "test_rotated_session") {
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(401, response.code)
        assertEquals("rotated-access", store.readSession()?.accessToken)
        assertEquals(
            listOf<AuthLossDecision>(AuthLossDecision.SessionPreserved("restore_success")),
            decisions
        )
    }

    @Test
    fun retryStillUnauthorizedReportsRefreshedSessionToAuthLossFunnel() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(sampleSession())
        val reported = mutableListOf<Pair<String, String>>()
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(refreshResult = AuthApiResult.Success(AuthRefreshResponse("fresh-access", "fresh-refresh"))),
                terminalAuthLossReporter = { session, caller ->
                    reported += session.accessToken to caller
                },
            )
        var calls = 0

        val response =
            middleware.request {
                calls += 1
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(401, response.code)
        assertEquals(2, calls)
        assertEquals("fresh-access", store.readSession()?.accessToken)
        assertEquals("fresh-refresh", store.readSession()?.refreshToken)
        assertEquals(listOf("fresh-access" to "shared_network"), reported)
    }

    @Test
    fun treatsExpiredTokenBodyAsRefreshableEvenWhenStatusIsNot401() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(sampleSession())
        val middleware =
            RaftNetworkAuthMiddleware(
                store,
                FakeAuthApi(refreshResult = AuthApiResult.Success(AuthRefreshResponse("fresh-access", "fresh-refresh")))
            )
        var calls = 0

        val response =
            middleware.request { _ ->
                calls += 1
                if (calls == 1) {
                    HomeNetworkResponse(code = 400, bodyText = null, errorBodyText = """{"message":"jwt expired"}""")
                } else {
                    HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                }
            }

        assertEquals(200, response.code)
        assertEquals(2, calls)
        assertEquals("fresh-access", store.readSession()?.accessToken)
    }

    @Test
    fun retriesWithNewerSessionWhenAnotherCallerAlreadyRefreshed() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(sampleSession())
        val middleware = RaftNetworkAuthMiddleware(store, FakeAuthApi(refreshResult = null))
        val sent = mutableListOf<RaftAuthenticatedRequestContext>()

        val response =
            middleware.request { auth ->
                sent += auth
                if (sent.size == 1) {
                    store.saveSession(sampleSession(accessToken = "fresh-access", refreshToken = "fresh-refresh"))
                    HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
                } else {
                    HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                }
            }

        assertEquals(200, response.code)
        assertEquals("expired-access", sent[0].accessToken)
        assertEquals("fresh-access", sent[1].accessToken)
        assertEquals("fresh-access", store.readSession()?.accessToken)
    }

    @Test
    fun keepsInitialServerIdAcross401RefreshRetryWhenCurrentServerSwitches() = runBlocking {
        val initial = multiServerSession(selectedServerId = "server-1")
        val store = InMemoryRaftAuthSessionStore(initial)
        val api =
            FakeAuthApi(
                refreshResult = AuthApiResult.Success(AuthRefreshResponse("fresh-access", "fresh-refresh")),
                beforeRefresh = {
                    store.updateSelectedServer(serverId = "server-2", serverSlug = "other")
                },
            )
        val sent = mutableListOf<RaftAuthenticatedRequestContext>()
        val middleware = RaftNetworkAuthMiddleware(store, api)

        val response =
            middleware.request { auth ->
                sent += auth
                if (sent.size == 1) {
                    HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
                } else {
                    HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                }
            }

        assertEquals(200, response.code)
        assertEquals(2, sent.size)
        assertEquals("server-1", sent[0].serverId)
        assertEquals("Bearer expired-access", sent[0].authorization)
        assertEquals("server-1", sent[1].serverId)
        assertEquals("Bearer fresh-access", sent[1].authorization)
        assertEquals("server-2", store.readSession()?.currentServerId)
    }

    @Test
    fun keepsCapturedServerScopeAcrossServerSwitchBeforeFirstAttemptAnd401Refresh() = runBlocking {
        val switched = multiServerSession(selectedServerId = "server-2")
        val store = InMemoryRaftAuthSessionStore(switched)
        val api =
            FakeAuthApi(
                refreshResult = AuthApiResult.Success(AuthRefreshResponse("fresh-access", "fresh-refresh")),
            )
        val sent = mutableListOf<RaftAuthenticatedRequestContext>()
        val middleware = RaftNetworkAuthMiddleware(store, api)

        val response =
            middleware.request(
                capturedServerScope = RaftCapturedServerScope(accountId = "user-1", serverId = ServerId("server-1")),
            ) { auth ->
                sent += auth
                if (sent.size == 1) {
                    HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
                } else {
                    HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                }
            }

        assertEquals(200, response.code)
        assertEquals(listOf("server-1", "server-1"), sent.map { it.serverId })
        assertEquals("Bearer fresh-access", sent[1].authorization)
        assertEquals("server-2", store.readSession()?.currentServerId)
    }

    @Test
    fun rejectsCapturedServerScopeWhenAccountSwitchesBeforeFirstAttempt() = runBlocking {
        val otherAccount =
            multiServerSession(selectedServerId = "server-2").copy(
                user = StoredAuthUser(id = "user-2", email = "other@slock.ai"),
            )
        val store = InMemoryRaftAuthSessionStore(otherAccount)
        val middleware = RaftNetworkAuthMiddleware(store, FakeAuthApi(refreshResult = null))
        var calls = 0

        val response =
            middleware.request(
                capturedServerScope = RaftCapturedServerScope(accountId = "user-1", serverId = ServerId("server-1")),
            ) {
                calls += 1
                HomeNetworkResponse(code = 200, bodyText = "{}")
            }

        assertEquals(409, response.code)
        assertEquals(0, calls)
        assertEquals(true, response.errorBodyText?.contains("auth_authority_changed"))
    }

    @Test
    fun rejects401RefreshRetryWhenAccountSwitchesMidFlight() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(multiServerSession(selectedServerId = "server-1"))
        val middleware = RaftNetworkAuthMiddleware(store, FakeAuthApi(refreshResult = null))
        var calls = 0

        val response =
            middleware.request {
                calls += 1
                store.saveSession(
                    multiServerSession(
                        accessToken = "user2-access",
                        refreshToken = "user2-refresh",
                        selectedServerId = "server-2",
                    ).copy(user = StoredAuthUser(id = "user-2", email = "other@slock.ai"))
                )
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(409, response.code)
        assertEquals(1, calls)
        assertEquals(true, response.errorBodyText?.contains("auth_authority_changed"))
    }

    @Test
    fun expectedAuthorityStillRejectsServerSwitchDuring401Refresh() = runBlocking {
        val initial = multiServerSession(selectedServerId = "server-1")
        val store = InMemoryRaftAuthSessionStore(initial)
        val api =
            FakeAuthApi(
                refreshResult = AuthApiResult.Success(AuthRefreshResponse("fresh-access", "fresh-refresh")),
                beforeRefresh = {
                    store.updateSelectedServer(serverId = "server-2", serverSlug = "other")
                },
            )
        val middleware = RaftNetworkAuthMiddleware(store, api)
        var calls = 0

        val response =
            middleware.request(
                expectedAuthority = initial.expectedBinding(),
                capturedServerScope = RaftCapturedServerScope(accountId = "user-1", serverId = ServerId("server-1")),
            ) {
                calls += 1
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(409, response.code)
        assertEquals(1, calls)
        assertEquals("fresh-access", store.readSession()?.accessToken)
        assertEquals("server-2", store.readSession()?.currentServerId)
        assertEquals(true, response.errorBodyText?.contains("auth_authority_changed"))
    }

    @Test
    fun explicitBlankServerIdOverrideFailsClosedEvenWithCapturedServerScope() = runBlocking {
        val store = InMemoryRaftAuthSessionStore(multiServerSession(selectedServerId = "server-1"))
        val middleware = RaftNetworkAuthMiddleware(store, FakeAuthApi(refreshResult = null))
        var calls = 0

        val response =
            middleware.request(
                serverIdOverride = ServerId(""),
                capturedServerScope = RaftCapturedServerScope(accountId = "user-1", serverId = ServerId("server-1")),
            ) {
                calls += 1
                HomeNetworkResponse(code = 200, bodyText = "{}")
            }

        assertEquals(401, response.code)
        assertEquals(0, calls)
        assertEquals(true, response.errorBodyText?.contains("session_expired"))
    }

    private class FakeAuthApi(
        private val refreshResult: AuthApiResult<AuthRefreshResponse>?,
        private val refreshTokenAssertion: String = "refresh-token",
        private val beforeRefresh: suspend () -> Unit = {},
    ) : RaftAuthApi {
        override suspend fun login(email: String, password: String): AuthApiResult<AuthLoginResponse> =
            error("not used")

        override suspend fun completeSocialLogin(
            provider: String,
            bodyText: String
        ): AuthApiResult<AuthSocialCompleteResponse> =
            error("not used")

        override suspend fun fetchSocialAuthProviders(platform: String): AuthApiResult<Set<String>> =
            error("not used")

        override suspend fun startMobileOAuthLink(
            provider: String,
            returnUri: String,
            codeChallenge: String,
            authorization: String
        ): AuthApiResult<AuthMobileOAuthStartResponse> =
            error("not used")

        override suspend fun completeMobileOAuthLink(
            provider: String,
            code: String,
            codeVerifier: String,
            authorization: String
        ): AuthApiResult<AuthMobileOAuthLinkCompleteResponse> =
            error("not used")

        override suspend fun resendVerification(authorization: String): AuthApiResult<Unit> =
            error("not used")

        override suspend fun verifyEmail(token: String): AuthApiResult<Unit> =
            error("not used")

        override suspend fun currentUser(authorization: String): AuthApiResult<StoredAuthUser> =
            error("not used")

        override suspend fun refresh(refreshToken: String): AuthApiResult<AuthRefreshResponse> {
            assertEquals(refreshTokenAssertion, refreshToken)
            beforeRefresh()
            return refreshResult ?: error("refresh should not be called")
        }

        override suspend fun logout(refreshToken: String, authorization: String?): AuthApiResult<Unit> =
            error("not used")

        override suspend fun servers(authorization: String): AuthApiResult<List<StoredAuthServer>> =
            error("not used")

        override suspend fun serverOrder(authorization: String): AuthApiResult<ServerSwitcherOrderPreference> =
            error("not used")

        override suspend fun createServer(authorization: String, bodyText: String): AuthApiResult<StoredAuthServer> =
            error("not used")
    }

    private fun sampleSession(
        accessToken: String = "expired-access",
        refreshToken: String = "refresh-token"
    ): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "artin@slock.ai"),
            accessToken = accessToken,
            refreshToken = refreshToken,
            selectedServerId = "server-1",
            selectedServerSlug = "slock",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Slock", slug = "slock"))
        )

    private fun multiServerSession(
        accessToken: String = "expired-access",
        refreshToken: String = "refresh-token",
        selectedServerId: String = "server-1",
    ): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "artin@slock.ai"),
            accessToken = accessToken,
            refreshToken = refreshToken,
            selectedServerId = selectedServerId,
            selectedServerSlug = if (selectedServerId == "server-1") "slock" else "other",
            servers =
                listOf(
                    StoredAuthServer(id = "server-1", name = "Slock", slug = "slock"),
                    StoredAuthServer(id = "server-2", name = "Other", slug = "other"),
                ),
        )

    @Test
    fun proactivelyRefreshesExpiredJwtOnceAcrossConcurrentCallersAvoiding401Burst() = runBlocking {
        val nowMs = 1_800_000_000_000L
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)
        val freshJwt = testJwt(iatSec = nowMs / 1_000L, expSec = (nowMs / 1_000L) + 900L)
        val clock = RaftAccessTokenClock()
        clock.learnFromFreshToken(expiredJwt, nowMs - 1_200_000L)
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-1"))
        var refreshCalls = 0
        val api =
            FakeAuthApi(
                refreshTokenAssertion = "refresh-1",
                refreshResult = AuthApiResult.Success(AuthRefreshResponse(freshJwt, "refresh-2")),
                beforeRefresh = {
                    refreshCalls += 1
                    delay(20)
                },
            )
        val middleware =
            RaftNetworkAuthMiddleware(
                sessionStore = store,
                authApi = api,
                accessTokenClock = clock,
                nowMillis = { nowMs },
            )
        val seenHeaders = mutableListOf<String>()
        val responses =
            (1..6)
                .map {
                    async {
                        middleware.request(serverIdOverride = ServerId("server-1")) { auth ->
                            seenHeaders += auth.authorization
                            HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                        }
                    }
                }
                .awaitAll()

        assertEquals(1, refreshCalls)
        assertEquals(6, responses.size)
        assertEquals(List(6) { 200 }, responses.map { it.code })
        assertEquals(List(6) { "Bearer $freshJwt" }, seenHeaders)
    }

    @Test
    fun proactiveRefreshSkipsBoundExpectedAuthorityRequests() = runBlocking {
        val nowMs = 1_800_000_000_000L
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)
        val freshJwt = testJwt(iatSec = nowMs / 1_000L, expSec = (nowMs / 1_000L) + 900L)
        val clock = RaftAccessTokenClock()
        clock.learnFromFreshToken(expiredJwt, nowMs - 1_200_000L)
        val session = sampleSession(accessToken = expiredJwt, refreshToken = "refresh-1")
        val store = InMemoryRaftAuthSessionStore(session)
        var refreshCalls = 0
        val middleware =
            RaftNetworkAuthMiddleware(
                sessionStore = store,
                authApi =
                    FakeAuthApi(
                        refreshTokenAssertion = "refresh-1",
                        refreshResult = AuthApiResult.Success(AuthRefreshResponse(freshJwt, "refresh-2")),
                        beforeRefresh = { refreshCalls += 1 },
                    ),
                accessTokenClock = clock,
                nowMillis = { nowMs },
            )
        var blockCalls = 0
        val response =
            middleware.request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority = session.expectedBinding(),
            ) {
                blockCalls += 1
                HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
            }

        assertEquals(409, response.code)
        assertEquals(1, blockCalls)
        assertEquals(1, refreshCalls)
    }

    @Test
    fun failedProactiveRefreshOfAProvenExpiredTokenAnswersWithoutSendingAndSaysSo() = runBlocking {
        // #proj-mobile:#602: the answer is a status-less response for a request that never left the
        // device; its diagnostics say so, so sync/changes can tell it from a transport http_0.
        val nowMs = 1_800_000_000_000L
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)
        val clock = RaftAccessTokenClock()
        clock.learnFromFreshToken(expiredJwt, nowMs - 1_200_000L)
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-1"))
        val middleware =
            RaftNetworkAuthMiddleware(
                sessionStore = store,
                authApi =
                    FakeAuthApi(
                        refreshTokenAssertion = "refresh-1",
                        refreshResult =
                            AuthApiResult.Failure(
                                code = 0,
                                errorBodyText = "network_timeout",
                                contractCode = "replay window=elapsed",
                                transportDiagnostics = "engine=ktor_darwin status=none kind=TIMEOUT rawCode=none detail=timeout reusedConnection=true",
                            ),
                    ),
                accessTokenClock = clock,
                nowMillis = { nowMs },
            )
        var blockCalls = 0
        val response =
            middleware.request(serverIdOverride = ServerId("server-1")) {
                blockCalls += 1
                HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
            }

        assertEquals(0, response.code)
        assertEquals(0, blockCalls)
        val diagnostics = assertNotNull(response.transportDiagnostics)
        assertTrue(diagnostics.startsWith(AUTH_REFRESH_FAILED_ENGINE_TOKEN), diagnostics)
        assertTrue(diagnostics.contains("detail=$AUTH_REFRESH_FAILED_DETAIL_PROACTIVE"), diagnostics)
        assertTrue(diagnostics.contains("$AUTH_REFRESH_FAILURE_KEY=timeout"), diagnostics)
        assertTrue(diagnostics.contains("reusedConnection=true"), diagnostics)
        // The contract code is one token: no space or `=` can split the diagnostics.
        assertTrue(diagnostics.endsWith("refreshContract=replay_window_elapsed"), diagnostics)

        val fetch = assertIs<RaftSyncChangesFetch.Failed>(syncChangesFetchOf(response))
        assertEquals(SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED, fetch.code)
        assertEquals("timeout", fetch.transport?.kind)
        assertEquals(SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED, fetch.transport?.notSentReason)
    }

    @Test
    fun aFailedRefreshsOwnTransportFactsNameItsFailureOverTheCoordinatorsTimeoutBody() = runBlocking {
        val nowMs = 1_800_000_000_000L
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)
        val clock = RaftAccessTokenClock()
        clock.learnFromFreshToken(expiredJwt, nowMs - 1_200_000L)
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = expiredJwt, refreshToken = "refresh-reset"))
        val middleware =
            RaftNetworkAuthMiddleware(
                sessionStore = store,
                authApi =
                    FakeAuthApi(
                        refreshTokenAssertion = "refresh-reset",
                        refreshResult =
                            AuthApiResult.Failure(
                                code = 0,
                                errorBodyText = """{"error":"network_timeout","message":"refresh result is ambiguous"}""",
                                contractCode = "refresh_replay_window_elapsed",
                                transportDiagnostics = "engine=ktor_darwin status=none kind=UNKNOWN rawCode=none detail=reason=DarwinHttpRequestException_detail=Error_Domain=NSURLErrorDomain_Code=-1005 reusedConnection=true",
                            ),
                    ),
                accessTokenClock = clock,
                nowMillis = { nowMs },
            )

        val response = middleware.request(serverIdOverride = ServerId("server-1")) { error("never sent") }

        val diagnostics = assertNotNull(response.transportDiagnostics)
        assertTrue(diagnostics.contains("$AUTH_REFRESH_FAILURE_KEY=reset"), diagnostics)
        assertTrue(diagnostics.contains("reusedConnection=true"), diagnostics)
        assertTrue(diagnostics.endsWith("refreshContract=refresh_replay_window_elapsed"), diagnostics)
    }

    @Test
    fun proactiveRefreshFailureOnUncalibratedClockFallsThroughOnceWithoutLooping() = runBlocking {
        val nowMs = 1_800_000_000_000L
        val skewedJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)
        val uncalibratedClock = RaftAccessTokenClock()
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = skewedJwt, refreshToken = "refresh-1"))
        var refreshCalls = 0
        val middleware =
            RaftNetworkAuthMiddleware(
                sessionStore = store,
                authApi =
                    FakeAuthApi(
                        refreshTokenAssertion = "refresh-1",
                        refreshResult = AuthApiResult.Failure(code = 503, errorBodyText = "unavailable"),
                        beforeRefresh = { refreshCalls += 1 },
                    ),
                accessTokenClock = uncalibratedClock,
                nowMillis = { nowMs },
            )
        var blockCalls = 0
        val first =
            middleware.request(serverIdOverride = ServerId("server-1")) {
                blockCalls += 1
                HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
            }
        val second =
            middleware.request(serverIdOverride = ServerId("server-1")) {
                blockCalls += 1
                HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
            }

        assertEquals(200, first.code)
        assertEquals(200, second.code)
        assertEquals(2, blockCalls)
        assertEquals(1, refreshCalls)
    }

    @Test
    fun proactiveRefreshSkipsNoIatTokenOnUncalibratedFastClock() = runBlocking {
        val nowMs = 1_800_000_000_000L
        val noIatExpiredJwt = testJwtWithoutIat(expSec = (nowMs / 1_000L) - 300L)
        val uncalibratedClock = RaftAccessTokenClock()
        val store = InMemoryRaftAuthSessionStore(sampleSession(accessToken = noIatExpiredJwt, refreshToken = "refresh-1"))
        var refreshCalls = 0
        val middleware =
            RaftNetworkAuthMiddleware(
                sessionStore = store,
                authApi =
                    FakeAuthApi(
                        refreshTokenAssertion = "refresh-1",
                        refreshResult = AuthApiResult.Success(AuthRefreshResponse(noIatExpiredJwt, "refresh-2")),
                        beforeRefresh = { refreshCalls += 1 },
                    ),
                accessTokenClock = uncalibratedClock,
                nowMillis = { nowMs },
            )
        var blockCalls = 0
        val response =
            middleware.request(serverIdOverride = ServerId("server-1")) {
                blockCalls += 1
                HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
            }

        assertEquals(200, response.code)
        assertEquals(1, blockCalls)
        assertEquals(0, refreshCalls)
    }

    @Test
    fun allowTokenRotationSurvivesPreRequestAnd401TokenRefreshForSameIdentity() = runBlocking {
        val initial = sampleSession(accessToken = "access-a", refreshToken = "refresh-a")
        val binding = initial.expectedBinding().copy(allowTokenRotation = true)
        val store = InMemoryRaftAuthSessionStore(initial.copy(accessToken = "access-b", refreshToken = "refresh-b"))
        val middleware =
            RaftNetworkAuthMiddleware(
                sessionStore = store,
                authApi =
                    FakeAuthApi(
                        refreshTokenAssertion = "refresh-b",
                        refreshResult = AuthApiResult.Success(AuthRefreshResponse("access-c", "refresh-c")),
                    ),
            )
        val seenTokens = mutableListOf<String>()

        val response =
            middleware.request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority = binding,
            ) { ctx ->
                seenTokens += ctx.accessToken
                if (seenTokens.size == 1) {
                    HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = """{"error":"expiredToken"}""")
                } else {
                    HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                }
            }

        assertEquals(200, response.code)
        assertEquals(listOf("access-b", "access-c"), seenTokens)
    }

    @Test
    fun allowTokenRotationStillRejectsServerSwitchAndAccountSwitch() = runBlocking {
        val initial = multiServerSession(selectedServerId = "server-1")
        val binding = initial.expectedBinding().copy(allowTokenRotation = true)

        // Server switch rejected even with allowTokenRotation = true.
        val switchedServerStore = InMemoryRaftAuthSessionStore(initial.copy(selectedServerId = "server-2"))
        val serverResp =
            RaftNetworkAuthMiddleware(switchedServerStore, FakeAuthApi(refreshResult = null)).request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority = binding,
            ) {
                HomeNetworkResponse(code = 200, bodyText = "{}")
            }
        assertEquals(409, serverResp.code)
        assertEquals(true, serverResp.errorBodyText?.contains("auth_authority_changed"))

        // Account switch rejected even with allowTokenRotation = true.
        val switchedAccountStore =
            InMemoryRaftAuthSessionStore(
                initial.copy(user = StoredAuthUser(id = "user-2", email = "other@slock.ai"))
            )
        val accountResp =
            RaftNetworkAuthMiddleware(switchedAccountStore, FakeAuthApi(refreshResult = null)).request(
                serverIdOverride = ServerId("server-1"),
                expectedAuthority = binding,
            ) {
                HomeNetworkResponse(code = 200, bodyText = "{}")
            }
        assertEquals(409, accountResp.code)
        assertEquals(true, accountResp.errorBodyText?.contains("auth_authority_changed"))
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun testJwt(iatSec: Long, expSec: Long): String {
        val header = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"sub":"user-1","iat":$iatSec,"exp":$expSec}""".encodeToByteArray())
        return "$header.$payload.sig"
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun testJwtWithoutIat(expSec: Long): String {
        val header = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"alg":"HS256","typ":"JWT"}""".encodeToByteArray())
        val payload = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode("""{"sub":"user-1","exp":$expSec}""".encodeToByteArray())
        return "$header.$payload.sig"
    }

    private fun StoredAuthSession.expectedBinding(): RaftExpectedAuthBinding =
        RaftExpectedAuthBinding(
            accountId = user.id,
            accessToken = accessToken,
            refreshToken = refreshToken,
            serverId = requireNotNull(currentServerId),
        )
}
