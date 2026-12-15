package build.raft.dictation.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Strictly in-memory dictation v3 reusable 1-hour WebSocket token & warm-stream pool
// (`#wg-live:#62`, `#wg-live:#63`, `holt-live#50`):
// - NEVER persists tokens to disk, preferences, or URLs; NEVER logs token strings.
// - Keyed by opaque `scopeKey` (for Raft: `"$serverId:$userId"`).
// - At most 1 warm WebSocket per scope (well inside `holt-live`'s 3-stream cap), recycled at 50 s
//   (10 s ahead of `holt-live`'s 60 s `REUSABLE_START_TIMEOUT_MS`) with zero idle reconnect churn.
// - Generation-fenced so in-flight mints/dials completing after `invalidateScope` / `closeWarmStreams`
//   / `clearAll` discard their results and close sockets immediately instead of repopulating state.

/** Pre-expiry safety margin before refreshing a cached 1-hour reusable permit (5 min; `holt-live#50`). */
const val DICTATION_REUSABLE_REFRESH_MARGIN_MS: Long = 300_000L

/** Max idle lifetime of an unstarted warm WebSocket before local recycle (50 s < server 60 s). */
const val DICTATION_REUSABLE_WARM_MAX_AGE_MS: Long = 50_000L

/** Cooldown after `404 voice_dictation_reusable_disabled` / `invalid_request` before retrying reusable (10 min). */
const val DICTATION_REUSABLE_DISABLED_COOLDOWN_MS: Long = 600_000L

/** A preconnected warm WebSocket ready for immediate `{ "deck": "start" }` consumption (0 ms permit & WS open). */
data class DictationWarmStream(
    val permit: DictationPermit,
    val url: String,
    val usedFallbackUrl: Boolean,
    val socket: DictationStreamSocket,
    val openedAtMs: Long,
)

/** Outcome of acquiring a reusable permit for a dictation session start. */
sealed interface DictationReusablePermitAcquireResult {
    data class Ready(
        val permit: DictationPermit,
        val fromCache: Boolean,
        val permitMs: Long,
    ) : DictationReusablePermitAcquireResult

    /**
     * Reusable path is unavailable or disabled on this server (e.g. `404 voice_dictation_reusable_disabled`
     * or active cooldown); caller must fall back smoothly to a single-use `v: 2` permit.
     */
    data class FallbackToSingleUse(
        val reusableDisabled: Boolean,
    ) : DictationReusablePermitAcquireResult

    /** Hard permit refusal that also applies to single-use sessions (e.g. `disabled`, `quota_exceeded`, `rate_limited`, network error). */
    data class Refused(
        val result: DictationPermitResult.Refused,
    ) : DictationReusablePermitAcquireResult
}

/**
 * Strictly memory-only manager for dictation v3 1-hour reusable tokens and standby warm WebSockets.
 */
