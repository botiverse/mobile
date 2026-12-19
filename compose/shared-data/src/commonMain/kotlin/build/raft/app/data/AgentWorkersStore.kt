package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import build.raft.app.model.AgentWorkersChanged
import build.raft.app.model.MemberId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One realtime `agent:workers:changed` nudge on [serverId]. */
@RaftCoreInternalApi data class RaftAgentWorkersChangedSignal(
    val serverId: String,
    val agentId: MemberId,
    val digest: String,
    val receivedAt: String,
)

/**
 * Process-wide `agent:workers:changed` nudges for open Agent Detail › Workers panels.
 * Mirrors [RaftAgentUpdatedSignals]: never suspends the publisher, drops oldest on burst.
 */
@RaftCoreInternalApi class RaftAgentWorkersChangedSignals {
    private val _events =
        MutableSharedFlow<RaftAgentWorkersChangedSignal>(
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val events: SharedFlow<RaftAgentWorkersChangedSignal> = _events.asSharedFlow()

    fun publish(serverId: String, event: AgentWorkersChanged) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanAgent = event.agentId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanDigest = event.digest.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanReceivedAt = event.receivedAt.trim().takeIf { it.isNotEmpty() } ?: return
        _events.tryEmit(
            RaftAgentWorkersChangedSignal(
                serverId = cleanServer,
                agentId = MemberId(cleanAgent),
                digest = cleanDigest,
                receivedAt = cleanReceivedAt,
            )
        )
    }
}

@RaftCoreInternalApi enum class AgentWorkersLoadStatus {
    Loading,
    Unknown,
    Known,
}

/**
 * One short line of feedback for a stop-this-Worker request; mirrors web `stopWorkerWithFeedback`
 * (`packages/web/src/components/agent/agentWorkers.ts`).
 */
@RaftCoreInternalApi sealed interface AgentWorkerStopFeedback {
    data class Stopped(
        val worker: String,
        val objectRefs: List<String> = emptyList(),
    ) : AgentWorkerStopFeedback {
        constructor(worker: String, objectRef: String) : this(worker = worker, objectRefs = listOf(objectRef))

        val objectRef: String?
            get() = objectRefs.firstOrNull()
    }
    data class NotRunning(val worker: String) : AgentWorkerStopFeedback
    data class ComputerOffline(val error: ScreenError) : AgentWorkerStopFeedback
    data class SnapshotStale(val error: ScreenError) : AgentWorkerStopFeedback
    data class UpgradeRequired(val error: ScreenError) : AgentWorkerStopFeedback
    data class Failed(
        val worker: String,
        val objectRefs: List<String> = emptyList(),
        val error: ScreenError? = null,
    ) : AgentWorkerStopFeedback {
        constructor(worker: String, objectRef: String, error: ScreenError?) :
            this(worker = worker, objectRefs = listOf(objectRef), error = error)

        val objectRef: String?
            get() = objectRefs.firstOrNull()
    }
}

@RaftCoreInternalApi fun DataResult<AgentWorkerStopOutcome>.toAgentWorkerStopFeedback(
    worker: String,
    objectRefs: List<String>,
): AgentWorkerStopFeedback =
    when (this) {
        is DataResult.Content ->
            when (data) {
                AgentWorkerStopOutcome.Stopped -> AgentWorkerStopFeedback.Stopped(worker = worker, objectRefs = objectRefs)
                AgentWorkerStopOutcome.NotFound -> AgentWorkerStopFeedback.NotRunning(worker = worker)
            }
        is DataResult.Error ->
            when (error.serverCode) {
                AgentControlErrorCodes.ComputerOffline -> AgentWorkerStopFeedback.ComputerOffline(error)
                AgentControlErrorCodes.WorkersSnapshotStale -> AgentWorkerStopFeedback.SnapshotStale(error)
                AgentControlErrorCodes.ComputerUpgradeRequired -> AgentWorkerStopFeedback.UpgradeRequired(error)
                else -> AgentWorkerStopFeedback.Failed(worker = worker, objectRefs = objectRefs, error = error)
            }
        is DataResult.Empty -> AgentWorkerStopFeedback.Failed(worker = worker, objectRefs = objectRefs, error = null)
        is DataResult.NoPermission ->
            AgentWorkerStopFeedback.Failed(
                worker = worker,
                objectRefs = objectRefs,
                error =
                    ScreenError(
                        code = blocker.code,
                        retryable = false,
                        serverMessage = blocker.serverMessage,
                        serverCode = blocker.serverCode,
                        traceId = blocker.traceId,
                    ),
            )
    }

