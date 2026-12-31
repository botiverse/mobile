package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import build.raft.app.network.raftResponseTraceIdOrNull
import build.raft.app.network.raftValidTraceIdOrNull
import build.raft.app.resources.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@RaftCoreInternalApi const val AuthAuthorityChangedMessage = "auth_authority_changed"

private val authJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = true
}

class SharedAuthDataSource(
    private val api: RaftAuthApi,
    private val sessionStore: RaftAuthSessionStore,
    private val diagnosticsLogger: (String) -> Unit = {},
    private val criticalDiagnosticsLogger: (String) -> Unit = diagnosticsLogger,
    private val clearWebViewAuthStorage: suspend () -> Unit = { RaftWebViewAuthStorageHooks.clearAuthStorage?.invoke() },
) {
    private var avatarCacheRuntime: RaftAvatarCacheRuntime? = null
    private var avatarCacheNativeCache: RaftAvatarNativeCache = UnsupportedRaftAvatarNativeCache
    private var avatarCacheEnvironmentId: () -> String = { "" }
    private var serverSignOutRetry: ServerSignOutRetryCoordinator? = null
    private var serviceNoticeStore: ServiceNoticeStore? = null
    private var logoutApiBaseUrl: () -> String = { avatarCacheEnvironmentId() }

    /** See [RESTORE_SERVER_LIST_BUDGET_MILLIS]; tests shorten it. */
    @RaftCoreInternalApi var restoreServerListBudgetMillis: Long = RESTORE_SERVER_LIST_BUDGET_MILLIS

    /** See [BEST_EFFORT_LOGOUT_TIMEOUT_MILLIS]; tests shorten it. */
    @RaftCoreInternalApi var bestEffortLogoutTimeoutMillis: Long = BEST_EFFORT_LOGOUT_TIMEOUT_MILLIS

    /**
     * Wall clock for [RAFT_SERVER_LIST_REUSE_MILLIS]; tests replace it. Not the monotonic clock: on
     * Android it stops while the device sleeps, so a list fetched before a night asleep would still
     * look seconds old. An age below zero (the clock was set back) is never reused.
     */
    @RaftCoreInternalApi var nowMillis: () -> Long = { ProcessRaftDatetimeFoundationOwner.nowEpochMillis() }

    /** Shared access-token clock for proactive JWT refresh (`#raft-feature-flag:#49`); tests replace it. */
    @RaftCoreInternalApi var accessTokenClock: RaftAccessTokenClock = ProcessRaftAccessTokenClock

    /**
     * When this account's server list last came from the server (#proj-mobile:#503): the restore that
     * confirmed `auth/me` fetched `servers` + `servers/order`, and a second restore (the session's own
     * metadata change) and the server panel opened right after it fetched them again, 2–3 rounds.
     */
    @kotlin.concurrent.Volatile
    private var serverListFetched: ServerListFetch? = null

    @RaftCoreInternalApi fun withAvatarCacheRuntime(
        runtime: RaftAvatarCacheRuntime?,
        nativeCache: RaftAvatarNativeCache,
        environmentId: () -> String
    ): SharedAuthDataSource = apply {
        avatarCacheRuntime = runtime
        avatarCacheNativeCache = nativeCache
        avatarCacheEnvironmentId = environmentId
    }

    @RaftCoreInternalApi fun withPrimaryUnavailableSignOutHandling(
        serverSignOutRetry: ServerSignOutRetryCoordinator?,
        serviceNoticeStore: ServiceNoticeStore?,
        apiBaseUrl: () -> String = { avatarCacheEnvironmentId() },
    ): SharedAuthDataSource = apply {
        this.serverSignOutRetry = serverSignOutRetry
        this.serviceNoticeStore = serviceNoticeStore
        this.logoutApiBaseUrl = apiBaseUrl
    }

    private val serverSelectionMemory = sessionStore as? RaftAuthServerSelectionMemory
    private val authMiddleware =
        RaftNetworkAuthMiddleware(
            sessionStore = sessionStore,
            authApi = api,
            logger = diagnosticsLogger,
            warningLogger = diagnosticsLogger,
            criticalLogger = criticalDiagnosticsLogger,
            nowMillis = { nowMillis() },
            accessTokenClockProvider = { accessTokenClock },
        )

    constructor(
        transport: RaftAuthTransport,
        sessionStore: RaftAuthSessionStore,
        diagnosticsLogger: (String) -> Unit = {},
        criticalDiagnosticsLogger: (String) -> Unit = diagnosticsLogger,
        clearWebViewAuthStorage: suspend () -> Unit = { RaftWebViewAuthStorageHooks.clearAuthStorage?.invoke() },
    ) : this(
        api = RaftAuthApiClient(transport, diagnosticsLogger),
        sessionStore = sessionStore,
        diagnosticsLogger = diagnosticsLogger,
        criticalDiagnosticsLogger = criticalDiagnosticsLogger,
        clearWebViewAuthStorage = clearWebViewAuthStorage,
    )

    fun logDiagnostics(message: String) {
        diagnosticsLogger(message)
    }

    /**
     * Backend-advertised, platform-gated social provider ids. Returns null on any
     * failure so callers can stay fail-closed (provider hidden until a probe succeeds).
     */
    suspend fun probeBackendSocialProviders(platform: String): Set<String>? =
        when (val result = api.fetchSocialAuthProviders(platform)) {
            is AuthApiResult.Success -> result.data
            is AuthApiResult.Failure -> {
                diagnosticsLogger(
                    "auth_social_providers_probe platform=$platform result=failure http=${result.code}"
                )
                null
            }
        }

    suspend fun login(email: String, password: String): SharedAuthResult<StoredAuthSession> {
        if (email.isBlank() || password.isBlank()) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "Email and password are required.",
                display = Res.string.auth_validation_email_password_required.desc()
            )
        }

        diagnosticsLogger("auth_login_clear_cached_session_start provider=password")
        runCatchingPreservingCancellation {
            clearSessionAndRetireAvatarOwners(
                reason = "login_clear_cached_session",
                source = "auth_login",
                revokePreviousSession = true,
            )
        }
            .getOrElse { throwable ->
                diagnosticsLogger(
                    "auth_login_clear_cached_session_result result=failure stage=session_clear ${throwable.persistenceDiagnostics()} mapped=pre_login_setup"
                )
                return loginStageFailure("session_clear", "Could not clear previous session locally.")
            }
        diagnosticsLogger("auth_login_clear_cached_session_result result=success provider=password")
        diagnosticsLogger("auth_login_start provider=password")
        val login =
            when (
                val response =
                    runCatchingPreservingCancellation { api.login(email = email.trim(), password = password) }
                        .getOrElse { throwable ->
                            diagnosticsLogger(
                                "auth_login_result provider=password result=failure stage=login_request errorType=${throwable.safeDiagnosticsType()} mapped=network"
                            )
                            return SharedAuthResult.Failure(
                                SharedAuthErrorCode.Network,
                                "Could not reach Raft. Check your connection and try again.",
                                display = Res.string.error_server_unreachable.desc()
                            )
                        }
            ) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> {
                    val failure = response.toSharedAuthFailure()
                    diagnosticsLogger("auth_login_result provider=password result=failure code=${failure.code}")
                    return failure
                }
            }
        diagnosticsLogger("auth_login_result provider=password result=success parsed=true")
        val servers =
            when (
                val response =
                    runCatchingPreservingCancellation { api.servers("Bearer ${login.accessToken}") }
                        .getOrElse { throwable ->
                            diagnosticsLogger(
                                "auth_login_servers_result result=failure stage=servers_request errorType=${throwable.safeDiagnosticsType()} mapped=network fallback=empty"
                            )
                            AuthApiResult.Failure(code = 0)
                        }
            ) {
                is AuthApiResult.Success -> {
                    diagnosticsLogger("auth_login_servers_result result=success stage=servers_parse serversCount=${response.data.size}")
                    response.data
                }
                is AuthApiResult.Failure -> {
                    val failure = response.toSharedAuthFailure()
                    diagnosticsLogger("auth_login_servers_result result=failure stage=servers_parse code=${failure.code} contract=${response.contractCode ?: "none"} fallback=empty")
                    if (response.contractCode != null) {
                        return loginStageFailure("servers_parse", failure.message)
                    }
                    emptyList()
                }
            }
        val orderedServers =
            servers.orderedByServerOrder(
                loadServerOrderOrNull("Bearer ${login.accessToken}", source = "password_login")
            )
        val session =
            StoredAuthSession(
                user = login.user,
                accessToken = login.accessToken,
                refreshToken = login.refreshToken,
                servers = orderedServers
            ).withValidatedServerSelection(orderedServers, serverSelectionMemory)
        val selectedServerPresent = !session.selectedServerId.isNullOrBlank()
        diagnosticsLogger("auth_selected_server_persist_start serverIdPresent=$selectedServerPresent")
        diagnosticsLogger("auth_session_persist_start userPresent=${login.user.id.isNotBlank()} serversCount=${orderedServers.size} selectedServer=$selectedServerPresent")
        runCatchingPreservingCancellation {
            replaceAuthenticatedSessionAndRetireChangedAccount(
                session = session,
                source = "password_login",
                revokePreviousSession = true,
            )
        }
            .getOrElse { throwable ->
                diagnosticsLogger(
                    "auth_session_persist_result result=failure stage=session_persist ${throwable.persistenceDiagnostics()} mapped=post_login_setup"
                )
                return loginStageFailure("session_persist", "Could not save session locally.")
            }
        diagnosticsLogger("auth_session_persist_result result=success stage=session_persist")
        diagnosticsLogger("auth_selected_server_persist_result result=success serverIdPresent=$selectedServerPresent")
        diagnosticsLogger(
            "auth_login_result provider=password result=success serversCount=${orderedServers.size} selectedServer=$selectedServerPresent"
        )
        return SharedAuthResult.Success(session)
    }

    suspend fun completeSocialLogin(provider: String, code: String): SharedAuthResult<StoredAuthSession> {
        val normalizedProvider = provider.trim().lowercase()
        if (normalizedProvider != "google") {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "This sign-in provider is not available on this device.",
                display = Res.string.auth_error_provider_unavailable.desc()
            )
        }
        if (code.isBlank()) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "Google sign-in did not return an authorization code.",
                display = Res.string.auth_error_mobile_oauth_sign_in_failed.format("Google")
            )
        }

        val body = authJson.encodeToString(AuthSocialCompleteRequestBody(code = code.trim()))
        return completeSocialLoginWithBody(normalizedProvider, body)
    }

    suspend fun startAppLogin(returnUri: String, codeChallenge: String): SharedAuthResult<AuthAppLoginStartResponse> =
        when (val response = api.startAppLogin(returnUri, codeChallenge)) {
            is AuthApiResult.Success -> SharedAuthResult.Success(response.data)
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }

    suspend fun completeAppLogin(code: String, codeVerifier: String, isCurrent: () -> Boolean = { true }): SharedAuthResult<StoredAuthSession> =
        when (val response = api.completeAppLogin(code, codeVerifier)) {
            is AuthApiResult.Success -> if (isCurrent()) establishLoginSession(response.data, isCurrent) else SharedAuthResult.Unauthenticated
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }

    private suspend fun establishLoginSession(login: AuthLoginResponse, isCurrent: () -> Boolean = { true }): SharedAuthResult<StoredAuthSession> {
        val servers =
            when (val response = api.servers("Bearer ${login.accessToken}")) {
                is AuthApiResult.Success -> {
                    diagnosticsLogger("auth_login_servers_result provider=browser_login result=success serversCount=${response.data.size}")
                    response.data
                }
                is AuthApiResult.Failure -> {
                    val failure = response.toSharedAuthFailure()
                    diagnosticsLogger("auth_login_servers_result provider=browser_login result=failure code=${failure.code} fallback=empty")
                    emptyList()
                }
            }
        val orderedServers =
            servers.orderedByServerOrder(
                loadServerOrderOrNull("Bearer ${login.accessToken}", source = "browser_login")
            )
        val session =
            StoredAuthSession(
                user = login.user,
                accessToken = login.accessToken,
                refreshToken = login.refreshToken,
                servers = orderedServers
            ).withValidatedServerSelection(orderedServers, serverSelectionMemory)
        val selectedServerPresent = !session.selectedServerId.isNullOrBlank()
        diagnosticsLogger("auth_session_persist_start provider=browser_login userPresent=${login.user.id.isNotBlank()} serversCount=${orderedServers.size} selectedServer=$selectedServerPresent")
        if (!isCurrent()) return SharedAuthResult.Unauthenticated
        val committed = runCatchingPreservingCancellation {
            replaceAuthenticatedSessionAndRetireChangedAccount(
                session = session,
                source = "browser_login",
                isCurrent = isCurrent,
                revokePreviousSession = true,
            )
        }
            .getOrElse { throwable ->
                diagnosticsLogger(
                    "auth_session_persist_result provider=browser_login result=failure stage=session_persist ${throwable.persistenceDiagnostics()} mapped=post_login_setup"
                )
                return loginStageFailure("session_persist", "Could not save session locally.")
            }
        if (!committed) return SharedAuthResult.Unauthenticated
        diagnosticsLogger("auth_session_persist_result provider=browser_login result=success stage=session_persist")
        diagnosticsLogger("auth_login_result provider=browser_login result=success serversCount=${orderedServers.size} selectedServer=$selectedServerPresent")
        return SharedAuthResult.Success(session)
    }

    suspend fun startMobileOAuthLink(
        provider: String,
        returnUri: String,
        codeChallenge: String
    ): SharedAuthResult<AuthMobileOAuthStartResponse> {
        val normalizedProvider = provider.trim().lowercase()
        if (normalizedProvider !in BrowserMobileOAuthProviders) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "This account provider is not available on this device.",
                display = Res.string.auth_error_provider_unavailable.desc()
            )
        }
        if (returnUri.isBlank() || codeChallenge.isBlank()) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "Account linking could not be prepared.",
                display = Res.string.auth_error_link_prepare_failed.desc()
            )
        }
        val session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        return when (
            val response =
                api.startMobileOAuthLink(
                    provider = normalizedProvider,
                    returnUri = returnUri.trim(),
                    codeChallenge = codeChallenge.trim(),
                    authorization = "Bearer ${session.accessToken}"
                )
        ) {
            is AuthApiResult.Success -> SharedAuthResult.Success(response.data)
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }
    }

    suspend fun startNativeAppleMobileOAuthLink(
        appEnv: String,
        returnUri: String,
        codeChallenge: String,
    ): SharedAuthResult<AuthNativeAppleMobileOAuthStartResponse> =
        startNativeAppleMobileOAuth(
            mode = "link",
            appEnv = appEnv,
            returnUri = returnUri,
            codeChallenge = codeChallenge,
        )

    suspend fun authorizeNativeAppleMobileOAuthLink(
        requestId: String,
        requestToken: String,
        authorizationCode: String,
        identityToken: String,
    ): SharedAuthResult<AuthNativeAppleMobileOAuthAuthorizationResponse> =
        authorizeNativeAppleMobileOAuth(
            mode = "link",
            requestId = requestId,
            requestToken = requestToken,
            authorizationCode = authorizationCode,
            identityToken = identityToken,
        )

    suspend fun completeMobileOAuthLink(
        provider: String,
        code: String,
        codeVerifier: String
    ): SharedAuthResult<AuthMobileOAuthLinkCompleteResponse> {
        val normalizedProvider = provider.trim().lowercase()
        if (normalizedProvider !in MobileOAuthProviders) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "This account provider is not available on this device.",
                display = Res.string.auth_error_provider_unavailable.desc()
            )
        }
        if (code.isBlank() || codeVerifier.isBlank()) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "Account linking did not return the required credentials.",
                display = Res.string.auth_error_mobile_oauth_link_failed.format(mobileOAuthProviderDisplayName(normalizedProvider))
            )
        }
        val session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        return when (
            val response =
                api.completeMobileOAuthLink(
                    provider = normalizedProvider,
                    code = code.trim(),
                    codeVerifier = codeVerifier.trim(),
                    authorization = "Bearer ${session.accessToken}"
                )
        ) {
            is AuthApiResult.Success -> SharedAuthResult.Success(response.data)
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }
    }

    private suspend fun startNativeAppleMobileOAuth(
        mode: String,
        appEnv: String,
        returnUri: String,
        codeChallenge: String,
    ): SharedAuthResult<AuthNativeAppleMobileOAuthStartResponse> {
        if (appEnv.isBlank() || returnUri.isBlank() || codeChallenge.isBlank()) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                if (mode == "link") "Account linking could not be prepared." else "Mobile sign-in could not be prepared.",
                display =
                    if (mode == "link") {
                        Res.string.auth_error_link_prepare_failed.desc()
                    } else {
                        Res.string.auth_error_sign_in_failed.desc()
                    },
            )
        }
        val authorization =
            if (mode == "link") {
                val session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
                "Bearer ${session.accessToken}"
            } else {
                null
            }
        return when (
            val response =
                api.startNativeAppleMobileOAuth(
                    mode = mode,
                    platform = "ios",
                    appEnv = appEnv.trim(),
                    returnUri = returnUri.trim(),
                    codeChallenge = codeChallenge.trim(),
                    authorization = authorization,
                )
        ) {
            is AuthApiResult.Success -> SharedAuthResult.Success(response.data)
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }
    }

    private suspend fun authorizeNativeAppleMobileOAuth(
        mode: String,
        requestId: String,
        requestToken: String,
        authorizationCode: String,
        identityToken: String,
    ): SharedAuthResult<AuthNativeAppleMobileOAuthAuthorizationResponse> {
        if (
            requestId.isBlank() ||
            requestToken.isBlank() ||
            authorizationCode.isBlank() ||
            identityToken.isBlank()
        ) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                if (mode == "link") {
                    "Account linking did not return the required credentials."
                } else {
                    "Mobile sign-in did not return the required credentials."
                },
                display =
                    if (mode == "link") {
                        Res.string.auth_error_mobile_oauth_link_failed.format(mobileOAuthProviderDisplayName("apple"))
                    } else {
                        Res.string.auth_error_mobile_oauth_sign_in_failed.format(mobileOAuthProviderDisplayName("apple"))
                    },
            )
        }
        val authorization =
            if (mode == "link") {
                val session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
                "Bearer ${session.accessToken}"
            } else {
                null
            }
        return when (
            val response =
                api.authorizeNativeAppleMobileOAuth(
                    requestId = requestId.trim(),
                    requestToken = requestToken.trim(),
                    authorizationCode = authorizationCode.trim(),
                    identityToken = identityToken.trim(),
                    authorization = authorization,
                )
        ) {
            is AuthApiResult.Success -> SharedAuthResult.Success(response.data)
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }
    }

    private suspend fun completeSocialLoginWithBody(
        provider: String,
        body: String
    ): SharedAuthResult<StoredAuthSession> {
        diagnosticsLogger("auth_login_start provider=$provider")
        val tokens =
            when (val response = api.completeSocialLogin(provider, body)) {
                is AuthApiResult.Success -> {
                    diagnosticsLogger("auth_login_result provider=$provider result=success tokens=true")
                    response.data
                }
                is AuthApiResult.Failure -> {
                    val failure = response.toSharedAuthFailure()
                    diagnosticsLogger("auth_login_result provider=$provider result=failure code=${failure.code}")
                    return failure
                }
            }
        val user =
            when (val response = api.currentUser("Bearer ${tokens.accessToken}")) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> {
                    val failure = response.toSharedAuthFailure()
                    diagnosticsLogger("auth_login_current_user_result provider=$provider result=failure code=${failure.code}")
                    return failure
                }
            }
        val servers =
            when (val response = api.servers("Bearer ${tokens.accessToken}")) {
                is AuthApiResult.Success -> {
                    diagnosticsLogger("auth_login_servers_result provider=$provider result=success serversCount=${response.data.size}")
                    response.data
                }
                is AuthApiResult.Failure -> {
                    val failure = response.toSharedAuthFailure()
                    diagnosticsLogger("auth_login_servers_result provider=$provider result=failure code=${failure.code} fallback=empty")
                    emptyList()
                }
            }
        val orderedServers =
            servers.orderedByServerOrder(
                loadServerOrderOrNull("Bearer ${tokens.accessToken}", source = "${provider}_login")
            )
        val session =
            StoredAuthSession(
                user = user,
                accessToken = tokens.accessToken,
                refreshToken = tokens.refreshToken,
                servers = orderedServers
            ).withValidatedServerSelection(orderedServers, serverSelectionMemory)
        val selectedServerPresent = !session.selectedServerId.isNullOrBlank()
        diagnosticsLogger("auth_session_persist_start provider=$provider userPresent=${user.id.isNotBlank()} serversCount=${orderedServers.size} selectedServer=$selectedServerPresent")
        runCatchingPreservingCancellation {
            replaceAuthenticatedSessionAndRetireChangedAccount(
                session = session,
                source = "${provider}_login",
                revokePreviousSession = true,
            )
        }
            .getOrElse { throwable ->
                diagnosticsLogger(
                    "auth_session_persist_result provider=$provider result=failure stage=session_persist ${throwable.persistenceDiagnostics()} mapped=post_login_setup"
                )
                return loginStageFailure("session_persist", "Could not save session locally.")
            }
        diagnosticsLogger("auth_session_persist_result provider=$provider result=success stage=session_persist")
        diagnosticsLogger("auth_login_result provider=$provider result=success serversCount=${orderedServers.size} selectedServer=$selectedServerPresent")
        return SharedAuthResult.Success(session)
    }

    suspend fun completeProfile(name: String, displayName: String): SharedAuthResult<StoredAuthSession> {
        val normalizedName = name.trim().removePrefix("@")
        val normalizedDisplayName = displayName.trim()
        if (normalizedName.length < 5 || normalizedDisplayName.isBlank()) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "Username and display name are required.",
                display = Res.string.auth_validation_profile_required.desc()
            )
        }
        val current = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        val updatedUser =
            when (
                val response = api.completeProfile(
                    authorization = current.bearer(),
                    name = normalizedName,
                    displayName = normalizedDisplayName
                )
            ) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> return response.toSharedAuthFailure()
            }
        var mergedUser: StoredAuthUser? = null
        sessionStore.updateMetadata(expectedAccountId = current.user.id) { latest ->
            // POST /api/auth/me/complete-profile omits createdAt and firstPasswordSetAt; preserve what /auth/me or password login told us (slock #19756, #19958).
            val nextUser =
                updatedUser.copy(
                    createdAt = updatedUser.createdAt ?: latest.user.createdAt,
                    firstPasswordSetAt = updatedUser.firstPasswordSetAt ?: latest.user.firstPasswordSetAt,
                )
            mergedUser = nextUser
            latest.copy(user = nextUser)
        }
        val persisted = sessionStore.readSession()
        if (persisted == null || persisted.user.id != current.user.id || persisted.user != mergedUser) {
            return SharedAuthResult.Unauthenticated
        }
        return SharedAuthResult.Success(persisted)
    }

    suspend fun resendVerification(): SharedAuthResult<Unit> {
        val bearer =
            sessionStore.readSession()?.bearer()
                ?: return SharedAuthResult.Unauthenticated
        return when (val response = api.resendVerification(bearer)) {
            is AuthApiResult.Success -> SharedAuthResult.Success(Unit)
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }
    }

    /**
     * Consumes the server-issued email verification token, then refreshes the persisted session
     * from the canonical current-user endpoint. Verification itself is intentionally independent
     * of local auth state; local `emailVerified` is never fabricated from possession of the link.
     */
    suspend fun verifyEmail(token: String): SharedEmailVerificationResult {
        if (token.isBlank()) {
            return SharedEmailVerificationResult.Failure(
                SharedAuthErrorCode.Validation,
                "Email verification token is required."
            )
        }
        when (val response = api.verifyEmail(token)) {
            is AuthApiResult.Success -> Unit
            is AuthApiResult.Failure -> {
                val failure = response.toSharedAuthFailure()
                return SharedEmailVerificationResult.Failure(failure.code, failure.message, failure.display, failure.traceId)
            }
        }
        return refreshEmailVerificationStatus()
    }

    /** Retries only canonical account refresh after the one-time token was already consumed. */
    suspend fun refreshEmailVerificationStatus(): SharedEmailVerificationResult =
        when (val refreshed = restoreSession(allowRecoverableCachedSession = false)) {
            is SharedAuthResult.Success ->
                if (refreshed.data.user.emailVerified == true) {
                    SharedEmailVerificationResult.Verified(refreshed.data)
                } else {
                    SharedEmailVerificationResult.RefreshPending(
                        "Email verification is complete, but account status is still updating. Refresh again shortly."
                    )
                }
            SharedAuthResult.Unauthenticated -> SharedEmailVerificationResult.LoginRequired
            is SharedAuthResult.Failure ->
                SharedEmailVerificationResult.RefreshPending(
                    if (refreshed.code == SharedAuthErrorCode.Network) {
                        "Email verified. Refresh your account status when you're back online."
                    } else {
                        "Email verified, but your account status could not be refreshed. Refresh it in the app."
                    }
                )
        }

    suspend fun currentSession(): SharedAuthResult<StoredAuthSession> =
        sessionStore.readSession()?.let { SharedAuthResult.Success(it) }
            ?: SharedAuthResult.Unauthenticated

    suspend fun restoreSession(): SharedAuthResult<StoredAuthSession> =
        restoreSession(allowRecoverableCachedSession = true)

    private suspend fun restoreSession(
        allowRecoverableCachedSession: Boolean
    ): SharedAuthResult<StoredAuthSession> {
        diagnosticsLogger("auth_restore_start")
        val session =
            runCatchingPreservingCancellation { sessionStore.readSession() }
                .getOrElse { throwable ->
                    diagnosticsLogger(
                        "auth_restore_result result=failure stage=session_restore ${throwable.persistenceDiagnostics()} mapped=local_setup"
                    )
                    return SharedAuthResult.Failure(
                        SharedAuthErrorCode.Unknown,
                        "Could not restore local session. Local storage setup failed.",
                        display = Res.string.auth_error_restore_local_storage.desc()
                    )
                }
                ?: run {
                    diagnosticsLogger("auth_restore_result result=unauthenticated reason=no_cached_session")
                    return SharedAuthResult.Unauthenticated
                }
        var activeSession = session
        var proactivelyRefreshed = false
        if (session.refreshToken.isNotBlank()) {
            val proactive =
                runCatchingPreservingCancellation {
                    authMiddleware.refreshProactivelyIfNeeded(
                        session = session,
                        clearOnUnauthorized = true,
                        caller = "auth_restore",
                    )
                }.getOrElse { throwable ->
                    diagnosticsLogger(
                        "auth_restore_proactive_refresh_exception errorType=${throwable.safeDiagnosticsType()} mapped=network"
                    )
                    val failure = authNetworkUnavailableFailure()
                    return if (allowRecoverableCachedSession && failure.isRecoverableRestoreFailure()) {
                        diagnosticsLogger(
                            "auth_restore_result result=success source=cached_after_proactive_refresh_failure " +
                                "recoverableCode=${failure.code} recoverableMessage=${failure.message.authDiagnosticsToken()}"
                        )
                        SharedAuthResult.Success(session)
                    } else {
                        diagnosticsLogger(
                            "auth_restore_result result=failure source=proactive_refresh " +
                                "code=${failure.code} message=${failure.message.authDiagnosticsToken()}"
                        )
                        failure
                    }
                }
            when (proactive) {
                is RaftProactiveRefreshResult.Proceed -> {
                    activeSession = proactive.session
                    proactivelyRefreshed = proactive.refreshed
                    if (proactivelyRefreshed) {
                        diagnosticsLogger("auth_restore_proactive_refresh_result result=success")
                    }
                }
                RaftProactiveRefreshResult.AuthorityChanged -> {
                    diagnosticsLogger("auth_restore_proactive_refresh_result result=authority_changed")
                    return sessionStore.readSession()
                        ?.let { SharedAuthResult.Success(it) }
                        ?: SharedAuthResult.Unauthenticated
                }
                RaftProactiveRefreshResult.Unauthorized -> {
                    diagnosticsLogger("auth_restore_result result=unauthenticated source=proactive_refresh")
                    return SharedAuthResult.Unauthenticated
                }
                is RaftProactiveRefreshResult.Failure -> {
                    val failure = proactive.response.toSharedAuthFailure()
                    return if (allowRecoverableCachedSession && failure.isRecoverableRestoreFailure()) {
                        diagnosticsLogger(
                            "auth_restore_result result=success source=cached_after_proactive_refresh_failure " +
                                "recoverableCode=${failure.code} recoverableMessage=${failure.message.authDiagnosticsToken()}"
                        )
                        SharedAuthResult.Success(session)
                    } else {
                        diagnosticsLogger(
                            "auth_restore_result result=failure source=proactive_refresh " +
                                "code=${failure.code} message=${failure.message.authDiagnosticsToken()}"
                        )
                        failure
                    }
                }
            }
        }
        val firstAttempt401Deferral =
            if (!proactivelyRefreshed && activeSession.refreshToken.isNotBlank()) MobileHttp401FailureDeferral() else null
        val current =
            runCatchingPreservingCancellation {
                currentUserWithSession(
                    session = activeSession,
                    clearOnUnauthorized = proactivelyRefreshed,
                    unauthorizedDeferral = firstAttempt401Deferral,
                )
            }
                .getOrElse { throwable ->
                    diagnosticsLogger(
                        "auth_restore_current_user_exception errorType=${throwable.safeDiagnosticsType()} mapped=network"
                    )
                    authNetworkUnavailableFailure()
                }
        return when (current) {
            is SharedAuthResult.Success -> {
                firstAttempt401Deferral?.flush()
                val source = if (proactivelyRefreshed) "proactive_refresh_current_user" else "current_user"
                diagnosticsLogger(
                    "auth_restore_result result=success source=$source selectedServer=${!current.data.selectedServerId.isNullOrBlank()}"
                )
                current
            }
            SharedAuthResult.Unauthenticated -> {
                if (proactivelyRefreshed) {
                    diagnosticsLogger("auth_restore_result result=unauthenticated source=proactive_refresh_current_user")
                    return SharedAuthResult.Unauthenticated
                }
                diagnosticsLogger("auth_restore_current_user_result result=unauthenticated action=refresh")
                val refreshed =
                    runCatchingPreservingCancellation {
                        refreshAfterUnauthorized(
                            failedSession = activeSession,
                            clearOnUnauthorized = true,
                            reason = "auth_restore_401",
                            caller = "auth_restore"
                        )
                    }
                        .getOrElse { throwable ->
                            diagnosticsLogger(
                                "auth_restore_refresh_exception errorType=${throwable.safeDiagnosticsType()} mapped=network"
                            )
                            authNetworkUnavailableFailure()
                        }
                when (refreshed) {
                    is SharedAuthResult.Success -> {
                        firstAttempt401Deferral?.discard()
                        diagnosticsLogger("auth_restore_refresh_result result=success")
                        val updated = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
                        when (val refreshedCurrent =
                            runCatchingPreservingCancellation { currentUserWithSession(updated, clearOnUnauthorized = true) }
                                .getOrElse {
                                    diagnosticsLogger(
                                        "auth_restore_refreshed_current_user_exception errorType=${it.safeDiagnosticsType()} mapped=network"
                                    )
                                    authNetworkUnavailableFailure()
                                }
                        ) {
                            is SharedAuthResult.Success -> {
                                diagnosticsLogger(
                                    "auth_restore_result result=success source=refresh_current_user selectedServer=${!refreshedCurrent.data.selectedServerId.isNullOrBlank()}"
                                )
                                refreshedCurrent
                            }
                            SharedAuthResult.Unauthenticated -> {
                                diagnosticsLogger("auth_restore_result result=unauthenticated source=refresh_current_user")
                                SharedAuthResult.Unauthenticated
                            }
                            is SharedAuthResult.Failure ->
                                if (allowRecoverableCachedSession && refreshedCurrent.isRecoverableRestoreFailure()) {
                                    diagnosticsLogger(
                                        "auth_restore_result result=success source=cached_after_refresh_current_user_failure " +
                                            "recoverableCode=${refreshedCurrent.code} " +
                                            "recoverableMessage=${refreshedCurrent.message.authDiagnosticsToken()}"
                                    )
                                    SharedAuthResult.Success(updated)
                                } else {
                                    diagnosticsLogger(
                                        "auth_restore_result result=failure source=refresh_current_user " +
                                            "code=${refreshedCurrent.code} message=${refreshedCurrent.message.authDiagnosticsToken()}"
                                    )
                                    refreshedCurrent
                                }
                        }
                    }
                    is SharedAuthResult.Failure -> {
                        firstAttempt401Deferral?.discard()
                        if (allowRecoverableCachedSession && refreshed.isRecoverableRestoreFailure()) {
                            diagnosticsLogger(
                                "auth_restore_result result=success source=cached_after_refresh_failure " +
                                    "recoverableCode=${refreshed.code} recoverableMessage=${refreshed.message.authDiagnosticsToken()}"
                            )
                            SharedAuthResult.Success(activeSession)
                        } else {
                            diagnosticsLogger(
                                "auth_restore_result result=failure source=refresh " +
                                    "code=${refreshed.code} message=${refreshed.message.authDiagnosticsToken()}"
                            )
                            refreshed
                        }
                    }
                    SharedAuthResult.Unauthenticated -> {
                        firstAttempt401Deferral?.flush()
                        diagnosticsLogger("auth_restore_result result=unauthenticated source=refresh")
                        SharedAuthResult.Unauthenticated
                    }
                }
            }
            is SharedAuthResult.Failure -> {
                firstAttempt401Deferral?.flush()
                if (allowRecoverableCachedSession && current.isRecoverableRestoreFailure()) {
                    diagnosticsLogger(
                        "auth_restore_result result=success source=cached_after_current_user_failure " +
                            "recoverableCode=${current.code} recoverableMessage=${current.message.authDiagnosticsToken()}"
                    )
                    SharedAuthResult.Success(activeSession)
                } else {
                    diagnosticsLogger(
                        "auth_restore_result result=failure source=current_user " +
                            "code=${current.code} message=${current.message.authDiagnosticsToken()}"
                    )
                    current
                }
            }
        }
    }

    private suspend fun refreshAfterUnauthorized(
        failedSession: StoredAuthSession,
        clearOnUnauthorized: Boolean,
        reason: String,
        caller: String
    ): SharedAuthResult<StoredAuthSession> {
        if (failedSession.refreshToken.isBlank()) {
            if (clearOnUnauthorized) {
                val cleared =
                    sessionStore.clearSessionIfMatches(
                        expectedAccountId = failedSession.user.id,
                        expectedAccessToken = failedSession.accessToken,
                        expectedRefreshToken = failedSession.refreshToken,
                        reason = "missing_refresh_token",
                        source = "auth_data_source_refresh",
                    )
                if (!cleared) {
                    return sessionStore.readSession()
                        ?.let { SharedAuthResult.Success(it) }
                        ?: SharedAuthResult.Unauthenticated
                }
            }
            return SharedAuthResult.Unauthenticated
        }
        return when (
            val result =
                authMiddleware.refreshAfterUnauthorized(
                    failedSession = failedSession,
                    clearOnUnauthorized = clearOnUnauthorized,
                    reason = reason,
                    caller = caller
                )
        ) {
            is SharedAuthRefreshResult.Success -> SharedAuthResult.Success(result.session)
            is SharedAuthRefreshResult.Failure ->
                // Refusal P3 B2 (slock #16902): only a 401 ends the session; a 403 is a refusal
                // for a session that is still valid (e.g. account_deletion_pending, SSO_REQUIRED,
                // or a server-explained restriction) and must keep the stored session.
                if (result.response.code == 401) {
                    SharedAuthResult.Unauthenticated
                } else {
                    result.response.toSharedAuthFailure()
                }
            SharedAuthRefreshResult.Unavailable -> SharedAuthResult.Unauthenticated
        }
    }

    suspend fun refreshRealtimeAuth(reason: String): SharedAuthResult<StoredAuthSession> {
        val current = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        if (current.refreshToken.isBlank()) {
            diagnosticsLogger("auth_realtime_refresh_result result=unauthenticated reason=$reason missing_refresh_token=true")
            return SharedAuthResult.Unauthenticated
        }
        diagnosticsLogger("auth_realtime_refresh_start reason=$reason")
        return when (
            val result =
                authMiddleware.refreshAfterUnauthorized(
                    failedSession = current,
                    clearOnUnauthorized = false,
                    reason = reason,
                    caller = "shared_realtime"
                )
        ) {
            is SharedAuthRefreshResult.Success -> {
                diagnosticsLogger("auth_realtime_refresh_result result=success reason=$reason")
                SharedAuthResult.Success(result.session)
            }
            is SharedAuthRefreshResult.Failure -> {
                val failure = result.response.toSharedAuthFailure()
                criticalDiagnosticsLogger(
                    "auth_realtime_refresh_result result=failure reason=$reason code=${failure.code}"
                )
                // Realtime reconnect attempts are background recovery. Preserve the cached
                // session on unauthorized so the visible auth gate decides whether to clear it.
                failure
            }
            SharedAuthRefreshResult.Unavailable -> SharedAuthResult.Unauthenticated
        }
    }

    /**
     * Refreshes the access token a signed-in WebView holds before the server refuses it (#300: an
     * Artifact page holds only the access token, 15 min, and its web client signs out when it is
     * refused). Through the same single-flight refresh as every refused request. When the stored
     * token is no longer [expiringAccessToken] another caller already rotated it: nothing is sent.
     * Never clears the session; a refused refresh is left to the App's own requests to decide.
     */
    suspend fun refreshWebViewAccessToken(
        reason: String,
        expiringAccessToken: String?,
    ): SharedAuthResult<StoredAuthSession> {
        val current = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        if (expiringAccessToken != null && current.accessToken != expiringAccessToken) {
            return SharedAuthResult.Success(current)
        }
        if (current.refreshToken.isBlank()) {
            diagnosticsLogger("auth_webview_refresh_result result=unauthenticated reason=$reason missing_refresh_token=true")
            return SharedAuthResult.Unauthenticated
        }
        return when (
            val result =
                authMiddleware.refreshAfterUnauthorized(
                    failedSession = current,
                    clearOnUnauthorized = false,
                    reason = reason,
                    caller = "webview_refresh_ahead"
                )
        ) {
            is SharedAuthRefreshResult.Success -> {
                diagnosticsLogger("auth_webview_refresh_result result=success reason=$reason")
                SharedAuthResult.Success(result.session)
            }
            is SharedAuthRefreshResult.Failure -> {
                val failure = result.response.toSharedAuthFailure()
                criticalDiagnosticsLogger(
                    "auth_webview_refresh_result result=failure reason=$reason code=${failure.code}"
                )
                failure
            }
            SharedAuthRefreshResult.Unavailable -> SharedAuthResult.Unauthenticated
        }
    }

    /**
     * #proj-desktop:#54 (Condition #4): non-destructive background access-token rotation by token
     * age (`iat`), decoupling refresh-token rotation cadence (~13m) from longer access-token `exp`
     * (up to 24h). Routes through the same single-flight refresh coordinator as every other caller:
     * if another caller already rotated [currentAccessToken], returns `Success(current)` without
     * issuing a duplicate request, and passes `clearOnUnauthorized = false` so transient failures,
     * offline state, 5xx, or 403 refusals never clear the session.
     */
    @RaftCoreInternalApi suspend fun rotateAccessTokenByAge(
        reason: String = "token_age_rotation",
        currentAccessToken: String,
    ): SharedAuthResult<StoredAuthSession> {
        val current = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        if (current.accessToken != currentAccessToken) {
            return SharedAuthResult.Success(current)
        }
        if (current.refreshToken.isBlank()) {
            diagnosticsLogger("auth_token_age_rotate_result result=unauthenticated reason=$reason missing_refresh_token=true")
            return SharedAuthResult.Unauthenticated
        }
        return when (
            val result =
                authMiddleware.refreshAfterUnauthorized(
                    failedSession = current,
                    clearOnUnauthorized = false,
                    reason = reason,
                    caller = "token_age_rotation",
                )
        ) {
            is SharedAuthRefreshResult.Success -> {
                diagnosticsLogger("auth_token_age_rotate_result result=success reason=$reason")
                SharedAuthResult.Success(result.session)
            }
            is SharedAuthRefreshResult.Failure -> {
                val failure = result.response.toSharedAuthFailure()
                diagnosticsLogger(
                    "auth_token_age_rotate_result result=failure reason=$reason code=${failure.code}"
                )
                failure
            }
            SharedAuthRefreshResult.Unavailable -> SharedAuthResult.Unauthenticated
        }
    }

    /**
     * Reloads the account's server list. [reuseFetchedWithinMillis] > 0 lets a caller that only wants
     * the list "as it is now" (the server panel) take a list fetched that recently instead of asking
     * again; flows that changed the list (join, create, invite) keep the default and always ask.
     */
    suspend fun loadServers(reuseFetchedWithinMillis: Long = 0L): SharedAuthResult<StoredAuthSession> {
        val session =
            sessionStore.readSession()
                ?: run {
                    diagnosticsLogger("auth_servers_load_result result=unauthenticated reason=no_cached_session")
                    return SharedAuthResult.Unauthenticated
                }
        val fetchedAgeMillis = serverListFetchedAgeMillis(session.user.id)
        if (reuseFetchedWithinMillis > 0L && fetchedAgeMillis != null && fetchedAgeMillis <= reuseFetchedWithinMillis) {
            diagnosticsLogger(
                "auth_servers_load_result result=reused ageMs=$fetchedAgeMillis cachedServers=${session.servers.size}"
            )
            return SharedAuthResult.Success(session)
        }
        diagnosticsLogger(
            "auth_servers_load_start selectedServer=${!session.selectedServerId.isNullOrBlank()} cachedServers=${session.servers.size}"
        )
        var activeSession = session
        var proactivelyRefreshed = false
        if (session.refreshToken.isNotBlank()) {
            when (
                val proactive =
                    authMiddleware.refreshProactivelyIfNeeded(
                        session = session,
                        clearOnUnauthorized = true,
                        caller = "auth_data_source_load_servers",
                    )
            ) {
                is RaftProactiveRefreshResult.Proceed -> {
                    activeSession = proactive.session
                    proactivelyRefreshed = proactive.refreshed
                }
                RaftProactiveRefreshResult.AuthorityChanged -> {
                    diagnosticsLogger("auth_servers_load_result result=stale source=proactive_refresh action=drop")
                    return SharedAuthResult.Unauthenticated
                }
                RaftProactiveRefreshResult.Unauthorized -> {
                    diagnosticsLogger("auth_servers_load_result result=unauthenticated source=proactive_refresh")
                    return SharedAuthResult.Unauthenticated
                }
                is RaftProactiveRefreshResult.Failure -> {
                    val failure = proactive.response.toSharedAuthFailure()
                    diagnosticsLogger("auth_servers_load_result result=failure source=proactive_refresh code=${failure.code}")
                    return failure
                }
            }
        }
        val firstAttempt401Deferral =
            if (!proactivelyRefreshed && activeSession.refreshToken.isNotBlank()) MobileHttp401FailureDeferral() else null
        val serversResponse =
            if (firstAttempt401Deferral != null) {
                withContext(firstAttempt401Deferral) { api.servers(activeSession.bearer()) }
            } else {
                api.servers(activeSession.bearer())
            }
        val servers =
            when (serversResponse) {
                is AuthApiResult.Success -> {
                    firstAttempt401Deferral?.flush()
                    serversResponse.data
                }
                is AuthApiResult.Failure -> {
                    if (serversResponse.code == 401) {
                        if (proactivelyRefreshed) {
                            diagnosticsLogger("auth_servers_load_result result=unauthenticated source=proactive_refresh_retry")
                            return terminalUnauthorizedForCapturedSession(
                                session = activeSession,
                                reason = "servers_proactive_refresh_retry_http_401",
                                source = "auth_data_source_load_servers",
                            )
                        }
                        criticalDiagnosticsLogger(
                            "auth_servers_load_result result=unauthorized source=access_token action=refresh"
                        )
                        return loadServersAfterRefresh(activeSession, firstAttempt401Deferral)
                    }
                    firstAttempt401Deferral?.flush()
                    val failure = serversResponse.toSharedAuthFailure()
                    diagnosticsLogger("auth_servers_load_result result=failure source=access_token code=${failure.code}")
                    return failure
                }
            }
        return persistLoadedServers(
            activeSession,
            servers,
            source = if (proactivelyRefreshed) "proactive_refresh" else "access_token",
        )
    }

    private suspend fun loadServersAfterRefresh(
        session: StoredAuthSession,
        firstAttempt401Deferral: MobileHttp401FailureDeferral? = null,
    ): SharedAuthResult<StoredAuthSession> {
        when (
            val refreshed =
                refreshAfterUnauthorized(
                    failedSession = session,
                    clearOnUnauthorized = true,
                    reason = "servers_http_401",
                    caller = "auth_data_source_load_servers"
                )
        ) {
            is SharedAuthResult.Success -> {
                firstAttempt401Deferral?.discard()
                val updated = refreshed.data
                val servers =
                    when (val retryResponse = api.servers(updated.bearer())) {
                        is AuthApiResult.Success -> retryResponse.data
                        is AuthApiResult.Failure -> {
                            if (retryResponse.code == 401) {
                                diagnosticsLogger("auth_servers_load_result result=unauthenticated source=refresh_retry")
                                return terminalUnauthorizedForCapturedSession(
                                    session = updated,
                                    reason = "servers_refresh_retry_http_401",
                                    source = "auth_data_source_load_servers",
                                )
                            }
                            val failure = retryResponse.toSharedAuthFailure()
                            diagnosticsLogger("auth_servers_load_result result=failure source=refresh_retry code=${failure.code}")
                            return failure
                        }
                    }
                return persistLoadedServers(updated, servers, source = "refresh_retry")
            }
            SharedAuthResult.Unauthenticated -> {
                firstAttempt401Deferral?.flush()
                diagnosticsLogger("auth_servers_load_result result=unauthenticated source=refresh")
                return SharedAuthResult.Unauthenticated
            }
            is SharedAuthResult.Failure -> {
                firstAttempt401Deferral?.discard()
                diagnosticsLogger("auth_servers_load_result result=failure source=refresh code=${refreshed.code}")
                return refreshed
            }
        }
    }

    private suspend fun terminalUnauthorizedForCapturedSession(
        session: StoredAuthSession,
        reason: String,
        source: String,
    ): SharedAuthResult<StoredAuthSession> {
        val cleared =
            sessionStore.clearSessionIfMatches(
                expectedAccountId = session.user.id,
                expectedAccessToken = session.accessToken,
                expectedRefreshToken = session.refreshToken,
                reason = reason,
                source = source,
            )
        if (cleared) return SharedAuthResult.Unauthenticated
        return sessionStore.readSession()
            ?.let { SharedAuthResult.Success(it) }
            ?: SharedAuthResult.Unauthenticated
    }

    private suspend fun terminalMutationUnauthorizedForCapturedSession(
        session: StoredAuthSession,
        reason: String,
        source: String,
    ): SharedAuthResult<StoredAuthSession> {
        val cleared =
            sessionStore.clearSessionIfMatches(
                expectedAccountId = session.user.id,
                expectedAccessToken = session.accessToken,
                expectedRefreshToken = session.refreshToken,
                reason = reason,
                source = source,
            )
        if (cleared || sessionStore.readSession() == null) {
            return SharedAuthResult.Unauthenticated
        }
        return SharedAuthResult.Failure(
            SharedAuthErrorCode.Unknown,
            AuthAuthorityChangedMessage,
            display = Res.string.auth_error_session_refresh.desc(),
        )
    }

    private suspend fun persistLoadedServers(
        session: StoredAuthSession,
        servers: List<StoredAuthServer>,
        source: String
    ): SharedAuthResult<StoredAuthSession> {
        val serverOrder = loadServerOrderOrNull(session.bearer(), source = source)
        val orderedServers = servers.orderedByServerOrder(serverOrder)
        // Validate selection in the suspend body (withValidatedServerSelection is suspend), then apply
        // only the resulting server/selection FIELDS onto the store's LATEST session under the lock
        // (keeping latest tokens) — the #466 fix, mirroring currentUserWithSession. Replaces the old
        // read-fingerprint-then-whole-save that either dropped on any concurrent change or clobbered.
        val validated = session.withValidatedServerSelection(orderedServers, serverSelectionMemory)
        var persisted: StoredAuthSession? = null
        sessionStore.updateMetadata(expectedAccountId = session.user.id) { latest ->
            latest.copy(
                servers = validated.servers,
                selectedServerId = validated.selectedServerId,
                selectedServerSlug = validated.selectedServerSlug
            ).also { persisted = it }
        }
        val updated = persisted ?: run {
            diagnosticsLogger("auth_servers_load_result result=stale source=$source action=drop")
            return SharedAuthResult.Unauthenticated
        }
        // A list ordered without `servers/order` (it failed) is not the list as it is: the next caller asks again.
        if (serverOrder != null) noteServerListFetched(updated.user.id)
        diagnosticsLogger(
            "auth_servers_load_result result=success source=$source serversCount=${orderedServers.size} " +
                "selectedServer=${!updated.selectedServerId.isNullOrBlank()} " +
                "avatarCount=${orderedServers.count { !it.avatarUrl.isNullOrBlank() }} " +
                "order=${orderedServers.map { it.id }.authServerOrderDiagnosticsValue()}"
        )
        return SharedAuthResult.Success(updated)
    }

    suspend fun selectServer(
        serverId: String,
        expectedSelectedServerId: String? = null,
    ): SharedAuthResult<StoredAuthSession> {
        val session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        return selectStoredAuthServer(
            sessionStore = sessionStore,
            expectedSession = session,
            expectedSelectedServerId = expectedSelectedServerId,
            serverId = serverId,
            serverSelectionMemory = serverSelectionMemory,
        )
    }

    suspend fun createServer(
        name: String,
        slug: String? = null,
        region: String? = null,
        selectCreatedServer: Boolean = true,
    ): SharedAuthResult<StoredAuthSession> {
        var session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        val normalizedName = name.trim()
        if (normalizedName.isBlank()) {
            return SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                "Server name is required.",
                display = Res.string.auth_validation_server_name_required.desc()
            )
        }
        val body =
            authJson.encodeToString(
                AuthCreateServerRequestBody(
                    name = normalizedName,
                    slug = slug?.trim()?.takeIf { it.isNotBlank() },
                    region = region?.trim()?.takeIf { it.isNotBlank() }
                )
            )
        val firstAttempt401Deferral =
            if (session.refreshToken.isNotBlank()) MobileHttp401FailureDeferral() else null
        var createResponse =
            if (firstAttempt401Deferral != null) {
                withContext(firstAttempt401Deferral) { api.createServer(session.bearer(), body) }
            } else {
                api.createServer(session.bearer(), body)
            }
        if (createResponse is AuthApiResult.Failure && createResponse.code == 401) {
            when (
                val refreshed =
                    refreshAfterUnauthorized(
                        failedSession = session,
                        clearOnUnauthorized = true,
                        reason = "create_server_http_401",
                        caller = "auth_data_source_create_server",
                    )
            ) {
                is SharedAuthResult.Success -> {
                    firstAttempt401Deferral?.discard()
                    if (refreshed.data.user.id != session.user.id) {
                        return SharedAuthResult.Failure(
                            SharedAuthErrorCode.Unknown,
                            AuthAuthorityChangedMessage,
                            display = Res.string.auth_error_session_changed_retry_create_server.desc(),
                        )
                    }
                    session = refreshed.data
                    createResponse = api.createServer(session.bearer(), body)
                }
                is SharedAuthResult.Failure -> {
                    firstAttempt401Deferral?.discard()
                    return refreshed
                }
                SharedAuthResult.Unauthenticated -> {
                    firstAttempt401Deferral?.flush()
                    return SharedAuthResult.Unauthenticated
                }
            }
        } else {
            firstAttempt401Deferral?.flush()
        }
        val created =
            when (val response = createResponse) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> {
                    if (response.code == 401) {
                        return terminalMutationUnauthorizedForCapturedSession(
                            session = session,
                            reason = "create_server_refresh_retry_http_401",
                            source = "auth_data_source_create_server",
                        )
                    }
                    return response.toSharedAuthFailure()
                }
            }
        val latestServers =
            when (val response = api.servers(session.bearer())) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> emptyList()
            }
                .upsert(created)
                .ifEmpty { listOf(created) }
                .orderedByServerOrder(loadServerOrderOrNull(session.bearer(), source = "create_server"))
        val selected = latestServers.firstOrNull { it.id == created.id } ?: created
        // #466: update the server list on the LATEST session under the lock (keep latest tokens),
        // then use the explicit selected-server primitive so shell and process selection authorities
        // converge on the newly created server.
        var persisted: StoredAuthSession? = null
        sessionStore.updateMetadata(expectedAccountId = session.user.id) { latest ->
            latest.copy(
                servers = latestServers,
            ).also { persisted = it }
        }
        val updated = persisted ?: return SharedAuthResult.Unauthenticated
        if (!selectCreatedServer) {
            return SharedAuthResult.Success(
                updated.copy(
                    selectedServerId = selected.id,
                    selectedServerSlug = selected.slug,
                )
            )
        }
        return selectStoredAuthServer(
            sessionStore = sessionStore,
            expectedSession = updated,
            serverId = selected.id,
            serverSelectionMemory = serverSelectionMemory,
        )
    }

    suspend fun consumeQaBootstrap(request: QaBootstrapConsumeRequest): SharedAuthResult<StoredAuthSession> {
        runCatchingPreservingCancellation {
            clearSessionAndRetireAvatarOwners(
                reason = "qa_bootstrap_replace",
                source = "qa_bootstrap"
            )
        }.getOrElse {
            return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "Could not clear the previous QA session.")
        }
        val consumed =
            when (val response = api.consumeQaBootstrap(request)) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> return response.toSharedAuthFailure()
            }
        val servers =
            when (val response = api.servers("Bearer ${consumed.accessToken}")) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> return response.toSharedAuthFailure()
            }
        val orderedServers =
            servers.orderedByServerOrder(
                loadServerOrderOrNull("Bearer ${consumed.accessToken}", source = "qa_bootstrap")
            )
        val selected = orderedServers.firstOrNull { it.id == consumed.bootstrap.serverId }
            ?: return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "The QA bootstrap server is unavailable.")
        if (consumed.user.id != consumed.bootstrap.principalId) {
            return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "The QA bootstrap principal is invalid.")
        }
        val session =
            StoredAuthSession(
                user = consumed.user,
                accessToken = consumed.accessToken,
                refreshToken = consumed.refreshToken,
                selectedServerId = selected.id,
                selectedServerSlug = selected.slug,
                servers = orderedServers,
                qaBootstrap =
                    StoredQaBootstrapMetadata(
                        ticketDigest = consumed.bootstrap.ticketDigest,
                        runCaseId = consumed.bootstrap.runCaseId,
                        attempt = consumed.bootstrap.attempt,
                        ciJobRef = consumed.bootstrap.ciJobRef,
                        principalId = consumed.bootstrap.principalId,
                        serverId = consumed.bootstrap.serverId,
                        sessionGeneration = consumed.bootstrap.sessionGeneration,
                        targetRoute = consumed.bootstrap.targetRoute,
                        applicationId = request.applicationId,
                        signingCertSha256 = request.signingCertSha256,
                        deviceBootGeneration = request.deviceBootGeneration
                    ),
                qaBootstrapLaunchAuthorized = true,
                allowImplicitServerFallback = false
            )
        return runCatchingPreservingCancellation {
            replaceAuthenticatedSessionAndRetireChangedAccount(session, "qa_bootstrap")
            SharedAuthResult.Success(session)
        }.getOrElse {
            SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "Could not save the QA bootstrap session.")
        }
    }

    suspend fun consumeQaLoginBootstrap(
        envelopeJson: String,
        envelopeDigest: String,
        applicationId: String,
        signingCertSha256: String,
        deviceBootGeneration: String,
    ): SharedAuthResult<StoredAuthSession> {
        runCatchingPreservingCancellation {
            clearSessionAndRetireAvatarOwners(
                reason = "qa_login_bootstrap_replace",
                source = "qa_login_bootstrap"
            )
        }.getOrElse {
            return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "Could not clear the previous QA session.")
        }
        val envelope =
            runCatching { authJson.decodeFromString<QaBootstrapLoginEnvelope>(envelopeJson) }
                .getOrElse {
                    return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "The QA login envelope is invalid.")
                }
        if (
            envelope.version != QA_BOOTSTRAP_LOGIN_PROTOCOL ||
            envelope.runCaseId.isBlank() ||
            envelope.attempt < 1 ||
            envelope.ciJobRef.isBlank() ||
            envelope.principalId != envelope.user.id ||
            envelope.serverId.isBlank() ||
            envelope.targetRoute != "compose_slock_app_shell" ||
            envelope.applicationId != applicationId ||
            envelope.signingCertSha256 != signingCertSha256 ||
            envelope.bootGeneration != deviceBootGeneration ||
            envelope.accessToken.isBlank() ||
            envelope.refreshToken.isBlank() ||
            !envelopeDigest.matches(Regex("sha256:[a-f0-9]{64}"))
        ) {
            return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "The QA login envelope binding is invalid.")
        }
        val servers =
            when (val response = api.servers("Bearer ${envelope.accessToken}")) {
                is AuthApiResult.Success -> response.data
                is AuthApiResult.Failure -> return response.toSharedAuthFailure()
            }
        val orderedServers =
            servers.orderedByServerOrder(
                loadServerOrderOrNull("Bearer ${envelope.accessToken}", source = "qa_login_bootstrap")
            )
        val selected = orderedServers.firstOrNull { it.id == envelope.serverId }
            ?: return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "The QA login server is unavailable.")
        val session =
            StoredAuthSession(
                user = envelope.user,
                accessToken = envelope.accessToken,
                refreshToken = envelope.refreshToken,
                selectedServerId = selected.id,
                selectedServerSlug = selected.slug,
                servers = orderedServers,
                qaBootstrap =
                    StoredQaBootstrapMetadata(
                        ticketDigest = envelopeDigest,
                        runCaseId = envelope.runCaseId,
                        attempt = envelope.attempt,
                        ciJobRef = envelope.ciJobRef,
                        principalId = envelope.principalId,
                        serverId = envelope.serverId,
                        sessionGeneration = envelopeDigest,
                        targetRoute = envelope.targetRoute,
                        applicationId = envelope.applicationId,
                        signingCertSha256 = envelope.signingCertSha256,
                        deviceBootGeneration = envelope.bootGeneration,
                        protocol = QA_BOOTSTRAP_LOGIN_PROTOCOL,
                    ),
                qaBootstrapLaunchAuthorized = true,
                allowImplicitServerFallback = false,
            )
        return runCatchingPreservingCancellation {
            replaceAuthenticatedSessionAndRetireChangedAccount(session, "qa_login_bootstrap")
            SharedAuthResult.Success(session)
        }.getOrElse {
            SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "Could not save the QA login session.")
        }
    }

    suspend fun readyQaBootstrap(): SharedAuthResult<QaBootstrapReadyResponse> {
        val session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        val metadata = session.qaBootstrap ?: return SharedAuthResult.Unauthenticated
        if (metadata.protocol == QA_BOOTSTRAP_LOGIN_PROTOCOL) {
            val response = metadata.localQaLoginReadyResponse()
            val persisted = sessionStore.updateQaBootstrapIfBindingMatches(metadata) { latest ->
                latest.copy(
                    qaBootstrap =
                        requireNotNull(latest.qaBootstrap).copy(
                            state = "ready",
                            readyReceipt =
                                StoredQaBootstrapReadyReceipt(
                                    receiptId = response.receiptId,
                                    receiptDigest = response.receiptDigest,
                                    version = response.receipt.version,
                                    readyAtServer = response.receipt.readyAtServer,
                                ),
                        )
                )
            }
            return if (persisted != null) {
                SharedAuthResult.Success(response)
            } else {
                SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "The QA login session changed before READY.")
            }
        }
        return when (
            val response =
                api.readyQaBootstrap(
                    ticketDigest = metadata.ticketDigest,
                    authorization = session.bearer(),
                    sessionGeneration = metadata.sessionGeneration
                )
        ) {
            is AuthApiResult.Success -> {
                if (!response.data.matchesFrozenBinding(metadata)) {
                    return SharedAuthResult.Failure(
                        SharedAuthErrorCode.Unknown,
                        "The QA bootstrap READY receipt does not match the consumed session."
                    )
                }
                val persisted = sessionStore.updateQaBootstrapIfBindingMatches(metadata) { latest ->
                    latest.copy(
                        qaBootstrap =
                            requireNotNull(latest.qaBootstrap).copy(
                                state = "ready",
                                readyReceipt =
                                    StoredQaBootstrapReadyReceipt(
                                        receiptId = response.data.receiptId,
                                        receiptDigest = response.data.receiptDigest,
                                        version = response.data.receipt.version,
                                        readyAtServer = response.data.receipt.readyAtServer
                                    )
                            )
                    )
                }
                if (persisted == null) {
                    SharedAuthResult.Failure(
                        SharedAuthErrorCode.Unknown,
                        "The QA bootstrap session changed before the READY receipt was saved."
                    )
                } else {
                    response.toSharedAuthResult()
                }
            }
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }
    }

    suspend fun statusQaBootstrap(): SharedAuthResult<QaBootstrapStatusResponse> {
        val session = sessionStore.readSession() ?: return SharedAuthResult.Unauthenticated
        val metadata = session.qaBootstrap ?: return SharedAuthResult.Unauthenticated
        if (metadata.protocol == QA_BOOTSTRAP_LOGIN_PROTOCOL) {
            val ready = metadata.localQaLoginReadyResponse()
            return SharedAuthResult.Success(
                QaBootstrapStatusResponse(
                    status = metadata.state,
                    receiptId = ready.receiptId,
                    receiptDigest = ready.receiptDigest,
                    receipt = ready.receipt,
                )
            )
        }
        return when (val response = api.statusQaBootstrap(metadata.ticketDigest, session.bearer())) {
            is AuthApiResult.Success -> {
                if (response.data.status == "ready" && response.data.readyResponseOrNull()?.matchesFrozenBinding(metadata) != true) {
                    SharedAuthResult.Failure(
                        SharedAuthErrorCode.Unknown,
                        "The recovered QA bootstrap READY receipt does not match the consumed session."
                    )
                } else {
                    SharedAuthResult.Success(response.data)
                }
            }
            is AuthApiResult.Failure -> response.toSharedAuthFailure()
        }
    }

    suspend fun readStoredSession(): StoredAuthSession? = sessionStore.readSession()

    suspend fun authorizeQaBootstrapLaunch(session: StoredAuthSession): StoredAuthSession? =
        session.qaBootstrap?.let { expected ->
            sessionStore.updateQaBootstrapIfBindingMatches(expected) { latest ->
                latest.copy(qaBootstrapLaunchAuthorized = true)
            }
        }

    suspend fun applyQaBootstrapStatus(status: QaBootstrapStatusResponse): StoredAuthSession? {
        val session = sessionStore.readSession() ?: return null
        val metadata = session.qaBootstrap ?: return null
        if (status.status != "ready") {
            return session
        }
        val ready = status.readyResponseOrNull()?.takeIf { it.matchesFrozenBinding(metadata) } ?: return null
        return sessionStore.updateQaBootstrapIfBindingMatches(metadata) { latest ->
            latest.copy(
                qaBootstrap =
                    requireNotNull(latest.qaBootstrap).copy(
                        state = "ready",
                        readyReceipt =
                            StoredQaBootstrapReadyReceipt(
                                receiptId = ready.receiptId,
                                receiptDigest = ready.receiptDigest,
                                version = ready.receipt.version,
                                readyAtServer = ready.receipt.readyAtServer
                            )
                        )
            )
        }
    }

    suspend fun saveQaBootstrapRuntimeEnvelope(
        expected: StoredQaBootstrapMetadata,
        envelope: StoredQaBootstrapRuntimeEnvelope,
    ): StoredAuthSession? =
        sessionStore.updateQaBootstrapIfBindingMatches(expected) { latest ->
            latest.copy(
                qaBootstrap = requireNotNull(latest.qaBootstrap).copy(runtimeEnvelope = envelope)
            )
        }

    suspend fun logout(): SharedAuthResult<Unit> =
        withContext(NonCancellable) {
            diagnosticsLogger("auth_logout_enter")
            val session = sessionStore.readSession()
            val avatarRetirement = captureAvatarOwnerRetirement(session)
            var serverRevocation: String = "skipped_no_session"
            if (session != null) {
                // Hang up and dismiss any active or ended agent voice call BEFORE revoking tokens
                // or clearing the session so `/stop` authenticates as the outgoing account (#20382).
                RaftAgentVoiceCallSessionLifecycle.endForSessionChange(
                    accessToken = session.accessToken.trim().takeIf { it.isNotEmpty() },
                )
                runCatchingPreservingCancellation {
                    RaftPendingMessageDeleteLogoutFlusher.flushBeforeLogout()
                }.onFailure { throwable ->
                    diagnosticsLogger(
                        "pending_message_delete_flush_result result=failure stage=logout " +
                            "errorType=${throwable.safeDiagnosticsType()}"
                    )
                }
                runCatchingPreservingCancellation {
                    RaftPushRegistrationLifecycle.unbindBeforeLogout()
                }.onFailure { throwable ->
                    diagnosticsLogger(
                        "push_registration_unbind_result result=failure stage=logout " +
                            "errorType=${throwable.safeDiagnosticsType()}"
                    )
                }
                val latestSession = sessionStore.readSession() ?: session
                val bearerAuthorization =
                    latestSession.accessToken.trim().takeIf { it.isNotEmpty() }?.let { "Bearer $it" }
                val logoutBaseUrl = logoutApiBaseUrl().trim()
                var unconfirmedRetryAfterMillis: Long? = null
                var unconfirmedPrimaryUnavailable = false
                serverRevocation =
                    when (
                        val apiResult =
                            runCatchingPreservingCancellation {
                                api.logout(
                                    refreshToken = latestSession.refreshToken,
                                    authorization = bearerAuthorization,
                                )
                            }.getOrElse { throwable ->
                                diagnosticsLogger(
                                    "auth_logout_api_result result=error " +
                                        "errorType=${throwable.safeDiagnosticsType()}"
                                )
                                null
                            }
                    ) {
                        is AuthApiResult.Success -> {
                            diagnosticsLogger("auth_logout_api_result result=success")
                            serviceNoticeStore?.noteServiceAnswered()
                            "success"
                        }
                        is AuthApiResult.Failure -> {
                            diagnosticsLogger(
                                "auth_logout_api_result result=failure code=${apiResult.code}"
                            )
                            if (apiResult.isPrimaryUnavailable()) {
                                unconfirmedPrimaryUnavailable = true
                                unconfirmedRetryAfterMillis =
                                    parseRetryAfterMillis(apiResult.responseHeaders, nowMillis)
                            }
                            "failure_code_${apiResult.code}"
                        }
                        null -> "failure_exception"
                    }
                session.rememberSelectedServer(serverSelectionMemory)
                sessionStore.clearSession(reason = "logout", source = "auth_data_source_logout")
                retireCapturedAvatarOwners(avatarRetirement, source = "logout")
                clearAccountImageCaches(source = "logout")
                clearAccountWebViewStorage(source = "logout")
                RaftShareSuggestionsHostProvider.clear("logout")
                VoiceDictationReusablePoolRegistry.clearAll("logout")
                // Tenny / #proj-deploy:#50: Settings > Log out ALWAYS clears this device's session
                // so the user is never trapped signed-in. On 503 primary_unavailable, keep only the
                // refresh token in memory to retry POST /auth/logout without an Authorization header
                // and surface the unconfirmed sign-out notice.
                if (unconfirmedPrimaryUnavailable && latestSession.refreshToken.isNotBlank()) {
                    serverSignOutRetry?.schedule(
                        apiBaseUrl = logoutBaseUrl,
                        refreshToken = latestSession.refreshToken,
                        firstRetryAfterMillis = unconfirmedRetryAfterMillis,
                    )
                    serviceNoticeStore?.noteSignedOutServerUnconfirmed()
                }
            } else {
                RaftAgentVoiceCallSessionLifecycle.endForSessionChange(accessToken = null)
                sessionStore.clearSession(reason = "logout", source = "auth_data_source_logout")
                retireCapturedAvatarOwners(avatarRetirement, source = "logout")
                clearAccountImageCaches(source = "logout")
                clearAccountWebViewStorage(source = "logout")
                RaftShareSuggestionsHostProvider.clear("logout")
                VoiceDictationReusablePoolRegistry.clearAll("logout")
            }
            diagnosticsLogger("auth_logout_cleared serverRevocation=$serverRevocation")
            SharedAuthResult.Success(Unit)
        }

    private suspend fun clearSessionAndRetireAvatarOwners(
        reason: String,
        source: String,
        revokePreviousSession: Boolean = false,
    ) {
        val previous = sessionStore.readSession()
        RaftAgentVoiceCallSessionLifecycle.endForSessionChange(
            accessToken =
                if (revokePreviousSession) {
                    previous?.accessToken?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                },
        )
        if (revokePreviousSession && previous != null) {
            revokeAuthSessionBestEffort(
                api = api,
                session = previous,
                timeoutMillis = bestEffortLogoutTimeoutMillis,
                diagnosticsLogger = diagnosticsLogger,
                source = source,
            )
        }
        val capture = captureAvatarOwnerRetirement(previous)
        sessionStore.clearSession(reason = reason, source = source)
        retireCapturedAvatarOwners(capture, source)
        clearAccountImageCaches(source)
        clearAccountWebViewStorage(source)
        RaftShareSuggestionsHostProvider.clear("session_cleared:$reason")
        VoiceDictationReusablePoolRegistry.clearAll("session_cleared:$reason")
    }

    private suspend fun replaceAuthenticatedSessionAndRetireChangedAccount(
        session: StoredAuthSession,
        source: String,
        isCurrent: () -> Boolean = { true },
        revokePreviousSession: Boolean = false,
    ): Boolean {
        val previous = sessionStore.readSession()
        val accountChanged = previous != null && previous.user.id.trim() != session.user.id.trim()
        val capture =
            previous
                ?.takeIf { accountChanged }
                ?.let(::captureAvatarOwnerRetirement)
        if (!isCurrent()) return false
        if (accountChanged) {
            // Hang up and dismiss any active or ended agent voice call BEFORE revoking or replacing
            // the prior session so `/stop` goes out as the prior account, never the incoming one (#20382).
            RaftAgentVoiceCallSessionLifecycle.endForSessionChange(
                accessToken = previous?.accessToken?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        if (revokePreviousSession && previous != null && !previous.sharesTokenWith(session)) {
            revokeAuthSessionBestEffort(
                api = api,
                session = previous,
                timeoutMillis = bestEffortLogoutTimeoutMillis,
                diagnosticsLogger = diagnosticsLogger,
                source = source,
            )
            if (!isCurrent()) return false
        }
        if (accountChanged) {
            if (!isCurrent()) return false
            // Clear and await previous account's WebView auth storage BEFORE persisting the new
            // session so async cleanup can never race and wipe the new account's injected token.
            clearAccountWebViewStorage(source)
            RaftShareSuggestionsHostProvider.clear("account_changed:$source")
            VoiceDictationReusablePoolRegistry.clearAll("account_changed:$source")
        }
        if (!sessionStore.replaceAuthenticatedSessionIfCurrent(session, isCurrent)) return false
        retireCapturedAvatarOwners(capture, source)
        if (accountChanged) {
            clearAccountImageCaches(source)
        }
        return true
    }

    /** The Coil image memory + disk caches hold the previous account's images; drop them. */
    private suspend fun clearAccountImageCaches(source: String) {
        runCatchingPreservingCancellation { RaftImageCacheHooks.clearImageCaches() }
            .onFailure { diagnosticsLogger("image_cache_clear result=failure source=$source") }
    }

    /** Persistent WebView storage holds the previous account's web access token; drop it. */
    private suspend fun clearAccountWebViewStorage(source: String) {
        runCatchingPreservingCancellation { clearWebViewAuthStorage() }
            .onFailure { diagnosticsLogger("webview_storage_clear result=failure source=$source") }
    }

    private fun captureAvatarOwnerRetirement(session: StoredAuthSession?): RaftAvatarOwnerRetirementCapture? =
        avatarCacheRuntime?.captureSessionRetirement(
            environmentId = avatarCacheEnvironmentId(),
            session = session
        )

    private suspend fun retireCapturedAvatarOwners(
        capture: RaftAvatarOwnerRetirementCapture?,
        source: String
    ) {
        val runtime = avatarCacheRuntime ?: return
        val captured = capture ?: return
        val receipt =
            runCatchingPreservingCancellation {
                runtime.retireOwners(captured, avatarCacheNativeCache)
            }
                .getOrElse {
                    diagnosticsLogger("avatar_cache_retire result=failure source=$source stage=exception")
                    return
                }
        when (receipt) {
            RaftAvatarCacheClearReceipt.Success ->
                diagnosticsLogger("avatar_cache_retire result=success source=$source owners=${captured.owners.size}")
            is RaftAvatarCacheClearReceipt.Failed ->
                diagnosticsLogger(
                    "avatar_cache_retire result=failure source=$source " +
                        "stages=${receipt.stages.joinToString(",") { it.name.lowercase() }}"
                )
        }
    }

    private suspend fun currentUserWithSession(
        session: StoredAuthSession,
        clearOnUnauthorized: Boolean,
        unauthorizedDeferral: MobileHttp401FailureDeferral? = null,
    ): SharedAuthResult<StoredAuthSession> {
        val currentUserResponse =
            if (unauthorizedDeferral != null) {
                withContext(unauthorizedDeferral) { api.currentUser(session.bearer()) }
            } else {
                api.currentUser(session.bearer())
            }
        val user =
            when (currentUserResponse) {
                is AuthApiResult.Success -> currentUserResponse.data
                is AuthApiResult.Failure -> {
                    if (currentUserResponse.code == 401) {
                        if (clearOnUnauthorized) {
                            val cleared =
                                sessionStore.clearSessionIfMatches(
                                    expectedAccountId = session.user.id,
                                    expectedAccessToken = session.accessToken,
                                    expectedRefreshToken = session.refreshToken,
                                    reason = "current_user_http_401",
                                    source = "auth_data_source_current_user",
                                )
                            if (!cleared) {
                                return sessionStore.readSession()
                                    ?.let { SharedAuthResult.Success(it) }
                                    ?: SharedAuthResult.Unauthenticated
                            }
                        }
                        return SharedAuthResult.Unauthenticated
                    }
                    return currentUserResponse.toSharedAuthFailure()
                }
            }
        // The server list is metadata on top of a user the server just confirmed. A slow /servers or
        // /servers/order used to hold the restore -- and the Home refresh and input it gates -- for the
        // full 30 s request timeout (Hands 79db9fe6). Past restoreServerListBudgetMillis the cached
        // list stands, exactly as when /servers fails; the next restore refreshes it.
        // #proj-mobile:#503: a restore right after another one (the metadata change the first one
        // wrote re-runs it) keeps the list that one fetched instead of asking for it again.
        val reusedAgeMillis =
            serverListFetchedAgeMillis(session.user.id)?.takeIf { it <= RAFT_SERVER_LIST_REUSE_MILLIS }
        var serversFetched = false
        val orderedServers =
            if (reusedAgeMillis != null) {
                diagnosticsLogger(
                    "auth_restore_server_list result=reused ageMs=$reusedAgeMillis servers=${session.servers.size}"
                )
                session.servers
            } else {
                withTimeoutOrNull(restoreServerListBudgetMillis) {
                    val servers =
                        when (val response = api.servers(session.bearer())) {
                            is AuthApiResult.Success -> response.data.also { serversFetched = true }
                            is AuthApiResult.Failure -> session.servers
                        }
                    val serverOrder = loadServerOrderOrNull(session.bearer(), source = "current_user")
                    // Without `servers/order` the list is not the account's as it is: the next restore asks again.
                    if (serverOrder == null) serversFetched = false
                    servers.orderedByServerOrder(serverOrder)
                } ?: session.servers.also {
                    serversFetched = false
                    diagnosticsLogger(
                        "auth_restore_server_list result=budget_exceeded budgetMs=$restoreServerListBudgetMillis " +
                            "fallback=cached servers=${it.size}"
                    )
                }
            }
        // Compute the fetched metadata (user + servers + validated selection). This is token-free;
        // its tokens are the captured `session`'s and are deliberately NOT persisted below.
        val metadata = session.copy(user = user).withValidatedServerSelection(orderedServers, serverSelectionMemory)
        // #466 fix: apply the metadata onto the store's LATEST session under the store lock, keeping
        // the LATEST tokens. The old `session.copy(user=user); saveSession(updated)` wrote back this
        // captured snapshot's tokens, clobbering a token the socket coordinator may have rotated in
        // between (the #466/#489 lost-update). `updateMetadata` reads-latest-in-lock and is fail-closed
        // against any token change, so it can never overwrite a concurrently-committed rotation.
        var persisted: StoredAuthSession? = null
        // expectedAccountId guards against a login switching accounts between our capture and this
        // write — never apply this account's metadata onto a different account's session (#466).
        sessionStore.updateMetadata(expectedAccountId = session.user.id) { latest ->
            latest.copy(
                user = metadata.user,
                servers = metadata.servers,
                selectedServerId = metadata.selectedServerId,
                selectedServerSlug = metadata.selectedServerSlug,
            ).also { persisted = it }
        }
        if (serversFetched && persisted != null) noteServerListFetched(session.user.id)
        // Session cleared concurrently (logout) → updateMetadata no-ops; do NOT revive it.
        return persisted?.let { SharedAuthResult.Success(it) } ?: SharedAuthResult.Unauthenticated
    }

    private fun serverListFetchedAgeMillis(accountId: String): Long? {
        val fetched = serverListFetched ?: return null
        if (fetched.accountId != accountId.trim()) return null
        return (nowMillis() - fetched.atMillis).takeIf { it >= 0L }
    }

    private fun noteServerListFetched(accountId: String) {
        serverListFetched = ServerListFetch(accountId.trim(), nowMillis())
    }

    private suspend fun loadServerOrderOrNull(authorization: String, source: String): List<String>? =
        when (val response = api.serverOrder(authorization)) {
            is AuthApiResult.Success -> {
                diagnosticsLogger("auth_server_order_result result=success source=$source orderCount=${response.data.serverOrder.size}")
                response.data.serverOrder
            }
            is AuthApiResult.Failure -> {
                diagnosticsLogger(
                    "auth_server_order_result result=failure source=$source http=${response.code} contract=${response.contractCode ?: "none"} fallback=servers_order"
                )
                null
            }
        }
}

@RaftCoreInternalApi suspend fun selectStoredAuthServer(
    sessionStore: RaftAuthSessionStore,
    expectedSession: StoredAuthSession,
    expectedSelectedServerId: String? = null,
    serverId: String,
    serverSelectionMemory: RaftAuthServerSelectionMemory? = null,
): SharedAuthResult<StoredAuthSession> {
    if (expectedSession.servers.none { it.id == serverId }) {
        return SharedAuthResult.Failure(
            SharedAuthErrorCode.Unknown,
            "Server not found.",
            display = Res.string.auth_error_server_not_found.desc()
        )
    }
    val updated =
        sessionStore.selectServerIfSessionMatches(
            expectedAccountId = expectedSession.user.id,
            expectedAccessToken = expectedSession.accessToken,
            expectedRefreshToken = expectedSession.refreshToken,
            expectedSelectedServerId = expectedSelectedServerId,
            serverId = serverId,
        ) ?: return SharedAuthResult.Unauthenticated
    updated.rememberSelectedServer(serverSelectionMemory)
    return SharedAuthResult.Success(updated)
}

private fun <T> AuthApiResult.Success<T>.toSharedAuthResult(): SharedAuthResult<T> = SharedAuthResult.Success(data)

private val BrowserMobileOAuthProviders = setOf("google", "github")
private val MobileOAuthProviders = BrowserMobileOAuthProviders + "apple"
private const val AUTH_ME_CONTRACT_MISMATCH = "auth_me_contract_mismatch"

private suspend fun StoredAuthSession.withValidatedServerSelection(
    servers: List<StoredAuthServer>,
    serverSelectionMemory: RaftAuthServerSelectionMemory?
): StoredAuthSession {
    val selected =
        selectedServerId?.let { selectedId -> servers.firstOrNull { it.id == selectedId } }
            ?: serverSelectionMemory?.readRememberedServerSelection(user)?.let { remembered ->
                servers.firstOrNull { it.id == remembered.serverId }
            }
    return copy(
        servers = servers,
        selectedServerId = selected?.id,
        selectedServerSlug = selected?.slug
    )
}

private suspend fun StoredAuthSession.rememberSelectedServer(serverSelectionMemory: RaftAuthServerSelectionMemory?) {
    val selectedId = selectedServerId?.takeIf { it.isNotBlank() } ?: return
    val selectedSlug = servers.firstOrNull { it.id == selectedId }?.slug ?: selectedServerSlug
    serverSelectionMemory?.saveRememberedServerSelection(
        user,
        StoredAuthServerSelection(serverId = selectedId, serverSlug = selectedSlug)
    )
}

private fun SharedAuthResult.Failure.isRecoverableRestoreFailure(): Boolean =
    code == SharedAuthErrorCode.Network ||
        code == SharedAuthErrorCode.Server ||
        (code == SharedAuthErrorCode.Unknown && message == AUTH_ME_CONTRACT_MISMATCH)

/**
 * Signed in, but a local setup [stage] failed. [SharedAuthResult.Failure.message] names the stage
 * and [detail] for logs; the user reads one sentence without either (stage ids are internal).
 */
@RaftCoreInternalApi fun loginStageFailure(stage: String, detail: String? = null): SharedAuthResult.Failure =
    SharedAuthResult.Failure(
        SharedAuthErrorCode.Unknown,
        buildString {
            append("Sign in succeeded, but Raft could not finish setup at ")
            append(stage)
            append(". Try again.")
            if (!detail.isNullOrBlank()) {
                append(" ")
                append(detail)
            }
        },
        display = Res.string.auth_error_sign_in_setup_failed.desc()
    )

private fun authNetworkUnavailableFailure(): SharedAuthResult.Failure =
    SharedAuthResult.Failure(
        SharedAuthErrorCode.Network,
        "Network unavailable. Check your connection.",
        display = Res.string.error_network_connection_failed.desc()
    )

/** The sign-in provider's name as its brand writes it, for copy ("Unable to link GitHub"). */
@RaftCoreInternalApi fun mobileOAuthProviderDisplayName(provider: String): String =
    when (provider.trim().lowercase()) {
        "google" -> "Google"
        "github" -> "GitHub"
        "apple" -> "Apple"
        else -> "Social"
    }

private fun Throwable.persistenceDiagnostics(): String =
    toPersistenceFailureDiagnostics().let { diagnostics ->
        "errorType=${diagnostics.errorType} sqliteCategory=${diagnostics.category} sqliteCode=${diagnostics.code ?: "none"}"
    }

private fun String.authDiagnosticsToken(): String =
    trim()
        .ifBlank { "empty" }
        .replace(Regex("""[^A-Za-z0-9_.:-]+"""), "_")
        .take(96)

private fun String?.authErrorDiagnostics(): String {
    if (isNullOrBlank()) return "errorKeys=none error=none serverCode=none"
    val body = this
    val parsed = runCatching { authJson.decodeFromString(JsonObject.serializer(), body) }.getOrNull()
        ?: return "errorKeys=unparseable error=unparseable serverCode=unparseable"
    val keys = parsed.keys.sorted().joinToString("|").ifBlank { "empty" }.authDiagnosticsToken()
    val error = parsed["error"]?.jsonPrimitive?.content?.authDiagnosticsToken() ?: "none"
    val code = parsed["code"]?.jsonPrimitive?.content?.authDiagnosticsToken() ?: "none"
    return "errorKeys=$keys error=$error serverCode=$code"
}

private fun String.authBodyDiagnostics(): String {
    val bytes = encodeToByteArray().size
    val element = runCatching { authJson.decodeFromString(JsonElement.serializer(), this) }.getOrNull()
        ?: return "bodyShape=unparseable bodyBytes=$bytes bodyKeys=none"
    return when (element) {
        is JsonObject -> {
            val keys = element.keys.sorted().joinToString("|").ifBlank { "empty" }.authDiagnosticsToken()
            "bodyShape=object bodyBytes=$bytes bodyKeys=$keys"
        }
        is JsonArray -> "bodyShape=array bodyBytes=$bytes bodyKeys=none"
        is JsonPrimitive -> "bodyShape=primitive bodyBytes=$bytes bodyKeys=none"
    }
}

/**
 * Typed auth/server boundary.
 *
 * Keep backend field-shape notes here rather than in separate API docs:
 * login/refresh require canonical `accessToken` and `refreshToken` fields,
 * current user is a user object at the response root, and server list is a
 * root JSON array. Legacy token aliases are intentionally rejected by tests.
 */
interface RaftAuthApi {
    suspend fun startAppLogin(returnUri: String, codeChallenge: String): AuthApiResult<AuthAppLoginStartResponse> = AuthApiResult.Failure(code = 501)
    suspend fun completeAppLogin(code: String, codeVerifier: String): AuthApiResult<AuthLoginResponse> = AuthApiResult.Failure(code = 501)
    suspend fun login(email: String, password: String): AuthApiResult<AuthLoginResponse>
    suspend fun completeSocialLogin(provider: String, bodyText: String): AuthApiResult<AuthSocialCompleteResponse>
    suspend fun fetchSocialAuthProviders(platform: String): AuthApiResult<Set<String>>
    suspend fun startNativeAppleMobileOAuth(
        mode: String,
        platform: String,
        appEnv: String,
        returnUri: String,
        codeChallenge: String,
        authorization: String? = null,
    ): AuthApiResult<AuthNativeAppleMobileOAuthStartResponse> = AuthApiResult.Failure(code = 501)
    suspend fun authorizeNativeAppleMobileOAuth(
        requestId: String,
        requestToken: String,
        authorizationCode: String,
        identityToken: String,
        authorization: String? = null,
    ): AuthApiResult<AuthNativeAppleMobileOAuthAuthorizationResponse> = AuthApiResult.Failure(code = 501)
    suspend fun startMobileOAuthLink(
        provider: String,
        returnUri: String,
        codeChallenge: String,
        authorization: String
    ): AuthApiResult<AuthMobileOAuthStartResponse>
    suspend fun completeMobileOAuthLink(
        provider: String,
        code: String,
        codeVerifier: String,
        authorization: String
    ): AuthApiResult<AuthMobileOAuthLinkCompleteResponse>
    suspend fun completeProfile(
        authorization: String,
        name: String,
        displayName: String
    ): AuthApiResult<StoredAuthUser> = AuthApiResult.Failure(code = 501)
    suspend fun resendVerification(authorization: String): AuthApiResult<Unit>
    suspend fun verifyEmail(token: String): AuthApiResult<Unit>
    suspend fun currentUser(authorization: String): AuthApiResult<StoredAuthUser>
    suspend fun refresh(refreshToken: String): AuthApiResult<AuthRefreshResponse>
    suspend fun refreshWithAttempt(
        refreshToken: String,
        attempt: AuthRefreshAttemptContext,
    ): AuthApiResult<AuthRefreshResponse> = refresh(refreshToken)
    suspend fun logout(refreshToken: String, authorization: String? = null): AuthApiResult<Unit>
    suspend fun servers(authorization: String): AuthApiResult<List<StoredAuthServer>>
    suspend fun serverOrder(authorization: String): AuthApiResult<ServerSwitcherOrderPreference>
    suspend fun createServer(authorization: String, bodyText: String): AuthApiResult<StoredAuthServer>
    suspend fun consumeQaBootstrap(request: QaBootstrapConsumeRequest): AuthApiResult<QaBootstrapConsumeResponse> =
        AuthApiResult.Failure(501)
    suspend fun readyQaBootstrap(ticketDigest: String, authorization: String, sessionGeneration: String): AuthApiResult<QaBootstrapReadyResponse> =
        AuthApiResult.Failure(501)
    suspend fun statusQaBootstrap(ticketDigest: String, authorization: String): AuthApiResult<QaBootstrapStatusResponse> =
        AuthApiResult.Failure(501)
}

class RaftAuthApiClient(
    private val transport: RaftAuthTransport,
    private val diagnosticsLogger: (String) -> Unit = {}
) : RaftAuthApi {
    override suspend fun login(email: String, password: String): AuthApiResult<AuthLoginResponse> =
        transport.login(authJson.encodeToString(AuthLoginRequestBody(email = email, password = password)))
            .mapAuthBody("auth_login_contract_mismatch", AuthLoginResponseDto.serializer(), diagnosticsLogger) { it.toDomain() }

    override suspend fun completeSocialLogin(
        provider: String,
        bodyText: String
    ): AuthApiResult<AuthSocialCompleteResponse> =
        transport.completeSocialLogin(provider, bodyText)
            .mapAuthBody(
                "auth_social_complete_contract_mismatch",
                AuthSocialCompleteResponseDto.serializer(),
                diagnosticsLogger
            ) {
                it.toDomain()
            }

    override suspend fun fetchSocialAuthProviders(platform: String): AuthApiResult<Set<String>> =
        transport.socialAuthProviders(platform)
            .mapAuthBody(
                "auth_social_providers_contract_mismatch",
                AuthSocialProvidersDto.serializer(),
                diagnosticsLogger
            ) { dto ->
                dto.providers
                    .filter { it.enabled }
                    .map { it.id.trim().lowercase() }
                    .filter { it.isNotBlank() }
                    .toSet()
            }

    override suspend fun startAppLogin(returnUri: String, codeChallenge: String): AuthApiResult<AuthAppLoginStartResponse> =
        transport.startAppLogin(authJson.encodeToString(AuthAppLoginStartBody(returnUri, codeChallenge)))
            .mapAuthBody("auth_app_login_start_contract_mismatch", AuthAppLoginStartResponse.serializer(), diagnosticsLogger) {
                it
            }

    override suspend fun completeAppLogin(code: String, codeVerifier: String): AuthApiResult<AuthLoginResponse> =
        transport.completeAppLogin(authJson.encodeToString(AuthAppLoginCompleteBody(code, codeVerifier)))
            .mapAuthBody("auth_app_login_complete_contract_mismatch", AuthLoginResponseDto.serializer(), diagnosticsLogger) { it.toDomain() }

    override suspend fun startNativeAppleMobileOAuth(
        mode: String,
        platform: String,
        appEnv: String,
        returnUri: String,
        codeChallenge: String,
        authorization: String?,
    ): AuthApiResult<AuthNativeAppleMobileOAuthStartResponse> =
        transport.startNativeAppleMobileOAuth(
            authJson.encodeToString(
                AuthNativeAppleMobileOAuthStartRequestBody(
                    mode = mode,
                    platform = platform,
                    appEnv = appEnv,
                    returnUri = returnUri,
                    codeChallenge = codeChallenge,
                    codeChallengeMethod = "S256",
                )
            ),
            authorization = authorization,
        ).mapAuthBody(
            "auth_native_apple_mobile_oauth_start_contract_mismatch",
            AuthNativeAppleMobileOAuthStartResponseDto.serializer(),
            diagnosticsLogger,
        ) {
            it.toDomain()
        }

    override suspend fun authorizeNativeAppleMobileOAuth(
        requestId: String,
        requestToken: String,
        authorizationCode: String,
        identityToken: String,
        authorization: String?,
    ): AuthApiResult<AuthNativeAppleMobileOAuthAuthorizationResponse> =
        transport.authorizeNativeAppleMobileOAuth(
            authJson.encodeToString(
                AuthNativeAppleMobileOAuthAuthorizationRequestBody(
                    requestId = requestId,
                    requestToken = requestToken,
                    authorizationCode = authorizationCode,
                    identityToken = identityToken,
                )
            ),
            authorization = authorization,
        ).mapAuthBody(
            "auth_native_apple_mobile_oauth_authorize_contract_mismatch",
            AuthNativeAppleMobileOAuthAuthorizationResponseDto.serializer(),
            diagnosticsLogger,
        ) {
            it.toDomain()
        }

    override suspend fun startMobileOAuthLink(
        provider: String,
        returnUri: String,
        codeChallenge: String,
        authorization: String
    ): AuthApiResult<AuthMobileOAuthStartResponse> =
        transport.startMobileOAuthLink(
            provider = provider,
            bodyText =
                authJson.encodeToString(
                    AuthMobileOAuthLinkStartRequestBody(
                        returnUri = returnUri,
                        codeChallenge = codeChallenge,
                        codeChallengeMethod = "S256"
                    )
                ),
            authorization = authorization
        ).mapAuthBody(
            "auth_mobile_oauth_link_start_contract_mismatch",
            AuthMobileOAuthStartResponseDto.serializer(),
            diagnosticsLogger
        ) {
            it.toDomain()
        }

    override suspend fun completeMobileOAuthLink(
        provider: String,
        code: String,
        codeVerifier: String,
        authorization: String
    ): AuthApiResult<AuthMobileOAuthLinkCompleteResponse> =
        transport.completeMobileOAuthLink(
            provider = provider,
            bodyText =
                authJson.encodeToString(
                    AuthMobileOAuthLinkCompleteRequestBody(
                        code = code,
                        codeVerifier = codeVerifier
                    )
                ),
            authorization = authorization
        ).mapAuthBody(
            "auth_mobile_oauth_link_complete_contract_mismatch",
            AuthMobileOAuthLinkCompleteResponseDto.serializer(),
            diagnosticsLogger
        ) {
            it.toDomain()
        }

    override suspend fun completeProfile(
        authorization: String,
        name: String,
        displayName: String
    ): AuthApiResult<StoredAuthUser> =
        transport.completeProfile(
            authorization,
            authJson.encodeToString(AuthCompleteProfileRequestBody(name = name, displayName = displayName))
        ).mapAuthBody(
            "auth_complete_profile_contract_mismatch",
            StoredAuthUser.serializer(),
            diagnosticsLogger
        ) { it }

    override suspend fun resendVerification(authorization: String): AuthApiResult<Unit> {
        val response = transport.resendVerification(authorization)
        if (!response.isSuccessful) return response.toAuthApiFailure()
        return response.mapAuthBody(
            "auth_resend_verification_contract_mismatch",
            AuthOkResponseDto.serializer(),
            diagnosticsLogger
        ) { Unit }
    }

    override suspend fun verifyEmail(token: String): AuthApiResult<Unit> {
        val response = transport.verifyEmail(authJson.encodeToString(AuthVerifyEmailRequestBody(token = token)))
        if (!response.isSuccessful) return response.toAuthApiFailure()
        return response.mapAuthBody(
            "auth_verify_email_contract_mismatch",
            AuthOkResponseDto.serializer(),
            diagnosticsLogger
        ) { Unit }
    }

    override suspend fun currentUser(authorization: String): AuthApiResult<StoredAuthUser> =
        transport.currentUser(authorization)
            .mapAuthBody(AUTH_ME_CONTRACT_MISMATCH, StoredAuthUser.serializer(), diagnosticsLogger) { it }

    override suspend fun refresh(refreshToken: String): AuthApiResult<AuthRefreshResponse> =
        transport.refresh(authJson.encodeToString(AuthRefreshRequestBody(refreshToken = refreshToken)))
            .mapAuthBody("auth_refresh_contract_mismatch", AuthRefreshResponseDto.serializer(), diagnosticsLogger) {
                it.toDomain()
            }

    override suspend fun refreshWithAttempt(
        refreshToken: String,
        attempt: AuthRefreshAttemptContext,
    ): AuthApiResult<AuthRefreshResponse> =
        transport.refreshWithAttempt(
            bodyText = authJson.encodeToString(AuthRefreshRequestBody(refreshToken = refreshToken)),
            attemptId = attempt.attemptId,
            installationId = attempt.installationId,
        ).mapAuthBody("auth_refresh_contract_mismatch", AuthRefreshResponseDto.serializer(), diagnosticsLogger) {
            it.toDomain()
        }

    override suspend fun logout(refreshToken: String, authorization: String?): AuthApiResult<Unit> {
        val normalizedRefreshToken = refreshToken.trim().takeIf { it.isNotEmpty() }
        val normalizedAuthorization = authorization?.trim()?.takeIf { it.isNotEmpty() }
        val response =
            transport.logout(
                bodyText = authJson.encodeToString(AuthLogoutRequestBody(refreshToken = normalizedRefreshToken)),
                authorization = normalizedAuthorization,
            )
        if (!response.isSuccessful) return response.toAuthApiFailure()
        return AuthApiResult.Success(Unit)
    }

    override suspend fun servers(authorization: String): AuthApiResult<List<StoredAuthServer>> =
        transport.servers(authorization)
            .mapAuthBody("servers_list_contract_mismatch", ListSerializer(StoredAuthServer.serializer()), diagnosticsLogger) { it }

    override suspend fun serverOrder(authorization: String): AuthApiResult<ServerSwitcherOrderPreference> =
        transport.serverOrder(authorization)
            .mapAuthBody("servers_order_contract_mismatch", AuthServerOrderResponseDto.serializer(), diagnosticsLogger) {
                it.toDomain()
            }

    override suspend fun createServer(authorization: String, bodyText: String): AuthApiResult<StoredAuthServer> =
        transport.createServer(authorization, bodyText)
            .mapAuthBody("server_create_contract_mismatch", StoredAuthServer.serializer(), diagnosticsLogger) { it }

    override suspend fun consumeQaBootstrap(request: QaBootstrapConsumeRequest): AuthApiResult<QaBootstrapConsumeResponse> =
        transport.consumeQaBootstrap(authJson.encodeToString(request))
            .mapAuthBody("qa_bootstrap_consume_contract_mismatch", QaBootstrapConsumeResponse.serializer(), diagnosticsLogger) { it }

    override suspend fun readyQaBootstrap(
        ticketDigest: String,
        authorization: String,
        sessionGeneration: String
    ): AuthApiResult<QaBootstrapReadyResponse> =
        transport.readyQaBootstrap(
            ticketDigest,
            authorization,
            authJson.encodeToString(QaBootstrapReadyRequest(sessionGeneration))
        ).mapAuthBody("qa_bootstrap_ready_contract_mismatch", QaBootstrapReadyResponse.serializer(), diagnosticsLogger) { it }

    override suspend fun statusQaBootstrap(
        ticketDigest: String,
        authorization: String
    ): AuthApiResult<QaBootstrapStatusResponse> =
        transport.statusQaBootstrap(ticketDigest, authorization)
            .mapAuthBody("qa_bootstrap_status_contract_mismatch", QaBootstrapStatusResponse.serializer(), diagnosticsLogger) { it }
}

sealed interface AuthApiResult<out T> {
    data class Success<T>(val data: T) : AuthApiResult<T>
    data class Failure(
        val code: Int,
        val errorBodyText: String? = null,
        val contractCode: String? = null,
        val traceId: String? = null,
        val responseHeaders: Map<String, List<String>> = emptyMap(),
        /** The transport's diagnostics of a request that got no status (#proj-mobile:#602), else null. */
        val transportDiagnostics: String? = null,
    ) : AuthApiResult<Nothing>
}

data class AuthLoginResponse(
    val user: StoredAuthUser,
    val accessToken: String,
    val refreshToken: String
)

@RaftCoreInternalApi const val QA_BOOTSTRAP_LOGIN_PROTOCOL = "qa-bootstrap-login/v1"

@Serializable
private data class AuthSocialProviderEntryDto(
    val id: String,
    val enabled: Boolean = false
)

@Serializable
private data class AuthSocialProvidersDto(
    val providers: List<AuthSocialProviderEntryDto> = emptyList()
)

@Serializable
data class QaBootstrapLoginEnvelope(
    val version: String,
    @kotlinx.serialization.SerialName("run_case_id") val runCaseId: String,
    val attempt: Int,
    @kotlinx.serialization.SerialName("ci_job_ref") val ciJobRef: String,
    @kotlinx.serialization.SerialName("principal_id") val principalId: String,
    @kotlinx.serialization.SerialName("server_id") val serverId: String,
    @kotlinx.serialization.SerialName("target_route") val targetRoute: String,
    @kotlinx.serialization.SerialName("application_id") val applicationId: String,
    @kotlinx.serialization.SerialName("signing_cert_sha256") val signingCertSha256: String,
    @kotlinx.serialization.SerialName("boot_generation") val bootGeneration: String,
    val user: StoredAuthUser,
    @kotlinx.serialization.SerialName("access_token") val accessToken: String,
    @kotlinx.serialization.SerialName("refresh_token") val refreshToken: String,
)

@Serializable
data class QaBootstrapConsumeRequest(
    val ticket: String,
    val applicationId: String,
    val signingCertSha256: String,
    val deviceBootGeneration: String
)

@Serializable
data class QaBootstrapBinding(
    val ticketDigest: String,
    val runCaseId: String,
    val attempt: Int,
    val ciJobRef: String,
    val principalId: String,
    val serverId: String,
    val sessionGeneration: String,
    val targetRoute: String,
    val consumedAt: String
)

@Serializable
data class QaBootstrapConsumeResponse(
    val user: StoredAuthUser,
    val accessToken: String,
    val refreshToken: String,
    val bootstrap: QaBootstrapBinding
)

@Serializable
private data class QaBootstrapReadyRequest(val sessionGeneration: String)

@Serializable
data class QaBootstrapStableReceipt(
    val version: String,
    val ticketDigest: String,
    val runCaseId: String,
    val attempt: Int,
    val ciJobRef: String,
    val principalId: String,
    val serverId: String,
    val sessionGeneration: String,
    val targetRoute: String,
    val applicationId: String,
    val signingCertSha256: String,
    val deviceBootGeneration: String,
    val serverReadyVersion: Int,
    val readyAtServer: String
)

@Serializable
data class QaBootstrapReadyResponse(
    val receiptId: String,
    val receiptDigest: String,
    val receipt: QaBootstrapStableReceipt
)

@Serializable
data class QaBootstrapStatusResponse(
    val status: String,
    val receiptId: String? = null,
    val receiptDigest: String? = null,
    val receipt: QaBootstrapStableReceipt? = null
)

private fun QaBootstrapStatusResponse.readyResponseOrNull(): QaBootstrapReadyResponse? {
    val id = receiptId ?: return null
    val digest = receiptDigest ?: return null
    val stable = receipt ?: return null
    return QaBootstrapReadyResponse(id, digest, stable)
}

private fun QaBootstrapReadyResponse.matchesFrozenBinding(metadata: StoredQaBootstrapMetadata): Boolean =
    receiptId.isNotBlank() &&
        receiptDigest.isNotBlank() &&
        (if (metadata.protocol == QA_BOOTSTRAP_LOGIN_PROTOCOL) {
             receipt.version == "qa-bootstrap-login-ready/v1" && receipt.serverReadyVersion == 0
         } else {
             receipt.version == "qa-bootstrap-ready/v1" && receipt.serverReadyVersion == 1
         }) &&
        receipt.readyAtServer.isNotBlank() &&
        receipt.ticketDigest == metadata.ticketDigest &&
        receipt.runCaseId == metadata.runCaseId &&
        receipt.attempt == metadata.attempt &&
        receipt.ciJobRef == metadata.ciJobRef &&
        receipt.principalId == metadata.principalId &&
        receipt.serverId == metadata.serverId &&
        receipt.sessionGeneration == metadata.sessionGeneration &&
        receipt.targetRoute == metadata.targetRoute &&
        receipt.applicationId == metadata.applicationId &&
        receipt.signingCertSha256 == metadata.signingCertSha256 &&
        receipt.deviceBootGeneration == metadata.deviceBootGeneration

private fun StoredQaBootstrapMetadata.localQaLoginReadyResponse(): QaBootstrapReadyResponse =
    QaBootstrapReadyResponse(
        receiptId = ticketDigest,
        receiptDigest = ticketDigest,
        receipt =
            QaBootstrapStableReceipt(
                version = "qa-bootstrap-login-ready/v1",
                ticketDigest = ticketDigest,
                runCaseId = runCaseId,
                attempt = attempt,
                ciJobRef = ciJobRef,
                principalId = principalId,
                serverId = serverId,
                sessionGeneration = sessionGeneration,
                targetRoute = targetRoute,
                applicationId = applicationId,
                signingCertSha256 = signingCertSha256,
                deviceBootGeneration = deviceBootGeneration,
                serverReadyVersion = 0,
                readyAtServer = "not-applicable",
            ),
    )

data class AuthSocialCompleteResponse(
    val accessToken: String,
    val refreshToken: String
)

data class AuthMobileOAuthStartResponse(
    val authorizationUrl: String,
    val requestId: String,
    val returnUri: String,
    val expiresAt: String
)

data class AuthNativeAppleMobileOAuthStartResponse(
    val requestId: String,
    val requestToken: String,
    val returnUri: String,
    val expiresAt: String,
)

data class AuthNativeAppleMobileOAuthAuthorizationResponse(
    val requestId: String,
    val handoffCode: String,
    val provider: String,
    val mode: String,
)

data class AuthMobileOAuthIdentity(
    val provider: String,
    val email: String?
)

data class AuthMobileOAuthLinkCompleteResponse(
    val provider: String,
    val mode: String,
    val returnUri: String,
    val identities: List<AuthMobileOAuthIdentity>
)

data class AuthRefreshResponse(
    val accessToken: String,
    val refreshToken: String
)

data class AuthRefreshAttemptContext(
    val attemptId: String,
    val installationId: String,
)

data class ServerSwitcherOrderPreference(
    val serverOrder: List<String>
)

data class AuthNetworkResponse(
    val code: Int,
    val bodyText: String?,
    val errorBodyText: String? = null,
    val responseHeaders: Map<String, List<String>> = emptyMap(),
    /** The transport's diagnostics (`engine=… kind=…`) of a request that got no status, else null. */
    val transportDiagnostics: String? = null,
) {
    val isSuccessful: Boolean
        get() = code in 200..299

    /** The server's `X-Trace-Id` header on this response, or null when unanswered/absent. */
    val traceId: String?
        get() = responseHeaders.raftResponseTraceIdOrNull()
}

sealed interface SharedAuthResult<out T> {
    data class Success<T>(val data: T) : SharedAuthResult<T>
    data object Unauthenticated : SharedAuthResult<Nothing>
    data class Failure(
        val code: SharedAuthErrorCode,
        /**
         * The server's own words, or the client's English for logs and diagnostics (and a few
         * internal ids callers compare against). Shown as-is only when [display] is null.
         */
        val message: String,
        /** A 403 `second_factor_step_up_required` (linking a sign-in method): what to step up with. */
        val secondFactorStepUp: SecondFactorStepUpChallenge? = null,
        /** The client's own copy for this failure, in the app language; null shows [message]. */
        val display: StringDesc? = null,
        /** The failed server response's `X-Trace-Id`, or null for local / unanswered failures. */
        val traceId: String? = null,
    ) : SharedAuthResult<Nothing>
}

/** What the user reads for [this]: the client's localized copy, else the server's message as sent. */
val SharedAuthResult.Failure.userMessage: StringDesc
    get() = display ?: message.desc()

sealed interface SharedEmailVerificationResult {
    data class Verified(val session: StoredAuthSession) : SharedEmailVerificationResult
    data object LoginRequired : SharedEmailVerificationResult
    data class RefreshPending(val message: String) : SharedEmailVerificationResult
    data class Failure(
        val code: SharedAuthErrorCode,
        val message: String,
        /** As [SharedAuthResult.Failure.display]. */
        val display: StringDesc? = null,
        /** The failed server response's `X-Trace-Id`, or null for local / unanswered failures. */
        val traceId: String? = null,
    ) : SharedEmailVerificationResult
}

/** As [SharedAuthResult.Failure.userMessage]. */
val SharedEmailVerificationResult.Failure.userMessage: StringDesc
    get() = display ?: message.desc()

enum class SharedAuthErrorCode {
    Validation,
    InvalidCredentials,
    Network,
    Server,
    LegalAcceptanceRequired,
    Unknown
}

@kotlinx.serialization.Serializable
data class AuthLoginRequestBody(
    val email: String,
    val password: String
)

@kotlinx.serialization.Serializable
data class AuthSocialCompleteRequestBody(
    val code: String? = null,
    val idToken: String? = null,
    val nonce: String? = null
)

@kotlinx.serialization.Serializable
data class AuthNativeAppleMobileOAuthStartRequestBody(
    val mode: String,
    val platform: String,
    val appEnv: String,
    val returnUri: String,
    val codeChallenge: String,
    val codeChallengeMethod: String,
)

@kotlinx.serialization.Serializable
data class AuthNativeAppleMobileOAuthAuthorizationRequestBody(
    val requestId: String,
    val requestToken: String,
    val authorizationCode: String,
    val identityToken: String,
)

@kotlinx.serialization.Serializable
data class AuthMobileOAuthLinkStartRequestBody(
    val returnUri: String,
    val codeChallenge: String,
    val codeChallengeMethod: String
)

@kotlinx.serialization.Serializable
data class AuthMobileOAuthLinkCompleteRequestBody(
    val code: String,
    val codeVerifier: String
)

@kotlinx.serialization.Serializable
data class AuthCompleteProfileRequestBody(
    val name: String,
    val displayName: String
)

@kotlinx.serialization.Serializable
private data class AuthVerifyEmailRequestBody(
    val token: String
)

@kotlinx.serialization.Serializable
data class AuthCreateServerRequestBody(
    val name: String,
    val slug: String? = null,
    val region: String? = null
)

@kotlinx.serialization.Serializable
data class AuthRefreshRequestBody(
    val refreshToken: String
)

@kotlinx.serialization.Serializable
data class AuthLogoutRequestBody(
    val refreshToken: String? = null
)

/**
 * A failed auth request as the user reads it. The server's `error` / `message` is shown as sent
 * (web `authServerErrorMessage` does the same) except for the codes web maps; without one, the
 * client's localized copy for the HTTP status. A contract code (a response the client could not
 * read) is for logs only.
 */
@RaftCoreInternalApi fun AuthApiResult.Failure.toSharedAuthFailure(): SharedAuthResult.Failure {
    val responseTraceId = if (code == 0) null else raftValidTraceIdOrNull(traceId)
    val errorDto = errorBodyText?.let { body ->
        runCatching { authJson.decodeFromString(AuthErrorBodyDto.serializer(), body) }.getOrNull()
    }
    val message = errorDto?.error?.takeIf { it.isNotBlank() }
        ?: errorDto?.message?.takeIf { it.isNotBlank() }
    parseSharedSecondFactorStepUpRequired(code, errorBodyText)?.let { challenge ->
        return SharedAuthResult.Failure(
            SharedAuthErrorCode.Unknown,
            challenge.serverMessage ?: message ?: SECOND_FACTOR_STEP_UP_REQUIRED_CODE,
            secondFactorStepUp = challenge,
            display = if (challenge.serverMessage == null && message == null) Res.string.auth_error_sign_in_failed.desc() else null,
            traceId = responseTraceId,
        )
    }
    // web authErrors.ts / refusal P3 (#16898): read refusal codes loosely from `code`, `errorCode`,
    // or legacy `error` so both the new envelope and old code-as-error bodies match cleanly.
    val refusalCode = errorDto?.refusalCodeOrNull()
    val incorrectCredentials =
        refusalCode == "AUTH_INVALID_CREDENTIALS" ||
            message == "Invalid email or password"
    val profileHandleDisplay =
        when (refusalCode) {
            "PROFILE_SETUP_NAME_CONFUSABLE" -> Res.string.auth_validation_username_confusable.desc()
            "PROFILE_SETUP_NAME_RESERVED" -> Res.string.auth_validation_username_reserved.desc()
            else -> null
        }
    return when {
        (code == 422 || code == 409) &&
            refusalCode in setOf("LEGAL_ACCEPTANCE_REQUIRED", "TERMS_CHANGED", "legal_acceptance_required") ->
            SharedAuthResult.Failure(
                SharedAuthErrorCode.LegalAcceptanceRequired,
                "Review and accept Raft's Terms of Service and Privacy Policy to continue.",
                display = Res.string.auth_error_legal_acceptance_required.desc(),
                traceId = responseTraceId,
            )
        contractCode != null ->
            SharedAuthResult.Failure(
                SharedAuthErrorCode.Unknown,
                contractCode,
                display = Res.string.auth_error_sign_in_failed.desc(),
                traceId = responseTraceId,
            )
        code == 0 ->
            SharedAuthResult.Failure(
                SharedAuthErrorCode.Network,
                message ?: "Network unavailable. Check your connection.",
                display = if (message == null) Res.string.error_network_connection_failed.desc() else null,
                traceId = null,
            )
        code == 400 ->
            SharedAuthResult.Failure(
                SharedAuthErrorCode.Validation,
                message ?: "Check the fields and try again.",
                display = profileHandleDisplay ?: if (message == null) Res.string.auth_error_check_fields.desc() else null,
                traceId = responseTraceId,
            )
        code == 401 ->
            SharedAuthResult.Failure(
                SharedAuthErrorCode.InvalidCredentials,
                message ?: "Email or password is incorrect.",
                display =
                    if (message == null || incorrectCredentials) Res.string.auth_error_incorrect_credentials.desc() else null,
                traceId = responseTraceId,
            )
        code in 500..599 ->
            SharedAuthResult.Failure(
                SharedAuthErrorCode.Server,
                message ?: "Raft is unavailable. Try again soon.",
                display = if (message == null) Res.string.error_server_unavailable.desc() else null,
                traceId = responseTraceId,
            )
        else ->
            SharedAuthResult.Failure(
                SharedAuthErrorCode.Unknown,
                message ?: "Sign in failed. Try again.",
                display =
                    when {
                        profileHandleDisplay != null -> profileHandleDisplay
                        incorrectCredentials -> Res.string.auth_error_incorrect_credentials.desc()
                        message == null -> Res.string.auth_error_sign_in_failed.desc()
                        else -> null
                    },
                traceId = responseTraceId,
            )
    }
}

private fun AuthNetworkResponse.toAuthApiFailure(): AuthApiResult.Failure =
    AuthApiResult.Failure(
        code = code,
        errorBodyText = errorBodyText,
        traceId = traceId,
        responseHeaders = responseHeaders,
        transportDiagnostics = transportDiagnostics.takeIf { code == 0 },
    )

private fun List<String>.authServerOrderDiagnosticsValue(): String =
    joinToString(separator = ",", prefix = "[", postfix = "]")

/**
 * Single-shot, typed decode of the response body.
 *
 * Mirrors the shared realtime mapper: success path decodes the whole body via
 * an explicit [KSerializer]; any deviation from the canonical server shape
 * (missing required field, wrong type, malformed JSON, non-2xx status) becomes
 * a [AuthApiResult.Failure] with the supplied contract code.
 *
 * Field names in the wire DTOs (see below) must match the server emit shape
 * exactly. No snake_case fallbacks, no alias chains.
 */
private inline fun <Wire, T> AuthNetworkResponse.mapAuthBody(
    contractCode: String,
    serializer: KSerializer<Wire>,
    diagnosticsLogger: (String) -> Unit = {},
    crossinline transform: (Wire) -> T,
): AuthApiResult<T> {
    if (!isSuccessful) return toAuthApiFailure()
    val body = bodyText?.takeIf { it.isNotBlank() }
        ?: return AuthApiResult.Failure(code = code, contractCode = contractCode, traceId = traceId).also {
            diagnosticsLogger("auth_contract_mismatch contract=$contractCode http=$code bodyShape=missing bodyBytes=0")
        }
    val wire = try {
        authJson.decodeFromString(serializer, body)
    } catch (error: SerializationException) {
        diagnosticsLogger(
            "auth_contract_mismatch contract=$contractCode http=$code " +
                "${body.authBodyDiagnostics()} errorType=${error.safeDiagnosticsType()}"
        )
        return AuthApiResult.Failure(code = code, contractCode = contractCode, traceId = traceId)
    }
    return AuthApiResult.Success(transform(wire))
}

// ── Wire DTOs ──
// Source of truth: packages/server/src/routes/auth.ts and
// packages/server/src/services/userService.ts. Field names mirror the server's
// JSON emit shape exactly.

@Serializable
private data class AuthLoginResponseDto(
    val user: StoredAuthUser,
    val accessToken: String,
    val refreshToken: String,
)

private fun AuthLoginResponseDto.toDomain(): AuthLoginResponse =
    AuthLoginResponse(user = user, accessToken = accessToken, refreshToken = refreshToken)

@Serializable
private data class AuthSocialCompleteResponseDto(
    val accessToken: String,
    val refreshToken: String,
)

private fun AuthSocialCompleteResponseDto.toDomain(): AuthSocialCompleteResponse =
    AuthSocialCompleteResponse(accessToken = accessToken, refreshToken = refreshToken)

@Serializable
private data class AuthMobileOAuthStartResponseDto(
    val authorizationUrl: String,
    val requestId: String,
    val returnUri: String,
    val expiresAt: String,
)

private fun AuthMobileOAuthStartResponseDto.toDomain(): AuthMobileOAuthStartResponse =
    AuthMobileOAuthStartResponse(
        authorizationUrl = authorizationUrl,
        requestId = requestId,
        returnUri = returnUri,
        expiresAt = expiresAt
    )

@Serializable
private data class AuthNativeAppleMobileOAuthStartResponseDto(
    val requestId: String,
    val requestToken: String,
    val returnUri: String,
    val expiresAt: String,
)

private fun AuthNativeAppleMobileOAuthStartResponseDto.toDomain(): AuthNativeAppleMobileOAuthStartResponse =
    AuthNativeAppleMobileOAuthStartResponse(
        requestId = requestId,
        requestToken = requestToken,
        returnUri = returnUri,
        expiresAt = expiresAt,
    )

@Serializable
private data class AuthNativeAppleMobileOAuthAuthorizationResponseDto(
    val requestId: String,
    val handoffCode: String,
    val provider: String,
    val mode: String,
)

private fun AuthNativeAppleMobileOAuthAuthorizationResponseDto.toDomain(): AuthNativeAppleMobileOAuthAuthorizationResponse =
    AuthNativeAppleMobileOAuthAuthorizationResponse(
        requestId = requestId,
        handoffCode = handoffCode,
        provider = provider,
        mode = mode,
    )

@Serializable
private data class AuthMobileOAuthLinkIdentityDto(
    val provider: String,
    val providerEmail: String? = null,
    val email: String? = null
)

@Serializable
private data class AuthMobileOAuthLinkCompleteResponseDto(
    val provider: String,
    val mode: String,
    val returnUri: String,
    val identities: List<AuthMobileOAuthLinkIdentityDto> = emptyList()
)

private fun AuthMobileOAuthLinkCompleteResponseDto.toDomain(): AuthMobileOAuthLinkCompleteResponse =
    AuthMobileOAuthLinkCompleteResponse(
        provider = provider,
        mode = mode,
        returnUri = returnUri,
        identities =
            identities.map {
                AuthMobileOAuthIdentity(
                    provider = it.provider,
                    email = it.providerEmail?.takeIf { email -> email.isNotBlank() }
                        ?: it.email?.takeIf { email -> email.isNotBlank() }
                )
            }
    )

@Serializable
private data class AuthServerOrderResponseDto(
    val serverOrder: List<String> = emptyList()
)

private fun AuthServerOrderResponseDto.toDomain(): ServerSwitcherOrderPreference =
    ServerSwitcherOrderPreference(serverOrder = serverOrder)

@Serializable
private data class AuthRefreshResponseDto(
    val accessToken: String,
    val refreshToken: String,
)

private fun AuthRefreshResponseDto.toDomain(): AuthRefreshResponse =
    AuthRefreshResponse(accessToken = accessToken, refreshToken = refreshToken)

@Serializable
private data class AuthOkResponseDto(
    val ok: Boolean = true,
    val message: String? = null,
)

@Serializable
private data class AuthErrorBodyDto(
    val error: String? = null,
    val message: String? = null,
    /** Any JSON shape: a non-string `code` must not fail the decode and drop [error]. */
    val code: JsonElement? = null,
    /** Refusal envelope alias beside `code`; tolerates non-string shapes like [code]. */
    val errorCode: JsonElement? = null,
)

private fun AuthErrorBodyDto.refusalCodeOrNull(): String? =
    looseRefusalCode(
        code = (code as? JsonPrimitive)?.takeIf { it.isString }?.content,
        errorCode = (errorCode as? JsonPrimitive)?.takeIf { it.isString }?.content,
        error = error,
    )

private fun StoredAuthSession.bearer(): String = "Bearer $accessToken"

private fun List<StoredAuthServer>.upsert(server: StoredAuthServer): List<StoredAuthServer> =
    filterNot { it.id == server.id } + server

private fun List<StoredAuthServer>.orderedByServerOrder(serverOrder: List<String>?): List<StoredAuthServer> {
    if (serverOrder.isNullOrEmpty() || size < 2) return this
    val byId = associateBy { it.id }
    val seen = mutableSetOf<String>()
    val ordered =
        serverOrder.mapNotNull { id ->
            byId[id]?.takeIf { seen.add(it.id) }
        }
    if (ordered.isEmpty()) return this
    return ordered + filterNot { it.id in seen }
}

@Serializable
data class AuthAppLoginStartResponse(val requestId: String, val loginUrl: String, val expiresAt: String)
@Serializable
private data class AuthAppLoginStartBody(val returnUri: String, val codeChallenge: String)
@Serializable
private data class AuthAppLoginCompleteBody(val code: String, val codeVerifier: String)

/** How long a session restore waits for /servers + /servers/order before keeping the cached list. */
@RaftCoreInternalApi const val RESTORE_SERVER_LIST_BUDGET_MILLIS: Long = 4_000L

/**
 * #proj-mobile:#503: how long a server list fetched from the server answers a later restore, or a
 * caller of [SharedAuthDataSource.loadServers] that allows reuse (the server panel), instead of
 * `servers` + `servers/order` again. Flows that change the list always ask.
 */
@RaftCoreInternalApi const val RAFT_SERVER_LIST_REUSE_MILLIS: Long = 15_000L

private data class ServerListFetch(val accountId: String, val atMillis: Long)

/**
 * Bounded timeout for best-effort `POST /api/auth/logout` before clearing or replacing a prior
 * session (API environment switch or login while already holding a live session), so an offline
 * or unresponsive custom/self-hosted server never blocks the user.
 */
const val BEST_EFFORT_LOGOUT_TIMEOUT_MILLIS: Long = 5_000L

suspend fun revokeAuthSessionBestEffort(
    api: RaftAuthApi,
    session: StoredAuthSession,
    timeoutMillis: Long = BEST_EFFORT_LOGOUT_TIMEOUT_MILLIS,
    diagnosticsLogger: (String) -> Unit = {},
    source: String = "best_effort",
): String =
    withContext(NonCancellable) {
        val bearerAuthorization =
            session.accessToken.trim().takeIf { it.isNotEmpty() }?.let { "Bearer $it" }
        val outcome =
            withTimeoutOrNull(timeoutMillis) {
                when (
                    val apiResult =
                        runCatchingPreservingCancellation {
                            api.logout(
                                refreshToken = session.refreshToken,
                                authorization = bearerAuthorization,
                            )
                        }.getOrElse { throwable ->
                            diagnosticsLogger(
                                "auth_logout_api_result result=error source=$source " +
                                    "errorType=${throwable.safeDiagnosticsType()}"
                            )
                            null
                        }
                ) {
                    is AuthApiResult.Success -> {
                        diagnosticsLogger("auth_logout_api_result result=success source=$source")
                        "success"
                    }
                    is AuthApiResult.Failure -> {
                        diagnosticsLogger(
                            "auth_logout_api_result result=failure code=${apiResult.code} source=$source"
                        )
                        "failure_code_${apiResult.code}"
                    }
                    null -> "failure_exception"
                }
            }
        if (outcome == null) {
            diagnosticsLogger(
                "auth_logout_api_result result=timeout timeoutMs=$timeoutMillis source=$source"
            )
            "failure_timeout"
        } else {
            outcome
        }
    }

suspend fun revokeAuthSessionAtBaseUrlBestEffort(
    apiBaseUrl: String,
    session: StoredAuthSession,
    timeoutMillis: Long = BEST_EFFORT_LOGOUT_TIMEOUT_MILLIS,
    diagnosticsLogger: (String) -> Unit = {},
    source: String = "api_environment_changed",
    transportFactory: (String) -> RaftAuthTransport = { baseUrl ->
        SharedRaftAuthTransport(baseUrl = baseUrl, warningLogger = diagnosticsLogger)
    },
): String =
    withContext(NonCancellable) {
        val normalizedBaseUrl = apiBaseUrl.trim()
        if (normalizedBaseUrl.isEmpty()) {
            diagnosticsLogger("auth_logout_api_result result=skipped_blank_base_url source=$source")
            return@withContext "skipped_blank_base_url"
        }
        val api =
            runCatchingPreservingCancellation {
                RaftAuthApiClient(
                    transport = transportFactory(normalizedBaseUrl),
                    diagnosticsLogger = diagnosticsLogger,
                )
            }.getOrElse { throwable ->
                diagnosticsLogger(
                    "auth_logout_api_result result=error source=$source " +
                        "errorType=${throwable.safeDiagnosticsType()}"
                )
                return@withContext "failure_exception"
            }
        revokeAuthSessionBestEffort(
            api = api,
            session = session,
            timeoutMillis = timeoutMillis,
            diagnosticsLogger = diagnosticsLogger,
            source = source,
        )
    }

suspend fun clearRaftWebViewAuthStorageBestEffort(
    diagnosticsLogger: (String) -> Unit = {},
    source: String = "best_effort",
) {
    withContext(NonCancellable) {
        runCatchingPreservingCancellation {
            RaftWebViewAuthStorageHooks.clearAuthStorage?.invoke()
        }.onFailure {
            diagnosticsLogger("webview_storage_clear result=failure source=$source")
        }
    }
}

private fun StoredAuthSession.sharesTokenWith(other: StoredAuthSession): Boolean =
    (refreshToken.isNotBlank() && refreshToken == other.refreshToken) ||
        (accessToken.isNotBlank() && accessToken == other.accessToken)
