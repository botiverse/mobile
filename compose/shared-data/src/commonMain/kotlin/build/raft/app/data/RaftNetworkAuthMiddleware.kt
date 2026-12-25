package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ServerId
import kotlinx.coroutines.withContext

/**
 * task #788: declared ceiling for how many times [RaftNetworkAuthMiddleware]
 * invokes the request block — the first attempt plus at most one retry after
 * a 401 refresh (no loop exists in `request`). The streaming-upload scheduler
 * backstop derives from this; a behavior test pins the implementation to it.
 */
@RaftCoreInternalApi const val RAFT_AUTH_MAX_REQUEST_ATTEMPTS = 2

/**
 * Proactive refresh lead ahead of JWT `exp` (`#proj-mobile:#269`). When returning to foreground
 * after the access token expired in background, refreshing once proactively through the
 * single-flight [SharedAuthRefreshCoordinator] avoids firing a burst of guaranteed-401 requests.
 */
@RaftCoreInternalApi const val RAFT_AUTH_PROACTIVE_REFRESH_LEAD_MILLIS = 15_000L

@RaftCoreInternalApi sealed interface RaftProactiveRefreshResult {
    /** Proceed with [session]; [refreshed] is true when the access token rotated to a fresher one. */
    data class Proceed(val session: StoredAuthSession, val refreshed: Boolean) : RaftProactiveRefreshResult

    /** Another account signed in concurrently while refreshing. */
    data object AuthorityChanged : RaftProactiveRefreshResult

    /** Terminal auth loss (401 from refresh, unavailable refresh, or blank refreshed access token). */
    data object Unauthorized : RaftProactiveRefreshResult

    /** Non-401 refresh failure that should be surfaced (403 refusal, or failure when proven expired). */
    data class Failure(val response: AuthApiResult.Failure) : RaftProactiveRefreshResult
}

