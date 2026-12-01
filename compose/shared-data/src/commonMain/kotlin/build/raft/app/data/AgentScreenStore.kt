package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.MemberId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@RaftCoreInternalApi sealed interface AgentScreenLoadState {
    data object Loading : AgentScreenLoadState

    data object Error : AgentScreenLoadState

    data class Ready(val response: AgentScreenReadResponse) : AgentScreenLoadState
}

@RaftCoreInternalApi data class AgentScreenState(
    val serverId: String? = null,
    val agentId: MemberId? = null,
    val enabled: Boolean = false,
    val viewOpen: Boolean = false,
    val load: AgentScreenLoadState = AgentScreenLoadState.Loading,
)

@RaftCoreInternalApi sealed interface AgentScreenIntent {
    data class Bind(
        val serverId: String?,
        val agentId: MemberId?,
        val enabled: Boolean,
    ) : AgentScreenIntent

    data class SetViewOpen(val open: Boolean) : AgentScreenIntent

    data class SetHostVisible(val visible: Boolean) : AgentScreenIntent

    data object Refresh : AgentScreenIntent
}

/**
 * Store for Bottega's Activity › Screen view (`#wg-mobile-sync:#406`, web `useAgentScreen.ts`,
 * `slock#17565`/`#17694`/`#17702`):
 * - Pull-only (`GET /api/agents/:id/screen`), zero requests while disabled or closed.
 * - Reads immediately when opened and polls every [pollMillis] (10 s) while open and host-visible.
 * - Pauses polling while the app/host is hidden; on returning visible, reads immediately (unless
 *   already in-flight) and resumes polling.
 * - A failed read (or a reply in another shape) after a good read keeps the last screen shown and
 *   retries on the next poll.
 */
@RaftCoreInternalApi class AgentScreenStore(
    private val getScreen: suspend (MemberId, DataRequestPriority) -> DataResult<AgentScreenReadResponse>,
    private val scope: CoroutineScope,
    private val pollMillis: Long = AGENT_SCREEN_POLL_MS,
) {
    private val mutableState = MutableStateFlow(AgentScreenState())
    val state: StateFlow<AgentScreenState> = mutableState.asStateFlow()

    private var readJob: Job? = null
    private var pollJob: Job? = null
    private var hostVisible: Boolean = true
    private var inFlight: Boolean = false
    private var generation: Long = 0L

    fun dispatch(intent: AgentScreenIntent) {
        when (intent) {
            is AgentScreenIntent.Bind -> bind(intent.serverId, intent.agentId, intent.enabled)
            is AgentScreenIntent.SetViewOpen -> setViewOpen(intent.open)
            is AgentScreenIntent.SetHostVisible -> setHostVisible(intent.visible)
            AgentScreenIntent.Refresh -> {
                if (canRead()) readNow(DataRequestPriority.Visible)
            }
        }
    }

    private fun bind(serverId: String?, agentId: MemberId?, enabled: Boolean) {
        val current = mutableState.value
        val subjectChanged = current.serverId != serverId || current.agentId != agentId
        if (!subjectChanged && current.enabled == enabled) return
        if (subjectChanged || !enabled) {
            cancelAll()
            mutableState.value =
                current.copy(
                    serverId = serverId,
                    agentId = agentId,
                    enabled = enabled,
                    load = AgentScreenLoadState.Loading,
                )
        } else {
            mutableState.value = current.copy(enabled = true)
        }
        if (canRead()) {
            readNow(DataRequestPriority.Visible)
        }
    }

    private fun setViewOpen(open: Boolean) {
        val current = mutableState.value
        if (current.viewOpen == open) return
        mutableState.value = current.copy(viewOpen = open)
        if (!open) {
            cancelAll()
        } else if (canRead()) {
            readNow(DataRequestPriority.Visible)
        }
    }

    private fun setHostVisible(visible: Boolean) {
        if (hostVisible == visible) return
        hostVisible = visible
        if (!visible) {
            stopPoll()
        } else if (canRead() && !inFlight) {
            readNow(DataRequestPriority.Visible)
        }
    }

    private fun canRead(): Boolean {
        val s = mutableState.value
        return s.enabled && s.viewOpen && s.agentId != null && !s.serverId.isNullOrBlank()
    }

    private fun stopPoll() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun cancelAll() {
        generation += 1
        inFlight = false
        stopPoll()
        readJob?.cancel()
        readJob = null
    }

    private fun readNow(priority: DataRequestPriority) {
        val targetAgentId = mutableState.value.agentId ?: return
        val targetServerId = mutableState.value.serverId ?: return
        stopPoll()
        readJob?.cancel()
        generation += 1
        val myGeneration = generation
        inFlight = true
        readJob =
            scope.launch {
                val result =
                    try {
                        getScreen(targetAgentId, priority)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        DataResult.Error(ScreenError(code = "agent_screen_read_failed"))
                    }
                if (myGeneration != generation) return@launch
                inFlight = false
                val current = mutableState.value
                if (!current.enabled || !current.viewOpen || current.agentId != targetAgentId || current.serverId != targetServerId) {
                    return@launch
                }
                val nextLoad =
                    when (result) {
                        is DataResult.Content -> AgentScreenLoadState.Ready(result.data)
                        else ->
                            if (current.load is AgentScreenLoadState.Ready) {
                                current.load
                            } else {
                                AgentScreenLoadState.Error
                            }
                    }
                mutableState.value = current.copy(load = nextLoad)
                if (hostVisible) {
                    scheduleNextPoll(myGeneration)
                }
            }
    }

    private fun scheduleNextPoll(myGeneration: Long) {
        stopPoll()
        pollJob =
            scope.launch {
                delay(pollMillis)
                if (myGeneration != generation || !hostVisible || !canRead()) return@launch
                readNow(DataRequestPriority.Background)
            }
    }
}
