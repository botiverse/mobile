@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Account-scoped versioned badge snapshot endpoint (`slock#17392`, NO `X-Server-Id` header). */
const val RAFT_ME_BADGE_PATH = "me/badge"

/** Safe fallback backoff when a `429 badge_rate_limited` response omits or zeroes `Retry-After`. */
const val RAFT_BADGE_RATE_LIMIT_FALLBACK_SECONDS = 60L

/** Bridge `appBadge` source tags for versioned badge SSOT writes. */
const val RAFT_APP_BADGE_SOURCE_VERSIONED_HTTP = "versioned_http"
const val RAFT_APP_BADGE_SOURCE_VERSIONED_REALTIME = "versioned_realtime"
const val RAFT_APP_BADGE_SOURCE_VERSIONED_APP = "versioned_app"

/** Maps the versioned store's [lastSource] to the wire tag forwarded through `bridge.appBadge`. */
fun raftAppBadgeSourceWire(lastSource: RaftBadgeSource?): String =
    when (lastSource) {
        RaftBadgeSource.Http -> RAFT_APP_BADGE_SOURCE_VERSIONED_HTTP
        RaftBadgeSource.Realtime -> RAFT_APP_BADGE_SOURCE_VERSIONED_REALTIME
        else -> RAFT_APP_BADGE_SOURCE_VERSIONED_APP
    }

/** Maps a `bridge.appBadge` wire source tag to the closed `last_badge_source` telemetry enum. */
fun raftBadgeSourceFromAppBridgeWire(wire: String?): RaftBadgeSource =
    when (wire?.trim()?.lowercase()) {
        RAFT_APP_BADGE_SOURCE_VERSIONED_HTTP, RaftBadgeSource.Http.wire -> RaftBadgeSource.Http
        RAFT_APP_BADGE_SOURCE_VERSIONED_REALTIME, RaftBadgeSource.Realtime.wire -> RaftBadgeSource.Realtime
        else -> RaftBadgeSource.App
    }

/** Typed outcome of `GET /api/me/badge` (`slock#17392`). */
sealed interface VersionedBadgeFetchResult {
    data class Snapshot(val snapshot: RaftVersionedBadgeSnapshot) : VersionedBadgeFetchResult

    /** Older server without `GET /api/me/badge` (`404`, `405`, or `501`): fall back to legacy path. */
    data object Unsupported : VersionedBadgeFetchResult

    /** Server rate-limited the account (`429 badge_rate_limited`); respect [retryAfterSeconds]. */
    data class RateLimited(val retryAfterSeconds: Long) : VersionedBadgeFetchResult

    /** Transient server read failure (`503 badge_unavailable` / RW down): keep current badge. */
    data object Unavailable : VersionedBadgeFetchResult

    /** Non-person session or forbidden (`403 person_session_required`): no-op without clobbering. */
    data object Forbidden : VersionedBadgeFetchResult

    /** Malformed payload, network failure, or unexpected HTTP status: keep current badge. */
    data class Failed(val code: Int, val reason: String) : VersionedBadgeFetchResult
}

/** Client seam for fetching the authoritative cross-server badge snapshot (`GET /api/me/badge`). */
interface RaftVersionedBadgeApi {
    suspend fun fetchVersionedBadgeSnapshot(
        priority: DataRequestPriority = DataRequestPriority.Foreground,
    ): VersionedBadgeFetchResult
}

/**
 * Production `GET /api/me/badge` client. Uses [RaftNetworkClient.requestAccountScoped] so
 * `X-Server-Id` is never attached and the call works even before a workspace is selected.
 */
