package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/** Bounded retry budget for server sign-out confirmation after `503 primary_unavailable` (web `SERVER_SIGN_OUT_RETRY`). */
@RaftCoreInternalApi object ServerSignOutRetryPolicy {
    /** Retries after the initial sign-out request; after this the token is dropped. */
    const val MAX_ATTEMPTS: Int = 10

    /** Maximum elapsed window from the initial 503; a retry that would exceed it is not sent. */
    const val MAX_TOTAL_MILLIS: Long = 15L * 60_000L

    /** Wait when `Retry-After` is absent or unreadable. */
    const val DEFAULT_DELAY_MILLIS: Long = 5_000L

    /** Floor and cap before jitter. */
    const val MIN_DELAY_MILLIS: Long = 1_000L
    const val MAX_DELAY_MILLIS: Long = 60_000L

    /** Upper bound (exclusive) of random jitter added to each wait. */
    const val MAX_JITTER_MILLIS: Long = 1_000L
}

/**
 * Retries `POST /auth/logout` with the refresh token held IN MEMORY ONLY after Settings › Log out
 * meets `503 primary_unavailable` (`botiverse/slock#18208`, `#proj-deploy:#50`).
 *
 * - Local session is always cleared immediately so the user is never trapped signed-in.
 * - The refresh token is NEVER persisted to disk, Keychain, SharedPreferences, MMKV, or SQLite;
 *   it lives only inside the active retry coroutine and is dropped on success, any 4xx response
 *   (token already gone), explicit [stop], or budget exhaustion (10 attempts or 15 minutes).
 * - [sendLogout] MUST NOT attach an `Authorization` header: if another account signs in on this
 *   device while retries are running, `/auth/logout` must only ever revoke the captured token.
 */
@RaftCoreInternalApi class ServerSignOutRetryCoordinator(
    private val scope: CoroutineScope,
    private val sendLogout: suspend (apiBaseUrl: String, refreshToken: String) -> AuthNetworkResponse,
    private val serviceNoticeStore: ServiceNoticeStore? = null,
    private val clockMillis: () -> Long = ::defaultNowMillis,
    private val random: () -> Double = { Random.nextDouble() },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val diagnosticsLogger: (String) -> Unit = {},
) {
    private val lock = SynchronizedObject()
    private var activeToken: Any? = null
    private var activeJob: Job? = null

    /** True while an in-memory server sign-out retry is still pending (for tests and diagnostics). */
    val hasPendingRetry: Boolean
        get() = synchronized(lock) { activeToken != null }

    /**
     * Schedules bounded in-memory retries of `POST /auth/logout` for [refreshToken] against
     * [apiBaseUrl]. Replaces and drops any previously pending retry token.
     */
    fun schedule(
        apiBaseUrl: String,
        refreshToken: String,
        firstRetryAfterMillis: Long? = null,
    ) {
        val normalizedToken = refreshToken.trim()
        val normalizedBaseUrl = apiBaseUrl.trim()
        if (normalizedToken.isEmpty() || normalizedBaseUrl.isEmpty()) return

        val token = Any()
        synchronized(lock) {
            activeJob?.cancel()
            activeJob = null
            activeToken = token
        }

        val startedAt = clockMillis()
        val job =
            scope.launch {
                try {
                    var attempts = 0
                    var lastDelayMillis = 0L
                    var nextRetryAfterMillis = firstRetryAfterMillis

                    while (true) {
                        if (!isStillActive(token)) return@launch
                        val hinted =
                            maxOf(
                                ServerSignOutRetryPolicy.MIN_DELAY_MILLIS,
                                nextRetryAfterMillis ?: ServerSignOutRetryPolicy.DEFAULT_DELAY_MILLIS,
                            )
                        val base =
                            minOf(
                                ServerSignOutRetryPolicy.MAX_DELAY_MILLIS,
                                maxOf(hinted, lastDelayMillis * 2L),
                            )
                        lastDelayMillis = base
                        val delayMillis = base + randomJitterMillis(ServerSignOutRetryPolicy.MAX_JITTER_MILLIS, random)
                        if (
                            attempts >= ServerSignOutRetryPolicy.MAX_ATTEMPTS ||
                            (clockMillis() + delayMillis - startedAt) > ServerSignOutRetryPolicy.MAX_TOTAL_MILLIS
                        ) {
                            diagnosticsLogger("server_sign_out_retry_give_up attempts=$attempts")
                            clearIfActive(token)
                            return@launch
                        }

                        sleep(delayMillis)
                        if (!isStillActive(token)) return@launch

                        attempts += 1
                        val response =
                            try {
                                sendLogout(normalizedBaseUrl, normalizedToken)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                AuthNetworkResponse(code = 0, bodyText = null, errorBodyText = "transport_error")
                            }

                        if (!isStillActive(token)) return@launch

                        // No answer (code == 0) or 5xx: keep retrying within budget.
                        // Any 2xx or 4xx (e.g. token already revoked/expired) completes sign-out.
                        if (response.code == 0 || response.code >= 500) {
                            nextRetryAfterMillis =
                                if (response.code == 503) {
                                    parseRetryAfterMillis(response.responseHeaders, clockMillis)
                                } else {
                                    null
                                }
                            diagnosticsLogger("server_sign_out_retry_continue attempt=$attempts code=${response.code}")
                            continue
                        }

                        diagnosticsLogger("server_sign_out_retry_done attempt=$attempts code=${response.code}")
                        serviceNoticeStore?.noteServiceAnswered()
                        clearIfActive(token)
                        return@launch
                    }
                } finally {
                    clearIfActive(token)
                }
            }

        synchronized(lock) {
            if (activeToken === token) {
                activeJob = job
            } else {
                job.cancel()
            }
        }
    }

    /** Stops any pending retry and drops its in-memory refresh token immediately. */
    fun stop() {
        synchronized(lock) {
            activeToken = null
            activeJob?.cancel()
            activeJob = null
        }
    }

    private fun isStillActive(token: Any): Boolean =
        synchronized(lock) { activeToken === token }

    private fun clearIfActive(token: Any) {
        synchronized(lock) {
            if (activeToken === token) {
                activeToken = null
                activeJob = null
            }
        }
    }
}
