package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberPresenceUpdated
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** True when [AgentStatus] represents active turn work (`working` or `thinking`, not `online` / idle). */
@RaftCoreInternalApi fun AgentStatus?.isLiveWorkActivity(): Boolean =
    this == AgentStatus.Working || this == AgentStatus.Thinking

/**
 * One non-coarse `agent:activity` realtime frame on [serverId], used by [AgentRunningTurnReader]
 * (`slock#19525` `runningTurnReader.ts`) to detect turn boundaries without polling.
 */
@RaftCoreInternalApi data class RaftAgentActivityPushSignal(
    val serverId: String,
    val agentId: String,
    val agentStatus: AgentStatus?,
    val detailKind: String?,
    val isHeartbeat: Boolean,
    val isRefreshOnly: Boolean,
)

/** Process-wide bus of detailed `agent:activity` frames for open Working Now rows. */
@RaftCoreInternalApi class RaftAgentActivityPushSignals {
    private val _events =
        MutableSharedFlow<RaftAgentActivityPushSignal>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val events: SharedFlow<RaftAgentActivityPushSignal> = _events.asSharedFlow()

    fun publish(serverId: String, event: MemberPresenceUpdated) {
        if (event.coarseState) return
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanAgent = event.memberId.value.trim().takeIf { it.isNotEmpty() } ?: return
        _events.tryEmit(
            RaftAgentActivityPushSignal(
                serverId = cleanServer,
                agentId = cleanAgent,
                agentStatus = event.agentStatus,
                detailKind = event.detailKind?.trim()?.takeIf { it.isNotEmpty() },
                isHeartbeat = event.isHeartbeat,
                isRefreshOnly = event.isRefreshOnly,
            )
        )
    }
}

/** Result of reading `GET /agents/:id/activity-summaries?limit=1` for [AgentRunningTurnReader]. */
@RaftCoreInternalApi sealed interface AgentRunningTurnLoadResult {
    data class Loaded(val turn: AgentActivityTurn?) : AgentRunningTurnLoadResult

    /** Permanent 4xx refusal (except 408 / 429): settles without retrying on idle events. */
    data object Refused : AgentRunningTurnLoadResult

    /** Transient failure (network, timeout, 408, 429, 5xx): keep existing turn line unless a new turn started. */
    data object Failed : AgentRunningTurnLoadResult
}

@RaftCoreInternalApi fun DataResult<AgentActivityTurnPage>.toAgentRunningTurnLoadResult(): AgentRunningTurnLoadResult =
    when (this) {
        is DataResult.Content -> AgentRunningTurnLoadResult.Loaded(data.current)
        is DataResult.NoPermission -> AgentRunningTurnLoadResult.Refused
        is DataResult.Empty -> AgentRunningTurnLoadResult.Loaded(null)
        is DataResult.Error -> {
            val status = error.httpStatus
            if (status != null && status in 400..499 && status != 408 && status != 429) {
                AgentRunningTurnLoadResult.Refused
            } else {
                AgentRunningTurnLoadResult.Failed
            }
        }
    }

/** Wait after a turn starts before reading `/activity-summaries?limit=1` (web `TURN_START_SETTLE_MS`). */
@RaftCoreInternalApi const val AGENT_RUNNING_TURN_SETTLE_MS: Long = 250L

/** Minimum spacing between retry reads while a turn is still unsettled (web `NO_TURN_REREAD_MS`). */
@RaftCoreInternalApi const val AGENT_RUNNING_TURN_NO_TURN_REREAD_MS: Long = 5_000L

/** `detailKind` marking a back-to-back model turn start (`slock#19525`). */
@RaftCoreInternalApi const val AGENT_RUNNING_TURN_START_KIND: String = "model_request_started"

/** Shared concurrency limit across all open Working Now rows (web `limitConcurrency(6)`). */
@RaftCoreInternalApi const val AGENT_RUNNING_TURN_MAX_CONCURRENT_READS: Int = 6

/**
 * Reads an agent's current running turn once per turn while its Working Now row is open
 * (`packages/web/src/components/agent/runningTurnReader.ts`, `slock#19525`).
 *
 * Lifecycle:
 * - Reads once on start (`GET /agents/:id/activity-summaries?limit=1`, reading `current` only).
 * - Ignores `isHeartbeat` and `isRefreshOnly` realtime frames.
 * - Keeps the shown turn line when the agent transitions to non-work (5 s idle grace in Working Now),
 *   and re-reads after [settleDelayMillis] (250 ms) when work resumes or `model_request_started` fires.
 * - Invalidates any in-flight read when a new turn starts so an older turn can never overwrite it.
 * - Preserves the shown turn line across transient reconnect errors unless a new turn started;
 *   if a new turn started and the read fails, clears to null rather than showing the previous turn.
 * - Re-reads on [RaftFreshnessTrigger.Reconnect] (matching [serverId]) or [RaftFreshnessTrigger.NetworkRestored].
 */
