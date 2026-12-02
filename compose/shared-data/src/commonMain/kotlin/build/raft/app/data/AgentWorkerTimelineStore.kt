package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import build.raft.app.model.MemberId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@RaftCoreInternalApi enum class AgentWorkerTimelineLoadStatus {
    Idle,
    Loading,
    Loaded,
    Unavailable,
    Error,
}

@RaftCoreInternalApi data class AgentWorkerTimelineState(
    val agentId: MemberId? = null,
    val open: AgentWorkerOpenTimeline? = null,
    val status: AgentWorkerTimelineLoadStatus = AgentWorkerTimelineLoadStatus.Idle,
    val events: List<AgentWorkerTimelineEvent> = emptyList(),
    val refreshing: Boolean = false,
    val error: ScreenError? = null,
)

@RaftCoreInternalApi sealed interface AgentWorkerTimelineIntent {
    /** Open one launch's timeline (`GET /api/agents/:id/workers/:launchId/timeline`). */
    data class Open(val agentId: MemberId, val open: AgentWorkerOpenTimeline) : AgentWorkerTimelineIntent

    /** Close the open timeline and cancel any in-flight read. */
    data object Close : AgentWorkerTimelineIntent

    /**
     * Web `useWorkersPanelTimeline` `refreshKey`: re-reads when the open launch's live row moves
     * on, disappears, or its end becomes known, keeping shown events until new ones land.
     */
    data class SyncRefreshKey(val refreshKey: String) : AgentWorkerTimelineIntent

    /** Bind the server that owns the open Agent Detail page (for reconnect freshness matching). */
    data class SetServer(val serverId: String?) : AgentWorkerTimelineIntent

    /** Whether the enclosing Agent Detail page is currently visible on screen (not covered). */
    data class SetPageVisible(val visible: Boolean) : AgentWorkerTimelineIntent

    /** Manual pull-to-refresh or Retry tap. */
    data object Refresh : AgentWorkerTimelineIntent

    /** Silent pull-to-refresh release (#proj-mobile:#512): shares [RaftFreshnessGate] 10 s debounce. */
    data object SilentPull : AgentWorkerTimelineIntent
}

/**
 * MVI store for one Worker launch's timeline (`GET /api/agents/:id/workers/:launchId/timeline`,
 * web `useWorkerTimeline` in `packages/web/src/components/agent/agentWorkers.ts`).
 *
 * - Keeps already-loaded events visible across live re-reads and refresh blips (matching web).
 * - Store-owned freshness ([RaftFreshnessGate] with `trackOutcome = true`): catches up silently at
 *   [DataRequestPriority.Background] on foreground return, socket reconnect, and network recovery.
 * - Maps 404 (`worker_timeline_not_found`, `worker_v1_off`), 403, and malformed launch ids to
 *   [AgentWorkerTimelineLoadStatus.Unavailable].
 * - Preserves server/network errors with their [ScreenError.traceId] on initial load failure so
 *   the UI can offer Retry and `RaftTraceIdNote`.
 */
