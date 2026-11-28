package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ServerId

/**
 * task #788: declared ceiling for how many times [RaftNetworkAuthMiddleware]
 * invokes the request block — the first attempt plus at most one retry after
 * a 401 refresh (no loop exists in `request`). The streaming-upload scheduler
 * backstop derives from this; a behavior test pins the implementation to it.
 */
@RaftCoreInternalApi const val RAFT_AUTH_MAX_REQUEST_ATTEMPTS = 2

@RaftCoreInternalApi class RaftNetworkAuthMiddleware(
    private val sessionStore: RaftAuthSessionStore,
    authApi: RaftAuthApi,
    logger: (String) -> Unit = {},
    warningLogger: (String) -> Unit = {},
    criticalLogger: (String) -> Unit = warningLogger,
    private val terminalAuthLossReporter: suspend (StoredAuthSession, String) -> Unit = { _, _ -> },
    private val environmentIdProvider: () -> String = { "" },
) {
    private val refreshCoordinator =
        SharedAuthRefreshCoordinator(
            sessionStore = sessionStore,
            authApi = authApi,
            clockMillis = { defaultNowMillis() },
            logger = logger,
            warningLogger = warningLogger,
            criticalLogger = criticalLogger
        )

    suspend fun request(
        serverIdOverride: ServerId? = null,
        expectedAuthority: RaftExpectedAuthBinding? = null,
        caller: String = "shared_network",
        capturedServerScope: RaftCapturedServerScope? = null,
        requireServerId: Boolean = true,
        block: suspend (RaftAuthenticatedRequestContext) -> HomeNetworkResponse
    ): HomeNetworkResponse {
        val session = sessionStore.readSession()
            ?: return sessionExpiredResponse()
        if (
            serverIdOverride == null &&
                capturedServerScope != null &&
                session.user.id.trim() != capturedServerScope.accountId.trim()
        ) {
            return authorityChangedResponse()
        }
        val serverId =
            if (requireServerId) {
                (serverIdOverride?.value ?: capturedServerScope?.serverId?.value ?: session.currentServerId).orEmpty()
            } else {
                ""
            }
        if (
            expectedAuthority != null &&
                !session.matchesExpectedAuthority(
                    expectedAuthority,
                    serverId,
                    environmentIdProvider(),
                )
        ) {
            return authorityChangedResponse()
        }
        if (session.accessToken.isBlank() || (requireServerId && serverId.isBlank())) {
            return sessionExpiredResponse()
        }

        val first = block(session.toRequestContext(serverId))
        if (expectedAuthority != null && !expectedAuthority.isCurrent(serverIdOverride)) {
            return authorityChangedResponse()
        }
        if (!first.requiresTokenRefresh()) return first

        val refreshed =
            when (
                val result =
                    refreshAfterUnauthorized(
                        failedSession = session,
                        clearOnUnauthorized = false,
                        reason = "http_401",
                        caller = caller
                    )
            ) {
                is SharedAuthRefreshResult.Success -> result.session
                is SharedAuthRefreshResult.Failure -> {
                    // Refusal P3 B2 (slock #16902): only 401 is terminal session loss; a 403
                    // keeps the session and surfaces the refusal response to the caller.
                    if (result.response.code == 401) {
                        terminalAuthLossReporter(session, caller)
                    } else {
                        return result.response.toNetworkResponse()
                    }
                    null
                }
                SharedAuthRefreshResult.Unavailable -> {
                    terminalAuthLossReporter(session, caller)
                    null
                }
            }
        if (refreshed == null) {
            return first.asSessionExpired()
        }
        // Keep the server id captured for this request across 401 refresh retries (#proj-mobile:#418),
        // rather than re-reading refreshed.currentServerId after a concurrent server switch.
        val retryServerId = serverId
        if (
            expectedAuthority != null &&
                !refreshed.matchesExpectedAuthority(
                    expectedAuthority,
                    retryServerId,
                    environmentIdProvider(),
                )
        ) {
            return authorityChangedResponse()
        }
        if (refreshed.user.id.trim() != session.user.id.trim()) {
            return authorityChangedResponse()
        }
        if (refreshed.accessToken.isBlank() || (requireServerId && retryServerId.isBlank())) {
            return first.asSessionExpired()
        }

        val retry = block(refreshed.toRequestContext(retryServerId))
        if (expectedAuthority != null && !expectedAuthority.isCurrent(serverIdOverride)) {
            return authorityChangedResponse()
        }
        if (retry.requiresTokenRefresh()) {
            terminalAuthLossReporter(refreshed, caller)
            return retry.asSessionExpired()
        }
        return retry
    }

    @RaftCoreInternalApi suspend fun refreshAfterUnauthorized(
        failedSession: StoredAuthSession,
        clearOnUnauthorized: Boolean,
        reason: String,
        caller: String
    ): SharedAuthRefreshResult =
        refreshCoordinator.refreshSession(
            failedAccessToken = failedSession.accessToken,
            failedRefreshToken = failedSession.refreshToken,
            clearOnUnauthorized = clearOnUnauthorized,
            clearSource = "network_auth_middleware:${caller.toSafeAuthRefreshDiagnosticsToken()}",
            reason = reason,
            caller = caller
        )

    private fun StoredAuthSession.toRequestContext(serverId: String): RaftAuthenticatedRequestContext =
        RaftAuthenticatedRequestContext(
            accessToken = accessToken,
            authorization = "Bearer $accessToken",
            serverId = serverId
        )

    private suspend fun RaftExpectedAuthBinding.isCurrent(
        serverIdOverride: ServerId?,
    ): Boolean {
        val current = sessionStore.readSession() ?: return false
        val currentServerId = (serverIdOverride?.value ?: current.currentServerId).orEmpty()
        return current.matchesExpectedAuthorityIdentity(this, currentServerId, environmentIdProvider())
    }

}

