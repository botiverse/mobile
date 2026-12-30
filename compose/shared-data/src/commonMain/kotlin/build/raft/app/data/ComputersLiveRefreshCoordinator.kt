package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.data.realtime.RealtimeSocketEvents
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.random.Random
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Single data-layer coordinator for live Computers refreshes (#wg-mobile-feedback:#273):
 *
 * 1. **Realtime `RealtimeRefreshScope.Machines` pushes** (`machine:status`, `machine:updated`,
 *    `machine:capabilities`, `computer:upgrade:*`, `machine:upgrade-request`, `daemon:status`):
 *    debounced per server within [windowMillis], single-flight with atomic `notStartedBefore`
 *    boundary so bursts fold into one `/machines` fetch and a push arriving mid-flight schedules
 *    one follow-up that never joins the pre-event read. Runs only for servers with a loaded or
 *    actively observed [SharedComputersStore] slice — even while the Computers page is not visible.
 *
 * 2. **Process freshness signals ([RaftFreshnessSignal])**:
 *    - When incremental sync covers the server ([syncChangesPullAllowed] is true):
 *      - Foreground catch-up is driven by `SharedForegroundReconciler` (no extra foreground read is
 *        added here); its start and outcome are reported via [onExternalForegroundRefreshStarted] /
 *        [onExternalForegroundRefreshCompleted] with a per-flight token so overlapping calls never
 *        clobber each other and `try/finally` guarantees the gate never wedges.
 *      - If that foreground refresh failed (e.g. app returned to foreground before network came
 *        back), the per-server outcome-tracked [RaftFreshnessGate] does NOT consume its 10 s window
 *        (and latches any [RaftFreshnessTrigger.NetworkRestored] arriving while the failing refresh
 *        is still in flight), so [RaftFreshnessTrigger.NetworkRestored] recovers via incremental
 *        `sync/changes` immediately (since `botiverse/slock#16266`, live in prod `v1.37.0+`/`v1.38.3`,
 *        `sync/changes` carries `machine` upsert rows with live status on online/offline flips, so no
 *        redundant `/machines` fallback is needed here).
 *    - When incremental sync is off for the server ([syncChangesPullAllowed] is false):
 *      - [RaftFreshnessTrigger.Foreground], [RaftFreshnessTrigger.NetworkRestored], and
 *        active-observer [RaftFreshnessTrigger.Reconnect] refresh [SharedComputersStore] through
 *        the same outcome-tracked [RaftFreshnessGate] and [refreshMachines].
 */
@RaftCoreInternalApi class ComputersLiveRefreshCoordinator(
    private val scope: CoroutineScope,
    private val loadedOrObservedServerIds: () -> Set<String>,
    private val hasLoadedOrObservedServer: (serverId: String) -> Boolean,
    private val hasActiveObservers: (serverId: String) -> Boolean,
    private val refreshMachines: suspend (
        serverId: String,
        reason: String,
        coalesceFreshWithin: Duration,
        notStartedBefore: ComparableTimeMark?,
    ) -> Boolean,
    private val syncChangesPullAllowed: (serverId: String) -> Boolean = { false },
    private val pullSyncChanges: suspend (serverId: String, trigger: String) -> Boolean = { _, _ -> false },
    private val windowMillis: Long = AgentProfileRefreshCoalescer.DEFAULT_WINDOW_MILLIS,
    private val minRefreshIntervalMillis: Long = DEFAULT_MIN_REFRESH_INTERVAL_MILLIS,
    /**
     * Random wait added on top of [windowMillis] for throttled realtime `Machines` broadcasts
     * (`machine:updated`, `machine:status`, `machine:capabilities`, `daemon:status`,
     * `machine:upgrade-request`, `computer:restart:done`; web `slock#19428` / `#triage:#909` /
     * `slock#20321` / `#triage:#888`), spreading fleet `/machines` re-reads over 0–5 s per burst
     * while leaving legacy `computer:upgrade:*` prompt at [windowMillis] and initiating-client
     * completions (`immediate = true`) at 0 ms.
     */
    private val realtimeJitterMillis: () -> Long = { 0L },
    private val coalesceFreshWithin: Duration = RECENT_LIVE_STATUS_REFRESH_COALESCE_WINDOW,
    private val freshnessCoalesceWithin: Duration = RAFT_FRESHNESS_COALESCE_MILLIS.milliseconds,
    private val nowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    /**
     * Random wait applied before an active-observer `/machines` refresh triggered by an automatic
     * post-drop reconnect ([RaftFreshnessEvent.afterDrop]) when incremental sync is off, spreading
     * deploy-reconnect bursts over 0–20 s like [RaftReconnectRefetchJitter] and
     * [SharedChannelAnnouncementStore].
     */
    private val reconnectJitterMillis: () -> Long = { reconnectRefetchJitterMillis(Random.Default) },
    /**
     * Re-reads `GET /servers` on an explicit user silent pull-to-refresh when the cached session
     * still marks the server as a guest, returning true if the viewer's role was promoted out of
     * guest so the coordinator fetches `/machines` directly instead of skipping (#proj-mobile:#750).
     * Never invoked for automatic foreground, reconnect, network-restored, or realtime refreshes.
     */
    private val onSilentPullCheckGuestRole: (suspend (serverId: String) -> Boolean)? = null,
    private val logger: (String) -> Unit = {},
) {
    private val lock = SynchronizedObject()

    // Realtime burst debounce + active flights + high-frequency status cooldown per server.
    private val pendingRealtime = mutableMapOf<String, Job>()
    private val pendingRealtimeThrottled = mutableMapOf<String, Boolean>()
    private val pendingRealtimeFireAt = mutableMapOf<String, ComparableTimeMark>()
    private val activeRealtime = mutableMapOf<String, MutableSet<Job>>()
    private val latestRealtimeByServerId = mutableMapOf<String, PendingRealtime>()
    private val lastRealtimeRefreshStartedAtByServerId = mutableMapOf<String, ComparableTimeMark>()

    // Freshness gates + active freshness jobs + external foreground flight tokens per server.
    private val freshnessGates = mutableMapOf<String, RaftFreshnessGate>()
    private val activeFreshness = mutableMapOf<String, Job>()
    private val pendingAfterDropReconnects = mutableMapOf<String, PendingAfterDropReconnect>()
    private val activeExternalTokens = mutableMapOf<String, MutableSet<Any>>()
    private val lastForegroundBoundaryByServerId = mutableMapOf<String, ComparableTimeMark>()
    private val pendingBoundaryByServerId = mutableMapOf<String, ComparableTimeMark>()

    private data class PendingRealtime(
        val reason: String,
        val eventAt: ComparableTimeMark,
        val immediate: Boolean = false,
    )

    private class PendingAfterDropReconnect(
        var event: RaftFreshnessEvent,
        var eventAt: ComparableTimeMark,
        var job: Job? = null,
    )

    fun startFreshness(freshness: Flow<RaftFreshnessEvent>): Job =
        scope.launch {
            freshness.collect { event ->
                onFreshnessEvent(event)
            }
        }

    fun onMachinesRealtimeEvent(
        serverId: String,
        reason: String,
        immediate: Boolean = false,
    ) {
        val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return
        if (!hasLoadedOrObservedServer(normalizedServerId)) return
        val normalizedReason = reason.trim().ifBlank { "machines" }
        val throttled = !immediate && isThrottledRealtimeReason(normalizedReason)
        var toCancel: Job? = null
        val toStart =
            synchronized(lock) {
                val eventAt = timeSource.markNow()
                val promptWindowMillis = windowMillis.coerceAtLeast(0L)
                val existing = pendingRealtime[normalizedServerId]
                val existingActive = existing?.isPendingOrActive() == true
                val existingPendingImmediate = latestRealtimeByServerId[normalizedServerId]?.immediate == true
                val existingRemainingMillis =
                    if (existingActive) {
                        pendingRealtimeFireAt[normalizedServerId]?.let { (it - eventAt).inWholeMilliseconds }
                    } else {
                        null
                    }
                val canJoinExisting =
                    existingActive &&
                        if (immediate) {
                            existingPendingImmediate
                        } else {
                            throttled ||
                                pendingRealtimeThrottled[normalizedServerId] != true ||
                                (existingRemainingMillis != null && existingRemainingMillis <= promptWindowMillis)
                        }
                if (canJoinExisting) {
                    latestRealtimeByServerId[normalizedServerId] =
                        PendingRealtime(
                            reason = normalizedReason,
                            eventAt = eventAt,
                            immediate = immediate || existingPendingImmediate,
                        )
                    if (!throttled) {
                        pendingRealtimeThrottled[normalizedServerId] = false
                    }
                    null
                } else {
                    if (existingActive) {
                        // An interactive or initiating-client push arrived while a broadcast refresh
                        // was waiting out cooldown, jitter, or debounce: promote immediately.
                        toCancel = existing
                        pendingRealtime.remove(normalizedServerId)
                        pendingRealtimeThrottled.remove(normalizedServerId)
                        pendingRealtimeFireAt.remove(normalizedServerId)
                    }
                    val remainingCooldownMillis =
                        if (throttled && minRefreshIntervalMillis > 0L) {
                            val lastStarted = lastRealtimeRefreshStartedAtByServerId[normalizedServerId]
                            if (lastStarted != null) {
                                val elapsedMillis = (eventAt - lastStarted).inWholeMilliseconds.coerceAtLeast(0L)
                                (minRefreshIntervalMillis - elapsedMillis).coerceAtLeast(0L)
                            } else {
                                0L
                            }
                        } else {
                            0L
                        }
                    val baseWindowMillis =
                        if (immediate) {
                            0L
                        } else {
                            promptWindowMillis + if (throttled) realtimeJitterMillis().coerceAtLeast(0L) else 0L
                        }
                    val delayMillis = if (immediate) 0L else maxOf(baseWindowMillis, remainingCooldownMillis)
                    val jobThrottled = throttled && delayMillis > promptWindowMillis
                    lateinit var scheduled: Job
                    scheduled =
                        scope.launch(start = CoroutineStart.LAZY) {
                            var pendingEvent: PendingRealtime? = null
                            var promotedToActive = false
                            try {
                                if (delayMillis > 0L) delay(delayMillis)
                                synchronized(lock) {
                                    if (scheduled.isActive && pendingRealtime[normalizedServerId] === scheduled) {
                                        pendingRealtime.remove(normalizedServerId)
                                        pendingRealtimeThrottled.remove(normalizedServerId)
                                        pendingRealtimeFireAt.remove(normalizedServerId)
                                        val recorded = latestRealtimeByServerId.remove(normalizedServerId)
                                        if (recorded != null) {
                                            pendingEvent = recorded
                                            activeRealtime.getOrPut(normalizedServerId) { mutableSetOf() }.add(scheduled)
                                            promotedToActive = true
                                        }
                                    }
                                }
                                val target = pendingEvent ?: return@launch
                                coroutineContext.ensureActive()
                                if (!hasLoadedOrObservedServer(normalizedServerId)) return@launch
                                val stillActive =
                                    synchronized(lock) {
                                        if (activeRealtime[normalizedServerId]?.contains(scheduled) == true) {
                                            if (minRefreshIntervalMillis > 0L) {
                                                lastRealtimeRefreshStartedAtByServerId[normalizedServerId] = timeSource.markNow()
                                            }
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                if (!stillActive) return@launch
                                logger("computers_realtime_refresh serverId=$normalizedServerId reason=${target.reason}")
                                try {
                                    refreshMachines(
                                        normalizedServerId,
                                        "realtime_${target.reason}",
                                        if (target.immediate) Duration.ZERO else coalesceFreshWithin,
                                        target.eventAt,
                                    )
                                    synchronized(lock) {
                                        gateForLocked(normalizedServerId).noteRealtimeSync()
                                    }
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (error: Throwable) {
                                    logger(
                                        "computers_realtime_refresh_failed serverId=$normalizedServerId " +
                                            "type=${error::class.simpleName ?: "unknown"}"
                                    )
                                }
                            } finally {
                                synchronized(lock) {
                                    if (pendingRealtime[normalizedServerId] === scheduled) {
                                        pendingRealtime.remove(normalizedServerId)
                                        pendingRealtimeThrottled.remove(normalizedServerId)
                                        pendingRealtimeFireAt.remove(normalizedServerId)
                                        latestRealtimeByServerId.remove(normalizedServerId)
                                    }
                                    if (promotedToActive) {
                                        val activeForServer = activeRealtime[normalizedServerId]
                                        if (activeForServer != null) {
                                            activeForServer.remove(scheduled)
                                            if (activeForServer.isEmpty()) {
                                                activeRealtime.remove(normalizedServerId)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    if (scheduled.isPendingOrActive()) {
                        latestRealtimeByServerId[normalizedServerId] =
                            PendingRealtime(normalizedReason, eventAt, immediate = immediate)
                        pendingRealtime[normalizedServerId] = scheduled
                        pendingRealtimeThrottled[normalizedServerId] = jobThrottled
                        pendingRealtimeFireAt[normalizedServerId] = eventAt + delayMillis.milliseconds
                        scheduled
                    } else {
                        null
                    }
                }
            }
        toCancel?.cancel()
        toStart?.start()
    }

    /**
     * Notes that `SharedForegroundReconciler` started a foreground refresh for [serverId].
     * Always pair with [onExternalForegroundRefreshCompleted] in a `try/finally` block using the
     * returned token (or null if skipped).
     */
    fun onExternalForegroundRefreshStarted(
        serverId: String,
        returnBoundary: ComparableTimeMark? = null,
    ): Any? {
        val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return null
        if (!hasLoadedOrObservedServer(normalizedServerId)) return null
        val token = Any()
        val cancelledJitter =
            synchronized(lock) {
                lastForegroundBoundaryByServerId[normalizedServerId] = returnBoundary ?: timeSource.markNow()
                activeExternalTokens.getOrPut(normalizedServerId) { mutableSetOf() }.add(token)
                if (activeFreshness[normalizedServerId]?.isPendingOrActive() != true) {
                    gateForLocked(normalizedServerId).onExternalCatchUpStarted()
                }
                pendingAfterDropReconnects.remove(normalizedServerId)?.job
            }
        cancelledJitter?.cancel()
        return token
    }

    /**
     * Notes that the external foreground refresh identified by [token] finished. On success,
     * commits the coalescing window once all overlapping external foreground flights settle; on
     * failure, clears it and launches any latched `NetworkRestored` follow-up immediately.
     */
    fun onExternalForegroundRefreshCompleted(serverId: String, token: Any?, succeeded: Boolean) {
        if (token == null) return
        val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return
        // Evaluate provider callbacks outside [lock] to avoid nested lock acquisition.
        val relevant = hasLoadedOrObservedServer(normalizedServerId)
        val syncOn = syncChangesPullAllowed(normalizedServerId)
        val toStart =
            synchronized(lock) {
                val tokens = activeExternalTokens[normalizedServerId]
                val removed = tokens?.remove(token) == true
                if (tokens != null && tokens.isEmpty()) {
                    activeExternalTokens.remove(normalizedServerId)
                }
                if (!removed) return@synchronized null
                if (activeExternalTokens[normalizedServerId]?.isNotEmpty() == true) {
                    // Another external foreground flight is still active; keep the gate in flight.
                    return@synchronized null
                }
                if (activeFreshness[normalizedServerId]?.isPendingOrActive() == true) {
                    return@synchronized null
                }
                val gate = freshnessGates[normalizedServerId] ?: if (relevant) {
                    gateForLocked(normalizedServerId)
                } else {
                    return@synchronized null
                }
                val followUp = gate.onCatchUpCompleted(succeeded = succeeded, visible = relevant)
                if (followUp == null) {
                    null
                } else if (syncOn && followUp == RaftFreshnessTrigger.Foreground) {
                    // SharedForegroundReconciler owns Foreground refreshes when sync is on.
                    gate.onCatchUpCompleted(succeeded = false, visible = false)
                    null
                } else {
                    val boundary = resolveFollowUpBoundaryLocked(normalizedServerId, followUp)
                    launchFreshnessLoopLocked(normalizedServerId, followUp, boundary)
                }
            }
        toStart?.start()
    }

    /**
     * Silent pull-to-refresh on Computers list or Computer detail (#proj-mobile:#512): shares the
     * per-server outcome-tracked [RaftFreshnessGate] (10 s debounce counting realtime machine
     * pushes and foreground/reconnect catch-up) and runs [refreshMachines] in the background.
     */
    @RaftCoreInternalApi fun requestSilentPull(serverId: String) {
        val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return
        if (!hasLoadedOrObservedServer(normalizedServerId)) return
        val eventAt = timeSource.markNow()
        var cancelledJitter: Job? = null
        val toStart =
            synchronized(lock) {
                val gate = gateForLocked(normalizedServerId)
                if (!gate.tryStartSilentPull(normalizedServerId)) {
                    null
                } else {
                    cancelledJitter = pendingAfterDropReconnects.remove(normalizedServerId)?.job
                    launchFreshnessLoopLocked(
                        serverId = normalizedServerId,
                        initialTrigger = RaftFreshnessTrigger.Foreground,
                        initialBoundary = eventAt,
                        initialSilentPull = true,
                    )
                }
            }
        cancelledJitter?.cancel()
        toStart?.start()
    }

    @RaftCoreInternalApi fun onFreshnessEvent(event: RaftFreshnessEvent) {
        val targetServerIds =
            when (event.trigger) {
                RaftFreshnessTrigger.Foreground,
                RaftFreshnessTrigger.NetworkRestored -> loadedOrObservedServerIds()
                RaftFreshnessTrigger.Reconnect -> {
                    val serverId = event.serverId?.trim()?.takeIf { it.isNotBlank() } ?: return
                    if (!hasActiveObservers(serverId)) return
                    setOf(serverId)
                }
            }
        if (targetServerIds.isEmpty()) return
        val eventAt = timeSource.markNow()
        targetServerIds.forEach { rawServerId ->
            val serverId = rawServerId.trim().takeIf { it.isNotBlank() } ?: return@forEach
            val syncOn = syncChangesPullAllowed(serverId)
            // When incremental sync covers this server, SharedForegroundReconciler drives Foreground
            // and PresenceTransportRosterRefetch drives Reconnect: do not duplicate them here.
            // NetworkRestored still runs through the outcome-tracked gate to recover a failed
            // foreground refresh immediately.
            if (syncOn && event.trigger != RaftFreshnessTrigger.NetworkRestored) return@forEach
            if (event.trigger == RaftFreshnessTrigger.Reconnect && event.afterDrop) {
                scheduleAfterDropReconnect(serverId, event, eventAt)
                return@forEach
            }
            dispatchFreshnessEventForServer(serverId, event, eventAt)
        }
    }

    private fun scheduleAfterDropReconnect(
        serverId: String,
        event: RaftFreshnessEvent,
        eventAt: ComparableTimeMark,
    ) {
        val coalesced =
            synchronized(lock) {
                val existing = pendingAfterDropReconnects[serverId]
                if (existing != null && existing.job?.isPendingOrActive() == true) {
                    existing.event = event
                    existing.eventAt = eventAt
                    true
                } else {
                    false
                }
            }
        if (coalesced) return
        val waitMillis = reconnectJitterMillis().coerceIn(0L, RECONNECT_REFETCH_JITTER_MAX_MILLIS)
        if (waitMillis <= 0L) {
            dispatchFreshnessEventForServer(serverId, event.copy(afterDrop = false), eventAt)
            return
        }
        val toStart =
            synchronized(lock) {
                val existing = pendingAfterDropReconnects[serverId]
                if (existing != null && existing.job?.isPendingOrActive() == true) {
                    existing.event = event
                    existing.eventAt = eventAt
                    null
                } else {
                    val pending = PendingAfterDropReconnect(event = event, eventAt = eventAt)
                    lateinit var job: Job
                    job =
                        scope.launch(start = CoroutineStart.LAZY) {
                            try {
                                delay(waitMillis)
                                val ready =
                                    synchronized(lock) {
                                        if (pendingAfterDropReconnects[serverId] === pending) {
                                            pendingAfterDropReconnects.remove(serverId)
                                            pending.event to pending.eventAt
                                        } else {
                                            null
                                        }
                                    } ?: return@launch
                                coroutineContext.ensureActive()
                                if (!hasActiveObservers(serverId) || syncChangesPullAllowed(serverId)) return@launch
                                dispatchFreshnessEventForServer(
                                    serverId = serverId,
                                    event = ready.first.copy(afterDrop = false),
                                    eventAt = ready.second,
                                )
                            } finally {
                                synchronized(lock) {
                                    if (pendingAfterDropReconnects[serverId] === pending) {
                                        pendingAfterDropReconnects.remove(serverId)
                                    }
                                }
                            }
                        }
                    if (job.isPendingOrActive()) {
                        pending.job = job
                        pendingAfterDropReconnects[serverId] = pending
                        job
                    } else {
                        null
                    }
                }
            }
        if (toStart != null) {
            logger("computers_freshness_reconnect_jitter serverId=$serverId delayMs=$waitMillis")
            toStart.start()
        }
    }

    private fun dispatchFreshnessEventForServer(
        serverId: String,
        event: RaftFreshnessEvent,
        eventAt: ComparableTimeMark,
    ) {
        var cancelledJitter: Job? = null
        val toStart =
            synchronized(lock) {
                cancelledJitter = pendingAfterDropReconnects.remove(serverId)?.job
                val gate = gateForLocked(serverId)
                val beforeSeq = gate.acceptedEventCount()
                val wasInFlight = gate.isInFlight()
                val trigger = gate.onEvent(event, serverId, visible = true)
                val accepted = gate.acceptedEventCount() != beforeSeq
                if (accepted && event.trigger == RaftFreshnessTrigger.Foreground) {
                    lastForegroundBoundaryByServerId[serverId] = eventAt
                }
                val eventBoundary =
                    when (event.trigger) {
                        RaftFreshnessTrigger.Foreground,
                        RaftFreshnessTrigger.Reconnect -> eventAt
                        RaftFreshnessTrigger.NetworkRestored ->
                            lastForegroundBoundaryByServerId[serverId] ?: eventAt
                    }
                if (accepted && trigger == null && wasInFlight) {
                    pendingBoundaryByServerId[serverId] = eventBoundary
                }
                if (trigger == null) {
                    null
                } else {
                    pendingBoundaryByServerId.remove(serverId)
                    launchFreshnessLoopLocked(serverId, trigger, eventBoundary)
                }
            }
        cancelledJitter?.cancel()
        toStart?.start()
    }

    private fun resolveFollowUpBoundaryLocked(
        serverId: String,
        followUp: RaftFreshnessTrigger,
    ): ComparableTimeMark? {
        val queuedBoundary = pendingBoundaryByServerId.remove(serverId)
        return when (followUp) {
            RaftFreshnessTrigger.Reconnect -> queuedBoundary
            RaftFreshnessTrigger.Foreground -> lastForegroundBoundaryByServerId[serverId] ?: queuedBoundary
            RaftFreshnessTrigger.NetworkRestored -> lastForegroundBoundaryByServerId[serverId] ?: queuedBoundary
        }
    }

    private fun launchFreshnessLoopLocked(
        serverId: String,
        initialTrigger: RaftFreshnessTrigger,
        initialBoundary: ComparableTimeMark?,
        initialSilentPull: Boolean = false,
    ): Job {
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                var currentTrigger: RaftFreshnessTrigger? = initialTrigger
                var currentBoundary: ComparableTimeMark? = initialBoundary
                var currentSilentPull = initialSilentPull
                try {
                    while (currentTrigger != null) {
                        val trigger = currentTrigger
                        val boundary = currentBoundary
                        val isSilentPull = currentSilentPull
                        currentSilentPull = false
                        coroutineContext.ensureActive()
                        val stillRelevant =
                            when (trigger) {
                                RaftFreshnessTrigger.Reconnect -> hasActiveObservers(serverId)
                                RaftFreshnessTrigger.Foreground,
                                RaftFreshnessTrigger.NetworkRestored -> hasLoadedOrObservedServer(serverId)
                            }
                        if (!stillRelevant) {
                            // Clear currentTrigger BEFORE returning so `finally` does not double-release.
                            currentTrigger = null
                            synchronized(lock) {
                                if (activeFreshness[serverId] === job) {
                                    freshnessGates[serverId]?.onCatchUpCompleted(succeeded = false, visible = false)
                                }
                            }
                            return@launch
                        }
                        val promotedFromGuest =
                            if (isSilentPull) {
                                runCatchingPreservingCancellation { onSilentPullCheckGuestRole?.invoke(serverId) }
                                    .getOrNull() == true
                            } else {
                                false
                            }
                        val useIncrementalSync = !promotedFromGuest && syncChangesPullAllowed(serverId)
                        logger(
                            "computers_freshness_refresh serverId=$serverId trigger=${trigger.wireName} " +
                                "mode=${if (useIncrementalSync) "sync_changes" else "machines"}"
                        )
                        val succeeded =
                            try {
                                if (useIncrementalSync) {
                                    // botiverse/slock#16266 (live since v1.37.0 / prod v1.38.3) logs
                                    // machine upsert rows with live status on online/offline flips, so
                                    // sync/changes recovers machine status without a redundant /machines call.
                                    pullSyncChanges(serverId, "freshness_${trigger.wireName}")
                                } else {
                                    refreshMachines(
                                        serverId,
                                        if (promotedFromGuest) "freshness_silent_pull_role_updated" else "freshness_${trigger.wireName}",
                                        if (promotedFromGuest) Duration.ZERO else freshnessCoalesceWithin,
                                        if (promotedFromGuest) null else boundary,
                                    )
                                }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (error: Throwable) {
                                logger(
                                    "computers_freshness_refresh_failed serverId=$serverId " +
                                        "trigger=${trigger.wireName} type=${error::class.simpleName ?: "unknown"}"
                                )
                                false
                            }
                        val next =
                            synchronized(lock) {
                                if (activeFreshness[serverId] !== job) {
                                    null to null
                                } else {
                                    val followUp = freshnessGates[serverId]?.onCatchUpCompleted(succeeded = succeeded, visible = true)
                                    val followUpBoundary =
                                        followUp?.let { resolveFollowUpBoundaryLocked(serverId, it) }
                                    followUp to followUpBoundary
                                }
                            }
                        currentTrigger = next.first
                        currentBoundary = next.second
                    }
                } finally {
                    synchronized(lock) {
                        if (activeFreshness[serverId] === job) {
                            activeFreshness.remove(serverId)
                            // If cancelled mid-flight, release the gate's in-flight latch without
                            // stamping lastCatchUpAt so a later return/network restore can retry.
                            if (currentTrigger != null) {
                                freshnessGates[serverId]?.onCatchUpCompleted(succeeded = false, visible = false)
                            }
                        }
                    }
                }
            }
        activeFreshness[serverId] = job
        return job
    }

    fun cancel(serverId: String) {
        val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return
        val jobsToCancel =
            synchronized(lock) {
                latestRealtimeByServerId.remove(normalizedServerId)
                pendingRealtimeThrottled.remove(normalizedServerId)
                pendingRealtimeFireAt.remove(normalizedServerId)
                lastRealtimeRefreshStartedAtByServerId.remove(normalizedServerId)
                lastForegroundBoundaryByServerId.remove(normalizedServerId)
                pendingBoundaryByServerId.remove(normalizedServerId)
                activeExternalTokens.remove(normalizedServerId)
                freshnessGates.remove(normalizedServerId)?.reset()
                buildList {
                    pendingRealtime.remove(normalizedServerId)?.let(::add)
                    activeRealtime.remove(normalizedServerId)?.let(::addAll)
                    activeFreshness.remove(normalizedServerId)?.let(::add)
                    pendingAfterDropReconnects.remove(normalizedServerId)?.job?.let(::add)
                }
            }
        jobsToCancel.forEach { it.cancel() }
    }

    fun cancelAll() {
        val jobsToCancel =
            synchronized(lock) {
                latestRealtimeByServerId.clear()
                pendingRealtimeThrottled.clear()
                pendingRealtimeFireAt.clear()
                lastRealtimeRefreshStartedAtByServerId.clear()
                lastForegroundBoundaryByServerId.clear()
                pendingBoundaryByServerId.clear()
                activeExternalTokens.clear()
                freshnessGates.values.forEach { it.reset() }
                freshnessGates.clear()
                buildList {
                    addAll(pendingRealtime.values)
                    pendingRealtime.clear()
                    activeRealtime.values.forEach(::addAll)
                    activeRealtime.clear()
                    addAll(activeFreshness.values)
                    activeFreshness.clear()
                    pendingAfterDropReconnects.values.mapNotNullTo(this) { it.job }
                    pendingAfterDropReconnects.clear()
                }
            }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun isThrottledRealtimeReason(reason: String): Boolean =
        reason != RealtimeSocketEvents.ComputerUpgradeProgress &&
            reason != RealtimeSocketEvents.ComputerUpgradeDone

    private fun gateForLocked(serverId: String): RaftFreshnessGate =
        freshnessGates.getOrPut(serverId) {
            RaftFreshnessGate(
                nowMillis = nowMillis,
                trackOutcome = true,
            )
        }

    private fun Job.isPendingOrActive(): Boolean = !isCompleted && !isCancelled

    companion object {
        const val DEFAULT_MIN_REFRESH_INTERVAL_MILLIS = 15_000L
        /** Web `slock#19428` (`#triage:#909`): random 0–5 s spread per broadcast burst. */
        const val DEFAULT_REALTIME_MAX_JITTER_MILLIS = 5_000L
    }
}