@RaftCoreInternalApi class AgentWorkerTimelineStore(
    private val getTimeline: suspend (MemberId, String, DataRequestPriority) -> DataResult<AgentWorkerTimelineSnapshot>,
    private val scope: CoroutineScope,
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val monotonicNowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val liveConnectionToken: (serverId: String) -> Long? = RaftRealtimeConnectionCauses::liveConnectionToken,
) {
    private val _state = MutableStateFlow(AgentWorkerTimelineState())
    val state: StateFlow<AgentWorkerTimelineState> = _state.asStateFlow()

    private var boundServerId: String? = null
    private var pageVisible: Boolean = true
    private var readSeq: Long = 0L
    private var readJob: Job? = null
    private var lastRefreshKey: String? = null
    private var freshnessObserveJob: Job? = null
    private var activeGateSeq: Long? = null
    private val freshnessGate =
        RaftFreshnessGate(
            nowMillis = monotonicNowMillis,
            trackOutcome = true,
            liveConnectionToken = liveConnectionToken,
        )

    fun dispatch(intent: AgentWorkerTimelineIntent) {
        when (intent) {
            is AgentWorkerTimelineIntent.Open -> open(intent.agentId, intent.open)
            AgentWorkerTimelineIntent.Close -> close()
            is AgentWorkerTimelineIntent.SyncRefreshKey -> syncRefreshKey(intent.refreshKey)
            is AgentWorkerTimelineIntent.SetServer -> setServer(intent.serverId)
            is AgentWorkerTimelineIntent.SetPageVisible -> setPageVisible(intent.visible)
            AgentWorkerTimelineIntent.Refresh -> refresh()
            AgentWorkerTimelineIntent.SilentPull -> silentPull()
        }
    }

    private fun silentPull() {
        val current = _state.value
        val agentId = current.agentId ?: return
        val launchId = current.open?.launchId ?: return
        if (current.status == AgentWorkerTimelineLoadStatus.Idle || current.status == AgentWorkerTimelineLoadStatus.Loading) {
            return
        }
        if (!AGENT_WORKER_LAUNCH_ID_PATTERN.matches(launchId)) return
        if (freshnessGate.tryStartSilentPull(boundServerId)) {
            triggerRead(agentId, launchId, DataRequestPriority.Background, showRefreshing = false, forFreshness = true)
        }
    }

    private fun setServer(serverId: String?) {
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() }
        if (boundServerId == cleanServer) return
        boundServerId = cleanServer
        activeGateSeq = null
        freshnessGate.reset()
    }

    private fun setPageVisible(visible: Boolean) {
        val previous = pageVisible
        pageVisible = visible
        if (visible && !previous) {
            val current = _state.value
            val agentId = current.agentId ?: return
            val launchId = current.open?.launchId ?: return
            if (current.status == AgentWorkerTimelineLoadStatus.Idle) return
            if (!AGENT_WORKER_LAUNCH_ID_PATTERN.matches(launchId)) return
            freshnessGate.onVisibilityChanged(visible = true, serverId = boundServerId)?.let {
                triggerRead(agentId, launchId, DataRequestPriority.Background, showRefreshing = false, forFreshness = true)
            }
        }
    }

    private fun ensureFreshnessObserving() {
        if (freshnessObserveJob != null) return
        freshnessObserveJob =
            scope.launch {
                freshness.collect { event ->
                    onFreshnessEvent(event)
                }
            }
    }

    private fun onFreshnessEvent(event: RaftFreshnessEvent) {
        val current = _state.value
        val agentId = current.agentId ?: return
        val launchId = current.open?.launchId ?: return
        if (current.status == AgentWorkerTimelineLoadStatus.Idle) return
        if (!AGENT_WORKER_LAUNCH_ID_PATTERN.matches(launchId)) return
        val trigger = freshnessGate.onEvent(event, boundServerId, visible = pageVisible) ?: return
        if (
            trigger == RaftFreshnessTrigger.Reconnect ||
            trigger == RaftFreshnessTrigger.Foreground ||
            trigger == RaftFreshnessTrigger.NetworkRestored
        ) {
            triggerRead(agentId, launchId, DataRequestPriority.Background, showRefreshing = false, forFreshness = true)
        }
    }

    private fun open(agentId: MemberId, target: AgentWorkerOpenTimeline) {
        val current = _state.value
        if (current.agentId == agentId && current.open?.launchId == target.launchId &&
            current.status != AgentWorkerTimelineLoadStatus.Idle
        ) {
            if (current.open != target) {
                _state.update { it.copy(open = target) }
            }
            return
        }
        readJob?.cancel()
        readJob = null
        readSeq += 1L
        lastRefreshKey = null
        activeGateSeq = null
        freshnessGate.reset()
        val cleanLaunchId = target.launchId.trim()
        if (!AGENT_WORKER_LAUNCH_ID_PATTERN.matches(cleanLaunchId)) {
            freshnessObserveJob?.cancel()
            freshnessObserveJob = null
            _state.value =
                AgentWorkerTimelineState(
                    agentId = agentId,
                    open = target,
                    status = AgentWorkerTimelineLoadStatus.Unavailable,
                )
            return
        }
        _state.value =
            AgentWorkerTimelineState(
                agentId = agentId,
                open = target.copy(launchId = cleanLaunchId),
                status = AgentWorkerTimelineLoadStatus.Loading,
            )
        ensureFreshnessObserving()
        triggerRead(agentId, cleanLaunchId, DataRequestPriority.Visible, showRefreshing = false, forFreshness = false)
    }

    private fun close() {
        readJob?.cancel()
        readJob = null
        freshnessObserveJob?.cancel()
        freshnessObserveJob = null
        readSeq += 1L
        lastRefreshKey = null
        activeGateSeq = null
        freshnessGate.reset()
        _state.value = AgentWorkerTimelineState()
    }

    private fun syncRefreshKey(refreshKey: String) {
        val current = _state.value
        val agentId = current.agentId ?: return
        val launchId = current.open?.launchId ?: return
        if (current.status == AgentWorkerTimelineLoadStatus.Idle) return
        if (lastRefreshKey == null) {
            lastRefreshKey = refreshKey
            return
        }
        if (refreshKey == lastRefreshKey) return
        lastRefreshKey = refreshKey
        if (!AGENT_WORKER_LAUNCH_ID_PATTERN.matches(launchId)) return
        triggerRead(agentId, launchId, DataRequestPriority.Background, showRefreshing = false, forFreshness = false)
    }

    private fun refresh() {
        val current = _state.value
        val agentId = current.agentId ?: return
        val launchId = current.open?.launchId ?: return
        if (current.status == AgentWorkerTimelineLoadStatus.Idle || current.status == AgentWorkerTimelineLoadStatus.Loading) {
            return
        }
        if (!AGENT_WORKER_LAUNCH_ID_PATTERN.matches(launchId)) {
            _state.update { it.copy(status = AgentWorkerTimelineLoadStatus.Unavailable, refreshing = false, error = null) }
            return
        }
        val showRefreshing = current.status == AgentWorkerTimelineLoadStatus.Loaded
        if (showRefreshing) {
            _state.update { it.copy(refreshing = true) }
        } else {
            _state.update { it.copy(status = AgentWorkerTimelineLoadStatus.Loading, error = null, refreshing = false) }
        }
        triggerRead(agentId, launchId, DataRequestPriority.Visible, showRefreshing = showRefreshing, forFreshness = false)
    }

    private fun triggerRead(
        agentId: MemberId,
        launchId: String,
        priority: DataRequestPriority,
        showRefreshing: Boolean,
        forFreshness: Boolean,
    ) {
        val seq = ++readSeq
        if (forFreshness) {
            activeGateSeq = seq
        } else {
            if (!freshnessGate.isInFlight()) {
                freshnessGate.onExternalCatchUpStarted(boundServerId)
            }
            activeGateSeq = seq
        }
        readJob?.cancel()
        readJob =
            scope.launch {
                val result =
                    try {
                        getTimeline(agentId, launchId, priority)
                    } catch (cancellation: CancellationException) {
                        if (activeGateSeq == seq) {
                            activeGateSeq = null
                            freshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
                        }
                        throw cancellation
                    } catch (_: Throwable) {
                        DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError, traceId = null))
                    }
                if (seq != readSeq) return@launch
                val current = _state.value
                if (current.agentId != agentId || current.open?.launchId != launchId) return@launch
                val succeeded = result is DataResult.Content
                when (result) {
                    is DataResult.Content -> {
                        _state.update {
                            it.copy(
                                status = AgentWorkerTimelineLoadStatus.Loaded,
                                events = result.data.events,
                                refreshing = false,
                                error = null,
                            )
                        }
                    }
                    is DataResult.Empty,
                    is DataResult.NoPermission -> {
                        if (current.status == AgentWorkerTimelineLoadStatus.Loaded) {
                            if (showRefreshing || current.refreshing) {
                                _state.update { it.copy(refreshing = false) }
                            }
                        } else {
                            _state.update {
                                it.copy(
                                    status = AgentWorkerTimelineLoadStatus.Unavailable,
                                    events = emptyList(),
                                    refreshing = false,
                                    error = null,
                                )
                            }
                        }
                    }
                    is DataResult.Error -> {
                        if (current.status == AgentWorkerTimelineLoadStatus.Loaded) {
                            if (showRefreshing || current.refreshing) {
                                _state.update { it.copy(refreshing = false) }
                            }
                        } else if (result.error.isWorkerTimelineUnavailable()) {
                            _state.update {
                                it.copy(
                                    status = AgentWorkerTimelineLoadStatus.Unavailable,
                                    events = emptyList(),
                                    refreshing = false,
                                    error = null,
                                )
                            }
                        } else if (!forFreshness) {
                            _state.update {
                                it.copy(
                                    status = AgentWorkerTimelineLoadStatus.Error,
                                    events = emptyList(),
                                    refreshing = false,
                                    error = result.error,
                                )
                            }
                        }
                    }
                }
                if (activeGateSeq == seq) {
                    activeGateSeq = null
                    val latest = _state.value
                    val latestAgent = latest.agentId
                    val latestLaunch = latest.open?.launchId
                    val canFollowUp =
                        pageVisible &&
                            latestAgent != null &&
                            latestLaunch != null &&
                            latest.status != AgentWorkerTimelineLoadStatus.Idle &&
                            AGENT_WORKER_LAUNCH_ID_PATTERN.matches(latestLaunch)
                    val followUp = freshnessGate.onCatchUpCompleted(succeeded = succeeded, visible = canFollowUp)
                    if (followUp != null && latestAgent != null && latestLaunch != null) {
                        triggerRead(
                            latestAgent,
                            latestLaunch,
                            DataRequestPriority.Background,
                            showRefreshing = false,
                            forFreshness = true,
                        )
                    }
                }
            }
    }
}

private fun ScreenError.isWorkerTimelineUnavailable(): Boolean =
    serverCode == AgentControlErrorCodes.WorkerTimelineNotFound ||
        serverCode == AgentControlErrorCodes.WorkerV1Off ||
        code == AgentControlErrorCodes.WorkerTimelineNotFound ||
        code == AgentControlErrorCodes.WorkerV1Off ||
        code == "http_404" ||
        code == "http_403"