class DictationReusablePool(
    private val clock: DictationClock = DictationClock.System,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val refreshMarginMs: Long = DICTATION_REUSABLE_REFRESH_MARGIN_MS,
    private val warmMaxAgeMs: Long = DICTATION_REUSABLE_WARM_MAX_AGE_MS,
    private val disabledCooldownMs: Long = DICTATION_REUSABLE_DISABLED_COOLDOWN_MS,
    private val allowInsecureLocalhost: Boolean = false,
) {
    private class WarmSlot(
        val stream: DictationWarmStream,
        var recycleJob: Job? = null,
    )

    private class ScopeEntry(
        var generation: Long,
    ) {
        var warmGeneration: Long = 0L
        var cachedPermit: DictationPermit? = null
        var disabledUntilMs: Long? = null
        var warmSlot: WarmSlot? = null
        var inFlightMint: CompletableDeferred<DictationPermitResult>? = null
        var inFlightWarmJob: Job? = null
        var inFlightWarmDial: CompletableDeferred<Boolean>? = null
    }

    private val lock = SynchronizedObject()
    private val scopes = LinkedHashMap<String, ScopeEntry>()
    private var nextScopeGeneration: Long = 0L
    private var globalGeneration: Long = 0L
    private var globalWarmGeneration: Long = 0L

    private fun entryLocked(scopeKey: String): ScopeEntry =
        scopes.getOrPut(scopeKey) { ScopeEntry(generation = ++nextScopeGeneration) }

    private fun isPermitUsableLocked(permit: DictationPermit?, nowMs: Long): Boolean =
        permit != null && permit.reusable && nowMs + refreshMarginMs < permit.expiresAtMs

    private fun isDisabledLocked(entry: ScopeEntry, nowMs: Long): Boolean {
        val until = entry.disabledUntilMs ?: return false
        if (nowMs >= until) {
            entry.disabledUntilMs = null
            return false
        }
        return true
    }

    /** Returns true if [scopeKey] currently holds a valid non-expiring 1-hour reusable permit in memory. */
    fun hasCachedPermit(scopeKey: String): Boolean =
        synchronized(lock) {
            val entry = scopes[scopeKey] ?: return false
            isPermitUsableLocked(entry.cachedPermit, clock.nowMs())
        }

    /** Returns true if [scopeKey] currently holds a live, non-expired warm WebSocket ready for consumption. */
    fun hasWarmStream(scopeKey: String): Boolean =
        synchronized(lock) {
            val entry = scopes[scopeKey] ?: return false
            val slot = entry.warmSlot ?: return false
            val now = clock.nowMs()
            isPermitUsableLocked(slot.stream.permit, now) && (now - slot.stream.openedAtMs) < warmMaxAgeMs
        }

    /** Returns true if [scopeKey] is in a reusable-disabled negative cooldown. */
    fun isInDisabledCooldown(scopeKey: String): Boolean =
        synchronized(lock) {
            val entry = scopes[scopeKey] ?: return false
            isDisabledLocked(entry, clock.nowMs())
        }

    /**
     * Takes and removes the ready warm WebSocket for [scopeKey], or returns `null` if none is ready
     * (cleaning up any stale/expired warm slot asynchronously).
     */
    fun takeWarmStream(scopeKey: String): DictationWarmStream? {
        var staleToClose: DictationStreamSocket? = null
        val taken =
            synchronized(lock) {
                val entry = scopes[scopeKey] ?: return null
                val slot = entry.warmSlot ?: return null
                entry.warmSlot = null
                slot.recycleJob?.cancel()
                val now = clock.nowMs()
                val usable =
                    isPermitUsableLocked(slot.stream.permit, now) &&
                        (now - slot.stream.openedAtMs) < warmMaxAgeMs
                if (usable) {
                    slot.stream
                } else {
                    staleToClose = slot.stream.socket
                    null
                }
            }
        staleToClose?.let { closeSocketAsync(it, DICTATION_CLOSE_REASON_WARM_RECYCLED) }
        return taken
    }

    /**
     * Returns a cached valid 1-hour reusable permit for [scopeKey], or `null` if none is cached or
     * it is within [refreshMarginMs] of expiry.
     */
    fun peekCachedPermit(scopeKey: String): DictationPermit? =
        synchronized(lock) {
            val entry = scopes[scopeKey] ?: return null
            val now = clock.nowMs()
            entry.cachedPermit?.takeIf { isPermitUsableLocked(it, now) }
        }

    /**
     * Prewarms a 1-hour reusable permit (and optionally opens 1 standby warm WebSocket) for [scopeKey].
     * Never throws; returns `true` if a valid reusable permit (and warm socket when [openWarmStream]) is ready.
     */
    suspend fun prewarm(
        scopeKey: String,
        serverScopeKey: String,
        permitProvider: DictationPermitProvider,
        streamTransport: DictationStreamTransport,
        openWarmStream: Boolean = true,
    ): Boolean {
        if (scopeKey.isBlank() || serverScopeKey.isBlank()) return false
        val acquired =
            try {
                acquireReusablePermit(
                    scopeKey = scopeKey,
                    serverScopeKey = serverScopeKey,
                    permitProvider = permitProvider,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                return false
            }
        val permit =
            when (acquired) {
                is DictationReusablePermitAcquireResult.Ready -> acquired.permit
                else -> return false
            }
        if (!openWarmStream) return true
        return openWarmSocketIfNeeded(
            scopeKey = scopeKey,
            permit = permit,
            streamTransport = streamTransport,
        )
    }

    /**
     * Schedules a single non-blocking background warm WebSocket refill for [scopeKey] using an already
     * cached 1-hour permit (zero extra permit mints). No-op if no valid cached permit exists or a warm
     * socket / in-flight dial already exists.
     */
    fun scheduleWarmRefill(
        scopeKey: String,
        streamTransport: DictationStreamTransport,
    ) {
        val (permit, scopeGen, globalGen, warmGen, globalWarmGen) =
            synchronized(lock) {
                val entry = scopes[scopeKey] ?: return
                val now = clock.nowMs()
                val cached = entry.cachedPermit?.takeIf { isPermitUsableLocked(it, now) } ?: return
                if (isDisabledLocked(entry, now)) return
                val existing = entry.warmSlot
                if (existing != null && (now - existing.stream.openedAtMs) < warmMaxAgeMs) return
                if (entry.inFlightWarmJob?.isActive == true) return
                if (entry.inFlightWarmDial?.isCompleted == false) return
                WarmDialSnapshot(cached, entry.generation, globalGeneration, entry.warmGeneration, globalWarmGeneration)
            }
        val job =
            scope.launch {
                try {
                    dialAndStoreWarmSocket(
                        scopeKey = scopeKey,
                        permit = permit,
                        expectedScopeGen = scopeGen,
                        expectedGlobalGen = globalGen,
                        expectedWarmGen = warmGen,
                        expectedGlobalWarmGen = globalWarmGen,
                        streamTransport = streamTransport,
                    )
                } finally {
                    synchronized(lock) {
                        val entry = scopes[scopeKey]
                        if (entry != null && entry.inFlightWarmJob === coroutineContext[Job]) {
                            entry.inFlightWarmJob = null
                        }
                    }
                }
            }
        synchronized(lock) {
            val entry = scopes[scopeKey]
            if (
                entry == null ||
                entry.generation != scopeGen ||
                globalGeneration != globalGen ||
                entry.warmGeneration != warmGen ||
                globalWarmGeneration != globalWarmGen
            ) {
                job.cancel()
            } else {
                entry.inFlightWarmJob = job
            }
        }
    }

    /**
     * Acquires a valid 1-hour reusable permit for [scopeKey] from memory cache or via a single-flight
     * `{ v: 2, reusable: true }` mint. Deduplicates concurrent callers for the same [scopeKey].
     */
    suspend fun acquireReusablePermit(
        scopeKey: String,
        serverScopeKey: String,
        permitProvider: DictationPermitProvider,
    ): DictationReusablePermitAcquireResult {
        val startedAt = clock.nowMs()
        var existingDeferred: CompletableDeferred<DictationPermitResult>? = null
        var ownedDeferred: CompletableDeferred<DictationPermitResult>? = null
        var mintScopeGen = 0L
        var mintGlobalGen = 0L

        synchronized(lock) {
            val entry = entryLocked(scopeKey)
            val now = clock.nowMs()
            if (isDisabledLocked(entry, now)) {
                return DictationReusablePermitAcquireResult.FallbackToSingleUse(reusableDisabled = true)
            }
            val cached = entry.cachedPermit
            if (isPermitUsableLocked(cached, now)) {
                return DictationReusablePermitAcquireResult.Ready(
                    permit = cached!!,
                    fromCache = true,
                    permitMs = 0L,
                )
            }
            val inFlight = entry.inFlightMint
            if (inFlight != null && !inFlight.isCompleted) {
                existingDeferred = inFlight
            } else {
                val created = CompletableDeferred<DictationPermitResult>()
                entry.inFlightMint = created
                ownedDeferred = created
                mintScopeGen = entry.generation
                mintGlobalGen = globalGeneration
            }
        }

        val deferredToAwait = existingDeferred
        if (deferredToAwait != null) {
            val sharedResult = deferredToAwait.await()
            val elapsed = (clock.nowMs() - startedAt).coerceAtLeast(0L)
            return interpretMintResult(sharedResult, permitMs = elapsed)
        }

        val owned = ownedDeferred!!
        val result =
            try {
                permitProvider.requestPermit(
                    DictationPermitRequest(
                        mode = DictationPermitMode.Ws,
                        purpose = DictationPermitPurpose.Initial,
                        scopeKey = serverScopeKey,
                        language = null,
                        supersedesSessionId = null,
                        sessionTag = null,
                        reusable = true,
                    ),
                )
            } catch (cancelled: CancellationException) {
                synchronized(lock) {
                    val entry = scopes[scopeKey]
                    if (entry != null && entry.inFlightMint === owned) {
                        entry.inFlightMint = null
                    }
                }
                owned.cancel(cancelled)
                throw cancelled
            } catch (error: Throwable) {
                DictationPermitResult.Refused(
                    error =
                        DictationError(
                            code = DictationErrorCode.Failed,
                            reason = error.message,
                            isNetworkFailure = true,
                            fromPermit = true,
                        ),
                    networkFailure = true,
                )
            }

        val finishedAt = clock.nowMs()
        val elapsed = (finishedAt - startedAt).coerceAtLeast(0L)

        synchronized(lock) {
            val entry = scopes[scopeKey]
            if (entry != null && entry.inFlightMint === owned) {
                entry.inFlightMint = null
            }
            val stillValidGeneration =
                entry != null &&
                    entry.generation == mintScopeGen &&
                    globalGeneration == mintGlobalGen
            if (stillValidGeneration) {
                when (result) {
                    is DictationPermitResult.Issued -> {
                        if (result.permit.reusable && isPermitUsableLocked(result.permit, finishedAt)) {
                            entry!!.cachedPermit = result.permit
                            entry.disabledUntilMs = null
                        } else {
                            // Fail closed: server omitted `reusable: true` or returned an already-expired token.
                            entry!!.cachedPermit = null
                        }
                    }
                    is DictationPermitResult.Refused -> {
                        if (
                            result.error.code == DictationErrorCode.ReusableDisabled ||
                            result.error.code == DictationErrorCode.InvalidRequest
                        ) {
                            entry!!.cachedPermit = null
                            entry.disabledUntilMs = finishedAt + disabledCooldownMs
                        }
                    }
                }
            }
        }
        owned.complete(result)
        return interpretMintResult(result, permitMs = elapsed)
    }

    private fun interpretMintResult(
        result: DictationPermitResult,
        permitMs: Long,
    ): DictationReusablePermitAcquireResult =
        when (result) {
            is DictationPermitResult.Issued -> {
                if (result.permit.reusable) {
                    DictationReusablePermitAcquireResult.Ready(
                        permit = result.permit,
                        fromCache = false,
                        permitMs = permitMs,
                    )
                } else {
                    // Fail-closed: never treat a single-use permit as reusable.
                    DictationReusablePermitAcquireResult.FallbackToSingleUse(reusableDisabled = false)
                }
            }
            is DictationPermitResult.Refused -> {
                when (result.error.code) {
                    DictationErrorCode.ReusableDisabled ->
                        DictationReusablePermitAcquireResult.FallbackToSingleUse(reusableDisabled = true)
                    DictationErrorCode.InvalidRequest ->
                        DictationReusablePermitAcquireResult.FallbackToSingleUse(reusableDisabled = false)
                    else ->
                        DictationReusablePermitAcquireResult.Refused(result)
                }
            }
        }

    /** Records a temporary disabled cooldown for [scopeKey] and evicts cached state. */
    fun markReusableDisabled(scopeKey: String) {
        val socketsToClose = mutableListOf<DictationStreamSocket>()
        synchronized(lock) {
            val entry = entryLocked(scopeKey)
            entry.generation = ++nextScopeGeneration
            entry.warmGeneration += 1L
            entry.cachedPermit = null
            entry.disabledUntilMs = clock.nowMs() + disabledCooldownMs
            entry.inFlightWarmJob?.cancel()
            entry.inFlightWarmJob = null
            entry.inFlightWarmDial = null
            entry.warmSlot?.let { slot ->
                slot.recycleJob?.cancel()
                socketsToClose += slot.stream.socket
            }
            entry.warmSlot = null
        }
        socketsToClose.forEach { closeSocketAsync(it, DICTATION_CLOSE_REASON_WARM_DISPOSED) }
    }

    /**
     * Immediately evicts the cached 1-hour permit, cooldown, in-flight mint/warm dial, and warm
     * WebSocket for [scopeKey] (e.g. personal dictionary updated, server removed, flag turned OFF).
     */
    fun invalidateScope(scopeKey: String, reason: String = DICTATION_CLOSE_REASON_WARM_DISPOSED) {
        val socketsToClose = mutableListOf<DictationStreamSocket>()
        synchronized(lock) {
            val entry = scopes.remove(scopeKey) ?: return
            entry.generation = ++nextScopeGeneration
            entry.warmGeneration += 1L
            entry.cachedPermit = null
            entry.disabledUntilMs = null
            entry.inFlightWarmJob?.cancel()
            entry.inFlightWarmJob = null
            entry.inFlightWarmDial = null
            entry.inFlightMint = null
            entry.warmSlot?.let { slot ->
                slot.recycleJob?.cancel()
                socketsToClose += slot.stream.socket
            }
            entry.warmSlot = null
        }
        socketsToClose.forEach { closeSocketAsync(it, reason) }
    }

    /**
     * Closes all idle warm WebSockets across every scope while preserving valid 1-hour tokens in memory
     * (e.g. active server switched or app moved to background).
     */
    fun closeWarmStreams(reason: String = DICTATION_CLOSE_REASON_WARM_DISPOSED) {
        val socketsToClose = mutableListOf<DictationStreamSocket>()
        synchronized(lock) {
            globalWarmGeneration += 1L
            for (entry in scopes.values) {
                entry.warmGeneration += 1L
                entry.inFlightWarmJob?.cancel()
                entry.inFlightWarmJob = null
                entry.inFlightWarmDial = null
                entry.warmSlot?.let { slot ->
                    slot.recycleJob?.cancel()
                    socketsToClose += slot.stream.socket
                }
                entry.warmSlot = null
            }
        }
        socketsToClose.forEach { closeSocketAsync(it, reason) }
    }

    /**
     * Immediately wipes ALL cached tokens, cooldowns, in-flight mints, and warm WebSockets across
     * every scope (logout, account switch, 401 session clear).
     */
    fun clearAll(reason: String = DICTATION_CLOSE_REASON_WARM_DISPOSED) {
        val socketsToClose = mutableListOf<DictationStreamSocket>()
        synchronized(lock) {
            globalGeneration += 1L
            globalWarmGeneration += 1L
            for (entry in scopes.values) {
                entry.generation += 1L
                entry.warmGeneration += 1L
                entry.cachedPermit = null
                entry.disabledUntilMs = null
                entry.inFlightWarmJob?.cancel()
                entry.inFlightWarmJob = null
                entry.inFlightWarmDial = null
                entry.inFlightMint = null
                entry.warmSlot?.let { slot ->
                    slot.recycleJob?.cancel()
                    socketsToClose += slot.stream.socket
                }
                entry.warmSlot = null
            }
            scopes.clear()
        }
        socketsToClose.forEach { closeSocketAsync(it, reason) }
    }

    private suspend fun openWarmSocketIfNeeded(
        scopeKey: String,
        permit: DictationPermit,
        streamTransport: DictationStreamTransport,
    ): Boolean {
        var existingDeferred: CompletableDeferred<Boolean>? = null
        var ownedDeferred: CompletableDeferred<Boolean>? = null
        var snapshot: WarmDialSnapshot? = null
        synchronized(lock) {
            val entry = scopes[scopeKey] ?: return false
            val now = clock.nowMs()
            if (!isPermitUsableLocked(permit, now) || isDisabledLocked(entry, now)) return false
            val existing = entry.warmSlot
            if (existing != null && (now - existing.stream.openedAtMs) < warmMaxAgeMs) {
                return true
            }
            val inFlight = entry.inFlightWarmDial
            if (inFlight != null && !inFlight.isCompleted) {
                existingDeferred = inFlight
            } else {
                val created = CompletableDeferred<Boolean>()
                entry.inFlightWarmDial = created
                ownedDeferred = created
                snapshot =
                    WarmDialSnapshot(
                        permit = permit,
                        scopeGen = entry.generation,
                        globalGen = globalGeneration,
                        warmGen = entry.warmGeneration,
                        globalWarmGen = globalWarmGeneration,
                    )
            }
        }
        val toAwait = existingDeferred
        if (toAwait != null) {
            return try {
                toAwait.await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
        }
        val owned = ownedDeferred!!
        val dialSnapshot = snapshot!!
        val opened =
            try {
                dialAndStoreWarmSocket(
                    scopeKey = scopeKey,
                    permit = dialSnapshot.permit,
                    expectedScopeGen = dialSnapshot.scopeGen,
                    expectedGlobalGen = dialSnapshot.globalGen,
                    expectedWarmGen = dialSnapshot.warmGen,
                    expectedGlobalWarmGen = dialSnapshot.globalWarmGen,
                    streamTransport = streamTransport,
                )
            } catch (cancelled: CancellationException) {
                synchronized(lock) {
                    val entry = scopes[scopeKey]
                    if (entry != null && entry.inFlightWarmDial === owned) {
                        entry.inFlightWarmDial = null
                    }
                }
                owned.complete(false)
                throw cancelled
            } catch (_: Throwable) {
                false
            }
        synchronized(lock) {
            val entry = scopes[scopeKey]
            if (entry != null && entry.inFlightWarmDial === owned) {
                entry.inFlightWarmDial = null
            }
        }
        owned.complete(opened)
        return opened
    }

    private suspend fun dialAndStoreWarmSocket(
        scopeKey: String,
        permit: DictationPermit,
        expectedScopeGen: Long,
        expectedGlobalGen: Long,
        expectedWarmGen: Long,
        expectedGlobalWarmGen: Long,
        streamTransport: DictationStreamTransport,
    ): Boolean {
        // Omit the 1-hour permit's traceId so holt-live mints a fresh unique trace_id per utterance on `ready` (holt-live#50).
        val primaryResult = tryDialReusableSocket(permit.url, permit.token, streamTransport)
        val (openedSocket, usedUrl, usedFallback) =
            if (primaryResult != null) {
                Triple(primaryResult, permit.url, false)
            } else {
                val fallback = permit.fallbackUrl?.takeIf { it != permit.url } ?: return false
                val fbSocket = tryDialReusableSocket(fallback, permit.token, streamTransport) ?: return false
                Triple(fbSocket, fallback, true)
            }

        val openedAt = clock.nowMs()
        val warmStream =
            DictationWarmStream(
                permit = permit,
                url = usedUrl,
                usedFallbackUrl = usedFallback,
                socket = openedSocket,
                openedAtMs = openedAt,
            )

        var displacedSocket: DictationStreamSocket? = null
        var storedSlot: WarmSlot? = null
        val accepted =
            synchronized(lock) {
                val entry = scopes[scopeKey]
                val valid =
                    entry != null &&
                        entry.generation == expectedScopeGen &&
                        globalGeneration == expectedGlobalGen &&
                        entry.warmGeneration == expectedWarmGen &&
                        globalWarmGeneration == expectedGlobalWarmGen &&
                        isPermitUsableLocked(permit, openedAt) &&
                        !isDisabledLocked(entry, openedAt)
                if (!valid) {
                    false
                } else {
                    entry!!.warmSlot?.let { old ->
                        old.recycleJob?.cancel()
                        displacedSocket = old.stream.socket
                    }
                    val slot = WarmSlot(warmStream)
                    entry.warmSlot = slot
                    storedSlot = slot
                    true
                }
            }

        if (!accepted) {
            closeSocketSafely(openedSocket, DICTATION_CLOSE_REASON_WARM_DISPOSED)
            return false
        }
        displacedSocket?.let { closeSocketAsync(it, DICTATION_CLOSE_REASON_WARM_RECYCLED) }

        val slot = storedSlot!!
        val recycleJob =
            scope.launch {
                delay(warmMaxAgeMs)
                var toClose: DictationStreamSocket? = null
                synchronized(lock) {
                    val entry = scopes[scopeKey]
                    if (entry != null && entry.warmSlot === slot) {
                        entry.warmSlot = null
                        toClose = slot.stream.socket
                    }
                }
                toClose?.let { closeSocketSafely(it, DICTATION_CLOSE_REASON_WARM_RECYCLED) }
            }
        synchronized(lock) {
            val entry = scopes[scopeKey]
            if (entry == null || entry.warmSlot !== slot) {
                recycleJob.cancel()
            } else {
                slot.recycleJob = recycleJob
            }
        }
        return true
    }

    private suspend fun tryDialReusableSocket(
        baseUrl: String,
        token: String,
        streamTransport: DictationStreamTransport,
    ): DictationStreamSocket? {
        if (!isValidDictationStreamUrl(baseUrl, allowInsecureLocalhost = allowInsecureLocalhost)) return null
        if (!isValidDictationPermitToken(token)) return null
        val sanitizedUrl = stripDictationStreamUrlTraceParam(baseUrl).first
        return try {
            streamTransport.open(
                url = sanitizedUrl,
                headers = mapOf("Authorization" to "Bearer $token"),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }

    private fun closeSocketAsync(socket: DictationStreamSocket, reason: String) {
        scope.launch {
            closeSocketSafely(socket, reason)
        }
    }

    private suspend fun closeSocketSafely(socket: DictationStreamSocket, reason: String) {
        withContext(NonCancellable) {
            runCatching { socket.close(code = DICTATION_WS_NORMAL_CLOSURE, reason = reason) }
        }
    }

    private data class WarmDialSnapshot(
        val permit: DictationPermit,
        val scopeGen: Long,
        val globalGen: Long,
        val warmGen: Long,
        val globalWarmGen: Long,
    )
}