@RaftCoreInternalApi data class RaftAuthenticatedRequestContext(
    val accessToken: String,
    val authorization: String,
    val serverId: String
)

/**
 * Active account and server captured when a network call is initiated, so queued dispatches
 * and 401 refresh retries stay bound to the originating server without leaking across accounts.
 */
@RaftCoreInternalApi data class RaftCapturedServerScope(
    val accountId: String,
    val serverId: ServerId,
)

/** Transient request witness. Never persist or log its token fields. */
@RaftCoreInternalApi data class RaftExpectedAuthBinding(
    val accountId: String,
    val accessToken: String,
    val refreshToken: String,
    val serverId: String,
    /**
     * The API environment captured with the session witness.  The empty default is retained only
     * for old non-route unit fixtures; production capture/bound transport rejects it.  A bound
     * operation must always carry a normalized, non-blank environment id.
     */
    val environmentId: String = "",
)

@RaftCoreInternalApi fun StoredAuthSession.matchesExpectedAuthority(
    expected: RaftExpectedAuthBinding,
    effectiveServerId: String,
    effectiveEnvironmentId: String? = null,
): Boolean =
    user.id.trim() == expected.accountId.trim() &&
        accessToken == expected.accessToken &&
        refreshToken == expected.refreshToken &&
        currentServerId?.trim() == expected.serverId.trim() &&
        effectiveServerId.trim() == expected.serverId.trim() &&
        expected.environmentId.normalizedEnvironmentId().let { expectedEnvironment ->
            val effectiveEnvironment = effectiveEnvironmentId?.normalizedEnvironmentId().orEmpty()
            // A production/bound witness must carry an environment and must be compared against
            // one at every request boundary.  The blank/blank arm is retained solely for legacy
            // unbound unit fixtures which predate environment-aware authority; a missing live
            // environment never satisfies a non-blank witness.
            if (expectedEnvironment.isBlank()) {
                effectiveEnvironment.isBlank()
            } else {
                effectiveEnvironment == expectedEnvironment
            }
        }

/**
 * Post-request re-check of a successful transport: guard on identity (account + server +
 * environment), not the access/refresh token. A 401 inside the request block triggers a token
 * rotation through [SharedAuthRefreshCoordinator] and the retry already returns fresh data;
 * comparing tokens here would discard that successful result as auth_authority_changed — the same
 * failure shape task #302 fixed in SharedActivityStore.requestSessionStillCurrent.
 *
 * Only the two post-transport re-checks in [RaftNetworkAuthMiddleware.request] use this; the
 * pre-request and post-refresh gates still run the full [matchesExpectedAuthority] witness so a
 * refreshed session can never replay an old bound mutation.
 */
@RaftCoreInternalApi fun StoredAuthSession.matchesExpectedAuthorityIdentity(
    expected: RaftExpectedAuthBinding,
    effectiveServerId: String,
    effectiveEnvironmentId: String? = null,
): Boolean =
    user.id.trim() == expected.accountId.trim() &&
        currentServerId?.trim() == expected.serverId.trim() &&
        effectiveServerId.trim() == expected.serverId.trim() &&
        expected.environmentId.normalizedEnvironmentId().let { expectedEnvironment ->
            val effectiveEnvironment = effectiveEnvironmentId?.normalizedEnvironmentId().orEmpty()
            if (expectedEnvironment.isBlank()) {
                effectiveEnvironment.isBlank()
            } else {
                effectiveEnvironment == expectedEnvironment
            }
        }

private const val SESSION_EXPIRED_ERROR = """{"error":"session_expired"}"""
private const val AUTHORITY_CHANGED_ERROR = """{"error":"auth_authority_changed"}"""

private fun sessionExpiredResponse(): HomeNetworkResponse =
    HomeNetworkResponse(code = 401, bodyText = null, errorBodyText = SESSION_EXPIRED_ERROR)

private fun authorityChangedResponse(): HomeNetworkResponse =
    HomeNetworkResponse(code = 409, bodyText = null, errorBodyText = AUTHORITY_CHANGED_ERROR)

private fun HomeNetworkResponse.requiresTokenRefresh(): Boolean =
    code == 401 || errorBodyText.isExpiredTokenText()

private fun String?.isExpiredTokenText(): Boolean {
    val normalized = this?.lowercase().orEmpty()
    return normalized.contains("expiredtoken") ||
        normalized.contains("expired_token") ||
        normalized.contains("token_expired") ||
        normalized.contains("jwt expired")
}

private fun HomeNetworkResponse.asSessionExpired(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 401,
        bodyText = null,
        errorBodyText = errorBodyText.takeUnless { it.isNullOrBlank() } ?: SESSION_EXPIRED_ERROR,
        transportDiagnostics = transportDiagnostics,
        responseHeaders = responseHeaders
    )

private fun AuthApiResult.Failure.toNetworkResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = code,
        bodyText = null,
        errorBodyText = errorBodyText,
        responseHeaders = traceId?.let { mapOf("X-Trace-Id" to listOf(it)) } ?: emptyMap(),
    )