@RaftCoreInternalApi class AgentRunningTurnReader(
    private val serverId: String,
    private val agentId: String,
    private val scope: CoroutineScope,
    private val loadCurrentTurn: suspend (MemberId) -> AgentRunningTurnLoadResult,
    private val activitySignals: Flow<RaftAgentActivityPushSignal> = emptyFlow(),
    private val freshness: Flow<RaftFreshnessEvent> = emptyFlow(),
    private val concurrencyLimit: Semaphore = Semaphore(AGENT_RUNNING_TURN_MAX_CONCURRENT_READS),
    private val nowMillis: () -> Long = ::defaultNowMillis,
    private val settleDelayMillis: Long = AGENT_RUNNING_TURN_SETTLE_MS,
    private val noTurnRereadIntervalMillis: Long = AGENT_RUNNING_TURN_NO_TURN_REREAD_MS,
) {
    private val _turn = MutableStateFlow<AgentActivityTurn?>(null)
    val turn: StateFlow<AgentActivityTurn?> = _turn.asStateFlow()

    private val memberId = MemberId(agentId)
    private var settled: Boolean = false
    private var ended: Boolean = false
    private var started: Boolean = false
    private var newest: Long = 0L
    private var readAt: Long = 0L
    private var settleJob: Job? = null
    private var readJob: Job? = null
    private var signalCollectorJob: Job? = null
    private var freshnessCollectorJob: Job? = null
    private var lastTransportEpoch: Long? = null
    private var active: Boolean = false

    fun start() {
        if (active) return
        active = true
        launchRead()
        signalCollectorJob =
            scope.launch {
                activitySignals.collect { signal ->
                    onActivitySignal(signal)
                }
            }
        freshnessCollectorJob =
            scope.launch {
                freshness.collect { event ->
                    onFreshnessEvent(event)
                }
            }
    }

    fun stop() {
        active = false
        signalCollectorJob?.cancel()
        signalCollectorJob = null
        freshnessCollectorJob?.cancel()
        freshnessCollectorJob = null
        settleJob?.cancel()
        settleJob = null
        readJob?.cancel()
        readJob = null
    }

    private fun onActivitySignal(signal: RaftAgentActivityPushSignal) {
        if (!active) return
        if (signal.serverId != serverId || signal.agentId != agentId) return
        if (signal.isHeartbeat || signal.isRefreshOnly) return
        if (!signal.agentStatus.isLiveWorkActivity()) {
            ended = true
            return
        }
        val starts = ended || signal.detailKind == AGENT_RUNNING_TURN_START_KIND
        ended = false
        if (starts) {
            started = true
            newest += 1L
        }
        if (starts || (!settled && settleJob?.isActive != true && nowMillis() - readAt >= noTurnRereadIntervalMillis)) {
            readSoon()
        }
    }

    private fun onFreshnessEvent(event: RaftFreshnessEvent) {
        if (!active) return
        val shouldRead =
            when (event.trigger) {
                RaftFreshnessTrigger.Reconnect -> {
                    val matchesServer = event.serverId == null || event.serverId == serverId
                    val epoch = event.transportEpoch
                    if (!matchesServer) {
                        false
                    } else if (epoch != null && epoch == lastTransportEpoch) {
                        false
                    } else {
                        if (epoch != null) lastTransportEpoch = epoch
                        true
                    }
                }
                RaftFreshnessTrigger.NetworkRestored -> true
                RaftFreshnessTrigger.Foreground -> false
            }
        if (shouldRead) {
            readSoon()
        }
    }

    private fun readSoon() {
        settleJob?.cancel()
        settleJob =
            scope.launch {
                delay(settleDelayMillis)
                if (active) {
                    launchRead()
                }
            }
    }

    private fun launchRead() {
        val mine = ++newest
        readAt = nowMillis()
        readJob?.cancel()
        readJob =
            scope.launch {
                val result =
                    concurrencyLimit.withPermit {
                        if (!active || mine != newest) return@withPermit null
                        try {
                            loadCurrentTurn(memberId)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Throwable) {
                            AgentRunningTurnLoadResult.Failed
                        }
                    } ?: return@launch
                if (!active || mine != newest) return@launch
                settled = result is AgentRunningTurnLoadResult.Refused ||
                    (result is AgentRunningTurnLoadResult.Loaded && result.turn != null)
                if (result is AgentRunningTurnLoadResult.Failed && !started) {
                    return@launch
                }
                started = false
                _turn.value =
                    when (result) {
                        is AgentRunningTurnLoadResult.Loaded -> result.turn
                        AgentRunningTurnLoadResult.Refused,
                        AgentRunningTurnLoadResult.Failed -> null
                    }
            }
    }
}