@RaftCoreInternalApi fun DataResult<AgentWorkerStopOutcome>.toAgentWorkerStopFeedback(
    worker: String,
    objectRef: String?,
): AgentWorkerStopFeedback =
    toAgentWorkerStopFeedback(worker = worker, objectRefs = listOfNotNull(objectRef?.trim()?.takeIf { it.isNotEmpty() }))

@RaftCoreInternalApi data class AgentWorkersState(
    val agentId: MemberId? = null,
    val enabled: Boolean = false,
    val status: AgentWorkersLoadStatus = AgentWorkersLoadStatus.Loading,
    /** Live rows from the latest read, excluding Workers already stopped locally since that read. */
    val workers: List<AgentWorkerRow> = emptyList(),
    /** Computer CPU summary from the latest `known` workers snapshot (`slock#18270` / `#18277`). */
    val computer: AgentWorkersComputerSnapshot? = null,
    /** Worker launches of the last 7 days from `GET /api/agents/:id/workers/recent?days=7`. */
    val recentWorkers: List<AgentRecentWorkerRow> = emptyList(),
    /** True while an initial recent-workers load is in flight (prevents empty-state flash). */
    val recentLoading: Boolean = false,
    /** True once at least one recent-workers read has completed for the current binding. */
    val recentLoaded: Boolean = false,
    /** True only during an explicit pull-to-refresh on a loaded/unknown panel. */
    val refreshing: Boolean = false,
    /** Wall clock when the latest read landed (`readAtMs` on web; moves `nowMillis` with every read). */
    val readAtMillis: Long = 0L,
    /** Server snapshot receive time projected onto this device's wall clock (`startedAt - ageMs`). */
    val receivedAtMillis: Long? = null,
    /** Server's own `stale` verdict from the latest read. */
    val serverStale: Boolean = false,
    /** Current wall clock as of the latest read or freshness tick (drives ages and local staleness). */
    val nowMillis: Long = 0L,
    /** Worker name whose Stop request is currently in flight (single-flight). */
    val stoppingWorker: String? = null,
    /** One-shot stop feedback for [feedbackAgentId]. */
    val feedback: AgentWorkerStopFeedback? = null,
    val feedbackAgentId: MemberId? = null,
    /** Worker rows dropped by the server's snapshot caps (`slock#18461`); 0 when absent. */
    val omitted: Int = 0,
) {
    /**
     * Exact web parity (`agentWorkers.ts`): stale is the server's `stale` from the latest read,
     * held until newer data arrives, OR (if reads stopped answering) rows older here than
     * `WORKERS_SNAPSHOT_STALE_MS + WORKERS_PANEL_REREAD_MS` (60 s).
     */
    val stale: Boolean
        get() =
            status == AgentWorkersLoadStatus.Known &&
                (
                    serverStale ||
                        (
                            receivedAtMillis != null &&
                                nowMillis - receivedAtMillis > AGENT_WORKERS_SNAPSHOT_STALE_MS + AGENT_WORKERS_PANEL_REREAD_MS
                            )
                    )
}

@RaftCoreInternalApi sealed interface AgentWorkersIntent {
    /**
     * Bind the store to an agent + server with the evaluated `worker_v1` gate.
     * When [computerOffline] is true and Activity › Workers is not open (`panelOpen == false`),
     * binding does not issue `/workers` reads (web `AgentActiveWorkers.tsx`, `slock#19515`).
     */
    data class Bind(
        val serverId: String?,
        val agentId: MemberId,
        val enabled: Boolean,
        val computerOffline: Boolean = false,
    ) : AgentWorkersIntent

    /** Whether the Activity › Workers segment is currently selected on screen. */
    data class SetPanelOpen(val open: Boolean) : AgentWorkersIntent

