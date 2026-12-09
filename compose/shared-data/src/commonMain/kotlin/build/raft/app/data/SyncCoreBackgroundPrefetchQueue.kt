package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `mobile.prefetch.completed`: one finished background prefetch (#proj-mobile:#604). */
@RaftCoreInternalApi const val SyncCorePrefetchCompletedTraceName = "mobile.prefetch.completed"

/**
 * `mobile.prefetch.outcome`: whether a fetched prefetch was opened within [SyncCorePrefetchBudget.outcomeWindowMillis]
 * (`hit = true`, at the open) or not (`hit = false`, when the window closed). `prefetch_wasted_ratio` =
 * `count(hit = false) / count(*)`; the rollout gate is ≤ 65 %.
 */
@RaftCoreInternalApi const val SyncCorePrefetchOutcomeTraceName = "mobile.prefetch.outcome"

/** What a P1 target opens as. */
@RaftCoreInternalApi enum class SyncCorePrefetchKind(val wireValue: String) {
    /** A task v2 conversation (`channels.type = 'task'`), opened at its latest page. */
    TaskConversation("task_conversation"),
    /** A reply thread under a channel message, opened at its latest page. */
    ReplyThread("reply_thread"),
}

/**
 * One conversation the open channel shows in its viewport: a task conversation or a reply thread.
 * [channelId] is the conversation's own channel (the task conversation, or the thread's stream channel);
 * a reply thread also names its parent pair. [distanceFromCenter] is in rows from the viewport's centre.
 */
@RaftCoreInternalApi data class SyncCorePrefetchTarget(
    val serverId: String,
    val kind: SyncCorePrefetchKind,
    val channelId: String,
    val parentChannelId: String? = null,
    val parentMessageId: String? = null,
    val replyCount: Int = 0,
    val unread: Boolean = false,
    val distanceFromCenter: Int = 0,
) {
    val key: String get() = "$serverId/$channelId"
}

/** What one prefetch's fetch came to (the request outcome is read from its [RaftPrefetchRequestContext]). */
@RaftCoreInternalApi enum class SyncCorePrefetchResult(val wireValue: String) {
    /** The latest page was fetched and written where the open reads it. */
    Fetched("fetched"),
    /** Nothing to do after all: the stores already held current content, or the open got there first. */
    Skipped("skipped"),
    /** The server answered with nothing to show. */
    Empty("empty"),
    /** No access (403 / 404 and the like). */
    NoPermission("no_permission"),
    /** Any other failure (network, 5xx, 429, a stale owner). */
    Error("error"),
}

@RaftCoreInternalApi data class SyncCorePrefetchFetchOutcome(
    val result: SyncCorePrefetchResult,
    val errorCode: String? = null,
)

/**
 * How the surface that submitted a viewport loads one of its targets. Bound to the submitting page's data
 * source, so the fetch goes through that page's own stores and owner fences.
 */
@RaftCoreInternalApi interface SyncCorePrefetchFetcher {
    /** True when the stores the open reads already hold this target's current content. */
    suspend fun isFresh(target: SyncCorePrefetchTarget): Boolean

    /** Fetches the target's latest page into the stores the open reads. Runs inside a [RaftPrefetchRequestContext]. */
    suspend fun fetch(target: SyncCorePrefetchTarget): SyncCorePrefetchFetchOutcome
}

/** The network the device is on, as far as the prefetch policy is concerned. */
@RaftCoreInternalApi enum class SyncCorePrefetchNetwork(val wireValue: String) {
    /** Wi-Fi / Ethernet, not metered. */
    Unmetered("unmetered"),
    /** Cellular or any metered link. */
    Metered("metered"),
    Offline("offline"),
}

/**
 * The device conditions the queue pauses on (RFC v2 §3.4.5): Low Power / Power Saver and Low Data / Data
 * Saver pause it; so does no network. [Unmetered] allows two prefetches at once, anything else one.
 */
@RaftCoreInternalApi data class SyncCorePrefetchDeviceState(
    val network: SyncCorePrefetchNetwork,
    val lowPowerMode: Boolean = false,
    val dataSaver: Boolean = false,
) {
    val pauseReason: String?
        get() =
            when {
                network == SyncCorePrefetchNetwork.Offline -> "offline"
                lowPowerMode -> "low_power"
                dataSaver -> "data_saver"
                else -> null
            }

    val maxConcurrency: Int
        get() = if (network == SyncCorePrefetchNetwork.Unmetered) 2 else 1

    companion object {
        /** What a platform that cannot tell reports: paused (fail closed). */
        val Unknown = SyncCorePrefetchDeviceState(network = SyncCorePrefetchNetwork.Offline)
    }
}

/** Reads the current [SyncCorePrefetchDeviceState]; cheap enough to call before every prefetch. */
@RaftCoreInternalApi fun interface SyncCorePrefetchDeviceConditions {
    fun current(): SyncCorePrefetchDeviceState
}

/** The platform's reader (Android: ConnectivityManager / PowerManager; iOS: NWPath / NSProcessInfo). */
@RaftCoreInternalApi expect fun platformSyncCorePrefetchDeviceConditions(): SyncCorePrefetchDeviceConditions

/** Where the queue's two trace events go; production: [RaftClientTraceEvents]. */
@RaftCoreInternalApi fun interface SyncCorePrefetchTelemetry {
    fun emit(serverId: String, name: String, attrs: JsonObject)

    companion object {
        val ClientTrace = SyncCorePrefetchTelemetry { serverId, name, attrs ->
            RaftClientTraceEvents.sender.emit(serverId, name, attrs)
        }
    }
}

/** The queue's limits (RFC v2 §3.4, Tenny's points 3 and 4). */
@RaftCoreInternalApi data class SyncCorePrefetchBudget(
    /** The viewport must stay unchanged this long before anything is fetched. */
    val settleMillis: Long = 300L,
    /** Token bucket: at most this many prefetches in a burst ... */
    val bucketCapacity: Int = 4,
    /** ... and one more token every this long (1.5 / min steady state). */
    val refillMillis: Long = 40_000L,
    /** A target fetched (or tried) less than this long ago is not fetched again. */
    val recentPrefetchSkipMillis: Long = 60_000L,
    /** A `429`'s `Retry-After` is clamped to this range. */
    val retryAfterMinMillis: Long = 5_000L,
    val retryAfterMaxMillis: Long = 300_000L,
    /** Backoff after a 429 without `Retry-After`, a 5xx or no answer: the n-th failure in a row waits [n-1]. */
    val failureBackoffMillis: List<Long> = listOf(10_000L, 30_000L, 120_000L),
    /** After this many failures in a row the queue waits for its backoff AND a foreground open. */
    val pauseAfterConsecutiveFailures: Int = 3,
    /** How long a fetched prefetch has to be opened to count as a hit. */
    val outcomeWindowMillis: Long = 600_000L,
    /** At most this many targets of one viewport are kept (closest to the centre first). */
    val maxTargetsPerViewport: Int = 8,
    /** While paused by device conditions, look again this often. */
    val conditionsPollMillis: Long = 30_000L,
)

/**
 * Sync Core silent background prefetch (#proj-mobile:#604, RFC v2 §3, Phase 1 = P1): while a channel is
 * open, the latest page of the task conversations and reply threads in its viewport is fetched in the
 * background, into the stores their open reads, so opening one shows fresh content at once.
 *
 * Never in the way of the foreground:
 * - waits [settleMillis][SyncCorePrefetchBudget.settleMillis] after the viewport last changed, and for
 *   [SharedForegroundLoadGate] to be idle (no page loading its first content) before each start;
 * - one prefetch at a time on a metered network, two on an unmetered one; every request is a Background
 *   read carrying `X-Raft-Prefetch` ([RaftPrefetchRequestContext]);
 * - a token bucket (capacity 4, one token per 40 s) caps the rate; a `429`'s `Retry-After` (clamped to
 *   5..300 s) and an exponential backoff on 5xx / no answer stop it; three failures in a row pause it
 *   until the backoff ran out and the person opened something;
 * - paused while the app is in the background, in Low Power / Power Saver, on Low Data / Data Saver, or
 *   offline; the flag ([enabled]) off queues nothing.
 *
 * A viewport replaces the previous one: a target that left it leaves the waiting queue (one already
 * fetching finishes). Another owner (account, server, auth generation) clears everything and cancels
 * what is in flight. Nothing here marks anything read: a fetch is a read of the latest page only.
 *
 * Telemetry: [SyncCorePrefetchCompletedTraceName] per prefetch and [SyncCorePrefetchOutcomeTraceName] per
 * fetched target (opened within [outcomeWindowMillis][SyncCorePrefetchBudget.outcomeWindowMillis] or not).
 */
@RaftCoreInternalApi class SyncCoreBackgroundPrefetchQueue(
    private val scope: CoroutineScope,
    private val foregroundLoadGate: SharedForegroundLoadGate,
    private val enabled: (serverId: String) -> Boolean,
    private val deviceConditions: SyncCorePrefetchDeviceConditions = platformSyncCorePrefetchDeviceConditions(),
    private val appForeground: StateFlow<Boolean> = RaftProcessForegroundGate.foreground,
    private val telemetry: SyncCorePrefetchTelemetry = SyncCorePrefetchTelemetry.ClientTrace,
    private val budget: SyncCorePrefetchBudget = SyncCorePrefetchBudget(),
    private val tier: RaftPrefetchTier = RaftPrefetchTier.P1,
    private val nowMillis: () -> Long = foregroundLoadGate.nowMillis,
    private val diagnostics: (String) -> Unit = {},
) {
    private class Pending(val target: SyncCorePrefetchTarget, val enqueuedAtMillis: Long)

    private class Fetched(val target: SyncCorePrefetchTarget, val completedAtMillis: Long, val token: Long)

    private val lock = SynchronizedObject()
    private var surfaceKey: String? = null
    private var ownerKey: String? = null
    private var fetcher: SyncCorePrefetchFetcher? = null
    private var pending: List<Pending> = emptyList()
    private var settleUntilMillis: Long = Long.MIN_VALUE
    private val inFlight = mutableMapOf<String, Job>()
    private val lastAttemptAtMillis = LinkedHashMap<String, Long>()
    private val fetched = mutableMapOf<String, Fetched>()
    private var nextFetchedToken = 0L
    private var tokens: Int = budget.bucketCapacity
    private var lastRefillAtMillis: Long = Long.MIN_VALUE
    private var backoffUntilMillis: Long = Long.MIN_VALUE
    private var consecutiveFailures = 0
    private var pausedForFailures = false
    private var foregroundOpenSincePause = false
    private val wake = MutableStateFlow(0L)
    private var pumpJob: Job? = null
    private var watchedOwnerJob: Job? = null

    init {
        foregroundLoadGate.addThreadOpenListener(::onForegroundThreadOpened)
    }

    /** Prefetches in flight now (tests, diagnostics). */
    val inFlightCount: Int get() = synchronized(lock) { inFlight.size }

    /** Targets waiting now, in fetch order (tests, diagnostics). */
    val pendingTargets: List<SyncCorePrefetchTarget> get() = synchronized(lock) { pending.map { it.target } }

    /** Tokens left in the bucket now (tests, diagnostics). */
    val availableTokens: Int get() = synchronized(lock) { refillLocked(nowMillis()); tokens }

    /**
     * The viewport of [surfaceKey] now holds [targets]. Replaces whatever another surface or an earlier
     * viewport queued; an empty list (a page that has nothing to prefetch, or the flag off) just clears.
     * [owner] names the account / server / auth generation the page reads under; a change clears all.
     * [ownerJob] is the page's lifetime: when it ends, its viewport is dropped.
     */
    fun submitViewport(
        surfaceKey: String,
        owner: String,
        targets: List<SyncCorePrefetchTarget>,
        fetcher: SyncCorePrefetchFetcher,
        ownerJob: Job? = null,
    ) {
        val now = nowMillis()
        val admitted =
            targets
                .filter { target -> target.channelId.isNotBlank() && target.serverId.isNotBlank() && enabled(target.serverId) }
                .distinctBy { it.key }
                .sortedWith(compareBy<SyncCorePrefetchTarget>({ !it.unread }, { it.distanceFromCenter }))
                .take(budget.maxTargetsPerViewport)
        val cancelled =
            synchronized(lock) {
                val cancelledJobs =
                    if (ownerKey != null && ownerKey != owner) {
                        clearOwnerLocked()
                    } else {
                        emptyList()
                    }
                ownerKey = owner
                this.surfaceKey = surfaceKey
                this.fetcher = fetcher
                pending =
                    admitted
                        .filter { target -> target.key !in inFlight }
                        .map { target ->
                            Pending(target, pending.firstOrNull { it.target.key == target.key }?.enqueuedAtMillis ?: now)
                        }
                settleUntilMillis = now + budget.settleMillis
                ensurePumpLocked()
                cancelledJobs
            }
        cancelled.forEach { it.cancel() }
        val watchOwnerJob =
            ownerJob != null &&
                synchronized(lock) {
                    (watchedOwnerJob !== ownerJob).also { changed -> if (changed) watchedOwnerJob = ownerJob }
                }
        if (watchOwnerJob) ownerJob?.invokeOnCompletion { detach(surfaceKey) }
        if (admitted.isNotEmpty()) {
            diagnostics("sync_core_prefetch_viewport surface=$surfaceKey targets=${admitted.size} submitted=${targets.size}")
        }
        poke()
    }

    /** [surfaceKey] closed: its waiting targets are dropped (in-flight ones finish). */
    fun detach(surfaceKey: String) {
        synchronized(lock) {
            if (this.surfaceKey != surfaceKey) return
            this.surfaceKey = null
            fetcher = null
            pending = emptyList()
        }
        poke()
    }

    /** Sign-out / account change: drop everything and cancel what is in flight. */
    fun clear() {
        val cancelled = synchronized(lock) { clearOwnerLocked().also { ownerKey = null } }
        cancelled.forEach { it.cancel() }
        poke()
    }

    private fun clearOwnerLocked(): List<Job> {
        val jobs = inFlight.values.toList()
        inFlight.clear()
        pending = emptyList()
        fetcher = null
        surfaceKey = null
        lastAttemptAtMillis.clear()
        fetched.clear()
        return jobs
    }

    private fun poke() {
        wake.update { it + 1 }
    }

    private fun ensurePumpLocked() {
        if (pumpJob?.isActive == true) return
        pumpJob =
            scope.launch {
                launch { appForeground.collect { poke() } }
                pumpLoop()
            }
    }

    private suspend fun pumpLoop() {
        while (true) {
            val seen = wake.value
            val waitMillis = step()
            if (waitMillis == 0L) continue
            if (waitMillis == Long.MAX_VALUE) {
                wake.first { it != seen }
            } else {
                withTimeoutOrNull(waitMillis) { wake.first { it != seen } }
            }
        }
    }

    /** Starts at most one prefetch; returns how long to wait before looking again (0: at once). */
    private suspend fun step(): Long {
        val now = nowMillis()
        val decision =
            synchronized(lock) {
                if (pending.isEmpty() || fetcher == null) return@synchronized Decision.Wait(Long.MAX_VALUE)
                if (!appForeground.value) return@synchronized Decision.Wait(Long.MAX_VALUE)
                if (now < settleUntilMillis) return@synchronized Decision.Wait(settleUntilMillis - now)
                if (now < backoffUntilMillis) return@synchronized Decision.Wait(backoffUntilMillis - now)
                if (pausedForFailures && !foregroundOpenSincePause) return@synchronized Decision.Wait(Long.MAX_VALUE)
                Decision.Look
            }
        if (decision is Decision.Wait) return decision.millis
        val device = deviceConditions.current()
        device.pauseReason?.let { return budget.conditionsPollMillis }
        if (synchronized(lock) { inFlight.size } >= device.maxConcurrency) return Long.MAX_VALUE
        if (foregroundLoadGate.activeCount() > 0) {
            foregroundLoadGate.awaitIdle()
            return 0L
        }
        val candidate =
            synchronized(lock) {
                pending.firstOrNull()?.also { pending = pending.drop(1) }?.let { it to fetcher }
            } ?: return 0L
        val (next, boundFetcher) = candidate
        boundFetcher ?: return 0L
        val target = next.target
        skipReason(target, next.enqueuedAtMillis, boundFetcher)?.let { reason ->
            diagnostics("sync_core_prefetch_skip reason=$reason kind=${target.kind.wireValue} target=${target.channelId.take(8)}")
            return 0L
        }
        val tokenWait =
            synchronized(lock) {
                refillLocked(nowMillis())
                if (tokens > 0) {
                    tokens -= 1
                    null
                } else {
                    // Put it back at the front; it waits for the next token.
                    pending = listOf(next) + pending.filter { it.target.key != target.key }
                    (lastRefillAtMillis + budget.refillMillis - nowMillis()).coerceAtLeast(1L)
                }
            }
        if (tokenWait != null) return tokenWait
        launchPrefetch(next, boundFetcher, device)
        return 0L
    }

    private sealed interface Decision {
        data class Wait(val millis: Long) : Decision
        data object Look : Decision
    }

    private suspend fun skipReason(
        target: SyncCorePrefetchTarget,
        enqueuedAtMillis: Long,
        boundFetcher: SyncCorePrefetchFetcher,
    ): String? {
        val now = nowMillis()
        val recent = synchronized(lock) { lastAttemptAtMillis[target.key] }
        if (recent != null && now - recent < budget.recentPrefetchSkipMillis) return "recent"
        if (
            foregroundLoadGate.foregroundOpenedSince(
                sinceMillis = enqueuedAtMillis,
                serverId = target.serverId,
                threadId = target.channelId,
                parentChannelId = target.parentChannelId.orEmpty(),
                parentMessageId = target.parentMessageId.orEmpty(),
            )
        ) {
            return "foreground_open_owns_load"
        }
        val fresh =
            try {
                boundFetcher.isFresh(target)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                false
            }
        return if (fresh) "fresh" else null
    }

    private fun refillLocked(now: Long) {
        if (lastRefillAtMillis == Long.MIN_VALUE) {
            lastRefillAtMillis = now
            return
        }
        if (tokens >= budget.bucketCapacity) {
            lastRefillAtMillis = now
            return
        }
        val elapsed = now - lastRefillAtMillis
        if (elapsed < budget.refillMillis) return
        val earned = (elapsed / budget.refillMillis).toInt()
        tokens = (tokens + earned).coerceAtMost(budget.bucketCapacity)
        lastRefillAtMillis = if (tokens >= budget.bucketCapacity) now else lastRefillAtMillis + earned * budget.refillMillis
    }

    private fun launchPrefetch(next: Pending, boundFetcher: SyncCorePrefetchFetcher, device: SyncCorePrefetchDeviceState) {
        val target = next.target
        synchronized(lock) {
            val job =
                scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    runPrefetch(next, boundFetcher, device)
                }
            inFlight[target.key] = job
            job.invokeOnCompletion {
                synchronized(lock) { if (inFlight[target.key] === job) inFlight.remove(target.key) }
                poke()
            }
            job
        }.start()
    }

    private suspend fun runPrefetch(next: Pending, boundFetcher: SyncCorePrefetchFetcher, device: SyncCorePrefetchDeviceState) {
        val target = next.target
        val startedAt = nowMillis()
        val request = RaftPrefetchRequestContext(tier)
        val outcome =
            try {
                withContext(request) { boundFetcher.fetch(target) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, errorCode = throwable::class.simpleName ?: "exception")
            }
        val finishedAt = nowMillis()
        val status = request.status
        val failure = status != null && (status == 429 || status >= 500 || status == 0)
        synchronized(lock) {
            rememberAttemptLocked(target.key, finishedAt)
            if (failure && outcome.result != SyncCorePrefetchResult.Fetched) {
                consecutiveFailures += 1
                val retryAfter =
                    request.retryAfterMillis
                        ?.takeIf { status == 429 }
                        ?.coerceIn(budget.retryAfterMinMillis, budget.retryAfterMaxMillis)
                val backoff =
                    retryAfter
                        ?: budget.failureBackoffMillis[
                            (consecutiveFailures - 1).coerceIn(0, budget.failureBackoffMillis.lastIndex)
                        ]
                backoffUntilMillis = maxOf(backoffUntilMillis, finishedAt + backoff)
                if (consecutiveFailures >= budget.pauseAfterConsecutiveFailures) {
                    pausedForFailures = true
                    foregroundOpenSincePause = false
                }
            } else if (outcome.result == SyncCorePrefetchResult.Fetched) {
                consecutiveFailures = 0
                pausedForFailures = false
            }
        }
        emitCompleted(target, outcome, request, device, queuedMs = startedAt - next.enqueuedAtMillis, durationMs = finishedAt - startedAt)
        diagnostics(
            "sync_core_prefetch_result result=${outcome.result.wireValue} kind=${target.kind.wireValue} " +
                "target=${target.channelId.take(8)} status=${status ?: "none"} code=${outcome.errorCode.orEmpty()} " +
                "durationMs=${finishedAt - startedAt} refusedWrites=${request.refusedWrites}"
        )
        if (outcome.result == SyncCorePrefetchResult.Fetched) trackFetched(target, finishedAt)
    }

    private fun rememberAttemptLocked(key: String, atMillis: Long) {
        lastAttemptAtMillis.remove(key)
        lastAttemptAtMillis[key] = atMillis
        while (lastAttemptAtMillis.size > MaxRememberedAttempts) {
            lastAttemptAtMillis.remove(lastAttemptAtMillis.keys.first())
        }
    }

    private fun trackFetched(target: SyncCorePrefetchTarget, completedAtMillis: Long) {
        val token =
            synchronized(lock) {
                val token = ++nextFetchedToken
                fetched[target.key] = Fetched(target, completedAtMillis, token)
                token
            }
        scope.launch {
            delay(budget.outcomeWindowMillis)
            val expired =
                synchronized(lock) {
                    fetched[target.key]?.takeIf { it.token == token }?.also { fetched.remove(target.key) }
                } ?: return@launch
            emitOutcome(expired, hit = false, atMillis = nowMillis())
        }
    }

    private fun onForegroundThreadOpened(thread: SharedForegroundThreadKey) {
        val now = nowMillis()
        val hit =
            synchronized(lock) {
                if (pausedForFailures) foregroundOpenSincePause = true
                val match =
                    fetched.values.firstOrNull { entry ->
                        val target = entry.target
                        thread.matches(
                            serverId = target.serverId,
                            threadId = target.channelId,
                            parentChannelId = target.parentChannelId.orEmpty(),
                            parentMessageId = target.parentMessageId.orEmpty(),
                        )
                    }
                match?.also { fetched.remove(it.target.key) }
            }
        if (hit != null) emitOutcome(hit, hit = true, atMillis = now)
        poke()
    }

    private fun emitCompleted(
        target: SyncCorePrefetchTarget,
        outcome: SyncCorePrefetchFetchOutcome,
        request: RaftPrefetchRequestContext,
        device: SyncCorePrefetchDeviceState,
        queuedMs: Long,
        durationMs: Long,
    ) {
        val attrs =
            buildMap {
                put("tier", JsonPrimitive(tier.wireValue))
                put("kind", JsonPrimitive(target.kind.wireValue))
                put("result", JsonPrimitive(outcome.result.wireValue))
                outcome.errorCode?.let { put("error_code", JsonPrimitive(it.take(64))) }
                request.status?.let { put("http_status", JsonPrimitive(it)) }
                put("requests", JsonPrimitive(request.sent))
                put("refused_writes", JsonPrimitive(request.refusedWrites))
                put("unread", JsonPrimitive(target.unread))
                put("network", JsonPrimitive(device.network.wireValue))
                put("queued_ms", JsonPrimitive(queuedMs.coerceAtLeast(0L)))
                put("duration_ms", JsonPrimitive(durationMs.coerceAtLeast(0L)))
            }
        runCatching { telemetry.emit(target.serverId, SyncCorePrefetchCompletedTraceName, JsonObject(attrs)) }
    }

    private fun emitOutcome(entry: Fetched, hit: Boolean, atMillis: Long) {
        val attrs =
            mapOf(
                "tier" to JsonPrimitive(tier.wireValue),
                "kind" to JsonPrimitive(entry.target.kind.wireValue),
                "hit" to JsonPrimitive(hit),
                "unread" to JsonPrimitive(entry.target.unread),
                "age_ms" to JsonPrimitive((atMillis - entry.completedAtMillis).coerceAtLeast(0L)),
                "window_ms" to JsonPrimitive(budget.outcomeWindowMillis),
            )
        runCatching { telemetry.emit(entry.target.serverId, SyncCorePrefetchOutcomeTraceName, JsonObject(attrs)) }
    }

    private companion object {
        const val MaxRememberedAttempts = 256
    }
}
