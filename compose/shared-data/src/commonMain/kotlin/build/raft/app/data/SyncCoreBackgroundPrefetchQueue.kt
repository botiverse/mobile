package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `mobile.prefetch.completed`: one finished background prefetch (#proj-mobile:#604). */
@RaftCoreInternalApi const val SyncCorePrefetchCompletedTraceName = "mobile.prefetch.completed"

/**
 * `mobile.prefetch.outcome`: what became of a fetched prefetch. `hit = true` (= `served_from_prefetch`) only
 * when an open took the prefetched payload as its answer without a request of its own (it consumed the
 * ready prewarm, or joined the prefetch still in flight); reported at that open. An open that fetched for
 * itself anyway (the prefetch older than the ready window, a route mismatch, a failure) reports
 * `hit = false, opened = true` at the open; a target nobody opened within
 * [SyncCorePrefetchBudget.outcomeWindowMillis] reports `hit = false` when the window closes.
 * `prefetch_wasted_ratio` = `count(hit = false) / count(*)`; the rollout gate is ≤ 65 %.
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
    /** Stopped by the queue (owner change, app backgrounded) before it finished. */
    Cancelled("cancelled"),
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

    /**
     * How long the account loads nothing ahead of a tap on any server ([PrewarmRateLimitPause]); 0 when it may.
     * Targets keep waiting until then, beside the queue's own backoff.
     */
    suspend fun pausedForMillis(): Long = 0L

    /**
     * Fetches the target's latest page into the stores the open reads. Runs inside a [RaftPrefetchRequestContext].
     * [submittedOwner] is the owner the target was queued under: when the owner read at fetch time differs
     * (sign-out, account / server / auth generation change since), nothing is fetched.
     */
    suspend fun fetch(target: SyncCorePrefetchTarget, submittedOwner: String): SyncCorePrefetchFetchOutcome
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
    /** The platform cannot tell yet (iOS before its first path update): the queue looks again soon. */
    val undetermined: Boolean = false,
) {
    val pauseReason: String?
        get() =
            when {
                undetermined -> "undetermined"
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

        /** Not known yet (no platform reading so far): paused, looked at again after a short while. */
        val Undetermined = SyncCorePrefetchDeviceState(network = SyncCorePrefetchNetwork.Offline, undetermined = true)
    }
}