    /**
     * Whether the Profile Active Workers section is currently mounted on screen (`slock#19515`).
     * Drives the 30 s live re-read and 5 s freshness tick while the Computer is online without
     * fetching `/workers/recent`.
     */
    data class SetProfileActive(val active: Boolean) : AgentWorkersIntent

    /** Whether the enclosing Agent Detail page is currently visible on screen (not covered). */
    data class SetPageVisible(val visible: Boolean) : AgentWorkersIntent

    /** Explicit refresh (pull-to-refresh or manual retry). */
    data object Refresh : AgentWorkersIntent

    /** Silent pull-to-refresh release (#proj-mobile:#512): shares [RaftFreshnessGate] 10 s debounce. */
    data object SilentPull : AgentWorkersIntent

    /** Confirmed Stop of one Worker (`POST /api/agents/:id/workers/:worker/stop`). */
    data class Stop(
        val agentId: MemberId,
        val worker: String,
        val objectRefs: List<String> = emptyList(),
    ) : AgentWorkersIntent {
        constructor(agentId: MemberId, worker: String, objectRef: String) :
            this(agentId = agentId, worker = worker, objectRefs = listOf(objectRef))
    }

    /** Clears one-shot stop feedback after the UI presents its toast. */
    data object ConsumeFeedback : AgentWorkersIntent
}

/**
 * MVI store for Agent Detail › Activity › Workers (web `useAgentWorkers` + `stopWorkerWithFeedback`,
 * `docs/contracts/worker-snapshot.md`).
 *
 * Confinement: [dispatch] and all launched jobs run on [scope]'s dispatcher.
 * - Flag off (`enabled = false`): reads nothing, listens to nothing, runs no timers.
 * - Agent or flag change: clears all previous agent data, digest, and pending reads.
 * - Realtime `agent:workers:changed`: re-reads only when `agentId` matches and `digest != lastDigest`.
 * - Store-owned freshness ([RaftFreshnessGate] with `trackOutcome = true`): catches up on
 *   foreground, socket reconnect, and network recovery.
 * - While open on screen with live rows: re-reads every [rereadIntervalMillis] (30 s) using
 *   [repeatWhileProcessForeground]; ticks [freshnessTickIntervalMillis] (5 s) to keep ages honest.
 * - After a successful Stop (`stopped` or `not_found`): removes the row immediately and schedules
 *   a re-read after [afterStopReadDelayMillis] (3 s).
 */