@RaftCoreInternalApi class RaftNetworkAuthMiddleware(
    private val sessionStore: RaftAuthSessionStore,
    authApi: RaftAuthApi,
    logger: (String) -> Unit = {},
    warningLogger: (String) -> Unit = {},
    criticalLogger: (String) -> Unit = warningLogger,
    private val terminalAuthLossReporter: suspend (StoredAuthSession, String) -> Unit = { _, _ -> },
    private val environmentIdProvider: () -> String = { "" },
    private val accessTokenClock: RaftAccessTokenClock = ProcessRaftAccessTokenClock,
    private val nowMillis: () -> Long = { ProcessRaftDatetimeFoundationOwner.nowEpochMillis() },
    private val accessTokenClockProvider: () -> RaftAccessTokenClock = { accessTokenClock },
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

    /**
     * Single-flight proactive JWT refresh shared by [request] and [SharedAuthDataSource]
     * (`#proj-mobile:#269`, `#raft-feature-flag:#49`).
     *
     * Refreshes ahead of the first HTTP attempt when the stored JWT is proven expired, expiring
     * within [RAFT_AUTH_PROACTIVE_REFRESH_LEAD_MILLIS], or cold-start expired on an uncalibrated
     * clock (with single-shot fallback if an uncalibrated refresh fails transiently).
     */
    @RaftCoreInternalApi suspend fun refreshProactivelyIfNeeded(
        session: StoredAuthSession,
        clearOnUnauthorized: Boolean,
        caller: String,
    ): RaftProactiveRefreshResult {
        if (session.refreshToken.isBlank()) {
            return RaftProactiveRefreshResult.Proceed(session, refreshed = false)
        }
        val tokenClock = accessTokenClockProvider()
        val now = nowMillis()
        val tokenTimes = parseRaftAccessTokenTimes(session.accessToken)
            ?: return RaftProactiveRefreshResult.Proceed(session, refreshed = false)
        val remaining = tokenClock.remainingMillis(session.accessToken, now)
        val provenExpired = remaining != null && remaining <= 0L
        val expiringSoon = remaining != null && remaining <= RAFT_AUTH_PROACTIVE_REFRESH_LEAD_MILLIS
        val uncalibratedColdExpired =
            !tokenClock.offsetKnown &&
                tokenTimes.issuedAtMs != null &&
                now >= tokenTimes.expiresAtMs - RAFT_AUTH_PROACTIVE_REFRESH_LEAD_MILLIS &&
                !tokenClock.hasUncalibratedProactiveFailure(session.accessToken)
        if (!expiringSoon && !uncalibratedColdExpired) {
            return RaftProactiveRefreshResult.Proceed(session, refreshed = false)
        }
        return when (
            val result =
                refreshAfterUnauthorized(
                    failedSession = session,
                    clearOnUnauthorized = clearOnUnauthorized,
                    reason = "proactive_expired",
                    caller = caller,
                )
        ) {
            is SharedAuthRefreshResult.Success -> {
                val refreshed = result.session
                when {
                    refreshed.user.id.trim() != session.user.id.trim() -> RaftProactiveRefreshResult.AuthorityChanged
                    refreshed.accessToken.isBlank() -> RaftProactiveRefreshResult.Unauthorized
                    else ->
                        RaftProactiveRefreshResult.Proceed(
                            session = refreshed,
                            refreshed = refreshed.accessToken != session.accessToken,
                        )
                }
            }
            is SharedAuthRefreshResult.Failure -> {
                when {
                    result.response.code == 401 -> RaftProactiveRefreshResult.Unauthorized
                    result.response.code == 403 -> RaftProactiveRefreshResult.Failure(result.response)
                    provenExpired -> RaftProactiveRefreshResult.Failure(result.response)
                    else -> {
                        if (uncalibratedColdExpired) {
                            tokenClock.recordUncalibratedProactiveFailure(session.accessToken)
                        }
                        RaftProactiveRefreshResult.Proceed(session, refreshed = false)
                    }
                }
            }
            SharedAuthRefreshResult.Unavailable -> RaftProactiveRefreshResult.Unauthorized
        }
    }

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
                !session.matchesExpectedAuthorityForRequest(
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

        // Proactive single-flight refresh when the stored JWT access token is already expired or
        // about to expire (#proj-mobile:#269). Skipped for strict single-mutation witnesses
        // (`expectedAuthority != null && !expectedAuthority.allowTokenRotation`), whose token
        // witness must never rotate transparently ahead of the first attempt; long-running
        // multi-step flows (chunked attachment uploads, #raft-feature-flag:#163) opt in via
        // `allowTokenRotation = true` while still enforcing account/server/environment identity.
        var activeSession = session
        if (expectedAuthority == null || expectedAuthority.allowTokenRotation) {
            when (
                val proactive =
                    refreshProactivelyIfNeeded(
                        session = session,
                        clearOnUnauthorized = false,
                        caller = caller,
                    )
            ) {
                is RaftProactiveRefreshResult.Proceed -> {
                    if (
                        expectedAuthority != null &&
                            !proactive.session.matchesExpectedAuthorityForRequest(
                                expectedAuthority,
                                serverId,
                                environmentIdProvider(),
                            )
                    ) {
                        return authorityChangedResponse()
                    }
                    if (requireServerId && serverId.isBlank()) {
                        return sessionExpiredResponse()
                    }
                    activeSession = proactive.session
                }
                RaftProactiveRefreshResult.AuthorityChanged -> return authorityChangedResponse()
                RaftProactiveRefreshResult.Unauthorized -> {
                    terminalAuthLossReporter(session, caller)
                    return sessionExpiredResponse()
                }
                is RaftProactiveRefreshResult.Failure ->
                    return proactive.response.toNetworkResponse(refreshFailureDetail = AUTH_REFRESH_FAILED_DETAIL_PROACTIVE)
            }
        }

        val firstAttempt401Deferral =
            if (activeSession.refreshToken.isNotBlank()) MobileHttp401FailureDeferral() else null
        val first =
            if (firstAttempt401Deferral != null) {
                withContext(firstAttempt401Deferral) {
                    block(activeSession.toRequestContext(serverId))
                }
            } else {
                block(activeSession.toRequestContext(serverId))
            }
        if (expectedAuthority != null && !expectedAuthority.isCurrent(serverIdOverride)) {
            firstAttempt401Deferral?.discard()
            return authorityChangedResponse()
        }
        if (!first.requiresTokenRefresh()) {
            firstAttempt401Deferral?.flush()
            return first
        }

        val refreshed =
            when (
                val result =
                    refreshAfterUnauthorized(
                        failedSession = activeSession,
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
                        firstAttempt401Deferral?.flush()
                        terminalAuthLossReporter(activeSession, caller)
                    } else {
                        firstAttempt401Deferral?.discard()
                        return result.response.toNetworkResponse(refreshFailureDetail = AUTH_REFRESH_FAILED_DETAIL_AFTER_401)
                    }
                    null
                }
                SharedAuthRefreshResult.Unavailable -> {
                    firstAttempt401Deferral?.flush()
                    terminalAuthLossReporter(activeSession, caller)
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
                !refreshed.matchesExpectedAuthorityForRequest(
                    expectedAuthority,
                    retryServerId,
                    environmentIdProvider(),
                )
        ) {
            firstAttempt401Deferral?.discard()
            return authorityChangedResponse()
        }
        if (refreshed.user.id.trim() != activeSession.user.id.trim()) {
            firstAttempt401Deferral?.discard()
            return authorityChangedResponse()
        }
        if (refreshed.accessToken.isBlank() || (requireServerId && retryServerId.isBlank())) {
            firstAttempt401Deferral?.flush()
            return first.asSessionExpired()
        }

        firstAttempt401Deferral?.discard()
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
        ).also { result ->
            if (result is SharedAuthRefreshResult.Success && result.session.accessToken != failedSession.accessToken) {
                accessTokenClockProvider().learnFromFreshToken(result.session.accessToken, nowMillis())
            }
        }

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
    /**
     * When `true` (long-running direct/chunked attachment upload flows, `#raft-feature-flag:#163`),
     * transparent access/refresh token rotation for the exact same `(environmentId, accountId,
     * serverId)` session is permitted instead of aborting mid-transfer with `auth_authority_changed`.
     * Sign-out, account switch, server switch, and environment switch still fail closed.
     */
    val allowTokenRotation: Boolean = false,
)