class NetworkRaftVersionedBadgeApi(
    private val networkClient: RaftNetworkClient,
    private val nowEpochMillis: () -> Long = ::defaultNowMillis,
) : RaftVersionedBadgeApi {
    override suspend fun fetchVersionedBadgeSnapshot(
        priority: DataRequestPriority,
    ): VersionedBadgeFetchResult {
        val response =
            try {
                networkClient.requestAccountScoped(
                    priority = priority,
                    path = RAFT_ME_BADGE_PATH,
                    method = "GET",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                return VersionedBadgeFetchResult.Failed(
                    code = 0,
                    reason = error::class.simpleName ?: "network_exception",
                )
            }
        return parseVersionedBadgeFetchResponse(response, nowEpochMillis)
    }
}

internal fun parseVersionedBadgeFetchResponse(
    response: HomeNetworkResponse,
    nowEpochMillis: () -> Long = ::defaultNowMillis,
): VersionedBadgeFetchResult =
    when (response.code) {
        200 -> {
            val body = response.bodyText.orEmpty()
            val snapshot = parseRaftVersionedBadgeSnapshot(body)
            if (snapshot != null) {
                VersionedBadgeFetchResult.Snapshot(snapshot)
            } else {
                VersionedBadgeFetchResult.Failed(code = 200, reason = "malformed_snapshot")
            }
        }
        404, 405, 501 -> VersionedBadgeFetchResult.Unsupported
        429 -> {
            val retryMillis = response.raftRetryAfterMillis(nowEpochMillis)
            val retrySeconds =
                if (retryMillis != null && retryMillis > 0L) {
                    (retryMillis + 999L) / 1_000L
                } else {
                    RAFT_BADGE_RATE_LIMIT_FALLBACK_SECONDS
                }
            VersionedBadgeFetchResult.RateLimited(retryAfterSeconds = retrySeconds)
        }
        503 -> VersionedBadgeFetchResult.Unavailable
        403 -> VersionedBadgeFetchResult.Forbidden
        else ->
            VersionedBadgeFetchResult.Failed(
                code = response.code,
                reason = if (response.code == 0) "network_error" else "http_${response.code}",
            )
    }

/** Target state store seam for [RaftVersionedBadgeSyncController] (production singleton or isolated engine). */
interface RaftVersionedBadgeTarget {
    val state: StateFlow<VersionedBadgePublicState>

    fun applyFullSnapshot(
        snapshot: RaftVersionedBadgeSnapshot,
        source: RaftVersionedBadgeSource,
        nowMs: Long,
    ): VersionedBadgeApplyResult

    fun expireHoldsIfDue(nowMs: Long): List<ExpiredBadgeHold>

    fun onSignedIn(accountId: String?)

    fun onSignedOut()
}

/** Process-wide [RaftVersionedBadgeTarget] backed by [RaftVersionedBadgeStore]. */
object ProcessRaftVersionedBadgeTarget : RaftVersionedBadgeTarget {
    override val state: StateFlow<VersionedBadgePublicState>
        get() = RaftVersionedBadgeStore.state

    override fun applyFullSnapshot(
        snapshot: RaftVersionedBadgeSnapshot,
        source: RaftVersionedBadgeSource,
        nowMs: Long,
    ): VersionedBadgeApplyResult =
        RaftVersionedBadgeStore.applyFullSnapshot(snapshot = snapshot, source = source, nowMs = nowMs)

    override fun expireHoldsIfDue(nowMs: Long): List<ExpiredBadgeHold> =
        RaftVersionedBadgeStore.expireHoldsIfDue(nowMs = nowMs)

    override fun onSignedIn(accountId: String?) = RaftVersionedBadgeStore.onSignedIn(accountId)

    override fun onSignedOut() = RaftVersionedBadgeStore.onSignedOut()
}

/** Isolated [RaftVersionedBadgeTarget] backed by a dedicated [VersionedBadgeEngine] (for tests). */
class EngineRaftVersionedBadgeTarget(
    val engine: VersionedBadgeEngine,
) : RaftVersionedBadgeTarget {
    override val state: StateFlow<VersionedBadgePublicState>
        get() = engine.state

    override fun applyFullSnapshot(
        snapshot: RaftVersionedBadgeSnapshot,
        source: RaftVersionedBadgeSource,
        nowMs: Long,
    ): VersionedBadgeApplyResult =
        engine.applyFullSnapshot(snapshot = snapshot, source = source, nowMs = nowMs)

    override fun expireHoldsIfDue(nowMs: Long): List<ExpiredBadgeHold> =
        engine.expireHoldsIfDue(nowMs = nowMs)

    override fun onSignedIn(accountId: String?) = engine.onSignedIn(accountId)

    override fun onSignedOut() = engine.onSignedOut()
}

/** Settlement notification emitted by [RaftVersionedBadgeSyncController] after a reconcile attempt. */
sealed interface VersionedBadgeReconcileSettlement {
    data class Applied(
        val reason: String,
        val serverComputedAt: Long,
        val effectiveTotal: Int,
        val applied: Boolean,
        val staleDropped: Boolean,
        val appliedComputedAtBefore: Long? = null,
        /** Hold / read-seq state captured just before this snapshot applied (`mobile.badge.reconciled`). */
        val preSnapshot: VersionedBadgePreSnapshotDiagnostics? = null,
        /** Holds this snapshot released (`holds_released_by_snapshot`). */
        val holdsReleasedBySnapshot: Int = 0,
        /** The snapshot as received (`snapshot_read_seq_max` / `active_in_snapshot`). */
        val snapshot: RaftVersionedBadgeSnapshot? = null,
    ) : VersionedBadgeReconcileSettlement

    /** Server returned 404/405/501 — fall back to legacy Activity badge reconciliation for this session. */
    data class FallbackToLegacy(
        val reason: String,
    ) : VersionedBadgeReconcileSettlement

    /** Transient failure (503, 429, 403, network error, or active Retry-After window) — keep current badge. */
    data class TransientFailure(
        val reason: String,
        val kind: String,
        val retryAfterSeconds: Long? = null,
    ) : VersionedBadgeReconcileSettlement
}

/**
 * Coordinates `GET /api/me/badge` reconciliation, realtime `notification:badge` ingestion,
 * `Retry-After` rate-limit backoff, older-server legacy fallback, and coalesced `T = 30 s`
 * local hold-expiry timers (`#proj-notification:#9` Step 1, PR 2).
 */
@RaftCoreInternalApi class RaftVersionedBadgeSyncController(
    private val api: RaftVersionedBadgeApi,
    private val target: RaftVersionedBadgeTarget = ProcessRaftVersionedBadgeTarget,
    private val scope: CoroutineScope,
    private val foreground: StateFlow<Boolean>,
    private val nowEpochMillis: () -> Long = ::defaultNowMillis,
    private val onReconcileSettled: (VersionedBadgeReconcileSettlement) -> Unit = {},
    private val logger: (String) -> Unit = {},
    private val shouldSkipForegroundReconcile: () -> Boolean = ProcessRaftSocketDowntime::anySocketDownWithinValve,
) {
    private val lock = SynchronizedObject()

    @Volatile
    private var ownerUserId: String? = null
    private var ownerEnvironmentKey: String? = null
    private var sessionGeneration: Long = 0L

    @Volatile
    private var unsupportedForSession: Boolean = false
    private var rateLimitedUntilEpochMs: Long = 0L

    private var inFlightJob: Job? = null
    private var pendingReason: String? = null
    private var pendingPriority: DataRequestPriority = DataRequestPriority.Background
    private var holdExpiryJob: Job? = null

    /**
     * True when a signed-in session expects `GET /api/me/badge` to own foreground badge
     * reconciliation (false when signed out or after the server answered 404/405/501).
     */
    fun ownsForegroundReconcile(): Boolean =
        ownerUserId != null && !unsupportedForSession

    /** True when the current account's server answered 404/405/501 and legacy fallback is active. */
    fun isLegacyFallbackActive(): Boolean = unsupportedForSession

    /** Remaining Retry-After backoff window in ms (`0` when not rate-limited). */
    fun remainingRateLimitBackoffMillis(): Long =
        synchronized(lock) {
            (rateLimitedUntilEpochMs - nowEpochMillis()).coerceAtLeast(0L)
        }

    /**
     * Tracks the signed-in account (and optional environment key). Triggers a reconcile on sign-in
     * / cold start and wipes account state on sign-out or account switch.
     */
    fun followSession(
        sessions: Flow<Pair<String?, String?>>,
    ): Job =
        scope.launch {
            sessions.distinctUntilChanged().collect { (userId, environmentKey) ->
                onSessionChanged(userId = userId, environmentKey = environmentKey)
            }
        }

    /**
     * Watches foreground visibility transitions:
     * - On `false -> true`: expires any holds that matured while backgrounded, triggers
     *   `GET /api/me/badge`, and re-arms the hold timer if holds remain.
     * - On `true -> false`: cancels any foreground hold timer.
     */
    fun followAppLifecycle(): Job =
        scope.launch {
            var previousForeground: Boolean? = null
            foreground.collect { isForeground ->
                val returnedToForeground = isForeground && previousForeground == false
                previousForeground = isForeground
                if (returnedToForeground) {
                    val activeAccount = synchronized(lock) { ownerUserId }
                    if (activeAccount != null) {
                        target.expireHoldsIfDue(nowEpochMillis())
                        if (!shouldSkipForegroundReconcile()) {
                            requestReconcile(reason = "foreground", priority = DataRequestPriority.Foreground)
                        } else {
                            logger("versioned_badge_reconcile_skip reason=socket_down")
                        }
                    }
                    syncHoldExpiryTimer()
                } else if (!isForeground) {
                    cancelHoldExpiryTimer()
                }
            }
        }

    /**
     * Watches [RaftVersionedBadgeTarget.state] to maintain a single coalesced timer for the
     * earliest active local hold (`T = 30 s`) while the app is in the foreground. Foreground
     * transitions themselves are handled by [followAppLifecycle] so overdue holds expire once
     * before the foreground reconcile without firing a duplicate hold-expiry request.
     */
    fun followHoldExpiry(): Job =
        scope.launch {
            target.state
                .map { it.earliestHoldExpiryMillis }
                .distinctUntilChanged()
                .collect { earliestExpiry ->
                    updateHoldExpiryTimer(earliestExpiry = earliestExpiry, isForeground = foreground.value)
                }
        }

    /** Updates account / environment ownership directly (also used by tests). */
    fun onSessionChanged(
        userId: String?,
        environmentKey: String? = null,
    ) {
        val cleanUser = userId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanEnv = environmentKey?.trim()?.takeIf { it.isNotEmpty() }
        var changed = false
        var signedOut = false
        var shouldReconcileNow = false
        synchronized(lock) {
            if (cleanUser == ownerUserId && cleanEnv == ownerEnvironmentKey) {
                return
            }
            changed = true
            sessionGeneration += 1L
            inFlightJob?.cancel()
            inFlightJob = null
            pendingReason = null
            holdExpiryJob?.cancel()
            holdExpiryJob = null
            ownerUserId = cleanUser
            ownerEnvironmentKey = cleanEnv
            unsupportedForSession = false
            rateLimitedUntilEpochMs = 0L
            signedOut = cleanUser == null
            shouldReconcileNow = cleanUser != null && foreground.value
        }
        if (!changed) return
        if (signedOut) {
            target.onSignedOut()
            return
        }
        target.onSignedIn(cleanUser)
        syncHoldExpiryTimer()
        if (shouldReconcileNow) {
            requestReconcile(reason = "session_start", priority = DataRequestPriority.Foreground)
        }
    }

    /** Called when realtime joins user/server rooms (`rooms:joined`) to catch up missed badge frames. */
    fun onReconnected() {
        val canReconcile = synchronized(lock) { ownerUserId != null && foreground.value }
        if (!canReconcile) return
        requestReconcile(reason = "reconnect", priority = DataRequestPriority.Background)
    }

    /**
     * Applies a realtime `notification:badge` full snapshot under the verified [principalId].
     * Returns `null` if the event belongs to a different account; otherwise returns the
     * [VersionedBadgeApplyResult].
     */
    fun applyRealtimeSnapshot(
        principalId: String,
        snapshot: RaftVersionedBadgeSnapshot,
    ): VersionedBadgeApplyResult? {
        val cleanPrincipal = principalId.trim()
        if (cleanPrincipal.isEmpty()) return null
        val matchesOwner =
            synchronized(lock) {
                val owner = ownerUserId
                if (owner != null && owner == cleanPrincipal) {
                    // Server is emitting `notification:badge`, so versioned badge is live.
                    unsupportedForSession = false
                    true
                } else {
                    false
                }
            }
        if (!matchesOwner) return null
        val result =
            target.applyFullSnapshot(
                snapshot = snapshot,
                source = RaftVersionedBadgeSource.Realtime,
                nowMs = nowEpochMillis(),
            )
        logger(
            "versioned_badge_realtime computedAt=${snapshot.computedAt} total=${result.effectiveTotal} " +
                "applied=${result.applied} staleDropped=${result.staleDropped} held=${result.heldServerCount}"
        )
        return result
    }

    /**
     * Triggers a coalesced `GET /api/me/badge` reconcile, respecting active `Retry-After` backoff
     * and skipping when signed out or when this session fell back to the legacy path (404/405/501).
     */
    fun requestReconcile(
        reason: String,
        priority: DataRequestPriority = DataRequestPriority.Foreground,
    ) {
        var immediateSettlement: VersionedBadgeReconcileSettlement? = null
        var generationToRun = 0L
        var accountToRun: String? = null
        var shouldLaunch = false

        synchronized(lock) {
            val activeAccount = ownerUserId ?: return
            if (unsupportedForSession) {
                if (isForegroundTrigger(reason)) {
                    immediateSettlement = VersionedBadgeReconcileSettlement.FallbackToLegacy(reason)
                }
                return@synchronized
            }
            val nowMs = nowEpochMillis()
            if (nowMs < rateLimitedUntilEpochMs) {
                val remainingSeconds = ((rateLimitedUntilEpochMs - nowMs) + 999L) / 1_000L
                logger("versioned_badge_rate_limit_skip reason=$reason remainingSeconds=$remainingSeconds")
                if (isForegroundTrigger(reason)) {
                    immediateSettlement =
                        VersionedBadgeReconcileSettlement.TransientFailure(
                            reason = reason,
                            kind = "rate_limited_backoff",
                            retryAfterSeconds = remainingSeconds,
                        )
                }
                return@synchronized
            }
            if (inFlightJob?.isActive == true) {
                // Coalesce concurrent requests: only queue one follow-up for hold expiry or
                // explicit foreground return so reconnect bursts never amplify GET /api/me/badge.
                if (reason == "hold_expired" || reason == "foreground") {
                    pendingReason = reason
                    if (priority == DataRequestPriority.Foreground) {
                        pendingPriority = DataRequestPriority.Foreground
                    }
                }
                return@synchronized
            }
            generationToRun = sessionGeneration
            accountToRun = activeAccount
            shouldLaunch = true
        }

        immediateSettlement?.let { settlement ->
            onReconcileSettled(settlement)
            return
        }
        if (!shouldLaunch || accountToRun == null) return

        val launched =
            scope.launch(start = CoroutineStart.LAZY) {
                runReconcile(
                    generation = generationToRun,
                    reason = reason,
                    priority = priority,
                )
            }
        val shouldStart =
            synchronized(lock) {
                if (sessionGeneration == generationToRun && inFlightJob == null) {
                    inFlightJob = launched
                    true
                } else {
                    false
                }
            }
        if (shouldStart) {
            launched.start()
        } else {
            launched.cancel()
        }
    }

    private suspend fun runReconcile(
        generation: Long,
        reason: String,
        priority: DataRequestPriority,
    ) {
        var settlement: VersionedBadgeReconcileSettlement? = null
        var followUpReason: String? = null
        var followUpPriority = DataRequestPriority.Background
        try {
            val result = api.fetchVersionedBadgeSnapshot(priority)
            val stillCurrent = synchronized(lock) { sessionGeneration == generation && ownerUserId != null }
            if (!stillCurrent) return

            val nowMs = nowEpochMillis()
            settlement =
                when (result) {
                    is VersionedBadgeFetchResult.Snapshot -> {
                        synchronized(lock) {
                            if (sessionGeneration != generation) return
                            unsupportedForSession = false
                            rateLimitedUntilEpochMs = 0L
                        }
                        val appliedComputedAtBefore =
                            target.state.value.appliedComputedAt.takeIf { it > 0L }
                        val applied =
                            target.applyFullSnapshot(
                                snapshot = result.snapshot,
                                source = RaftVersionedBadgeSource.Http,
                                nowMs = nowMs,
                            )
                        logger(
                            "versioned_badge_http reason=$reason computedAt=${result.snapshot.computedAt} " +
                                "total=${applied.effectiveTotal} applied=${applied.applied} " +
                                "staleDropped=${applied.staleDropped} held=${applied.heldServerCount}"
                        )
                        VersionedBadgeReconcileSettlement.Applied(
                            reason = reason,
                            serverComputedAt = result.snapshot.computedAt,
                            effectiveTotal = applied.effectiveTotal,
                            applied = applied.applied,
                            staleDropped = applied.staleDropped,
                            appliedComputedAtBefore = appliedComputedAtBefore,
                            preSnapshot = applied.preSnapshot,
                            holdsReleasedBySnapshot = applied.holdsReleased,
                            snapshot = result.snapshot,
                        )
                    }
                    VersionedBadgeFetchResult.Unsupported -> {
                        synchronized(lock) {
                            if (sessionGeneration != generation) return
                            unsupportedForSession = true
                            pendingReason = null
                        }
                        logger("versioned_badge_http reason=$reason outcome=unsupported_legacy_fallback")
                        VersionedBadgeReconcileSettlement.FallbackToLegacy(reason)
                    }
                    is VersionedBadgeFetchResult.RateLimited -> {
                        val backoffMs = result.retryAfterSeconds.coerceAtLeast(1L) * 1_000L
                        synchronized(lock) {
                            if (sessionGeneration != generation) return
                            rateLimitedUntilEpochMs = maxOf(rateLimitedUntilEpochMs, nowMs + backoffMs)
                            pendingReason = null
                        }
                        logger("versioned_badge_http reason=$reason outcome=rate_limited retryAfterSeconds=${result.retryAfterSeconds}")
                        VersionedBadgeReconcileSettlement.TransientFailure(
                            reason = reason,
                            kind = "rate_limited",
                            retryAfterSeconds = result.retryAfterSeconds,
                        )
                    }
                    VersionedBadgeFetchResult.Unavailable -> {
                        logger("versioned_badge_http reason=$reason outcome=unavailable")
                        VersionedBadgeReconcileSettlement.TransientFailure(
                            reason = reason,
                            kind = "unavailable",
                        )
                    }
                    VersionedBadgeFetchResult.Forbidden -> {
                        logger("versioned_badge_http reason=$reason outcome=forbidden")
                        VersionedBadgeReconcileSettlement.TransientFailure(
                            reason = reason,
                            kind = "forbidden",
                        )
                    }
                    is VersionedBadgeFetchResult.Failed -> {
                        logger("versioned_badge_http reason=$reason outcome=failed code=${result.code} detail=${result.reason}")
                        VersionedBadgeReconcileSettlement.TransientFailure(
                            reason = reason,
                            kind = result.reason,
                        )
                    }
                }
        } finally {
            synchronized(lock) {
                if (sessionGeneration == generation) {
                    inFlightJob = null
                    val nextReason = pendingReason
                    if (nextReason != null && !unsupportedForSession && ownerUserId != null) {
                        followUpReason = nextReason
                        followUpPriority = pendingPriority
                    }
                    pendingReason = null
                    pendingPriority = DataRequestPriority.Background
                }
            }
        }

        settlement?.let { onReconcileSettled(it) }
        val nextReason = followUpReason
        if (nextReason != null) {
            requestReconcile(reason = nextReason, priority = followUpPriority)
        }
    }

    private fun syncHoldExpiryTimer() {
        updateHoldExpiryTimer(
            earliestExpiry = target.state.value.earliestHoldExpiryMillis,
            isForeground = foreground.value,
        )
    }

    private fun cancelHoldExpiryTimer() {
        synchronized(lock) {
            holdExpiryJob?.cancel()
            holdExpiryJob = null
        }
    }

    private fun updateHoldExpiryTimer(
        earliestExpiry: Long?,
        isForeground: Boolean,
    ) {
        val generation: Long? =
            synchronized(lock) {
                holdExpiryJob?.cancel()
                holdExpiryJob = null
                if (!isForeground || earliestExpiry == null || ownerUserId == null) {
                    null
                } else {
                    sessionGeneration
                }
            }
        if (generation == null || earliestExpiry == null) return
        val timerJob =
            scope.launch(start = CoroutineStart.LAZY) {
                while (true) {
                    val remainingMs = earliestExpiry - nowEpochMillis()
                    if (remainingMs <= 0L) break
                    delay(remainingMs)
                }
                val stillActive =
                    synchronized(lock) {
                        val active = sessionGeneration == generation && ownerUserId != null && foreground.value
                        if (active && holdExpiryJob === coroutineContext[Job]) {
                            holdExpiryJob = null
                        }
                        active
                    }
                if (!stillActive) return@launch
                val expired = target.expireHoldsIfDue(nowEpochMillis())
                if (expired.isNotEmpty()) {
                    logger("versioned_badge_hold_expired count=${expired.size} maxAgeMs=${expired.maxOf { it.ageMs }}")
                    requestReconcile(reason = "hold_expired", priority = DataRequestPriority.Background)
                }
            }
        val shouldStart =
            synchronized(lock) {
                if (sessionGeneration == generation && foreground.value && ownerUserId != null) {
                    holdExpiryJob = timerJob
                    true
                } else {
                    false
                }
            }
        if (shouldStart) {
            timerJob.start()
        } else {
            timerJob.cancel()
        }
    }

    private fun isForegroundTrigger(reason: String): Boolean =
        reason == "foreground" || reason == "session_start"
}