@RaftCoreInternalApi class AgentWorkersStore(
    private val listWorkers: suspend (MemberId, DataRequestPriority) -> DataResult<AgentWorkersReadSnapshot>,
    private val stopWorker: suspend (MemberId, String) -> DataResult<AgentWorkerStopOutcome>,
    private val scope: CoroutineScope,
    private val listRecentWorkers: (suspend (MemberId, Int, DataRequestPriority) -> DataResult<List<AgentRecentWorkerRow>>)? = null,
    private val workersChangedSignals: Flow<RaftAgentWorkersChangedSignal> = emptyFlow(),
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val foreground: StateFlow<Boolean> = RaftProcessForegroundGate.foreground,
    private val wallNowMillis: () -> Long = ::defaultNowMillis,
    private val monotonicNowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val liveConnectionToken: (serverId: String) -> Long? = RaftRealtimeConnectionCauses::liveConnectionToken,
    private val rereadIntervalMillis: Long = AGENT_WORKERS_PANEL_REREAD_MS,
    private val freshnessTickIntervalMillis: Long = AGENT_WORKERS_FRESHNESS_TICK_MS,
    private val afterStopReadDelayMillis: Long = AGENT_WORKERS_AFTER_STOP_READ_MS,
) {
    private val _state = MutableStateFlow(AgentWorkersState())
    val state: StateFlow<AgentWorkersState> = _state.asStateFlow()

    private data class LocalStoppedWorker(
        val worker: String,
        val stoppedAtMillis: Long,
        val launchId: String?,
        val since: String?,
        val sinceEpochMillis: Long?,
    )

    private var boundServerId: String? = null
    private var boundAgentId: MemberId? = null
    private var boundEnabled: Boolean = false
    private var boundComputerOffline: Boolean = false
    private var panelOpen: Boolean = false
    private var profileActive: Boolean = false
    private var pageVisible: Boolean = true
    private var bindSeq: Long = 0L
    private var readSeq: Long = 0L
    private var completedStopGeneration: Long = 0L
    private var recentReadSeq: Long = 0L
    private var lastDigest: String? = null
    private var rawWorkers: List<AgentWorkerRow> = emptyList()
    private var stoppedLocally: Map<String, LocalStoppedWorker> = emptyMap()
    private var lastLiveLaunches: List<String>? = null

    private var readJob: Job? = null
    private var recentReadJob: Job? = null
    private var afterStopJob: Job? = null
    private var afterEndRecentJob: Job? = null
    private var rereadPollJob: Job? = null
    private var freshnessTickJob: Job? = null
    private var freshnessCatchUpInFlight: Boolean = false
    private val freshnessGate =
        RaftFreshnessGate(
            nowMillis = monotonicNowMillis,
            trackOutcome = true,
            liveConnectionToken = liveConnectionToken,
        )

    init {
        scope.launch {
            workersChangedSignals.collect { signal ->
                onWorkersChangedSignal(signal)
            }
        }
        scope.launch {
            freshness.collect { event ->
                onFreshnessEvent(event)
            }
        }
    }

    fun dispatch(intent: AgentWorkersIntent) {
        when (intent) {
            is AgentWorkersIntent.Bind -> bind(intent.serverId, intent.agentId, intent.enabled, intent.computerOffline)
            is AgentWorkersIntent.SetPanelOpen -> setPanelOpen(intent.open)
            is AgentWorkersIntent.SetProfileActive -> setProfileActive(intent.active)
            is AgentWorkersIntent.SetPageVisible -> setPageVisible(intent.visible)
            AgentWorkersIntent.Refresh -> {
                if (!boundEnabled || boundAgentId == null) return
                _state.update {
                    if (it.status != AgentWorkersLoadStatus.Loading) it.copy(refreshing = true) else it
                }
                triggerRead(DataRequestPriority.Visible)
                if (panelOpen && listRecentWorkers != null) {
                    triggerRecentRead(DataRequestPriority.Visible)
                }
            }
            AgentWorkersIntent.SilentPull -> {
                if (!boundEnabled || boundAgentId == null) return
                if (freshnessGate.tryStartSilentPull(boundServerId)) {
                    freshnessCatchUpInFlight = true
                    triggerRead(DataRequestPriority.Background)
                    if (panelOpen && listRecentWorkers != null) {
                        triggerRecentRead(DataRequestPriority.Background)
                    }
                }
            }
            is AgentWorkersIntent.Stop -> stop(intent.agentId, intent.worker, intent.objectRefs)
            AgentWorkersIntent.ConsumeFeedback -> {
                val current = _state.value
                if (current.feedback != null) {
                    _state.value = current.copy(feedback = null, feedbackAgentId = null)
                }
            }
        }
    }

    private fun shouldReadLiveWorkers(): Boolean =
        boundEnabled && boundAgentId != null && (panelOpen || !boundComputerOffline)

    private fun bind(serverId: String?, agentId: MemberId, enabled: Boolean, computerOffline: Boolean) {
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() }
        if (boundServerId == cleanServer && boundAgentId == agentId && boundEnabled == enabled) {
            if (boundComputerOffline == computerOffline) return
            boundComputerOffline = computerOffline
            if (enabled && !computerOffline && !panelOpen) {
                triggerRead(DataRequestPriority.Visible)
            }
            reconcilePeriodicJobs()
            return
        }
        boundServerId = cleanServer
        boundAgentId = agentId
        boundEnabled = enabled
        boundComputerOffline = computerOffline
        resetForNewBinding(agentId, enabled)
        if (enabled) {
            if (panelOpen || !computerOffline) {
                triggerRead(DataRequestPriority.Visible)
            }
            if (panelOpen && listRecentWorkers != null) {
                triggerRecentRead(DataRequestPriority.Visible)
            }
            reconcilePeriodicJobs()
        }
    }

    private fun resetForNewBinding(agentId: MemberId, enabled: Boolean) {
        bindSeq += 1L
        readSeq += 1L
        completedStopGeneration += 1L
        recentReadSeq += 1L
        lastDigest = null
        rawWorkers = emptyList()
        stoppedLocally = emptyMap()
        lastLiveLaunches = null
        freshnessCatchUpInFlight = false
        freshnessGate.reset()
        readJob?.cancel()
        readJob = null
        recentReadJob?.cancel()
        recentReadJob = null
        afterStopJob?.cancel()
        afterStopJob = null
        afterEndRecentJob?.cancel()
        afterEndRecentJob = null
        rereadPollJob?.cancel()
        rereadPollJob = null
        freshnessTickJob?.cancel()
        freshnessTickJob = null
        val now = if (enabled) wallNowMillis() else 0L
        _state.value =
            AgentWorkersState(
                agentId = agentId,
                enabled = enabled,
                status = AgentWorkersLoadStatus.Loading,
                nowMillis = now,
            )
    }

    private fun setPanelOpen(open: Boolean) {
        if (panelOpen == open) return
        panelOpen = open
        if (open && boundEnabled && boundAgentId != null) {
            // Web AgentActivityLog `changeView`: opening the Workers view reads live + recent at once.
            triggerRead(DataRequestPriority.Visible)
            if (listRecentWorkers != null) {
                lastLiveLaunches =
                    if (_state.value.status != AgentWorkersLoadStatus.Loading) currentLiveLaunches() else null
                triggerRecentRead(DataRequestPriority.Visible)
            }
        } else if (!open) {
            afterEndRecentJob?.cancel()
            afterEndRecentJob = null
            lastLiveLaunches = null
        }
        reconcilePeriodicJobs()
    }

    private fun setProfileActive(active: Boolean) {
        if (profileActive == active) return
        profileActive = active
        if (active && boundEnabled && boundAgentId != null && !boundComputerOffline && !panelOpen) {
            if (_state.value.status == AgentWorkersLoadStatus.Loading && readJob?.isActive != true) {
                triggerRead(DataRequestPriority.Visible)
            }
        }
        reconcilePeriodicJobs()
    }

    private fun setPageVisible(visible: Boolean) {
        val previous = pageVisible
        pageVisible = visible
        if (visible && !previous && shouldReadLiveWorkers()) {
            freshnessGate.onVisibilityChanged(visible = true, serverId = boundServerId)?.let {
                freshnessCatchUpInFlight = true
                triggerRead(DataRequestPriority.Background)
                if (panelOpen && listRecentWorkers != null) {
                    triggerRecentRead(DataRequestPriority.Background)
                }
            }
        }
        reconcilePeriodicJobs()
    }

    private fun onWorkersChangedSignal(signal: RaftAgentWorkersChangedSignal) {
        if (!shouldReadLiveWorkers()) return
        val agentId = boundAgentId ?: return
        if (signal.agentId != agentId) return
        if (boundServerId != null && signal.serverId != boundServerId) return
        freshnessGate.noteRealtimeSync()
        if (signal.digest == lastDigest) return
        triggerRead(DataRequestPriority.Background)
    }

    private fun onFreshnessEvent(event: RaftFreshnessEvent) {
        if (!shouldReadLiveWorkers()) return
        val trigger = freshnessGate.onEvent(event, boundServerId, visible = pageVisible) ?: return
        if (trigger == RaftFreshnessTrigger.Reconnect ||
            trigger == RaftFreshnessTrigger.Foreground ||
            trigger == RaftFreshnessTrigger.NetworkRestored
        ) {
            freshnessCatchUpInFlight = true
            triggerRead(DataRequestPriority.Background)
            if (panelOpen && listRecentWorkers != null) {
                triggerRecentRead(DataRequestPriority.Background)
            }
        }
    }

    private fun triggerRead(priority: DataRequestPriority) {
        val agentId = boundAgentId ?: return
        if (!boundEnabled) return
        val seq = ++readSeq
        val readStopGeneration = completedStopGeneration
        val startedAtMillis = wallNowMillis()
        readJob?.cancel()
        readJob =
            scope.launch {
                val result =
                    try {
                        listWorkers(agentId, priority)
                    } catch (cancellation: CancellationException) {
                        if (seq == readSeq && freshnessCatchUpInFlight) {
                            freshnessCatchUpInFlight = false
                            freshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
                        }
                        throw cancellation
                    } catch (_: Throwable) {
                        DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError))
                    }
                if (seq != readSeq || !boundEnabled || boundAgentId != agentId) return@launch
                if (readStopGeneration != completedStopGeneration) {
                    _state.update { if (it.refreshing) it.copy(refreshing = false) else it }
                    if (freshnessCatchUpInFlight) {
                        freshnessCatchUpInFlight = false
                        val nextTrigger =
                            freshnessGate.onCatchUpCompleted(
                                succeeded = result is DataResult.Content,
                                visible = pageVisible,
                            )
                        if (nextTrigger != null && boundEnabled && boundAgentId == agentId) {
                            freshnessCatchUpInFlight = true
                            triggerRead(DataRequestPriority.Background)
                        }
                    }
                    return@launch
                }
                val completedAtMillis = wallNowMillis()
                val succeeded = result is DataResult.Content
                when (result) {
                    is DataResult.Content ->
                        when (val snapshot = result.data) {
                            is AgentWorkersReadSnapshot.Known -> {
                                val receivedAtMillis = startedAtMillis - snapshot.ageMs.coerceAtLeast(0L)
                                lastDigest = snapshot.digest
                                rawWorkers = snapshot.workers
                                stoppedLocally = retainStillStoppedWorkers(stoppedLocally, snapshot, receivedAtMillis)
                                val visibleWorkers =
                                    if (stoppedLocally.isEmpty()) {
                                        rawWorkers
                                    } else {
                                        rawWorkers.filterNot { it.worker in stoppedLocally }
                                    }
                                _state.update {
                                    it.copy(
                                        agentId = agentId,
                                        enabled = true,
                                        status = AgentWorkersLoadStatus.Known,
                                        workers = visibleWorkers,
                                        omitted = snapshot.omitted.coerceAtLeast(0),
                                        computer = snapshot.computer,
                                        refreshing = false,
                                        readAtMillis = completedAtMillis,
                                        receivedAtMillis = receivedAtMillis,
                                        serverStale = snapshot.stale,
                                        nowMillis = maxOf(it.nowMillis, completedAtMillis),
                                    )
                                }
                            }
                            AgentWorkersReadSnapshot.Unknown -> {
                                lastDigest = null
                                rawWorkers = emptyList()
                                _state.update {
                                    it.copy(
                                        agentId = agentId,
                                        enabled = true,
                                        status = AgentWorkersLoadStatus.Unknown,
                                        workers = emptyList(),
                                        omitted = 0,
                                        computer = null,
                                        refreshing = false,
                                        readAtMillis = completedAtMillis,
                                        receivedAtMillis = null,
                                        serverStale = false,
                                        nowMillis = maxOf(it.nowMillis, completedAtMillis),
                                    )
                                }
                            }
                        }
                    is DataResult.Empty,
                    is DataResult.Error,
                    is DataResult.NoPermission -> {
                        // Web `useAgentWorkers`: a read failure shows Unknown (never crashes or hides sub-agents).
                        lastDigest = null
                        rawWorkers = emptyList()
                        _state.update {
                            it.copy(
                                agentId = agentId,
                                enabled = true,
                                status = AgentWorkersLoadStatus.Unknown,
                                workers = emptyList(),
                                omitted = 0,
                                computer = null,
                                refreshing = false,
                                readAtMillis = completedAtMillis,
                                receivedAtMillis = null,
                                serverStale = false,
                                nowMillis = maxOf(it.nowMillis, completedAtMillis),
                            )
                        }
                    }
                }
                if (freshnessCatchUpInFlight) {
                    freshnessCatchUpInFlight = false
                    val nextTrigger = freshnessGate.onCatchUpCompleted(succeeded = succeeded, visible = pageVisible)
                    if (nextTrigger != null && boundEnabled && boundAgentId == agentId) {
                        freshnessCatchUpInFlight = true
                        triggerRead(DataRequestPriority.Background)
                        return@launch
                    }
                }
                syncRecentForLiveRowsChange()
                reconcilePeriodicJobs()
            }
    }

    private fun currentLiveLaunches(): List<String> =
        _state.value.workers.map { it.launchId ?: it.worker }

    private fun syncRecentForLiveRowsChange() {
        val agentId = boundAgentId ?: return
        if (!boundEnabled || !panelOpen || listRecentWorkers == null) return
        val launches = currentLiveLaunches()
        val previous = lastLiveLaunches
        lastLiveLaunches = launches
        if (previous == null || previous == launches) return
        triggerRecentRead(DataRequestPriority.Background)
        // Web `useRecentWorkers`: a live launch that went away may land its `ended` shortly after the snapshot.
        if (previous.any { it !in launches }) {
            scheduleAfterEndRecentRead(agentId)
        }
    }

    private fun triggerRecentRead(priority: DataRequestPriority) {
        val agentId = boundAgentId ?: return
        val loader = listRecentWorkers ?: return
        if (!boundEnabled) return
        val seq = ++recentReadSeq
        if (!_state.value.recentLoaded) {
            _state.update { it.copy(recentLoading = true) }
        }
        recentReadJob?.cancel()
        recentReadJob =
            scope.launch {
                val result =
                    try {
                        loader(agentId, AGENT_WORKER_RECENT_DAYS, priority)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError, traceId = null))
                    }
                if (seq != recentReadSeq || !boundEnabled || boundAgentId != agentId) return@launch
                when (result) {
                    is DataResult.Content ->
                        _state.update {
                            it.copy(
                                recentWorkers = result.data,
                                recentLoading = false,
                                recentLoaded = true,
                            )
                        }
                    is DataResult.Empty,
                    is DataResult.Error,
                    is DataResult.NoPermission ->
                        // Web `useRecentWorkers`: a failed initial read hides the group rather than breaking the panel.
                        _state.update {
                            it.copy(
                                recentWorkers = if (it.recentLoaded) it.recentWorkers else emptyList(),
                                recentLoading = false,
                                recentLoaded = true,
                            )
                        }
                }
            }
    }

    private fun scheduleAfterEndRecentRead(agentId: MemberId) {
        afterEndRecentJob?.cancel()
        afterEndRecentJob =
            scope.launch {
                delay(afterStopReadDelayMillis)
                if (boundEnabled && panelOpen && boundAgentId == agentId) {
                    triggerRecentRead(DataRequestPriority.Background)
                }
            }
    }

    private fun stop(agentId: MemberId, worker: String, objectRefs: List<String>) {
        if (!boundEnabled || boundAgentId != agentId) return
        if (_state.value.stoppingWorker != null) return
        val cleanWorker = worker.trim()
        if (!AGENT_WORKER_NAME_PATTERN.matches(cleanWorker)) return
        val stopBindSeq = bindSeq
        _state.update { it.copy(stoppingWorker = cleanWorker, feedback = null, feedbackAgentId = null) }
        scope.launch {
            val result =
                try {
                    stopWorker(agentId, cleanWorker)
                } catch (cancellation: CancellationException) {
                    _state.update { it.copy(stoppingWorker = null) }
                    throw cancellation
                } catch (_: Throwable) {
                    DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError, traceId = null))
                }
            if (stopBindSeq != bindSeq || !boundEnabled || boundAgentId != agentId) return@launch
            val feedback = result.toAgentWorkerStopFeedback(worker = cleanWorker, objectRefs = objectRefs)
            val stopped = feedback is AgentWorkerStopFeedback.Stopped || feedback is AgentWorkerStopFeedback.NotRunning
            if (stopped) {
                completedStopGeneration += 1L
                val stoppedAtMillis = wallNowMillis()
                val existingRow = rawWorkers.firstOrNull { it.worker == cleanWorker }
                val previousRecord = stoppedLocally[cleanWorker]
                val record =
                    LocalStoppedWorker(
                        worker = cleanWorker,
                        stoppedAtMillis = stoppedAtMillis,
                        launchId = existingRow?.launchId ?: previousRecord?.launchId,
                        since = existingRow?.since ?: previousRecord?.since,
                        sinceEpochMillis = existingRow?.sinceEpochMillis ?: previousRecord?.sinceEpochMillis,
                    )
                stoppedLocally = stoppedLocally + (cleanWorker to record)
                val visibleWorkers = rawWorkers.filterNot { it.worker in stoppedLocally }
                _state.update {
                    it.copy(
                        workers = visibleWorkers,
                        stoppingWorker = null,
                        feedback = feedback,
                        feedbackAgentId = agentId,
                    )
                }
                syncRecentForLiveRowsChange()
                scheduleAfterStopRead(agentId)
                reconcilePeriodicJobs()
            } else {
                _state.update {
                    it.copy(
                        stoppingWorker = null,
                        feedback = feedback,
                        feedbackAgentId = agentId,
                    )
                }
            }
        }
    }

    private fun retainStillStoppedWorkers(
        current: Map<String, LocalStoppedWorker>,
        snapshot: AgentWorkersReadSnapshot.Known,
        receivedAtMillis: Long,
    ): Map<String, LocalStoppedWorker> {
        if (current.isEmpty()) return emptyMap()
        val rowsByName = snapshot.workers.associateBy { it.worker }
        val retained = LinkedHashMap<String, LocalStoppedWorker>(current.size)
        for ((workerName, record) in current) {
            val row = rowsByName[workerName] ?: continue
            if (shouldKeepStoppedLocally(record, row, snapshot, receivedAtMillis)) {
                retained[workerName] = record
            }
        }
        return retained
    }

    private fun shouldKeepStoppedLocally(
        record: LocalStoppedWorker,
        row: AgentWorkerRow,
        snapshot: AgentWorkersReadSnapshot.Known,
        receivedAtMillis: Long,
    ): Boolean {
        val recordLaunchId = record.launchId
        val rowLaunchId = row.launchId
        if (recordLaunchId != null && rowLaunchId != null) {
            if (rowLaunchId != recordLaunchId) return false
            return true
        }
        val recordSinceMillis = record.sinceEpochMillis
        val rowSinceMillis = row.sinceEpochMillis
        if (recordSinceMillis != null && rowSinceMillis != null && rowSinceMillis > recordSinceMillis) {
            return false
        }
        if (snapshot.stale || receivedAtMillis < record.stoppedAtMillis) {
            return true
        }
        if (recordSinceMillis != null && rowSinceMillis != null) {
            return true
        }
        val recordSince = record.since
        if (recordSince != null) {
            return row.since == recordSince
        }
        if (rowSinceMillis != null) {
            return rowSinceMillis <= record.stoppedAtMillis
        }
        return receivedAtMillis <= record.stoppedAtMillis
    }

    private fun scheduleAfterStopRead(agentId: MemberId) {
        afterStopJob?.cancel()
        afterStopJob =
            scope.launch {
                delay(afterStopReadDelayMillis)
                if (boundEnabled && boundAgentId == agentId) {
                    triggerRead(DataRequestPriority.Background)
                }
            }
    }

    private fun reconcilePeriodicJobs() {
        val current = _state.value
        val liveSurfaceOpen = panelOpen || (profileActive && !boundComputerOffline)
        val shouldTick = boundEnabled && liveSurfaceOpen && pageVisible && boundAgentId != null
        val shouldPoll = shouldTick && current.status == AgentWorkersLoadStatus.Known && (rawWorkers.isNotEmpty() || current.omitted > 0)
        if (shouldPoll) {
            if (rereadPollJob?.isActive != true) {
                rereadPollJob =
                    scope.launch {
                        repeatWhileProcessForeground(
                            intervalMillis = rereadIntervalMillis,
                            foreground = foreground,
                            nowMillis = monotonicNowMillis,
                        ) {
                            if (boundEnabled && (panelOpen || (profileActive && !boundComputerOffline)) && pageVisible && boundAgentId != null) {
                                triggerRead(DataRequestPriority.Background)
                            }
                        }
                    }
            }
        } else {
            rereadPollJob?.cancel()
            rereadPollJob = null
        }
        if (shouldTick) {
            if (freshnessTickJob?.isActive != true) {
                freshnessTickJob =
                    scope.launch {
                        repeatWhileProcessForeground(
                            intervalMillis = freshnessTickIntervalMillis,
                            foreground = foreground,
                            nowMillis = monotonicNowMillis,
                        ) {
                            if (boundEnabled && (panelOpen || (profileActive && !boundComputerOffline)) && pageVisible) {
                                val now = wallNowMillis()
                                _state.update { it.copy(nowMillis = maxOf(now, it.readAtMillis)) }
                            }
                        }
                    }
            }
        } else {
            freshnessTickJob?.cancel()
            freshnessTickJob = null
        }
    }
}