@RaftCoreInternalApi fun StoredAuthSession.matchesExpectedAuthorityForRequest(
    expected: RaftExpectedAuthBinding,
    effectiveServerId: String,
    effectiveEnvironmentId: String? = null,
): Boolean =
    if (expected.allowTokenRotation) {
        accessToken.isNotBlank() &&
            matchesExpectedAuthorityIdentity(expected, effectiveServerId, effectiveEnvironmentId)
    } else {
        matchesExpectedAuthority(expected, effectiveServerId, effectiveEnvironmentId)
    }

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
    !isPrimaryUnavailableResponse(code, errorBodyText, bodyText) &&
        (code == 401 || errorBodyText.isExpiredTokenText())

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

/**
 * `engine=auth_refresh` diagnostics of a request answered by a failed token refresh with no status
 * (#proj-mobile:#602): `proactive_refresh_failed` never sent the request (its stored token had expired
 * and the refresh ahead of it failed), `refresh_after_401_failed` sent it, got a 401, and the refresh
 * after it failed. Callers that tell "never sent" apart read it (`sync/changes`: `auth_refresh_failed`).
 *
 * `refreshFailure=` says why the refresh got no status ([AUTH_REFRESH_FAILURE_KEY]): `gate_blocked`,
 * `cancelled` (retired at a visibility edge, or the platform cancelled it), or the `mobile.http.client`
 * `error_code` of its transport failure (`timeout`, `reset`, `offline`, ...); `reusedConnection=` is
 * the refresh's own, when its transport said; `refreshContract=` the coordinator's contract code
 * (`refresh_replay_window_elapsed`, ...), sanitized to one token.
 */
@RaftCoreInternalApi const val AUTH_REFRESH_FAILED_ENGINE_TOKEN: String = "engine=auth_refresh"
@RaftCoreInternalApi const val AUTH_REFRESH_FAILED_DETAIL_PROACTIVE: String = "proactive_refresh_failed"
@RaftCoreInternalApi const val AUTH_REFRESH_FAILED_DETAIL_AFTER_401: String = "refresh_after_401_failed"
@RaftCoreInternalApi const val AUTH_REFRESH_FAILURE_KEY: String = "refreshFailure"

/** Why a refresh got no status, from its own diagnostics and body (see [AUTH_REFRESH_FAILURE_KEY]). */
private fun AuthApiResult.Failure.refreshFailureKind(): String {
    val diag = transportDiagnostics?.lowercase().orEmpty()
    val body = errorBodyText?.lowercase().orEmpty()
    return when {
        "engine=reachability_gate" in diag -> "gate_blocked"
        "kind=cancelled" in diag ||
            "detail=lifecycle_retired" in diag ||
            "detail=caller_cancelled" in diag ||
            body.startsWith("network_request_lifecycle_retired") ||
            body.startsWith("network_cancelled") -> "cancelled"
        // The transport's own facts first: an ambiguous refresh carries the coordinator's
        // `network_timeout` body over the first attempt's diagnostics (a reset stays a reset).
        else ->
            transportDiagnostics?.let { classifyMobileHttpFailure(0, null, it)?.errorCode }
                ?.takeIf { it != MobileHttpErrorCode.Other }
                ?.wireValue
                ?: classifyMobileHttpFailure(0, errorBodyText, transportDiagnostics)?.errorCode?.wireValue
                ?: "other"
    }
}

/** One diagnostics token: no spaces or `=`, bounded. */
private fun String.toAuthRefreshDiagnosticsToken(): String =
    replace(Regex("[^A-Za-z0-9_.:-]"), "_").take(64).ifEmpty { "none" }

private fun AuthApiResult.Failure.refreshFailureDiagnostics(refreshFailureDetail: String): String =
    buildString {
        append(AUTH_REFRESH_FAILED_ENGINE_TOKEN)
        append(" status=none kind=AUTH_REFRESH detail=").append(refreshFailureDetail)
        append(' ').append(AUTH_REFRESH_FAILURE_KEY).append('=').append(refreshFailureKind())
        parseTransportFactBoolean(transportDiagnostics, "reusedConnection")?.let { append(" reusedConnection=").append(it) }
        append(" refreshContract=").append(contractCode?.takeIf { it.isNotBlank() }?.toAuthRefreshDiagnosticsToken() ?: "none")
    }

private fun AuthApiResult.Failure.toNetworkResponse(refreshFailureDetail: String? = null): HomeNetworkResponse =
    HomeNetworkResponse(
        code = code,
        bodyText = null,
        errorBodyText = errorBodyText,
        transportDiagnostics =
            if (code == 0 && refreshFailureDetail != null) {
                refreshFailureDiagnostics(refreshFailureDetail)
            } else {
                null
            },
        responseHeaders =
            if (responseHeaders.isNotEmpty()) {
                responseHeaders
            } else {
                traceId?.let { mapOf("X-Trace-Id" to listOf(it)) } ?: emptyMap()
            },
    )