/** Reads the current [SyncCorePrefetchDeviceState]; cheap enough to call before every prefetch. */
@RaftCoreInternalApi fun interface SyncCorePrefetchDeviceConditions {
    fun current(): SyncCorePrefetchDeviceState

    /** Emits when the platform sees the conditions change; the queue looks again at once. Null: polled only. */
    val changes: Flow<Any?>? get() = null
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
    /** While the platform cannot tell the conditions yet ([SyncCorePrefetchDeviceState.undetermined]), this often. */
    val undeterminedPollMillis: Long = 1_000L,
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
 *   offline; going to the background also stops what is in flight. The flag ([enabled]) off queues
 *   nothing, and turning it off drops what waits (checked again before every start).
 *
 * Costs nothing while idle: the pump (and its foreground / device watchers) runs only while targets wait
 * or a prefetch is in flight, and ends when both are done. Re-submitting the same target keys is a no-op (the
 * settle is not restarted, so a busy channel whose rows change but whose viewport does not still settles);
 * the targets still waiting take the newer details (reply count, unread).
 *
 * A viewport replaces the previous one: a target that left it leaves the waiting queue (one already
 * fetching finishes). Another owner (account, server, auth generation; [clear]) drops everything and
 * aborts what is in flight; an aborted prefetch keeps counting toward the concurrency limit until its work
 * has really ended (part of it runs on the payload store's scope), and the answers it saw still feed the
 * backoff. Nothing here marks anything read: a fetch is a read of the latest page only.
 *
 * Telemetry: [SyncCorePrefetchCompletedTraceName] per prefetch and [SyncCorePrefetchOutcomeTraceName] per
 * fetched target ([onOpenReuse] or the window closing). Its `requests` counts the reads the prefetch put on
 * the wire itself, paid for with one token: a primary-unavailable retry of a read counts once with it, a
 * read joined to another flight or answered from a cache is not one, and the reads after an open took the
 * prefetch over are the open's and not counted. A prefetch an open took over before any read of its own is
 * reported `skipped` (`taken_over_by_open`) and gives its token back.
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
    /**
     * Ticks when the flags may have changed (production: the server feature flags' snapshot revision): the
     * pump looks again at once, so turning the flag off drops what waits and aborts what is in flight, and
     * pages re-report their viewport so turning it on takes effect without a scroll.
     */
    val flagRevision: StateFlow<Long> = MutableStateFlow(0L),
) {
    private class Pending(val target: SyncCorePrefetchTarget, val enqueuedAtMillis: Long)

    /**
     * One key taken by the pump: reserved before anything suspends (so a re-submit of the same key can
     * never start it twice), then running. It stays here until its work has really ended, even after
     * [cancelled] (another owner, the app backgrounded), so the concurrency limit holds across [clear].
     */
    private class InFlight(val owner: String, val target: SyncCorePrefetchTarget) {
        var job: Job? = null
        var request: RaftPrefetchRequestContext? = null
        var cancelled: Boolean = false
        /** A foreground open of this target while it was in flight ([onForegroundThreadOpened]). */
        var openedAtMillis: Long? = null
        /** How an open that joined it while in flight was served ([onOpenReuse]); reported once it is fetched. */
        var openReuse: OpenReuse? = null
    }

    private class OpenReuse(val servedFromPrefetch: Boolean, val reuse: String, val atMillis: Long)

    private class Fetched(
        val target: SyncCorePrefetchTarget,
        val completedAtMillis: Long,
        val token: Long,
        var openedAtMillis: Long? = null,
    )

    private val lock = SynchronizedObject()
    private var surfaceKey: String? = null
    private var ownerKey: String? = null
    private var fetcher: SyncCorePrefetchFetcher? = null
    private var pending: List<Pending> = emptyList()
    /** The admitted keys of the last viewport, in order; the same list again changes nothing. */
    private var submittedKeys: List<String>? = null
    private var settleUntilMillis: Long = Long.MIN_VALUE
    private val inFlight = mutableMapOf<String, InFlight>()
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
    private val watchedOwnerJobs = mutableMapOf<Job, DisposableHandle?>()

    init {
        foregroundLoadGate.addThreadOpenListener(::onForegroundThreadOpened)
    }

    /** Prefetches in flight now, reservations and aborted ones still ending included (tests, diagnostics). */
    val inFlightCount: Int get() = synchronized(lock) { inFlight.size }

    /** Targets waiting now, in fetch order (tests, diagnostics). */
    val pendingTargets: List<SyncCorePrefetchTarget> get() = synchronized(lock) { pending.map { it.target } }

    /** Tokens left in the bucket now (tests, diagnostics). */
    val availableTokens: Int get() = synchronized(lock) { refillLocked(nowMillis()); tokens }

    /** True while the pump runs (tests, diagnostics): only with targets waiting or a prefetch in flight. */
    val pumpActive: Boolean get() = synchronized(lock) { pumpJob?.isActive == true }

    /** Page lifetimes watched now (tests, diagnostics): one completion handler per page. */
    val watchedOwnerJobCount: Int get() = synchronized(lock) { watchedOwnerJobs.size }

    /** The flag for [serverId]: the page checks it before it builds or reports a viewport (cheap). */
    fun isEnabled(serverId: String?): Boolean {
        val server = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return runCatching { enabled(server) }.getOrDefault(false)
    }

    /**
     * Whether a viewport of [surfaceKey] would change anything: it has targets, or this surface still holds
     * a viewport that an empty one would clear. False lets the page skip resolving its owner.
     */
    fun wantsViewport(surfaceKey: String, hasTargets: Boolean): Boolean =
        hasTargets || synchronized(lock) { this.surfaceKey == surfaceKey && pending.isNotEmpty() }

    /**
     * The viewport of [surfaceKey] now holds [targets]. Replaces whatever another surface or an earlier
     * viewport queued; an empty list (a page that has nothing to prefetch, or the flag off) just clears.
     * The same admitted targets again change nothing (the settle keeps running).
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
                .filter { target -> target.channelId.isNotBlank() && target.serverId.isNotBlank() && isEnabled(target.serverId) }
                .distinctBy { it.key }
                .sortedWith(compareBy<SyncCorePrefetchTarget>({ !it.unread }, { it.distanceFromCenter }))
                .take(budget.maxTargetsPerViewport)
        val keys = admitted.map { it.key }
        var changed = false
        val aborted =
            synchronized(lock) {
                val ownerChanged = ownerKey != null && ownerKey != owner
                val abortedWork = if (ownerChanged) clearOwnerLocked() else ClearedOwner.None
                val unchanged = !ownerChanged && this.surfaceKey == surfaceKey && submittedKeys == keys
                ownerKey = owner
                this.surfaceKey = surfaceKey
                this.fetcher = fetcher
                if (unchanged) {
                    // Same keys: the settle keeps running (a busy channel whose rows change but whose viewport
                    // does not still settles), but what waits takes the latest details (reply count, unread,
                    // distance), which the fetch and the freshness check read. A target already fetched or in
                    // flight is not queued again for a new reply count: the open's own read picks that up.
                    val latest = admitted.associateBy { it.key }
                    pending = pending.map { waiting -> latest[waiting.target.key]?.let { Pending(it, waiting.enqueuedAtMillis) } ?: waiting }
                } else {
                    changed = true
                    submittedKeys = keys
                    pending =
                        admitted.map { target ->
                            Pending(target, pending.firstOrNull { it.target.key == target.key }?.enqueuedAtMillis ?: now)
                        }
                    settleUntilMillis = now + budget.settleMillis
                }
                if (pending.isNotEmpty() || inFlight.isNotEmpty()) ensurePumpLocked()
                abortedWork
            }
        finishCleared(aborted, reason = "owner_changed")
        if (ownerJob != null) watchOwnerJob(ownerJob, surfaceKey)
        if (changed && admitted.isNotEmpty()) {
            diagnostics("sync_core_prefetch_viewport surface=$surfaceKey targets=${admitted.size} submitted=${targets.size}")
        }
        if (changed || aborted.inFlight.isNotEmpty()) poke()
    }

    /** One completion handler per page lifetime, however often it submits; removed when the page ends. */
    private fun watchOwnerJob(ownerJob: Job, surfaceKey: String) {
        val register =
            synchronized(lock) {
                if (ownerJob in watchedOwnerJobs) {
                    false
                } else {
                    watchedOwnerJobs[ownerJob] = null
                    true
                }
            }
        if (!register) return
        val handle =
            ownerJob.invokeOnCompletion {
                synchronized(lock) { watchedOwnerJobs.remove(ownerJob) }
                detach(surfaceKey)
            }
        synchronized(lock) {
            if (ownerJob in watchedOwnerJobs) watchedOwnerJobs[ownerJob] = handle
        }
    }

    /** [surfaceKey] closed: its waiting targets are dropped (in-flight ones finish). */
    fun detach(surfaceKey: String) {
        synchronized(lock) {
            if (this.surfaceKey != surfaceKey) return
            this.surfaceKey = null
            fetcher = null
            pending = emptyList()
            submittedKeys = null
        }
        poke()
    }

    /** Sign-out / account, environment, server or auth generation change: drop everything, abort what is in flight. */
    fun clear() {
        val cleared = synchronized(lock) { clearOwnerLocked().also { ownerKey = null } }
        finishCleared(cleared, reason = "cleared")
        poke()
    }

    private class ClearedOwner(val inFlight: List<InFlight>, val fetched: List<Fetched>) {
        companion object {
            val None = ClearedOwner(emptyList(), emptyList())
        }
    }

    /**
     * Drops this owner's state; the in-flight entries stay (they end soon) and are returned to be aborted,
     * with the fetched targets whose outcome window it cuts short.
     */
    private fun clearOwnerLocked(): ClearedOwner {
        val running = inFlight.values.toList()
        running.forEach { it.cancelled = true }
        pending = emptyList()
        submittedKeys = null
        fetcher = null
        surfaceKey = null
        lastAttemptAtMillis.clear()
        val dropped = fetched.values.toList()
        fetched.clear()
        return ClearedOwner(running, dropped)
    }

    /**
     * Aborts what [cleared] left in flight, and closes the outcome of each fetched target it dropped: nobody
     * can open it under this owner any more, so it reports `hit = false` now (`reuse` = [reason]) instead of
     * vanishing from `prefetch_wasted_ratio`.
     */
    private fun finishCleared(cleared: ClearedOwner, reason: String) {
        cleared.inFlight.forEach(::abort)
        if (cleared.fetched.isEmpty()) return
        val now = nowMillis()
        cleared.fetched.forEach { entry ->
            emitOutcome(entry, hit = false, opened = entry.openedAtMillis != null, reuse = reason, atMillis = now)
        }
    }

    private fun abort(entry: InFlight) {
        val (job, request) = synchronized(lock) { entry.job to entry.request }
        request?.abort()
        job?.cancel()
    }

    private fun poke() {
        wake.update { it + 1 }
    }

    private fun ensurePumpLocked() {
        if (pumpJob?.isActive == true) return
        pumpJob =
            scope.launch {
                val watchers =
                    launch {
                        launch {
                            appForeground.collect { foreground ->
                                if (!foreground) abortInFlight(reason = "background")
                                poke()
                            }
                        }
                        deviceConditions.changes?.let { changes -> launch { changes.collect { poke() } } }
                        launch { flagRevision.drop(1).collect { poke() } }
                    }
                try {
                    pumpLoop()
                } finally {
                    watchers.cancel()
                }
            }
    }

    /** The app went to the background: what is in flight stops (it would be paused anyway). */
    private fun abortInFlight(reason: String) {
        val running =
            synchronized(lock) {
                inFlight.values.filter { !it.cancelled }.onEach { it.cancelled = true }.also { aborted ->
                    // The same viewport re-reported once back in the foreground queues them again.
                    if (aborted.isNotEmpty()) submittedKeys = null
                }
            }
        if (running.isEmpty()) return
        diagnostics("sync_core_prefetch_abort reason=$reason inFlight=${running.size}")
        running.forEach(::abort)
    }

    private suspend fun pumpLoop() {
        while (true) {
            val seen = wake.value
            val waitMillis = step() ?: return
            if (waitMillis == 0L) continue
            if (waitMillis == Long.MAX_VALUE) {
                wake.first { it != seen }
            } else {
                withTimeoutOrNull(waitMillis) { wake.first { it != seen } }
            }
        }
    }

    /**
     * Starts at most one prefetch; returns how long to wait before looking again (0: at once), or null
     * when nothing waits and nothing is in flight (the pump ends; the next submit starts it again).
     */
    private suspend fun step(): Long? {
        // The kill switch comes before every other gate (background, settle, backoff, pause): the flag turned
        // off drops what waits and aborts what is in flight.
        if (dropDisabled()) return 0L
        val now = nowMillis()
        val decision =
            synchronized(lock) {
                if (pending.isEmpty() || fetcher == null) {
                    if (inFlight.isEmpty()) {
                        pumpJob = null
                        return@synchronized Decision.Idle
                    }
                    return@synchronized Decision.Wait(Long.MAX_VALUE)
                }
                if (!appForeground.value) return@synchronized Decision.Wait(Long.MAX_VALUE)
                if (now < settleUntilMillis) return@synchronized Decision.Wait(settleUntilMillis - now)
                if (now < backoffUntilMillis) return@synchronized Decision.Wait(backoffUntilMillis - now)
                if (pausedForFailures && !foregroundOpenSincePause) return@synchronized Decision.Wait(Long.MAX_VALUE)
                Decision.Look
            }
        when (decision) {
            Decision.Idle -> return null
            is Decision.Wait -> return decision.millis
            Decision.Look -> Unit
        }
        val device = deviceConditions.current()
        if (device.undetermined) return budget.undeterminedPollMillis
        device.pauseReason?.let { return budget.conditionsPollMillis }
        if (synchronized(lock) { inFlight.size } >= device.maxConcurrency) return Long.MAX_VALUE
        if (foregroundLoadGate.activeCount() > 0) {
            // A flag tick ends the wait too: the kill switch (next step) never waits for a foreground load.
            val revision = flagRevision.value
            merge<Any?>(
                flow { emit(foregroundLoadGate.awaitIdle()) },
                flagRevision.filter { it != revision },
            ).first()
            return 0L
        }
        val accountPause = accountPauseMillis()
        if (accountPause > 0L) return accountPause
        val reservation =
            synchronized(lock) {
                val boundFetcher = fetcher ?: return@synchronized null
                val owner = ownerKey ?: return@synchronized null
                // A key still in flight waits; it is skipped as recent once that one is done.
                val next = pending.firstOrNull { it.target.key !in inFlight } ?: return@synchronized null
                pending = pending.filter { it !== next }
                val entry = InFlight(owner, next.target)
                inFlight[next.target.key] = entry
                Reservation(next, boundFetcher, entry)
            } ?: return Long.MAX_VALUE
        val target = reservation.next.target
        skipReason(target, reservation.next.enqueuedAtMillis, reservation.fetcher)?.let { reason ->
            release(target.key, reservation.entry)
            diagnostics("sync_core_prefetch_skip reason=$reason kind=${target.kind.wireValue} target=${target.channelId.take(8)}")
            return 0L
        }
        val tokenWait =
            synchronized(lock) {
                // Cleared (owner change, app backgrounded, flag off) while it was looked at: no token is taken.
                if (reservation.entry.cancelled || ownerKey != reservation.entry.owner) return@synchronized 0L
                refillLocked(nowMillis())
                if (tokens > 0) {
                    tokens -= 1
                    null
                } else {
                    // Put it back at the front (if its viewport is still the one queued); it waits for the next token.
                    if (
                        !reservation.entry.cancelled &&
                        ownerKey == reservation.entry.owner &&
                        submittedKeys?.contains(target.key) == true &&
                        pending.none { it.target.key == target.key }
                    ) {
                        pending = listOf(reservation.next) + pending
                    }
                    (lastRefillAtMillis + budget.refillMillis - nowMillis()).coerceAtLeast(1L)
                }
            }
        if (tokenWait != null) {
            release(target.key, reservation.entry)
            return tokenWait
        }
        launchPrefetch(reservation, device)
        return 0L
    }

    /** True when the flag is off for a server something waits or runs for: that work was dropped / aborted. */
    private fun dropDisabled(): Boolean {
        val servers =
            synchronized(lock) {
                (pending.map { it.target.serverId } + inFlight.values.filter { !it.cancelled }.map { it.target.serverId })
                    .distinct()
            }
        if (servers.isEmpty()) return false
        val disabled = servers.filterNot(::isEnabled).toSet()
        if (disabled.isEmpty()) return false
        val aborted =
            synchronized(lock) {
                val hadPending = pending.any { it.target.serverId in disabled }
                pending = pending.filter { it.target.serverId !in disabled }
                val abortedNow =
                    inFlight.values
                        .filter { !it.cancelled && it.target.serverId in disabled }
                        .onEach { it.cancelled = true }
                // Whatever was dropped or aborted is queued again by the same viewport once the flag is back on.
                if (hadPending || abortedNow.isNotEmpty()) submittedKeys = null
                abortedNow
            }
        aborted.forEach(::abort)
        diagnostics("sync_core_prefetch_drop reason=flag_off servers=${disabled.size} aborted=${aborted.size}")
        return true
    }

    private class Reservation(val next: Pending, val fetcher: SyncCorePrefetchFetcher, val entry: InFlight)

    private sealed interface Decision {
        data class Wait(val millis: Long) : Decision
        data object Look : Decision
        data object Idle : Decision
    }

    /**
     * Gives back a key the pump reserved but did not start. No [poke]: only the pump reserves, and a poke
     * from inside [step] would wake its own wait at once (a busy loop while it waits for a token).
     */
    private fun release(key: String, entry: InFlight) {
        synchronized(lock) { if (inFlight[key] === entry) inFlight.remove(key) }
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

    private suspend fun accountPauseMillis(): Long {
        val boundFetcher = synchronized(lock) { fetcher } ?: return 0L
        return try {
            boundFetcher.pausedForMillis()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            0L
        }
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

    private fun launchPrefetch(reservation: Reservation, device: SyncCorePrefetchDeviceState) {
        val key = reservation.next.target.key
        val entry = reservation.entry
        val request = RaftPrefetchRequestContext(tier)
        val job =
            synchronized(lock) {
                if (inFlight[key] !== entry) return@synchronized null
                if (entry.cancelled) {
                    // Cleared while it was being looked at: it never starts.
                    inFlight.remove(key)
                    return@synchronized null
                }
                val job =
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        runPrefetch(reservation.next, reservation.fetcher, entry, device, request)
                    }
                entry.job = job
                entry.request = request
                job.invokeOnCompletion {
                    synchronized(lock) { if (inFlight[key] === entry) inFlight.remove(key) }
                    poke()
                }
                job
            }
        job?.start()
    }

    private suspend fun runPrefetch(
        next: Pending,
        boundFetcher: SyncCorePrefetchFetcher,
        entry: InFlight,
        device: SyncCorePrefetchDeviceState,
        request: RaftPrefetchRequestContext,
    ) {
        val owner = entry.owner
        val target = next.target
        val startedAt = nowMillis()
        var cancelledBy: CancellationException? = null
        val fetchOutcome =
            try {
                withContext(request) { boundFetcher.fetch(target, owner) }
            } catch (cancellation: CancellationException) {
                if (currentCoroutineContext().isActive) {
                    // Not this prefetch's cancellation: an open promoted the queued prewarm it started.
                    SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Skipped, errorCode = "promoted_by_open")
                } else {
                    cancelledBy = cancellation
                    SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Cancelled)
                }
            } catch (throwable: Throwable) {
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, errorCode = throwable::class.simpleName ?: "exception")
            }
        // Part of the fetch runs on the payload store's own scope: it counts as in flight until it has
        // really ended, and what it was answered (a 429 included) still feeds the backoff below.
        withContext(NonCancellable) { request.awaitTracked() }
        val outcome = fetchOutcome.takenOverBeforeAnyRead(request)
        val finishedAt = nowMillis()
        val status = request.status
        val failure = status != null && (status == 429 || status >= 500 || status == 0)
        val rateLimited = status == 429
        synchronized(lock) {
            if (cancelledBy == null) rememberAttemptLocked(target.key, finishedAt)
            val failedFetch =
                failure &&
                    outcome.result != SyncCorePrefetchResult.Fetched &&
                    outcome.result != SyncCorePrefetchResult.Cancelled
            if (failedFetch) consecutiveFailures += 1
            // A 429 on any request of the prefetch (a secondary channel or reply-count read included) is
            // honoured, even when the page itself came back.
            if (failedFetch || rateLimited) {
                val retryAfter =
                    request.retryAfterMillis
                        ?.takeIf { rateLimited }
                        ?.coerceIn(budget.retryAfterMinMillis, budget.retryAfterMaxMillis)
                val backoff =
                    retryAfter
                        ?: budget.failureBackoffMillis[
                            (consecutiveFailures - 1).coerceIn(0, budget.failureBackoffMillis.lastIndex)
                        ]
                backoffUntilMillis = maxOf(backoffUntilMillis, finishedAt + backoff)
            }
            if (failedFetch && consecutiveFailures >= budget.pauseAfterConsecutiveFailures) {
                pausedForFailures = true
                foregroundOpenSincePause = false
            } else if (outcome.result == SyncCorePrefetchResult.Fetched) {
                consecutiveFailures = 0
                pausedForFailures = false
            }
            // Nothing of its own went out (fresh after all, joined another prewarm, promoted by an open):
            // the token it took is given back.
            if (outcome.result == SyncCorePrefetchResult.Skipped && request.sent == 0) {
                tokens = (tokens + 1).coerceAtMost(budget.bucketCapacity)
            }
        }
        emitCompleted(target, outcome, request, device, queuedMs = startedAt - next.enqueuedAtMillis, durationMs = finishedAt - startedAt)
        diagnostics(
            "sync_core_prefetch_result result=${outcome.result.wireValue} kind=${target.kind.wireValue} " +
                "target=${target.channelId.take(8)} status=${status ?: "none"} code=${outcome.errorCode.orEmpty()} " +
                "durationMs=${finishedAt - startedAt} requests=${request.sent} refusedWrites=${request.refusedWrites}"
        )
        cancelledBy?.let { throw it }
        if (outcome.result == SyncCorePrefetchResult.Fetched) trackFetched(entry, finishedAt)
    }

    /**
     * An open took the prefetch over before any read of its own went out: every read was the open's, so it
     * is no prefetched target (no hit to report) and its token is given back.
     */
    private fun SyncCorePrefetchFetchOutcome.takenOverBeforeAnyRead(request: RaftPrefetchRequestContext): SyncCorePrefetchFetchOutcome =
        if (result == SyncCorePrefetchResult.Fetched && request.takenOverByOpen && request.sent == 0) {
            SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Skipped, errorCode = "taken_over_by_open")
        } else {
            this
        }

    private fun rememberAttemptLocked(key: String, atMillis: Long) {
        lastAttemptAtMillis.remove(key)
        lastAttemptAtMillis[key] = atMillis
        while (lastAttemptAtMillis.size > MaxRememberedAttempts) {
            lastAttemptAtMillis.remove(lastAttemptAtMillis.keys.first())
        }
    }

    private fun trackFetched(entry: InFlight, completedAtMillis: Long) {
        val target = entry.target
        var joinedOpen: Pair<Fetched, OpenReuse>? = null
        val token =
            synchronized(lock) {
                // Fetched for an owner that is gone: nobody can open it any more.
                if (ownerKey != entry.owner) return
                val token = ++nextFetchedToken
                val tracked = Fetched(target, completedAtMillis, token, openedAtMillis = entry.openedAtMillis)
                val reuse = entry.openReuse
                if (reuse != null) {
                    // An open joined it while it was in flight: that open's outcome is this target's.
                    joinedOpen = tracked to reuse
                    return@synchronized null
                }
                fetched[target.key] = tracked
                token
            }
        joinedOpen?.let { (tracked, reuse) ->
            emitOutcome(tracked, hit = reuse.servedFromPrefetch, opened = true, reuse = reuse.reuse, atMillis = reuse.atMillis)
        }
        token ?: return
        scope.launch {
            delay(budget.outcomeWindowMillis)
            val expired =
                synchronized(lock) {
                    fetched[target.key]?.takeIf { it.token == token }?.also { fetched.remove(target.key) }
                } ?: return@launch
            emitOutcome(expired, hit = false, opened = expired.openedAtMillis != null, reuse = null, atMillis = nowMillis())
        }
    }

    /**
     * An open of [channelId] on [serverId] decided how to load (#proj-mobile:#604 telemetry): it took the
     * prefetched payload as its answer without a request ([servedFromPrefetch]), or it fetched for itself.
     * [reuse] names how (the payload store's prewarm join outcome). Reports the outcome of a target this
     * queue fetched; any other open is ignored.
     */
    fun onOpenReuse(serverId: String, channelId: String, servedFromPrefetch: Boolean, reuse: String) {
        val now = nowMillis()
        val entry =
            synchronized(lock) {
                val done =
                    fetched.values
                        .firstOrNull { it.target.serverId == serverId && it.target.channelId == channelId }
                        ?.also { fetched.remove(it.target.key) }
                if (done == null) {
                    // Still in flight (the open joined it): remembered, reported once it is fetched.
                    inFlight.values
                        .firstOrNull {
                            !it.cancelled && it.openReuse == null &&
                                it.target.serverId == serverId && it.target.channelId == channelId
                        }
                        ?.let { running ->
                            running.openReuse = OpenReuse(servedFromPrefetch, reuse, now)
                            if (running.openedAtMillis == null) running.openedAtMillis = now
                        }
                }
                done
            } ?: return
        emitOutcome(entry, hit = servedFromPrefetch, opened = true, reuse = reuse, atMillis = now)
    }

    private fun onForegroundThreadOpened(thread: SharedForegroundThreadKey) {
        val now = nowMillis()
        synchronized(lock) {
            if (pausedForFailures) foregroundOpenSincePause = true
            // Only marks the open: whether it was served from the prefetch is told by [onOpenReuse].
            fetched.values
                .filter { entry ->
                    val target = entry.target
                    thread.matches(
                        serverId = target.serverId,
                        threadId = target.channelId,
                        parentChannelId = target.parentChannelId.orEmpty(),
                        parentMessageId = target.parentMessageId.orEmpty(),
                    )
                }
                .forEach { entry -> if (entry.openedAtMillis == null) entry.openedAtMillis = now }
            inFlight.values
                .filter { entry ->
                    val target = entry.target
                    !entry.cancelled &&
                        thread.matches(
                            serverId = target.serverId,
                            threadId = target.channelId,
                            parentChannelId = target.parentChannelId.orEmpty(),
                            parentMessageId = target.parentMessageId.orEmpty(),
                        )
                }
                .forEach { entry -> if (entry.openedAtMillis == null) entry.openedAtMillis = now }
        }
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

    private fun emitOutcome(entry: Fetched, hit: Boolean, opened: Boolean, reuse: String?, atMillis: Long) {
        val attrs =
            buildMap {
                put("tier", JsonPrimitive(tier.wireValue))
                put("kind", JsonPrimitive(entry.target.kind.wireValue))
                put("hit", JsonPrimitive(hit))
                put("served_from_prefetch", JsonPrimitive(hit))
                put("opened", JsonPrimitive(opened))
                reuse?.let { put("reuse", JsonPrimitive(it.take(32))) }
                put("unread", JsonPrimitive(entry.target.unread))
                put("age_ms", JsonPrimitive((atMillis - entry.completedAtMillis).coerceAtLeast(0L)))
                put("window_ms", JsonPrimitive(budget.outcomeWindowMillis))
            }
        runCatching { telemetry.emit(entry.target.serverId, SyncCorePrefetchOutcomeTraceName, JsonObject(attrs)) }
    }

    private companion object {
        const val MaxRememberedAttempts = 256
    }
}
